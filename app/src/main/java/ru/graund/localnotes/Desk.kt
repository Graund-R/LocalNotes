package ru.graund.localnotes

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.res.Configuration
import android.graphics.Color
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Gravity
import android.view.View
import android.widget.*

internal val Context.settings get() = getSharedPreferences("desk",Context.MODE_PRIVATE)
internal val Context.dark: Boolean get() = when (settings.getInt("theme",0)) {
    1 -> false
    2 -> true
    else -> resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
}
internal val Context.paper get() = Color.parseColor(if (dark) "#151917" else "#FAF8F3")
internal val Context.ink get() = Color.parseColor(if (dark) "#F1F4ED" else "#232F27")
internal val Context.muted get() = Color.parseColor(if (dark) "#B9C6BD" else "#526054")
internal val Context.pine get() = Color.parseColor(if (dark) "#B5DBBD" else "#305542")
internal val Context.surface get() = Color.parseColor(if (dark) "#282E2B" else "#EDEEE7")
internal val Context.tints get() = if (dark) nightColors else dayColors
private val nightColors = listOf("#2D4236","#503C29","#273C50","#50333E","#423752","#373934").map(Color::parseColor)
internal fun contrast(color: Int) = if (Color.luminance(color) > 0.19) Color.BLACK else Color.WHITE

internal fun Context.choice(title: String, items: List<String>, pick: (Int) -> Unit) {
    sheet(title) { dialog ->
        items.forEachIndexed { index, item -> option(item,dialog) { pick(index) } }
    }
}
internal fun Context.confirm(title: String, detail: String, accept: String, run: () -> Unit) {
    AlertDialog.Builder(this).setTitle(title).setMessage(detail).setNegativeButton("Отмена",null)
        .setPositiveButton(accept) { _,_ -> run() }.show()
}
internal fun Context.prompt(title: String, initial: String = "", hintText: String = "", accept: (String) -> Unit) {
    val input = EditText(this).apply { hint = hintText; setText(initial); setSelection(length()) }
    AlertDialog.Builder(this).setTitle(title).setView(input)
        .setNegativeButton("Отмена",null).setPositiveButton("Готово") { _,_ -> accept(input.text.toString()) }.show()
}
internal fun Context.notice(text: String) = Toast.makeText(this,text,Toast.LENGTH_LONG).show()

internal data class Pending(val label: String, val undo: () -> Unit, val expires: Long = SystemClock.elapsedRealtime()+10000)
internal object Changes {
    private val timer = Handler(Looper.getMainLooper())
    private val pending = mutableListOf<Pending>()
    var active: Desk? = null
    fun push(label: String, undo: () -> Unit) {
        val change = Pending(label,undo)
        pending.add(change)
        timer.postDelayed({ pending.remove(change); render() },10000)
        render()
    }
    fun clear() { pending.clear(); render() }
    fun render() {
        pending.removeAll { it.expires <= SystemClock.elapsedRealtime() }
        active?.showChange(pending.lastOrNull())
    }
    fun revert(change: Pending) {
        if (pending.lastOrNull() !== change || change.expires <= SystemClock.elapsedRealtime()) return
        pending.remove(change)
        render()
        change.undo()
    }
}

abstract class Desk : Activity() {
    internal val store by lazy { Notes.get(this) }
    private lateinit var frame: FrameLayout
    private var banner: View? = null
    override fun onCreate(state: Bundle?) {
        setTheme(if (dark) R.style.DarkTheme else R.style.AppTheme)
        super.onCreate(state)
        window.statusBarColor = paper
        window.navigationBarColor = paper
        frame = FrameLayout(this)
        setContentView(frame)
    }
    internal fun content(view: View) { frame.addView(view,0) }
    override fun onResume() { super.onResume(); Changes.active = this; Changes.render() }
    override fun onPause() {
        if (Changes.active === this) Changes.active = null
        super.onPause()
    }
    internal fun showChange(change: Pending?) {
        banner?.let { frame.removeView(it) }
        frame.getChildAt(0)?.let { main ->
            val params = main.layoutParams as FrameLayout.LayoutParams
            params.bottomMargin = if (change == null) 0 else dp(76)
            main.layoutParams = params
        }
        banner = null
        if (change == null) return
        val bar = row().apply {
            setPadding(dp(16),dp(4),dp(4),dp(4))
            background = panel(ink,18); elevation = dp(8).toFloat()
            fill(label(change.label,14,paper).apply { maxLines = 2 })
            addView(action("Отменить") { Changes.revert(change) }.apply { setTextColor(paper) })
        }
        banner = bar
        frame.addView(bar, FrameLayout.LayoutParams(-1,-2,Gravity.BOTTOM).apply {
            setMargins(dp(12),0,dp(12),dp(12))
        })
    }
    internal open fun reload() {}
    internal fun <T> work(task: () -> T, done: (T) -> Unit) {
        Notes.io.execute {
            val result = runCatching(task)
            runOnUiThread {
                result.onFailure { applicationContext.notice(it.message ?: "Не удалось выполнить действие") }
                if (!isDestroyed && !isFinishing) result.onSuccess(done)
            }
        }
    }
    internal fun mutate(label: String, task: Notes.() -> (() -> Unit), after: () -> Unit = { reload() }) {
        val db = store
        Notes.io.execute {
            val result = runCatching { db.task().also { ExternalBackups.changed(applicationContext) } }
            runOnUiThread {
                result.onFailure { applicationContext.notice(it.message ?: "Не удалось изменить заметки") }
                result.onSuccess { undo ->
                    if (label=="Копия восстановлена") Changes.clear()
                    Changes.push(label) {
                        Notes.io.execute {
                            val reverted = runCatching { undo(); ExternalBackups.changed(applicationContext) }
                            runOnUiThread {
                                if (reverted.isFailure) applicationContext.notice("Не удалось отменить изменение")
                                Changes.active?.reload()
                            }
                        }
                    }
                    if (!isDestroyed && !isFinishing) after() else Changes.active?.reload()
                }
            }
        }
    }
}

internal fun Context.palette(pick: (Int) -> Unit) {
    val controls = column().apply { setPadding(dp(24),dp(12),dp(24),0) }
    val swatch = View(this)
    controls.addView(swatch,-1,dp(64))
    val values = intArrayOf(120,72,76)
    fun color() = Color.HSVToColor(floatArrayOf(values[0].toFloat(),values[1]/100f,values[2]/100f))
    swatch.background = panel(color(),16)
    listOf("Оттенок","Насыщенность","Яркость").forEachIndexed { index,name ->
        controls.addView(label(name,15))
        controls.addView(SeekBar(this).apply {
            max = if (index==0) 360 else 100; progress = values[index]
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(view: SeekBar,n: Int,user: Boolean) { values[index]=n; swatch.background=panel(color(),16) }
                override fun onStartTrackingTouch(view: SeekBar) {}
                override fun onStopTrackingTouch(view: SeekBar) {}
            })
        },-1,dp(42))
    }
    AlertDialog.Builder(this).setTitle("Палитра").setView(controls).setNegativeButton("Отмена",null)
        .setPositiveButton("Выбрать") { _,_ -> pick(color()) }.show()
}
internal fun Context.readTextFile(uri: android.net.Uri): String {
    return requireNotNull(contentResolver.openInputStream(uri)).bufferedReader(Charsets.UTF_8).use { reader ->
        val text = StringBuilder()
        val buffer = CharArray(16384)
        while (true) {
            val n = reader.read(buffer)
            if (n<0) break
            require(text.length+n<=8_000_000) { "Файл превышает 8 млн символов" }
            text.append(buffer,0,n)
        }
        text.toString()
    }
}
internal object Photos {
    private val worker = java.util.concurrent.Executors.newFixedThreadPool(2)
    private val main = Handler(Looper.getMainLooper())
    private val cache = object : android.util.LruCache<String,android.graphics.Bitmap>(16*1024*1024) {
        override fun sizeOf(key: String,value: android.graphics.Bitmap) = value.byteCount
    }
    fun load(ctx: Context,key: String,size: Int,done: (android.graphics.Bitmap?) -> Unit) {
        val id = "$key:$size"
        cache.get(id)?.let { done(it); return }
        worker.execute {
            val image = runCatching { ctx.bitmap(key,size) }.getOrNull()
            if (image!=null) cache.put(id,image)
            main.post { done(image) }
        }
    }
}
