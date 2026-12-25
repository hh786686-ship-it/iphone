package com.colornote.decoder

import android.app.Activity
import android.os.Bundle
import android.content.Intent
import android.net.Uri
import android.graphics.Typeface
import android.view.Gravity
import android.widget.*
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import org.json.JSONObject
import java.io.*
import java.security.MessageDigest
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec
import java.util.zip.InflaterInputStream

data class Note(val title:String, val body:String, val created:Long, val modified:Long, val checklist:Boolean, val color:String)

class MainActivity : ComponentActivity() {
    private lateinit var password: EditText
    private lateinit var status: TextView
    private lateinit var list: LinearLayout
    private var notes: List<Note> = emptyList()
    private val openFile = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) readBackup(uri)
    }
    private val saveFile = registerForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri ->
        if (uri != null) writeExport(uri)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(22, 24, 22, 16)
        }
        root.addView(TextView(this).apply {
            text = "ColorNote Decoder"
            textSize = 25f
            setTypeface(null, Typeface.BOLD)
        })
        root.addView(TextView(this).apply {
            text = "Open a ColorNote backup stored on your phone. Decoding happens locally."
            textSize = 14f
            setPadding(0, 8, 0, 16)
        })
        password = EditText(this).apply {
            hint = "Backup password (default: 0000)"
            inputType = 129
            setText("0000")
        }
        root.addView(password)
        val open = Button(this).apply {
            text = "Choose backup file"
            setOnClickListener { openFile.launch(arrayOf("*/*")) }
        }
        root.addView(open)
        status = TextView(this).apply { text = "No backup selected"; setPadding(0, 12, 0, 12) }
        root.addView(status)
        val export = Button(this).apply {
            text = "Export notes as TXT"
            isEnabled = false
            setOnClickListener { saveFile.launch("ColorNote-notes.txt") }
        }
        root.addView(export)
        list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val scroll = ScrollView(this).apply { addView(list) }
        root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(root)
        exportButton = export
    }

    private lateinit var exportButton: Button

    private fun readBackup(uri: Uri) {
        status.text = "Reading and decoding…"
        try {
            val bytes = contentResolver.openInputStream(uri)?.use { it.readBytes() }
                ?: error("Could not open the selected file.")
            notes = ColorNoteDecoder.decode(bytes, password.text.toString())
            status.text = "Recovered ${notes.size} note(s). Your backup stays on this device."
            exportButton.isEnabled = notes.isNotEmpty()
            list.removeAllViews()
            val visibleNotes = notes.take(100)
            if (notes.size > visibleNotes.size) {
                list.addView(TextView(this).apply { text = "Showing the first 100 notes to keep the app stable. All ${notes.size} notes are still included in the export."; textSize = 13f; setPadding(8, 8, 8, 12) })
            }
            visibleNotes.forEachIndexed { index, note ->
                val card = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(10, 12, 10, 12)
                }
                card.addView(TextView(this).apply {
                    text = "${index + 1}. ${note.title.ifBlank { "(Untitled)" }}"
                    textSize = 17f
                    setTypeface(null, Typeface.BOLD)
                })
                card.addView(TextView(this).apply {
                    text = note.body.take(500) + if (note.body.length > 500) "…" else ""
                    textSize = 14f
                })
                card.addView(TextView(this).apply {
                    text = "Colour: ${note.color.ifBlank { "Not found in backup" }}"
                    textSize = 12f
                })
                card.addView(TextView(this).apply {
                    text = "Created: ${date(note.created)}   Modified: ${date(note.modified)}"
                    textSize = 11f
                })
                list.addView(card)
                list.addView(ViewDivider(this))
            }
        } catch (e: Exception) {
            notes = emptyList()
            exportButton.isEnabled = false
            status.text = "Could not decode backup: ${e.message ?: "unknown error"}"
            list.removeAllViews()
        }
    }

    private fun date(value: Long): String = if (value <= 0) "—" else
        java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", java.util.Locale.getDefault()).format(java.util.Date(value))

    private fun writeExport(uri: Uri) {
        try {
            contentResolver.openOutputStream(uri)?.bufferedWriter(Charsets.UTF_8)?.use { out ->
                notes.forEach { n ->
                    out.appendLine(n.title.ifBlank { "(Untitled)" })
                    out.appendLine("Colour: ${n.color.ifBlank { "Not found in backup" }}")
                    out.appendLine("Created: ${date(n.created)} | Modified: ${date(n.modified)}")
                    out.appendLine(n.body)
                    out.appendLine()
                    out.appendLine("--------------------------------------------------")
                }
            }
            status.text = "Export saved."
        } catch (e: Exception) {
            status.text = "Export failed: ${e.message}"
        }
    }
}

private class ViewDivider(context: android.content.Context) : TextView(context) {
    init { text = "────────────────────────────────────────"; textSize = 10f; gravity = Gravity.CENTER }
}

object ColorNoteDecoder {
    private val magic = byteArrayOf(0, 0x4e, 0, 0x4f, 0, 0x54, 0, 0x45)
    private const val HEADER = 28

    fun decode(file: ByteArray, password: String): List<Note> {
        require(file.size >= HEADER && magic.indices.all { file[it] == magic[it] }) {
            "This does not look like a supported ColorNote backup."
        }
        val header = DataInputStream(ByteArrayInputStream(file, 8, 20))
        val major = header.readInt()
        header.readInt() // minor
        header.readLong() // backup timestamp
        header.readInt() // active note count
        val encrypted = file.copyOfRange(HEADER, file.size)
        require(encrypted.isNotEmpty() && encrypted.size % 16 == 0) { "Backup data is incomplete." }
        val pass = password.ifEmpty { "0000" }
        val passBytes = ByteArray(pass.length) { pass[it].code.toByte() }
        val salt = "ColorNote Fixed Salt".toByteArray(Charsets.US_ASCII)
        val material = passBytes + salt
        val key = MessageDigest.getInstance("MD5").digest(material)
        val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(ByteArray(16)))
        var plain = cipher.doFinal(encrypted)
        if (major == 9 || (major != 8 && plain.isNotEmpty() && plain[0].toInt() != 0)) {
            plain = InflaterInputStream(ByteArrayInputStream(plain)).use { it.readBytes() }
        }
        return parseSections(plain)
    }

    private fun parseSections(bytes: ByteArray): List<Note> {
        val input = DataInputStream(ByteArrayInputStream(bytes))
        val result = mutableListOf<Note>()
        while (input.available() > 0) {
            require(input.available() >= 8) { "Invalid section header." }
            val kind = input.readInt()
            val count = input.readInt()
            require(count in 0..100000) { "Invalid record count." }
            repeat(count) {
                require(input.available() >= 4) { "Incomplete record." }
                val length = input.readInt()
                require(length in 2..input.available()) { "Invalid record length." }
                val recordBytes = ByteArray(length)
                input.readFully(recordBytes)
                if (kind == 2) {
                    val obj = JSONObject(String(recordBytes, Charsets.UTF_8))
                    val type = obj.optInt("type", -1)
                    val state = obj.optInt("active_state", 0)
                    val title = obj.optString("title", "")
                    if (type != 256 && state != 256 && state != 32 &&
                        title != "syncable_settings" && title != "name_master_password" &&
                        obj.has("note") && (state == 0 || state == 16)) {
                        val colorKeys = listOf("color", "colour", "color_id", "colour_id", "note_color", "note_colour", "background_color", "backgroundColor", "color_code")
                        val color = colorKeys.firstNotNullOfOrNull { key ->
                            if (obj.has(key) && !obj.isNull(key)) obj.opt(key)?.toString() else null
                        } ?: ""
                        result.add(Note(title, obj.optString("note", ""),
                            obj.optLong("created_date", 0), obj.optLong("modified_date", 0), type == 16, color))
                    }
                }
            }
        }
        return result
    }
}
