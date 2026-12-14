package ru.graund.localnotes

import android.content.Context
import android.view.*
import android.widget.EditText
import android.widget.OverScroller
import kotlin.math.abs

internal class Writing(context: Context) : EditText(context) {
    var tapped: (Int,Float,Float) -> Boolean = { _,_,_ -> false }
    var selectionMoved: (() -> Unit)? = null
    override fun onSelectionChanged(selStart: Int,selEnd: Int) {
        super.onSelectionChanged(selStart,selEnd)
        selectionMoved?.invoke()
    }
    companion object {
        private var internalCopy: Pair<String,String>? = null
    }
    fun hasCopy() = internalCopy!=null
    fun pasteCopy() {
        val (body,marks) = internalCopy ?: return
        val from = minOf(selectionStart,selectionEnd).coerceAtLeast(0)
        val to = maxOf(selectionStart,selectionEnd).coerceAtLeast(from)
        text.replace(from,to,Documents.decode(body,marks))
        setSelection(from+body.length)
    }
    override fun onTextContextMenuItem(id: Int): Boolean {
        if ((id==android.R.id.cut || id==android.R.id.copy) && hasSelection()) {
            val a = minOf(selectionStart,selectionEnd)
            val b = maxOf(selectionStart,selectionEnd)
            if (b-a>100_000 || text.getSpans(a,b,Tag::class.java).isNotEmpty()) {
                val piece = android.text.SpannableStringBuilder(text,a,b)
                internalCopy = piece.toString() to Documents.encode(piece)
                if (id==android.R.id.cut) text.delete(a,b)
                context.notice("Скопировано в LocalNotes. Вставка доступна в меню заметки.")
                return true
            }
        }
        return super.onTextContextMenuItem(id)
    }
    private val inertia = OverScroller(context)
    private var startY = 0f
    private var startX = 0f
    private var moved = false
    private val touch = ViewConfiguration.get(context)
    private val detector = GestureDetector(context,object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(event: MotionEvent) = true
        override fun onFling(first: MotionEvent?,last: MotionEvent,vx: Float,vy: Float): Boolean {
            if (hasSelection() || !moved || abs(vy)<=abs(vx)) return false
            val limit = (layout?.height ?: 0) + totalPaddingTop + totalPaddingBottom - height
            if (limit<=0) return false
            inertia.fling(0,scrollY,0,-vy.toInt(),0,0,0,limit)
            postInvalidateOnAnimation()
            return true
        }
    })
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked==MotionEvent.ACTION_DOWN) {
            inertia.forceFinished(true)
            startY=event.y; startX=event.x; moved=false
        }
        if (abs(startY-event.y)>touch.scaledTouchSlop || abs(startX-event.x)>touch.scaledTouchSlop) moved=true
        val handled = super.onTouchEvent(event)
        detector.onTouchEvent(event)
        if (!moved && event.actionMasked==MotionEvent.ACTION_UP && !hasSelection() &&
            event.eventTime-event.downTime < ViewConfiguration.getLongPressTimeout()) {
            tapped(getOffsetForPosition(event.x,event.y),
                event.x + scrollX - totalPaddingLeft, event.y + scrollY - totalPaddingTop)
        }
        return handled
    }
    override fun computeScroll() {
        super.computeScroll()
        if (inertia.computeScrollOffset()) { scrollTo(0,inertia.currY); postInvalidateOnAnimation() }
    }
}
