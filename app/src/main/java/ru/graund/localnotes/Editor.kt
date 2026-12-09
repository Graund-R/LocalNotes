package ru.graund.localnotes

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputFilter
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.inputmethod.InputMethodManager
import android.widget.*
import java.util.UUID

class Editor : Activity() {
    private val db by lazy { Notes.get(this) }
    private val prefs by lazy { getSharedPreferences("desk", MODE_PRIVATE) }
    private val handler = Handler(Looper.getMainLooper())
    private val autosave = Runnable { save() }
    private lateinit var noteId: String
    private lateinit var heading: EditText
    private lateinit var body: EditText
    private lateinit var strip: LinearLayout
    private lateinit var status: TextView
    private lateinit var count: TextView
    private var color = 0
    private var ready = false
    private var revision = 0L
    private var queued = 0L
    private var leaving = false
    private var pendingImport: Uri? = null

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        noteId = state?.getString("id") ?: intent.getStringExtra("id") ?: UUID.randomUUID().toString()
        val root = column().apply { setBackgroundColor(paper) }
        val bar = row().apply { setPadding(dp(6),0,dp(6),0) }
        bar.addView(action("‹ Назад","К заметкам") { closeEditor() })
        status = label("Открытие…",13,muted).apply { gravity = Gravity.CENTER }
        bar.fill(status)
        val menu = action("⋮","Действия с заметкой") {}
        menu.textSize = 23f
        menu.setOnClickListener { if (ready) actions(menu) }
        bar.addView(menu)
        root.addView(bar)
        strip = column().apply { setPadding(dp(20),dp(10),dp(20),dp(12)) }
        heading = EditText(this).apply {
            isSingleLine = true; hint = "Название"; textSize = 28f; serif(); setTextColor(ink)
            filters = arrayOf(InputFilter.LengthFilter(240)); setHintTextColor(muted)
            setPadding(0,0,0,0); setBackgroundColor(Color.TRANSPARENT); isSaveEnabled = false
        }
        strip.addView(heading); root.addView(strip)
        body = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            setTextColor(ink); setHintTextColor(muted); textSize = 18f
            typeface = Typeface.create("sans-serif", Typeface.NORMAL)
            gravity = Gravity.TOP or Gravity.START; hint = "Начните писать…"
            setLineSpacing(dp(2).toFloat(),1f); setPadding(dp(20),dp(18),dp(20),dp(18))
            setBackgroundColor(Color.TRANSPARENT); isSaveEnabled = false
            breakStrategy = android.text.Layout.BREAK_STRATEGY_SIMPLE
            setHorizontallyScrolling(false)
        }
        root.addView(body,LinearLayout.LayoutParams(-1,0,1f))
        count = label("",13,muted).apply { setPadding(dp(20),dp(6),dp(20),dp(8)) }
        root.addView(count)
        setContentView(root)
        heading.isEnabled = false; body.isEnabled = false
        heading.changed { edited() }; body.changed { edited() }
        Notes.io.execute {
            val result = runCatching { db.read(noteId) }
            runOnUiThread {
                if (isDestroyed || isFinishing) return@runOnUiThread
                if (result.isFailure) {
                    message("Не удалось открыть заметку"); prefs.edit().remove("open").apply(); finish()
                    return@runOnUiThread
                }
                val note = result.getOrNull()
                color = note?.color ?: 0
                paintStrip()
                heading.setText(note?.title.orEmpty())
                body.setText(note?.body.orEmpty())
                heading.isEnabled = true; body.isEnabled = true
                ready = true
                val field = if (state?.getBoolean("heading") == true) heading else body
                field.requestFocus()
                val a = state?.getInt("start") ?: prefs.getInt("cursor_$noteId",0)
                val b = state?.getInt("end") ?: a
                field.setSelection(a.coerceIn(0,field.length()),b.coerceIn(0,field.length()))
                body.post { body.scrollTo(0, state?.getInt("y") ?: prefs.getInt("y_$noteId",0)) }
                status.text = if (note == null) "Новая заметка" else "Сохранено"
                updateCount()
                prefs.edit().putString("open",noteId).apply()
                if (note == null && state == null) field.post {
                    (getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager).showSoftInput(field,InputMethodManager.SHOW_IMPLICIT)
                }
                pendingImport?.let { pendingImport = null; importText(it) }
            }
        }
    }

    private fun edited() {
        if (!ready) return
        revision++
        status.text = "Сохранение…"
        updateCount()
        handler.removeCallbacks(autosave); handler.postDelayed(autosave,350)
    }
    private fun updateCount() { count.text = "Символов · ${body.length()}" }
    private fun paintStrip() { strip.setBackgroundColor(tints.getOrElse(color) { tints.first() }) }
    private fun save() {
        if (!ready || revision == queued) return
        val version = revision
        val snapshot = Note(noteId,heading.text.toString(),body.text.toString(),color)
        queued = version
        Notes.io.execute {
            val result = runCatching { db.save(snapshot) }
            runOnUiThread {
                if (isDestroyed || queued != version) return@runOnUiThread
                if (result.isFailure) {
                    queued = -1; leaving = false
                    heading.isEnabled = true; body.isEnabled = true
                    status.text = "Ошибка записи"; message("Не удалось сохранить. Освободите место и повторите.")
                } else if (revision == version) status.text = "Сохранено"
            }
        }
    }
    private fun rememberPosition() {
        if (ready) prefs.edit().putInt("cursor_$noteId",body.selectionStart).putInt("y_$noteId",body.scrollY).apply()
    }
    private fun closeEditor() {
        if (leaving) return
        leaving = true
        rememberPosition()
        heading.isEnabled = false; body.isEnabled = false
        handler.removeCallbacks(autosave); save()
        Notes.io.execute { runOnUiThread {
            if (leaving && !isDestroyed) { prefs.edit().remove("open").apply(); finish() }
        } }
    }
    @Deprecated("Android back") override fun onBackPressed() { closeEditor() }
    override fun onPause() { handler.removeCallbacks(autosave); save(); rememberPosition(); super.onPause() }
    override fun onDestroy() { handler.removeCallbacks(autosave); super.onDestroy() }
    override fun onSaveInstanceState(out: Bundle) {
        super.onSaveInstanceState(out); out.putString("id",noteId)
        val field = if (heading.hasFocus()) heading else body
        out.putBoolean("heading",field === heading); out.putInt("start",field.selectionStart)
        out.putInt("end",field.selectionEnd); out.putInt("y",body.scrollY)
    }

    private fun actions(anchor: View) {
        val field = if (heading.hasFocus()) heading else body
        PopupMenu(this,anchor).apply {
            listOf("Цвет карточки","Отменить ввод","Повторить ввод","Вставить из TXT","Сохранить текст в TXT").forEachIndexed { index, text ->
                menu.add(0,index, index,text)
            }
            setOnMenuItemClickListener {
                when (it.itemId) {
                    0 -> AlertDialog.Builder(this@Editor).setTitle("Цвет карточки")
                        .setSingleChoiceItems(tintNames.toTypedArray(), color) { dialog, index ->
                            color = index; paintStrip(); edited(); dialog.dismiss()
                        }.show()
                    1 -> field.onTextContextMenuItem(android.R.id.undo)
                    2 -> field.onTextContextMenuItem(android.R.id.redo)
                    3 -> startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).setType("text/*").addCategory(Intent.CATEGORY_OPENABLE),1)
                    4 -> startActivityForResult(Intent(Intent.ACTION_CREATE_DOCUMENT).setType("text/plain").addCategory(Intent.CATEGORY_OPENABLE)
                        .putExtra(Intent.EXTRA_TITLE,heading.text.toString().ifBlank { "Заметка" } + ".txt"),2)
                }
                true
            }
        }.show()
    }

    @Deprecated("Android result") override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode,resultCode,data)
        val uri = data?.data ?: return
        if (resultCode != RESULT_OK) return
        if (requestCode == 1) {
            if (ready) importText(uri) else pendingImport = uri
        } else if (requestCode == 2) {
            Notes.io.execute {
                // Activity recreation can overlap the document picker. Load a saved snapshot in that case.
                val result = runCatching {
                    val text = db.read(noteId)?.body.orEmpty()
                    requireNotNull(contentResolver.openOutputStream(uri,"wt")).bufferedWriter(Charsets.UTF_8).use { it.write(text) }
                }
                runOnUiThread { message(if (result.isSuccess) "Текст сохранён" else "Не удалось записать файл") }
            }
        }
    }
    private fun importText(uri: Uri) {
        Notes.io.execute {
            val result = runCatching {
                requireNotNull(contentResolver.openInputStream(uri)).bufferedReader(Charsets.UTF_8).use { reader ->
                    val limit = 8_000_000
                    val text = StringBuilder()
                    val buffer = CharArray(16384)
                    while (true) {
                        val n = reader.read(buffer)
                        if (n < 0) break
                        require(text.length + n <= limit) { "Файл превышает 8 млн символов" }
                        text.append(buffer,0,n)
                    }
                    text.toString()
                }
            }
            runOnUiThread {
                if (isDestroyed || isFinishing || leaving) return@runOnUiThread
                result.onSuccess {
                    val start = body.selectionStart.coerceAtLeast(0)
                    val end = body.selectionEnd.coerceAtLeast(0)
                    body.requestFocus(); body.text.replace(minOf(start,end),maxOf(start,end),it)
                }.onFailure { message(if (it is IllegalArgumentException) "Файл превышает 8 млн символов" else "Не удалось прочитать файл") }
            }
        }
    }
    private fun message(text: String) = Toast.makeText(this,text,Toast.LENGTH_LONG).show()
}
