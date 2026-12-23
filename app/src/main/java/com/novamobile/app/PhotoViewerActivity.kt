package com.novamobile.app

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.widget.Button
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import coil.load
import com.novamobile.app.visual.ZoomableImageView

class PhotoViewerActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_URL = "extra_url"
        const val EXTRA_TITLE = "extra_title"
        const val EXTRA_CAPTION = "extra_caption"
        const val EXTRA_SOURCE = "extra_source"
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_photo_viewer)

        val url = intent.getStringExtra(EXTRA_URL).orEmpty()
        val title = intent.getStringExtra(EXTRA_TITLE).orEmpty()
        val caption = intent.getStringExtra(EXTRA_CAPTION).orEmpty()
        val sourceUrl = intent.getStringExtra(EXTRA_SOURCE).orEmpty()

        val ivZoom = findViewById<ZoomableImageView>(R.id.zoomableImage)
        val tvTitle = findViewById<TextView>(R.id.tvPhotoTitle)
        val tvCaption = findViewById<TextView>(R.id.tvPhotoCaption)
        val tvSource = findViewById<TextView>(R.id.tvPhotoSource)

        tvTitle.text = title
        tvCaption.text = caption

        if (url.isNotBlank()) {
            ivZoom.load(url) {
                crossfade(true)
            }
        }

        findViewById<Button>(R.id.btnCloseViewer).setOnClickListener { finish() }

        tvSource.setOnClickListener {
            if (sourceUrl.startsWith("http")) {
                try {
                    startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(sourceUrl)))
                } catch (_: Exception) {
                }
            }
        }
    }
}
