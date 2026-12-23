package com.novamobile.app.visual

import android.content.Context
import android.graphics.Matrix
import android.graphics.PointF
import android.util.AttributeSet
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import androidx.appcompat.widget.AppCompatImageView

class ZoomableImageView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : AppCompatImageView(context, attrs, defStyleAttr) {

    private val matrixValues = FloatArray(9)
    private val drawMatrix = Matrix()
    private val lastTouch = PointF()
    private var currentScale = 1f
    private val minScale = 1f
    private val maxScale = 4.5f
    private var dragging = false

    private val scaleDetector = ScaleGestureDetector(
        context,
        object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScale(detector: ScaleGestureDetector): Boolean {
                val factor = detector.scaleFactor
                val targetScale = (currentScale * factor).coerceIn(minScale, maxScale)
                val applied = targetScale / currentScale
                currentScale = targetScale
                drawMatrix.postScale(applied, applied, detector.focusX, detector.focusY)
                imageMatrix = drawMatrix
                return true
            }
        }
    )

    private val gestureDetector = GestureDetector(
        context,
        object : GestureDetector.SimpleOnGestureListener() {
            override fun onDoubleTap(e: MotionEvent): Boolean {
                if (currentScale > 1.2f) {
                    resetZoom()
                } else {
                    currentScale = 2.5f
                    drawMatrix.setScale(currentScale, currentScale, e.x, e.y)
                    imageMatrix = drawMatrix
                }
                return true
            }
        }
    )

    init {
        scaleType = ScaleType.FIT_CENTER
    }

    fun resetZoom() {
        currentScale = 1f
        drawMatrix.reset()
        scaleType = ScaleType.FIT_CENTER
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (scaleType != ScaleType.MATRIX && (event.pointerCount > 1 || currentScale > 1f)) {
            drawMatrix.set(imageMatrix)
            scaleType = ScaleType.MATRIX
        }
        scaleDetector.onTouchEvent(event)
        gestureDetector.onTouchEvent(event)

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                lastTouch.set(event.x, event.y)
                dragging = currentScale > 1f
            }
            MotionEvent.ACTION_MOVE -> {
                if (dragging && !scaleDetector.isInProgress && currentScale > 1f) {
                    val dx = event.x - lastTouch.x
                    val dy = event.y - lastTouch.y
                    drawMatrix.postTranslate(dx, dy)
                    imageMatrix = drawMatrix
                    lastTouch.set(event.x, event.y)
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                dragging = false
                drawMatrix.getValues(matrixValues)
                if (currentScale <= 1.02f) {
                    resetZoom()
                }
            }
        }
        return true
    }
}
