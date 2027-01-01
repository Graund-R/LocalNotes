package ru.graund.localnotes

import android.app.Dialog
import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.ViewGroup
import android.widget.*
import org.json.JSONObject
import kotlin.math.roundToInt

internal fun JSONObject.titleBand(base: Int, defaultBase: Int=base): Int {
    if (has("titleBg")) return getInt("titleBg")
    if (optBoolean("plainTitle")) return Color.TRANSPARENT
    // Keep an old card visually identical until its first background change; new/reset
    // headers are independent and derive from the theme's single default color.
    val independent=optBoolean("titleDefault")
    if (!independent && photoVisible()) return Color.rgb(45,69,65)
    val color=if (independent) defaultBase else base
    val light=Color.luminance(color)>.19
    fun shade(n: Int) = if (light) n*78/100 else n+(255-n)*24/100
    return Color.rgb(shade(Color.red(color)),shade(Color.green(color)),shade(Color.blue(color)))
}

/** Freeze the exact formerly automatic band before changing a legacy card's body layer. */
internal fun JSONObject.freezeLegacyTitle(base: Int, defaultBase: Int) {
    if (!has("titleBg") && !optBoolean("plainTitle") && !optBoolean("titleDefault"))
        put("titleBg",titleBand(base,defaultBase))
}

internal fun JSONObject.titleInk(band: Int, default: Int) =
    optInt("titleFg",if (band==Color.TRANSPARENT) default else contrast(band))

internal fun Context.gradientEditor(style: JSONObject, base: Int, title: String, sample: String,
                                    applyColors: (Int,Int)->Unit) {
    val dialog=Dialog(this)
    dialog.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE)
    val root=column().apply {
        background=panel(paper,22)
        setPadding(dp(16),dp(14),dp(16),dp(12))
    }
    val colors=intArrayOf(style.optInt("bg",base),style.optInt("end",tints[4]))
    if (!style.has("end") && colors[0]==colors[1]) colors[1]=tints[2]
    val hsv=Array(2) { FloatArray(3).also { values -> Color.colorToHSV(colors[it],values) } }
    val preview=column().apply {
        clipToOutline=true
        contentDescription="Предпросмотр градиента"
    }
    val heading=label(title.ifBlank { "Заголовок" },23).apply {
        serif()
        maxLines=1
        ellipsize=android.text.TextUtils.TruncateAt.END
        setPadding(dp(16),dp(12),dp(16),dp(8))
    }
    val body=label(sample.ifBlank { "Так будет выглядеть текст заметки" },16).apply {
        maxLines=4
        ellipsize=android.text.TextUtils.TruncateAt.END
        setPadding(dp(16),dp(8),dp(16),dp(12))
    }
    preview.addView(heading,-1,-2)
    preview.addView(body,-1,-2)
    val chips=Array(2) { label("",14).apply { gravity=Gravity.CENTER; minHeight=dp(38) } }
    val bars=Array(2) { Array(3) { SeekBar(this) } }
    var image: android.graphics.Bitmap?=null
    fun refresh() {
        val tile=panel(colors[0],16).apply {
            orientation=GradientDrawable.Orientation.TL_BR
            this.colors=colors.copyOf()
        }
        val config=JSONObject(style.toString()).apply { freezeLegacyTitle(style.optInt("bg",base),tints[0]) }.put("bg",colors[0]).put("end",colors[1])
        preview.background=image?.let { photoLayers(tile,it,config) } ?: tile
        val inkColor=config.backgroundInk(colors[0],ink)
        val band=config.titleBand(colors[0],tints[0])
        heading.setBackgroundColor(band)
        heading.setTextColor(style.titleInk(band,inkColor))
        body.setTextColor(inkColor)
        body.photoTextShadow(config.backgroundShadow(colors[0],inkColor),inkColor)
        for (i in colors.indices) {
            chips[i].background=panel(colors[i],12)
            chips[i].text="#%06X".format(colors[i] and 0xffffff)
            chips[i].setTextColor(contrast(colors[i]))
        }
    }
    val head=row()
    head.fill(label("Градиент",22).apply { serif() })
    head.addView(action("⇄","Поменять цвета местами") {
        colors.reverse()
        hsv.reverse()
        for (i in 0..1) for (j in 0..2)
            bars[i][j].progress=(hsv[i][j]*(if (j==0) 1 else 100)).roundToInt()
        refresh()
    }.apply { textSize=24f })
    root.addView(head)
    val controls=column()
    controls.addView(preview,-1,dp(156))
    val pair=row()
    for (i in 0..1) {
        val side=column().apply { setPadding(dp(4),dp(10),dp(4),0) }
        val name=if (i==0) "Начало" else "Конец"
        side.addView(chips[i],-1,-2)
        listOf("Оттенок","Насыщенность","Яркость").forEachIndexed { j,caption ->
            side.addView(label(caption,13,muted).apply { setPadding(dp(6),dp(6),0,0) })
            val factor=if (j==0) 1 else 100
            side.addView(bars[i][j].apply {
                contentDescription="$name · $caption"
                max=if (j==0) 360 else 100
                progress=(hsv[i][j]*factor).roundToInt()
                setOnSeekBarChangeListener(object: SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(view: SeekBar,n: Int,user: Boolean) {
                        if (!user) return
                        hsv[i][j]=n.toFloat()/factor
                        colors[i]=Color.HSVToColor(hsv[i])
                        refresh()
                    }
                    override fun onStartTrackingTouch(view: SeekBar) {}
                    override fun onStopTrackingTouch(view: SeekBar) {}
                })
            },-1,dp(40))
        }
        pair.fill(side)
    }
    controls.addView(pair)
    root.addView(ScrollView(this).apply { addView(controls) },LinearLayout.LayoutParams(-1,-2,1f))
    val footer=row()
    footer.fill(action("Отмена") { dialog.dismiss() })
    footer.fill(action("Применить") { dialog.dismiss(); applyColors(colors[0],colors[1]) }.apply {
        background=panel(pine,16)
        setTextColor(contrast(pine))
    })
    root.addView(footer)
    refresh()
    dialog.setContentView(root)
    dialog.window?.apply {
        setBackgroundDrawableResource(android.R.color.transparent)
        setLayout(minOf(resources.displayMetrics.widthPixels-dp(20),dp(540)),ViewGroup.LayoutParams.WRAP_CONTENT)
    }
    dialog.show()
    if (style.photoVisible()) Photos.load(this,style.optString("photo"),500) { bitmap -> if (dialog.isShowing) { image=bitmap;refresh() } }
}
