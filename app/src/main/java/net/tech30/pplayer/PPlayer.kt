// PPlayer.kt v1.9.6 | author: Peter | copyright (c) 2026 Peter
// created: 2026-12-13T15:00+08:00
// updated: 2026-12-15T23:11:22+08:00
// desc: 临时音源读取等待时同步缓冲反馈，释放播放器前先关闭读取游标。

package net.tech30.pplayer

import android.content.Context
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.PowerManager

/**
 * 对 MediaPlayer 的薄封装。
 *
 * 关键点：加载一律走 **异步**（prepareAsync）。同步 prepare() 会在调用线程读完整段
 * 音频并解码头信息，主线程点「上一首/下一首」时会卡到系统弹「等待/关闭」。
 * 现在解码在 MediaPlayer 内部线程完成，就绪后回调 [onReady]。
 */
class PPlayer(private val context: Context) {

    private val mainHandler = Handler(Looper.getMainLooper())
    private var player: MediaPlayer? = null
    private var reading: java.io.Closeable? = null

    /** 每次 prepare 递增；异步回调据此丢弃过期结果，避免快速切歌串音。 */
    private var generation = 0

    /** 曲目自然播放结束时触发（手动切歌不会触发）。 */
    var onCompletion: (() -> Unit)? = null

    /** 异步准备完成（主线程回调）。失败时 error 非空。 */
    var onReady: ((error: String?) -> Unit)? = null

    /** 仅报告当前媒体的缓冲开始与结束。 */
    var onBuffering: ((Boolean) -> Unit)? = null

    var isPrepared = false
        private set

    val isPlaying: Boolean
        get() = isPrepared && player?.isPlaying == true

    val durationMs: Int
        get() = if (isPrepared) (player?.duration ?: 0).coerceAtLeast(0) else 0

    val sessionId: Int
        get() = if (isPrepared) player?.audioSessionId ?: 0 else 0

    private var seekTarget: Int? = null
    val positionMs: Int
        get() = if (isPrepared) seekTarget ?: player?.currentPosition ?: 0 else 0

    /** 异步加载内置音频。就绪后 [onReady] 通知；[autoplay] 为真时准备完成即播放。 */
    fun prepare(resId: Int, autoplay: Boolean = false) {
        val token = ++generation
        releasePlayer()
        val mp = newPlayer(token, autoplay)
        player = mp
        try {
            context.resources.openRawResourceFd(resId).use { fd ->
                mp.setDataSource(fd.fileDescriptor, fd.startOffset, fd.length)
            }
            mp.prepareAsync()
        } catch (e: Exception) {
            if (token == generation) {
                releasePlayer()
                onReady?.invoke(e.message ?: "prepare failed")
            }
        }
    }

    /**
     * 在后台打开外部文件，避免文档提供程序阻塞加载按钮。
     * @param uri 本地文件或文档地址
     * @param autoplay 准备完成后是否直接播放
     * @return Unit，打开失败经 onReady 报告，播放器初始化失败抛出 RuntimeException
     */
    fun prepare(uri: Uri, autoplay: Boolean = false) = openSource(uri, autoplay, false)

    /**
     * 后台打开 HTTP 音频，源准备完成前不暴露给页面控制。
     * @param uri 已解析的 HTTPS 媒体地址
     * @return Unit，网络错误通过就绪回调报告，播放器初始化失败抛出 RuntimeException
     */
    fun prepareStream(uri: Uri) = openSource(uri, false, true)

    /** 用渐进文件播放已授权的章节。@param transfer 同章传输 @return Unit，初始化失败由就绪回调报告。 */
    @android.annotation.TargetApi(23)
    internal fun prepareTemporary(transfer: ListeningCache.Transfer) {
        val token = ++generation
        releasePlayer()
        val media = newPlayer(token, false)
        player = media
        try {
            val stalled = Runnable {
                if (token == generation && isPrepared) onBuffering?.invoke(true)
            }
            val source = transfer.source { waiting ->
                if (waiting) mainHandler.postDelayed(stalled, 180L)
                else {
                    mainHandler.removeCallbacks(stalled)
                    mainHandler.post { if (token == generation) onBuffering?.invoke(false) }
                }
            }
            reading = source
            media.setDataSource(source)
            media.prepareAsync()
        } catch (_: Exception) {
            releasePlayer()
            onReady?.invoke(context.getString(R.string.online_unavailable))
        }
    }

    /**
     * 将耗时的音源打开操作移出主线程，回到主线程后再验证请求是否仍有效。
     * @param uri 音源地址
     * @param autoplay 就绪时是否直接播放
     * @param remote 是否需要在线来源的请求头
     * @return Unit，打开错误由 onReady 报告，播放器初始化失败抛出 RuntimeException
     */
    private fun openSource(uri: Uri, autoplay: Boolean, remote: Boolean) {
        val token = ++generation
        releasePlayer()
        val pending = newPlayer(token, autoplay)
        val failure = context.getString(if (remote) R.string.online_unavailable else R.string.err_undecodable)
        Thread({
            val result = runCatching {
                if (remote) pending.setDataSource(context, uri, mapOf("User-Agent" to Ting55.USER_AGENT))
                else pending.setDataSource(context, uri)
            }
            mainHandler.post {
                if (token != generation || result.isFailure) {
                    pending.release()
                    if (token == generation) onReady?.invoke(failure)
                } else {
                    player = pending
                    try {
                        pending.prepareAsync()
                    } catch (_: Exception) {
                        releasePlayer()
                        onReady?.invoke(failure)
                    }
                }
            }
        }, "PPlayer audio source").start()
    }

    /**
     * 创建播放器并注册当前加载的回调。
     * @param token 加载代次，用于忽略旧曲目的回调
     * @param autoplay 准备完成后是否播放
     * @return 带定位回调的播放器，初始化失败抛出 RuntimeException
     */
    private fun newPlayer(token: Int, autoplay: Boolean): MediaPlayer = MediaPlayer().apply {
        setWakeMode(context, PowerManager.PARTIAL_WAKE_LOCK)
        setAudioAttributes(
            AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                .build(),
        )
        isLooping = false
        setOnInfoListener { _, what, _ ->
            if (token == generation) when (what) {
                MediaPlayer.MEDIA_INFO_BUFFERING_START -> onBuffering?.invoke(true)
                MediaPlayer.MEDIA_INFO_BUFFERING_END -> onBuffering?.invoke(false)
            }
            false
        }
        setOnSeekCompleteListener { if (token == generation) seekTarget = null }
        setOnCompletionListener { if (token == generation) onCompletion?.invoke() }
        setOnErrorListener { _, what, extra ->
            if (token == generation) {
                releasePlayer()
                onReady?.invoke("MediaPlayer error what=$what extra=$extra")
            }
            true
        }
        setOnPreparedListener {
            if (token != generation) return@setOnPreparedListener
            isPrepared = true
            if (autoplay) it.start()
            onReady?.invoke(null)
        }
    }

    var speed = 1f
        set(value) {
            field = value
            if (isPlaying) applySpeed()
        }

    /** 将倍速应用于已开始的媒体，旧系统和不支持变速的解码器保留默认速度。@return Unit，无异常。 */
    private fun applySpeed() {
        if (android.os.Build.VERSION.SDK_INT >= 23) runCatching {
            player?.let { it.playbackParams = it.playbackParams.setSpeed(speed) }
        }
    }

    /** 按列表保存的倍速开始或继续。@return Unit，播放器非法状态时抛出 IllegalStateException。 */
    fun play() {
        if (!isPrepared) return
        player?.start()
        applySpeed()
    }

/** 暂停；未在播放时不做任何事，避免 MediaPlayer 在错误状态下抛异常。 */
    fun pause() {
        if (isPlaying) player?.pause()
    }

    /** 暂停并同步公布零进度。返回 Unit，无异常。 */
    fun rewind() {
        if (!isPrepared) return
        player?.let {
            if (it.isPlaying) it.pause()
            seekTo(0)
        }
    }

/**
     * 绝对跳转到 [positionMs]，结果夹在 [0, duration] 内。
     *
     * @param positionMs 目标位置（毫秒）
     * @return 请求位置（毫秒），异步跳转期间用于保存进度，无异常
     */
    fun seekTo(positionMs: Int): Int {
        val duration = durationMs
        if (duration <= 0) return positionMs
        val target = positionMs.coerceIn(0, duration)
        seekTarget = target
        player?.seekTo(target)
        return target
    }


    /** 取消回调并释放播放器、待定位状态和播放唤醒锁。返回 Unit，无异常。 */
    private fun releasePlayer() {
        seekTarget = null
        isPrepared = false
        runCatching { reading?.close() }
        reading = null
        player?.let {
            it.setOnPreparedListener(null)
            it.setOnCompletionListener(null)
            it.setOnErrorListener(null)
            it.release()
        }
        player = null
    }

    /** 作废在途回调并释放播放资源。 */
    fun release() {
        generation++
        releasePlayer()
    }
}
