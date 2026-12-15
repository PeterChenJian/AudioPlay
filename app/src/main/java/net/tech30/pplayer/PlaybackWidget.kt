// PlaybackWidget.kt v1.9.5 | author: Peter | copyright (c) 2026 Peter
// created: 2026-12-15T15:03:55+08:00
// updated: 2026-12-15T22:50:35+08:00
// desc: 同步服务加载状态，显示旋转进度条的同时保留中央按钮的取消操作。

package net.tech30.pplayer

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.widget.RemoteViews
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Handler
import android.os.Looper
import java.util.concurrent.Executors

/** 由应用和桌面共同读取的本地续播信息。 */
internal data class PlaybackResume(
    val tracks: List<Track>, val index: Int, val position: Int, val duration: Int,
    val list: String, val playing: Boolean = false, val mode: RepeatMode = RepeatMode.OFF, val speed: Float = 1f,
) {
    companion object {
        /**
         * 将旧全局记录归入最后的本地列表或书籍，按曲目标识重新匹配排序后的队列。
         * @param context 应用上下文
         * @param requested 指定列表，默认读取当前列表
         * @param source 已有队列，组件冷启动时从库中重建
         * @return 列表记录，曲目失效时停在首项，无额外异常
         */
        fun read(context: Context, requested: String? = null, source: List<Track>? = null): PlaybackResume {
            val prefs = context.getSharedPreferences("playback_resume", Context.MODE_PRIVATE)
            val local = Library.get(context).current
            val oldBook = prefs.getInt("book", 0)
            val legacy = if (oldBook > 0) "book:$oldBook" else local.id
            var id = requested ?: prefs.getString("active", legacy) ?: legacy
            val book = id.takeIf { it.startsWith("book:") }?.substringAfter(':')?.toIntOrNull()
            val online = if (book != null && StoryAccess.enabled(context))
                source ?: readOnlineQueue(context).filter { it.online?.bookId == book } else null
            if (requested == null && online.isNullOrEmpty()) id = local.id
            val tracks = if (id.startsWith("book:")) online.orEmpty() else source ?: local.sortedTracks()
            val record = runCatching { org.json.JSONObject(prefs.getString("record:$id", "{}") ?: "{}") }
                .getOrElse { org.json.JSONObject() }
            val migrate = !prefs.contains("active") && id == legacy
            val key = if (migrate) prefs.getString("key", null) else record.optString("key")
            val index = tracks.indexOfFirst { it.key == key }
            val mode = RepeatMode.values().firstOrNull { it.name == record.optString("mode") } ?: RepeatMode.OFF
            val speed = record.optDouble("speed", 1.0).toFloat().coerceIn(0.5f, 2f)
            if (index < 0) return PlaybackResume(tracks, 0, 0, 0, id, mode = mode, speed = speed)
            return PlaybackResume(tracks, index,
                if (migrate) prefs.getInt("position", 0) else record.optInt("position"),
                if (migrate) prefs.getInt("duration", 0) else record.optInt("duration"),
                id, record.optBoolean("playing"), mode, speed)
        }
    }
}

class PlaybackWidget : AppWidgetProvider() {
    /**
     * 新增或重建组件时，恢复曲名并异步读取本地封面。
     * @param context 接收广播的上下文
     * @param appWidgetManager 系统组件管理器
     * @param appWidgetIds 本次需要更新的实例
     * @return Unit，无额外异常
     */
    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        val state = latest ?: PlaybackResume.read(context).let {
            State(it.tracks.getOrNull(it.index), false)
        }
        latest = state
        update(context, appWidgetManager, appWidgetIds, state)
    }

    private data class State(val track: Track?, val playing: Boolean, val loading: Boolean = false)

    companion object {
        private var latest: State? = null

        /**
         * 保留标题与播控状态，在已添加组件时同步封面。
         * @param service 当前播放服务
         * @param playing 是否处于播放或缓冲状态
         * @return Unit，无额外异常
         */
        fun sync(service: PlaybackService, playing: Boolean) {
            val state = State(service.currentTrack, playing, playing && service.isLoading)
            latest = state
            val manager = AppWidgetManager.getInstance(service)
            val ids = manager.getAppWidgetIds(ComponentName(service, PlaybackWidget::class.java))
            if (ids.isNotEmpty()) update(service, manager, ids, state)
        }

        /**
         * 生成桌面播控的显式不可变意图，支持从后台唤起播放。
         * @param context 创建意图的应用上下文
         * @param action 播放服务支持的操作
         * @return 对应操作的 PendingIntent，无额外异常
         */
        private fun control(context: Context, action: String): PendingIntent {
            val intent = Intent(context, PlaybackService::class.java).setAction(action)
            return if (Build.VERSION.SDK_INT >= 26)
                PendingIntent.getForegroundService(context, 1, intent, PendingIntent.FLAG_IMMUTABLE)
            else PendingIntent.getService(context, 1, intent, PendingIntent.FLAG_IMMUTABLE)
        }

        private val artworkWorker = Executors.newSingleThreadExecutor()
        private val main = Handler(Looper.getMainLooper())
        private var artworkUri: Uri? = null
        private var artwork: Bitmap? = null

        /**
         * 先显示当前封面或插画，切歌时在后台读取新封面，丢弃过期结果。
         * @param context 组件或服务上下文
         * @param manager 桌面组件管理器
         * @param ids 需要刷新的组件编号
         * @param state 当前曲目和播放状态
         * @return Unit，封面不可用时保留插画，无额外异常
         */
        private fun update(context: Context, manager: AppWidgetManager, ids: IntArray, state: State) {
            val uri = state.track?.uri?.takeIf { it.scheme == "content" || it.scheme == "file" }
            val changed = uri != artworkUri
            if (changed) {
                artworkUri = uri
                artwork = null
            }
            manager.updateAppWidget(ids, render(context, state))
            if (!changed || uri == null) return
            val app = context.applicationContext
            artworkWorker.execute {
                val bitmap = readCover(app, uri) ?: return@execute
                main.post {
                    val current = latest ?: return@post
                    if (artworkUri == uri) {
                        artwork = bitmap
                        manager.updateAppWidget(ComponentName(app, PlaybackWidget::class.java), render(app, current))
                    }
                }
            }
        }

        /**
         * 降采样音频内嵌封面，居中裁成与组件相同圆角的方图。
         * @param context 应用上下文
         * @param uri 本地音频地址
         * @return 小尺寸封面，缺图、权限失效或解码异常时返回 null
         */
        private fun readCover(context: Context, uri: Uri): Bitmap? {
            try {
                val reader = MediaMetadataRetriever()
                val bytes = try {
                    reader.setDataSource(context, uri)
                    reader.embeddedPicture ?: return null
                } finally {
                    reader.release()
                }
                val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
                while (maxOf(options.outWidth, options.outHeight) / options.inSampleSize > 512) {
                    options.inSampleSize *= 2
                }
                options.inJustDecodeBounds = false
                val source = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options) ?: return null
                val side = minOf(source.width, source.height)
                val x = (source.width - side) / 2
                val y = (source.height - side) / 2
                val result = Bitmap.createBitmap(192, 192, Bitmap.Config.ARGB_8888)
                val bounds = RectF(0f, 0f, 192f, 192f)
                val canvas = Canvas(result)
                canvas.clipPath(Path().apply {
                    addRoundRect(bounds, floatArrayOf(56f,56f,17f,17f,17f,17f,56f,56f), Path.Direction.CW)
                })
                canvas.drawBitmap(source, Rect(x, y, x + side, y + side), bounds, Paint(Paint.FILTER_BITMAP_FLAG))
                return result
            } catch (_: Exception) {
                return null
            }
        }

        /**
         * 按播放器语言绑定方形封面、标题和五键播控，空列表引导用户打开应用。
         * @param context 组件或播放服务上下文
         * @param state 当前播放快照
         * @return 可供桌面启动器展示的 RemoteViews，无额外异常
         */
        private fun render(context: Context, state: State): RemoteViews {
            val ui = if (Build.VERSION.SDK_INT >= 33) {
                val locales = context.getSystemService(android.app.LocaleManager::class.java).applicationLocales
                if (locales.isEmpty) context else context.createConfigurationContext(
                    android.content.res.Configuration().apply { setLocales(locales) }
                )
            } else AppLanguage.wrap(context)
            val open = PendingIntent.getActivity(context, 0,
                Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
                PendingIntent.FLAG_IMMUTABLE)
            return RemoteViews(context.packageName, R.layout.playback_widget).apply {
                setContentDescription(R.id.widgetRewind, ui.getString(R.string.rewind_five))
                setContentDescription(R.id.widgetForward, ui.getString(R.string.forward_five))
                setContentDescription(R.id.widgetPrevious, ui.getString(R.string.previous))
                setContentDescription(R.id.widgetNext, ui.getString(R.string.next))
                setTextViewText(R.id.widgetTitle, state.track?.displayTitle(ui) ?: ui.getString(R.string.empty_list_cannot_play))
                val cover = artwork
                if (cover == null) setImageViewResource(R.id.widgetOpen, R.drawable.widget_cover)
                else setImageViewBitmap(R.id.widgetOpen, cover)
                setViewVisibility(R.id.widgetLoading, if (state.loading) android.view.View.VISIBLE else android.view.View.GONE)
                setImageViewResource(R.id.widgetToggle, when {
                    state.loading -> android.R.color.transparent
                    state.playing -> R.drawable.widget_pause
                    else -> R.drawable.widget_play
                })
                setOnClickPendingIntent(R.id.widgetTitle, open)
                setContentDescription(R.id.widgetToggle, ui.getString(if (state.loading) R.string.play_loading else if (state.playing) R.string.pause else R.string.play))
                setOnClickPendingIntent(R.id.widgetOpen, open)
                for ((view, action) in listOf(
                    R.id.widgetPrevious to PlaybackService.ACTION_PREVIOUS,
                    R.id.widgetRewind to PlaybackService.ACTION_REWIND,
                    R.id.widgetForward to PlaybackService.ACTION_FORWARD,
                    R.id.widgetToggle to PlaybackService.ACTION_TOGGLE,
                    R.id.widgetNext to PlaybackService.ACTION_NEXT,
                )) setOnClickPendingIntent(view, if (state.track == null) open else control(context, action))
            }
        }
    }
}
