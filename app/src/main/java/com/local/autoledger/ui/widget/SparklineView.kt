package com.local.autoledger.ui.widget

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View
import android.view.animation.DecelerateInterpolator
import androidx.core.content.ContextCompat
import com.local.autoledger.R
import kotlin.math.max
import kotlin.math.min

/**
 * 当月累计支出的微图：一条从左下往右上走的曲线 + 浅填充。
 *
 * 为什么是「累计」而不是「每日柱」：真实账本里一定有房租、学费这种单笔大额，
 * 一旦按天画柱，一根 2800 的柱子会把其余每天几十块压成看不见的矮线，
 * 整张图读起来只有「那天花了很多」，没有任何趋势。
 * 累计曲线对单笔大额天然免疫 —— 大额只是让曲线陡一下，
 * 而「这个月钱走得快不快」这件事始终看得出来。
 *
 * 视觉上只有三样东西：浅填充、2dp 主线、末端一个点。
 * 没有网格、没有坐标轴、没有渐变。
 */
class SparklineView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private val density = resources.displayMetrics.density

    private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2f * density
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        color = ContextCompat.getColor(context, R.color.brand_primary)
    }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = ContextCompat.getColor(context, R.color.brand_primary)
        alpha = 44
    }
    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = ContextCompat.getColor(context, R.color.brand_primary)
    }
    private val dotHolePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = ContextCompat.getColor(context, R.color.bg_page)
    }

    private val line = Path()
    private val area = Path()
    private val dot = RectF()

    /** 每天的累计支出（分），长度 = 已过去的天数 */
    private var cumulative: List<Long> = emptyList()
    private var total = 1L
    private var scale = 0f
    private var animator: ValueAnimator? = null

    /**
     * @param daily 当月每天（下标 0 = 1 号）的支出金额，单位分
     * @param elapsedDays 已经过去的天数；本月就是今天，往月就是整月
     */
    fun setData(daily: List<Long>, elapsedDays: Int, animate: Boolean = true) {
        val n = elapsedDays.coerceIn(0, daily.size)
        val cum = ArrayList<Long>(n)
        var sum = 0L
        for (i in 0 until n) {
            sum += daily[i]
            cum += sum
        }
        cumulative = cum
        total = max(1L, sum)

        animator?.cancel()
        if (!animate) {
            scale = 1f
            invalidate()
            return
        }
        animator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 520L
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
        val n = cumulative.size
        if (w <= 0f || h <= 0f || n == 0) return

        // 顶端留一点空间给末端的点，底部不留：填充直接坐到底线上
        val inset = 3f * density
        val usable = h - inset * 2f
        val left = inset
        val right = w - inset

        fun xOf(i: Int): Float =
            if (n == 1) right else left + (right - left) * i / (n - 1).toFloat()

        fun yOf(i: Int): Float =
            h - inset - usable * (cumulative[i].toFloat() / total) * scale

        // 一个点：只画末端那个点，不画线
        if (n == 1) {
            drawDot(canvas, right, yOf(0))
            return
        }

        line.reset()
        line.moveTo(xOf(0), yOf(0))
        for (i in 1 until n) {
            // 用「水平切线的三次贝塞尔」把折线磨圆：累计数据是单调的，
            // 这样平滑不会产生回落的假象，看起来是一条自然累加的曲线。
            val px = xOf(i - 1)
            val py = yOf(i - 1)
            val cx = xOf(i)
            val cy = yOf(i)
            val mid = (px + cx) / 2f
            line.cubicTo(mid, py, mid, cy, cx, cy)
        }

        area.set(line)
        area.lineTo(right, h)
        area.lineTo(left, h)
        area.close()

        canvas.drawPath(area, fillPaint)

        // 动画过程中不画主线尾部的点，避免「点先于线出现」
        canvas.drawPath(line, linePaint)
        if (scale > 0.98f) drawDot(canvas, right, yOf(n - 1))
    }

    private fun drawDot(canvas: Canvas, cx: Float, cy: Float) {
        val r = 3.4f * density
        dot.set(cx - r, cy - r, cx + r, cy + r)
        canvas.drawOval(dot, dotPaint)
        val hole = min(1.5f * density, r * 0.5f)
        dot.set(cx - hole, cy - hole, cx + hole, cy + hole)
        canvas.drawOval(dot, dotHolePaint)
    }
}
