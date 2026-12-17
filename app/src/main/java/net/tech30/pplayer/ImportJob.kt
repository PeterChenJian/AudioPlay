// ImportJob.kt v1.9.9 | author: Peter | copyright (c) 2026 Peter
// created: 2026-12-17T09:10:25+08:00
// updated: 2026-12-17T09:15:30+08:00
// desc: 在后台一次建立来源索引，按批次提交并报告扫描、取消和剩余时间。

package net.tech30.pplayer

import android.content.Context
import android.net.Uri
import android.os.CancellationSignal
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/** 应用级导入，界面重建时只重新连接观察者。 */
object ImportJob {
    private val main = Handler(Looper.getMainLooper())
    private var active: CancellationSignal? = null
    var observer: ((String, Boolean, Boolean, Int, Int, Int, String) -> Unit)? = null

    /** 停止扫描并丢弃未提交批次。返回 Unit，无异常。 */
    fun cancel() { active?.cancel() }

    /**
     * 后台扫描和探测，在主线程分批提交到固定的列表。
     * @param context 应用上下文
     * @param tree 已授权的目录，单选和多选时为空
     * @param files 直接选择的文件
     * @return Unit，授权或读取失败计入跳过数。
     */
    fun start(context: Context, tree: Uri?, files: List<Uri>) {
        if (active != null) return
        val library = Library.get(context)
        val target = library.currentId
        val original = library.current.tracks.toList()
        val signal = CancellationSignal()
        active = signal
        val queue = LinkedBlockingQueue<Pair<Uri, String?>>()
        val total = AtomicInteger()
        val errors = AtomicInteger()
        val scanning = java.util.concurrent.atomic.AtomicBoolean(true)
        val start = SystemClock.elapsedRealtime()
        observer?.invoke(target, false, false, 0, 0, 0, context.getString(R.string.scanning))
        Thread {
            try {
                for (uri in tree?.let { listOf(it) } ?: files) {
                    if (signal.isCanceled) break
                    runCatching { context.contentResolver.takePersistableUriPermission(uri, android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION) }
                    if (tree == null) {
                        total.incrementAndGet()
                        queue.add(uri to null)
                    } else AudioIndex.scan(context, tree, signal, { doc, name ->
                        total.incrementAndGet()
                        queue.add(doc to name)
                    }, { errors.incrementAndGet() })
                }
            } catch (_: Exception) {
                if (!signal.isCanceled) errors.incrementAndGet()
            } finally { scanning.set(false) }
        }.start()
        Thread {
            val seen = original.mapNotNullTo(HashSet()) { it.uri?.let(AudioIndex::sourceKey) }
            val batch = mutableListOf<Track>()
            var processed = 0
            var duplicates = 0
            var added = 0
            var last = start
            while (true) {
                val item = if (signal.isCanceled) null else queue.poll(100, TimeUnit.MILLISECONDS)
                if (item != null) {
                    val (uri, label) = item
                    try {
                        val key = AudioIndex.sourceKey(uri)
                        if (key in seen) duplicates++ else {
                            val name = label ?: AudioIndex.displayName(uri, context)
                            if (DecoderProbe.probe(context, uri, name) == DecoderProbe.Result.AUDIO) {
                                seen.add(key)
                                batch.add(Track(name, uri))
                            } else errors.incrementAndGet()
                        }
                    } catch (_: Exception) { errors.incrementAndGet() }
                    processed++
                }
                val now = SystemClock.elapsedRealtime()
                val busy = scanning.get()
                val done = signal.isCanceled || (!busy && queue.isEmpty())
                if (!done && now - last < 220 && (added > 0 || batch.isEmpty())) continue
                last = now
                val count = total.get()
                val commit = java.util.concurrent.FutureTask<Unit> {
                    if (library.playlist(target) == null) signal.cancel()
                    val changed = if (signal.isCanceled || batch.isEmpty()) 0 else library.appendImported(target, batch)
                    added += changed
                    val summary = listOf(R.string.import_added to added, R.string.import_duplicates to duplicates,
                        R.string.import_skipped to errors.get()).joinToString(" · ") { context.getString(it.first) + " " + it.second }
                    if (done) active = null
                    observer?.invoke(target, changed > 0, done, if (busy) 0 else count, processed,
                        ((now - start) * (count - processed) / processed.coerceAtLeast(1) / 1000).toInt(),
                        if (done) context.getString(if (signal.isCanceled) R.string.import_cancelled else R.string.import_done) + " · " + summary
                        else if (busy) context.getString(R.string.scanning) + " " + context.getString(R.string.import_found) + " " + count + "\n" + summary
                        else summary)
                }
                main.post(commit)
                commit.get()
                batch.clear()
                if (done) break
            }
        }.start()
    }
}
