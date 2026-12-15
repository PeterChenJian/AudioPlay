// CacheProgressView.kt v1.8.0 | author: Peter | copyright (c) 2026 Peter
// created: 2026-12-14T17:35:00+08:00
// updated: 2026-12-15T16:10:04+08:00
// desc: 绘制单章圆形进度，恢复 1.4.0 的下载动画显示，迁入 PPlayer 包。

package net.tech30.pplayer

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View

class CacheProgressView(context: Context, attrs: AttributeSet) : View(context, attrs) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val arc = RectF()
    private val density = resources.displayMetrics.density
    private val accent = resources.getColor(R.color.accent)
    private val track = resources.getColor(R.color.divider)
    private val foreground = resources.getColor(R.color.text_primary)
    private var percent = -1
    private var label = ""

    /**
     * 更新数值环和无障碍说明。
     * @param value 当前下载百分比，缓存文件发布之前最多显示 99
     */
    fun showPercent(value: Int) {
        if (percent == value) return
        percent = value
        label = context.getString(R.string.online_cache_percent, value)
        contentDescription = context.getString(R.string.online_cache_accessibility, label)
        invalidate()
    }

    /**
     * 绘制细底环、下载弧和居中的百分比。
     * @param canvas 当前行的绘制画布
     */
    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (percent < 0) return
        val centerX = width / 2f
        val centerY = height / 2f
        val radius = minOf(centerX, centerY) - 2f * density
        if (radius <= 0f) return
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 2f * density
        paint.strokeCap = Paint.Cap.ROUND
        paint.color = track
        canvas.drawCircle(centerX, centerY, radius, paint)
        if (percent > 0) {
            arc.set(centerX - radius, centerY - radius, centerX + radius, centerY + radius)
            paint.color = accent
            canvas.drawArc(arc, -90f, percent * 3.6f, false, paint)
        }
        paint.style = Paint.Style.FILL
        paint.color = foreground
        paint.textAlign = Paint.Align.CENTER
        paint.textSize = 10f * density
        canvas.drawText(label, centerX, centerY - (paint.ascent() + paint.descent()) / 2f, paint)
    }
}

/**
 * 在共享章节行切换确定进度与未知大小的进度动画。
 * @param row 要更新的曲目行
 * @param active 当前章节的下载尝试，空值隐藏进度
 */
fun bindCacheProgress(row: View, active: ChapterCache.Active?) {
    val ring = row.findViewById<CacheProgressView>(R.id.trackCacheProgress)
    val percent = active?.percent
    ring.visibility = if (percent == null) View.GONE else View.VISIBLE
    if (percent != null) ring.showPercent(percent)
    row.findViewById<View>(R.id.trackCacheSpinner).visibility =
        if (active != null && !active.retrying && percent == null) View.VISIBLE else View.GONE
}
