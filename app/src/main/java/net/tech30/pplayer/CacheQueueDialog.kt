// CacheQueueDialog.kt v1.8.0 | author: Peter | copyright (c) 2026 Peter
// created: 2026-12-14T17:34:00+08:00
// updated: 2026-12-15T16:10:04+08:00
// desc: 在缓存任务列表中仅重试用户点选的单章，迁入 PPlayer 包。

package net.tech30.pplayer

import android.app.Activity
import android.app.AlertDialog
import android.content.DialogInterface
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.InsetDrawable
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import android.widget.Toast

class CacheQueueDialog(private val activity: Activity) {
    private var dialog: AlertDialog? = null
    private val density = activity.resources.displayMetrics.density
    private val summary = TextView(activity).apply {
        @Suppress("DEPRECATION")
        setTextColor(resources.getColor(R.color.text_secondary))
        val inset = (20 * density).toInt()
        setPadding(inset, 0, inset, (8 * density).toInt())
    }
    private val list = ListView(activity).apply {
        divider = ColorDrawable(Color.TRANSPARENT)
        dividerHeight = (2 * density).toInt()
    }
    private var jobs = emptyList<ChapterCache.Job>()
    private val adapter = object : BaseAdapter() {
        /** @return 当前缓存列表中的任务数 */
        override fun getCount(): Int = jobs.size

        /** @param position 任务位置 @return 此位置的任务 */
        override fun getItem(position: Int): ChapterCache.Job = jobs[position]

        /** @param position 任务位置 @return 当前快照中的行 ID */
        override fun getItemId(position: Int): Long = position.toLong()

        /**
         * 复用曲目行的标题、副标题和进度控件，展示缓存任务。
         * @param position 任务位置
         * @param convertView 可复用的列表行
         * @param parent 承载行的列表
         * @return 只允许重试该章的任务行，无额外异常
         */
        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val row = convertView ?: LayoutInflater.from(activity).inflate(R.layout.item_track, parent, false)
            val job = getItem(position)
            row.tag = job
            row.findViewById<TextView>(R.id.trackTitle).text = job.episode.bookTitle?.let {
                activity.getString(R.string.online_track_title, it, job.episode.number)
            } ?: activity.getString(R.string.online_chapter, job.episode.number)
            row.findViewById<View>(R.id.trackCacheSlot).visibility = View.VISIBLE
            row.findViewById<View>(R.id.nowPlayingIcon).visibility = View.GONE
            row.findViewById<Button>(R.id.trackCacheButton).apply {
                val failed = job.state == ChapterCache.State.FAILED
                visibility = if (failed) View.VISIBLE else View.GONE
                setText(R.string.online_cache_retry)
                setOnClickListener(if (failed) View.OnClickListener {
                    if (!ChapterCache.download(activity, job.episode) && ChapterCache.isCoolingDown(activity)) {
                        Toast.makeText(activity, R.string.online_cache_cooldown, Toast.LENGTH_SHORT).show()
                    }
                } else null)
            }
            bindJob(row, job)
            return row
        }
    }

    /** 打开缓存列表弹窗，关闭弹窗时继续执行后台队列。 */
    fun show() {
        if (dialog?.isShowing == true) return
        val content = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            addView(summary)
            addView(list, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        list.adapter = adapter
        val window = AlertDialog.Builder(activity)
            .setTitle(R.string.online_cache_list)
            .setView(content)
            .setNegativeButton(R.string.online_cache_close, null)
            .setPositiveButton(R.string.online_cache_pause, null)
            .setNeutralButton(R.string.online_cache_cancel, null)
            .create()
        window.setOnDismissListener {
            content.removeAllViews()
            dialog = null
        }
        dialog = window
        window.show()
        val background = GradientDrawable().apply {
            @Suppress("DEPRECATION")
            setColor(activity.resources.getColor(R.color.surface_container_high))
            cornerRadius = 8 * density
        }
        window.window?.setBackgroundDrawable(InsetDrawable(background, (16 * density).toInt(), 0, (16 * density).toInt(), 0))
        window.getButton(DialogInterface.BUTTON_POSITIVE).setOnClickListener {
            if (ChapterCache.progress?.paused == true) {
                if (!ChapterCache.resume(activity)) {
                    Toast.makeText(activity, R.string.online_cache_cooldown, Toast.LENGTH_SHORT).show()
                }
            } else {
                ChapterCache.pause()
            }
        }
        window.getButton(DialogInterface.BUTTON_NEUTRAL).setOnClickListener { ChapterCache.cancel() }
        refresh()
    }

    /** 关闭页面销毁时仍打开的缓存弹窗。 */
    fun dismiss() {
        dialog?.dismiss()
    }

    /** 刷新任务快照、概况和可用操作。 */
    fun refresh() {
        val window = dialog ?: return
        jobs = ChapterCache.queue()
        adapter.notifyDataSetChanged()
        list.visibility = if (jobs.isEmpty()) View.GONE else View.VISIBLE
        list.layoutParams = list.layoutParams.apply {
            height = minOf((62 * jobs.size.coerceAtMost(5) * density).toInt(), activity.resources.displayMetrics.heightPixels / 2)
        }
        val progress = ChapterCache.progress
        summary.text = cacheSummary(activity, progress) ?: activity.getString(R.string.online_cache_list_empty)
        val canControl = progress != null && (progress.paused || progress.running)
        window.getButton(DialogInterface.BUTTON_NEUTRAL).visibility = if (canControl) View.VISIBLE else View.GONE
        window.getButton(DialogInterface.BUTTON_POSITIVE).apply {
            visibility = if (canControl) View.VISIBLE else View.GONE
            setText(if (progress?.paused == true) R.string.online_cache_resume else R.string.online_cache_pause)
        }
    }

    /**
     * 只更新当前可见的下载任务，避免进度变化时重建整个列表。
     * @param episode 进度变化的章节
     */
    fun updateProgress(episode: OnlineEpisode) {
        if (dialog?.isShowing != true) return
        for (index in 0 until list.childCount) {
            val row = list.getChildAt(index)
            val job = row.tag as? ChapterCache.Job ?: continue
            if (job.episode == episode) {
                bindJob(row, job)
                return
            }
        }
    }

    /**
     * 绑定缓存队列行的状态及圆形进度。
     * @param row 要更新的曲目行
     * @param job 该行的缓存任务
     */
    private fun bindJob(row: View, job: ChapterCache.Job) {
        val active = ChapterCache.active?.takeIf { it.episode == job.episode }
        val label = when (job.state) {
            ChapterCache.State.CACHED -> R.string.online_cached
            ChapterCache.State.FAILED -> R.string.online_cache_failed
            ChapterCache.State.CANCELLED -> R.string.online_cache_task_cancelled
            ChapterCache.State.WAITING -> when {
                active?.retrying == true -> R.string.online_cache_retrying
                active != null -> R.string.online_cache_downloading
                ChapterCache.progress?.paused == true -> R.string.online_cache_paused
                else -> R.string.online_cache_pending
            }
        }
        val subtitle = row.findViewById<TextView>(R.id.trackSubtitle)
        val text = activity.getString(label)
        if (subtitle.text != text) subtitle.text = text
        bindCacheProgress(row, active)
    }
}

/**
 * 格式化缓存列表和书籍页面共用的任务汇总。
 * @param activity 用于格式化界面文案
 * @param progress 当前缓存列表汇总，空值表示列表为空
 * @return 当前汇总和错误原因；无任务时返回 null
 */
fun cacheSummary(activity: Activity, progress: ChapterCache.Progress?): String? {
    if (progress == null) return null
    val summary = when {
        progress.paused -> activity.getString(R.string.online_cache_paused_summary, progress.finished, progress.total)
        progress.running -> activity.getString(R.string.online_cache_progress,
            progress.finished + progress.failed, progress.total, progress.failed)
        progress.cancelled -> activity.getString(R.string.online_cache_cancelled, progress.finished)
        else -> activity.getString(R.string.online_cache_summary, progress.finished, progress.total, progress.failed)
    }
    return summary + (progress.error?.let { "\n" + activity.getString(it) } ?: "")
}
