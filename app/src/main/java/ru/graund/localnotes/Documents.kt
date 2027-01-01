package ru.graund.localnotes

import android.content.Context
import android.graphics.*
import android.graphics.drawable.BitmapDrawable
import android.text.*
import android.text.style.*
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

internal const val OBJECT = "\uFFFC"
internal class Tag(val info: JSONObject) : ReplacementSpan() {
    val hitArea = RectF()
    val imageBounds = RectF()
    var image: Bitmap? = null
    var width = 0
    val kind get() = info.getString("k")
    val name get() = info.optString("name")
    private fun title() = when (kind) {
        "photo" -> "▧  $name"
        "end" -> ""
        else -> (if (info.optBoolean("open")) "▾  " else "▸  ") + name + "    ⋮"
    }
    private fun crop(image: Bitmap): Rect {
        val aspect = info.optDouble("aspect",0.0)
        if (aspect <= 0) return Rect(0,0,image.width,image.height)
        val width = minOf(image.width,(image.height*aspect).toInt()).coerceAtLeast(1)
        val height = minOf(image.height,(image.width/aspect).toInt()).coerceAtLeast(1)
        val left = (image.width-width)*info.optInt("anchor",50)/100
        val top = (image.height-height)*info.optInt("anchor",50)/100
        return Rect(left,top,left+width,top+height)
    }
    private fun height() = image?.let { val source = crop(it); width * source.height() / source.width() } ?: 0
    override fun getSize(p: Paint, text: CharSequence, start: Int, end: Int, fm: Paint.FontMetricsInt?): Int {
        val h = height()
        if (fm != null && h > 0) { fm.ascent -= h; fm.top = fm.ascent }
        return maxOf(width,p.measureText(title()).toInt()+3)
    }
    override fun draw(c: Canvas,text: CharSequence,start: Int,end: Int,x: Float,top: Int,y: Int,bottom: Int,p: Paint) {
        val h = height()
        val base = y + p.ascent()
        hitArea.set(x,base-h,x+getSize(p,text,start,end,null),y+p.descent())
        image?.let {
            imageBounds.set(x,base-h,x+width,base)
            c.drawBitmap(it,crop(it),imageBounds,p)
        }
        val bold = p.isFakeBoldText
        p.isFakeBoldText = true
        c.drawText(title(),x,y.toFloat(),p)
        p.isFakeBoldText = bold
    }
}
internal fun JSONArray.objects() = (0 until length()).map { getJSONObject(it) }
internal fun String.json() = if (isEmpty()) JSONObject() else JSONObject(this)
internal fun String.marks() = if (isEmpty()) emptyList() else JSONArray(this).objects()

internal object Documents {
    fun encode(text: Spanned): String {
        val array = JSONArray()
        for (span in text.getSpans(0,text.length,Any::class.java)) {
            val a = text.getSpanStart(span)
            val b = text.getSpanEnd(span)
            if (a < 0 || b <= a) continue
            val obj = when (span) {
                is Tag -> JSONObject(span.info.toString())
                is StyleSpan -> JSONObject().put("k","face").put("v",span.style)
                is UnderlineSpan -> JSONObject().put("k","under")
                is StrikethroughSpan -> JSONObject().put("k","strike")
                is ForegroundColorSpan -> JSONObject().put("k","ink").put("v",span.foregroundColor)
                is BackgroundColorSpan -> JSONObject().put("k","fill").put("v",span.backgroundColor)
                is RelativeSizeSpan -> JSONObject().put("k","size").put("v",span.sizeChange.toDouble())
                is URLSpan -> JSONObject().put("k","link").put("v",span.url)
                is AlignmentSpan.Standard -> JSONObject().put("k","align").put("v",span.alignment.name)
                else -> continue
            }
            array.put(obj.put("a",a).put("b",b))
        }
        return if (array.length()==0) "" else array.toString()
    }
    fun decode(body: String, marks: String): SpannableStringBuilder {
        val out = SpannableStringBuilder(body)
        val entries=marks.marks()
        // 0.2.0 could leave the closed span over the entire expanded range.
        val starts=entries.filter { it.optString("k")=="block" && it.optBoolean("open") }
            .map { it.getInt("a") to it.optString("id") }.toSet()
        for (obj in entries) {
            val from=obj.getInt("a")
            val to=obj.getInt("b")
            if (obj.optString("k")=="block" && !obj.optBoolean("open") && to>from+1 &&
                (from to obj.optString("id")) in starts) continue
            val span = when (obj.getString("k")) {
                "face" -> StyleSpan(obj.getInt("v"))
                "under" -> UnderlineSpan()
                "strike" -> StrikethroughSpan()
                "ink" -> ForegroundColorSpan(obj.getInt("v"))
                "fill" -> BackgroundColorSpan(obj.getInt("v"))
                "size" -> RelativeSizeSpan(obj.getDouble("v").toFloat())
                "link" -> URLSpan(obj.getString("v"))
                "align" -> AlignmentSpan.Standard(Layout.Alignment.valueOf(obj.getString("v")))
                else -> Tag(obj)
            }
            out.setSpan(span,obj.getInt("a"),obj.getInt("b"),Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        return out
    }
    fun plain(note: Note): String {
        if (note.marks.isEmpty()) return note.body
        val out = StringBuilder(note.body)
        for (obj in note.marks.marks().sortedByDescending { it.getInt("a") }) {
            val content = when (obj.getString("k")) {
                "photo" -> obj.optString("name")
                "block" -> obj.optString("name") + "\n" + plain(Note("","",obj.optString("body"),0,obj.optString("marks")))
                "end" -> ""
                else -> continue
            }
            out.replace(obj.getInt("a"),obj.getInt("b"),content)
        }
        return out.toString()
    }
    fun elements(note: Note) = buildList {
        if (note.marks.contains("\"block\"")) add("block")
        if (note.marks.contains("\"photo\"")) add("photo")
        if (note.body.contains('☐') || note.body.contains('☑')) add("check")
    }.joinToString(",")
    // A card shows only the first 350 characters. Transfer ink spans before
    // replacing embedded object markers, so formatting follows the visible text.
    fun styledPreview(body: String, marks: String): CharSequence {
        val out=SpannableStringBuilder(body.take(350))
        val entries=marks.marks()
        for (obj in entries.filter { it.optString("k") in listOf("ink","strike") }) {
            val a=obj.optInt("a").coerceIn(0,out.length)
            val b=obj.optInt("b").coerceIn(0,out.length)
            val span=if (obj.optString("k")=="ink") ForegroundColorSpan(obj.getInt("v")) else StrikethroughSpan()
            if (a<b) out.setSpan(span,a,b,Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        for (obj in entries.sortedByDescending { it.optInt("a") }) {
            val pos=obj.optInt("a")
            if (pos !in out.indices || out[pos]!='\uFFFC') continue
            val label=when (obj.optString("k")) {
                "block" -> "▸ "+obj.optString("name")
                "photo" -> "▧ "+obj.optString("name")
                "end" -> ""
                else -> continue
            }
            out.replace(pos,pos+1,label)
        }
        return SpannableString(out.subSequence(0,minOf(out.length,350)))
    }
    fun checkLines(text: CharSequence): CharSequence {
        val out=SpannableStringBuilder()
        var start=0
        while (start<text.length) {
            val end=text.indexOf('\n',start).let { if (it<0) text.length else it }
            val line=text.subSequence(start,end)
            if (line.trimStart().let { it.startsWith("☐") || it.startsWith("☑") }) {
                if (out.isNotEmpty()) out.append('\n')
                out.append(text,start,end)
            }
            start=end+1
        }
        return out
    }
    fun preview(note: Note): String {
        if (note.marks.isEmpty()) return note.body.take(350)
        val out = StringBuilder(note.body.take(350))
        for (obj in note.marks.marks().sortedByDescending { it.getInt("a") }) {
            val pos = obj.getInt("a")
            if (pos >= 350) continue
            val label = when (obj.getString("k")) {
                "block" -> "▸ " + obj.optString("name")
                "photo" -> "▧ " + obj.optString("name")
                "end" -> ""
                else -> continue
            }
            out.replace(pos,pos+1,label)
        }
        return out.take(350).toString()
    }
}

internal fun Context.photoFile(key: String): File {
    require(key.matches(Regex("[a-f0-9-]{36}")))
    return File(File(filesDir,"photos").apply { mkdirs() },key)
}
internal fun Context.bitmap(key: String, maxSide: Int): Bitmap? {
    if (key.isEmpty()) return null
    val path = photoFile(key).absolutePath
    val opt = BitmapFactory.Options().apply { inJustDecodeBounds = true; inSampleSize = 1 }
    BitmapFactory.decodeFile(path,opt)
    if (opt.outWidth <= 0 || opt.outHeight <= 0) return null
    opt.inSampleSize = 1
    while (maxOf(opt.outWidth,opt.outHeight)/opt.inSampleSize > maxSide*2) opt.inSampleSize *= 2
    opt.inJustDecodeBounds = false
    val raw = BitmapFactory.decodeFile(path,opt) ?: return null
    val exif = runCatching { androidx.exifinterface.media.ExifInterface(path) }.getOrNull() ?: return raw
    if (exif.rotationDegrees == 0 && !exif.isFlipped) return raw
    val matrix = Matrix().apply {
        if (exif.isFlipped) postScale(-1f,1f)
        postRotate(exif.rotationDegrees.toFloat())
    }
    return Bitmap.createBitmap(raw,0,0,raw.width,raw.height,matrix,true)
}
internal fun Context.copyPhoto(uri: android.net.Uri): String {
    val key = uid()
    val file = photoFile(key)
    try {
        requireNotNull(contentResolver.openInputStream(uri)).use { input -> file.outputStream().use { input.copyTo(it) } }
        require(bitmap(key,120) != null) { "Не удалось открыть изображение" }
        return key
    } catch (e: Exception) { file.delete(); throw e }
}

internal class Cover(private val image: Bitmap, private val zoom: Int, private val x: Int, private val y: Int) : android.graphics.drawable.Drawable() {
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    override fun draw(canvas: Canvas) {
        val scale = maxOf(bounds.width().toFloat()/image.width,bounds.height().toFloat()/image.height)*zoom/100f
        val width = image.width*scale
        val height = image.height*scale
        val left = bounds.left+(bounds.width()-width)*x/100f
        val top = bounds.top+(bounds.height()-height)*y/100f
        canvas.save()
        canvas.clipRect(bounds)
        canvas.drawBitmap(image,null,RectF(left,top,left+width,top+height),paint)
        canvas.restore()
    }
    override fun setAlpha(alpha: Int) { paint.alpha=alpha }
    override fun setColorFilter(filter: ColorFilter?) { paint.colorFilter=filter }
    @Deprecated("Android") override fun getOpacity() = PixelFormat.TRANSLUCENT
}
