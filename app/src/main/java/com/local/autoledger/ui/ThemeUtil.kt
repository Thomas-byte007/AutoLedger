package com.local.autoledger.ui

import android.content.Context
import android.content.res.Configuration
import android.text.SpannableString
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.RelativeSizeSpan
import androidx.annotation.ColorInt
import androidx.annotation.ColorRes
import androidx.core.content.ContextCompat
import androidx.core.graphics.ColorUtils

object ThemeUtil {

    fun isDark(context: Context): Boolean =
        (context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES

    @ColorInt
    fun color(context: Context, @ColorRes res: Int): Int = ContextCompat.getColor(context, res)

    /** 把分类色揉进底色，得到柔和的图标底色 */
    @ColorInt
    fun soft(context: Context, @ColorInt color: Int): Int =
        if (isDark(context)) {
            ColorUtils.blendARGB(color, 0xFF171A21.toInt(), 0.80f)
        } else {
            // 0.85 而不是 0.88：分类图标是列表里最高频的元素，
            // 揉得太白会让整屏看起来「褪色」，稍微留一点色相才认得出是同一族。
            ColorUtils.blendARGB(color, 0xFFFFFFFF.toInt(), 0.85f)
        }

    /** 选中态用更实的底色 */
    @ColorInt
    fun softStrong(context: Context, @ColorInt color: Int): Int =
        if (isDark(context)) {
            ColorUtils.blendARGB(color, 0xFF171A21.toInt(), 0.62f)
        } else {
            ColorUtils.blendARGB(color, 0xFFFFFFFF.toInt(), 0.68f)
        }

    @ColorInt
    fun expenseColor(context: Context): Int = color(context, com.local.autoledger.R.color.expense_red)
    fun incomeColor(context: Context): Int = color(context, com.local.autoledger.R.color.income_green)

    /**
     * 大号金额的排版处理：把前导的 ¥ 缩小并染成品牌色，数字保持墨色。
     *
     * 这是报表类界面很典型的一处细节 —— 货币符号和数字同等大小时，
     * 视觉重心会散成「一串字符」；符号收小一档、换个色，金额才像一个「数」。
     */
    fun heroAmount(context: Context, text: CharSequence): CharSequence {
        // 负数写成 "-¥1,799.00"，货币符号前面还有一个减号
        val at = when {
            text.startsWith("¥") -> 0
            text.startsWith("-¥") -> 1
            else -> return text
        }
        val sp = SpannableString(text)
        sp.setSpan(
            ForegroundColorSpan(color(context, com.local.autoledger.R.color.brand_primary)),
            at, at + 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
        )
        sp.setSpan(
            RelativeSizeSpan(0.62f),
            at, at + 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
        )
        return sp
    }
}
