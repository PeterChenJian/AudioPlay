// PlayerStage.kt v1.8.1 | author: Peter | copyright (c) 2026 Peter
// created: 2026-12-15T09:37:00+08:00
// updated: 2026-12-15T16:35:26+08:00
// desc: 绘制唱盘和细分频谱，暂停时收回峰值并用黄色区分最高频段。

package net.tech30.pplayer

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.media.audiofx.Visualizer
import android.os.SystemClock
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.widget.FrameLayout
import kotlin.math.*

class PlayerStage(context: Context, attrs: AttributeSet) : FrameLayout(context, attrs) {
    private val prefs = context.getSharedPreferences("stage", Context.MODE_PRIVATE)
    var spectrum = prefs.getBoolean("eq", false)
        private set
    var onSwitch: (() -> Unit)? = null
    private var offset = if (spectrum) 1f else 0f
    private var animator: ValueAnimator? = null
    private var down = 0f
    private var origin = 0f
    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private val density = resources.displayMetrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private var effect: Visualizer? = null
    private var session = 0
    private var running = false
    private val fft = ByteArray(1024)
    private val idle = intArrayOf(16, 12, 11, 8, 12, 12, 8, 7, 6, 9, 10, 11, 6, 6, 9, 11, 12, 7)
    private val levels = FloatArray(idle.size * 2)
    private val peaks = FloatArray(levels.size)
    private var lastFallMs = 0L

    /** 根据所选页面更新辅助功能提示。返回 Unit，无异常。 */
    private fun describePage() {
        contentDescription = context.getString(if (spectrum) R.string.eq_page else R.string.vinyl_page)
    }

    init {
        isClickable = true
        describePage()
    }

    /**
     * 跟随手指横移，松手吸附到目标页。
     * @param event 触摸事件
     * @return 是否消费事件，无异常
     */
    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                animator?.cancel()
                down = event.x
                origin = offset
            }
            MotionEvent.ACTION_MOVE -> {
                offset = (origin + (down - event.x) / width).coerceIn(0f, 1f)
                invalidate()
            }
            MotionEvent.ACTION_UP -> {
                val dx = down - event.x
                if (abs(dx) > max(slop * 2f, width * .12f)) settle(dx > 0)
                else settle(spectrum)
            }
            MotionEvent.ACTION_CANCEL -> settle(spectrum)
        }
        return true
    }

    /** 为无障碍点击提供切页操作。@return 已处理，无异常 */
    override fun performClick(): Boolean {
        super.performClick()
        settle(!spectrum)
        return true
    }

    /**
     * 平滑切页并保存样式。
     * @param eq 是否显示频谱
     * @return Unit，无异常
     */
    private fun settle(eq: Boolean) {
        animator?.cancel()
        spectrum = eq
        prefs.edit().putBoolean("eq", eq).apply()
        describePage()
        animator = ValueAnimator.ofFloat(offset, if (eq) 1f else 0f).apply {
            duration = 210
            addUpdateListener { offset = it.animatedValue as Float; invalidate() }
            start()
        }
        onSwitch?.invoke()
    }

    /**
     * 播放时绑定可见频谱的音频会话，停止时开始回落，恢复时清除旧峰值。
     * @param playing 是否需要动态频谱
     * @param id 已获授权的会话号，零表示不采样
     * @return Unit，无异常，效果器不可用时内部降级
     */
    fun listen(playing: Boolean, id: Int) {
        val next = if (playing && id > 0) id else 0
        if (running == playing && session == next) return
        if (playing && !running) {
            levels.fill(0f)
            peaks.fill(0f)
        }
        if (!playing) lastFallMs = SystemClock.uptimeMillis()
        running = playing
        session = next
        runCatching { effect?.release() }
        effect = null
        if (next != 0) {
            try {
                effect = Visualizer(next)
                effect?.captureSize = fft.size
                effect?.enabled = true
            } catch (_: RuntimeException) {
                runCatching { effect?.release() }
                effect = null
            }
        }
        invalidate()
    }

    /**
     * 绘制相邻两页和当前位置指示器。
     * @param canvas 舞台画布
     * @return Unit，无异常
     */
    override fun dispatchDraw(canvas: Canvas) {
        if (offset < 1f) {
            canvas.save()
            canvas.translate(-width * offset, 0f)
            super.dispatchDraw(canvas)
            canvas.restore()
        }
        if (offset > 0f) {
            canvas.save()
            canvas.translate(width * (1f - offset), 0f)
            canvas.clipRect(0, 0, width, height)
            canvas.drawColor(0xff041414.toInt())
            drawSpectrum(canvas)
            canvas.restore()
        }
        val y = height - 12 * density
        paint.color = 0x55ffffff
        for (i in 0..1) canvas.drawCircle(width / 2f + (i * 14 - 7) * density, y, 3 * density, paint)
        paint.color = if (spectrum) 0xff41ebfa.toInt() else Color.WHITE
        canvas.drawCircle(width / 2f + (offset * 14 - 7) * density, y, 3 * density, paint)
    }

    /**
     * 绘制细分频谱与倒影，最高频段使用黄色，暂停时亮块与峰值同步归零。
     * @param canvas 频谱页画布
     * @return Unit，无异常，采样失败时使用示意波形
     */
    private fun drawSpectrum(canvas: Canvas) {
        val live = running && runCatching { effect?.getFft(fft) == Visualizer.SUCCESS }.getOrDefault(false)
        val now = SystemClock.uptimeMillis()
        val time = now * .004
        // 按实际经过时间回落，最高柱在 240 毫秒内归零。
        val fall = if (running) 0f else (now - lastFallMs) * 21f / 240f
        lastFallMs = now
        var falling = false
        val w = min(width * .92f, height * 1.28f)
        val col = w / levels.size
        val row = w / 80f
        val baseline = height / 2f + row * 14
        var start = 1
        for (i in levels.indices) {
            if (running) {
                // 每列至少分配一个采样点，其余按指数分配，末列覆盖到最高频。
                val end = i + 1 + (fft.size / 2.0 - levels.size)
                    .pow((i + 1.0) / levels.size).roundToInt()
                var power = 0
                if (live) for (bin in start until end) {
                    val re = fft[2 * bin].toInt()
                    val im = fft[2 * bin + 1].toInt()
                    power = max(power, re * re + im * im)
                }
                start = end
                val target = if (live) 1f + 2.2f * ln(1f + power)
                    else idle[i / 2] + (4 * sin(time + i * .4) + 2 * cos(time * 2 - i * .5)).toFloat()
                levels[i] = max(levels[i] - .65f, target.coerceIn(1f, 21f))
                peaks[i] = max(levels[i], peaks[i] - .14f)
            } else {
                levels[i] = (levels[i] - fall).coerceAtLeast(0f)
                peaks[i] = (peaks[i] - fall).coerceAtLeast(0f)
                if (peaks[i] > 0f) falling = true
            }
            val treble = i == levels.lastIndex
            val lit = (levels[i] * 2).roundToInt()
            val peak = (peaks[i] * 2).roundToInt()
            val left = (width - w) / 2 + i * col + col * .08f
            val right = left + col * .84f
            for (j in 0 until 44) {
                val y = baseline - j * row
                paint.color = when {
                    j < lit && treble -> 0xffffdc32.toInt()
                    j < lit -> Color.rgb((255 * j / 20).coerceAtMost(255), min(255, 219 + j * 2), 250)
                    j < peak && treble -> 0xff806914.toInt()
                    j < peak -> 0xff075166.toInt()
                    else -> 0xff09262e.toInt()
                }
                canvas.drawRect(left, y - row * .78f, right, y, paint)
                if (j < 14) {
                    paint.alpha = 42 - j * 3
                    canvas.drawRect(left, baseline + (j + .22f) * row, right, baseline + (j + 1) * row, paint)
                }
            }
        }
        if (running) postInvalidateDelayed(33) else if (falling) postInvalidateOnAnimation()
    }
}
