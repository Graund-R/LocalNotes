package ru.graund.localnotes

import android.content.Context
import android.view.*
import android.widget.EditText
import android.widget.OverScroller
import kotlin.math.abs

internal class Writing(context: Context) : EditText(context) {
    var tapped: (Int) -> Boolean = { false }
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
            tapped(getOffsetForPosition(event.x,event.y))
        }
        return handled
    }
    override fun computeScroll() {
        super.computeScroll()
        if (inertia.computeScrollOffset()) { scrollTo(0,inertia.currY); postInvalidateOnAnimation() }
    }
}
