package com.novamobile.app.keys

import android.app.AlertDialog
import android.content.ClipboardManager
import android.content.Context
import android.view.LayoutInflater
import android.widget.Button
import android.widget.EditText
import android.widget.Toast
import com.novamobile.app.R

object ApiKeyImportDialog {

    fun show(
        context: Context,
        apiKeyStore: ApiKeyStore,
        onPickTxtFileRequested: (targetEditText: EditText) -> Unit,
        onImported: (ImportSummary) -> Unit
    ) {
        val view = LayoutInflater.from(context).inflate(R.layout.dialog_import_keys, null)
        val etBulkKeys = view.findViewById<EditText>(R.id.etBulkKeys)
        val btnPaste = view.findViewById<Button>(R.id.btnPasteClipboard)
        val btnPickFile = view.findViewById<Button>(R.id.btnPickTxtFile)

        btnPaste.setOnClickListener {
            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            val clipText = cm?.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString().orEmpty()
            if (clipText.isBlank()) {
                Toast.makeText(context, "Clipboard is empty", Toast.LENGTH_SHORT).show()
            } else {
                val current = etBulkKeys.text.toString()
                val merged = if (current.isBlank()) clipText else "$current\n$clipText"
                etBulkKeys.setText(merged)
                etBulkKeys.setSelection(merged.length)
            }
        }

        btnPickFile.setOnClickListener {
            onPickTxtFileRequested(etBulkKeys)
        }

        AlertDialog.Builder(context)
            .setTitle("Import API Keys from Text")
            .setView(view)
            .setPositiveButton("Import & Auto-Detect") { _, _ ->
                val raw = etBulkKeys.text.toString()
                val summary = apiKeyStore.importFromText(raw)
                Toast.makeText(context, summary.formatMessage(), Toast.LENGTH_LONG).show()
                onImported(summary)
            }
            .setNegativeButton("Cancel", null)
            .show()
    }
}
