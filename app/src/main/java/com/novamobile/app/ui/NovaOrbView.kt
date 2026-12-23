package com.novamobile.app.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Shader
import android.util.AttributeSet
import android.view.View
import kotlin.math.min
import kotlin.math.sin

/**
 * Lightweight AMOLED glowing NOVA Orb view with 4 states (IDLE, LISTENING, THINKING, SPEAKING).
 * Uses low-frequency canvas ticks (zero heavy WebView or OpenGL memory overhead for 2 GB RAM devices).
 */
class NovaOrbView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    enum class OrbState { IDLE, LISTENING, THINKING, SPEAKING }

    private var state: OrbState = OrbState.IDLE
    private var amplitude: Float = 0f
    private var phase: Float = 0f

    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val corePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 3f
    }

    private val ticker = object : Runnable {
        override fun run() {
            val speed = when (state) {
                OrbState.IDLE -> 0.05f
                OrbState.LISTENING -> 0.14f
                OrbState.THINKING -> 0.20f
                OrbState.SPEAKING -> 0.16f
            }
            phase += speed
            invalidate()
            postDelayed(this, 36L) // ~28 fps for minimal CPU/battery use
        }
    }

    fun setOrbState(newState: OrbState) {
        state = newState
        invalidate()
    }

    fun setAmplitude(level01: Float) {
        amplitude = level01.coerceIn(0f, 1f)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        removeCallbacks(ticker)
        post(ticker)
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(ticker)
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val cx = width / 2f
        val cy = height / 2f
        val maxR = min(cx, cy) * 0.92f
        if (maxR <= 0f) return

        val pulse = (sin(phase.toDouble()).toFloat() * 0.5f + 0.5f)
        val ampBoost = if (state == OrbState.LISTENING || state == OrbState.SPEAKING) amplitude * 0.18f else 0f

        val primaryColor = when (state) {
            OrbState.IDLE -> Color.parseColor("#00E5FF")
            OrbState.LISTENING -> Color.parseColor("#00E676")
            OrbState.THINKING -> Color.parseColor("#7C4DFF")
            OrbState.SPEAKING -> Color.parseColor("#00B0FF")
        }

        val glowRadius = maxR * (0.72f + pulse * 0.14f + ampBoost).coerceAtMost(1.0f)
        glowPaint.shader = RadialGradient(
            cx, cy, glowRadius,
            intArrayOf(primaryColor, Color.argb(95, Color.red(primaryColor), Color.green(primaryColor), Color.blue(primaryColor)), Color.TRANSPARENT),
            floatArrayOf(0.0f, 0.52f, 1.0f),
            Shader.TileMode.CLAMP
        )
        canvas.drawCircle(cx, cy, glowRadius, glowPaint)

        // Outer subtle ring
        ringPaint.color = Color.argb(140, Color.red(primaryColor), Color.green(primaryColor), Color.blue(primaryColor))
        canvas.drawCircle(cx, cy, maxR * (0.58f + pulse * 0.08f + ampBoost * 0.5f), ringPaint)

        // Bright core orb
        val coreR = maxR * (0.34f + pulse * 0.05f + ampBoost * 0.4f)
        corePaint.color = primaryColor
        canvas.drawCircle(cx, cy, coreR, corePaint)
    }
}
