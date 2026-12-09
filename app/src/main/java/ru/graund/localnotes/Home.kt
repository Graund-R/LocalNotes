package ru.graund.localnotes

import android.app.Activity
import android.content.Intent
import android.graphics.Typeface
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.*
import java.text.DateFormat
import java.util.Date

class Home : Activity() {
    private val prefs by lazy { getSharedPreferences("desk", MODE_PRIVATE) }
    private val db by lazy { Notes.get(this) }
    private val timer = Handler(Looper.getMainLooper())
    private val searchLater = Runnable { refresh() }
    @Volatile private var generation = 0
    private var grid = true
    private var cards = emptyList<Card>()
    private lateinit var query: EditText
    private lateinit var empty: TextView
    private lateinit var switch: Button
    private lateinit var list: ListView
    private val tiles = Tiles()

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        grid = prefs.getBoolean("grid", true)
        val root = FrameLayout(this).apply { setBackgroundColor(paper) }
        val stack = column().apply { setPadding(dp(18),dp(14),dp(18),0); isFocusableInTouchMode = true }
        val heading = row()
        heading.fill(label("Заметки", 37).apply { serif() })
        switch = action("", "Изменить вид заметок") {
            grid = !grid
            prefs.edit().putBoolean("grid", grid).apply()
            updateSwitch()
            tiles.notifyDataSetChanged()
        }
        updateSwitch()
        heading.addView(switch)
        stack.addView(heading)
        query = EditText(this).apply {
            isSingleLine = true; hint = "Поиск по заметкам"; textSize = 16f
            setTextColor(ink); setHintTextColor(muted); background = panel(0xFFEDEEE7.toInt(), 16)
            setPadding(dp(16),0,dp(16),0); imeOptions = EditorInfo.IME_ACTION_SEARCH
            setText(state?.getString("query").orEmpty())
        }
        stack.addView(query, LinearLayout.LayoutParams(-1, dp(48)).apply { topMargin = dp(15); bottomMargin = dp(12) })
        empty = label("",18,muted).apply { gravity = Gravity.CENTER; setPadding(dp(18),dp(52),dp(18),dp(24)) }
        stack.addView(empty)
        list = ListView(this).apply {
            divider = null; adapter = tiles; isVerticalScrollBarEnabled = false
            setPadding(0,0,0,dp(88)); clipToPadding = false
        }
        stack.addView(list,-1,-1)
        root.addView(stack)
        val add = action("＋   Заметка", "Создать заметку") { open(null) }.apply {
            setTextColor(paper); background = panel(pine, 20); elevation = dp(3).toFloat()
            setPadding(dp(24),0,dp(24),0)
        }
        root.addView(add, FrameLayout.LayoutParams(-2,dp(54),Gravity.BOTTOM or Gravity.END).apply {
            marginEnd = dp(22); bottomMargin = dp(22)
        })
        setContentView(root)
        query.changed {
            generation++
            timer.removeCallbacks(searchLater)
            timer.postDelayed(searchLater,180)
        }
        if (state == null && !isTaskRoot) return
        if (state == null) prefs.getString("open", null)?.let { open(it) }
    }
    private fun updateSwitch() { switch.text = if (grid) "Список" else "Плитки" }
    private fun open(id: String?) {
        startActivity(Intent(this,Editor::class.java).putExtra("id",id))
    }
    override fun onResume() { super.onResume(); refresh() }
    override fun onDestroy() { generation++; timer.removeCallbacks(searchLater); super.onDestroy() }
    override fun onSaveInstanceState(out: Bundle) { super.onSaveInstanceState(out); out.putString("query",query.text.toString()) }
    private fun refresh() {
        val token = ++generation
        val term = query.text.toString().trim()
        Notes.io.execute {
            val result = runCatching { db.cards(term) { generation != token } }
            runOnUiThread {
                if (token != generation || isDestroyed) return@runOnUiThread
                result.onFailure { Toast.makeText(this,"Не удалось прочитать заметки",Toast.LENGTH_LONG).show() }
                cards = result.getOrElse { cards }
                empty.text = when {
                    result.isFailure -> "Ошибка чтения заметок"
                    term.isEmpty() -> "Здесь появятся ваши заметки"
                    else -> "Совпадений нет"
                }
                empty.visibility = if (cards.isEmpty()) View.VISIBLE else View.GONE
                tiles.notifyDataSetChanged()
            }
        }
    }

    private inner class Tiles : BaseAdapter() {
        private fun columns() = if (grid) 2 else 1
        override fun getCount() = (cards.size + columns() - 1) / columns()
        override fun getItem(position: Int) = cards[position * columns()]
        override fun getItemId(position: Int) = position.toLong()
        override fun getView(position: Int, convert: View?, parent: ViewGroup): View {
            val line = (convert as? LinearLayout ?: row()).apply { removeAllViews(); gravity = Gravity.TOP }
            for (column in 0 until columns()) {
                val card = cards.getOrNull(position * columns() + column)
                val cell = if (card == null) View(this@Home) else tile(card)
                line.addView(cell, LinearLayout.LayoutParams(0,-2,1f).apply {
                    if (column == 1) marginStart = dp(10)
                    bottomMargin = dp(10)
                })
            }
            return line
        }
    }
    private fun tile(card: Card) = column().apply {
        background = panel(tints.getOrElse(card.color) { tints.first() },18)
        setPadding(dp(17),dp(17),dp(17),dp(15))
        addView(label(card.title.ifBlank { "Без названия" },22).apply {
            serif(); maxLines = 2; ellipsize = TextUtils.TruncateAt.END
        })
        if (card.preview.isNotBlank()) addView(label(card.preview.trim(),15).apply {
            maxLines = if (grid) 5 else 3; ellipsize = TextUtils.TruncateAt.END
            setPadding(0,dp(9),0,0)
        })
        addView(label(DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date(card.changed)),12,muted).apply {
            setPadding(0,dp(18),0,0)
        })
        isFocusable = true; setOnClickListener { open(card.id) }
    }
}
