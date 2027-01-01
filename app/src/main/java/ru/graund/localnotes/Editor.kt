package ru.graund.localnotes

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

import android.text.*
import android.text.style.*
import org.json.JSONObject

class Editor : Desk() {
    private val db get() = store
    private val prefs by lazy { getSharedPreferences("desk", MODE_PRIVATE) }
    private val handler = Handler(Looper.getMainLooper())
    private val autosave = Runnable { save() }
    private lateinit var noteId: String
    private lateinit var heading: EditText
    private lateinit var body: Writing
    private lateinit var strip: LinearLayout
    private lateinit var document: LinearLayout
    private lateinit var colorButton: Button
    private val typing=TypingColor()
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
        replacing = state?.getString("replacing").orEmpty()
        val root = column().apply { setBackgroundColor(paper) }
        val bar = row().apply { setPadding(dp(6),0,dp(6),0) }
        bar.addView(action("‹ Назад","К заметкам") { closeEditor() })
        status = label("Открытие…",13,muted).apply { gravity = Gravity.CENTER }
        bar.fill(status)
        bar.addView(action("Фон","Фон содержимого") { if (ready) chooseBackground() })
        bar.addView(action("Шапка","Цвет шапки") { if (ready) titleMenu(cardStyle,::changeBackground) })
        val menu = action("⋮","Действия с заметкой") {}
        menu.textSize = 23f
        menu.setOnClickListener { if (ready) actions() }
        bar.addView(menu)
        root.addView(bar)
        strip = column().apply { setPadding(dp(20),dp(10),dp(20),dp(12)) }
        heading = EditText(this).apply {
            isSingleLine = true; hint = "Название"; textSize = 28f; serif(); setTextColor(ink)
            filters = arrayOf(InputFilter.LengthFilter(240)); setHintTextColor(muted)
            setPadding(0,0,0,0); setBackgroundColor(Color.TRANSPARENT); isSaveEnabled = false
        }
        document=column()
        root.addView(document,LinearLayout.LayoutParams(-1,0,1f))
        strip.addView(heading)
        document.addView(strip)
        body = Writing(this).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            setTextColor(ink); setHintTextColor(muted); textSize = 18f
            typeface = Typeface.create("sans-serif", Typeface.NORMAL)
            gravity = Gravity.TOP or Gravity.START; hint = "Начните писать…"
            setLineSpacing(dp(2).toFloat(),1f); setPadding(dp(20),dp(18),dp(20),dp(18))
            setBackgroundColor(Color.TRANSPARENT); isSaveEnabled = false
            breakStrategy = android.text.Layout.BREAK_STRATEGY_SIMPLE
            setHorizontallyScrolling(false)
        }
        document.addView(body,LinearLayout.LayoutParams(-1,0,1f))
        body.addTextChangedListener(typing)
        typing.color=if (settings.contains("ink_$noteId")) settings.getInt("ink_$noteId",0) else null
        typing.automatic=settings.getBoolean("autoInk_$noteId",false)
        body.photoChanged={ edited() }
        body.listRestored={ photos();edited() }
        body.photoOptions={ photoMenu(it) }
        count = label("",13,muted).apply { setPadding(dp(20),dp(6),dp(20),dp(8)) }
        root.addView(count)
        val tools = row()
        val blockButton = action("Блок") {
            if (ready) {
                val open = currentBlock()
                val adjacent = adjacentBlock()
                when {
                    open!=null -> fold(open,false)
                    adjacent!=null -> { fold(adjacent,true); photos() }
                    else -> makeBlock()
                }
            }
        }
        tools.addView(blockButton)
        body.selectionMoved = {
            if (ready) {
                val caption = when {
                    currentBlock()!=null -> "Свернуть"
                    adjacentBlock()!=null -> "Раскрыть"
                    else -> "Блок"
                }
                if (blockButton.text.toString()!=caption) {
                    blockButton.text=caption
                    blockButton.contentDescription=caption
                }
            }
        }
        tools.addView(action("Фото") { if (ready) pickPhoto() })
        tools.addView(action("☐","Чек-лист") { if (ready) checks() })
        tools.addView(action("Аа","Формат текста") { if (ready) format() })
        tools.addView(action("↶","Отменить ввод") { focused().onTextContextMenuItem(android.R.id.undo) })
        tools.addView(action("↷","Повторить ввод") { focused().onTextContextMenuItem(android.R.id.redo) })
        tools.addView(action("Найти") { if (ready) search() })
        colorButton=action("А","Цвет текста") { if (ready) chooseInk() }.apply {
            textSize=19f
            typeface=Typeface.DEFAULT_BOLD
        }
        val commands = (0 until tools.childCount).map { tools.getChildAt(it) as Button } + colorButton
        tools.addView(colorButton,0)
        updateInkButton()
        commands.forEachIndexed { index,button ->
            button.visibility = if (settings.getBoolean("tool_$index",true)) View.VISIBLE else View.GONE
        }
        tools.addView(action("⚙","Настроить панель") {
            val enabled = BooleanArray(commands.size) { commands[it].visibility==View.VISIBLE }
            android.app.AlertDialog.Builder(this).setTitle("Панель редактора")
                .setMultiChoiceItems(commands.map { it.contentDescription.toString() }.toTypedArray(),enabled) { _,i,on -> enabled[i]=on }
                .setNegativeButton("Отмена",null).setPositiveButton("Применить") { _,_ ->
                    val old = commands.map { it.visibility==View.VISIBLE }
                    fun applyButtons(values: List<Boolean>) {
                        val prefs = settings.edit()
                        commands.forEachIndexed { i,button ->
                            prefs.putBoolean("tool_$i",values[i])
                            button.visibility = if (values[i]) View.VISIBLE else View.GONE
                        }
                        prefs.apply()
                    }
                    applyButtons(enabled.toList())
                    Changes.push("Панель изменена") { applyButtons(old) }
                }.show()
        })
        root.addView(HorizontalScrollView(this).apply { addView(tools); setBackgroundColor(surface) })
        body.tapped = ::tap
        content(root)
        heading.isEnabled = false; body.isEnabled = false
        heading.changed { edited() }; body.changed { edited() }
        Notes.io.execute {
            val result = runCatching {
                db.readableDatabase.rawQuery("SELECT state,style FROM notes WHERE id=?",arrayOf(noteId)).use {
                    if (it.moveToFirst()) {
                        loadedState=it.getInt(0)
                        cardStyle=it.getString(1).json()
                    }
                }
                db.read(noteId)
            }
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
                body.setText(Documents.decode(note?.body.orEmpty(),note?.marks.orEmpty()))
                body.post {
                    photos()
                    if (state==null) intent.getStringExtra("find")?.takeIf { it.isNotBlank() }?.let { find(it,0) }
                }
                heading.isEnabled = true; body.isEnabled = true
                ready = true
                typing.enabled=true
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
                pendingBackground?.let { pendingBackground=null; loadBackground(it) }
                pendingPhoto?.let { pendingPhoto=null; addPhoto(it) }
                pendingTitlePhoto?.let { pendingTitlePhoto=null; loadTitlePhoto(it) }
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
    private var cardStyle = JSONObject()
    private fun updateInkButton() {
        val line=panel(typing.color ?: body.currentTextColor,2)
        line.setBounds(0,0,dp(22),dp(4))
        colorButton.setCompoundDrawables(null,null,null,line)
        colorButton.compoundDrawablePadding=dp(1)
    }
    private fun chooseInk() {
        val from=start
        val to=end
        inkMenu(typing.color) { chosen ->
            typing.color=chosen
            typing.automatic=chosen==null
            val change=settings.edit().putBoolean("autoInk_$noteId",typing.automatic)
            if (chosen==null) change.remove("ink_$noteId") else change.putInt("ink_$noteId",chosen)
            change.apply()
            if (from<to) {
                text.paintRange(from,to,chosen)
                edited()
            }
            updateInkButton()
            // Keep the original selection so a second palette change applies to it too.
            if (from<to) {
                body.requestFocus()
                body.setSelection(from.coerceIn(0,text.length),to.coerceIn(0,text.length))
            } else focusAt(to)
        }
    }
    private fun paintStrip() {
        val style=cardStyle
        val bg=style.optInt("bg",tints.getOrElse(color) { tints.first() })
        val tile=panel(bg,0)
        if (style.has("end")) {
            tile.orientation=android.graphics.drawable.GradientDrawable.Orientation.TL_BR
            tile.colors=intArrayOf(bg,style.getInt("end"))
        }
        document.background=tile
        val fg=style.backgroundInk(bg,ink)
        body.photoTextShadow(style.backgroundShadow(bg,fg),fg)
        body.setTextColor(fg)
        body.setHintTextColor(fg and 0x00ffffff or 0x99000000.toInt())
        body.highlightColor=fg and 0x00ffffff or 0x55000000
        updateInkButton()
        val band=style.titleBand(bg,tints[0])
        strip.setBackgroundColor(band)
        val titleColor=style.titleInk(band,fg)
        heading.setTextColor(titleColor)
        heading.photoTextShadow(style.photoVisible() && band==Color.TRANSPARENT,titleColor)
        heading.setHintTextColor(titleColor and 0x00ffffff or 0x99000000.toInt())
        heading.setCompoundDrawables(null,null,null,null)
        heading.compoundDrawablePadding=dp(8)
        val iconKey=style.optString("titlePhoto")
        if (iconKey.isNotEmpty()) Photos.load(this,iconKey,120) { bitmap ->
            if (bitmap!=null && cardStyle.optString("titlePhoto")==iconKey) {
                val badge=android.graphics.drawable.BitmapDrawable(resources,bitmap)
                val scale=dp(36).toFloat()/maxOf(bitmap.width,bitmap.height)
                badge.setBounds(0,0,(bitmap.width*scale).toInt().coerceAtLeast(1),(bitmap.height*scale).toInt().coerceAtLeast(1))
                heading.setCompoundDrawables(badge,null,null,null)
            }
        }
        val photo=style.optString("photo")
        if (style.photoVisible()) Photos.load(this,photo,1200) { bitmap ->
            if (bitmap!=null && document.background===tile) {
                document.background=photoLayers(tile,bitmap,style)
            }
        }
    }
    private fun chooseBackground() {
        backgroundMenu(cardStyle,tints[color],heading.text.toString(),text.take(240).toString().replace(OBJECT,""),::changeBackground, { imagePicker(4) })
    }
    private fun changeBackground(values: android.content.ContentValues) {
        if (revision==0L && intent.getStringExtra("id")==null) edited()
        save()
        val previous=color
        color=values.getAsInteger("color") ?: color
        mutate("Фон изменён",{
            val undo=patch(listOf(noteId)) { it.backgroundValues(values,tints.getOrElse(it.color){tints[0]},tints[0]) }
            val revert: () -> Unit = {
                undo()
                runOnUiThread {
                    val editor=Changes.active as? Editor
                    if (editor?.noteId==noteId) editor.color=previous
                }
            }
            revert
        })
    }
    private fun save() {
        if (!ready || revision == queued) return
        val version = revision
        val snapshot = Note(noteId,heading.text.toString(),body.text.toString(),color,Documents.encode(body.text))
        queued = version
        Notes.io.execute {
            val result = runCatching { db.save(snapshot,intent.getStringExtra("parent").orEmpty()) }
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
        out.putString("replacing",replacing)
        val field = if (heading.hasFocus()) heading else body
        out.putBoolean("heading",field === heading); out.putInt("start",field.selectionStart)
        out.putInt("end",field.selectionEnd); out.putInt("y",body.scrollY)
    }

    private val text get() = body.text
    private val start get() = minOf(body.selectionStart,body.selectionEnd).coerceAtLeast(0)
    private val end get() = maxOf(body.selectionStart,body.selectionEnd).coerceAtLeast(0)
    private fun focused() = if (heading.hasFocus()) heading else body
    private fun message(value: String) = notice(value)
    private fun actions() {
        val actions = linkedMapOf<String,()->Unit>(
            "Фон содержимого" to { chooseBackground() },
            "Новый блок" to { makeBlock() },
            "Свернуть всё" to { toggleAll(false) },
            "Раскрыть всё" to { toggleAll(true) },
            "Оглавление" to { outline() },
            "Найти и заменить" to { search() },
            "Изображение из буфера" to {
                val clip = (getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager).primaryClip
                val uri = clip?.takeIf { it.itemCount>0 }?.getItemAt(0)?.uri
                if (uri!=null && uri.scheme=="content") addPhoto(uri) else notice("В буфере нет доступного изображения")
            },
            "Вставить из TXT или Markdown" to { pick(1,"*/*") },
            "Сохранить текст в TXT" to { export("txt") },
            "Сохранить текст в Markdown" to { export("md") },
            "Новая заметка из выделения" to { extract() },
            "История версий" to { history() }
        )
        actions["Цвет шапки"]={ titleMenu(cardStyle,::changeBackground) }
        actions["Картинка заголовка"]={
            val options=if (cardStyle.has("titlePhoto")) listOf("Выбрать картинку","Убрать картинку") else listOf("Выбрать картинку")
            choice("Картинка заголовка",options) { i -> if (i==0) imagePicker(5) else changeTitlePhoto(null) }
        }
        if (body.hasCopy()) actions["Вставить из LocalNotes"] = { body.pasteCopy(); photos() }
        if (blockClip != null) actions["Вставить блок"] = { insert(clipCopy()) }
        if (loadedState==NORMAL) actions["Папка"]={
            if (revision==0L && intent.getStringExtra("id")==null) edited()
            save()
            work({ db.cards(includeAll=true) }) { cards ->
                pickFolder(cards,listOf(noteId)) { destination ->
                    mutate("Заметка перемещена",{ move(listOf(noteId),destination) })
                }
            }
        }
        if (loadedState==NORMAL) actions["В архив"] = { sendTo(ARCHIVE) }
        if (loadedState==ARCHIVE) actions["Вернуть из архива"] = { sendTo(NORMAL) }
        actions["Удалить"] = { confirm("Переместить в корзину?","Заметку можно будет восстановить.","Удалить") { sendTo(TRASH) } }
        commands("Заметка",actions,listOf("Цвет шапки","Картинка заголовка","Папка","Найти и заменить","Оглавление","История версий","В архив","Вернуть из архива","Удалить"))
    }
    private var loadedState = NORMAL
    override fun reload() {
        if (!ready || isFinishing) return
        work({
            db.readableDatabase.rawQuery("SELECT state,style,color FROM notes WHERE id=?",arrayOf(noteId)).use {
                if (it.moveToFirst()) Triple(it.getInt(0),it.getString(1),it.getInt(2)) else null
            }
        }) { current ->
            if (current==null || current.first==TRASH || current.first==PURGE) {
                ready=false
                prefs.edit().remove("open").apply()
                finish()
            } else {
                loadedState=current.first
                cardStyle=current.second.json()
                color=current.third
                paintStrip()
            }
        }
    }
    private fun sendTo(dest: Int) {
        if (heading.length()==0 && body.length()==0 && revision==0L && intent.getStringExtra("id")==null) { closeEditor(); return }
        save()
        val label = when (dest) { TRASH -> "Перемещено в корзину"; ARCHIVE -> "Перемещено в архив"; else -> "Возвращено в заметки" }
        mutate(label,{ changeState(listOf(noteId),dest) }) { closeEditor() }
    }
    private fun insert(value: CharSequence) {
        val a = start
        val b = end
        body.requestFocus()
        text.replace(a,b,value)
        body.setSelection((a+value.length).coerceAtMost(text.length))
        photos()
    }
    private fun extract() {
        if (start==end) { notice("Выделите фрагмент текста"); return }
        val piece = SpannableStringBuilder(text,start,end)
        prompt("Название новой заметки") { name ->
            val note = Note(uid(),name,piece.toString(),color,Documents.encode(piece))
            mutate("Создана заметка из выделения",{ create(note,intent.getStringExtra("parent").orEmpty()) })
        }
    }
    private fun setPreview(element: String, kind: String) {
        save()
        mutate("Предпросмотр обновлён",{
            patch(listOf(noteId)) { c ->
                android.content.ContentValues().apply {
                    put("style",c.style.json().put("preview",5).put("source",element).put("kind",kind).toString())
                }
            }
        })
    }
    private fun history() {
        save()
        work({ db.versions(noteId) }) { versions ->
            if (versions.isEmpty()) { notice("Предыдущих версий пока нет"); return@work }
            choice("История",versions.map { java.text.DateFormat.getDateTimeInstance().format(java.util.Date(it.second)) }) { index ->
                work({ db.version(noteId,versions[index].first) }) { old ->
                    val oldText = Documents.plain(old)
                    val now = Documents.plain(Note(noteId,"",text.toString(),color,Documents.encode(text)))
                    val first = oldText.commonPrefixWith(now).length
                    val summary = if (oldText==now) "Текст совпадает" else
                        "${oldText.length} символов, сейчас ${now.length}\nПервое отличие на позиции ${first+1}\n\nБыло\n" +
                        oldText.drop(first.coerceAtLeast(60)-60).take(1000) + "\n\nСейчас\n" +
                        now.drop(first.coerceAtLeast(60)-60).take(1000)
                    confirm(old.title.ifBlank { "Предыдущая версия" },summary,"Восстановить") {
                        val before = Note(noteId,heading.text.toString(),text.toString(),color,Documents.encode(text))
                        restoreNote(old)
                        Changes.push("Версия восстановлена") {
                            val active = Changes.active
                            if (active is Editor && active.noteId==before.id) active.restoreNote(before)
                            else Notes.io.execute { db.save(before,forceHistory=true); runOnUiThread { Changes.active?.reload() } }
                        }
                    }
                }
            }
        }
    }
    private fun restoreNote(note: Note) {
        heading.setText(note.title); color=note.color; paintStrip()
        typing.enabled=false
        body.setText(Documents.decode(note.body,note.marks))
        typing.enabled=true
        photos(); edited(); save()
    }
    private fun format() {
        val formats = listOf("Жирный","Курсив","Подчёркнутый","Зачёркнутый","Заголовок 1","Заголовок 2","Заголовок 3","Цвет текста","Выделение цветом","Размер","Ссылка","Слева","По центру","Справа","• Список","1. Список","Увеличить отступ","Уменьшить отступ","Очистить оформление")
        choice("Форматирование",formats) { i ->
            var a = start
            var b = end
            if (a==b || i in 11..17) {
                while (a>0 && text[a-1]!='\n') a--
                while (b<text.length && text[b]!='\n') b++
            }
            fun mark(span: Any) {
                if (a==b) { notice("Сначала введите или выделите текст"); return }
                val matching = text.getSpans(a,b,span.javaClass).filter { it !is StyleSpan || (span is StyleSpan && it.style==span.style) }
                for (existing in matching) text.removeSpan(existing)
                if (matching.isEmpty() || span !is StyleSpan && span !is UnderlineSpan && span !is StrikethroughSpan)
                    text.setSpan(span,a,b,Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                edited()
            }
            when (i) {
                0,1 -> mark(StyleSpan(i+1))
                2 -> mark(UnderlineSpan())
                3 -> mark(StrikethroughSpan())
                in 4..6 -> mark(RelativeSizeSpan(listOf(1.7f,1.45f,1.2f)[i-4]))
                7 -> chooseInk()
                8 -> palette { mark(BackgroundColorSpan(it)) }
                9 -> choice("Размер",listOf("75 %","100 %","125 %","150 %","200 %")) { mark(RelativeSizeSpan(listOf(.75f,1f,1.25f,1.5f,2f)[it])) }
                10 -> prompt("Адрес","https://") { mark(URLSpan(it)) }
                in 11..13 -> mark(AlignmentSpan.Standard(listOf(Layout.Alignment.ALIGN_NORMAL,Layout.Alignment.ALIGN_CENTER,Layout.Alignment.ALIGN_OPPOSITE)[i-11]))
                14,15 -> convertList(if (i==14) "bullet" else "number")
                16,17 -> {
                    val starts = mutableListOf(a)
                    for (pos in a until b) if (text[pos]=='\n') starts.add(pos+1)
                    for (n in starts.indices.reversed()) {
                        val pos = starts[n]
                        if (i==17) {
                            if (pos+2<=text.length && text.subSequence(pos,pos+2).toString()=="  ") text.delete(pos,pos+2)
                        } else text.insert(pos,"  ")
                    }
                }
                else -> {
                    text.getSpans(a,b,Any::class.java).filter { (it is CharacterStyle && it !is Tag) || it is AlignmentSpan }.forEach { text.removeSpan(it) }
                    edited()
                }
            }
        }
    }
    private fun outline() {
        val lines = mutableListOf<Pair<Int,String>>()
        for (span in text.getSpans(0,text.length,RelativeSizeSpan::class.java)) if (span.sizeChange>1f)
            lines.add(text.getSpanStart(span) to text.subSequence(text.getSpanStart(span),text.getSpanEnd(span)).toString().take(100))
        tags().filter { it.kind=="block" }.forEach { lines.add(text.getSpanStart(it) to it.name) }
        lines.sortBy { it.first }
        if (lines.isEmpty()) notice("Добавьте заголовок или блок")
        else choice("Оглавление",lines.map { it.second }) { body.setSelection(lines[it].first) }
    }
    private var lastSearch = ""
    private fun search() {
        prompt("Найти",lastSearch) { term ->
            if (term.isEmpty()) return@prompt
            lastSearch=term
            choice("Поиск",listOf("Следующее совпадение","Заменить совпадение","Заменить все")) { action ->
                if (!find(term,end)) return@choice
                if (action!=0) prompt("Заменить на") { replacement ->
                    if (action==1) insert(replacement)
                    else {
                        val positions = Regex(Regex.escape(term),RegexOption.IGNORE_CASE).findAll(text.toString()).map { it.range }.toList()
                        for (range in positions.asReversed()) text.replace(range.first,range.last+1,replacement)
                    }
                }
            }
        }
    }
    private fun find(term: String, from: Int): Boolean {
        if (tags().any { it.kind=="block" && !it.info.optBoolean("open") }) toggleAll(true)
        val full = text.toString()
        var pos = full.indexOf(term,from,true)
        if (pos<0) pos=full.indexOf(term,ignoreCase=true)
        if (pos<0) { if (!heading.text.contains(term,true)) notice("Совпадений нет"); return false }
        body.requestFocus(); body.setSelection(pos,pos+term.length); body.post { body.bringPointIntoView(pos) }
        return true
    }
    private fun tags() = text.getSpans(0,text.length,Tag::class.java).sortedBy { text.getSpanStart(it) }
    private fun marker(tag: Tag) = SpannableStringBuilder(OBJECT).apply { setSpan(tag,0,1,Spanned.SPAN_EXCLUSIVE_EXCLUSIVE) }
    private fun adjacentBlock(): Tag? {
        if (start!=end || start==0 || text.getOrNull(start-1)!='\uFFFC') return null
        return text.getSpans(start-1,start,Tag::class.java).firstOrNull {
            it.kind=="block" && !it.info.optBoolean("open")
        }
    }
    private fun currentBlock(): Tag? {
        if (start!=end || start==0) return null
        val blocks=text.getSpans(0,start,Tag::class.java)
        return blocks.filter { it.kind=="block" && it.info.optBoolean("open") && text.getSpanStart(it)<start }
            .sortedByDescending { text.getSpanStart(it) }
            .firstOrNull { block -> boundary(block)?.let { text.getSpanStart(it)>=start } == true }
    }
    private fun focusAt(index: Int) {
        body.requestFocus()
        body.setSelection(index.coerceIn(0,text.length))
        body.post {
            body.bringPointIntoView(start)
            getSystemService(InputMethodManager::class.java).showSoftInput(body,InputMethodManager.SHOW_IMPLICIT)
        }
    }
    private fun makeBlock() {
        val a=start
        val b=end
        val piece=SpannableStringBuilder(text,a,b)
        val info=JSONObject().put("k","block").put("id",uid()).put("name","Блок")
            .put("body",piece.toString()).put("marks",Documents.encode(piece))
        val tag=Tag(info)
        if (a==b) {
            text.insert(a,marker(tag))
            fold(tag,true)
        } else {
            text.replace(a,b,marker(tag))
            body.setSelection(a+1)
        }
    }
    private fun boundary(tag: Tag): Tag? {
        val pos=text.getSpanEnd(tag)
        if (pos<0) return null
        return text.getSpans(pos,text.length,Tag::class.java)
            .filter { it.kind=="end" && it.info.optString("id")==tag.info.optString("id") && text.getSpanStart(it)>=pos }
            .minByOrNull { text.getSpanStart(it) }
    }
    private fun fold(tag: Tag,open: Boolean,focus: Boolean=true): Boolean {
        val pos=text.getSpanStart(tag)
        if (pos<0 || tag.info.optBoolean("open")==open) return false
        val copy=JSONObject(tag.info.toString()).put("open",open)
        val replacement: SpannableStringBuilder
        val limit: Int
        if (open) {
            val payload=Documents.decode(copy.optString("body"),copy.optString("marks"))
            copy.remove("body")
            copy.remove("marks")
            copy.put("padded",true)
            val tail=Tag(JSONObject().put("k","end").put("id",copy.getString("id")))
            replacement=marker(Tag(copy)).append("\n").append(payload).append("\n").append(marker(tail))
            limit=pos+1
        } else {
            val last=boundary(tag) ?: return false
            var from=pos+1
            var until=text.getSpanStart(last)
            if (until<from) return false
            if (copy.optBoolean("padded")) {
                if (from<until && text[from]=='\n') from++
                if (until>from && text[until-1]=='\n') until--
            }
            val payload=SpannableStringBuilder(text,from,until)
            copy.remove("padded")
            copy.put("body",payload.toString()).put("marks",Documents.encode(payload))
            replacement=marker(Tag(copy))
            limit=text.getSpanEnd(last)
        }
        // Android can retain the old ReplacementSpan on an exact-range replacement.
        text.removeSpan(tag)
        text.replace(pos,limit,replacement)
        if (focus && open) focusAt(pos+2) else body.setSelection(pos+1)
        body.selectionMoved?.invoke()
        return true
    }
    private fun toggleAll(open: Boolean) {
        do {
            val batch = tags().filter { it.kind=="block" && it.info.optBoolean("open")!=open }.asReversed()
            var changed = false
            for (tag in batch) if (fold(tag,open,false)) changed=true
        } while (open && changed)
        photos()
    }
    private fun tap(offset: Int,x: Float,y: Float): Boolean {
        if (offset<0 || !ready) return false
        val at = listOf(offset,offset-1).firstOrNull { it in text.indices && text[it] in "☐☑\uFFFC" }
        if (at!=null && text[at]!='\uFFFC') {
            text.replace(at,at+1,if (text[at]=='☐') "☑" else "☐")
            return true
        }
        val tag = if (at==null) null else text.getSpans(at,at+1,Tag::class.java).firstOrNull()
        if (tag==null) {
            val link = text.getSpans(offset,offset,URLSpan::class.java).firstOrNull() ?: return false
            val uri = Uri.parse(link.url)
            if (uri.scheme in listOf("https","http")) confirm("Открыть ссылку?",link.url,"Открыть") {
                runCatching { startActivity(Intent(Intent.ACTION_VIEW,uri)) }.onFailure { notice("Нет браузера") }
            }
            return true
        }
        when (tag.kind) {
            "photo" -> if (tag.hitArea.contains(x,y)) body.selectPhoto(tag)
            "block" -> {
                if (!tag.hitArea.contains(x,y)) return false
                val more = x >= tag.hitArea.right-dp(28)
                if (more) blockMenu(tag)
                else {
                    fold(tag,!tag.info.optBoolean("open"))
                    photos()
                }
            }
            "end" -> if (tag.hitArea.contains(x,y)) tags().find { it.kind=="block" && it.info.optString("id")==tag.info.optString("id") }?.let { fold(it,false) }
        }
        return true
    }
    companion object { private var blockClip: String? = null }
    private fun clipCopy() = marker(Tag(JSONObject(blockClip!!).put("id",uid())))
    private fun blockMenu(tag: Tag) {
        val open = tag.info.optBoolean("open")
        val opts = listOf(if (open) "Свернуть" else "Раскрыть","Переименовать","В обычный текст","Копировать","Вырезать","В отдельную заметку","Удалить блок","Показывать на карточке")
        choice(tag.name,opts) { mode ->
            if (mode==0) { fold(tag,!open); photos(); return@choice }
            if (mode==7) { setPreview(tag.info.getString("id"),"block"); return@choice }
            val a = text.getSpanStart(tag)
            if (a<0) return@choice
            if (mode==1) {
                prompt("Название блока",tag.name) { value ->
                    tag.info.put("name",value.ifBlank { "Блок" })
                    text.removeSpan(tag)
                    text.setSpan(tag,a,a+1,Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    edited()
                }
                return@choice
            }
            if (open && !fold(tag,false)) { notice("Не найден конец блока"); return@choice }
            val closed = text.getSpans(a,a+1,Tag::class.java).first().info
            val value = closed.optString("body")
            val marks = closed.optString("marks")
            when (mode) {
                2 -> { text.removeSpan(text.getSpans(a,a+1,Tag::class.java).first()); text.replace(a,a+1,Documents.decode(value,marks)); photos() }
                3,4 -> {
                    blockClip=closed.toString()
                    if (mode==4) text.delete(a,a+1)
                    notice("Вставка блока доступна в меню заметки")
                }
                5 -> mutate("Создана заметка из блока",{ create(Note(uid(),closed.optString("name"),value,color,marks),intent.getStringExtra("parent").orEmpty()) })
                6 -> confirm("Удалить блок?","Будет удалено и его содержимое.","Удалить") { text.delete(a,a+1) }
            }
        }
    }
    private fun convertList(kind: String,subitem: Boolean=false) {
        body.requestFocus()
        val previous=typing.enabled
        typing.enabled=false
        try { body.listSelection(kind,subitem) } finally { typing.enabled=previous }
        photos()
    }
    private fun checks() {
        val items = Regex("(?m)^[ \\t]*[☐☑]").findAll(text.toString()).map { it.range.last }.toList()
        val done = items.filter { text[it]=='☑' }
        choice("Выполнено · ${done.size} из ${items.size}",listOf("Добавить пункт","Добавить подпункт","Сбросить отметки","Скрыть выполненные в блоках","Перенести строку вверх","Перенести строку вниз")) { mode ->
            when (mode) {
                0,1 -> if (start!=end) convertList("check",mode==1)
                    else insert((if (start>0 && text[start-1]!='\n') "\n" else "") + if (mode==0) "☐ " else "    ☐ ")
                2 -> done.forEach { text.replace(it,it+1,"☐") }
                3 -> done.asReversed().forEach { pos ->
                    val stop = text.indexOf('\n',pos).let { if (it<0) text.length else it }
                    val piece = SpannableStringBuilder(text,pos,stop)
                    val block = JSONObject().put("k","block").put("name","Выполнено").put("id",uid())
                        .put("body",piece.toString()).put("marks",Documents.encode(piece))
                    text.replace(pos,stop,marker(Tag(block)))
                }
                else -> moveLine(mode==4)
            }
        }
    }
    private fun moveLine(up: Boolean) {
        val value = text.toString()
        val a = value.lastIndexOf('\n',start-1)+1
        val b = value.indexOf('\n',start).let { if (it<0) value.length else it }
        if ((up && a==0) || (!up && b==value.length)) return
        val left = if (up) value.lastIndexOf('\n',a-2)+1 else a
        val right = if (up) b else value.indexOf('\n',b+1).let { if (it<0) value.length else it }
        val split = if (up) a-1 else b
        val moved = SpannableStringBuilder(text,split+1,right).append("\n").append(SpannableStringBuilder(text,left,split))
        text.replace(left,right,moved)
        body.setSelection(if (up) left else left+right-split)
    }
    private var replacing = ""
    private fun pick(code: Int,type: String) {
        startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).setType(type).addCategory(Intent.CATEGORY_OPENABLE),code)
    }
    private fun pickPhoto() { replacing=""; imagePicker(3) }
    private fun photos() {
        if (body.width<=0) { body.post { if (!isDestroyed && body.width>0) photos() }; return }
        for (tag in tags().filter { it.kind=="photo" }) {
            val key = tag.info.getString("file")
            val width = (body.width-body.paddingLeft-body.paddingRight)*tag.info.optInt("scale",80)/100
            tag.width = width.coerceAtLeast(1)
            Photos.load(this,key,800) { image ->
                val pos = text.getSpanStart(tag)
                if (pos>=0 && !isDestroyed && tag.info.optString("file")==key) {
                    tag.image=image
                    text.removeSpan(tag); text.setSpan(tag,pos,pos+1,Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    body.requestLayout(); body.invalidate()
                }
            }
        }
    }
    private fun addPhoto(uri: Uri) {
        val target = replacing
        replacing=""
        work({ copyPhoto(uri) }) { key ->
            val old = tags().find { it.info.optString("id")==target && it.kind=="photo" }
            if (old!=null) { old.info.put("file",key); photos(); edited() }
            else insert(marker(Tag(JSONObject().put("k","photo").put("id",uid()).put("file",key).put("name","Фото"))))
        }
    }
    private fun photoMenu(tag: Tag) {
        val pos = text.getSpanStart(tag)
        choice("Изображение",listOf("Открыть","Размер","Подпись","Выравнивание","Перенести выше","Перенести ниже","Заменить","Удалить","Кадрировать","Показывать на карточке")) { mode ->
            when (mode) {
                0 -> {
                    val view = ImageView(this).apply { adjustViewBounds=true; setImageBitmap(tag.image) }
                    val dialog = android.app.Dialog(this,android.R.style.Theme_Material_NoActionBar_Fullscreen)
                    view.setOnClickListener { dialog.dismiss() }
                    dialog.setContentView(view); dialog.show()
                    Photos.load(this,tag.info.getString("file"),1800) { view.setImageBitmap(it) }
                }
                1 -> body.selectPhoto(tag)
                2 -> prompt("Подпись",tag.name) { tag.info.put("name",it); photos(); edited() }
                3 -> choice("Выравнивание абзаца",listOf("Слева","По центру","Справа")) { i ->
                    text.getSpans(pos,pos+1,AlignmentSpan.Standard::class.java).forEach { text.removeSpan(it) }
                    text.setSpan(AlignmentSpan.Standard(listOf(Layout.Alignment.ALIGN_NORMAL,Layout.Alignment.ALIGN_CENTER,Layout.Alignment.ALIGN_OPPOSITE)[i]),pos,pos+1,Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    edited()
                }
                4,5 -> {
                    val value = text.toString()
                    val dest = if (mode==4) value.lastIndexOf('\n',pos-1).coerceAtLeast(0)
                        else value.indexOf('\n',pos+1).let { if (it<0) value.length else it+1 }
                    text.delete(pos,pos+1); text.insert(if (dest>pos) dest-1 else dest,marker(tag)); photos()
                }
                6 -> { replacing=tag.info.getString("id"); imagePicker(3) }
                8 -> choice("Пропорции",listOf("Оригинал","Квадрат","4 ∶ 3","16 ∶ 9","3 ∶ 4")) { index ->
                    choice("Область кадра",listOf("Начало","Центр","Конец")) { anchor ->
                        tag.info.put("aspect",listOf(0.0,1.0,4.0/3,16.0/9,0.75)[index])
                        tag.info.put("anchor",anchor*50)
                        photos(); edited()
                    }
                }
                9 -> setPreview(tag.info.getString("id"),"photo")
                7 -> confirm("Удалить изображение?","Оно исчезнет из заметки.","Удалить") { text.delete(pos,pos+1) }
            }
        }
    }
    private fun export(ext: String) {
        startActivityForResult(Intent(Intent.ACTION_CREATE_DOCUMENT).setType(if (ext=="md") "text/markdown" else "text/plain")
            .addCategory(Intent.CATEGORY_OPENABLE).putExtra(Intent.EXTRA_TITLE,heading.text.toString().ifBlank { "Заметка" }+".$ext"),2)
    }
    private fun importText(uri: Uri) = work({ readTextFile(uri) }) { insert(it) }
    @Deprecated("Android result") override fun onActivityResult(code: Int,result: Int,data: Intent?) {
        super.onActivityResult(code,result,data)
        val uri = data?.data ?: return
        if (result != RESULT_OK) return
        when (code) {
            1 -> if (ready) importText(uri) else pendingImport=uri
            2 -> work({
                val value = db.read(noteId)?.let { Documents.plain(it) }.orEmpty()
                requireNotNull(contentResolver.openOutputStream(uri,"wt")).bufferedWriter().use { it.write(value) }
            }) { notice("Текст сохранён без оформления и изображений") }
            3 -> if (ready) addPhoto(uri) else pendingPhoto=uri
            4 -> if (ready) loadBackground(uri) else pendingBackground=uri
            5 -> if (ready) loadTitlePhoto(uri) else pendingTitlePhoto=uri
        }
    }
    private fun loadBackground(uri: Uri) = work({ copyPhoto(uri) }) { changeBackground(photoStyle(it)) }
    private fun changeTitlePhoto(key: String?) {
        if (revision==0L && intent.getStringExtra("id")==null) edited()
        save()
        mutate("Картинка заголовка изменена",{
            patch(listOf(noteId)) { c -> android.content.ContentValues().apply {
                val style=c.style.json()
                if (key==null) style.remove("titlePhoto") else style.put("titlePhoto",key)
                put("style",style.toString())
            } }
        })
    }
    private fun loadTitlePhoto(uri: Uri) = work({ copyPhoto(uri) }) { changeTitlePhoto(it) }
    private var pendingTitlePhoto: Uri? = null
    private var pendingBackground: Uri? = null
    private var pendingPhoto: Uri? = null
}
