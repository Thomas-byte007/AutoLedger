package com.local.autoledger.ui.widget

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View
import android.view.animation.DecelerateInterpolator
import androidx.core.content.ContextCompat
import com.local.autoledger.R
import kotlin.math.min

/**
 * 环形占比图。中心显示总额，环上按比例分片。
 *
 * 两条硬规矩（改之前先想清楚）：
 *
 *  1. **环必须是完整连着的一圈**，片与片之间不留白。
 *     旧版每片末尾减掉 2.2° 当分隔缝，结果是环上出现一串白点：占比只有一两度的分类
 *     （几块钱的「其他」）被这两度缝一挤，看上去就像环上凭空缺了一块；
 *     现在按比例首尾相接，环自己就是一个闭合的整体。
 *
 *  2. **中心留白要收住**：环按短边定直径、长边居中，环厚固定占短边的 [STROKE_RATIO]。
 *     旧版环厚只有 14.5%，中间空出一个直径 124dp 的大洞，数字飘在里面像没画完。
 *     现在环厚 19%，洞收窄到刚够放数字 + 一个字的呼吸位。
 *
 * 中心金额还会随洞宽自动缩字号：年报那种六位数金额（¥123,456.78）不会压到环上。
 */
class DonutChartView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    data class Slice(val value: Long, val color: Int)

    private val density = resources.displayMetrics.density
    private val scaledDensity = resources.displayMetrics.scaledDensity

    private val arcPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.BUTT
    }
    private val titlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        color = ContextCompat.getColor(context, R.color.text_primary)
        typeface = androidx.core.content.res.ResourcesCompat.getFont(context, R.font.inter_semibold)
    }
    private val subPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        color = ContextCompat.getColor(context, R.color.text_secondary)
    }

    /** 中心金额的字号上限（金额太长时按洞宽等比缩），单位 px */
    private val titleSizeMax = 21f * scaledDensity
    private val subSize = 12f * scaledDensity

    private val trackColor = ContextCompat.getColor(context, R.color.legend_track)
    private val oval = RectF()
    private var slices: List<Slice> = emptyList()
    private var total = 0L
    private var centerTitle = ""
    private var centerSub = ""
    private var scale = 0f
    private var animator: ValueAnimator? = null

    fun setData(items: List<Slice>, title: String, sub: String, animate: Boolean = true) {
        slices = items.filter { it.value > 0 }
        total = slices.sumOf { it.value }
        centerTitle = title
        centerSub = sub
        animator?.cancel()
        if (!animate) {
            scale = 1f
            invalidate()
            return
        }
        animator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 640L
            interpolator = DecelerateInterpolator()
            addUpdateListener {
                scale = it.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        // 画布可能是「整屏宽 × 固定高」，所以直径只认短边，两个方向都取中点居中
        val side = min(w, h)
        val cx = w / 2f
        val cy = h / 2f
        val stroke = side * STROKE_RATIO
        arcPaint.strokeWidth = stroke
        val radius = side / 2f - stroke / 2f - 1f * density
        oval.set(cx - radius, cy - radius, cx + radius, cy + radius)

        if (total <= 0L) {
            arcPaint.color = trackColor
            canvas.drawArc(oval, 0f, 360f, false, arcPaint)
        } else {
            // 入场动画还没铺满时先垫一圈淡色轨道，彩色部分在上面长出来
            if (scale < 1f) {
                arcPaint.color = trackColor
                canvas.drawArc(oval, 0f, 360f, false, arcPaint)
            }
            var start = -90f
            slices.forEach { slice ->
                val full = 360f * (slice.value.toFloat() / total.toFloat())
                arcPaint.color = slice.color
                // 不留缝：每片多画 1° 压住前一片的抗锯齿边，
                // 后一片会把这 1° 完整盖回去，所以看得见的边界仍是精确的比例 ——
                // 少了这一步，两个直边的抗锯齿像素各覆盖一半，环上会浮出一条 1px 白线。
                val sweep = (full + if (slices.size > 1) SEAM_OVERLAP else 0f) * scale
                canvas.drawArc(oval, start, sweep, false, arcPaint)
                start += full
            }
        }

        drawCenter(canvas, cx, cy, radius - stroke / 2f)
    }

    /**
     * 中心两行文字当成一个整体在环心居中。
     *
     * 旧版是「数字基线 cy+2dp、标签基线 cy+20dp」两个魔法数，字号一改就偏，
     * 而且数字长到六位会横着压到环上。现在按字体度量算总高、按洞宽缩字号。
     */
    private fun drawCenter(canvas: Canvas, cx: Float, cy: Float, innerRadius: Float) {
        if (centerTitle.isEmpty() && centerSub.isEmpty()) return

        val holeWidth = innerRadius * 2f
        val gap = 3f * density

        titlePaint.textSize = titleSizeMax
        if (centerTitle.isNotEmpty()) {
            // 留 8% 的边，数字不会真的贴到环上
            val maxTextWidth = holeWidth * 0.84f
            val measured = titlePaint.measureText(centerTitle)
            if (measured > maxTextWidth) {
                titlePaint.textSize = titleSizeMax * maxTextWidth / measured
            }
        }
        subPaint.textSize = subSize

        val titleFm = titlePaint.fontMetrics
        val subFm = subPaint.fontMetrics
        val titleHeight = titleFm.descent - titleFm.ascent
        val subHeight = subFm.descent - subFm.ascent
        val hasTitle = centerTitle.isNotEmpty()
        val hasSub = centerSub.isNotEmpty()

        val blockHeight = (if (hasTitle) titleHeight else 0f) +
            (if (hasTitle && hasSub) gap else 0f) +
            (if (hasSub) subHeight else 0f)

        var top = cy - blockHeight / 2f
        if (hasTitle) {
            canvas.drawText(centerTitle, cx, top - titleFm.ascent, titlePaint)
            top += titleHeight + gap
        }
        if (hasSub) {
            canvas.drawText(centerSub, cx, top - subFm.ascent, subPaint)
        }
    }

    override fun onDetachedFromWindow() {
        animator?.cancel()
        animator = null
        super.onDetachedFromWindow()
    }

    private companion object {
        /** 环厚占短边的比例：越大洞越小，19% 是「数字够放 + 不显空洞」的平衡点 */
        const val STROKE_RATIO = 0.19f

        /** 每片多画的角度（度），用来盖住相邻两片直边的抗锯齿白线；后一片会盖回去 */
        const val SEAM_OVERLAP = 1f
    }
}
