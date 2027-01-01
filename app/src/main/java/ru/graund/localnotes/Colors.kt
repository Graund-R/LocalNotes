package ru.graund.localnotes

import android.content.Context
import android.graphics.Color
import android.text.Editable
import android.text.Spanned
import android.text.TextWatcher
import android.text.style.ForegroundColorSpan
import android.view.View
import android.widget.LinearLayout

private val inkColors = listOf(
    "000000","424852","8D969F","C3CBD4","ECEFF1","FFFFFF",
    "A91D35","DE4438","ED8129","D9A408","46813E","008977",
    "08679B","305BD8","673CAF","A33FA6","CD397C","865437",
    "FF9595","FFC178","FFE27C","93E5AA","8ED7FF","D7ADFF"
).map { Color.parseColor("#"+it) }

internal val extraPaper = listOf(
    "FFF9EE","FFFFFF","E2E5E9","CED1D6","34373B","121212",
    "FFE8D9","FFF2BC","DBF3D1","C8F3ED","D2EDFF","F1DFFF",
    "F9B8B8","F3C388","D9DB93","98CCB1","93B7E7","C6A7E0",
    "642C3B","553723","384325","164642","203751","392856"
).map { Color.parseColor("#"+it) }

internal fun LinearLayout.swatches(colors: List<Int>, active: Int? = null, select: (Int) -> Unit) {
    for (group in colors.chunked(6)) {
        val line=context.row()
        for (color in group) {
            val dot=View(context).apply {
                contentDescription="#%06X".format(color and 0xffffff)
                background=context.panel(color,16).apply {
                    if (color==active) setStroke(context.dp(3),context.pine)
                    else setStroke(context.dp(1),0x557A8580)
                }
                setOnClickListener { select(color) }
            }
            line.addView(dot,LinearLayout.LayoutParams(0,context.dp(36),1f).apply {
                val gap=context.dp(4)
                setMargins(gap,gap,gap,gap)
            })
        }
        repeat(6-group.size) { line.fill(View(context)) }
        addView(line,-1,-2)
    }
}
internal fun Context.inkMenu(current: Int?,title: String="Цвет текста", pick: (Int?) -> Unit) {
    val recent=settings.getString("recentInk","").orEmpty().split(",").mapNotNull { it.toIntOrNull() }
    fun choose(color: Int) {
        val saved=(listOf(color)+recent).distinct().take(12)
        settings.edit().putString("recentInk",saved.joinToString(",")).apply()
        pick(color)
    }
    sheet(title) { dialog ->
        option("Автоматический",dialog) { pick(null) }
        if (recent.isNotEmpty()) {
            addView(context.label("Недавние",14,context.muted).apply { setPadding(context.dp(6),0,0,context.dp(4)) })
            swatches(recent,current) { dialog.dismiss(); choose(it) }
            addView(context.label("Палитра",14,context.muted).apply { setPadding(context.dp(6),context.dp(12),0,context.dp(4)) })
        }
        swatches(inkColors,current) { dialog.dismiss(); choose(it) }
        option("Свой цвет",dialog) { palette(::choose) }
    }
}

// Split overlapping runs so recoloring a selection preserves both sides.
internal fun Editable.paintRange(from: Int, to: Int, color: Int?) {
    if (from>=to || from<0 || to>length) return
    var a=from
    var b=to
    fun run(start: Int,end: Int,ink: Int) {
        if (end>start) setSpan(ForegroundColorSpan(ink),start,end,Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
    }
    val spans=getSpans((from-1).coerceAtLeast(0),(to+1).coerceAtMost(length),ForegroundColorSpan::class.java)
    for (span in spans) {
        val left=getSpanStart(span)
        val right=getSpanEnd(span)
        val old=span.foregroundColor
        if (left>to || right<from) continue
        if (old==color) {
            a=minOf(a,left)
            b=maxOf(b,right)
            removeSpan(span)
        } else if (left<to && right>from) {
            removeSpan(span)
            run(left,from,old)
            run(to,right,old)
        }
    }
    if (color!=null) run(a,b,color)
}

internal class TypingColor : TextWatcher {
    var color: Int? = null
    var enabled = false
    var automatic = false
    private var start = 0
    private var count = 0
    override fun beforeTextChanged(s: CharSequence?,start: Int,count: Int,after: Int) {}
    override fun onTextChanged(s: CharSequence?,start: Int,before: Int,count: Int) {
        this.start=start
        this.count=count
    }
    override fun afterTextChanged(text: Editable) {
        if (!enabled || count==0 || (color==null && !automatic)) return
        val stop=start+count
        if (stop>text.length || text.getSpans(start,stop,Tag::class.java).isNotEmpty()) return
        text.paintRange(start,stop,color)
    }
}
