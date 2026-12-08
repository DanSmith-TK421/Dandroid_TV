package com.dandroid.tv.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.Drawable
import com.dandroid.tv.R
import com.dandroid.tv.data.ThemeStore

/**
 * Stateful rounded-rect focus outline using the active palette's focus halo and secondary accent
 * paired with a subtle inner contrast hairline so focused bright banners stay crisp.
 */
class PrismFocusRingDrawable(context: Context) : Drawable() {

    private val density = context.resources.displayMetrics.density
    private val cornerRadiusPx = CORNER_RADIUS_DP * density
    private val outerStrokePx = OUTER_STROKE_DP * density
    private val innerStrokePx = INNER_STROKE_DP * density

    private val haloColor = ThemeStore.resolveAttrColor(context, R.attr.dandroidFocusHalo, R.color.accent_cyan_bright)
    private val secondaryColor = ThemeStore.resolveAttrColor(context, R.attr.dandroidAccentSecondary, R.color.accent_indigo)
    private val bgBase = ThemeStore.resolveAttrColor(context, R.attr.dandroidBgBase, R.color.bg_obsidian_deep)
    private val sheenTopColor = (0x14 shl 24) or (haloColor and 0x00FFFFFF)
    private val prismColors = intArrayOf(haloColor, secondaryColor, haloColor)

    private val sheenPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val innerContrastPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = innerStrokePx
        color = (0xCC shl 24) or (bgBase and 0x00FFFFFF)
    }
    private val prismStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = outerStrokePx
    }

    private val cardRect = RectF()
    private val innerStrokeRect = RectF()
    private val outerStrokeRect = RectF()

    private var isFocused: Boolean = false
    private var alphaValue: Int = 255

    override fun isStateful(): Boolean = true

    override fun onStateChange(state: IntArray): Boolean {
        val nowFocused = state.any { it == android.R.attr.state_focused }
        if (nowFocused != isFocused) {
            isFocused = nowFocused
            invalidateSelf()
            return true
        }
        return false
    }

    override fun onBoundsChange(bounds: Rect) {
        super.onBoundsChange(bounds)
        val width = bounds.width().toFloat()
        val height = bounds.height().toFloat()
        if (width <= 0f || height <= 0f) return

        cardRect.set(bounds.left.toFloat(), bounds.top.toFloat(), bounds.right.toFloat(), bounds.bottom.toFloat())
        val outerInset = outerStrokePx / 2f
        outerStrokeRect.set(
            cardRect.left + outerInset,
            cardRect.top + outerInset,
            cardRect.right - outerInset,
            cardRect.bottom - outerInset
        )
        val innerInset = outerStrokePx + (innerStrokePx / 2f)
        innerStrokeRect.set(
            cardRect.left + innerInset,
            cardRect.top + innerInset,
            cardRect.right - innerInset,
            cardRect.bottom - innerInset
        )

        prismStrokePaint.shader = LinearGradient(
            cardRect.left,
            cardRect.top,
            cardRect.right,
            cardRect.bottom,
            prismColors,
            PRISM_STOPS,
            Shader.TileMode.CLAMP
        )
        sheenPaint.shader = LinearGradient(
            cardRect.left,
            cardRect.top,
            cardRect.left,
            cardRect.top + height * 0.45f,
            sheenTopColor,
            0x00000000,
            Shader.TileMode.CLAMP
        )
    }

    override fun draw(canvas: Canvas) {
        if (!isFocused || bounds.isEmpty || alphaValue == 0) return

        canvas.drawRoundRect(cardRect, cornerRadiusPx, cornerRadiusPx, sheenPaint)

        val innerRadius = (cornerRadiusPx - outerStrokePx).coerceAtLeast(2f)
        canvas.drawRoundRect(innerStrokeRect, innerRadius, innerRadius, innerContrastPaint)

        val outerRadius = (cornerRadiusPx - outerStrokePx / 2f).coerceAtLeast(2f)
        canvas.drawRoundRect(outerStrokeRect, outerRadius, outerRadius, prismStrokePaint)
    }

    override fun setAlpha(alpha: Int) {
        alphaValue = alpha.coerceIn(0, 255)
        sheenPaint.alpha = alphaValue
        innerContrastPaint.alpha = (alphaValue * 0.58f).toInt()
        prismStrokePaint.alpha = alphaValue
        invalidateSelf()
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        sheenPaint.colorFilter = colorFilter
        innerContrastPaint.colorFilter = colorFilter
        prismStrokePaint.colorFilter = colorFilter
        invalidateSelf()
    }

    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT

    companion object {
        private const val CORNER_RADIUS_DP = 14f
        private const val OUTER_STROKE_DP = 3.4f
        private const val INNER_STROKE_DP = 1.5f
        private val PRISM_STOPS = floatArrayOf(0f, 0.55f, 1f)
    }
}
