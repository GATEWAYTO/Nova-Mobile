package com.novamobile.app.overlay

import android.content.Context
import android.content.Intent
import android.graphics.PixelFormat
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.WindowManager
import android.widget.ScrollView
import android.widget.TextView
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.novamobile.app.PhotoViewerActivity
import com.novamobile.app.R
import com.novamobile.app.ui.NovaOrbView
import com.novamobile.app.visual.PhotoStripAdapter
import com.novamobile.app.visual.VisualPhoto

/**
 * Clean AMOLED black floating wake-word popup (Nova PC style, without CPU/RAM).
 * Shows only: AI thinking/live status, AI answer caption text, and explanation pictures.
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
        val view = LayoutInflater.from(context).inflate(R.layout.overlay_voice_popup, null)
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

        val topOffsetPx = (24 * context.resources.displayMetrics.density).toInt()
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            y = topOffsetPx
        }

        try {
            windowManager.addView(view, params)
            rootView = view
        } catch (_: Exception) {
            rootView = null
        }
    }
}
