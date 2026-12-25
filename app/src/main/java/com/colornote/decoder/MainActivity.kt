package com.colornote.decoder

import android.os.Bundle
import android.graphics.Typeface
import android.view.Gravity
import android.view.View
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

data class Note(
    val title: String,
    val body: String,
    val created: Long,
    val modified: Long,
    val checklist: Boolean,
    val color: String,
    val reminderDate: Long,
    val reminderType: Int,
    val reminderRepeat: Int
) {
    val isCalendarEntry: Boolean get() = reminderDate > 0 && reminderType == 16
    val repeatLabel: String get() = when (reminderRepeat) {
        16 -> "Daily"
        48 -> "Weekly"
        64 -> "Bi-weekly"
        80 -> "Monthly (same weekday)"
        96 -> "Monthly (same date)"
        112 -> "Yearly"
        128 -> "Yearly (lunar)"
        0 -> "One-time"
        else -> "Unknown"
    }
}

class MainActivity : ComponentActivity() {
    private lateinit var password: EditText
    private lateinit var status: TextView
    private lateinit var list: LinearLayout
    private var notes: List<Note> = emptyList()

    private val openFile = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) readBackup(uri)
    }
    private val saveFile = registerForActivityResult(ActivityResultContracts.CreateDocument("application/vnd.ms-excel")) { uri ->
        if (uri != null) writeExcelExport(uri)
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
        root.addView(Button(this).apply {
            text = "Choose backup file"
            setOnClickListener { openFile.launch(arrayOf("*/*")) }
        })
        status = TextView(this).apply { text = "No backup selected"; setPadding(0, 12, 0, 12) }
        root.addView(status)
        exportButton = Button(this).apply {
            text = "Export as Excel (.xls)"
            isEnabled = false
            setOnClickListener { saveFile.launch("ColorNote-export.xls") }
        }
        root.addView(exportButton)
        list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(ScrollView(this).apply { addView(list) }, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(root)
    }

    private lateinit var exportButton: Button

    private fun readBackup(uri: android.net.Uri) {
        status.text = "Reading and decoding…"
        try {
            val bytes = contentResolver.openInputStream(uri)?.use { it.readBytes() }
                ?: error("Could not open the selected file.")
            notes = ColorNoteDecoder.decode(bytes, password.text.toString())
            val calendarCount = notes.count { it.isCalendarEntry }
            status.text = "Recovered ${notes.size} entries: ${calendarCount} with pending reminders. Export includes all entries."
            exportButton.isEnabled = notes.isNotEmpty()
            list.removeAllViews()
            val visibleNotes = notes.take(100)
            if (notes.size > visibleNotes.size) {
                list.addView(TextView(this).apply {
                    text = "Showing the first 100 entries. All ${notes.size} entries are included in the Excel export."
                    textSize = 13f
                    setPadding(8, 8, 8, 12)
                })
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
                    text = "Type: ${if (note.isCalendarEntry) "Calendar entry" else "Note"}   Colour: ${note.color}"
                    textSize = 12f
                })
                card.addView(TextView(this).apply {
                    text = "Reminder: ${if (note.isCalendarEntry) date(note.reminderDate) else "N/A"}   Repeat: ${if (note.isCalendarEntry) note.repeatLabel else "N/A"}"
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

    private fun date(value: Long): String =
        if (value <= 0) "—" else java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", java.util.Locale.getDefault())
            .format(java.util.Date(value))

    private fun xmlEscape(value: String): String = value
        .replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
        .replace("\"", "&quot;")
        .replace("'", "&apos;")

    private fun cell(value: String): String =
        "<Cell><Data ss:Type=\"String\">${xmlEscape(value)}</Data></Cell>"

    private fun writeExcelExport(uri: android.net.Uri) {
        try {
            val workbook = StringBuilder()
            workbook.append("""<?xml version="1.0" encoding="UTF-8"?>""")
            workbook.append("""<?mso-application progid="Excel.Sheet"?>""")
            workbook.append("""<Workbook xmlns="urn:schemas-microsoft-com:office:spreadsheet" xmlns:ss="urn:schemas-microsoft-com:office:spreadsheet">""")
            workbook.append("""<Worksheet ss:Name="ColorNote"><Table>""")
            workbook.append("<Row>")
            listOf("Entry type", "Reminder date", "Repeated?", "Note content", "Created date", "Modified date").forEach {
                workbook.append(cell(it))
            }
            workbook.append("</Row>")
            notes.forEach { n ->
                workbook.append("<Row>")
                workbook.append(cell(if (n.isCalendarEntry) "Calendar entry" else "Note"))
                workbook.append(cell(if (n.isCalendarEntry) date(n.reminderDate) else "N/A"))
                workbook.append(cell(if (n.isCalendarEntry) n.repeatLabel else "N/A"))
                workbook.append(cell(n.body))
                workbook.append(cell(date(n.created)))
                workbook.append(cell(date(n.modified)))
                workbook.append("</Row>")
            }
            workbook.append("</Table></Worksheet></Workbook>")
            contentResolver.openOutputStream(uri)?.bufferedWriter(Charsets.UTF_8)?.use { it.write(workbook.toString()) }
                ?: error("Could not create the export file.")
            status.text = "Excel-compatible export saved: ${notes.size} rows."
        } catch (e: Exception) {
            status.text = "Excel export failed: ${e.message}"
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
        header.readInt()
        header.readLong()
        header.readInt()
        val encrypted = file.copyOfRange(HEADER, file.size)
        require(encrypted.isNotEmpty() && encrypted.size % 16 == 0) { "Backup data is incomplete." }
        val pass = password.ifEmpty { "0000" }
        val passBytes = ByteArray(pass.length) { pass[it].code.toByte() }
        val salt = "ColorNote Fixed Salt".toByteArray(Charsets.US_ASCII)
        val key = MessageDigest.getInstance("MD5").digest(passBytes + salt)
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
                        val colorIndex = obj.optInt("color_index", 3)
                        val color = when (colorIndex) {
                            1 -> "Red"
                            2 -> "Orange"
                            3 -> "Yellow"
                            4 -> "Green"
                            5 -> "Blue"
                            6 -> "Purple"
                            7 -> "Black"
                            8 -> "Gray"
                            9 -> "White"
                            else -> "Unknown (index $colorIndex)"
                        }
                        result.add(Note(
                            title = title,
                            body = obj.optString("note", ""),
                            created = obj.optLong("created_date", 0),
                            modified = obj.optLong("modified_date", 0),
                            checklist = type == 16,
                            color = color,
                            reminderDate = obj.optLong("reminder_date", 0),
                            reminderType = obj.optInt("reminder_type", 0),
                            reminderRepeat = obj.optInt("reminder_repeat", 0)
                        ))
                    }
                }
            }
        }
        return result
    }
}
