// ListeningCache.kt v1.9.6 | author: Peter | copyright (c) 2026 Peter
// created: 2026-12-15T23:02:29+08:00
// updated: 2026-12-15T23:11:22+08:00
// desc: 按书籍复用同一音频流，仅读取已写入字节并在等待网络时报告缓冲。

package net.tech30.pplayer

import android.content.Context
import android.media.MediaDataSource
import android.net.Uri
import java.io.DataInputStream
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors

/** 只保存每本书的当前章节。手动文件与临时文件没有共用路径。 */
internal object ListeningCache {
    private const val LIMIT = 256L * 1024 * 1024
    private const val RESERVE = 64L * 1024 * 1024
    private val worker = Executors.newFixedThreadPool(3)
    private val active = mutableMapOf<Int, Transfer>()
    private var cleaned = false

    /** 定位应用临时目录。@param context 应用上下文 @return 缓存目录，无额外异常。 */
    private fun root(context: Context) = File(context.cacheDir, "listening")

    /** 删除指定书或全部临时文件。@param context 应用上下文 @param book 书号，空为全部 @return Unit，无额外异常。 */
    @Synchronized fun clear(context: Context, book: Int? = null) {
        active.keys.toList().filter { book == null || it == book }.forEach { active.remove(it)?.cancel() }
        root(context).listFiles()?.filter { book == null || it.name.startsWith("$book-") }?.forEach { it.delete() }
    }

    /**
     * 选中章节时淘汰同书其他章节，不触碰其他书或手动缓存。
     * @param context 应用上下文
     * @param episode 当前章节
     * @return 完整可复用的文件，未完成时返回空，无额外异常
     */
    @Synchronized fun select(context: Context, episode: OnlineEpisode): File? {
        val dir = root(context)
        val book = episode.bookId
        val file = File(dir, "$book-" + episode.number + ".audio")
        if (!cleaned) {
            dir.listFiles()?.filter { it.name.endsWith(".part") }?.forEach { it.delete() }
            cleaned = true
        }
        active[book]?.takeIf { it.target != file }?.let { active.remove(book); it.cancel() }
        dir.listFiles()?.filter { it.name.startsWith("$book-") && it != file && it != active[book]?.partial }
            ?.forEach { it.delete() }
        return file.takeIf { it.isFile && it.length() >= 12 }
    }

    /** 复用同章尚未完成的下载。@param episode 章节 @return 当前传输或空，无异常。 */
    @Synchronized fun pending(episode: OnlineEpisode): Transfer? =
        active[episode.bookId]?.takeIf { it.episode.number == episode.number }

    /**
     * 创建单路渐进式音源，空间不足时保留原网络播放路径。
     * @param context 应用上下文
     * @param episode 章节
     * @param address 已通过公开播放校验的地址
     * @return 下载实例或空，无额外异常
     */
    @Synchronized fun start(context: Context, episode: OnlineEpisode, address: Uri): Transfer? {
        pending(episode)?.let { return it }
        val dir = root(context)
        if (!StoryAccess.enabled(context) || ChapterCache.isPending(episode) ||
            ChapterCache.file(context, episode) != null || ChapterCache.isCoolingDown(context) ||
            (!dir.isDirectory && !dir.mkdirs()) || dir.usableSpace < RESERVE) return null
        val file = File(dir, "${episode.bookId}-${episode.number}.audio")
        val partial = runCatching { File.createTempFile(file.name, ".part", dir) }.getOrNull() ?: return null
        val transfer = Transfer(episode, address, file, partial)
        active[episode.bookId] = transfer
        worker.execute {
            val success = runCatching { transfer.copyAudio() }.isSuccess
            synchronized(this@ListeningCache) {
                if (active[episode.bookId] === transfer) {
                    active.remove(episode.bookId)
                    if (success && StoryAccess.enabled(context) && ChapterCache.file(context, episode) == null)
                        partial.renameTo(file)
                }
                partial.delete()
            }
        }
        return transfer
    }

    /** 写入与读取使用不同文件句柄，关闭播放器时仍能保留这一章。 */
    class Transfer(val episode: OnlineEpisode, val address: Uri, val target: File, val partial: File) {
        private val monitor = Object()
        @Volatile private var stopped = false
        @Volatile private var connection: HttpURLConnection? = null
        private var totalBytes = -1L
        private var written = 0L
        private var finished = false

        /** 唤醒读取者并终止过期请求。@return Unit，无额外异常。 */
        fun cancel() {
            stopped = true
            synchronized(monitor) { monitor.notifyAll() }
            connection?.let { worker.execute { it.disconnect() } }
        }

        /** 逐块写入，每次写完才开放可读取范围。@return Unit。@throws IOException 响应无效、取消或写入失败。 */
        fun copyAudio() {
            try {
                if (stopped) throw IOException("cancelled")
                val http = URL(address.toString()).openConnection() as HttpURLConnection
                connection = http
                http.instanceFollowRedirects = false
                http.connectTimeout = 8000
                http.readTimeout = 10000
                http.setRequestProperty("User-Agent", Ting55.USER_AGENT)
                http.setRequestProperty("Accept-Encoding", "identity")
                if (http.responseCode != 200) throw IOException("unavailable")
                val length = http.getHeaderField("Content-Length")?.toLongOrNull() ?: -1L
                if (length > LIMIT || partial.parentFile!!.usableSpace < RESERVE + length) throw IOException("space")
                if (stopped) throw IOException("cancelled")
                DataInputStream(http.inputStream.buffered()).use { input ->
                    partial.outputStream().use { output ->
                        val header = ByteArray(12)
                        input.readFully(header)
                        if (!ChapterCache.isAudio(header)) throw IOException("audio")
                        output.write(header)
                        synchronized(monitor) { totalBytes = length; written = 12; monitor.notifyAll() }
                        val buffer = ByteArray(65536)
                        while (!stopped) {
                            val n = input.read(buffer)
                            if (n < 0) break
                            if (written + n > LIMIT || partial.parentFile!!.usableSpace < RESERVE)
                                throw IOException("space")
                            output.write(buffer, 0, n)
                            synchronized(monitor) { written += n; monitor.notifyAll() }
                        }
                    }
                }
                if (stopped || (length >= 0 && length != written)) throw IOException("incomplete")
                synchronized(monitor) { totalBytes = written; finished = true; monitor.notifyAll() }
            } finally {
                if (!finished) cancel()
                connection?.disconnect()
                connection = null
            }
        }

        /**
         * 为解码器打开独立读取游标。
         * @param waiting 开始等待或恢复读取时的回调
         * @return 渐进音源
         * @throws IOException 文件已被系统清理
         */
        @android.annotation.TargetApi(23)
        fun source(waiting: (Boolean) -> Unit): MediaDataSource = object : MediaDataSource() {
            private val input = synchronized(ListeningCache) {
                RandomAccessFile(if (partial.exists()) partial else target, "r")
            }
            private var closed = false

            /** 等待数据可用。@param position 请求的字节偏移 @return Unit。@throws IOException 传输已失效。 */
            private fun awaitBytes(position: Long) {
                if (!closed && !stopped && !finished && position >= written) {
                    if (position - written > 1024 * 1024) throw IOException("seek ahead")
                    waiting(true)
                    try {
                        while (!closed && !stopped && !finished && position >= written) monitor.wait()
                    } finally {
                        waiting(false)
                    }
                }
                if (closed || stopped) throw IOException("unavailable")
            }

            /** 读取长度。@return 总字节数或未知长度 -1。@throws IOException 已取消。 */
            override fun getSize(): Long = synchronized(monitor) { awaitBytes(0); totalBytes }

            /** 从已落盘区间读取。@param position 偏移 @param buffer 输出 @param offset 起点 @param count 长度 @return 实读字节数或 -1。@throws IOException 读取失败。 */
            override fun readAt(position: Long, buffer: ByteArray, offset: Int, count: Int): Int = synchronized(monitor) {
                if (count == 0) return 0
                if (totalBytes >= 0 && position >= totalBytes) return -1
                awaitBytes(position)
                if (position >= written) return -1
                input.seek(position)
                input.read(buffer, offset, minOf(count.toLong(), written - position).toInt())
            }

            /** 释放当前读取游标，保留后台传输。@return Unit。@throws IOException 关闭失败。 */
            override fun close() = synchronized(monitor) {
                closed = true
                monitor.notifyAll()
                input.close()
            }
        }
    }
}
