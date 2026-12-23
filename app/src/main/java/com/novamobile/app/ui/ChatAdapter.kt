package com.novamobile.app.ui

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.novamobile.app.R
import com.novamobile.app.data.ChatMessage
import com.novamobile.app.files.GeneratedFile
import com.novamobile.app.visual.PhotoStripAdapter
import com.novamobile.app.visual.VisualPhoto

class ChatAdapter(
    private val onPhotoClick: (VisualPhoto) -> Unit,
    private val onCopyClick: (String) -> Unit,
    private val onSaveMessageClick: (ChatMessage) -> Unit,
    private val onSavePdfClick: (ChatMessage) -> Unit,
    private val onFileOpen: (GeneratedFile) -> Unit,
    private val onFileShare: (GeneratedFile) -> Unit,
    private val onFileSaveAs: (GeneratedFile) -> Unit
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
        notifyItemInserted(items.lastIndex)
        return items.lastIndex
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
    override fun getItemViewType(position: Int): Int = if (items[position].role == "user") TYPE_USER else TYPE_ASSISTANT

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
            holder.btnCopy.setOnClickListener { onCopyClick(msg.content) }
        } else if (holder is AssistantHolder) {
            holder.tvMeta.text = msg.sourceLabel
            holder.tvMessage.text = msg.content
            holder.btnCopy.setOnClickListener { onCopyClick(msg.content) }
            holder.btnSaveTxt.setOnClickListener { onSaveMessageClick(msg) }
            holder.btnSavePdf.setOnClickListener { onSavePdfClick(msg) }

            if (msg.photos.isNotEmpty()) {
                holder.rvPhotos.visibility = View.VISIBLE
                holder.rvPhotos.layoutManager =
                    LinearLayoutManager(holder.itemView.context, LinearLayoutManager.HORIZONTAL, false)
                holder.rvPhotos.adapter = PhotoStripAdapter(msg.photos, onPhotoClick)
            } else {
                holder.rvPhotos.visibility = View.GONE
                holder.rvPhotos.adapter = null
            }

            if (msg.files.isNotEmpty()) {
                holder.llFiles.visibility = View.VISIBLE
                holder.llFiles.removeAllViews()
                val inflater = LayoutInflater.from(holder.itemView.context)
                for (file in msg.files) {
                    val card = inflater.inflate(R.layout.item_generated_file, holder.llFiles, false)
                    card.findViewById<TextView>(R.id.tvFileExtBadge).text = file.extensionBadge()
                    card.findViewById<TextView>(R.id.tvFileName).text = file.name
                    card.findViewById<TextView>(R.id.tvFileMeta).text = "${file.readableSize()} • ${file.displayLocation}"
                    card.findViewById<TextView>(R.id.btnFileOpen).setOnClickListener { onFileOpen(file) }
                    card.findViewById<TextView>(R.id.btnFileShare).setOnClickListener { onFileShare(file) }
                    card.findViewById<TextView>(R.id.btnFileSaveAs).setOnClickListener { onFileSaveAs(file) }
                    holder.llFiles.addView(card)
                }
            } else {
                holder.llFiles.removeAllViews()
                holder.llFiles.visibility = View.GONE
            }
        }
    }

    override fun getItemCount(): Int = items.size

    class UserHolder(view: View) : RecyclerView.ViewHolder(view) {
        val tvMessage: TextView = view.findViewById(R.id.tvUserMessage)
        val btnCopy: TextView = view.findViewById(R.id.btnCopyUser)
    }

    class AssistantHolder(view: View) : RecyclerView.ViewHolder(view) {
        val tvMeta: TextView = view.findViewById(R.id.tvAssistantMeta)
        val btnCopy: TextView = view.findViewById(R.id.btnCopyAssistant)
        val btnSaveTxt: TextView = view.findViewById(R.id.btnSaveAssistantTxt)
        val btnSavePdf: TextView = view.findViewById(R.id.btnSaveAssistantPdf)
        val rvPhotos: RecyclerView = view.findViewById(R.id.rvPhotoStrip)
        val tvMessage: TextView = view.findViewById(R.id.tvAssistantMessage)
        val llFiles: LinearLayout = view.findViewById(R.id.llGeneratedFiles)
    }
}
