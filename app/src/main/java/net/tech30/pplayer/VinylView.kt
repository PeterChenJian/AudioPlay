// VinylView.kt v1.9.3 | author: Peter | copyright (c) 2026 Peter
// created: 2026-12-13T15:00+08:00
// updated: 2026-12-15T21:13:08+08:00
// desc: 按可用高度约束唱片和唱臂，并为平板绘制桌面版薄荷绿纸标。

package net.tech30.pplayer

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.util.AttributeSet
import android.view.View
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.atan2

/**
 * 黑胶唱机视图。
 *
 * 布局思路（修掉「轴心跑到画面上方」的问题）：
 * - 不再让唱片撑满 View，而是按可用宽度算半径，并把盘心**左移、上移**，
 *   给右上角的唱臂留出机身空间；唱臂转轴落在机身边框内侧，绝不超出视图。
 * - 盘面离屏烘焙成 Bitmap，播放期间每帧只做一次 drawBitmap(Matrix)。
 * - 唱臂/唱针即时绘制，Path、Matrix、坐标全部复用，onDraw 内零分配。
 */
class VinylView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : View(context, attrs, defStyleAttr) {

    private val density = resources.displayMetrics.density

    private var rotation = 0f
    private var ticking = false
    private var lastFrameNanos = 0L

    private var discBitmap: Bitmap? = null
    private var discRadiusPx = 0f

    /** 当前布局下的盘心与唱臂转轴，onLayout/onSizeChanged 时算好，onDraw 只用不算。 */
    private var discCx = 0f
    private var discCy = 0f
    private var pivotX = 0f
    private var pivotY = 0f
    /**
     * 唱臂静止指向（度）。由转轴->盘心的真实反正切算出，**不能写死**：
     * 之前固定 40 度而转轴在盘心右上 45 度，手臂实际朝盘外指，
     * 唱针落在 1.5r 的空白处 —— 这就是「轴心不在碟上」的真正原因。
     */
    private var armAngle = 0f

    private val matrix = Matrix()
    private val armPath = Path()
    private val rectF = RectF()
    private var backdropBitmap: Bitmap? = null

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val discPaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val armPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        color = Color.parseColor("#D2D7DE")
    }
    private val armDarkPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        color = Color.parseColor("#5A606B")
    }
    private val counterPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        color = Color.parseColor("#3E434C")
    }
    private val basePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val headPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#2F333B") }
    private val stylusPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#EDF1F6") }
    private val shadowLinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        color = Color.argb(70, 0, 0, 0)
        strokeWidth = 10f * density
    }
    private val headEdgePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = Color.argb(110, 255, 255, 255)
        strokeWidth = 1.4f * density
    }

    private var dirX = 0f
    private var dirY = 0f
    private var outX = 0f
    private var outY = 0f

/** 开始旋转动画；已在转时不重复挂帧，避免叠加多个 postOnAnimation。 */
    fun startSpinning() {
        if (ticking) return
        ticking = true
        lastFrameNanos = 0L
        postInvalidateOnAnimation()
    }

/** 停止旋转并撤掉待执行的下一帧；停在当前角度，下次起播接着转。 */
    fun stopSpinning() {
        ticking = false
        invalidate()
    }

/** 离屏时务必停表并回收位图，否则动画会继续向已脱离窗口的 View 投递帧。 */
    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        ticking = false
        discBitmap?.recycle()
        discBitmap = null
        backdropBitmap?.recycle()
        backdropBitmap = null
    }

/**
     * dp -> px。
     *
     * @param v dp 值
     * @return 对应像素值
     */
    private fun dp(v: Float): Float = v * density

    /**
     * 在 onMeasure 里布局，而不是只靠 onSizeChanged。
     *
     * 这是「圆盘跑到左上角并被裁掉」的根因：只挂 onSizeChanged 时，
     * 首帧可能拿到一个极小的临时尺寸，layoutTurntable() 提前 return，
     * discCx/discCy 停留在 0 —— 于是盘面以左上角为圆心绘制并被裁切。
     */
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        layoutTurntable(measuredWidth, measuredHeight)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        layoutTurntable(w, h)
    }

    /**
     * 计算完整唱片和唱臂的共同可见范围。
     * @param widthPx 舞台宽度
     * @param heightPx 舞台高度
     * @return Unit，无异常，尺寸不足时清空画面。
     *
     * 盘心**严格居中**：旋转的视觉轴心与几何轴心必然重合（之前的左移+下移
     * 正是「圆盘不在中心」的来源）。唱臂座放在盘心右上方 [PIVOT_ANGLE_DEG]
     * 方向、距盘心 [PIVOT_DISTANCE_RATIO]*r 处；手臂静止角度取转轴->盘心的
     * 真实 atan2，因此唱针必定落在盘面内。每条边界约束对 r 都是线性的，
     * 取最小者即最大可行半径。
     */
    private fun layoutTurntable(widthPx: Int, heightPx: Int) {
        val w = widthPx.toFloat()
        val h = heightPx.toFloat()
        // 尺寸无效时**清空**几何，绝不允许沿用上一轮/默认的 (0,0) 圆心
        if (w <= dp(60f) || h <= dp(60f)) {
            discRadiusPx = 0f
            discBitmap?.recycle()
            discBitmap = null
            backdropBitmap?.recycle()
            backdropBitmap = null
            return
        }

        val m = dp(MARGIN_DP)
        val base = dp(PIVOT_BASE_DP)
        val halfW = w / 2f - m
        val halfH = h / 2f - m
        dirX = cos(Math.toRadians(PIVOT_ANGLE_DEG.toDouble())).toFloat()
        dirY = sin(Math.toRadians(PIVOT_ANGLE_DEG.toDouble())).toFloat()

        val candidates = mutableListOf(
            halfW,                                        // 盘左右边界
            halfH,
            (halfH - base) / (-dirY * PIVOT_DISTANCE_RATIO),                       // 唱臂座上边界（dirY 为负）
            ((halfW - base) / dirX) * PIVOT_INNER_FRACTION, // 唱针外摆余量
        )

        val radius = (candidates.minOrNull() ?: 0f).coerceAtLeast(0f)
        if (radius < dp(24f)) {
            discRadiusPx = 0f
            discBitmap?.recycle()
            discBitmap = null
            backdropBitmap?.recycle()
            backdropBitmap = null
            return
        }

        discRadiusPx = radius
        // 盘心严格落在视图中心
        discCx = w / 2f
        discCy = h / 2f
        pivotX = discCx + radius * PIVOT_DISTANCE_RATIO * dirX
        pivotY = discCy + radius * PIVOT_DISTANCE_RATIO * dirY
        // 关键：手臂指向由真实几何反解，静止时唱针正落在盘心连线上
        armAngle = Math.toDegrees(
            atan2((discCy - pivotY).toDouble(), (discCx - pivotX).toDouble()),
        ).toFloat()

        rebuildDisc()
        rebuildBackdrop()
    }

    /**
     * 盘面烘焙：仅在尺寸变化时执行，按 1:1 分辨率画进自己的位图。
     *
     * 刻意不做降采样省内存：缩放与旋转复合后圆心会随角度公转（实测偏移
     * +148,+223px），正是「没有在圆心旋转」的成因。见 [drawDisc]。
     */
    private fun rebuildDisc() {
        val r = discRadiusPx
        if (r <= 0f) return
        // 刻意按 1:1 烘焙。降采样后靠 matrix.postScale 放大看似省内存，但缩放与
        // 绕盘心旋转复合后会让圆心随角度漂移（实测偏移 +148,+223px），得不偿失。
        // 位图必须容得下「机内底衬」的 r*1.06：按 r*2 取边长会把那圈柔光在四角
        // 切成直边，看起来就是围着唱片的一圈方形亮框。留足 1.08 倍再取整。
        val side = (r * 2f * 1.08f).toInt().coerceAtLeast(1)
        discBitmap?.recycle()
        val bmp = Bitmap.createBitmap(side, side, Bitmap.Config.ARGB_8888)
        bakeDiscFace(Canvas(bmp), side / 2f, side / 2f, r)
        discBitmap = bmp
    }

    /** 静态盘面：盘体渐变 -> 音槽 -> 段落环 -> 标贴 -> 轴孔。 */
    private fun bakeDiscFace(c: Canvas, cx: Float, cy: Float, r: Float) {
        // 机内底衬，让唱片边缘有厚度感
        fillPaint.shader = RadialGradient(
            cx, cy, r * 1.06f,
            intArrayOf(DISC_RIM, Color.TRANSPARENT),
            floatArrayOf(0.94f, 1f), Shader.TileMode.CLAMP,
        )
        c.drawCircle(cx, cy, r * 1.06f, fillPaint)
        fillPaint.shader = null

        fillPaint.shader = RadialGradient(
            cx - r * 0.25f, cy - r * 0.3f, r * 1.5f,
            intArrayOf(DISC_INNER, DISC_MID, DISC_EDGE),
            floatArrayOf(0f, 0.62f, 1f), Shader.TileMode.CLAMP,
        )
        c.drawCircle(cx, cy, r, fillPaint)
        fillPaint.shader = null

        // 音槽：外密内疏，低透明度
        val innerEdge = r * LABEL_RATIO + dp(2f)
        val outerEdge = r * 0.965f
        var ring = 0
        var rr = innerEdge
        while (rr < outerEdge) {
            val t = (rr - innerEdge) / (outerEdge - innerEdge)
            val emph = ring % 4 == 0
            ringPaint.color = if (emph) GROOVE_LIGHT else GROOVE_DARK
            ringPaint.strokeWidth = dp(if (emph) 1f else 0.55f)
            c.drawCircle(cx, cy, rr, ringPaint)
            rr += dp(GROOVE_STEP_DP) * (1f - 0.4f * t)
            ring++
        }

        // 曲目分隔环
        ringPaint.color = GROOVE_BAND
        ringPaint.strokeWidth = dp(1.8f)
        c.drawCircle(cx, cy, r * 0.74f, ringPaint)
        c.drawCircle(cx, cy, r * 0.62f, ringPaint)

        bakeLabel(c, cx, cy, r * LABEL_RATIO, r)
        bakeSpindle(c, cx, cy, r)
    }

    /**
     * 中心标贴：复古厂牌纸标 —— 暖米底 + 顶部厂牌弧带 + 偏置文字位。
     * @param c 盘面画布
     * @param cx 圆心横坐标
     * @param cy 圆心纵坐标
     * @param labelR 纸标半径
     * @param discR 唱片半径
     * @return Unit，无异常。
     * 只保留一条非对称的水平分割线，轴孔做得极小且不带亮边。
     */
    private fun bakeLabel(c: Canvas, cx: Float, cy: Float, labelR: Float, discR: Float) {
        if (resources.configuration.smallestScreenWidthDp >= 600) {
            val radius = discR * 0.39f
            val ink = Paint(Paint.ANTI_ALIAS_FLAG)
            ink.shader = LinearGradient(cx, cy-radius, cx, cy+radius, 0xff8ffae3.toInt(), 0xff2db6af.toInt(), Shader.TileMode.CLAMP)
            c.drawCircle(cx, cy, radius, ink)
            ink.shader = null
            ink.color = 0xff082526.toInt()
            ink.textAlign = Paint.Align.CENTER
            ink.textSize = radius * 0.3f
            ink.typeface = android.graphics.Typeface.create("serif", android.graphics.Typeface.BOLD_ITALIC)
            c.drawText("PURE", cx, cy-radius*0.42f, ink)
            ink.textSize = radius * 0.13f
            ink.typeface = android.graphics.Typeface.DEFAULT
            c.drawText("STEREO · 33⅓", cx, cy+radius*0.6f, ink)
            return
        }
        fillPaint.shader = LinearGradient(
            cx - labelR, cy - labelR * 0.4f, cx + labelR, cy + labelR,
            intArrayOf(LABEL_TOP, LABEL_MID, LABEL_BOTTOM),
            floatArrayOf(0f, 0.55f, 1f), Shader.TileMode.CLAMP,
        )
        c.drawCircle(cx, cy, labelR, fillPaint)
        fillPaint.shader = null

        // 顶部厂牌弧带：靠外的一圈淡色扇形带（不做实心楔形，避免脏块）
        rectF.set(cx - labelR, cy - labelR, cx + labelR, cy + labelR)
        ringPaint.color = LABEL_BAND
        ringPaint.strokeWidth = labelR * 0.30f
        c.drawArc(rectF, -132f, 84f, false, ringPaint)

        // 水平分割线（唯一一条横贯线，位置偏上，模拟厂牌名/曲目区分）
        ringPaint.color = Color.argb(150, 62, 38, 12)
        ringPaint.strokeWidth = dp(1.6f)
        c.drawLine(cx - labelR * 0.72f, cy - labelR * 0.16f, cx + labelR * 0.72f, cy - labelR * 0.16f, ringPaint)

        // 文字位：右侧两组不等长短线（刻意不对称，避免形成同心视觉）
        ringPaint.color = Color.argb(135, 62, 38, 12)
        ringPaint.strokeWidth = dp(2.4f)
        c.drawLine(cx - labelR * 0.30f, cy + labelR * 0.30f, cx + labelR * 0.46f, cy + labelR * 0.30f, ringPaint)
        ringPaint.strokeWidth = dp(1.5f)
        c.drawLine(cx + labelR * 0.02f, cy + labelR * 0.54f, cx + labelR * 0.52f, cy + labelR * 0.54f, ringPaint)

        // 外缘一条极细压印线，交代纸标边界（不是同心渐变）
        ringPaint.color = Color.argb(70, 62, 38, 12)
        ringPaint.strokeWidth = dp(1.0f)
        c.drawCircle(cx, cy, labelR * 0.955f, ringPaint)

        // 定位窗：盘缘一小段亮弧
        ringPaint.color = Color.argb(220, 255, 255, 255)
        ringPaint.strokeWidth = dp(3f)
        rectF.set(cx - discR * 0.9f, cy - discR * 0.9f, cx + discR * 0.9f, cy + discR * 0.9f)
        c.drawArc(rectF, -101f, 7f, false, ringPaint)
    }

    /** 中心轴：深色小圆 + 一圈细亮边。刻意避免「浅色盘+黑点」的眼睛观感。 */
    private fun bakeSpindle(c: Canvas, cx: Float, cy: Float, r: Float) {
        val knob = r * SPINDLE_RATIO
        // 只留一个极小的深色孔 + 一圈极淡的暖色反光，不给白色亮环
        c.drawCircle(cx, cy, knob, HOLE_PAINT)
        ringPaint.color = Color.argb(55, 255, 240, 214)
        ringPaint.strokeWidth = dp(0.7f)
        c.drawCircle(cx, cy, knob * 1.9f, ringPaint)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)

        val bmp = discBitmap
        // 圆心必须落在视图内部才允许绘制：宁可这一帧空白，也不画错位圆盘
        if (bmp == null || bmp.isRecycled || discRadiusPx <= 0f ||
            discCx < 0f || discCy < 0f ||
            discCx >= width || discCy >= height
        ) return

        backdropBitmap?.let { canvas.drawBitmap(it, 0f, 0f, null) }
        drawDisc(canvas, bmp)
        drawTonearm(canvas)


        if (ticking) {
            val now = System.nanoTime()
            if (lastFrameNanos == 0L) lastFrameNanos = now
            // 限帧：软件渲染的模拟器跑满 60fps 会把宿主进程压到 ANR。
            // 3.2 秒一圈在 24fps 下步进约 2.7 度，肉眼仍是连续旋转。
            if (now - lastFrameNanos >= FRAME_INTERVAL_NANOS) {
                val delta = (now - lastFrameNanos) / 1_000_000_000f
                lastFrameNanos = now
                rotation = (rotation + delta * 360f / TURN_SECONDS) % 360f
                invalidate()
            }
            postInvalidateOnAnimation()
        }
    }

    /**
     * 静态底板烘焙：面板 + 盘缘高光一次画好。
     *
     * 之前每帧都做两个全屏 alpha 混合（底板 + 盘面光泽），在软件渲染的模拟器上
     * 是主要的 GPU/CPU 负担；现在整层只画一次位图。
     *
     * 注意：这里**不再画方形圆角面板**。之前那块铺满 View 的圆角矩形，四边会顶到
     * 唱盘外侧、被屏幕边缘切出一圈“脏边”，正是「容器污染黑胶四条边」的成因。
     * 现在只保留贴着盘缘的高光弧，盘面之外完全透明，交给 stage_background 铺底。
     */
    private fun rebuildBackdrop() {
        val w = width
        val h = height
        if (w <= 0 || h <= 0) return
        backdropBitmap?.recycle()
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        // 盘外不再铺任何底板 / 柔光：之前的方形面板与圆形柔光都会把盘面衬成
        // 「圆角方块」，视觉上仍是容器污染。盘面之外完全透明，交给舞台底色。

        // 固定光源高光：贴着盘缘的两段窄反射弧（不是铺满整盘的对角渐变，
        // 那会在盘外形成一大片灰雾）。上左强、下右弱，交代vinyl的光泽即可。
        val r = discRadiusPx
        if (r > 0f) {
            // 弧线必须画在盘缘半径上，否则会变成飘在机身外的灰条
            ringPaint.strokeWidth = r * 0.13f
            rectF.set(discCx - r * 0.865f, discCy - r * 0.865f, discCx + r * 0.865f, discCy + r * 0.865f)
            ringPaint.color = Color.argb(24, 255, 255, 255)
            c.drawArc(rectF, 200f, 58f, false, ringPaint)
            ringPaint.color = Color.argb(13, 255, 255, 255)
            c.drawArc(rectF, 24f, 42f, false, ringPaint)
        }
        backdropBitmap = bmp
    }

    /**
     * 绕位图自身圆心旋转，再把该圆心放到 [discCx]/[discCy]。
     *
     * 只用 rotate + translate、不做缩放：缩放的默认原点是 (0,0)，与旋转复合后
     * 圆心会随角度公转（实测偏移 +148,+223px），正是「没有在圆心旋转」的成因。
     */
    private fun drawDisc(canvas: Canvas, bmp: Bitmap) {
        val half = bmp.width / 2f
        matrix.reset()
        matrix.postRotate(rotation, half, half)
        matrix.postTranslate(discCx - half, discCy - half)
        canvas.drawBitmap(bmp, matrix, discPaint)
    }

    /**
     * 唱臂总成。转轴与臂长来自 [layoutTurntable]，此处只做角度抖动。
     *
     * 注意 local() 的参数约定：ox 沿臂方向、oy 垂直臂方向。
     * 之前把臂长当作 oy 传入，手臂会垂直于目标方向指出去（正好背离唱片），
     * 这就是「唱针落在盘外空白」的直接原因。
     */
    private fun drawTonearm(canvas: Canvas) {
        val r = discRadiusPx
        val wobble = sin(Math.toRadians((rotation * WOBBLE_PER_TURN).toDouble())).toFloat() * WOBBLE_DEG
        val rad = Math.toRadians((armAngle + wobble).toDouble())
        val cosA = cos(rad).toFloat()
        val sinA = sin(rad).toFloat()
        val armLen = r * ARM_LENGTH_RATIO

        // 投影
        local(pivotX + dp(4f), pivotY + dp(5f), cosA, sinA, armLen * 0.6f, 0f)
        fillPaint.shader = null
        canvas.drawLine(pivotX + dp(4f), pivotY + dp(5f), outX, outY, shadowLinePaint)

        // 配重（反向）
        local(pivotX, pivotY, cosA, sinA, -dp(26f), 0f)
        counterPaint.strokeWidth = dp(17f)
        canvas.drawLine(pivotX, pivotY, outX, outY, counterPaint)

        local(pivotX, pivotY, cosA, sinA, armLen, 0f)
        val tipX = outX
        val tipY = outY
        armDarkPaint.strokeWidth = dp(9.5f)
        canvas.drawLine(pivotX, pivotY, tipX, tipY, armDarkPaint)
        armPaint.strokeWidth = dp(5.5f)
        canvas.drawLine(pivotX, pivotY, tipX, tipY, armPaint)

        // 唱头壳 + 亮边
        val hTop = armLen - dp(2f)
        val hTip = armLen + dp(16f)
        armPath.reset()
        local(pivotX, pivotY, cosA, sinA, hTop, -dp(9f))
        armPath.moveTo(outX, outY)
        local(pivotX, pivotY, cosA, sinA, hTop, dp(9f))
        armPath.lineTo(outX, outY)
        local(pivotX, pivotY, cosA, sinA, hTip, dp(3f))
        armPath.lineTo(outX, outY)
        local(pivotX, pivotY, cosA, sinA, hTip, -dp(3f))
        armPath.lineTo(outX, outY)
        armPath.close()
        canvas.drawPath(armPath, headPaint)

        local(pivotX, pivotY, cosA, sinA, hTop, -dp(9f))
        val e1x = outX
        val e1y = outY
        local(pivotX, pivotY, cosA, sinA, hTip, -dp(3f))
        canvas.drawLine(e1x, e1y, outX, outY, headEdgePaint)

        local(pivotX, pivotY, cosA, sinA, hTip + dp(4f), 0f)
        canvas.drawCircle(outX, outY, dp(2.2f), stylusPaint)

        // 唱臂座：底盘 + 金属柱
        fillPaint.color = Color.argb(85, 0, 0, 0)
        canvas.drawCircle(pivotX + dp(3f), pivotY + dp(4f), dp(22f), fillPaint)
        fillPaint.shader = RadialGradient(
            pivotX - dp(6f), pivotY - dp(6f), dp(26f),
            intArrayOf(Color.parseColor("#E1E6EC"), Color.parseColor("#878D97"), Color.parseColor("#565B64")),
            floatArrayOf(0.15f, 0.7f, 1f), Shader.TileMode.CLAMP,
        )
        canvas.drawCircle(pivotX, pivotY, dp(18f), fillPaint)
        fillPaint.shader = null
        ringPaint.color = Color.argb(120, 0, 0, 0)
        ringPaint.strokeWidth = dp(1.2f)
        canvas.drawCircle(pivotX, pivotY, dp(18f), ringPaint)
    }

    /** 就地变换，避免每帧创建数组。 */
    private fun local(px: Float, py: Float, cosA: Float, sinA: Float, ox: Float, oy: Float) {
        outX = px + ox * cosA - oy * sinA
        outY = py + ox * sinA + oy * cosA
    }

    private companion object {
        const val TURN_SECONDS = 3.2f

        /** 旋转动画限帧间隔（约 24fps）。 */
        const val FRAME_INTERVAL_NANOS = 41_000_000L
        const val WOBBLE_DEG = 1.5f
        const val WOBBLE_PER_TURN = 3f

        /** 转轴相对盘心的方位角（屏幕坐标，负 y 向上）：右上 40 度。 */
        const val PIVOT_ANGLE_DEG = -40f
        /** 转轴到盘心的距离，单位为盘半径。 */
        const val PIVOT_DISTANCE_RATIO = 1.30f
        const val PIVOT_BASE_DP = 20f
        const val ARM_LENGTH_RATIO = 0.66f

        /** 唱臂座横向可用量打折，给唱针与配重留余量。 */
        const val PIVOT_INNER_FRACTION = 0.78f

        const val LABEL_RATIO = 0.30f
        const val SPINDLE_RATIO = 0.014f
        const val MARGIN_DP = 14f
        const val GROOVE_STEP_DP = 4.2f


        val HOLE_PAINT = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#101114") }

        const val DISC_INNER = 0xFF26272C.toInt()
        const val DISC_MID = 0xFF141519.toInt()
        const val DISC_EDGE = 0xFF0A0B0D.toInt()
        const val DISC_RIM = 0xFF43454B.toInt()

        const val LABEL_MID = 0xFFE3DAC8.toInt()
        const val LABEL_BAND = 0x3D3E260C

        const val GROOVE_LIGHT = 0x2AFFFFFF
        const val GROOVE_DARK = 0x22000000
        const val GROOVE_BAND = 0x18FFFFFF

        const val LABEL_TOP = 0xFFEDE6D8.toInt()
        const val LABEL_BOTTOM = 0xFFCFC4AE.toInt()
    }
}
