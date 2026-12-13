package ru.graund.localnotes

import android.content.ContentValues
import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.*
import android.text.*
import android.text.style.BackgroundColorSpan
import android.view.*
import android.widget.*
import androidx.recyclerview.widget.*
import androidx.recyclerview.widget.StaggeredGridLayoutManager.LayoutParams
import java.text.DateFormat
import java.util.Date

class Home : Desk() {
    private val timer = Handler(Looper.getMainLooper())
    private val searchLater = Runnable { reload() }
    @Volatile private var generation = 0
    private var folder = ""
    private var page = NORMAL
    private var all = emptyList<Card>()
    private var rows = mutableListOf<Any>()
    private val selected = linkedSetOf<String>()
    private lateinit var query: EditText
    private lateinit var title: TextView
    private lateinit var nav: Button
    private lateinit var menu: Button
    private lateinit var add: Button
    private lateinit var list: RecyclerView
    private lateinit var layout: StaggeredGridLayoutManager
    private val tiles = Tiles()
    private var local = false
    private var filter = ""
    private var tag = ""
    private var shade = -1
    private var sort = 0
    private var density = 2
    private var changedOrder = false
    private var photoTargets = listOf<String>()
    private val names = listOf("Заметки","Архив","Корзина","","Шаблоны")
    private val current get() = all.firstOrNull { it.id == folder }
    private val picked get() = all.filter { it.id in selected }

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        folder = state?.getString("folder") ?: settings.getString("folder","").orEmpty()
        page = state?.getInt("page") ?: NORMAL
        density = settings.getInt("density",if (settings.getBoolean("grid",true)) 2 else 1)
        sort = settings.getInt("sort",0)
        local = state?.getBoolean("local") ?: false
        filter = state?.getString("filter").orEmpty()
        tag = state?.getString("tag").orEmpty()
        shade = state?.getInt("shade") ?: -1
        photoTargets = state?.getStringArrayList("targets").orEmpty()
        selected.addAll(state?.getStringArrayList("selected").orEmpty())
        val root = FrameLayout(this).apply { setBackgroundColor(paper) }
        val stack = column().apply { setPadding(dp(10),dp(8),dp(10),0); isFocusableInTouchMode = true }
        val heading = row()
        nav = action("☰","Разделы") { if (selected.isNotEmpty() || folder.isNotEmpty()) goBack() else sections() }
        nav.textSize = 21f
        heading.addView(nav)
        title = label("",29).apply { serif(); maxLines = 1; ellipsize = TextUtils.TruncateAt.END }
        heading.fill(title)
        menu = action("⋮","Меню") { if (selected.isEmpty()) settingsMenu() else operations() }
        menu.textSize = 25f
        heading.addView(menu)
        stack.addView(heading)
        query = EditText(this).apply {
            isSingleLine = true; textSize = 16f; setTextColor(ink); setHintTextColor(muted)
            setPadding(dp(16),0,dp(16),0); background = panel(surface,17)
            setText(state?.getString("query").orEmpty())
        }
        val search = row()
        search.addView(query,LinearLayout.LayoutParams(0,dp(46),1f))
        search.addView(action("Фильтр") { filters() })
        stack.addView(search,LinearLayout.LayoutParams(-1,-2).apply { setMargins(dp(6),dp(8),0,dp(6)) })
        layout = StaggeredGridLayoutManager(density,RecyclerView.VERTICAL)
        list = RecyclerView(this).apply {
            layoutManager = layout; adapter = tiles; itemAnimator = null
            setPadding(0,0,0,dp(112)); clipToPadding = false
            isVerticalScrollBarEnabled = true
        }
        helper.attachToRecyclerView(list)
        stack.addView(list,-1,-1)
        root.addView(stack)
        add = action("＋   Заметка","Создать заметку") { open(null) }.apply {
            setTextColor(paper); background = panel(pine,20); elevation = dp(3).toFloat()
            setPadding(dp(24),0,dp(24),0)
        }
        root.addView(add,FrameLayout.LayoutParams(-2,dp(54),Gravity.BOTTOM or Gravity.END).apply {
            marginEnd = dp(18); bottomMargin = dp(18)
        })
        content(root)
        query.changed {
            generation++
            timer.removeCallbacks(searchLater)
            timer.postDelayed(searchLater,160)
        }
        if (state == null && isTaskRoot) settings.getString("open",null)?.let { open(it) }
        Notes.io.execute { store.purge() }
    }
    private fun open(id: String?) {
        startActivity(Intent(this,Editor::class.java).putExtra("id",id).putExtra("parent",folder)
            .putExtra("find",query.text.toString().trim()))
    }
    override fun onResume() {
        super.onResume()
        sort = settings.getInt("sort",sort)
        density = settings.getInt("density",density)
        layout.spanCount = density
        reload()
    }
    override fun onDestroy() { generation++; timer.removeCallbacks(searchLater); super.onDestroy() }
    override fun onSaveInstanceState(out: Bundle) {
        super.onSaveInstanceState(out)
        out.putString("query",query.text.toString()); out.putString("folder",folder); out.putInt("page",page)
        out.putBoolean("local",local); out.putString("filter",filter); out.putString("tag",tag); out.putInt("shade",shade)
        out.putStringArrayList("targets",ArrayList(photoTargets)); out.putStringArrayList("selected",ArrayList(selected))
    }
    private fun sections() = choice("Разделы",listOf("Заметки","Архив","Корзина","Шаблоны","Оформление и настройки")) {
        if (it == 4) settingsMenu() else navigate("",if (it==3) TEMPLATE else it)
    }
    private fun navigate(id: String, dest: Int = NORMAL) {
        folder = id; page = dest; selected.clear(); clearFilters(); query.setText("")
        settings.edit().putString("folder",id).apply()
        list.scrollToPosition(0); reload()
    }
    private fun goBack() {
        when {
            selected.isNotEmpty() -> { selected.clear(); display() }
            query.length()>0 || filtered() -> { query.setText(""); clearFilters(); reload() }
            folder.isNotEmpty() -> navigate(current?.parent.orEmpty())
            page != NORMAL -> navigate("")
            else -> finish()
        }
    }
    @Deprecated("Android back") override fun onBackPressed() = goBack()
    private fun settingsMenu() {
        val actions = linkedMapOf<String,()->Unit>()
        if (page == NORMAL) actions["Создать папку"] = {
            prompt("Новая папка") { name ->
                if (name.isNotBlank()) {
                    val parent = folder
                    mutate("Папка создана",{ create(Note(uid(),name.trim(),"",0),parent,true) })
                }
            }
        }
        actions["Вид и плотность"] = {
            choice("Вид",listOf("Список","Плитки · 2 колонки","Плитки · 3 колонки","Плитки · 4 колонки")) {
                val previous = density
                density = it+1
                settings.edit().putInt("density",density).apply()
                layout.spanCount = density
                if (previous != density) Changes.push("Вид изменён") {
                    settings.edit().putInt("density",previous).apply()
                    (Changes.active as? Home)?.recreate()
                }
                display()
            }
        }
        actions["Тема"] = {
            choice("Тема",listOf("Как на устройстве","Светлая","Тёмная")) {
                val old = settings.getInt("theme",0)
                if (old != it) {
                    settings.edit().putInt("theme",it).apply()
                    Changes.push("Тема изменена") { settings.edit().putInt("theme",old).apply(); Changes.active?.recreate() }
                    recreate()
                }
            }
        }
        actions["Сортировка"] = {
            choice("Сортировка",listOf("По изменению","По названию","По созданию","Вручную · тяните за ⠿")) {
                val previous = sort
                sort = it
                settings.edit().putInt("sort",sort).apply()
                if (previous != sort) Changes.push("Сортировка изменена") {
                    settings.edit().putInt("sort",previous).apply()
                    (Changes.active as? Home)?.recreate()
                }
                display()
            }
        }
        actions["Выделить все"] = { selected.addAll(rows.filterIsInstance<Card>().map { it.id }); display() }
        actions["Резервная копия и экспорт"] = { backupMenu() }
        choice("Настройки",actions.keys.toList()) { actions.values.elementAt(it)() }
    }
    private fun filtered() = filter.isNotEmpty() || tag.isNotEmpty() || shade >= 0
    private fun clearFilters() { filter = ""; tag = ""; shade = -1; local = false }
    private fun filters() {
        val tags = all.flatMap { it.tags.split(",") }.map { it.trim() }.filter { it.isNotBlank() }.distinct()
        choice("Фильтры",listOf("Сбросить","Только в этой папке","Во всех папках","Тег","Цвет","С блоками","С изображениями","С чек-листами")) {
            when (it) {
                0 -> clearFilters()
                1 -> local = true
                2 -> local = false
                3 -> if (tags.isEmpty()) notice("Теги можно задать удержанием карточки") else choice("Тег",tags) { tag = tags[it]; display() }
                4 -> choice("Цвет",tintNames) { shade = it; display() }
                else -> filter = listOf("block","photo","check")[it-5]
            }
            display()
        }
    }
    private fun header() {
        nav.text = when { selected.isNotEmpty() -> "×"; folder.isNotEmpty() -> "‹"; else -> "☰" }
        title.text = if (selected.isEmpty()) current?.title ?: names[page] else "Выбрано · ${selected.size}"
        query.hint = if (local) "Поиск в папке" else "Поиск по заметкам"
        add.visibility = if (page==NORMAL && selected.isEmpty()) View.VISIBLE else View.GONE
        menu.contentDescription = if (selected.isEmpty()) "Настройки" else "Действия с выбранными"
    }
    override fun reload() {
        val token = ++generation
        val term = query.text.toString().trim()
        work({
            val records = store.cards(includeAll=true) { token != generation }
            val hits = if (term.isEmpty()) null else store.cards(term,true) { token != generation }.map { it.id }.toSet()
            records to hits
        }) { (records,hits) ->
            if (token == generation) {
                all = records
                if (!availableParent(folder,all.associateBy { it.id })) folder = ""
                matches = hits; display()
            }
        }
    }
    private var matches: Set<String>? = null
    private fun display() {
        val map = all.associateBy { it.id }
        val global = !local && (matches != null || filtered())
        val visible = all.filter { c ->
            c.state == page && availableParent(c.parent,map) &&
                (page != NORMAL || global || c.parent == folder || (folder.isEmpty() && c.pinned && !c.folder)) &&
                matches?.contains(c.id) != false && (shade<0 || c.color==shade) && c.elements.contains(filter) &&
                (tag.isEmpty() || c.tags.split(",").any { it.trim()==tag })
        }
        val ordered = when (sort) {
            1 -> visible.sortedBy { it.title.lowercase() }
            2 -> visible.sortedByDescending { it.created }
            3 -> visible.sortedBy { it.rank }
            else -> visible
        }
        val next = mutableListOf<Any>()
        if (filtered()) next.add("Фильтры · сбросить")
        val folders = ordered.filter { it.folder }
        if (folders.isNotEmpty()) {
            next.add("Папки")
            if (!settings.getBoolean("fold_$folder",false) || global) next.addAll(folders)
        }
        val pins = ordered.filter { it.pinned && !it.folder }
        if (pins.isNotEmpty()) { next.add("Закреплённые"); next.addAll(pins) }
        val others = ordered.filter { !it.pinned && !it.folder }
        if (others.isNotEmpty() && (folders.isNotEmpty() || pins.isNotEmpty())) next.add("Остальные")
        next.addAll(others)
        if (visible.isEmpty()) next.add(if (filtered() || matches!=null) "Совпадений нет" else if (page==NORMAL) "Здесь появятся ваши заметки" else "Здесь пока пусто")
        rows = next
        selected.retainAll(rows.filterIsInstance<Card>().map { it.id }.toSet())
        header()
        tiles.notifyDataSetChanged()
    }
    private fun select(id: String) {
        if (!selected.add(id)) selected.remove(id)
        header(); tiles.notifyDataSetChanged()
    }
    private val drag = object : ItemTouchHelper.SimpleCallback(15,0) {
        override fun isLongPressDragEnabled() = false
        override fun onSwiped(h: RecyclerView.ViewHolder,d: Int) {}
        override fun onMove(rv: RecyclerView,h: RecyclerView.ViewHolder,target: RecyclerView.ViewHolder): Boolean {
            val a = h.bindingAdapterPosition
            val b = target.bindingAdapterPosition
            val first = rows.getOrNull(a) as? Card ?: return false
            val last = rows.getOrNull(b) as? Card ?: return false
            if (first.folder != last.folder || first.pinned != last.pinned) return false
            rows.add(b,rows.removeAt(a)); tiles.notifyItemMoved(a,b); changedOrder = true
            return true
        }
        override fun clearView(rv: RecyclerView,h: RecyclerView.ViewHolder) {
            super.clearView(rv,h)
            if (!changedOrder) return
            changedOrder = false
            val ordered = rows.filterIsInstance<Card>()
            val ranks = ordered.mapIndexed { i,c -> c.id to i.toLong() }.toMap()
            mutate("Порядок изменён",{ patch(ranks.keys) { c -> ContentValues().apply { put("rank",ranks[c.id]) } } })
        }
    }
    private val helper by lazy { ItemTouchHelper(drag) }
    private inner class Holder(val box: LinearLayout) : RecyclerView.ViewHolder(box)
    private inner class Tiles : RecyclerView.Adapter<Holder>() {
        override fun getItemCount() = rows.size
        override fun onCreateViewHolder(parent: ViewGroup,type: Int) = Holder(column().apply {
            layoutParams = LayoutParams(-1,-2).apply { setMargins(dp(5),dp(5),dp(5),dp(5)) }
        })
        override fun onBindViewHolder(holder: Holder,pos: Int) {
            val box = holder.box
            box.removeAllViews(); box.background = null; box.tag = null; box.clipToOutline=false
            box.setOnClickListener(null); box.setOnLongClickListener(null)
            box.isClickable = false; box.isLongClickable = false
            val item = rows[pos]
            (box.layoutParams as LayoutParams).isFullSpan = item !is Card
            if (item !is Card) {
                box.setPadding(dp(5),dp(8),0,dp(6))
                box.addView(label(item.toString(),15,muted))
                if (item=="Папки") box.setOnClickListener {
                    val key = "fold_$folder"
                    settings.edit().putBoolean(key,!settings.getBoolean(key,false)).apply(); display()
                }
                if (item=="Фильтры · сбросить") box.setOnClickListener { clearFilters(); display() }
                return
            }
            val pad = dp(if (density > 2) 10 else 16)
            box.setPadding(pad,pad,pad,pad)
            val s = item.style.json()
            val bg = s.optInt("bg",tints[item.color])
            val fg = s.optInt("fg",if (s.has("bg")) contrast(bg) else ink)
            val tile = panel(bg,18)
            if (s.has("end")) { tile.orientation = GradientDrawable.Orientation.TL_BR; tile.colors = intArrayOf(bg,s.getInt("end")) }
            if (item.id in selected) tile.setStroke(dp(3),contrast(bg))
            box.background = tile
            val key = s.optString("photo")
            if (key.isNotEmpty()) backgroundPhoto(box,key,s,tile,item.id)
            val top = row()
            val prefix = s.optString("icon",if (item.folder) "▰" else "")
            top.fill(label("",if (density>2) 17 else 21,fg).apply {
                text = highlight(listOf(prefix,item.title.ifBlank { "Без названия" }).filter { it.isNotBlank() }.joinToString(" "))
                serif(); maxLines = 3; ellipsize = TextUtils.TruncateAt.END
            })
            if (sort==3) top.addView(action("⠿","Изменить порядок") {}.apply {
                setTextColor(fg); setPadding(0,0,0,0); minWidth = dp(32)
                setOnTouchListener { _,event -> if (event.actionMasked==MotionEvent.ACTION_DOWN) helper.startDrag(holder); false }
            })
            box.addView(top)
            if (!item.folder) {
                val preview = s.optInt("preview",0)
                if (preview==5) livePreview(box,item,s,fg)
                val lines = item.preview.lines()
                val checks = lines.filter { it.trimStart().startsWith("☐") || it.trimStart().startsWith("☑") }
                val text = when (preview) {
                    1,5 -> ""
                    2 -> checks.joinToString("\n")
                    3 -> "${checks.count { '☑' in it }} / ${checks.size} выполнено"
                    4 -> s.optString("excerpt")
                    else -> item.preview.trim()
                }
                if (text.isNotBlank()) box.addView(label("",15,fg).apply {
                    this.text = highlight(text); maxLines = s.optInt("lines",if (density==1) 4 else 9)
                    ellipsize = TextUtils.TruncateAt.END; setPadding(0,dp(9),0,0)
                })
                if (checks.isNotEmpty() && preview!=1 && preview!=3 && selected.isEmpty() && page==NORMAL) {
                    val next = checks.indexOfFirst { '☐' in it }
                    box.addView(action(if (next<0) "☑ Все" else "☐ Отметить","Отметить пункт") {
                        choice("Чек-лист",checks) { index -> toggleCheck(item,index) }
                    }.apply { setTextColor(fg); setPadding(0,0,0,0) })
                }
            }
            if (item.tags.isNotEmpty()) box.addView(label(item.tags,13,fg).apply { setPadding(0,dp(9),0,0) })
            if (!s.optBoolean("hide")) box.addView(label(if (item.folder) "Внутри · ${all.count { it.parent == item.id && it.state==NORMAL }}" else DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date(item.changed)),12,fg).apply {
                alpha = 0.72f; setPadding(0,dp(14),0,0)
            })
            box.setOnLongClickListener { select(item.id); true }
            box.setOnClickListener {
                when {
                    selected.isNotEmpty() -> select(item.id)
                    page==TRASH -> { select(item.id); operations() }
                    item.folder -> navigate(item.id)
                    page==TEMPLATE -> duplicate(item,true)
                    else -> open(item.id)
                }
            }
        }
    }
    private fun livePreview(box: LinearLayout, card: Card, style: org.json.JSONObject, fg: Int) {
        val spot = column()
        box.addView(spot)
        work({
            val note = requireNotNull(store.read(card.id))
            val marks = note.marks.marks()
            val element = marks.firstOrNull { it.optString("id")==style.optString("source") && it.optString("k")==style.optString("kind") }
            if (element==null) "" to Documents.preview(note)
            else if (element.optString("k")=="photo") element.optString("file") to element.optString("name")
            else {
                val content = if (element.optBoolean("open")) {
                    val end = marks.firstOrNull { it.optString("k")=="end" && it.optString("id")==element.optString("id") }
                    val start = element.getInt("b")
                    note.body.substring(start,(end?.optInt("a") ?: start).coerceAtLeast(start))
                } else element.optString("body")
                "" to (element.optString("name")+"\n"+content.take(350).replace(OBJECT,""))
            }
        }) { (key,value) ->
            if (spot.parent!==box) return@work
            if (key.isNotEmpty()) {
                val photo = ImageView(this).apply { adjustViewBounds=true; maxHeight=dp(240); scaleType=ImageView.ScaleType.FIT_CENTER }
                spot.addView(photo,-1,-2)
                Photos.load(this,key,420) { photo.setImageBitmap(it) }
            }
            spot.addView(label(value,15,fg).apply { maxLines=style.optInt("lines",9); ellipsize=TextUtils.TruncateAt.END })
        }
    }
    private fun highlight(text: String): CharSequence {
        val term = query.text.toString().trim()
        if (term.isEmpty()) return text
        val out = SpannableString(text)
        var i = text.indexOf(term,ignoreCase=true)
        while (i>=0) {
            out.setSpan(BackgroundColorSpan(0x779E9224),i,i+term.length,Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            i = text.indexOf(term,i+term.length,true)
        }
        return out
    }
    private fun applyAction(label: String, change: Notes.() -> (() -> Unit)) {
        mutate(label,change) { selected.clear(); reload() }
    }
    private fun operations() {
        val ids = selected.toList()
        val cards = picked
        if (cards.isEmpty()) return
        val one = cards.singleOrNull()
        val actions = linkedMapOf<String,()->Unit>()
        if (page == TRASH) {
            actions["Восстановить"] = { applyAction("Восстановлено") { changeState(ids,NORMAL) } }
            actions["Удалить навсегда"] = {
                confirm("Удалить навсегда?","Выбрано: ${ids.size}. Содержимое папок также будет удалено. Через 10 секунд восстановление станет невозможным.","Удалить навсегда") {
                    applyAction("Удалено навсегда") { changeState(ids,PURGE) }
                }
            }
        } else {
            if (page == ARCHIVE || page==TEMPLATE) actions["Вернуть в заметки"] = { applyAction("Возвращено в заметки") { changeState(ids,NORMAL) } }
            if (page == NORMAL && cards.none { it.folder }) {
                val pin = cards.any { !it.pinned }
                actions[if (pin) "Закрепить" else "Открепить"] = {
                    applyAction(if (pin) "Закреплено" else "Откреплено") { patch(ids) { ContentValues().apply { put("pinned",pin) } } }
                }
                actions["В архив"] = { applyAction("Перемещено в архив") { changeState(ids,ARCHIVE) } }
                actions["Сделать шаблоном"] = { applyAction("Перемещено в шаблоны") { changeState(ids,TEMPLATE) } }
            }
            if (page==NORMAL) actions["Переместить"] = {
                val blocked = descendants(all,ids)
                val map = all.associateBy { it.id }
                val places = all.filter { it.folder && it.id !in blocked && it.state==NORMAL && availableParent(it.parent,map) }
                val paths = places.map { c -> generateSequence(c) { map[it.parent] }.map { it.title }.toList().reversed().joinToString(" / ") }
                choice("Куда переместить",listOf("Главный экран")+paths) {
                    val destination = places.getOrNull(it-1)?.id.orEmpty()
                    applyAction("Перемещено") { move(ids,destination) }
                }
            }
            actions["Оформление"] = { customize(ids,cards.first()) }
            actions["Теги"] = {
                prompt("Теги через запятую",one?.tags.orEmpty()) { tags ->
                    applyAction("Теги обновлены") { patch(ids) { ContentValues().apply { put("tags",tags.trim()) } } }
                }
            }
            if (one != null) {
                actions["Переименовать"] = {
                    prompt("Название",one.title) { name ->
                        if (!one.folder || name.isNotBlank()) applyAction("Название изменено") { patch(ids) { ContentValues().apply { put("title",name.take(240)) } } }
                    }
                }
                if (!one.folder) actions["Дублировать"] = { duplicate(one,false) }
            }
            if (cards.size>1 && cards.none { it.folder }) actions["Объединить в новую заметку"] = {
                val dest = folder
                applyAction("Создана общая заметка") {
                    val body = SpannableStringBuilder()
                    for (id in ids) {
                        val note = requireNotNull(read(id))
                        if (body.isNotEmpty()) body.append("\n\n")
                        if (note.title.isNotBlank()) body.append(note.title).append("\n")
                        body.append(Documents.decode(note.body,note.marks))
                    }
                    create(Note(uid(),cards.first().title,body.toString(),cards.first().color,Documents.encode(body)),dest)
                }
            }
            actions["Удалить"] = {
                confirm("Переместить в корзину?","Выбрано: ${ids.size}. Восстановить можно в разделе «Корзина».","Удалить") {
                    applyAction("Перемещено в корзину") { changeState(ids,TRASH) }
                }
            }
        }
        actions["Выделить все"] = { selected.addAll(rows.filterIsInstance<Card>().map { it.id }); display() }
        choice(one?.title?.ifBlank { "Без названия" } ?: "Выбрано · ${ids.size}",actions.keys.toList()) { actions.values.elementAt(it)() }
    }
    private fun duplicate(card: Card, use: Boolean) {
        val id = uid()
        mutate("Копия создана",{
            val old = requireNotNull(read(card.id))
            create(old.copy(id=id,title=if (use) old.title else old.title+" · копия"),card.parent,original=card)
        }) { selected.clear(); if (use) { navigate(card.parent); open(id) } else reload() }
    }
    private fun toggleCheck(card: Card,index: Int) {
        applyAction("Отметка изменена") {
            val old = requireNotNull(read(card.id))
            val pos = Regex("(?m)^[ \\t]*[☐☑]").findAll(old.body).elementAt(index).range.last
            val next = if (old.body[pos]=='☐') "☑" else "☐"
            save(old.copy(body=old.body.replaceRange(pos,pos+1,next)))
            val undo: () -> Unit = {
                val live = requireNotNull(read(card.id))
                if (live.body.getOrNull(pos)==next[0]) save(live.copy(body=live.body.replaceRange(pos,pos+1,old.body[pos].toString())))
            }
            undo
        }
    }
    private fun style(ids: List<String>, edit: org.json.JSONObject.() -> Unit) {
        applyAction("Оформление изменено") {
            patch(ids) { c -> ContentValues().apply { put("style",c.style.json().apply(edit).toString()) } }
        }
    }
    private fun customize(ids: List<String>, card: Card) {
        val current = card.style.json()
        choice("Оформление",listOf("Цвет","Свой цвет","Градиент","Фото на фоне","Свет и тень","Цвет текста","Иконка","Предпросмотр","Высота в строках","Дата и счётчик","Сбросить","Масштаб и положение фона")) { which ->
            when (which) {
                0 -> choice("Палитра",tintNames) { color ->
                    applyAction("Цвет изменён") { patch(ids) { c ->
                        ContentValues().apply {
                            put("color",color)
                            put("style",c.style.json().apply { listOf("bg","end","photo","fg").forEach { remove(it) } }.toString())
                        }
                    } }
                }
                1 -> palette { color -> style(ids) { put("bg",color); remove("end"); remove("photo") } }
                2 -> palette { start -> palette { end -> style(ids) { put("bg",start); put("end",end); remove("photo") } } }
                3 -> { photoTargets=ids; startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).setType("image/*").addCategory(Intent.CATEGORY_OPENABLE),21) }
                4 -> choice("Свет и тень",listOf("Светлее на 50 %","Светлее на 25 %","Без наложения","Темнее на 25 %","Темнее на 50 %","Темнее на 75 %")) { value ->
                    style(ids) { put("dim",(value-2)*64); put("fg",if (value<2) Color.BLACK else Color.WHITE) }
                }
                5 -> palette { color -> style(ids) { put("fg",color) } }
                6 -> prompt("Иконка или эмодзи",current.optString("icon")) { icon -> style(ids) { put("icon",icon) } }
                7 -> choice("Предпросмотр",listOf("Начало","Только название","Чек-лист","Прогресс","Фрагмент текста")) { mode ->
                    if (mode==4) prompt("Текст на карточке",card.preview) { text -> style(ids) { put("excerpt",text); put("preview",mode) } }
                    else style(ids) { put("preview",mode) }
                }
                8 -> choice("Высота",listOf("2","4","6","9","15","25")) { n -> style(ids) { put("lines",listOf(2,4,6,9,15,25)[n]) } }
                9 -> style(ids) { put("hide",!optBoolean("hide")) }
                11 -> choice("Масштаб",listOf("100 %","125 %","150 %","200 %")) { z ->
                    choice("Положение",listOf("Слева сверху","Сверху","Справа сверху","Слева","В центре","Справа","Слева снизу","Снизу","Справа снизу")) { p ->
                        style(ids) { put("zoom",listOf(100,125,150,200)[z]); put("x",p%3*50); put("y",p/3*50) }
                    }
                }
                10 -> applyAction("Оформление сброшено") { patch(ids) { ContentValues().apply { put("style",""); put("color",0) } } }
            }
        }
    }
    private fun backgroundPhoto(box: LinearLayout,key: String,s: org.json.JSONObject,base: GradientDrawable,id: String) {
        val token = Any()
        box.tag = token
        Photos.load(this,key,500) { image ->
            if (box.tag !== token || image==null) return@load
            val photo = Cover(image,s.optInt("zoom",100),s.optInt("x",50),s.optInt("y",50))
            val dim = s.optInt("dim",120)
            val tone = if (dim<0) 255 else 0
            val veil = android.graphics.drawable.ColorDrawable(Color.argb(kotlin.math.abs(dim),tone,tone,tone))
            val border = panel(Color.TRANSPARENT,18)
            if (id in selected) border.setStroke(dp(3),pine)
            box.background = android.graphics.drawable.LayerDrawable(arrayOf(base,photo,veil,border))
            box.outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(v: View,o: android.graphics.Outline) = o.setRoundRect(0,0,v.width,v.height,dp(18).toFloat())
            }
            box.clipToOutline = true
        }
    }
    private fun backupMenu() {
        choice("Перенос данных",listOf("Сохранить резервную копию","Восстановить из копии","Экспортировать все заметки в TXT","Импортировать TXT или Markdown")) { i ->
            val output = i==0 || i==2
            val intent = Intent(if (output) Intent.ACTION_CREATE_DOCUMENT else Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
            intent.type = if (i==3) "*/*" else "application/zip"
            if (output) intent.putExtra(Intent.EXTRA_TITLE,if (i==0) "LocalNotes-backup.zip" else "LocalNotes-text.zip")
            startActivityForResult(intent,30+i)
        }
    }
    @Deprecated("Android result") override fun onActivityResult(code: Int,result: Int,data: Intent?) {
        super.onActivityResult(code,result,data)
        val uri = data?.data ?: return
        if (result != RESULT_OK) return
        when (code) {
            21 -> {
                val ids = photoTargets
                work({ copyPhoto(uri) }) { key -> style(ids) { put("photo",key); put("fg",Color.WHITE); put("dim",130) } }
            }
            30,32 -> work({ Backup.export(this,store,uri,code==32) }) { notice("Файл сохранён") }
            31 -> confirm("Восстановить копию?","Текущая база и настройки будут заменены данными из файла.","Восстановить") {
                mutate("Копия восстановлена",{ Backup.restore(this@Home,this,uri) }) { navigate(""); recreate() }
            }
            33 -> {
                val dest = folder
                applyAction("Текст импортирован") {
                    val text = readTextFile(uri)
                    create(Note(uid(),text.lineSequence().firstOrNull().orEmpty().take(60),text,0),dest)
                }
            }
        }
    }
}
