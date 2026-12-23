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
        val sourceUrl = intent.getStringExtra(EXTRA_SOURCE).orEmpty()
        findViewById<TextView>(R.id.tvPhotoTitle).text = intent.getStringExtra(EXTRA_TITLE).orEmpty()
        findViewById<TextView>(R.id.tvPhotoCaption).text = intent.getStringExtra(EXTRA_CAPTION).orEmpty()
        if (url.isNotBlank()) findViewById<ZoomableImageView>(R.id.zoomableImage).load(url) { crossfade(true) }
        findViewById<Button>(R.id.btnCloseViewer).setOnClickListener { finish() }
        findViewById<TextView>(R.id.tvPhotoSource).setOnClickListener {
            if (sourceUrl.startsWith("http")) try { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(sourceUrl))) } catch (_: Exception) {}
        }
    }
}
