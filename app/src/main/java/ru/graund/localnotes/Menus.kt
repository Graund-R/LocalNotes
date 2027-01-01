package ru.graund.localnotes

import android.app.Dialog
import android.content.Context
import android.content.ContentValues
import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.provider.MediaStore
import android.view.*
import android.widget.*
import org.json.JSONObject

internal fun Context.sheet(title: String, build: LinearLayout.(Dialog) -> Unit) {
    val dialog = Dialog(this)
    dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
    val root = column().apply {
        background = panel(paper,24)
        setPadding(dp(12),dp(10),dp(12),dp(14))
    }
    val header = row()
    header.fill(label(title,21).apply {
        serif()
        maxLines = 1
        ellipsize = android.text.TextUtils.TruncateAt.END
        setPadding(dp(12),0,0,0)
    })
    header.addView(action("×","Закрыть") { dialog.dismiss() }.apply { textSize=23f })
    root.addView(header)
    val content = column()
    content.build(dialog)
    val scroll = object : ScrollView(this) {
        override fun onMeasure(width: Int,height: Int) {
            val limit = (resources.displayMetrics.heightPixels * .58f).toInt()
            super.onMeasure(width,MeasureSpec.makeMeasureSpec(minOf(limit,MeasureSpec.getSize(height)),MeasureSpec.AT_MOST))
        }
    }
    scroll.addView(content)
    root.addView(scroll)
    val container = FrameLayout(this).apply {
        setPadding(dp(8),dp(8),dp(8),dp(10))
        addView(root)
    }
    dialog.setContentView(container)
    dialog.setCanceledOnTouchOutside(true)
    dialog.window?.apply {
        setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        setGravity(Gravity.BOTTOM)
        setDimAmount(.32f)
        setLayout(minOf(resources.displayMetrics.widthPixels,dp(520)),ViewGroup.LayoutParams.WRAP_CONTENT)
    }
    dialog.show()
}

internal fun LinearLayout.option(title: String, dialog: Dialog, run: () -> Unit) {
    val destructive = title.startsWith("Удалить")
    addView(context.action(title) {
        dialog.dismiss()
        run()
    }.apply {
        gravity = Gravity.START or Gravity.CENTER_VERTICAL
        setTextColor(if (destructive) Color.parseColor(if (context.dark) "#FFAB9B" else "#A2392D") else context.ink)
        textSize = 16f
        isAllCaps = false
        setPadding(context.dp(14),context.dp(8),context.dp(14),context.dp(8))
    },-1,-2)
}

internal fun Context.commands(title: String, actions: Map<String,()->Unit>, priority: List<String>) {
    val first = priority.filter { it in actions }
    val other = actions.keys.filter { it !in first }
    sheet(title) { dialog ->
        for (key in first) option(key,dialog,actions.getValue(key))
        if (other.size<=2) for (key in other) option(key,dialog,actions.getValue(key))
        else option("Ещё действия  ›",dialog) {
            choice("Ещё действия",other) { actions.getValue(other[it])() }
        }
    }
}

internal fun Desk.imagePicker(code: Int) {
    val files = Intent(Intent.ACTION_OPEN_DOCUMENT).setType("image/*").addCategory(Intent.CATEGORY_OPENABLE)
    val picker = if (Build.VERSION.SDK_INT>=33) Intent(MediaStore.ACTION_PICK_IMAGES).setType("image/*") else files
    try {
        startActivityForResult(picker,code)
    } catch (_: android.content.ActivityNotFoundException) {
        try {
            startActivityForResult(Intent(Intent.ACTION_GET_CONTENT).setType("image/*"),code)
        } catch (_: android.content.ActivityNotFoundException) {
            notice("На устройстве нет приложения для выбора фото")
        }
    }
}

internal fun Context.titleMenu(style: JSONObject,onStyle: (ContentValues)->Unit) {
    sheet("Цвет шапки") { window ->
        fun choose(key: String) {
            inkMenu(if (style.has(key)) style.getInt(key) else null,
                if(key=="titleBg") "Сплошной цвет шапки" else "Цвет текста шапки") { color ->
                onStyle(ContentValues().apply { if (color==null) putNull(key) else put(key,color) })
            }
        }
        addView(context.label("Шапка и фон содержимого настраиваются отдельно.",14,context.muted))
        swatches(extraPaper,style.optInt("titleBg")) { color ->
            window.dismiss();onStyle(ContentValues().apply { put("titleBg",color) })
        }
        option("Сплошной цвет шапки",window) { choose("titleBg") }
        option("Цвет текста шапки",window) { choose("titleFg") }
        option("Цвет шапки по умолчанию",window) {
            onStyle(ContentValues().apply { putNull("titleBg") })
        }
        if(style.optBoolean("plainTitle")) addView(context.label("Сохранён старый прозрачный режим. Выбор цвета отключит его.",13,context.muted))
    }
}

internal fun Context.backgroundMenu(style: JSONObject, base: Int, title: String, sample: String, onStyle: (ContentValues)->Unit, photo: ()->Unit, more: (() -> Unit)? = null) {
    sheet("Фон содержимого") { dialog ->
        val colors = context.row()
        for ((i,color) in context.tints.withIndex()) {
            val swatch = View(context).apply {
                contentDescription = tintNames[i]
                background = context.panel(color,22).apply { setStroke(context.dp(1),0x447F897F) }
                setOnClickListener {
                    dialog.dismiss()
                    onStyle(ContentValues().apply { put("color",i) })
                }
            }
            colors.addView(swatch,LinearLayout.LayoutParams(0,context.dp(42),1f).apply {
                setMargins(context.dp(4),0,context.dp(4),0)
            })
        }
        addView(colors,LinearLayout.LayoutParams(-1,-2).apply { setMargins(0,context.dp(8),0,context.dp(10)) })
        addView(context.label("Цвет и фото — независимые слои",14,context.muted))
        option("Фото из галереи",dialog,photo)
        if (style.optString("photo").isNotBlank()) {
            option("Прозрачность фото",dialog) { opacityEditor(style,base,title,sample,onStyle) }
            option("Убрать фото",dialog) { onStyle(ContentValues().apply { putNull("photo") }) }
        }
        option("Градиент",dialog) {
            gradientEditor(style,base,title,sample) { start,end ->
                onStyle(ContentValues().apply { put("bg",start); put("end",end) })
            }
        }
        option("Сбросить цвет фона",dialog) { onStyle(ContentValues().apply { put("color",0) }) }
        option("Цвет шапки",dialog) { titleMenu(style,onStyle) }
        swatches(extraPaper) { color ->
            dialog.dismiss()
            onStyle(ContentValues().apply { put("bg",color) })
        }
        option("Свой цвет",dialog) { palette { color -> onStyle(ContentValues().apply { put("bg",color) }) } }
        if (more!=null) option("Настроить карточку  ›",dialog,more)
    }
}

internal fun photoStyle(key: String) = ContentValues().apply { put("photo",key) }
internal fun Card.backgroundValues(input: ContentValues, base: Int=dayColors.getOrElse(color){dayColors[0]},defaultBase: Int=dayColors[0]): ContentValues {
    val result = ContentValues()
    val config = style.json()
    if (input.containsKey("titleBg") || input.containsKey("titleFg")) {
        if (input.containsKey("titleBg")) {
            config.remove("plainTitle")
            if(input.getAsBoolean("plainTitle")==true) {
                config.put("plainTitle",true);config.remove("titleDefault")
            } else if(input.get("titleBg")==null) config.put("titleDefault",true)
            else config.remove("titleDefault")
        }
        for (key in listOf("titleBg","titleFg")) if (input.containsKey(key)) {
            if (input.get(key)==null) config.remove(key) else config.put(key,input.getAsInteger(key))
        }
        result.put("style",config.toString())
        return result
    }
    if(listOf("color","bg","photo","photoOpacity").any { input.containsKey(it) })
        config.freezeLegacyTitle(config.optInt("bg",base),defaultBase)
    if (input.containsKey("color") || input.containsKey("bg")) {
        config.remove("bg"); config.remove("end")
        if (input.containsKey("color")) result.put("color",input.getAsInteger("color"))
        if (input.containsKey("bg")) config.put("bg",input.getAsInteger("bg"))
        if (input.containsKey("end")) config.put("end",input.getAsInteger("end"))
    }
    if (input.containsKey("photo")) {
        val key=input.getAsString("photo")
        if (key.isNullOrBlank()) {
            config.dropLegacyTone()
            for (field in listOf("photo","photoOpacity","zoom","x","y")) config.remove(field)
        } else {
            val opacity=config.photoOpacity()
            config.dropLegacyTone()
            config.put("photo",key).put("photoOpacity",opacity)
            for (field in listOf("zoom","x","y")) config.remove(field)
        }
    }
    if (input.containsKey("photoOpacity") && config.optString("photo").isNotBlank()) {
        config.dropLegacyTone()
        config.put("photoOpacity",input.getAsInteger("photoOpacity").coerceIn(0,100))
    }
    result.put("style",config.toString())
    return result
}

private fun JSONObject.dropLegacyTone() {
    // v0.2.6 did not distinguish an automatically chosen foreground from a user-selected one.
    // Preserve the stored foreground verbatim rather than guessing and discarding a user's color.
    remove("dim")
}
internal fun JSONObject.photoOpacity(): Int = optInt("photoOpacity",100).coerceIn(0,100)
internal fun JSONObject.photoVisible(): Boolean = optString("photo").isNotBlank() && photoOpacity()>0
internal fun JSONObject.backgroundInk(base: Int,defaultInk: Int): Int =
    optInt("fg",if (photoVisible() && photoOpacity()>=35) Color.WHITE else if (has("bg")) contrast(base) else defaultInk)

internal fun JSONObject.backgroundShadow(base: Int,fg: Int): Boolean =
    photoVisible() || (has("fg") && contrast(base)==contrast(fg))
internal fun TextView.photoTextShadow(visible: Boolean, ink: Int) {
    // Contrast aid for busy photos without tinting the photo itself.
    if (visible) setShadowLayer(context.dp(2).toFloat(),0f,0f,if (Color.luminance(ink)>.19) Color.BLACK else Color.WHITE)
    else setShadowLayer(0f,0f,0f,Color.TRANSPARENT)
}
internal fun photoLayers(base: GradientDrawable, image: android.graphics.Bitmap, style: JSONObject): android.graphics.drawable.LayerDrawable {
    val photo=Cover(image,style.optInt("zoom",100),style.optInt("x",50),style.optInt("y",50))
    photo.alpha=(style.photoOpacity()*255+50)/100
    // v0.2.6 legacy styles keep their exact previous appearance until photo/opacity is edited.
    if (!style.has("photoOpacity")) {
        val dim=style.optInt("dim",120).coerceIn(-255,255)
        val tone=if (dim<0) 255 else 0
        val veil=ColorDrawable(Color.argb(kotlin.math.abs(dim),tone,tone,tone))
        return android.graphics.drawable.LayerDrawable(arrayOf(base,photo,veil))
    }
    return android.graphics.drawable.LayerDrawable(arrayOf(base,photo))
}

/** Live preview uses exactly the same base/cover renderer as the editor and card. */
internal fun Context.opacityEditor(style: JSONObject, base: Int, title: String, sample: String,onStyle: (ContentValues)->Unit) {
    sheet("Прозрачность фото") { dialog ->
        val ctx=context
        val config=JSONObject(style.toString()).apply { freezeLegacyTitle(style.optInt("bg",base),ctx.tints[0]);dropLegacyTone();put("photoOpacity",style.photoOpacity()) }
        val preview=ctx.column().apply { contentDescription="Предпросмотр прозрачности"; clipToOutline=true }
        val bg=config.optInt("bg",base)
        val head=ctx.label(title.ifBlank { "Заголовок" },20).apply { setPadding(ctx.dp(12),ctx.dp(8),ctx.dp(12),ctx.dp(8)) }
        val body=ctx.label(sample.ifBlank { "Текст заметки" },16).apply { maxLines=3; setPadding(ctx.dp(12),ctx.dp(8),ctx.dp(12),ctx.dp(12)) }
        preview.addView(head,-1,-2); preview.addView(body,-1,-2)
        addView(preview,-1,ctx.dp(132))
        val caption=ctx.label("",15)
        addView(caption,-1,-2)
        val slider=SeekBar(ctx).apply { contentDescription="Непрозрачность фото"; max=100; progress=config.photoOpacity() }
        addView(slider,-1,ctx.dp(48))
        addView(ctx.label("0% — только цвет/градиент; 100% — только фото.",13,ctx.muted))
        var image: android.graphics.Bitmap?=null
        fun refresh() {
            config.put("photoOpacity",slider.progress)
            val tile=ctx.panel(bg,16).apply {
                if (config.has("end")) { orientation=GradientDrawable.Orientation.TL_BR; colors=intArrayOf(bg,config.getInt("end")) }
            }
            preview.background=image?.let { photoLayers(tile,it,config) } ?: tile
            val fg=config.backgroundInk(bg,ctx.ink)
            val band=config.titleBand(bg,ctx.tints[0])
            head.setBackgroundColor(band); head.setTextColor(config.titleInk(band,fg))
            body.setTextColor(fg); body.photoTextShadow(config.backgroundShadow(bg,fg),fg)
            caption.text="Непрозрачность фото: "+slider.progress+" %"
        }
        slider.setOnSeekBarChangeListener(object: SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(view: SeekBar,n: Int,user: Boolean) { refresh() }
            override fun onStartTrackingTouch(view: SeekBar) {}
            override fun onStopTrackingTouch(view: SeekBar) {}
        })
        option("Применить",dialog) { onStyle(ContentValues().apply { put("photoOpacity",slider.progress) }) }
        option("Отмена",dialog) {}
        refresh()
        Photos.load(ctx,style.optString("photo"),500) { bitmap -> image=bitmap;refresh() }
    }
}

internal fun Context.pickFolder(all: List<Card>, ids: List<String>, moveTo: (String)->Unit) {
    val blocked=descendants(all,ids)
    val map=all.associateBy { it.id }
    val places=all.filter { it.folder && it.id !in blocked && it.state==NORMAL && availableParent(it.parent,map) }
    val paths=places.map { c -> generateSequence(c) { map[it.parent] }.map { it.title }.toList().reversed().joinToString(" / ") }
    val current=ids.map { map[it]?.parent }.distinct().singleOrNull()
    val labels=(listOf("Без папки · главный экран")+paths).mapIndexed { i,name ->
        if (places.getOrNull(i-1)?.id.orEmpty()==current) "✓  $name" else name
    }
    choice("Куда переместить",labels) {
        val destination=places.getOrNull(it-1)?.id.orEmpty()
        if (current!=destination) moveTo(destination)
    }
}
