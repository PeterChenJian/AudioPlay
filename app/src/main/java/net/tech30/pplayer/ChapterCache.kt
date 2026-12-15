// ChapterCache.kt v1.9.6 | author: Peter | copyright (c) 2026 Peter
// created: 2026-12-14T16:43:00+08:00
// updated: 2026-12-15T23:07:45+08:00
// desc: 为临时播放和手动缓存共用音频头校验，识别 RIFF/WAVE 数据。

package net.tech30.pplayer

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import java.io.DataInputStream
import java.io.EOFException
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.net.URL
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

object ChapterCache {
    data class Progress(
        val total: Int,
        val finished: Int = 0,
        val failed: Int = 0,
        val running: Boolean = true,
        val cancelled: Boolean = false,
        val paused: Boolean = false,
        val error: Int? = null,
    )

    data class Active(val episode: OnlineEpisode, val percent: Int? = null, val retrying: Boolean = false)
    enum class State { WAITING, CACHED, FAILED, CANCELLED }
    data class Job(val episode: OnlineEpisode, val state: State = State.WAITING)

    private const val MIN_FREE_BYTES = 64L * 1024 * 1024
    private const val MAX_CHAPTER_BYTES = 256L * 1024 * 1024
    private const val REQUEST_GAP_MS = 2_000L
    private const val PROGRESS_INTERVAL_MS = 200L
    private val retryDelaysMs = longArrayOf(2_000, 5_000)
    private val worker = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private val jobs = linkedMapOf<String, Job>()
    private var cancellation: CountDownLatch? = null
    private var paused = false
    private var error: Int? = null
    private var nextAttemptAt = 0L // 仅由缓存线程修改，跨批次保留。
    var active: Active? = null
        private set
    var progress: Progress? = null
        private set
    var onChanged: (() -> Unit)? = null
    var onActiveChanged: ((OnlineEpisode) -> Unit)? = null

    /**
     * 查找完整下载的章节文件。
     * @param context 用于取得应用专用目录
     * @param episode 章节标识
     * @return 完整音频文件，未完成时为 null
     */
    fun file(context: Context, episode: OnlineEpisode): File? =
        target(context, episode).takeIf { it.isFile && it.length() >= 12 }

    /**
     * 检查章节是否在本次批量下载中。
     * @param episode 章节标识
     * @return 是否等待缓存或正在缓存
     */
    fun isPending(episode: OnlineEpisode): Boolean = jobs[key(episode)]?.state == State.WAITING

    /**
     * 读取最近一批任务，按添加顺序展示。
     * @return 当前缓存列表的快照
     */
    fun queue(): List<Job> = jobs.values.toList()

    /**
     * 读取最近一次完成的下载是否失败，供行内重试入口使用。
     * @param context 用于定位私有设置
     * @param episode 章节标识
     * @return 是否有待重试的失败记录
     */
    fun hasFailed(context: Context, episode: OnlineEpisode): Boolean =
        context.getSharedPreferences("chapter_cache_failures", Context.MODE_PRIVATE).getBoolean(key(episode), false)

    /**
     * 检查站点要求的冷却期，重启应用后仍遵守该期限。
     * @param context 用于定位私有设置
     * @return 当前是否仍需等待后再缓存
     */
    fun isCoolingDown(context: Context): Boolean =
        context.getSharedPreferences("chapter_cache_control", Context.MODE_PRIVATE)
            .getLong("cooldown_until", 0) > System.currentTimeMillis()

    /**
     * 读取章节收听记录。
     * @param context 用于定位私有设置
     * @param episode 章节标识
     * @return 是否已完整播放过
     */
    fun isPlayed(context: Context, episode: OnlineEpisode): Boolean =
        context.getSharedPreferences("chapter_playback", Context.MODE_PRIVATE).getBoolean(key(episode), false)

    /**
     * 在章节自然结束时记录已播放状态。
     * @param context 用于定位私有设置
     * @param episode 章节标识
     */
    fun markPlayed(context: Context, episode: OnlineEpisode) {
        context.getSharedPreferences("chapter_playback", Context.MODE_PRIVATE).edit().putBoolean(key(episode), true).apply()
        onChanged?.invoke()
    }

    /**
     * 仅接收用户逐章发起的请求，拒绝未授权、重复或已完成的任务。
     * @param context 应用或页面上下文
     * @param chapter 手动点选的唯一章节
     * @return 是否加入队列，无额外异常
     */
    fun download(context: Context, chapter: OnlineEpisode): Boolean {
        val app = context.applicationContext
        if (!StoryAccess.enabled(app) || isCoolingDown(app) || isPending(chapter) || file(app, chapter) != null) return false
        if (cancellation == null && jobs.values.none { it.state == State.WAITING }) {
            jobs.clear()
            error = null
            paused = false
        }
        jobs[key(chapter)] = Job(chapter)
        dispatchNext(app)
        notifyQueue()
        return true
    }

    /** 暂停缓存列表，释放当前请求并保留尚未完成的任务。 */
    fun pause() {
        if (progress?.running != true) return
        paused = true
        active = null
        cancellation?.countDown()
        notifyQueue()
    }

    /**
     * 恢复已暂停的缓存列表；当前请求清理结束后才会启动下一次请求。
     * @param context 用于定位缓存和站点冷却记录
     * @return 是否已恢复，关闭故事或冷却期间返回 false，无额外异常
     */
    fun resume(context: Context): Boolean {
        if (!StoryAccess.enabled(context) || !paused || isCoolingDown(context)) return false
        paused = false
        error = null
        dispatchNext(context.applicationContext)
        notifyQueue()
        return true
    }

    /** 取消等待和下载中的任务，保留已经缓存的文件。 */
    fun cancel() {
        jobs.entries.forEach { entry ->
            if (entry.value.state == State.WAITING) entry.setValue(entry.value.copy(state = State.CANCELLED))
        }
        paused = false
        active = null
        cancellation?.countDown()
        notifyQueue()
    }

    /**
     * 提交队首章节，直到该请求清理完毕才允许发送下一章。
     * @param app 应用上下文
     * @return Unit，关闭在线功能后停止派发，无额外异常
     */
    private fun dispatchNext(app: Context) {
        if (!StoryAccess.enabled(app) || paused || cancellation != null) return
        val episode = jobs.values.firstOrNull { it.state == State.WAITING }?.episode ?: return
        val signal = CountDownLatch(1)
        cancellation = signal
        worker.execute {
            val failure = try {
                cacheWithRetry(app, episode, signal)
            } catch (interrupted: InterruptedException) {
                interrupted
            }
            val siteError = failure as? Ting55.SiteException
            val cooldown = siteError?.cooldownMs ?: 0L
            if (cooldown > 0) {
                val now = System.currentTimeMillis()
                val until = now + cooldown.coerceAtMost(Long.MAX_VALUE - now)
                app.getSharedPreferences("chapter_cache_control", Context.MODE_PRIVATE)
                    .edit().putLong("cooldown_until", until).apply()
            }
            val cached = failure == null && file(app, episode) != null
            main.post {
                val id = key(episode)
                val preferences = app.getSharedPreferences("chapter_cache_failures", Context.MODE_PRIVATE)
                if (cached) {
                    jobs[id] = Job(episode, State.CACHED)
                    preferences.edit().remove(id).apply()
                } else if (signal.count != 0L || cooldown > 0) {
                    if (jobs[id]?.state != State.CANCELLED) {
                        jobs[id] = Job(episode, State.FAILED)
                        preferences.edit().putBoolean(id, true).apply()
                    }
                    error = siteError?.messageRes ?: R.string.online_unavailable
                }
                if (cooldown > 0 || siteError?.messageRes == R.string.online_cache_space) {
                    paused = jobs.values.any { it.state == State.WAITING }
                }
                cancellation = null
                active = null
                dispatchNext(app)
                notifyQueue()
            }
        }
    }

    /** 更新队列汇总并通知界面；字节进度走单独的行更新。 */
    private fun notifyQueue() {
        val remaining = jobs.values.any { it.state == State.WAITING }
        progress = if (jobs.isEmpty()) null else Progress(
            total = jobs.size,
            finished = jobs.values.count { it.state == State.CACHED },
            failed = jobs.values.count { it.state == State.FAILED },
            running = !paused && remaining,
            cancelled = jobs.values.any { it.state == State.CANCELLED },
            paused = paused && remaining,
            error = error,
        )
        onChanged?.invoke()
    }

    /**
     * 串行发起整章下载，对暂时性连接故障或服务器错误延时重试。
     * @param context 应用上下文
     * @param episode 目标章节
     * @param cancelled 用于终止等待或读取的取消信号
     * @return 最终下载异常；成功或取消等待时返回 null
     * @throws InterruptedException 缓存工作线程在等待时被中断
     */
    private fun cacheWithRetry(context: Context, episode: OnlineEpisode, cancelled: CountDownLatch): Exception? {
        var retries = 0
        while (true) {
            val waitMs = (nextAttemptAt - SystemClock.elapsedRealtime()).coerceAtLeast(0)
            if (cancelled.await(waitMs, TimeUnit.MILLISECONDS)) return null
            publishActive(Active(episode), cancelled)
            val error = try {
                downloadOne(context, episode, cancelled) { percent -> publishActive(Active(episode, percent), cancelled) }
                null
            } catch (failure: Exception) {
                failure
            }
            val retryable = when (error) {
                is Ting55.SiteException -> error.retryable
                is SocketException, is SocketTimeoutException, is UnknownHostException, is EOFException -> true
                else -> false
            }
            val retry = retryable && retries < retryDelaysMs.size && cancelled.count != 0L
            val delayMs = if (retry) retryDelaysMs[retries++] else REQUEST_GAP_MS
            nextAttemptAt = SystemClock.elapsedRealtime() + delayMs
            if (!retry) return error
            publishActive(Active(episode, retrying = true), cancelled)
        }
    }

    /**
     * 发布当前章节的变化，只通知进度视图。
     * @param snapshot 当前尝试的章节、百分比和退避状态
     * @param signal 当前尝试的暂停或取消信号
     */
    private fun publishActive(snapshot: Active, signal: CountDownLatch) {
        main.post {
            if (signal.count != 0L && active != snapshot) {
                active = snapshot
                onActiveChanged?.invoke(snapshot.episode)
            }
        }
    }

    /**
     * 删除无法打开的缓存文件，使播放器可重试在线源。
     * @param context 用于定位应用专用目录
     * @param episode 章节标识
     */
    fun discard(context: Context, episode: OnlineEpisode) {
        if (target(context, episode).delete()) onChanged?.invoke()
    }

    /**
     * 清理该书的完整缓存和中断的残留文件。
     * @param context 用于取得应用专用目录
     * @param bookId 作品的数字 ID
     * @return 当前是否能安全提交清理任务
     */
    fun clearBook(context: Context, bookId: Int): Boolean {
        if (cancellation != null || jobs.values.any { it.state == State.WAITING && it.episode.bookId == bookId }) return false
        ListeningCache.clear(context, bookId)
        val directory = File(context.noBackupFilesDir, "online_audio")
        worker.execute {
            directory.listFiles { file -> file.name.startsWith("$bookId-") }?.forEach { it.delete() }
            main.post {
                jobs.values.removeAll { it.episode.bookId == bookId && it.state != State.WAITING }
                notifyQueue()
            }
        }
        return true
    }

    /**
     * 下载完整音频，校验后原子发布缓存文件。
     * @param context 用于定位应用专用目录
     * @param episode 目标章节
     * @param cancelled 任务取消信号
     * @param reportPercent 按时间节流后的整数百分比回调
     * @throws IOException 网络读取、音频校验或本地写入失败
     */
    private fun downloadOne(
        context: Context,
        episode: OnlineEpisode,
        cancelled: CountDownLatch,
        reportPercent: (Int) -> Unit,
    ) {
        val target = target(context, episode)
        val directory = requireNotNull(target.parentFile)
        if (!directory.isDirectory && !directory.mkdirs()) throw IOException("Cache directory unavailable")
        if (directory.usableSpace < MIN_FREE_BYTES) throw Ting55.SiteException(R.string.online_cache_space)
        val partial = File(directory, target.name + ".part")
        val source = Ting55.resolve(episode)
        if (cancelled.count == 0L) return
        val connection = URL(source.toString()).openConnection() as HttpURLConnection
        try {
            connection.instanceFollowRedirects = false
            connection.connectTimeout = 8_000
            connection.readTimeout = 10_000
            connection.setRequestProperty("User-Agent", Ting55.USER_AGENT)
            connection.setRequestProperty("Accept-Encoding", "identity")
            val status = connection.responseCode
            if (status != HttpURLConnection.HTTP_OK) throw Ting55.responseError(connection, status)
            val expected = connection.getHeaderField("Content-Length")?.toLongOrNull()?.takeIf { it > 0 }
            if (expected != null && expected > MAX_CHAPTER_BYTES) throw Ting55.SiteException(R.string.online_cache_too_large)
            if (expected != null && directory.usableSpace - expected < MIN_FREE_BYTES) {
                throw Ting55.SiteException(R.string.online_cache_space)
            }
            var written = 0L
            var lastPercent = 0
            var lastUpdate = SystemClock.elapsedRealtime()
            DataInputStream(connection.inputStream.buffered()).use { input ->
                val header = ByteArray(12)
                input.readFully(header)
                if (!isAudio(header)) throw IOException("Response is not audio")
                if (expected != null) reportPercent(0)
                partial.outputStream().buffered().use { output ->
                    output.write(header)
                    written = header.size.toLong()
                    val buffer = ByteArray(64 * 1024)
                    while (cancelled.count != 0L) {
                        val read = input.read(buffer)
                        if (read < 0) break
                        written += read
                        if (written > MAX_CHAPTER_BYTES) throw Ting55.SiteException(R.string.online_cache_too_large)
                        if (directory.usableSpace < MIN_FREE_BYTES) throw Ting55.SiteException(R.string.online_cache_space)
                        output.write(buffer, 0, read)
                        if (expected != null) {
                            val percent = (written * 100 / expected).coerceAtMost(99).toInt()
                            val now = SystemClock.elapsedRealtime()
                            if (percent > lastPercent && now - lastUpdate >= PROGRESS_INTERVAL_MS) {
                                reportPercent(percent)
                                lastPercent = percent
                                lastUpdate = now
                            }
                        }
                    }
                }
            }
            if (cancelled.count == 0L) return
            if (expected != null && expected != written) throw EOFException("Incomplete audio")
            if (!partial.renameTo(target)) throw IOException("Cannot publish cache file")
        } finally {
            connection.disconnect()
            partial.delete()
        }
    }

    /**
     * 识别常见的音频容器，防止把网页错误响应写为缓存。
     * @param header 已读取的前 12 字节
     * @return 是否符合受支持音频文件头
     */
    internal fun isAudio(header: ByteArray): Boolean {
        val magic = String(header, Charsets.US_ASCII)
        return (magic.startsWith("RIFF") && magic.endsWith("WAVE")) ||
            magic.substring(4, 8) == "ftyp" || magic.startsWith("ID3") ||
            magic.startsWith("fLaC") || magic.startsWith("OggS") ||
            (header[0].toInt() and 0xff == 0xff && header[1].toInt() and 0xe0 == 0xe0)
    }

    /**
     * 计算应用专用缓存路径。
     * @param context 用于定位应用专用目录
     * @param episode 章节标识
     * @return 持久化文件路径
     */
    private fun target(context: Context, episode: OnlineEpisode): File =
        File(File(context.noBackupFilesDir, "online_audio"), "${key(episode)}.audio")

    /**
     * 构建与书名无关的持久化键。
     * @param episode 章节标识
     * @return 书籍 ID 和章号组成的唯一键
     */
    private fun key(episode: OnlineEpisode): String = "${episode.bookId}-${episode.number}"
}
