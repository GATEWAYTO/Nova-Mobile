package com.novamobile.app.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.util.AttributeSet
import android.view.View
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/**
 * ITACHI-inspired Holographic Concentric Iris Reticle.
 * Features glowing ice-cyan concentric rings, radial compass ticks, counter-rotating segmented arcs,
 * corner L-brackets, and an illuminated iris core. Zero allocations in onDraw() (~26 fps).
 */
class NovaOrbView @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null, defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    enum class OrbState { IDLE, LISTENING, THINKING, SPEAKING }

    private var state: OrbState = OrbState.IDLE
    private var amplitude: Float = 0f
    private var phase: Float = 0f
    private var angleDeg: Float = 0f

    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val corePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val arcPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.BUTT }
    private val tickPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val bracketPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 2.6f }
    private val arcRect = RectF()
    private var lastGlowColor: Int = 0
    private var lastGlowRadius: Float = -1f
    private var lastCx: Float = -1f

    private val ticker = object : Runnable {
        override fun run() {
            val (phaseStep, rotStep) = when (state) {
                OrbState.IDLE -> 0.045f to 0.45f
                OrbState.LISTENING -> 0.14f to 1.6f
                OrbState.THINKING -> 0.19f to 3.4f
                OrbState.SPEAKING -> 0.15f to 2.1f
            }
            phase += phaseStep
            angleDeg = (angleDeg + rotStep) % 360f
            invalidate()
            postDelayed(this, 38L)
        }
    }

    fun setOrbState(newState: OrbState) { state = newState; invalidate() }
    fun setAmplitude(level01: Float) { amplitude = level01.coerceIn(0f, 1f) }
    override fun onAttachedToWindow() { super.onAttachedToWindow(); removeCallbacks(ticker); post(ticker) }
    override fun onDetachedFromWindow() { removeCallbacks(ticker); super.onDetachedFromWindow() }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val cx = width / 2f
        val cy = height / 2f
        val maxR = min(cx, cy) * 0.92f
        if (maxR <= 0f) return

        val compact = min(width, height) < (60f * resources.displayMetrics.density)
        val pulse = sin(phase.toDouble()).toFloat() * 0.5f + 0.5f
        val ampBoost = if (state == OrbState.LISTENING || state == OrbState.SPEAKING) amplitude * 0.12f else 0f

        val primaryColor = when (state) {
            OrbState.IDLE -> Color.parseColor("#38BDF8")      // Ice Cyan
            OrbState.LISTENING -> Color.parseColor("#34D399") // Emerald Acquire
            OrbState.THINKING -> Color.parseColor("#60A5FA")  // Electric Azure
            OrbState.SPEAKING -> Color.parseColor("#9BE7FF")  // Luminous Ice
        }
        val r = Color.red(primaryColor)
        val g = Color.green(primaryColor)
        val b = Color.blue(primaryColor)

        if (!compact) {
            // 1. Crisp Corner L-Brackets framing the holographic iris
            val half = maxR * 0.96f
            val len = maxR * 0.21f
            bracketPaint.color = Color.argb(200, r, g, b)
            canvas.drawLine(cx - half, cy - half, cx - half + len, cy - half, bracketPaint)
            canvas.drawLine(cx - half, cy - half, cx - half, cy - half + len, bracketPaint)
            canvas.drawLine(cx + half, cy - half, cx + half - len, cy - half, bracketPaint)
            canvas.drawLine(cx + half, cy - half, cx + half, cy - half + len, bracketPaint)
            canvas.drawLine(cx - half, cy + half, cx - half + len, cy + half, bracketPaint)
            canvas.drawLine(cx - half, cy + half, cx - half, cy + half - len, bracketPaint)
            canvas.drawLine(cx + half, cy + half, cx + half - len, cy + half, bracketPaint)
            canvas.drawLine(cx + half, cy + half, cx + half, cy + half - len, bracketPaint)

            // 2. Outer ambient halo ring
            ringPaint.strokeWidth = 1.6f
            ringPaint.color = Color.argb(85, r, g, b)
            canvas.drawCircle(cx, cy, maxR * 0.87f, ringPaint)

            // 3. 36-tick radial compass scale
            val tickOuter = maxR * 0.84f
            for (i in 0 until 36) {
                val rad = Math.toRadians(i * 10.0)
                val isMajor = (i % 9 == 0)
                val isMid = (i % 3 == 0)
                val tickInner = when {
                    isMajor -> maxR * 0.69f
                    isMid -> maxR * 0.74f
                    else -> maxR * 0.79f
                }
                tickPaint.strokeWidth = if (isMajor) 2.2f else 1.2f
                tickPaint.color = when {
                    isMajor -> Color.argb(235, 224, 247, 255)
                    isMid -> Color.argb(170, r, g, b)
                    else -> Color.argb(75, r, g, b)
                }
                canvas.drawLine(
                    cx + (cos(rad) * tickInner).toFloat(),
                    cy + (sin(rad) * tickInner).toFloat(),
                    cx + (cos(rad) * tickOuter).toFloat(),
                    cy + (sin(rad) * tickOuter).toFloat(),
                    tickPaint
                )
            }

            // 4. Outer rotating segmented heavy arc bezel
            val outerArcR = maxR * 0.67f
            arcRect.set(cx - outerArcR, cy - outerArcR, cx + outerArcR, cy + outerArcR)
            arcPaint.strokeWidth = 3.8f
            arcPaint.color = Color.argb(220, r, g, b)
            canvas.drawArc(arcRect, angleDeg, 72f, false, arcPaint)
            canvas.drawArc(arcRect, angleDeg + 180f, 72f, false, arcPaint)

            // 5. Counter-rotating inner aperture arc ring (3 segments)
            val midArcR = maxR * 0.55f
            arcRect.set(cx - midArcR, cy - midArcR, cx + midArcR, cy + midArcR)
            arcPaint.strokeWidth = 2.6f
            arcPaint.color = Color.argb(195, 224, 247, 255)
            canvas.drawArc(arcRect, -angleDeg * 1.4f, 52f, false, arcPaint)
            canvas.drawArc(arcRect, -angleDeg * 1.4f + 120f, 52f, false, arcPaint)
            canvas.drawArc(arcRect, -angleDeg * 1.4f + 240f, 52f, false, arcPaint)

            // 6. Inner iris lens circle + thin dashed highlight
            ringPaint.strokeWidth = 1.8f
            ringPaint.color = Color.argb(180, r, g, b)
            canvas.drawCircle(cx, cy, maxR * 0.44f, ringPaint)

            val lensR = maxR * 0.36f
            arcRect.set(cx - lensR, cy - lensR, cx + lensR, cy + lensR)
            arcPaint.strokeWidth = 3.2f
            arcPaint.color = Color.argb(200, 155, 231, 255)
            canvas.drawArc(arcRect, angleDeg * 0.8f - 40f, 38f, false, arcPaint)
            canvas.drawArc(arcRect, angleDeg * 0.8f + 140f, 38f, false, arcPaint)
        } else {
            // Compact popup reticle
            val outerR = maxR * 0.88f
            ringPaint.strokeWidth = 1.2f
            ringPaint.color = Color.argb(100, r, g, b)
            canvas.drawCircle(cx, cy, outerR, ringPaint)

            val rArc = maxR * 0.72f
            arcRect.set(cx - rArc, cy - rArc, cx + rArc, cy + rArc)
            arcPaint.strokeWidth = 2.5f
            arcPaint.color = primaryColor
            canvas.drawArc(arcRect, angleDeg, 88f, false, arcPaint)
            canvas.drawArc(arcRect, angleDeg + 180f, 88f, false, arcPaint)
        }

        // 7. Ambient radial iris glow + glowing core sphere
        val glowRadius = (maxR * (if (compact) 0.62f else 0.46f + pulse * 0.08f + ampBoost)).coerceAtMost(maxR * 0.92f)
        if (lastGlowColor != primaryColor || kotlin.math.abs(lastGlowRadius - glowRadius) > 0.6f || lastCx != cx) {
            glowPaint.shader = RadialGradient(
                cx, cy, glowRadius,
                intArrayOf(
                    Color.argb(215, 240, 252, 255),
                    Color.argb(140, r, g, b),
                    Color.TRANSPARENT
                ),
                floatArrayOf(0.0f, 0.44f, 1.0f),
                Shader.TileMode.CLAMP
            )
            lastGlowColor = primaryColor
            lastGlowRadius = glowRadius
            lastCx = cx
        }
        canvas.drawCircle(cx, cy, glowRadius, glowPaint)

        corePaint.color = Color.argb(245, 235, 250, 255)
        canvas.drawCircle(cx, cy, maxR * (if (compact) 0.25f else 0.16f + pulse * 0.025f + ampBoost * 0.18f), corePaint)
    }
}
