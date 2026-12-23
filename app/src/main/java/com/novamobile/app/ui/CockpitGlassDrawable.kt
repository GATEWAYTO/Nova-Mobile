package com.novamobile.app.ui

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.Shader
import android.graphics.drawable.Drawable

/**
 * Lightweight 45-degree chamfered glass-cockpit bezel drawable with pre-allocated Paint & Path
 * (zero allocations during draw). Matches translucent ice-cyan sci-fi HUD panels cleanly on
 * low-RAM Android devices.
 */
class CockpitGlassDrawable(
    private val fillColor: Int = Color.parseColor("#B8040C16"),
    private val borderColor: Int = Color.parseColor("#7A38BDF8"),
    private val glowColor: Int = Color.parseColor("#9BE7FF"),
    private val chamferPx: Float = 18f,
    private val borderWidthPx: Float = 2f,
    private val drawLightBars: Boolean = true,
    private val drawCornerTicks: Boolean = false
) : Drawable() {

    private val path = Path()
    private val insetPath = Path()

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = borderWidthPx
        color = borderColor
    }
    private val outerGlowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = borderWidthPx * 2.8f
        color = Color.argb(38, Color.red(borderColor), Color.green(borderColor), Color.blue(borderColor))
    }
    private val lightBarPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = borderWidthPx * 1.9f
        strokeCap = Paint.Cap.ROUND
    }
    private val cornerTickPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = borderWidthPx * 1.6f
        color = glowColor
    }
    private val sheenPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }

    override fun onBoundsChange(bounds: Rect) {
        super.onBoundsChange(bounds)
        val half = borderWidthPx * 1.5f
        val l = bounds.left + half
        val t = bounds.top + half
        val r = bounds.right - half
        val b = bounds.bottom - half
        val w = r - l
        val h = b - t
        if (w <= 0f || h <= 0f) return

        val c = chamferPx.coerceAtMost(minOf(w, h) * 0.28f)
        buildChamferPath(path, l, t, r, b, c)
        buildChamferPath(insetPath, l + 2f, t + 2f, r - 2f, b - 2f, (c - 1f).coerceAtLeast(0f))

        // Subtle glass top-to-bottom sheen gradient
        fillPaint.color = fillColor
        sheenPaint.shader = LinearGradient(
            l, t, l, t + h * 0.55f,
            intArrayOf(Color.argb(26, 155, 231, 255), Color.TRANSPARENT),
            floatArrayOf(0f, 1f),
            Shader.TileMode.CLAMP
        )

        // Centered glowing horizontal cyan lightbars along top and bottom borders
        if (drawLightBars) {
            val midX = (l + r) * 0.5f
            val span = (w * 0.42f).coerceAtLeast(24f)
            lightBarPaint.shader = LinearGradient(
                midX - span, t, midX + span, t,
                intArrayOf(Color.TRANSPARENT, glowColor, Color.WHITE, glowColor, Color.TRANSPARENT),
                floatArrayOf(0f, 0.28f, 0.5f, 0.72f, 1f),
                Shader.TileMode.CLAMP
            )
        }
    }

    private fun buildChamferPath(target: Path, l: Float, t: Float, r: Float, b: Float, c: Float) {
        target.reset()
        target.moveTo(l + c, t)
        target.lineTo(r - c, t)
        target.lineTo(r, t + c)
        target.lineTo(r, b - c)
        target.lineTo(r - c, b)
        target.lineTo(l + c, b)
        target.lineTo(l, b - c)
        target.lineTo(l, t + c)
        target.close()
    }

    override fun draw(canvas: Canvas) {
        if (bounds.isEmpty) return
        val l = bounds.left + borderWidthPx * 1.5f
        val t = bounds.top + borderWidthPx * 1.5f
        val r = bounds.right - borderWidthPx * 1.5f
        val b = bounds.bottom - borderWidthPx * 1.5f
        val w = r - l
        val h = b - t
        if (w <= 0f || h <= 0f) return
        val c = chamferPx.coerceAtMost(minOf(w, h) * 0.28f)

        // 1. Translucent dark glass base + subtle top glass sheen
        canvas.drawPath(path, fillPaint)
        canvas.drawPath(insetPath, sheenPaint)

        // 2. Soft outer halo + crisp hairline cyan rim
        canvas.drawPath(path, outerGlowPaint)
        canvas.drawPath(path, borderPaint)

        // 3. Signature top/bottom glowing lightbar accents
        if (drawLightBars) {
            val midX = (l + r) * 0.5f
            val span = (w * 0.42f).coerceAtLeast(24f)
            canvas.drawLine(midX - span, t, midX + span, t, lightBarPaint)
            canvas.drawLine(midX - span, b, midX + span, b, lightBarPaint)
        }

        // 4. Optional bright chamfer diagonal corner ticks
        if (drawCornerTicks && c >= 4f) {
            canvas.drawLine(l, t + c, l + c, t, cornerTickPaint)
            canvas.drawLine(r - c, t, r, t + c, cornerTickPaint)
            canvas.drawLine(r, b - c, r - c, b, cornerTickPaint)
            canvas.drawLine(l + c, b, l, b - c, cornerTickPaint)
        }
    }

    override fun setAlpha(alpha: Int) {
        fillPaint.alpha = alpha
        borderPaint.alpha = alpha
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        fillPaint.colorFilter = colorFilter
        borderPaint.colorFilter = colorFilter
    }

    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}
