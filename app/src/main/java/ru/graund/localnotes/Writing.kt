package ru.graund.localnotes

import android.content.Context
import android.view.*
import android.widget.EditText
import android.widget.OverScroller
import kotlin.math.abs

internal class Writing(context: Context) : EditText(context) {
    var tapped: (Int,Float,Float) -> Boolean = { _,_,_ -> false }
    var selectionMoved: (() -> Unit)? = null
    // Handle Enter at the keyboard boundary so paste, undo and block expansion stay literal.
    private val itemPrefix=Regex("""([ \t]*)([☐☑•]|[0-9]{1,9}\.)([ \t]+)""")
    private fun continueList(): Boolean {
        val cursor=selectionStart
        if (cursor<=0 || cursor!=selectionEnd) return false
        val line=text.lastIndexOf('\n',cursor-1)+1
        val match=itemPrefix.matchAt(text,line) ?: return false
        val after=match.range.last+1
        if (cursor<after) return false
        val (indent,marker,space)=match.destructured
        val next=when (marker) {
            "☐","☑" -> "☐"
            "•" -> "•"
            else -> (marker.dropLast(1).toInt()+1).toString()+"."
        }
        beginBatchEdit()
        try {
            android.view.inputmethod.BaseInputConnection.removeComposingSpans(text)
            if (cursor==after && (cursor==length() || text[cursor]=='\n')) {
                text.delete(line,cursor)
                setSelection(line)
            } else {
                val prefix="\n"+indent+next+space
                text.insert(cursor,prefix)
                setSelection(cursor+prefix.length)
            }
        } finally { endBatchEdit() }
        return true
    }
    /** Convert each selected paragraph, excluding the next paragraph when end lands at its start.
     * Edit only prefixes, from bottom to top, preserving all body spans and embedded objects.
     */
    private data class RichState(val body: String,val marks: String,val a: Int,val b: Int)
    private data class ListChange(val before: RichState,val after: RichState)
    private val listChanges=ArrayList<ListChange>()
    // Index separates applied changes from redo changes, including repeated identical states.
    private var listCursor=0
    private var listFloor: RichState?=null
    private var richMutation=false
    private fun discardListRedo() {
        while(listChanges.size>listCursor) listChanges.removeAt(listChanges.lastIndex)
    }
    init {
        addTextChangedListener(object: android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?,start: Int,count: Int,after: Int) {}
            override fun onTextChanged(s: CharSequence?,start: Int,before: Int,count: Int) {
                if(!richMutation && (before>0 || count>0)) discardListRedo()
            }
            override fun afterTextChanged(s: android.text.Editable?) {}
        })
    }
    private fun richState()=RichState(text.toString(),Documents.encode(text),selectionStart,selectionEnd)
    var listRestored: (() -> Unit)?=null
    private fun RichState.sameContent() = body==text.toString() && marks.marks().map { it.toString() }.sorted()==Documents.encode(text).marks().map { it.toString() }.sorted()
    private fun restoreRich(state: RichState) {
        val decoded=Documents.decode(state.body,state.marks)
        if (text.toString()!=state.body) {
            // Some Android implementations do not coalesce separated edits into one undo operation.
            // Replace from the checked snapshot instead of accepting a partially reverted document.
            setText(decoded)
        } else {
            // Native undo records character strings, not rich spans. Restore exactly the saved spans
            // without a second text mutation so the native undo/redo stack remains intact.
            for(span in text.getSpans(0,length(),Any::class.java)) {
                if (span is android.text.style.CharacterStyle || span is android.text.style.AlignmentSpan) text.removeSpan(span)
            }
            for(span in decoded.getSpans(0,decoded.length,Any::class.java))
                text.setSpan(span,decoded.getSpanStart(span),decoded.getSpanEnd(span),decoded.getSpanFlags(span))
        }
        setSelection(state.a.coerceIn(0,length()),state.b.coerceIn(0,length()))
        selectedPhoto=null
        listRestored?.invoke()
    }
    fun listSelection(kind: String,subitem: Boolean=false) {
        val from=minOf(selectionStart,selectionEnd).coerceIn(0,length())
        val to=maxOf(selectionStart,selectionEnd).coerceIn(from,length())
        val first=text.lastIndexOf('\n',from-1)+1
        val lastChar=if (to>from) to-1 else to
        val last=text.indexOf('\n',lastChar).let { if (it<0) length() else it }
        val starts=mutableListOf(first)
        for (i in first until last) if (text[i]=='\n') starts.add(i+1)
        data class Edit(val a: Int,val b: Int,val value: String)
        fun numberAt(line:Int): Int? {
            if(line<0 || line>=length()) return null
            return itemPrefix.matchAt(text,line)?.groupValues?.get(2)?.takeIf { it.endsWith(".") }?.dropLast(1)?.toIntOrNull()
        }
        val edits=starts.mapIndexedNotNull { n,line ->
            val stop=text.indexOf('\n',line).let { if (it<0) length() else it }
            val value=text.subSequence(line,stop).toString()
            var old=itemPrefix.matchAt(value,0) ?: Regex("""([ \t]*)([☐☑•]|[0-9]{1,9}\.)([ \t]*)$""").matchEntire(value)
            // A lone numeric prefix might be a year or literal number. Only consume it as
            // a list marker when an adjacent numbered paragraph proves a sequence.
            val numeric=old?.groupValues?.get(2)?.takeIf { it.endsWith(".") }?.dropLast(1)?.toIntOrNull()
            if(numeric!=null) {
                val previous=if(line>0) text.lastIndexOf('\n',line-2)+1 else -1
                val next=if(stop<length()) stop+1 else -1
                if(numberAt(previous)!=numeric-1 && numberAt(next)!=numeric+1) old=null
            }
            val indent=old?.groupValues?.get(1) ?: value.takeWhile { it==' ' || it=='\t' }
            val prior=old?.groupValues?.get(2)
            val marker=when(kind) {
                "check" -> if (prior=="☑") "☑" else "☐"
                "bullet" -> "•"
                else -> "${n+1}."
            }
            val desired=(if (subitem && indent.length<4) "    " else indent)+marker+(old?.groupValues?.get(3) ?: " ")
            val prefixEnd=old?.range?.last?.plus(1) ?: indent.length
            // Preserve leading indentation for plain lines and existing list spacing.
            if (value.substring(0,prefixEnd)==desired) null else Edit(line,line+prefixEnd,desired)
        }
        if(edits.isEmpty()) return
        val before=richState()
        richMutation=true
        beginBatchEdit()
        try {
            android.view.inputmethod.BaseInputConnection.removeComposingSpans(text)
            for(e in edits.asReversed()) text.replace(e.a,e.b,e.value)
            val delta=edits.sumOf { it.value.length-(it.b-it.a) }
            setSelection(first,(last+delta).coerceIn(first,length()))
        } finally { endBatchEdit();richMutation=false }
        // An edit after undo creates a new history branch; old redo states are no longer reachable.
        discardListRedo()
        listChanges.add(ListChange(before,richState()))
        listCursor=listChanges.size
        // Preserve more than typical native undo depth; bound memory for very long documents.
        // At an evicted boundary, never fall back to a plain native undo that could drop marks.
        while(listChanges.size>1 && (listChanges.size>64 ||
                listChanges.sumOf { it.before.body.length.toLong()+it.before.marks.length+it.after.body.length+it.after.marks.length }>8_000_000L)) {
            listFloor=listChanges.removeAt(0).after
            listCursor--
        }
    }
    override fun onKeyDown(keyCode: Int,event: KeyEvent): Boolean {
        if (keyCode==KeyEvent.KEYCODE_ENTER && event.hasNoModifiers() && continueList()) return true
        return super.onKeyDown(keyCode,event)
    }
    override fun onCreateInputConnection(outAttrs: android.view.inputmethod.EditorInfo): android.view.inputmethod.InputConnection? {
        val base=super.onCreateInputConnection(outAttrs) ?: return null
        return object: android.view.inputmethod.InputConnectionWrapper(base,false) {
            override fun commitText(value: CharSequence?,newCursorPosition: Int): Boolean {
                if (value?.toString()=="\n" && continueList()) return true
                return super.commitText(value,newCursorPosition)
            }
        }
    }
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
        if(id==android.R.id.undo || id==android.R.id.redo) {
            val undo=id==android.R.id.undo
            val change=listChanges.getOrNull(if(undo) listCursor-1 else listCursor)
            val expected=change?.let { if(undo) it.after else it.before }
            if(change!=null && expected?.sameContent()==true) {
                richMutation=true
                try {
                    super.onTextContextMenuItem(id)
                    restoreRich(if(undo) change.before else change.after)
                    listCursor+=if(undo) -1 else 1
                } finally { richMutation=false }
                return true
            }
            if(expected?.body==text.toString()) {
                context.notice("Оформление изменилось после списка. Отмена списка могла бы удалить новые изменения.")
                return true
            }
            if(undo && listCursor==0 && listFloor!=null) {
                context.notice("Достигнута граница безопасной истории списков.")
                return true
            }
        }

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
        if(id==android.R.id.undo || id==android.R.id.redo) {
            richMutation=true
            try { return super.onTextContextMenuItem(id) } finally { richMutation=false }
        }
        return super.onTextContextMenuItem(id)
    }
    private val inertia = OverScroller(context)
    var photoChanged: () -> Unit = {}
    var photoOptions: (Tag) -> Unit = {}
    private var selectedPhoto: Tag? = null
    private val pen = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
    private var cornerX = 0
    private var cornerY = 0
    private var original = 0
    private var aspect = 1f
    fun selectPhoto(tag: Tag) {
        if (selectedPhoto===tag || tag.image==null) {
            selectedPhoto=null
            photoOptions(tag)
        } else selectedPhoto=tag
        invalidate()
    }
    override fun onDraw(canvas: android.graphics.Canvas) {
        super.onDraw(canvas)
        val lines=layout ?: return
        canvas.save()
        canvas.translate(totalPaddingLeft.toFloat(),totalPaddingTop.toFloat())
        pen.style=android.graphics.Paint.Style.STROKE
        pen.strokeWidth=context.dp(2).toFloat()
        pen.strokeCap=android.graphics.Paint.Cap.ROUND
        pen.color=currentTextColor
        pen.alpha=115
        val open=mutableMapOf<String,Pair<Float,Float>>()
        for (tag in text.getSpans(0,length(),Tag::class.java).sortedBy { text.getSpanStart(it) }) {
            val id=tag.info.optString("id")
            if (tag.kind=="block" && tag.info.optBoolean("open")) {
                val line=lines.getLineForOffset(text.getSpanStart(tag))
                open[id]=-context.dp((15-4*open.size).coerceAtLeast(3)).toFloat() to lines.getLineTop(line).toFloat()
            } else if (tag.kind=="end") {
                val (x,y)=open.remove(id) ?: continue
                canvas.drawLine(x,y,x,lines.getLineTop(lines.getLineForOffset(text.getSpanStart(tag))).toFloat(),pen)
            }
        }
        selectedPhoto?.let { tag ->
            if (text.getSpanStart(tag)<0) selectedPhoto=null
            else {
                val r=tag.imageBounds
                pen.color=0xff2684ea.toInt()
                canvas.drawRect(r,pen)
                pen.style=android.graphics.Paint.Style.FILL
                for (x in listOf(r.left,r.right)) for (y in listOf(r.top,r.bottom)) {
                    pen.color=android.graphics.Color.WHITE
                    canvas.drawCircle(x,y,context.dp(8).toFloat(),pen)
                    pen.color=0xff2684ea.toInt()
                    canvas.drawCircle(x,y,context.dp(6).toFloat(),pen)
                }
            }
        }
        canvas.restore()
    }
    private fun resize(event: MotionEvent): Boolean {
        val tag=selectedPhoto ?: return false
        val pos=text.getSpanStart(tag)
        if (pos<0) { selectedPhoto=null; cornerX=0; return false }
        val r=tag.imageBounds
        val x=event.x+scrollX-totalPaddingLeft
        val y=event.y+scrollY-totalPaddingTop
        if (event.actionMasked==MotionEvent.ACTION_DOWN) {
            val radius=context.dp(20)
            cornerX=if (x<r.centerX()) -1 else 1
            cornerY=if (y<r.centerY()) -1 else 1
            if (minOf(abs(x-r.left),abs(x-r.right))>radius || minOf(abs(y-r.top),abs(y-r.bottom))>radius) {
                cornerX=0
                if (!tag.hitArea.contains(x,y)) { selectedPhoto=null; invalidate() }
                return false
            }
            parent.requestDisallowInterceptTouchEvent(true)
            original=tag.info.optInt("scale",80)
            aspect=r.height()/r.width().coerceAtLeast(1f)
        }
        if (cornerX==0) return false
        val available=(width-paddingLeft-paddingRight).coerceAtLeast(1)
        val delta=((event.x-startX)*cornerX+(event.y-startY)*cornerY*aspect)/(1+aspect*aspect)
        val cancel=event.actionMasked==MotionEvent.ACTION_CANCEL
        val scale=if (cancel) original else (original+delta*100/available+.5f).toInt().coerceIn(15,100)
        if (scale!=tag.info.optInt("scale",80)) {
            tag.info.put("scale",scale)
            tag.width=available*scale/100
            text.removeSpan(tag)
            text.setSpan(tag,pos,pos+1,android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            requestLayout()
            invalidate()
        }
        if (cancel || event.actionMasked==MotionEvent.ACTION_UP) {
            cornerX=0
            parent.requestDisallowInterceptTouchEvent(false)
            if (scale!=original) photoChanged()
        }
        return true
    }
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
        if (resize(event)) return true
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
