// DecoderProbe.kt v1.8.0 | author: Peter | copyright (c) 2026 Peter
// created: 2026-12-14T14:30:00+08:00
// updated: 2026-12-15T16:10:04+08:00
// desc: 检查音频容器、已知加密封装和 Android 轨道加密标记，供导入时过滤，迁入 PPlayer 包。

package net.tech30.pplayer

import android.content.ContentResolver
import android.content.Context
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.os.Build
import java.nio.ByteBuffer
import java.util.concurrent.ConcurrentHashMap

object DecoderProbe {
    enum class Result { AUDIO, ENCRYPTED, UNSUPPORTED }

    private val protectedSuffix = Regex(
        """\.(?:mflac\d*|mflach|mgg[0-9l]*|kgm[a-z0-9]*|kgg|ncm|qmc\d*|qmcflac|qmcogg|tkm|kwm|vpr)(?:\.|$)""",
        RegexOption.IGNORE_CASE,
    )
    private val playFailures = ConcurrentHashMap<String, String>()

    /**
     * 检查文件名是否带有已知加密音频后缀，包括复合后缀。
     * @param name 由文件提供方给出的名称
     * @return 是否存在已知的加密封装后缀
     */
    fun hasProtectedSuffix(name: String): Boolean = protectedSuffix.containsMatchIn(name)

    /**
     * 检查外部音频，调用方应在后台线程运行。
     * @param context 用于通过 SAF 打开文件
     * @param uri 音频文件 URI
     * @param name 文件提供方给出的名称
     * @return 可导入的音频、识别到的加密封装或不可识别文件
     */
    fun probe(context: Context, uri: Uri, name: String): Result {
        if (hasProtectedSuffix(name) || hasProtectedSignature(context.contentResolver, uri)) {
            return Result.ENCRYPTED
        }
        val extractor = MediaExtractor()
        return try {
            extractor.setDataSource(context, uri, null)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N && extractor.drmInitData != null) {
                return Result.ENCRYPTED
            }
            val audioTracks = (0 until extractor.trackCount).filter { index ->
                extractor.getTrackFormat(index).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
            }
            if (audioTracks.isEmpty()) return Result.UNSUPPORTED
            audioTracks.forEach(extractor::selectTrack)
            if (extractor.sampleFlags and MediaExtractor.SAMPLE_FLAG_ENCRYPTED != 0 && extractor.sampleTrackIndex >= 0) {
                Result.ENCRYPTED
            } else {
                Result.AUDIO
            }
        } catch (_: Exception) {
            Result.UNSUPPORTED
        } finally {
            extractor.release()
        }
    }

    /**
     * 在可定位的文件中查找 NCM 文件头或合法的 QMC 加密封装尾部。
     * @param resolver 文件提供方解析器
     * @param uri 待检查的 URI
     * @return 是否发现明确的加密封装标记
     */
    private fun hasProtectedSignature(resolver: ContentResolver, uri: Uri): Boolean {
        return try {
            val descriptor = resolver.openAssetFileDescriptor(uri, "r") ?: return false
            descriptor.createInputStream().use { input ->
                val channel = input.channel
                val start = descriptor.startOffset
                val length = descriptor.declaredLength.takeIf { it >= 0 } ?: (channel.size() - start)
                if (length < 8) return false
                val header = readAt(channel, start, 8)
                if (header != null && String(header, Charsets.US_ASCII) == "CTENFDAM") return true
                val tail = readAt(channel, start + length - 8, 8) ?: return false
                val tag = String(tail, 4, 4, Charsets.US_ASCII)
                if (tag != "STag" && tag != "QTag") return false
                val size = ByteBuffer.wrap(tail).int
                if (size !in 1..8192 || size > length - 8) return false
                val metadata = readAt(channel, start + length - 8 - size, size) ?: return false
                val parts = String(metadata, Charsets.US_ASCII).split(',')
                parts.size == 3 && if (tag == "STag") parts[0].toLongOrNull() != null && parts[1] == "2"
                else parts[1].toLongOrNull() != null && parts[2] == "2"
            }
        } catch (_: Exception) {
            false
        }
    }

    /**
     * 在文件描述符上读取一小段数据。
     * @param channel 可定位的文件通道
     * @param offset 从描述符开头算起的位置
     * @param size 要读取的字节数
     * @return 读完整的数据，提前结束时为 null
     */
    private fun readAt(channel: java.nio.channels.FileChannel, offset: Long, size: Int): ByteArray? {
        val buffer = ByteBuffer.allocate(size)
        while (buffer.hasRemaining()) {
            if (channel.read(buffer, offset + buffer.position()) <= 0) return null
        }
        return buffer.array()
    }

    /**
     * 记录实际播放失败原因。
     * @param title 曲目名称
     * @param reason 列表行的提示文字
     */
    fun markUnplayable(title: String, reason: String) {
        playFailures[title] = reason
    }

    /**
     * 查找此前记录的播放失败原因。
     * @param title 曲目名称
     * @return 当前缓存的提示文字或 null
     */
    fun failureOf(title: String): String? = playFailures[title]
}
