package com.novamobile.app.automation

import android.accessibilityservice.AccessibilityService
import android.graphics.Bitmap
import android.os.Build
import android.util.Base64
import android.view.Display
import android.view.accessibility.AccessibilityEvent
import androidx.annotation.RequiresApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import kotlin.coroutines.resume

class NovaAccessibilityService : AccessibilityService() {

    companion object {
        @Volatile
        var instance: NovaAccessibilityService? = null
            private set
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}
    override fun onInterrupt() {}

    override fun onDestroy() {
        instance = null
        super.onDestroy()
    }

    fun goHome(): Boolean = performGlobalAction(GLOBAL_ACTION_HOME)
    fun goBack(): Boolean = performGlobalAction(GLOBAL_ACTION_BACK)
    fun openRecents(): Boolean = performGlobalAction(GLOBAL_ACTION_RECENTS)

    suspend fun captureScreenJpegBase64(maxDim: Int = 960, quality: Int = 72): Result<String> {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            return Result.failure(
                IllegalStateException("Silent screen capture needs Android 11 (API 30) or higher.")
            )
        }
        val bitmap = captureScreenBitmapApi30().getOrElse { return Result.failure(it) }

        return withContext(Dispatchers.Default) {
            try {
                val scaled = scaleDownBitmap(bitmap, maxDim)
                if (scaled !== bitmap) bitmap.recycle()
                val out = ByteArrayOutputStream()
                scaled.compress(Bitmap.CompressFormat.JPEG, quality, out)
                scaled.recycle()
                Result.success(Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP))
            } catch (e: Exception) {
                try {
                    if (!bitmap.isRecycled) bitmap.recycle()
                } catch (_: Exception) {
                }
                Result.failure(e)
            }
        }
    }

    @RequiresApi(Build.VERSION_CODES.R)
    private suspend fun captureScreenBitmapApi30(): Result<Bitmap> =
        suspendCancellableCoroutine { cont ->
            try {
                takeScreenshot(
                    Display.DEFAULT_DISPLAY,
                    mainExecutor,
                    object : TakeScreenshotCallback {
                        override fun onSuccess(screenshot: ScreenshotResult) {
                            val hwBuffer = screenshot.hardwareBuffer
                            var wrapped: Bitmap? = null
                            try {
                                wrapped = Bitmap.wrapHardwareBuffer(hwBuffer, screenshot.colorSpace)
                                val soft = wrapped?.copy(Bitmap.Config.ARGB_8888, false)
                                if (soft == null) {
                                    if (cont.isActive) {
                                        cont.resume(Result.failure(IllegalStateException("Failed to decode screenshot buffer.")))
                                    }
                                    return
                                }
                                if (cont.isActive) cont.resume(Result.success(soft)) else soft.recycle()
                            } catch (e: Exception) {
                                if (cont.isActive) cont.resume(Result.failure(e))
                            } finally {
                                wrapped?.recycle()
                                hwBuffer.close()
                            }
                        }

                        override fun onFailure(errorCode: Int) {
                            val msg = when (errorCode) {
                                ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT ->
                                    "Too fast — wait 1 second and try again."
                                ERROR_TAKE_SCREENSHOT_NO_ACCESSIBILITY_ACCESS ->
                                    "Turn Nova Hands-Free Automation OFF and back ON in Accessibility settings."
                                ERROR_TAKE_SCREENSHOT_SECURE_WINDOW ->
                                    "This app blocks screenshots (secure screen)."
                                else -> "Screenshot failed (error $errorCode)."
                            }
                            if (cont.isActive) cont.resume(Result.failure(IllegalStateException(msg)))
                        }
                    }
                )
            } catch (e: Exception) {
                if (cont.isActive) cont.resume(Result.failure(e))
            }
        }

    private fun scaleDownBitmap(src: Bitmap, maxDim: Int): Bitmap {
        val largest = maxOf(src.width, src.height)
        if (largest <= maxDim || largest <= 0) return src
        val ratio = maxDim.toFloat() / largest.toFloat()
        return Bitmap.createScaledBitmap(
            src,
            (src.width * ratio).toInt().coerceAtLeast(1),
            (src.height * ratio).toInt().coerceAtLeast(1),
            true
        )
    }
}
