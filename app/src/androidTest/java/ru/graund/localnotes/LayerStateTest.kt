package ru.graund.localnotes

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class LayerStateTest {
    private val context get()=ApplicationProvider.getApplicationContext<Context>()
    @Test fun layersAndLegacyMigrationSurviveBackupAndRestore() {
        val dbName=uid()+".db";val db=Notes(context,dbName)
        val old=File(context.cacheDir,uid()+".zip");val updated=File(context.cacheDir,uid()+".zip")
        val key=uid();val image=Bitmap.createBitmap(20,20,Bitmap.Config.ARGB_8888)
        image.eraseColor(Color.BLUE)
        val photo=context.photoFile(key)
        photo.outputStream().use { image.compress(Bitmap.CompressFormat.PNG,100,it) }
        val n=Note(uid(),"Заметка","До\n☐ Альфа\n2. Бета",1,
            """[{"k":"ink","v":-65536,"a":5,"b":10}]""")
        try {
            db.save(n)
            val legacy=JSONObject().put("photo",key).put("dim",130).put("fg",Color.WHITE).put("zoom",125)
                .put("titlePhoto",key).put("titleBg",Color.YELLOW).put("icon","X").put("preview",2)
            db.patch(listOf(n.id)) { ContentValues().apply { put("style",legacy.toString()) } }
            val auto=Note(uid(),"Старая автоматическая полоса","Текст",2)
            val legacyAuto=JSONObject().put("photo",key).put("dim",130).put("fg",Color.WHITE).put("bg",Color.RED)
            db.save(auto)
            db.patch(listOf(auto.id)) { ContentValues().apply { put("style",legacyAuto.toString()) } }
            fun card()=db.cards().first { it.id==n.id }
            fun config()=card().style.json()
            fun change(values:ContentValues) { db.patch(listOf(n.id)) { it.backgroundValues(values) } }
            fun pixel(config:JSONObject,base:Int):Int {
                val d=photoLayers(GradientDrawable().apply { setColor(base) },image,config)
                val out=Bitmap.createBitmap(20,20,Bitmap.Config.ARGB_8888)
                d.setBounds(0,0,20,20);d.draw(Canvas(out))
                val c=out.getPixel(10,10);out.recycle();return c
            }
            // Original ZIP v2 and legacy rendering must be preserved unchanged.
            Backup.write(context,db,old.outputStream())
            val before=pixel(config(),Color.RED)
            assertTrue(Color.blue(before) in 120..130);assertFalse(config().has("photoOpacity"))
            change(ContentValues().apply { put("bg",Color.RED);put("end",Color.GREEN) })
            assertEquals(key,config().getString("photo"));assertEquals(130,config().getInt("dim"))
            assertEquals(125,config().getInt("zoom"));assertEquals(before,pixel(config(),Color.GREEN))
            change(ContentValues().apply { put("photoOpacity",100) })
            assertEquals(Color.BLUE,pixel(config(),Color.RED));assertFalse(config().has("dim"));assertEquals(Color.WHITE,config().getInt("fg"))
            assertEquals(Color.BLUE,pixel(config(),Color.GREEN))
            change(ContentValues().apply { put("photoOpacity",50) })
            val half=pixel(config(),Color.RED)
            assertTrue(Color.red(half) in 125..130);assertTrue(Color.blue(half) in 125..130)
            change(ContentValues().apply { put("photoOpacity",0) })
            assertEquals(Color.RED,pixel(config(),Color.RED))
            assertTrue(config().has("photo"))
            change(ContentValues().apply { put("photoOpacity",50) })
            val saved=config().toString()
            Backup.export(context,db,Uri.fromFile(updated),false)
            change(ContentValues().apply { putNull("photo") })
            assertEquals(Color.RED,config().getInt("bg"));assertEquals(Color.GREEN,config().getInt("end"))
            assertFalse(config().has("photo"));assertEquals(key,config().getString("titlePhoto"))
            change(photoStyle(key))
            change(ContentValues().apply { put("color",0) })
            assertFalse(config().has("bg"));assertFalse(config().has("end"));assertEquals(key,config().getString("photo"))
            assertEquals(key,config().getString("titlePhoto"));assertEquals(Color.YELLOW,config().getInt("titleBg"))
            assertEquals("X",config().getString("icon"));assertEquals(2,config().getInt("preview"))
            Backup.restore(context,db,Uri.fromFile(old))
            assertEquals(legacy.toString(),config().toString());assertEquals(n,db.read(n.id))
            val restoredAuto=db.cards().first { it.id==auto.id }.style.json()
            assertEquals(legacyAuto.toString(),restoredAuto.toString())
            val neutral=Color.LTGRAY
            assertEquals(JSONObject().titleBand(neutral),restoredAuto.titleBand(neutral))
            assertNotEquals(Color.rgb(45,69,65),restoredAuto.titleBand(neutral))
            db.patch(listOf(auto.id)) { it.backgroundValues(ContentValues().apply { put("bg",Color.BLUE);put("end",Color.YELLOW) }) }
            val changedAuto=db.cards().first { it.id==auto.id }.style.json()
            assertEquals(Color.BLUE,changedAuto.getInt("bg"));assertFalse(changedAuto.has("titleBg"))
            assertEquals(restoredAuto.titleBand(neutral),changedAuto.titleBand(neutral))
            db.patch(listOf(auto.id)) { it.backgroundValues(ContentValues().apply { put("titleBg",Color.RED) }) }
            assertEquals(Color.RED,db.cards().first { it.id==auto.id }.style.json().titleBand(neutral))
            db.patch(listOf(auto.id)) { it.backgroundValues(ContentValues().apply { putNull("titleBg") }) }
            val reset=db.cards().first { it.id==auto.id }.style.json()
            assertFalse(reset.has("titleBg"));assertEquals(Color.BLUE,reset.getInt("bg"))
            assertEquals(JSONObject().titleBand(neutral),reset.titleBand(neutral))
            assertEquals(Color.YELLOW,config().titleBand(Color.RED))
            db.patch(listOf(auto.id)) { ContentValues().apply { put("style",JSONObject(legacyAuto.toString()).put("plainTitle",true).toString()) } }
            db.patch(listOf(auto.id)) { it.backgroundValues(ContentValues().apply { put("photoOpacity",50) }) }
            val plain=db.cards().first { it.id==auto.id }.style.json()
            assertTrue(plain.optBoolean("plainTitle"));assertEquals(Color.TRANSPARENT,plain.titleBand(Color.GREEN))

            Backup.restore(context,db,Uri.fromFile(updated))
            assertEquals(saved,config().toString());assertEquals(n,db.read(n.id));assertNotNull(context.bitmap(key,20))
        } finally { db.close();context.deleteDatabase(dbName);old.delete();updated.delete();photo.delete();image.recycle() }
    }
}
