package com.novamobile.app.ui

import android.util.TypedValue
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.novamobile.app.R
import com.novamobile.app.data.ChatMessage
import com.novamobile.app.files.GeneratedFile
import com.novamobile.app.visual.PhotoStripAdapter
import com.novamobile.app.visual.VisualPhoto

class ChatAdapter(
    private val onPhotoClick: (VisualPhoto) -> Unit,
    private val onSpeakClick: (ChatMessage) -> Unit,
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
        private val CODE_FENCE_REGEX = Regex("```([a-zA-Z0-9_+#.-]*)\\s*\\n([\\s\\S]*?)```")
    }

    private val items = mutableListOf<ChatMessage>()

    fun setMessages(messages: List<ChatMessage>) {
        items.clear(); items.addAll(messages); notifyDataSetChanged()
    }

    fun addMessage(msg: ChatMessage): Int {
        items.add(msg); notifyItemInserted(items.lastIndex); return items.lastIndex
    }

    fun updateMessageAt(index: Int, updated: ChatMessage) {
        if (index in items.indices) { items[index] = updated; notifyItemChanged(index) }
    }

    fun clear() { items.clear(); notifyDataSetChanged() }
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
            holder.btnSpeak.setOnClickListener { onSpeakClick(msg) }
            holder.btnCopy.setOnClickListener { onCopyClick(msg.content) }
            holder.btnSaveTxt.setOnClickListener { onSaveMessageClick(msg) }
            holder.btnSavePdf.setOnClickListener { onSavePdfClick(msg) }

            renderMessageSegments(holder.llSegments, holder.tvMessage, msg.content)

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

    private fun renderMessageSegments(container: LinearLayout, fallbackTv: TextView, content: String) {
        container.removeAllViews()
        val matches = CODE_FENCE_REGEX.findAll(content).toList()
        if (matches.isEmpty()) {
            container.visibility = View.GONE
            fallbackTv.visibility = View.VISIBLE
            fallbackTv.text = content
            return
        }

        fallbackTv.visibility = View.GONE
        container.visibility = View.VISIBLE
        val ctx = container.context
        val inflater = LayoutInflater.from(ctx)
        var cursor = 0

        for (match in matches) {
            val prose = content.substring(cursor, match.range.first).trim()
            if (prose.isNotEmpty()) {
                container.addView(makeProseTextView(ctx, prose))
            }
            val lang = match.groupValues[1].trim().ifEmpty { "code" }
            val code = match.groupValues[2].trimEnd('\n', '\r')
            val codeView = inflater.inflate(R.layout.item_code_block, container, false)
            codeView.findViewById<TextView>(R.id.tvCodeLang).text = lang
            codeView.findViewById<TextView>(R.id.tvCodeContent).text = code
            codeView.findViewById<ImageButton>(R.id.btnCopyCode).setOnClickListener {
                onCopyClick(code)
            }
            container.addView(codeView)
            cursor = match.range.last + 1
        }

        val trailing = content.substring(cursor).trim()
        if (trailing.isNotEmpty()) {
            container.addView(makeProseTextView(ctx, trailing))
        }
    }

    private fun makeProseTextView(ctx: android.content.Context, text: String): TextView {
        return TextView(ctx).apply {
            this.text = text
            setTextColor(ContextCompat.getColor(ctx, R.color.text_primary))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setLineSpacing(2f, 1f)
            setTextIsSelectable(true)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = 4
                bottomMargin = 4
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
        val btnSpeak: ImageButton = view.findViewById(R.id.btnSpeakAssistant)
        val btnCopy: ImageButton = view.findViewById(R.id.btnCopyAssistant)
        val btnSaveTxt: ImageButton = view.findViewById(R.id.btnSaveAssistantTxt)
        val btnSavePdf: ImageButton = view.findViewById(R.id.btnSaveAssistantPdf)
        val rvPhotos: RecyclerView = view.findViewById(R.id.rvPhotoStrip)
        val llSegments: LinearLayout = view.findViewById(R.id.llMessageSegments)
        val tvMessage: TextView = view.findViewById(R.id.tvAssistantMessage)
        val llFiles: LinearLayout = view.findViewById(R.id.llGeneratedFiles)
    }
}
