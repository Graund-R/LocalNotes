package ru.graund.localnotes

import android.content.ContentValues
import android.content.ClipData
import android.content.ClipDescription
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
    private lateinit var backupStatus: TextView
    private val backupListener=android.content.SharedPreferences.OnSharedPreferenceChangeListener { _,_ ->
        if (::backupStatus.isInitialized) backupStatus.text=ExternalBackups.status(this)
    }
    private lateinit var title: TextView
    private lateinit var nav: Button
    private lateinit var menu: Button
    private lateinit var add: Button
    private lateinit var moveSelected: Button
    private var heldCard: String? = null
    private lateinit var list: RecyclerView
    private lateinit var layout: StaggeredGridLayoutManager
    private val tiles = Tiles()
    private var local = false
    private var filter = ""
    private var tag = ""
    private var shade = -1
    private var sort = 0
    private var density = 2
    private var dragging = false
    private var changedOrder = false
    private var needsRefresh = false
    private var photoTargets = listOf<String>()
    private val previewCache=android.util.LruCache<String,CharSequence>(96)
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
        moveSelected = action("В папку","Переместить выбранные в папку") {
            val ids = picked.map { it.id }
            if (ids.isNotEmpty()) pickFolder(all,ids) { destination -> applyAction("Перемещено") { move(ids,destination) } }
        }
        heading.addView(moveSelected)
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
        backupStatus=label(ExternalBackups.status(this),12,muted).apply {
            contentDescription="Состояние внешних резервных копий"
            background=panel(surface,10);setPadding(dp(10),dp(6),dp(10),dp(6)); maxLines=4
            setOnClickListener { backupMenu() }
        }
        stack.addView(backupStatus,LinearLayout.LayoutParams(-1,-2).apply { setMargins(dp(5),0,dp(5),dp(5)) })
        layout = StaggeredGridLayoutManager(density,RecyclerView.VERTICAL)
        list = RecyclerView(this).apply {
            layoutManager = layout
            adapter = tiles
            itemAnimator = DefaultItemAnimator().apply {
                supportsChangeAnimations = false
                moveDuration = 165
            }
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
    override fun onStart() {
        super.onStart();ExternalBackups.prefs(this).registerOnSharedPreferenceChangeListener(backupListener)
    }
    override fun onStop() {
        ExternalBackups.prefs(this).unregisterOnSharedPreferenceChangeListener(backupListener);super.onStop()
    }
    override fun onResume() {
        super.onResume()
        backupStatus.text=ExternalBackups.status(this)
        ExternalBackups.resume(this)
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
    private fun addNotes(target: String) {
        val map=all.associateBy { it.id }
        val notes=all.filter { !it.folder && it.state==NORMAL && it.parent!=target && availableParent(it.parent,map) }
        if (notes.isEmpty()) { notice("Нет других заметок для переноса"); return }
        val chosen=linkedSetOf<String>()
        val labels=notes.map { c ->
            c.title.ifBlank { c.preview.take(60).ifBlank { "Без названия" } } +
                (map[c.parent]?.let { "  ·  "+it.title } ?: "")
        }.toTypedArray()
        android.app.AlertDialog.Builder(this).setTitle("Добавить заметки")
            .setMultiChoiceItems(labels,null) { _,i,on -> if (on) chosen.add(notes[i].id) else chosen.remove(notes[i].id) }
            .setNegativeButton("Отмена",null)
            .setPositiveButton("Переместить") { _,_ ->
                if (chosen.isNotEmpty()) applyAction("Добавлено в папку") { move(chosen,target) }
            }.show()
    }
    private fun settingsMenu() {
        val actions = linkedMapOf<String,()->Unit>()
        if (page==NORMAL && folder.isNotEmpty()) actions["Добавить заметки"] = { addNotes(folder) }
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
            choice("Сортировка",listOf("По изменению","По названию","По созданию","Вручную · зажмите и тяните")) {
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
        moveSelected.visibility = if (selected.isNotEmpty() && page==NORMAL) View.VISIBLE else View.GONE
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
            if (dragging) {
                needsRefresh=true
                return@work
            }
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
        override fun getDragDirs(rv: RecyclerView,h: RecyclerView.ViewHolder): Int {
            if (rows.getOrNull(h.bindingAdapterPosition) !is Card || selected.isNotEmpty() || page!=NORMAL) return 0
            return ItemTouchHelper.UP or ItemTouchHelper.DOWN or ItemTouchHelper.LEFT or ItemTouchHelper.RIGHT
        }
        override fun canDropOver(rv: RecyclerView,current: RecyclerView.ViewHolder,target: RecyclerView.ViewHolder): Boolean {
            val first=rows.getOrNull(current.bindingAdapterPosition) as? Card ?: return false
            val last=rows.getOrNull(target.bindingAdapterPosition) as? Card ?: return false
            return first.folder==last.folder && first.pinned==last.pinned
        }
        override fun getMoveThreshold(viewHolder: RecyclerView.ViewHolder) = .28f
        override fun onSelectedChanged(h: RecyclerView.ViewHolder?,actionState: Int) {
            super.onSelectedChanged(h,actionState)
            if (actionState==ItemTouchHelper.ACTION_STATE_DRAG && h!=null) {
                dragging=true
                heldCard=(rows.getOrNull(h.bindingAdapterPosition) as? Card)?.id
                changedOrder=false
                h.itemView.animate().scaleX(1.035f).scaleY(1.035f).setDuration(105).start()
            } else if (actionState==ItemTouchHelper.ACTION_STATE_IDLE && dragging) {
                dragging=false
                if (changedOrder) persistOrder()
                else {
                    heldCard?.let { id -> list.post { if (!isDestroyed && selected.isEmpty() && rows.any { it is Card && it.id==id }) select(id) } }
                    if (needsRefresh) reload()
                }
                heldCard=null
                needsRefresh=false
            }
        }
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
            h.itemView.animate().scaleX(1f).scaleY(1f).setDuration(100).start()
        }
    }
    private fun persistOrder() {
        val previous=sort
        val visible=rows.filterIsInstance<Card>()
        val ranks=visible.mapIndexed { index,card -> card.id to index.toLong() }.toMap()
        sort=3
        settings.edit().putInt("sort",3).apply()
        mutate("Порядок изменён",{
            val undo=patch(ranks.keys) { card -> ContentValues().apply { put("rank",ranks.getValue(card.id)) } }
            val reverse: () -> Unit = {
                undo()
                settings.edit().putInt("sort",previous).apply()
                runOnUiThread { (Changes.active as? Home)?.sort=previous }
            }
            reverse
        }) {
            all=all.map { card -> ranks[card.id]?.let { card.copy(rank=it) } ?: card }
            if (needsRefresh) reload()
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
            box.setOnClickListener(null); box.setOnLongClickListener(null); box.setOnDragListener(null)
            box.isClickable = false; box.isLongClickable = false
            val item = rows[pos]
            box.animate().cancel()
            box.scaleX=1f
            box.scaleY=1f
            (box.layoutParams as LayoutParams).isFullSpan = item !is Card || item.folder
            if (item !is Card) {
                box.setPadding(dp(5),dp(8),0,dp(6))
                val caption=if (item=="Папки") {
                    if (settings.getBoolean("fold_$folder",false)) "▸  Папки" else "▾  Папки"
                } else item.toString()
                box.addView(label(caption,15,muted))
                if (item=="Папки") box.setOnClickListener {
                    val key = "fold_$folder"
                    settings.edit().putBoolean(key,!settings.getBoolean(key,false)).apply(); display()
                }
                if (item=="Фильтры · сбросить") box.setOnClickListener { clearFilters(); display() }
                return
            }
            box.setOnClickListener {
                when {
                    selected.isNotEmpty() -> select(item.id)
                    page==TRASH -> { select(item.id); operations() }
                    item.folder -> navigate(item.id)
                    page==TEMPLATE -> duplicate(item,true)
                    else -> open(item.id)
                }
            }
            if (page!=NORMAL) box.setOnLongClickListener { select(item.id); true }
            else if (selected.isNotEmpty()) box.setOnLongClickListener {
                if (item.id !in selected) select(item.id)
                else {
                    val group = picked.map { it.id }
                    if (group.isNotEmpty()) {
                        val clip=ClipData(ClipDescription("Заметки",arrayOf("application/vnd.localnotes.selection")),ClipData.Item("selection"))
                        box.startDragAndDrop(clip,View.DragShadowBuilder(box),group,0)
                    }
                }
                true
            }
            if (item.folder) {
                bindFolder(box,item)
                bindFolderDrop(box,item)
                return
            }
            val pad = dp(if (density > 2) 10 else 16)
            box.setPadding(0,0,0,0)
            box.clipToOutline=true
            box.outlineProvider=ViewOutlineProvider.BACKGROUND
            val s = item.style.json()
            val bg = s.optInt("bg",tints[item.color])
            val fg = s.optInt("fg",if (s.has("bg")) contrast(bg) else ink)
            val tile = panel(bg,18)
            if (s.has("end")) { tile.orientation = GradientDrawable.Orientation.TL_BR; tile.colors = intArrayOf(bg,s.getInt("end")) }
            if (item.id in selected) tile.setStroke(dp(3),contrast(bg))
            box.background = tile
            val key = s.optString("photo")
            if (key.isNotEmpty()) backgroundPhoto(box,key,s,tile,item.id)
            val band=s.titleBand(bg)
            val titleColor=s.titleInk(band,fg)
            val top = row().apply {
                setBackgroundColor(band)
                setPadding(pad,dp(7),dp(5),dp(7))
            }
            val iconKey=s.optString("titlePhoto")
            if (iconKey.isNotEmpty()) {
                val icon=ImageView(this@Home).apply {
                    contentDescription="Картинка заголовка · ${item.title}"
                    scaleType=ImageView.ScaleType.CENTER_CROP
                    background=panel(band,6); clipToOutline=true
                }
                top.addView(icon,LinearLayout.LayoutParams(dp(32),dp(32)).apply { marginEnd=dp(8) })
                Photos.load(this@Home,iconKey,96) { bitmap -> if (bitmap!=null) icon.setImageBitmap(bitmap) }
            }
            val prefix = s.optString("icon","")
            top.fill(label("",if (density>2) 17 else 21,titleColor).apply {
                text = highlight(listOf(prefix,item.title.ifBlank { "Без названия" }).filter { it.isNotBlank() }.joinToString(" "))
                serif(); maxLines = 3; ellipsize = TextUtils.TruncateAt.END
            })
            top.addView(cardMenu(item,titleColor))
            box.addView(top,-1,-2)
            val content=column().apply { setPadding(pad,0,pad,pad) }
            box.addView(content,-1,-2)
            if (!item.folder) {
                val preview = s.optInt("preview",0)
                if (preview==5) livePreview(content,item,s,fg)
                val lines = item.preview.lines()
                val checks = lines.filter { it.trimStart().startsWith("☐") || it.trimStart().startsWith("☑") }
                val text = when (preview) {
                    1,5 -> ""
                    2 -> checks.joinToString("\n")
                    3 -> "${checks.count { '☑' in it }} / ${checks.size} выполнено"
                    4 -> s.optString("excerpt")
                    else -> item.preview.trim()
                }
                if (text.isNotBlank()) {
                    val previewText=label("",15,fg).apply {
                        this.text = highlight(text); maxLines = s.optInt("lines",if (density==1) 4 else 9)
                        ellipsize = TextUtils.TruncateAt.END; setPadding(0,dp(9),0,0)
                    }
                    content.addView(previewText)
                    if (preview==0 || preview==2) {
                        val cacheKey="${item.id}:${item.changed}"
                        fun displayPreview(styled: CharSequence) {
                            if (content.parent===box && previewText.parent===content) {
                                val value=if (preview==2) Documents.checkLines(styled) else styled.trim()
                                previewText.text=highlight(value)
                            }
                        }
                        val cached=previewCache.get(cacheKey)
                        if (cached!=null) displayPreview(cached)
                        else work({ store.readStyledPreview(item.id) }) { styled ->
                            previewCache.put(cacheKey,styled)
                            displayPreview(styled)
                        }
                    }
                }
                if (checks.isNotEmpty() && preview!=1 && preview!=3 && selected.isEmpty() && page==NORMAL) {
                    val next = checks.indexOfFirst { '☐' in it }
                    content.addView(action(if (next<0) "☑ Все" else "☐ Отметить","Отметить пункт") {
                        choice("Чек-лист",checks) { index -> toggleCheck(item,index) }
                    }.apply { setTextColor(fg); setPadding(0,0,0,0) })
                }
            }
            if (item.tags.isNotEmpty()) content.addView(label(item.tags,13,fg).apply { setPadding(0,dp(9),0,0) })
            if (!s.optBoolean("hide")) content.addView(label(if (item.folder) "Внутри · ${all.count { it.parent == item.id && it.state==NORMAL }}" else DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date(item.changed)),12,fg).apply {
                alpha = 0.72f; setPadding(0,dp(14),0,0)
            })
        }
    }
    private fun bindFolderDrop(box: LinearLayout,folderCard: Card) {
        fun appearance(over: Boolean) {
            box.background=panel(surface,13).apply {
                if (over || folderCard.id in selected) setStroke(dp(if (over) 3 else 2),pine)
            }
        }
        box.setOnDragListener { _,event ->
            @Suppress("UNCHECKED_CAST")
            val group=event.localState as? List<String>
            when (event.action) {
                DragEvent.ACTION_DRAG_STARTED -> event.clipDescription?.hasMimeType("application/vnd.localnotes.selection")==true &&
                    !group.isNullOrEmpty() && folderCard.state==NORMAL &&
                    folderCard.id !in descendants(all,group) && availableParent(folderCard.id,all.associateBy { it.id })
                DragEvent.ACTION_DRAG_ENTERED -> { appearance(true); true }
                DragEvent.ACTION_DRAG_EXITED,DragEvent.ACTION_DRAG_ENDED -> { appearance(false); true }
                DragEvent.ACTION_DRAG_LOCATION -> true
                DragEvent.ACTION_DROP -> {
                    appearance(false)
                    if (group.isNullOrEmpty()) false else {
                        applyAction("Перемещено") { move(group,folderCard.id) }
                        true
                    }
                }
                else -> false
            }
        }
    }
    private fun cardMenu(item: Card,fg: Int): View {
        val active = item.id in selected
        return action(if (active) "✓" else "⋮","Действия · ${item.title}") {
            if (selected.isNotEmpty()) select(item.id)
            else operations(item)
        }.apply {
            textSize=20f
            setTextColor(fg)
            setPadding(0,0,0,0)
            minHeight=dp(36)
            minimumHeight=dp(36)
            minWidth=dp(30)
            minimumWidth=dp(30)
        }
    }
    private fun bindFolder(box: LinearLayout,item: Card) {
        val style=item.style.json()
        box.setPadding(dp(14),dp(5),dp(8),dp(5))
        box.background=panel(surface,13).apply {
            if (item.id in selected) setStroke(dp(2),pine)
        }
        val line=row()
        val icon=style.optString("icon")
        val colors=if (dark) listOf("#91C69A","#E3BB79","#8CB8E4","#E39AAA","#BFA7E5","#C8C0AE")
            else listOf("#538567","#C88D32","#497FAF","#BC6478","#8766AE","#8F8475")
        val tint=style.optInt("bg",Color.parseColor(colors[item.color]))
        if (icon.isBlank()) {
            line.addView(ImageView(this).apply {
                setImageResource(R.drawable.folder)
                setColorFilter(tint)
                contentDescription="Папка"
            },dp(30),dp(30))
        } else line.addView(label(icon,21).apply { maxLines=1 },dp(34),-2)
        line.fill(label(item.title,17).apply {
            maxLines=1
            ellipsize=TextUtils.TruncateAt.END
            setPadding(dp(14),0,dp(8),0)
        })
        val count=all.count { it.parent==item.id && it.state==NORMAL }
        line.addView(label(count.toString(),14,muted).apply { setPadding(dp(8),0,dp(10),0) })
        line.addView(cardMenu(item,ink))
        box.addView(line,-1,dp(46))
    }
    private fun livePreview(box: LinearLayout, card: Card, style: org.json.JSONObject, fg: Int) {
        val spot = column()
        box.addView(spot)
        work({
            val note = requireNotNull(store.read(card.id))
            val marks = note.marks.marks()
            val element = marks.firstOrNull { it.optString("id")==style.optString("source") && it.optString("k")==style.optString("kind") }
            if (element==null) "" to Documents.styledPreview(note.body,note.marks)
            else if (element.optString("k")=="photo") element.optString("file") to element.optString("name")
            else {
                val content = if (element.optBoolean("open")) {
                    val end = marks.firstOrNull { it.optString("k")=="end" && it.optString("id")==element.optString("id") }
                    val start = element.getInt("b").coerceIn(0,note.body.length)
                    val stop = (end?.optInt("a") ?: start).coerceIn(start,note.body.length)
                    val piece=SpannableStringBuilder(Documents.decode(note.body,note.marks),start,stop)
                    Documents.styledPreview(piece.toString(),Documents.encode(piece))
                } else Documents.styledPreview(element.optString("body"),element.optString("marks"))
                "" to SpannableStringBuilder(element.optString("name")+"\n").append(content)
            }
        }) { (key,value) ->
            if (spot.parent!==box) return@work
            if (key.isNotEmpty()) {
                val photo = ImageView(this).apply { adjustViewBounds=true; maxHeight=dp(240); scaleType=ImageView.ScaleType.FIT_CENTER }
                spot.addView(photo,-1,-2)
                Photos.load(this,key,420) { photo.setImageBitmap(it) }
            }
            spot.addView(label("",15,fg).apply { text=highlight(value); maxLines=style.optInt("lines",9); ellipsize=TextUtils.TruncateAt.END })
        }
    }
    private fun highlight(text: CharSequence): CharSequence {
        val term = query.text.toString().trim()
        if (term.isEmpty()) return text
        val out = SpannableString(text)
        val plain=text.toString()
        var i = plain.indexOf(term,ignoreCase=true)
        while (i>=0) {
            out.setSpan(BackgroundColorSpan(0x779E9224),i,i+term.length,Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            i = plain.indexOf(term,i+term.length,true)
        }
        return out
    }
    private fun applyAction(label: String, change: Notes.() -> (() -> Unit)) {
        mutate(label,change) { selected.clear(); reload() }
    }
    private fun operations(direct: Card? = null) {
        val cards = if (direct==null) picked else listOf(direct)
        val ids = cards.map { it.id }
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
            if (page==NORMAL) {
                if (one?.folder==true) actions["Добавить заметки"]={ addNotes(one.id) }
                if (cards.any { it.parent.isNotEmpty() }) actions["Вынуть из папки"]={
                    applyAction("На главном экране") { move(ids,"") }
                }
                actions["В папку"]={
                    pickFolder(all,ids) { destination -> applyAction("Перемещено") { move(ids,destination) } }
                }
            }
            if (cards.all { it.folder }) {
                actions["Цвет папки"] = { palette { color -> style(ids) { put("bg",color) } } }
                actions["Иконка"] = { prompt("Иконка",cards.first().style.json().optString("icon")) { value ->
                    style(ids) { put("icon",value) }
                } }
            } else actions["Фон карточки"] = {
                val example=cards.first()
                backgroundMenu(example.style.json(),tints[example.color],example.title,example.preview.take(240),{ values -> applyBackground(ids,values) },
                    { photoTargets=ids; imagePicker(21) }, { customize(ids,cards.first()) })
            }
            if (cards.none { it.folder }) actions["Картинка заголовка"]={
                val options=if (cards.any { it.style.json().has("titlePhoto") }) listOf("Выбрать картинку","Убрать картинку") else listOf("Выбрать картинку")
                choice("Картинка заголовка",options) { i ->
                    if (i==0) { photoTargets=ids; imagePicker(22) }
                    else style(ids) { remove("titlePhoto") }
                }
            }
            if (cards.none { it.folder }) actions["Цвет заголовка"]={
                titleMenu(cards.first().style.json()) { values -> applyBackground(ids,values) }
            }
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
        if (direct!=null) actions["Выделить"] = { select(direct.id) }
        val common=when {
            page==TRASH -> listOf("Восстановить","Удалить навсегда","Выделить")
            one?.folder==true -> listOf("Добавить заметки","Переименовать","Цвет папки","В папку","Вынуть из папки","Выделить","Удалить")
            else -> listOf("В папку","Вынуть из папки","Фон карточки","Цвет заголовка","Картинка заголовка","Выделить","В архив","Вернуть в заметки","Удалить")
        }
        commands(one?.title?.ifBlank { "Без названия" } ?: "Выбрано · ${ids.size}",actions,common)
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
        val options=linkedMapOf(4 to "Свет и тень",11 to "Масштаб и положение фона",5 to "Цвет текста",6 to "Иконка",
            7 to "Предпросмотр",8 to "Высота в строках",9 to "Дата и счётчик",10 to "Сбросить оформление")
        if (!current.has("photo")) { options.remove(4); options.remove(11) }
        choice("Карточка",options.values.toList()) { which ->
            when (options.keys.elementAt(which)) {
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
    private fun applyBackground(ids: List<String>,values: ContentValues) {
        applyAction("Фон изменён") { patch(ids) { it.backgroundValues(values) } }
    }
    private fun backgroundPhoto(box: LinearLayout,key: String,s: org.json.JSONObject,base: GradientDrawable,id: String) {
        val token = Any()
        box.tag = token
        Photos.load(this,key,500) { image ->
            if (box.tag !== token || image==null) return@load
            val layers=photoLayers(base,image,s)
            if (id in selected) layers.addLayer(panel(Color.TRANSPARENT,18).apply { setStroke(dp(3),pine) })
            box.background=layers
            box.outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(v: View,o: android.graphics.Outline) = o.setRoundRect(0,0,v.width,v.height,dp(18).toFloat())
            }
            box.clipToOutline = true
        }
    }
    private fun backupMenu() {
        sheet("Резервные копии") { dialog ->
            addView(context.label(ExternalBackups.status(context),15,context.ink).apply { setPadding(context.dp(12),0,context.dp(12),context.dp(8)) })
            addView(context.label("ZIP не зашифрован и содержит заметки, настройки и фото. Выберите приватную локальную папку (например Documents/LocalNotes), не папку самого приложения. Файл останется после его удаления. Для автокопий хранятся до 8 последних созданных приложением снимков; ручные копии не удаляются.",13,context.muted).apply { setPadding(context.dp(12),0,context.dp(12),context.dp(6)) })
            option("Выбрать внешнюю папку",dialog) {
                val intent=Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or
                    Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION or Intent.FLAG_GRANT_PREFIX_URI_PERMISSION)
                try { startActivityForResult(intent,34) } catch (_: android.content.ActivityNotFoundException) { notice("На устройстве нет выбора внешней папки") }
            }
            if (ExternalBackups.tree(context)!=null) {
                option("Записать копию сейчас",dialog) {
                    work({ requireNotNull(ExternalBackups.write(this@Home,store,false)) }) { copy ->
                        notice("ZIP записан и проверен: ${copy.document.name} · ${copy.size} Б · ${ExternalBackups.date(copy.time)} · ${copy.location}")
                    }
                }
                if (ExternalBackups.prefs(context).contains("lastUri")) option("Проверить последнюю копию",dialog) {
                    work({ ExternalBackups.verifyLast(this@Home) }) { notice(it) }
                }
                option(if (ExternalBackups.auto(context)) "Выключить автокопии" else "Включить автокопии",dialog) {
                    val enable=!ExternalBackups.auto(this@Home)
                    fun change()=work({ ExternalBackups.enable(this@Home,enable) }) {
                        notice(if (enable) "Автокопии включены; первый снимок поставлен в очередь" else "Автокопии выключены; прежние ZIP сохранены")
                    }
                    if (enable) confirm("Включить внешние автокопии?","Локальный незашифрованный ZIP будет записываться после изменений в выбранную папку. Нужно дождаться проверенного файла перед удалением приложения.","Включить",::change) else change()
                }
                option("Проверить и восстановить из внешней папки",dialog) {
                    work({ ExternalBackups.destination(this@Home).list() }) { files ->
                        if (files.isEmpty()) notice("В этой папке пока нет внешних ZIP LocalNotes")
                        else choice("Внешние копии",files.map { it.name+if(it.size>=0) " · ${it.size} Б" else "" }) { i ->
                            val f=files[i];inspectAndRestore(android.net.Uri.parse(f.uri),f.name)
                        }
                    }
                }
            }
            option("Сохранить резервную копию (выбрать ZIP)",dialog) { pickBackup(30) }
            option("Восстановить из копии",dialog) { pickBackup(31) }
            option("Экспортировать все заметки в TXT",dialog) { pickBackup(32) }
            option("Импортировать TXT или Markdown",dialog) { pickBackup(33) }
        }
    }
    private fun pickBackup(code: Int) {
        val output=code==30 || code==32
        val intent=Intent(if (output) Intent.ACTION_CREATE_DOCUMENT else Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
        intent.type=if (code==33) "*/*" else "application/zip"
        if (output) intent.putExtra(Intent.EXTRA_TITLE,if(code==30) "LocalNotes-backup.zip" else "LocalNotes-text.zip")
        startActivityForResult(intent,code)
    }
    private fun inspectAndRestore(uri: android.net.Uri,name: String) {
        work({ Backup.inspect(this,uri) }) { info ->
            confirm("ZIP проверен: $name","Формат читается; записей: ${info.notes}, фото: ${info.photos}. Восстановление заменит текущую базу и настройки. Ошибка импорта не должна менять текущие записи.","Восстановить") {
                mutate("Копия восстановлена",{ Backup.restore(this@Home,this,uri) }) { navigate(""); recreate() }
            }
        }
    }
    @Deprecated("Android result") override fun onActivityResult(code: Int,result: Int,data: Intent?) {
        super.onActivityResult(code,result,data)
        val uri = data?.data ?: return
        if (result != RESULT_OK) return
        when (code) {
            21 -> {
                val ids = photoTargets
                work({ copyPhoto(uri) }) { key -> applyBackground(ids,photoStyle(key)) }
            }
            22 -> {
                val ids = photoTargets
                work({ copyPhoto(uri) }) { key -> style(ids) { put("titlePhoto",key) } }
            }
            30,32 -> work({ Backup.export(this,store,uri,code==32) }) { notice(if(code==30) "ZIP записан и проверен чтением" else "Файл сохранён") }
            31 -> inspectAndRestore(uri,"выбранная копия")
            34 -> work({ ExternalBackups.choose(this,uri,data?.flags ?: 0) }) {
                backupStatus.text=ExternalBackups.status(this)
                notice("Внешняя папка выбрана. Запишите копию сейчас или отдельно включите автокопии.")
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
