package com.novamobile.app.ui

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.novamobile.app.R
import com.novamobile.app.data.ChatMessage
import com.novamobile.app.visual.PhotoStripAdapter
import com.novamobile.app.visual.VisualPhoto

class ChatAdapter(
    private val onPhotoClick: (VisualPhoto) -> Unit
) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {

    companion object {
        private const val TYPE_USER = 1
        private const val TYPE_ASSISTANT = 2
    }

    private val items = mutableListOf<ChatMessage>()

    fun setMessages(messages: List<ChatMessage>) {
        items.clear()
        items.addAll(messages)
        notifyDataSetChanged()
    }

    fun addMessage(msg: ChatMessage): Int {
        items.add(msg)
        val idx = items.lastIndex
        notifyItemInserted(idx)
        return idx
    }

    fun updateMessageAt(index: Int, updated: ChatMessage) {
        if (index in items.indices) {
            items[index] = updated
            notifyItemChanged(index)
        }
    }

    fun clear() {
        items.clear()
        notifyDataSetChanged()
    }

    fun getHistorySnapshot(): List<ChatMessage> = items.toList()

    override fun getItemViewType(position: Int): Int {
        return if (items[position].role == "user") TYPE_USER else TYPE_ASSISTANT
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        val inflater = LayoutInflater.from(parent.context)
        return if (viewType == TYPE_USER) {
            UserHolder(inflater.inflate(R.layout.item_chat_user, parent, false))
        } else {
            AssistantHolder(inflater.inflate(R.layout.item_chat_assistant, parent, false))
        }
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        val msg = items[position]
        if (holder is UserHolder) {
            holder.tvMessage.text = msg.content
        } else if (holder is AssistantHolder) {
            holder.tvMeta.text = msg.sourceLabel
            holder.tvMessage.text = msg.content
            if (msg.photos.isNotEmpty()) {
                holder.rvPhotos.visibility = View.VISIBLE
                holder.rvPhotos.layoutManager =
                    LinearLayoutManager(holder.itemView.context, LinearLayoutManager.HORIZONTAL, false)
                holder.rvPhotos.adapter = PhotoStripAdapter(msg.photos, onPhotoClick)
            } else {
                holder.rvPhotos.visibility = View.GONE
                holder.rvPhotos.adapter = null
            }
        }
    }

    override fun getItemCount(): Int = items.size

    class UserHolder(view: View) : RecyclerView.ViewHolder(view) {
        val tvMessage: TextView = view.findViewById(R.id.tvUserMessage)
    }

    class AssistantHolder(view: View) : RecyclerView.ViewHolder(view) {
        val tvMeta: TextView = view.findViewById(R.id.tvAssistantMeta)
        val rvPhotos: RecyclerView = view.findViewById(R.id.rvPhotoStrip)
        val tvMessage: TextView = view.findViewById(R.id.tvAssistantMessage)
    }
}
