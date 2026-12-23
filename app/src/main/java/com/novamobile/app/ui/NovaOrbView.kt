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

class NovaOrbView @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null, defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    enum class OrbState { IDLE, LISTENING, THINKING, SPEAKING }

    private var state: OrbState = OrbState.IDLE
    private var amplitude: Float = 0f
    private var phase: Float = 0f
    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val corePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 2.5f }

    private val ticker = object : Runnable {
        override fun run() {
            phase += when (state) {
                OrbState.IDLE -> 0.04f
                OrbState.LISTENING -> 0.13f
                OrbState.THINKING -> 0.18f
                OrbState.SPEAKING -> 0.14f
            }
            invalidate()
            postDelayed(this, 36L)
        }
    }

    fun setOrbState(newState: OrbState) { state = newState; invalidate() }
    fun setAmplitude(level01: Float) { amplitude = level01.coerceIn(0f, 1f) }
    override fun onAttachedToWindow() { super.onAttachedToWindow(); removeCallbacks(ticker); post(ticker) }
    override fun onDetachedFromWindow() { removeCallbacks(ticker); super.onDetachedFromWindow() }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val cx = width / 2f; val cy = height / 2f; val maxR = min(cx, cy) * 0.90f
        if (maxR <= 0f) return
        val pulse = sin(phase.toDouble()).toFloat() * 0.5f + 0.5f
        val ampBoost = if (state == OrbState.LISTENING || state == OrbState.SPEAKING) amplitude * 0.16f else 0f
        val primaryColor = when (state) {
            OrbState.IDLE -> Color.parseColor("#D4D4D4")
            OrbState.LISTENING -> Color.parseColor("#4ADE80")
            OrbState.THINKING -> Color.parseColor("#93C5FD")
            OrbState.SPEAKING -> Color.parseColor("#FFFFFF")
        }
        val glowRadius = maxR * (0.68f + pulse * 0.12f + ampBoost).coerceAtMost(1.0f)
        glowPaint.shader = RadialGradient(
            cx, cy, glowRadius,
            intArrayOf(primaryColor, Color.argb(70, Color.red(primaryColor), Color.green(primaryColor), Color.blue(primaryColor)), Color.TRANSPARENT),
            floatArrayOf(0.0f, 0.50f, 1.0f),
            Shader.TileMode.CLAMP
        )
        canvas.drawCircle(cx, cy, glowRadius, glowPaint)
        ringPaint.color = Color.argb(120, Color.red(primaryColor), Color.green(primaryColor), Color.blue(primaryColor))
        canvas.drawCircle(cx, cy, maxR * (0.56f + pulse * 0.07f + ampBoost * 0.45f), ringPaint)
        corePaint.color = primaryColor
        canvas.drawCircle(cx, cy, maxR * (0.32f + pulse * 0.04f + ampBoost * 0.35f), corePaint)
    }
}
