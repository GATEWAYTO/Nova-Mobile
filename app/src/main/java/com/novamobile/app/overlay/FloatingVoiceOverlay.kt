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
import android.widget.TextView
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.novamobile.app.PhotoViewerActivity
import com.novamobile.app.R
import com.novamobile.app.ui.NovaOrbView
import com.novamobile.app.visual.PhotoStripAdapter
import com.novamobile.app.visual.VisualPhoto

/**
 * Slim floating voice + photo preview overlay shown ONLY when the main app is minimized/closed
 * and triggered via OpenNova wake word. Auto-hides cleanly after completion.
 */
class FloatingVoiceOverlay(private val context: Context) {

    private val windowManager = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val mainHandler = Handler(Looper.getMainLooper())
    private var rootView: View? = null
    private var orbView: NovaOrbView? = null
    private var tvState: TextView? = null
    private var tvQuery: TextView? = null
    private var tvResponse: TextView? = null
    private var rvPhotos: RecyclerView? = null
    private var photoAdapter: PhotoStripAdapter? = null
    private var autoHideRunnable: Runnable? = null

    fun canDraw(): Boolean = Settings.canDrawOverlays(context)

    fun show(stateText: String, queryText: String = "", responseText: String = "", orbState: NovaOrbView.OrbState = NovaOrbView.OrbState.LISTENING) {
        if (!canDraw()) return
        mainHandler.post {
            cancelAutoHide()
            if (rootView == null) {
                attachOverlay()
            }
            orbView?.setOrbState(orbState)
            tvState?.text = stateText
            tvQuery?.text = queryText
            tvQuery?.visibility = if (queryText.isBlank()) View.GONE else View.VISIBLE
            tvResponse?.text = responseText
            tvResponse?.visibility = if (responseText.isBlank()) View.GONE else View.VISIBLE
        }
    }

    fun updatePhotos(photos: List<VisualPhoto>) {
        mainHandler.post {
            if (photos.isEmpty()) {
                rvPhotos?.visibility = View.GONE
            } else {
                rvPhotos?.visibility = View.VISIBLE
                photoAdapter?.submitList(photos)
            }
        }
    }

    fun scheduleAutoHide(delayMs: Long = 7000L) {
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
            try {
                windowManager.removeView(v)
            } catch (_: Exception) {
            }
            rootView = null
        }
    }

    private fun cancelAutoHide() {
        autoHideRunnable?.let { mainHandler.removeCallbacks(it) }
        autoHideRunnable = null
    }

    private fun attachOverlay() {
        val inflater = LayoutInflater.from(context)
        val view = inflater.inflate(R.layout.overlay_voice_popup, null)
        orbView = view.findViewById(R.id.overlayOrb)
        tvState = view.findViewById(R.id.tvOverlayState)
        tvQuery = view.findViewById(R.id.tvOverlayQuery)
        tvResponse = view.findViewById(R.id.tvOverlayResponse)
        rvPhotos = view.findViewById(R.id.rvOverlayPhotos)
        val btnClose = view.findViewById<TextView>(R.id.btnOverlayClose)

        photoAdapter = PhotoStripAdapter(emptyList()) { photo ->
            val intent = Intent(context, PhotoViewerActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                putExtra(PhotoViewerActivity.EXTRA_URL, photo.fullUrl)
                putExtra(PhotoViewerActivity.EXTRA_TITLE, photo.title)
                putExtra(PhotoViewerActivity.EXTRA_CAPTION, photo.caption)
                putExtra(PhotoViewerActivity.EXTRA_SOURCE, photo.sourceUrl)
            }
            context.startActivity(intent)
        }
        rvPhotos?.layoutManager = LinearLayoutManager(context, LinearLayoutManager.HORIZONTAL, false)
        rvPhotos?.adapter = photoAdapter

        btnClose.setOnClickListener { hide() }

        val marginPx = (16 * context.resources.displayMetrics.density).toInt()
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            y = marginPx * 2
        }

        try {
            windowManager.addView(view, params)
            rootView = view
        } catch (_: Exception) {
            rootView = null
        }
    }
}
