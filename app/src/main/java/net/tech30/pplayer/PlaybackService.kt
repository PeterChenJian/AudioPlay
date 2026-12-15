// PlaybackService.kt v1.9.6 | author: Peter | copyright (c) 2026 Peter
// created: 2026-12-14T15:38:00+08:00
// updated: 2026-12-15T23:11:22+08:00
// desc: 按手动、临时、在线顺序选取音源，切章和播完后清理，远距离跳转回退时保留目标。

package net.tech30.pplayer

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.media.MediaMetadata
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.net.Uri
import android.os.Binder
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import java.util.concurrent.Executors
import java.util.concurrent.Future

class PlaybackService : Service() {
    class LocalBinder(val service: PlaybackService) : Binder()

    lateinit var player: PPlayer
        private set
    var queue = Queue(emptyList())
        private set
    var currentTrack: Track? = null
        private set
    var repeatMode = RepeatMode.OFF
    var onChanged: ((String?) -> Unit)? = null

    private lateinit var session: MediaSession
    private var playRequested = false
    private var foreground = false
    private val mainHandler = Handler(Looper.getMainLooper())
    private val resolver = Executors.newSingleThreadExecutor()
    private var resolution: Future<*>? = null
    private var generation = 0
    private var preparing = false
    private var buffering = false
    val isLoading get() = playRequested && (preparing || buffering)
    private var usingCache = false
    private var temporary = false
    private var streamFallback: Uri? = null

    private val bookmark by lazy { getSharedPreferences("playback_resume", MODE_PRIVATE) }
    private var pendingPosition = 0
    private var savedDuration = 0
    val positionMs get() = if (player.isPrepared) player.positionMs else pendingPosition
    val durationMs get() = if (player.isPrepared) player.durationMs else savedDuration

    private val checkpoint = object : Runnable {
        /** 定期保存进度，组件已移除时间显示，无需定时刷新。返回 Unit，无异常。 */
        override fun run() {
            if (player.isPlaying) {
                saveProgress()
                mainHandler.postDelayed(this, 3000L)
            }
        }
    }

    var listId = ""
        private set

    /** 仅更新当前列表，即使音频还在解析也保留待跳转位置。@return Unit，无异常。 */
    fun saveProgress() {
        if (listId.isEmpty()) return
        val edit = bookmark.edit().putString("active", listId)
        if (listId.startsWith("book:") && currentTrack != null) edit.putString("lastBook", listId)
        val data = org.json.JSONObject().put("key", currentTrack?.key)
            .put("position", positionMs).put("duration", durationMs)
            .put("playing", playRequested).put("mode", repeatMode.name).put("speed", player.speed.toDouble())
        edit.putString("record:$listId", data.toString()).remove("key").remove("book")
            .remove("position").remove("duration").apply()
    }

    /** 修改当前列表倍速并立即同步系统播控。@param value 播放倍率 @return Unit，无异常。 */
    fun changeSpeed(value: Float) {
        player.speed = value
        publish()
    }

    /** 删除指定列表的历史。@param id 本地列表或书籍标识 @return Unit，无异常。 */
    fun forget(id: String) {
        if (id.startsWith("book:")) id.substringAfter(':').toIntOrNull()?.let { ListeningCache.clear(this, it) }
        val edit = bookmark.edit().remove("record:$id")
        if (bookmark.getString("lastBook", null) == id) edit.remove("lastBook")
        edit.apply()
    }

    /** 打开在线标签，优先使用上次的书籍。@param tracks 已授权章节 @return Unit，无异常。 */
    fun openStories(tracks: List<Track>) {
        if (!StoryAccess.enabled(this)) return
        val last = bookmark.getString("lastBook", null)
        val book = tracks.firstOrNull { "book:${it.online?.bookId}" == last }?.online?.bookId
            ?: tracks.firstOrNull()?.online?.bookId ?: 0
        select("book:$book", tracks.filter { it.online?.bookId == book })
    }

    /** 恢复最近队列，组件操作自行决定是否播放。@param resume 是否按历史播放 @return Unit，无异常。 */
    fun restore(resume: Boolean = true) {
        val saved = PlaybackResume.read(this)
        activate(saved, resume && saved.playing)
    }

    /**
     * 在切换前保存旧队列，重复打开当前列表不打断音频。
     * @param id 目标列表标识
     * @param tracks 目标列表有序曲目
     * @param playNow 点击列表播放键时覆盖历史暂停状态
     * @return Unit，无异常
     */
    fun select(id: String, tracks: List<Track>, playNow: Boolean = false) {
        if (id.startsWith("book:") && !StoryAccess.enabled(this)) return
        if (id == listId) {
            if (playNow && !playRequested) resumePlayback()
            return
        }
        saveProgress()
        val saved = PlaybackResume.read(this, id, tracks)
        activate(saved, playNow || saved.playing)
    }

    /** 恢复列表并释放上一音源。@param saved 列表快照 @param autoplay 播放意图 @return Unit，无异常。 */
    private fun activate(saved: PlaybackResume, autoplay: Boolean) {
        player.release()
        listId = saved.list
        repeatMode = saved.mode
        player.speed = saved.speed
        queue = Queue(saved.tracks)
        pendingPosition = saved.position
        savedDuration = saved.duration
        val track = saved.tracks.getOrNull(saved.index)
        if (track == null) {
            invalidateSource()
            currentTrack = null
            pausePlayback()
        } else playTrack(track, autoplay, resume = true)
    }

    /** 初始化会话，异步准备成功后恢复进度再按需播放。返回 Unit，无异常。 */
    override fun onCreate() {
        super.onCreate()
        player = PPlayer(this)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            getSystemService(NotificationManager::class.java).createNotificationChannel(
                NotificationChannel(CHANNEL_ID, getString(R.string.playback_channel), NotificationManager.IMPORTANCE_LOW),
            )
        }
        session = MediaSession(this, CHANNEL_ID).apply {
            setCallback(object : MediaSession.Callback() {
                override fun onPlay() = resumePlayback()
                override fun onPause() = pausePlayback()
                override fun onSkipToPrevious() = previous()
                override fun onSkipToNext() = advance()
                override fun onSeekTo(pos: Long) = seek(pos.coerceIn(0, Int.MAX_VALUE.toLong()).toInt())
                override fun onStop() = pausePlayback()
            })
        }
        player.onBuffering = { waiting ->
            if (buffering != waiting) {
                buffering = waiting
                if (playRequested) publish()
            }
        }
        player.onReady = ready@{ error ->
            if (error != null) buffering = false
            val episode = currentTrack?.online
            if (error != null && temporary && episode != null) {
                val remote = streamFallback
                temporary = false
                streamFallback = null
                if (remote == null) ListeningCache.clear(this, episode.bookId)
                if (playRequested) {
                    preparing = true
                    publish()
                    if (remote != null) player.prepareStream(remote) else resolveEpisode(episode)
                    return@ready
                }
            }
            if (error != null && usingCache && episode != null) {
                usingCache = false
                ChapterCache.discard(this, episode)
                if (playRequested) {
                    preparing = true
                    publish()
                    resolveEpisode(episode)
                    return@ready
                }
            }
            preparing = false
            if (error == null && pendingPosition > 0) player.seekTo(pendingPosition)
            if (error == null && playRequested) player.play()
            if (error != null) {
                playRequested = false
                endForeground()
            }
            publish(if (error != null && currentTrack?.online != null) getString(R.string.online_unavailable) else error)
        }
        player.onCompletion = {
            buffering = false
            currentTrack?.online?.let {
                ListeningCache.clear(this, it.bookId)
                ChapterCache.markPlayed(this, it)
            }
            advance(automatic = true)
        }
    }

    /**
     * 提供主页面的同进程服务连接。
     * @param intent 绑定请求
     * @return 持有当前服务实例的 Binder
     */
    override fun onBind(intent: Intent): IBinder = LocalBinder(this)

    /**
     * 处理桌面五秒跳转和常规播控，冷启动先恢复曲目并保留暂停状态。
     * @param intent 通知操作或用于保持服务存活的启动请求
     * @param flags 系统启动标记
     * @param startId 本次启动标识
     * @return 结束后由用户主动重新开始播放，无额外异常
     */
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val action = intent?.action
        if (action != null && !foreground && Build.VERSION.SDK_INT >= 26) {
            // 桌面首次启动可能还没有队列，先履行前台服务的通知约定。
            startForeground(NOTIFICATION_ID, notification())
        }
        if (action != null && currentTrack == null) restore(resume = false)
        when (action) {
            ACTION_TOGGLE -> toggle()
            ACTION_PREVIOUS -> previous()
            ACTION_NEXT -> advance()
            ACTION_REWIND, ACTION_FORWARD -> if (durationMs > 0) {
                val delta = if (action == ACTION_REWIND) -5_000L else 5_000L
                seek((positionMs + delta).coerceIn(0L, durationMs.toLong()).toInt())
            }
        }
        if (!foreground) {
            if (Build.VERSION.SDK_INT >= 26) stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf(startId)
        }
        return START_NOT_STICKY
    }

    /**
     * 用户点播或移除当前曲目时重建队列。
     * @param tracks 新队列
     * @param startAt 目标位置
     * @param autoplay 是否直接播放
     * @return Unit，无异常
     */
    fun load(tracks: List<Track>, startAt: Int, autoplay: Boolean) {
        val id = tracks.firstOrNull()?.online?.let { "book:${it.bookId}" } ?: Library.get(this).currentId
        if (id.startsWith("book:") && !StoryAccess.enabled(this)) return
        if (id != listId) saveProgress()
        val saved = PlaybackResume.read(this, id, tracks)
        val index = startAt.coerceIn(0, tracks.lastIndex.coerceAtLeast(0))
        val keep = autoplay && index == saved.index && id != listId
        activate(saved.copy(index = index, position = if (keep) saved.position else 0,
            duration = if (keep) saved.duration else 0), autoplay)
    }

    /**
     * 在增删或排序后同步队列，并定位当前轨道。
     * @param tracks 更新后的列表顺序
     */
    fun updateQueue(tracks: List<Track>) {
        val updated = Queue(tracks)
        currentTrack?.let { track ->
            val index = updated.indexOf(track)
            if (index < 0) return
            updated.jumpTo(index)
        }
        queue = updated
        publish()
    }

    /**
     * 检查在线许可并准备指定曲目。
     * @param resume 是否保留冷启动待恢复的进度
     * @return Unit，无异常
     * @param track 请求播放的队列项
     * @param autoplay 准备完成后是否播放
     */
    fun playTrack(track: Track, autoplay: Boolean, resume: Boolean = false) {
        if (track.online != null && !StoryAccess.enabled(this)) return
        val index = queue.indexOf(track)
        if (index < 0) return
        queue.jumpTo(index)
        if (!resume) {
            pendingPosition = 0
            savedDuration = 0
        }
        currentTrack = track
        invalidateSource()
        playRequested = autoplay
        preparing = true
        if (autoplay) startPlaybackForeground() else endForeground()
        if (track.online != null) {
            player.release()
            if (autoplay) {
                val cached = ChapterCache.file(this, track.online)
                val recent = ListeningCache.select(this, track.online)
                val transfer = ListeningCache.pending(track.online)
                when {
                    cached != null -> {
                        usingCache = true
                        ListeningCache.clear(this, track.online.bookId)
                        player.prepare(uri = Uri.fromFile(cached))
                    }
                    recent != null -> {
                        temporary = true
                        player.prepare(uri = Uri.fromFile(recent))
                    }
                    transfer != null -> playTransfer(transfer)
                    else -> resolveEpisode(track.online)
                }
            } else preparing = false
        } else if (track.isBuiltIn) player.prepare(resId = track.resId)
        else player.prepare(uri = requireNotNull(track.uri))
        publish()
    }

    /** 取消上一条在线解析并使已返回的回调失效。 */
    private fun invalidateSource() {
        generation++
        resolution?.cancel(true)
        resolution = null
        preparing = false
        buffering = false
        usingCache = false
        temporary = false
        streamFallback = null
    }

    /** 播放临时文件的可用部分，旧系统保留原网络播放路径。@param transfer 正在写入的章节 @return Unit，无额外异常。 */
    private fun playTransfer(transfer: ListeningCache.Transfer) {
        if (Build.VERSION.SDK_INT >= 23) {
            temporary = true
            streamFallback = transfer.address
            player.prepareTemporary(transfer)
        } else player.prepareStream(transfer.address)
    }

    /**
     * 在后台按需解析在线章节，切歌后丢弃上一首的结果。
     * @param episode 当前章节标识
     */
    private fun resolveEpisode(episode: OnlineEpisode) {
        val token = generation
        resolution = resolver.submit {
            val result = runCatching { Ting55.resolve(episode) }
            mainHandler.post {
                if (token != generation) return@post
                resolution = null
                result.fold(
                    onSuccess = { address ->
                        val transfer = ListeningCache.start(applicationContext, episode, address)
                        if (transfer == null) player.prepareStream(address) else playTransfer(transfer)
                    },
                    onFailure = { error ->
                        preparing = false
                        playRequested = false
                        endForeground()
                        val message = (error as? Ting55.SiteException)?.messageRes ?: R.string.online_unavailable
                        publish(getString(message))
                    },
                )
            }
        }
    }

    /** 开始、继续或暂停播放。 */
    fun toggle() {
        if (playRequested) pausePlayback() else resumePlayback()
    }

    /** 跳到上一首，位于队首时重新播放第一首。 */
    fun previous() {
        queue.previous()?.let { playTrack(it, autoplay = true) }
    }

    /**
     * 播放下一首或根据循环设置处理自然结束。
     * @param automatic 是否由曲目自然结束触发
     * @return Unit，无异常
     */
    fun advance(automatic: Boolean = false) {
        if (queue.isEmpty) return
        if (automatic && repeatMode == RepeatMode.ONE) {
            player.rewind()
            player.play()
            publish()
            return
        }
        val next = if (repeatMode == RepeatMode.SHUFFLE && queue.size > 1)
            queue.jumpTo((queue.index + (1 until queue.size).random()) % queue.size)
        else queue.next(repeat = repeatMode != RepeatMode.OFF)
        if (next != null) playTrack(next, autoplay = true)
        else {
            player.rewind()
            pausePlayback()
        }
    }

    /**
     * 跳转到指定位置，并同步媒体会话。
     * @param positionMs 目标毫秒数
     * @return Unit，未准备时暂存，无异常
     */
    fun seek(positionMs: Int) {
        if (player.isPrepared) pendingPosition = player.seekTo(positionMs)
        else pendingPosition = positionMs.coerceIn(0, durationMs)
        publish()
    }

    /** 继续当前曲目，保留待恢复位置并按需准备。返回 Unit，无异常。 */
    private fun resumePlayback() {
        val track = currentTrack ?: return
        if (preparing) {
            playRequested = true
            startPlaybackForeground()
            publish()
            return
        }
        if (!player.isPrepared) {
            playTrack(track, autoplay = true, resume = true)
            return
        }
        playRequested = true
        startPlaybackForeground()
        player.play()
        publish()
    }

    /** 暂停播放或取消尚未完成的请求，保留缓冲前的位置。@return Unit，无额外异常。 */
    private fun pausePlayback() {
        if (isLoading) {
            pendingPosition = positionMs
            savedDuration = durationMs
            if (preparing && streamFallback != null) currentTrack?.online?.let {
                ListeningCache.clear(this, it.bookId)
            }
            invalidateSource()
            player.release()
        } else player.pause()
        playRequested = false
        endForeground()
        publish()
    }

    /** 让播放服务在页面解绑后继续存活。 */
    private fun startPlaybackForeground() {
        if (foreground) return
        startService(Intent(this, PlaybackService::class.java))
        foreground = true
        session.isActive = true
        startForeground(NOTIFICATION_ID, notification())
    }

    /** 移除播放通知并归还前台服务资源。 */
    @Suppress("DEPRECATION")
    private fun endForeground() {
        if (!foreground) return
        foreground = false
        session.isActive = false
        stopForeground(true)
        stopSelf()
    }

    /**
     * 保存进度并向桌面、媒体会话和页面同步状态。
     * @return Unit，无异常
     * @param error 播放失败详情，正常状态为 null
     */
    private fun publish(error: String? = null) {
        saveProgress()
        PlaybackWidget.sync(this, playRequested)
        mainHandler.removeCallbacks(checkpoint)
        if (player.isPlaying) mainHandler.postDelayed(checkpoint, 3000L)
        val state = when {
            error != null -> PlaybackState.STATE_ERROR
            isLoading -> PlaybackState.STATE_BUFFERING
            player.isPlaying -> PlaybackState.STATE_PLAYING
            playRequested -> PlaybackState.STATE_BUFFERING
            player.isPrepared -> PlaybackState.STATE_PAUSED
            else -> PlaybackState.STATE_NONE
        }
        session.setMetadata(MediaMetadata.Builder()
            .putString(MediaMetadata.METADATA_KEY_TITLE, currentTrack?.displayTitle(AppLanguage.wrap(this)))
            .putLong(MediaMetadata.METADATA_KEY_DURATION, durationMs.toLong())
            .build())
        session.setPlaybackState(PlaybackState.Builder()
            .setActions(PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or PlaybackState.ACTION_PLAY_PAUSE or
                PlaybackState.ACTION_SKIP_TO_PREVIOUS or PlaybackState.ACTION_SKIP_TO_NEXT or
                PlaybackState.ACTION_SEEK_TO or PlaybackState.ACTION_STOP)
            .setState(state, positionMs.toLong(), if (state == PlaybackState.STATE_PLAYING) player.speed else 0f)
            .build())
        if (foreground) getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, notification())
        onChanged?.invoke(error)
    }

    /**
     * 创建锁屏和通知栏使用的媒体通知。
     * @return 绑定当前媒体会话并使用本地化标题的通知，无额外异常
     */
    @Suppress("DEPRECATION")
    private fun notification(): Notification {
        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) Notification.Builder(this, CHANNEL_ID)
        else Notification.Builder(this)
        val openApp = PendingIntent.getActivity(this, 0,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE)
        return builder
            .setSmallIcon(R.drawable.ic_play)
            .setContentTitle(currentTrack?.displayTitle(AppLanguage.wrap(this)) ?: getString(R.string.app_name))
            .setContentText(getString(R.string.app_name))
            .setContentIntent(openApp)
            .setOnlyAlertOnce(true)
            .setOngoing(true)
            .addAction(mediaAction(ACTION_PREVIOUS, R.drawable.ic_skip_previous, R.string.previous))
            .addAction(mediaAction(ACTION_TOGGLE,
                if (isLoading) R.drawable.ic_loading else if (playRequested) R.drawable.ic_pause else R.drawable.ic_play,
                if (isLoading) R.string.play_loading else if (playRequested) R.string.pause else R.string.play))
            .addAction(mediaAction(ACTION_NEXT, R.drawable.ic_skip_next, R.string.next))
            .setStyle(Notification.MediaStyle().setMediaSession(session.sessionToken).setShowActionsInCompactView(0, 1, 2))
            .build()
    }

    /**
     * 构建一个媒体控制按钮。
     * @param action 服务操作标识
     * @param icon 按钮图标
     * @param label 无障碍文案
     * @return 可加入媒体通知的操作
     */
    @Suppress("DEPRECATION")
    private fun mediaAction(action: String, icon: Int, label: Int): Notification.Action {
        val intent = Intent(this, PlaybackService::class.java).setAction(action)
        val pending = PendingIntent.getService(this, 0, intent, PendingIntent.FLAG_IMMUTABLE)
        return Notification.Action.Builder(icon, getString(label), pending).build()
    }

    /** 销毁时保存进度，将桌面状态重置为暂停并释放播放资源。返回 Unit，无异常。 */
    override fun onDestroy() {
        mainHandler.removeCallbacks(checkpoint)
        saveProgress()
        PlaybackWidget.sync(this, false)
        onChanged = null
        invalidateSource()
        resolver.shutdownNow()
        player.release()
        session.release()
        super.onDestroy()
    }

    internal companion object {
        const val CHANNEL_ID = "audio_playback"
        const val NOTIFICATION_ID = 101
        const val ACTION_TOGGLE = "${BuildConfig.APPLICATION_ID}.TOGGLE"
        const val ACTION_PREVIOUS = "${BuildConfig.APPLICATION_ID}.PREVIOUS"
        const val ACTION_REWIND = "${BuildConfig.APPLICATION_ID}.REWIND_FIVE"
        const val ACTION_FORWARD = "${BuildConfig.APPLICATION_ID}.FORWARD_FIVE"
        const val ACTION_NEXT = "${BuildConfig.APPLICATION_ID}.NEXT"
    }
}
