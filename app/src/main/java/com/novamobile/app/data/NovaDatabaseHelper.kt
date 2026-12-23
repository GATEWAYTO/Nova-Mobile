package com.novamobile.app.data

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import com.novamobile.app.files.GeneratedFile
import com.novamobile.app.visual.VisualPhoto
import org.json.JSONArray
import org.json.JSONObject

data class ChatMessage(
    val id: Long = 0L,
    val role: String,
    val content: String,
    val sourceLabel: String = "NOVA",
    val photos: List<VisualPhoto> = emptyList(),
    val files: List<GeneratedFile> = emptyList(),
    val timestamp: Long = System.currentTimeMillis(),
    val isCorrupted: Boolean = false
)

data class OfflineNote(
    val id: Long,
    val text: String,
    val createdAt: Long
)

class NovaDatabaseHelper(context: Context) :
    SQLiteOpenHelper(context.applicationContext, "nova_mobile.db", null, 2) {

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE chat_messages (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                role TEXT NOT NULL,
                content TEXT NOT NULL,
                source_label TEXT NOT NULL,
                photos_json TEXT NOT NULL,
                files_json TEXT NOT NULL DEFAULT '[]',
                timestamp INTEGER NOT NULL
            )
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE TABLE offline_notes (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                note_text TEXT NOT NULL,
                created_at INTEGER NOT NULL
            )
            """.trimIndent()
        )
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) {
            try {
                db.execSQL("ALTER TABLE chat_messages ADD COLUMN files_json TEXT NOT NULL DEFAULT '[]'")
            } catch (_: Exception) {
                // Column may already exist on migrated builds
            }
        }
    }

    fun insertMessage(msg: ChatMessage): Long {
        if (msg.isCorrupted || msg.content.isBlank()) return -1L
        val cv = ContentValues().apply {
            put("role", msg.role)
            put("content", msg.content)
            put("source_label", msg.sourceLabel)
            put("photos_json", serializePhotos(msg.photos))
            put("files_json", serializeFiles(msg.files))
            put("timestamp", msg.timestamp)
        }
        return writableDatabase.insert("chat_messages", null, cv)
    }

    fun getRecentMessages(limit: Int = 30): List<ChatMessage> {
        val list = mutableListOf<ChatMessage>()
        val cursor = readableDatabase.rawQuery(
            "SELECT id, role, content, source_label, photos_json, files_json, timestamp FROM chat_messages ORDER BY id DESC LIMIT ?",
            arrayOf(limit.toString())
        )
        cursor.use {
            while (it.moveToNext()) {
                list.add(
                    ChatMessage(
                        id = it.getLong(0),
                        role = it.getString(1),
                        content = it.getString(2),
                        sourceLabel = it.getString(3),
                        photos = deserializePhotos(it.getString(4)),
                        files = deserializeFiles(it.getString(5)),
                        timestamp = it.getLong(6)
                    )
                )
            }
        }
        return list.reversed()
    }

    fun getAllMessagesForExport(maxLimit: Int = 5000): List<ChatMessage> {
        return getRecentMessages(maxLimit)
    }

    fun searchRelevantHistory(query: String, excludeIds: Set<Long>, limit: Int = 4): List<ChatMessage> {
        val candidates = getRecentMessages(500)
        return HistoryMemoryRecall.rankRelevantMessages(query, candidates, excludeIds, limit)
    }

    fun getTotalMessageCount(): Int {
        val cursor = readableDatabase.rawQuery("SELECT COUNT(*) FROM chat_messages", null)
        cursor.use {
            return if (it.moveToFirst()) it.getInt(0) else 0
        }
    }

    fun clearChatHistory() {
        writableDatabase.delete("chat_messages", null, null)
    }

    fun addNote(text: String): Long {
        val cv = ContentValues().apply {
            put("note_text", text.trim())
            put("created_at", System.currentTimeMillis())
        }
        return writableDatabase.insert("offline_notes", null, cv)
    }

    fun getAllNotes(): List<OfflineNote> {
        val notes = mutableListOf<OfflineNote>()
        val cursor = readableDatabase.rawQuery(
            "SELECT id, note_text, created_at FROM offline_notes ORDER BY id DESC LIMIT 50",
            null
        )
        cursor.use {
            while (it.moveToNext()) {
                notes.add(OfflineNote(it.getLong(0), it.getString(1), it.getLong(2)))
            }
        }
        return notes
    }

    fun clearAllNotes(): Int = writableDatabase.delete("offline_notes", null, null)

    private fun serializePhotos(photos: List<VisualPhoto>): String {
        val arr = JSONArray()
        for (p in photos) {
            arr.put(
                JSONObject().apply {
                    put("thumbUrl", p.thumbUrl)
                    put("fullUrl", p.fullUrl)
                    put("title", p.title)
                    put("caption", p.caption)
                    put("sourceUrl", p.sourceUrl)
                }
            )
        }
        return arr.toString()
    }

    private fun deserializePhotos(json: String?): List<VisualPhoto> {
        if (json.isNullOrBlank()) return emptyList()
        val result = mutableListOf<VisualPhoto>()
        try {
            val arr = JSONArray(json)
            for (i in 0 until arr.length()) {
                val obj = arr.getJSONObject(i)
                result.add(
                    VisualPhoto(
                        thumbUrl = obj.optString("thumbUrl"),
                        fullUrl = obj.optString("fullUrl"),
                        title = obj.optString("title"),
                        caption = obj.optString("caption"),
                        sourceUrl = obj.optString("sourceUrl")
                    )
                )
            }
        } catch (_: Exception) {
        }
        return result
    }

    private fun serializeFiles(files: List<GeneratedFile>): String {
        val arr = JSONArray()
        for (f in files) {
            arr.put(
                JSONObject().apply {
                    put("name", f.name)
                    put("localPath", f.localPath)
                    put("mimeType", f.mimeType)
                    put("displayLocation", f.displayLocation)
                    put("sizeBytes", f.sizeBytes)
                }
            )
        }
        return arr.toString()
    }

    private fun deserializeFiles(json: String?): List<GeneratedFile> {
        if (json.isNullOrBlank()) return emptyList()
        val result = mutableListOf<GeneratedFile>()
        try {
            val arr = JSONArray(json)
            for (i in 0 until arr.length()) {
                val obj = arr.getJSONObject(i)
                result.add(
                    GeneratedFile(
                        name = obj.optString("name"),
                        localPath = obj.optString("localPath"),
                        mimeType = obj.optString("mimeType", "text/plain"),
                        displayLocation = obj.optString("displayLocation", "App Files/generated"),
                        sizeBytes = obj.optLong("sizeBytes", 0L)
                    )
                )
            }
        } catch (_: Exception) {
        }
        return result
    }
}
