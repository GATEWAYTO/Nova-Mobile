package com.novamobile.app.overlay

import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.novamobile.app.PhotoViewerActivity
import com.novamobile.app.R
import com.novamobile.app.ui.CockpitGlassDrawable
import com.novamobile.app.ui.NovaOrbView
import com.novamobile.app.visual.PhotoStripAdapter
import com.novamobile.app.visual.VisualPhoto

/**
 * Translucent glass-cockpit floating wake-word popup (no CPU/RAM telemetry).
 * Displays only: AI thinking/live status, explanation pictures, and live caption text.
 * Uses Android 12+ cross-window frosted blur when available, falling back cleanly to
 * chamfered translucent ocean-black glass on Android 9-11.
 */
class FloatingVoiceOverlay(private val context: Context) {
    private val windowManager = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val mainHandler = Handler(Looper.getMainLooper())
    private var rootView: View? = null
    private var orbView: NovaOrbView? = null
    private var tvState: TextView? = null
    private var svCaption: ScrollView? = null
    private var tvResponse: TextView? = null
    private var rvPhotos: RecyclerView? = null
    private var photoAdapter: PhotoStripAdapter? = null
    private var autoHideRunnable: Runnable? = null

    fun canDraw(): Boolean = Settings.canDrawOverlays(context)

    fun show(
        statusText: String,
        captionText: String = "",
        orbState: NovaOrbView.OrbState = NovaOrbView.OrbState.LISTENING
    ) {
        if (!canDraw()) return
        mainHandler.post {
            cancelAutoHide()
            if (rootView == null) attachOverlay()
            orbView?.setOrbState(orbState)
            tvState?.text = statusText
            if (captionText.isBlank()) {
                svCaption?.visibility = View.GONE
            } else {
                svCaption?.visibility = View.VISIBLE
                tvResponse?.text = captionText
                svCaption?.post { svCaption?.fullScroll(View.FOCUS_DOWN) }
            }
        }
    }

    fun updatePhotos(photos: List<VisualPhoto>) {
        mainHandler.post {
            rvPhotos?.visibility = if (photos.isEmpty()) View.GONE else View.VISIBLE
            if (photos.isNotEmpty()) photoAdapter?.submitList(photos)
        }
    }

    fun scheduleAutoHide(delayMs: Long = 14000L) {
        mainHandler.post {
            cancelAutoHide()
            val r = Runnable { hide() }
            autoHideRunnable = r
            mainHandler.postDelayed(r, delayMs)
        }
    }

    fun hide() {
        mainHandler.post {
            cancelAutoHide()
            val v = rootView ?: return@post
            try { windowManager.removeView(v) } catch (_: Exception) {}
            rootView = null
        }
    }

    private fun cancelAutoHide() {
        autoHideRunnable?.let { mainHandler.removeCallbacks(it) }
        autoHideRunnable = null
    }

    private fun attachOverlay() {
        val density = context.resources.displayMetrics.density
        val view = LayoutInflater.from(context).inflate(R.layout.overlay_voice_popup, null)
        val glassCard = view.findViewById<LinearLayout>(R.id.overlayGlassCard)
        glassCard.background = CockpitGlassDrawable(
            fillColor = Color.parseColor("#B0030A14"),
            borderColor = Color.parseColor("#A838BDF8"),
            glowColor = Color.parseColor("#9BE7FF"),
            chamferPx = 14f * density,
            borderWidthPx = 1.2f * density,
            drawLightBars = true,
            drawCornerTicks = true
        )

        orbView = view.findViewById(R.id.overlayOrb)
        tvState = view.findViewById(R.id.tvOverlayState)
        svCaption = view.findViewById(R.id.svOverlayCaption)
        tvResponse = view.findViewById(R.id.tvOverlayResponse)
        rvPhotos = view.findViewById(R.id.rvOverlayPhotos)
        photoAdapter = PhotoStripAdapter(emptyList()) { photo ->
            context.startActivity(Intent(context, PhotoViewerActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                putExtra(PhotoViewerActivity.EXTRA_URL, photo.fullUrl)
                putExtra(PhotoViewerActivity.EXTRA_TITLE, photo.title)
                putExtra(PhotoViewerActivity.EXTRA_CAPTION, photo.caption)
                putExtra(PhotoViewerActivity.EXTRA_SOURCE, photo.sourceUrl)
            })
        }
        rvPhotos?.layoutManager = LinearLayoutManager(context, LinearLayoutManager.HORIZONTAL, false)
        rvPhotos?.adapter = photoAdapter
        view.findViewById<TextView>(R.id.btnOverlayClose).setOnClickListener { hide() }

        val targetWidth = (context.resources.displayMetrics.widthPixels * 0.94f).toInt()
        val topOffsetPx = (24 * density).toInt()
        var flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN

        val params = WindowManager.LayoutParams(
            targetWidth,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            flags,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            y = topOffsetPx
        }

        // Enable real frosted cross-window blur on Android 12+ (API 31+) where supported
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            try {
                if (windowManager.isCrossWindowBlurEnabled) {
                    params.flags = params.flags or WindowManager.LayoutParams.FLAG_BLUR_BEHIND
                    params.blurBehindRadius = (18 * density).toInt().coerceIn(8, 40)
                    params.dimAmount = 0f
                }
            } catch (_: Exception) {
                // Keep clean translucent glass fallback on ROMs without overlay blur support
            }
        }

        try {
            windowManager.addView(view, params)
            rootView = view
        } catch (_: Exception) {
            rootView = null
        }
    }
}
