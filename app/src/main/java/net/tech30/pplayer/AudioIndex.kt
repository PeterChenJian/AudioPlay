// AudioIndex.kt v1.9.9 | author: Peter | copyright (c) 2026 Peter
// created: 2026-12-13T15:00+08:00
// updated: 2026-12-17T09:07:48+08:00
// desc: 使用带目录去重的迭代遍历，逐个发送候选音频并允许取消。

package net.tech30.pplayer

import android.content.Context
import android.database.Cursor
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import android.provider.MediaStore
import java.util.Locale

/**
 * SAF 相关的只读辅助：把 content URI 变成可显示的标题，以及递归展开目录。
 *
 * 全程走 DocumentsContract，不申请存储权限（Android 13+ 无需 READ_MEDIA_*）；
 * 拿不到元数据时退化成 URI 末段，绝不抛给调用方。
 */
object AudioIndex {

    private val AUDIO_EXT = setOf("mp3", "wav", "ogg", "oga", "m4a", "aac", "flac", "opus", "amr", "weba")

    /**
     * 该 URI 是否像音频文件。目录返回 false（由 listFiles 递归处理）。
     *
     * 判定顺序是 MIME 优先、后缀兜底：DocumentsProvider 报得出 audio 类型时直接采信，
     * 只有 MIME 缺失、或报成 octet-stream 这种未知类型时才看后缀。后缀检查也不再只看最后一段，
     * 而是逐段比对——`xxx.mflac0.flac` 这类「伪装后缀」两种口径都能命中，
     * 但真正能不能播由 [DecoderProbe] 实读决定，这里只负责别把非音频收进来。
     *
     * @param uri 待判定的 URI
     * @return 看起来是音频返回 true
     */
    fun looksLikeAudio(uri: Uri): Boolean = looksLikeAudio(null, uri)

    /**
     * 带 MIME 的判定重载。
     *
     * @param context 有 context 时才去查 MIME；没有则退化为纯后缀判断
     * @param uri 待判定的 URI
     * @return 看起来是音频返回 true
     */
    fun looksLikeAudio(context: Context?, uri: Uri): Boolean {
        val mime = mimeType(context, uri)
        if (mime.startsWith("audio/")) return true
        // MIME 明确指向别的类型时不再靠后缀翻案，避免把 .flac 结尾的视频/压缩包收进来
        if (mime.isNotEmpty() && mime != "application/octet-stream" && !mime.startsWith("audio/")) return false
        val name = displayName(uri, context).lowercase(Locale.ROOT)
        return name.substringAfterLast('.', "").let { it in AUDIO_EXT } ||
            name.split('.').any { it in AUDIO_EXT }
    }

    /**
     * 读取 URI 的 MIME 类型。
     *
     * @param context 为空时直接返回空串（调用方按「未知」处理）
     * @param uri 目标 URI
     * @return MIME 字符串；取不到返回空串
     */
    fun mimeType(context: Context?, uri: Uri): String {
        if (context == null) return ""
        return try {
            context.contentResolver.getType(uri) ?: ""
        } catch (e: Exception) {
            ""
        }
    }

/**
     * 取可展示的文件名：优先 MediaStore 的 DISPLAY_NAME，退回 URI 末段并去掉 URL 编码。
     *
     * @param uri 音频文件或目录的 content URI
     * @param context 可为 null；为 null 时不查 MediaStore，只做 URI 解析
     * @return 展示用名称，实在取不到返回 "unknown"
     */
    fun displayName(uri: Uri, context: Context? = null): String {
        // 1) OpenableColumns.DISPLAY_NAME（绝大多数 DocumentsProvider 支持）
        try {
            val cursor = context?.contentResolver?.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            cursor?.use {
                if (it.moveToFirst() && !it.isNull(0)) return it.getString(0)
            }
        } catch (e: Exception) {
            // 落到下面的兜底
        }
        // 2) MediaStore
        try {
            val projection = arrayOf(MediaStore.Audio.Media.TITLE)
            val cursor: Cursor? = context?.contentResolver?.query(uri, projection, null, null, null)
            cursor?.use {
                if (it.moveToFirst() && !it.isNull(0)) return it.getString(0)
            }
        } catch (e: Exception) {
            // 落到下面的兜底
        }
        val tail = uri.lastPathSegment ?: uri.toString()
        return tail.substringAfterLast('/')
    }

    /**
     * 按提供方与文档编号识别同一文件，兼容单选、父目录和子目录的不同授权 URI。
     * @param uri 本地媒体地址
     * @return 稳定来源键，非文档地址回退到原 URI，无异常
     */
    fun sourceKey(uri: Uri): String = runCatching {
        "doc:${uri.authority}:${DocumentsContract.getDocumentId(uri)}"
    }.getOrElse { uri.toString() }

    /**
     * 在后台按层扫描目录，每次仅持有一个游标。独立的坏目录不影响其他目录。
     * @param context 应用上下文
     * @param tree 用户授权的树
     * @param signal 停止查询的取消信号
     * @param found 接收候选 URI 与文件名
     * @param failed 记录无法访问的目录
     * @return Unit，取消或读失败时释放游标
     * @throws IllegalArgumentException 根地址不是有效的目录
     */
    fun scan(context: Context, tree: Uri, signal: android.os.CancellationSignal,
             found: (Uri, String?) -> Unit, failed: () -> Unit) {
        val pending = java.util.ArrayDeque<String>()
        val visited = HashSet<String>()
        pending.add(DocumentsContract.getTreeDocumentId(tree))
        val columns = arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_MIME_TYPE, DocumentsContract.Document.COLUMN_DISPLAY_NAME)
        while (pending.isNotEmpty() && !signal.isCanceled) {
            val parent = pending.removeFirst()
            if (!visited.add(parent)) continue
            try {
                val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, parent)
                context.contentResolver.query(children, columns, null, null, null, signal)?.use { cursor ->
                    val id = cursor.getColumnIndexOrThrow(columns[0])
                    val type = cursor.getColumnIndexOrThrow(columns[1])
                    val label = cursor.getColumnIndex(columns[2])
                    while (!signal.isCanceled && cursor.moveToNext()) {
                        val child = cursor.getString(id) ?: continue
                        val mime = cursor.getString(type).orEmpty()
                        if (mime == DocumentsContract.Document.MIME_TYPE_DIR) {
                            pending.add(child)
                            continue
                        }
                        val name = if (label >= 0) cursor.getString(label) else null
                        val candidate = name ?: child
                        if (mime.startsWith("audio/") || DecoderProbe.hasProtectedSuffix(candidate) ||
                            candidate.substringAfterLast('.', "").lowercase(Locale.ROOT) in AUDIO_EXT) {
                            found(DocumentsContract.buildDocumentUriUsingTree(tree, child), name)
                        }
                    }
                } ?: failed()
            } catch (_: Exception) {
                if (!signal.isCanceled) failed()
            }
        }
    }

    /** 读取时长（毫秒）；失败返回 0，不抛。 */
    fun durationMs(context: Context, uri: Uri): Long = try {
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(context, uri)
            retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
        } finally {
            try {
                retriever.release()
            } catch (ignored: Exception) {
            }
        }
    } catch (e: Exception) {
        0L
    }

}
