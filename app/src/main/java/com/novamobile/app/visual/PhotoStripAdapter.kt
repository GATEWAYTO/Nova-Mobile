package com.novamobile.app.visual

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import coil.load
import com.novamobile.app.R

class PhotoStripAdapter(
    private var items: List<VisualPhoto>,
    private val onPhotoClick: (VisualPhoto) -> Unit
) : RecyclerView.Adapter<PhotoStripAdapter.PhotoHolder>() {

    fun submitList(newItems: List<VisualPhoto>) {
        items = newItems
        notifyDataSetChanged()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): PhotoHolder {
        val view = LayoutInflater.from(parent.context)
            .inflate(R.layout.item_photo_thumb, parent, false)
        return PhotoHolder(view)
    }

    override fun onBindViewHolder(holder: PhotoHolder, position: Int) {
        val item = items[position]
        holder.tvCaption.text = item.title
        holder.ivThumb.load(item.thumbUrl) {
            crossfade(false)
            size(640, 480)
        }
        holder.itemView.setOnClickListener { onPhotoClick(item) }
    }

    override fun getItemCount(): Int = items.size

    class PhotoHolder(view: View) : RecyclerView.ViewHolder(view) {
        val ivThumb: ImageView = view.findViewById(R.id.ivThumb)
        val tvCaption: TextView = view.findViewById(R.id.tvThumbCaption)
    }
}
