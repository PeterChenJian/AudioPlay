// AudioIndex.kt v1.8.0 | author: Peter | copyright (c) 2026 Peter
// created: 2026-12-13T15:00+08:00
// updated: 2026-12-15T16:10:04+08:00
// desc: 递归扫描 SAF 目录，将音频和已知加密格式交给导入检测，迁入 PPlayer 包。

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
     * 递归展开一个目录 URI，返回其中的音频文件。
     *
     * 深度与数量都有上限：SAF 目录可能极深或含海量文件，一次抓太多会把主线程
     * 拖到 ANR（本项目踩过）。调用方应在后台线程执行并回投结果。
     */
    fun listAudioInDirectory(context: Context, tree: Uri, maxFiles: Int = 500): List<Uri> {
        val out = ArrayList<Uri>()
        // ACTION_OPEN_DOCUMENT_TREE 返回的是 tree URI，必须用 getTreeDocumentId 取根文档 id；
        // 对它调 getDocumentId() 会抛 IllegalArgumentException。
        val rootDocId = try {
            DocumentsContract.getTreeDocumentId(tree)
        } catch (e: Exception) {
            android.util.Log.w("AudioIndex", "getTreeDocumentId failed for $tree", e)
            return out
        }
        walk(context, tree, rootDocId, out, 0, maxFiles)
        return out
    }

    /**
     * 展开文档树的一层并收集候选音频。
     * @param context 用于访问文档提供方
     * @param tree 用户授权的树 URI
     * @param dirDocId 当前目录文档 ID
     * @param out 候选 URI 的输出列表
     * @param depth 当前递归深度
     * @param maxFiles 全局候选数量上限
     */
    private fun walk(context: Context, tree: Uri, dirDocId: String, out: MutableList<Uri>, depth: Int, maxFiles: Int) {
        if (depth > MAX_DEPTH || out.size >= maxFiles) return
        val children = try {
            DocumentsContract.buildChildDocumentsUriUsingTree(tree, dirDocId)
        } catch (e: Exception) {
            android.util.Log.w("AudioIndex", "buildChildUri failed for $dirDocId", e)
            return
        }
        val columns = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
        )
        var cursor: Cursor? = null
        try {
            cursor = context.contentResolver.query(children, columns, null, null, null)
        } catch (e: Exception) {
            android.util.Log.w("AudioIndex", "query children failed for $children", e)
            return
        }
        if (cursor == null) {
            android.util.Log.w("AudioIndex", "query returned null cursor for $children")
            return
        }
        cursor?.use {
            val idIdx = it.getColumnIndex(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
            val mimeIdx = it.getColumnIndex(DocumentsContract.Document.COLUMN_MIME_TYPE)
            val nameIdx = it.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
            if (idIdx < 0 || mimeIdx < 0) return
            while (it.moveToNext()) {
                if (out.size >= maxFiles) return
                val childId = it.getString(idIdx) ?: continue
                val mime = it.getString(mimeIdx) ?: ""
                val name = if (nameIdx >= 0) it.getString(nameIdx) ?: childId else childId
                val childUri = DocumentsContract.buildDocumentUriUsingTree(tree, childId)
                when {
                    DocumentsContract.Document.MIME_TYPE_DIR == mime ->
                        walk(context, tree, childId, out, depth + 1, maxFiles)
                    mime.startsWith("audio/") || DecoderProbe.hasProtectedSuffix(name) ||
                        looksLikeAudio(context, childUri) -> out.add(childUri)
                }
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

    private const val MAX_DEPTH = 6
}
