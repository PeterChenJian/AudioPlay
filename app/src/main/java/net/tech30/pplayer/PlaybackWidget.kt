// PlaybackWidget.kt v1.8.4 | author: Peter | copyright (c) 2026 Peter
// created: 2026-12-15T15:03:55+08:00
// updated: 2026-12-15T16:49:16+08:00
// desc: 同步紧凑组件的播放状态并绑定五秒快进、后退按钮。

package net.tech30.pplayer

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.widget.RemoteViews
import java.util.Locale

/** 由应用和桌面共同读取的本地续播信息。 */
internal data class PlaybackResume(val tracks: List<Track>, val index: Int, val position: Int, val duration: Int) {
    companion object {
        /**
         * 按稳定标识匹配上次曲目，关闭在线功能后不读取书籍队列。
         * @param context 应用、组件或服务上下文
         * @return 匹配的曲目及进度，失效时回到本地队首，无额外异常
         */
        fun read(context: Context): PlaybackResume {
            val saved = context.getSharedPreferences("playback_resume", Context.MODE_PRIVATE)
            val book = saved.getInt("book", 0)
            val local = Library.get(context).current.sortedTracks()
            val tracks = if (book > 0 && StoryAccess.enabled(context))
                readOnlineQueue(context).filter { it.online?.bookId == book } else local
            val key = saved.getString("key", null)
            val index = tracks.indexOfFirst { it.key == key }
            if (index < 0) return PlaybackResume(local, 0, 0, 0)
            return PlaybackResume(tracks, index, saved.getInt("position", 0), saved.getInt("duration", 0))
        }
    }
}

class PlaybackWidget : AppWidgetProvider() {
    /**
     * 新增或重建组件时，优先使用当前播放快照，不启动解码器。
     * @param context 接收广播的上下文
     * @param appWidgetManager 系统组件管理器
     * @param appWidgetIds 本次需要更新的实例
     * @return Unit，无额外异常
     */
    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        val state = latest ?: PlaybackResume.read(context).let {
            State(it.tracks.getOrNull(it.index), it.position, it.duration, false)
        }
        appWidgetManager.updateAppWidget(appWidgetIds, render(context, state))
    }

    private data class State(val track: Track?, val position: Int, val duration: Int, val playing: Boolean)

    companion object {
        private var latest: State? = null

        /**
         * 保留不持有服务引用的内存快照，仅向存在的组件发送更新。
         * @param service 当前播放服务
         * @param playing 是否处于播放或缓冲状态
         * @return Unit，无额外异常
         */
        fun sync(service: PlaybackService, playing: Boolean) {
            val state = State(service.currentTrack, service.positionMs, service.durationMs, playing)
            latest = state
            val manager = AppWidgetManager.getInstance(service)
            val ids = manager.getAppWidgetIds(ComponentName(service, PlaybackWidget::class.java))
            if (ids.isNotEmpty()) manager.updateAppWidget(ids, render(service, state))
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

        /**
         * 格式化总分钟与秒数，兼容长篇章节。
         * @param millis 非负毫秒数
         * @return 分秒文本，无额外异常
         */
        private fun time(millis: Int): String =
            String.format(Locale.ROOT, "%02d:%02d", millis / 60000, millis / 1000 % 60)

        /**
         * 按播放器语言绑定标题、进度和五键播控，空列表引导用户打开应用。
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
                setTextViewText(R.id.widgetTime, time(state.position) + " / " + time(state.duration))
                setProgressBar(R.id.widgetProgress, state.duration.coerceAtLeast(1), state.position, false)
                setImageViewResource(R.id.widgetToggle, if (state.playing) R.drawable.ic_pause else R.drawable.ic_play)
                setContentDescription(R.id.widgetToggle, ui.getString(if (state.playing) R.string.pause else R.string.play))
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
