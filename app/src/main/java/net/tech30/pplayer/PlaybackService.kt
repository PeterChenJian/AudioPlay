// PlaybackService.kt v1.8.4 | author: Peter | copyright (c) 2026 Peter
// created: 2026-12-14T15:38:00+08:00
// updated: 2026-12-15T16:49:16+08:00
// desc: 处理播放队列与桌面前后五秒跳转，限制在当前曲目时长内。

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
    private var usingCache = false

    private val bookmark by lazy { getSharedPreferences("playback_resume", MODE_PRIVATE) }
    private var pendingPosition = 0
    private var savedDuration = 0
    val positionMs get() = if (player.isPrepared) player.positionMs else pendingPosition
    val durationMs get() = if (player.isPrepared) player.durationMs else savedDuration

    private val checkpoint = object : Runnable {
        /** 播放期间定期保存进度并更新已添加的桌面组件。返回 Unit，无异常。 */
        override fun run() {
            if (player.isPlaying) {
                saveProgress()
                PlaybackWidget.sync(this@PlaybackService, playRequested)
                mainHandler.postDelayed(this, 3000L)
            }
        }
    }

    /** 保存稳定来源、时长及进度，清空队列时删除记录。返回 Unit，无异常。 */
    fun saveProgress() {
        val track = currentTrack
        if (track == null) {
            bookmark.edit().clear().apply()
            return
        }
        bookmark.edit().putString("key", track.key)
            .putInt("book", track.online?.bookId ?: 0)
            .putInt("position", positionMs).putInt("duration", durationMs).apply()
    }

    /** 页面和桌面共用队列恢复，失效记录回退到本地首项。返回 Unit，无额外异常。 */
    fun restore() {
        val saved = PlaybackResume.read(this)
        val track = saved.tracks.getOrNull(saved.index)
        if (track == null) {
            load(emptyList(), 0, false)
            return
        }
        queue = Queue(saved.tracks)
        pendingPosition = saved.position
        savedDuration = saved.duration
        playTrack(track, autoplay = false, resume = true)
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
        player.onReady = ready@{ error ->
            val episode = currentTrack?.online
            if (error != null && usingCache && episode != null) {
                usingCache = false
                ChapterCache.discard(this, episode)
                if (playRequested) {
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
            currentTrack?.online?.let { ChapterCache.markPlayed(this, it) }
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
        if (action != null && currentTrack == null) restore()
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
     * 切换到列表的指定位置。
     * @param tracks 排好序的曲目
     * @param startAt 起始索引
     * @param autoplay 准备完成后是否播放
     */
    fun load(tracks: List<Track>, startAt: Int, autoplay: Boolean) {
        queue = Queue(tracks)
        if (queue.isEmpty) {
            invalidateSource()
            currentTrack = null
            player.release()
            pausePlayback()
            return
        }
        queue.jumpTo(startAt.coerceIn(0, queue.size - 1))?.let { playTrack(it, autoplay) }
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
                if (cached != null) {
                    usingCache = true
                    player.prepare(uri = Uri.fromFile(cached))
                } else resolveEpisode(track.online)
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
        usingCache = false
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
                    onSuccess = { player.prepareStream(it) },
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
     */
    fun advance(automatic: Boolean = false) {
        if (queue.isEmpty) return
        if (automatic && repeatMode == RepeatMode.ONE) {
            player.rewind()
            player.play()
            publish()
            return
        }
        val next = queue.next(repeat = repeatMode != RepeatMode.OFF)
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
        if (player.isPrepared) player.seekTo(positionMs)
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

    /** 暂停输出并结束前台模式。 */
    private fun pausePlayback() {
        playRequested = false
        player.pause()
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
            .setState(state, positionMs.toLong(), if (player.isPlaying) 1f else 0f)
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
                if (playRequested) R.drawable.ic_pause else R.drawable.ic_play,
                if (playRequested) R.string.pause else R.string.play))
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
