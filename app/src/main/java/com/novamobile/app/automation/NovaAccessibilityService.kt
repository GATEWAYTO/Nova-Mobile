package com.novamobile.app.automation

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Bitmap
import android.graphics.Path
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.util.Base64
import android.view.Display
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.annotation.RequiresApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.util.Locale
import kotlin.coroutines.resume

data class UiNodeSummary(
    val id: Int,
    val label: String,
    val className: String,
    val viewId: String,
    val clickable: Boolean,
    val editable: Boolean,
    val scrollable: Boolean,
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int
) {
    fun centerX(): Float = (left + right) / 2f
    fun centerY(): Float = (top + bottom) / 2f

    fun toCompactLine(): String {
        val kind = when {
            editable -> "INPUT"
            clickable -> "BTN"
            scrollable -> "LIST"
            else -> "TXT"
        }
        val cleanLabel = label.replace("\n", " ").replace(Regex("\\s+"), " ").trim().take(60)
        return "[$id] ($kind) \"$cleanLabel\""
    }
}

class NovaAccessibilityService : AccessibilityService() {

    companion object {
        @Volatile var instance: NovaAccessibilityService? = null
            private set
    }

    @Volatile private var lastScreenNodes: List<UiNodeSummary> = emptyList()

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // Intentionally lightweight — UI tree is inspected on-demand to preserve 2 GB RAM & battery
    }

    override fun onInterrupt() {}

    override fun onDestroy() {
        lastScreenNodes = emptyList()
        instance = null
        super.onDestroy()
    }

    fun goHome(): Boolean = performGlobalAction(GLOBAL_ACTION_HOME)
    fun goBack(): Boolean = performGlobalAction(GLOBAL_ACTION_BACK)
    fun openRecents(): Boolean = performGlobalAction(GLOBAL_ACTION_RECENTS)
    fun openNotifications(): Boolean = performGlobalAction(GLOBAL_ACTION_NOTIFICATIONS)

    fun getCurrentPackageName(): String {
        return try {
            rootInActiveWindow?.packageName?.toString().orEmpty()
        } catch (_: Exception) {
            ""
        }
    }

    /**
     * Memory-safe bounded UI tree inspector for the Cloud Voice Agent (max 40 nodes, max depth 15).
     * Never retains AccessibilityNodeInfo references past traversal.
     */
    fun dumpInteractiveNodes(maxNodes: Int = 40, maxDepth: Int = 15): List<UiNodeSummary> {
        val root = try { rootInActiveWindow } catch (_: Exception) { null } ?: return emptyList()
        val results = mutableListOf<UiNodeSummary>()
        val bounds = Rect()

        fun visit(node: AccessibilityNodeInfo?, depth: Int) {
            if (node == null || depth > maxDepth || results.size >= maxNodes) return
            if (!node.isVisibleToUser) return

            val text = node.text?.toString()?.trim().orEmpty()
            val desc = node.contentDescription?.toString()?.trim().orEmpty()
            val hint = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                node.hintText?.toString()?.trim().orEmpty()
            } else ""
            val label = when {
                text.isNotEmpty() -> text
                desc.isNotEmpty() -> desc
                hint.isNotEmpty() -> hint
                else -> ""
            }
            val cls = node.className?.toString()?.substringAfterLast('.').orEmpty()
            val viewId = node.viewIdResourceName?.substringAfterLast('/').orEmpty()
            val isEditable = node.isEditable || cls.contains("EditText", ignoreCase = true)
            val isClickable = node.isClickable
            val isScrollable = node.isScrollable

            if ((isClickable || isEditable || (label.isNotEmpty() && label.length >= 2)) &&
                (label.isNotEmpty() || isEditable || viewId.isNotEmpty())
            ) {
                node.getBoundsInScreen(bounds)
                if (bounds.width() > 4 && bounds.height() > 4) {
                    val effectiveLabel = if (label.isNotEmpty()) label else viewId.ifBlank { cls }
                    results.add(
                        UiNodeSummary(
                            id = results.size + 1,
                            label = effectiveLabel.take(80),
                            className = cls,
                            viewId = viewId,
                            clickable = isClickable,
                            editable = isEditable,
                            scrollable = isScrollable,
                            left = bounds.left,
                            top = bounds.top,
                            right = bounds.right,
                            bottom = bounds.bottom
                        )
                    )
                }
            }

            val count = node.childCount
            for (i in 0 until count) {
                if (results.size >= maxNodes) break
                val child = try { node.getChild(i) } catch (_: Exception) { null }
                visit(child, depth + 1)
            }
        }

        try {
            visit(root, 0)
        } catch (_: Exception) {
        }
        lastScreenNodes = results
        return results
    }

    fun getLastNodeById(id: Int): UiNodeSummary? = lastScreenNodes.firstOrNull { it.id == id }

    /**
     * 100% offline screen reader for blind/accessible users — reads all visible text on screen cleanly.
     */
    fun readScreenText(maxChars: Int = 1800): String {
        val root = try { rootInActiveWindow } catch (_: Exception) { null }
            ?: return "Unable to read the current screen."
        val seen = LinkedHashSet<String>()

        fun collect(node: AccessibilityNodeInfo?, depth: Int) {
            if (node == null || depth > 16 || seen.size >= 80) return
            if (!node.isVisibleToUser) return
            val t = node.text?.toString()?.trim().orEmpty()
            val d = node.contentDescription?.toString()?.trim().orEmpty()
            if (t.isNotEmpty()) seen.add(t)
            else if (d.isNotEmpty()) seen.add(d)

            for (i in 0 until node.childCount) {
                if (seen.size >= 80) break
                val child = try { node.getChild(i) } catch (_: Exception) { null }
                collect(child, depth + 1)
            }
        }

        try {
            collect(root, 0)
        } catch (_: Exception) {
        }

        if (seen.isEmpty()) return "No readable text found on this screen."
        return seen.joinToString(". ").take(maxChars)
    }

    suspend fun clickNodeById(targetId: Int): Boolean {
        val summary = getLastNodeById(targetId) ?: return false
        val clickedNode = tryClickMatchingNode(summary)
        if (clickedNode) return true
        return tapAt(summary.centerX(), summary.centerY())
    }

    suspend fun typeTextIntoNode(targetId: Int, textToType: String): Boolean {
        val summary = getLastNodeById(targetId)
        val root = try { rootInActiveWindow } catch (_: Exception) { null } ?: return false

        // 1. Try setting text on matching editable node
        val targetNode = if (summary != null) findMatchingNode(root, summary, 0) else null
        if (targetNode != null) {
            if (targetNode.isClickable) targetNode.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            targetNode.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
            val args = Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, textToType)
            }
            if (targetNode.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)) {
                return true
            }
        }

        // 2. Fallback: tap node bounds to focus keyboard, then set text on focused input
        if (summary != null) {
            tapAt(summary.centerX(), summary.centerY())
            kotlinx.coroutines.delay(350L)
        }
        val focused = try {
            rootInActiveWindow?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
        } catch (_: Exception) { null }

        val editableFallback = focused ?: findFirstEditable(rootInActiveWindow, 0)
        if (editableFallback != null) {
            val args = Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, textToType)
            }
            return editableFallback.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
        }
        return false
    }

    fun triggerImeSubmitOnFocused(): Boolean {
        val root = try { rootInActiveWindow } catch (_: Exception) { null } ?: return false
        val focused = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) ?: findFirstEditable(root, 0) ?: return false
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            if (focused.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)) {
                return true
            }
        }
        // Fallback: tap a visible "Search" or "Send" button
        val nodes = dumpInteractiveNodes(40, 15)
        val submitNode = nodes.firstOrNull { n ->
            val l = n.label.lowercase(Locale.ROOT)
            n.clickable && (l == "search" || l == "send" || l.contains("send") || l == "go")
        }
        return if (submitNode != null) tryClickMatchingNode(submitNode) else false
    }

    suspend fun tapAt(x: Float, y: Float): Boolean = suspendCancellableCoroutine { cont ->
        try {
            val safeX = x.coerceAtLeast(1f)
            val safeY = y.coerceAtLeast(1f)
            val path = Path().apply { moveTo(safeX, safeY) }
            val stroke = GestureDescription.StrokeDescription(path, 0L, 65L)
            val gesture = GestureDescription.Builder().addStroke(stroke).build()
            val dispatched = dispatchGesture(gesture, object : GestureResultCallback() {
                override fun onCompleted(gestureDescription: GestureDescription?) {
                    if (cont.isActive) cont.resume(true)
                }
                override fun onCancelled(gestureDescription: GestureDescription?) {
                    if (cont.isActive) cont.resume(false)
                }
            }, null)
            if (!dispatched && cont.isActive) cont.resume(false)
        } catch (_: Exception) {
            if (cont.isActive) cont.resume(false)
        }
    }

    suspend fun scrollScreen(down: Boolean): Boolean = suspendCancellableCoroutine { cont ->
        try {
            val dm = resources.displayMetrics
            val cx = dm.widthPixels * 0.5f
            val startY = if (down) dm.heightPixels * 0.74f else dm.heightPixels * 0.28f
            val endY = if (down) dm.heightPixels * 0.26f else dm.heightPixels * 0.74f
            val path = Path().apply {
                moveTo(cx, startY)
                lineTo(cx, endY)
            }
            val stroke = GestureDescription.StrokeDescription(path, 0L, 320L)
            val gesture = GestureDescription.Builder().addStroke(stroke).build()
            val dispatched = dispatchGesture(gesture, object : GestureResultCallback() {
                override fun onCompleted(gestureDescription: GestureDescription?) {
                    if (cont.isActive) cont.resume(true)
                }
                override fun onCancelled(gestureDescription: GestureDescription?) {
                    if (cont.isActive) cont.resume(false)
                }
            }, null)
            if (!dispatched && cont.isActive) cont.resume(false)
        } catch (_: Exception) {
            if (cont.isActive) cont.resume(false)
        }
    }

    private fun tryClickMatchingNode(summary: UiNodeSummary): Boolean {
        val root = try { rootInActiveWindow } catch (_: Exception) { null } ?: return false
        val match = findMatchingNode(root, summary, 0) ?: return false
        var cur: AccessibilityNodeInfo? = match
        var hops = 0
        while (cur != null && hops < 5) {
            if (cur.isClickable && cur.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                return true
            }
            cur = cur.parent
            hops++
        }
        return false
    }

    private fun findMatchingNode(node: AccessibilityNodeInfo?, target: UiNodeSummary, depth: Int): AccessibilityNodeInfo? {
        if (node == null || depth > 16) return null
        val rect = Rect()
        node.getBoundsInScreen(rect)
        if (kotlin.math.abs(rect.left - target.left) <= 6 &&
            kotlin.math.abs(rect.top - target.top) <= 6 &&
            kotlin.math.abs(rect.right - target.right) <= 6 &&
            kotlin.math.abs(rect.bottom - target.bottom) <= 6
        ) {
            return node
        }
        for (i in 0 until node.childCount) {
            val found = findMatchingNode(try { node.getChild(i) } catch (_: Exception) { null }, target, depth + 1)
            if (found != null) return found
        }
        return null
    }

    private fun findFirstEditable(node: AccessibilityNodeInfo?, depth: Int): AccessibilityNodeInfo? {
        if (node == null || depth > 16) return null
        if (node.isVisibleToUser && node.isEditable) return node
        for (i in 0 until node.childCount) {
            val found = findFirstEditable(try { node.getChild(i) } catch (_: Exception) { null }, depth + 1)
            if (found != null) return found
        }
        return null
    }

    suspend fun captureScreenJpegBase64(maxDim: Int = 960, quality: Int = 72): Result<String> {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            return Result.failure(IllegalStateException("Silent screen capture needs Android 11 (API 30) or higher."))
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
                try { if (!bitmap.isRecycled) bitmap.recycle() } catch (_: Exception) {}
                Result.failure(e)
            }
        }
    }

    @RequiresApi(Build.VERSION_CODES.R)
    private suspend fun captureScreenBitmapApi30(): Result<Bitmap> = suspendCancellableCoroutine { cont ->
        try {
            takeScreenshot(Display.DEFAULT_DISPLAY, mainExecutor, object : TakeScreenshotCallback {
                override fun onSuccess(screenshot: ScreenshotResult) {
                    val hwBuffer = screenshot.hardwareBuffer
                    var wrapped: Bitmap? = null
                    try {
                        wrapped = Bitmap.wrapHardwareBuffer(hwBuffer, screenshot.colorSpace)
                        val soft = wrapped?.copy(Bitmap.Config.ARGB_8888, false)
                        if (soft == null) {
                            if (cont.isActive) cont.resume(Result.failure(IllegalStateException("Failed to decode screenshot buffer.")))
                            return
                        }
                        if (cont.isActive) cont.resume(Result.success(soft)) else soft.recycle()
                    } catch (e: Exception) {
                        if (cont.isActive) cont.resume(Result.failure(e))
                    } finally {
                        wrapped?.recycle(); hwBuffer.close()
                    }
                }
                override fun onFailure(errorCode: Int) {
                    val msg = when (errorCode) {
                        ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT -> "Too fast — wait 1 second and try again."
                        ERROR_TAKE_SCREENSHOT_NO_ACCESSIBILITY_ACCESS -> "Turn Nova Hands-Free Automation OFF and back ON in Accessibility settings."
                        ERROR_TAKE_SCREENSHOT_SECURE_WINDOW -> "This app blocks screenshots (secure screen)."
                        else -> "Screenshot failed (error $errorCode)."
                    }
                    if (cont.isActive) cont.resume(Result.failure(IllegalStateException(msg)))
                }
            })
        } catch (e: Exception) {
            if (cont.isActive) cont.resume(Result.failure(e))
        }
    }

    private fun scaleDownBitmap(src: Bitmap, maxDim: Int): Bitmap {
        val largest = maxOf(src.width, src.height)
        if (largest <= maxDim || largest <= 0) return src
        val ratio = maxDim.toFloat() / largest.toFloat()
        return Bitmap.createScaledBitmap(src, (src.width * ratio).toInt().coerceAtLeast(1), (src.height * ratio).toInt().coerceAtLeast(1), true)
    }
}
