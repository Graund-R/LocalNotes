package ru.graund.localnotes

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.widget.*

internal val paper = Color.rgb(250,248,243)
internal val ink = Color.rgb(35,47,39)
internal val muted = Color.rgb(82,96,84)
internal val pine = Color.rgb(48,85,66)
internal val tints = listOf("#E7EDDE","#F3E2C7","#E4EBF3","#F1DFE3","#E6E0F0","#F1EEE5").map(Color::parseColor)
internal val tintNames = listOf("Шалфей", "Песок", "Небо", "Роза", "Сирень", "Бумага")
internal fun Context.dp(n: Int) = (resources.displayMetrics.density*n + 0.5f).toInt()
internal fun Context.panel(color: Int, radius: Int) = GradientDrawable().apply {
    setColor(color); cornerRadius = dp(radius).toFloat()
}
internal fun Context.label(value: String, sp: Int, color: Int = ink) = TextView(this).apply {
    text = value; textSize = sp.toFloat(); setTextColor(color); includeFontPadding = false
}
internal fun TextView.serif() { typeface = Typeface.create("serif", Typeface.NORMAL) }
internal fun Context.action(value: String, hint: String = value, click: () -> Unit) = Button(this).apply {
    text = value; contentDescription = hint; isAllCaps = false; textSize = 15f; setTextColor(pine)
    minWidth = 0; minimumWidth = 0; minHeight = dp(48); minimumHeight = dp(48)
    setPadding(dp(13),0,dp(13),0)
    val attr = android.util.TypedValue()
    theme.resolveAttribute(android.R.attr.selectableItemBackground,attr,true)
    setBackgroundResource(attr.resourceId); setOnClickListener { click() }
}
internal fun Context.column() = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
internal fun Context.row() = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
internal fun EditText.changed(run: () -> Unit) = addTextChangedListener(object : TextWatcher {
    override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
    override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = run()
    override fun afterTextChanged(s: Editable?) {}
})
internal fun LinearLayout.fill(view: android.view.View) = addView(view, LinearLayout.LayoutParams(0,-2,1f))
