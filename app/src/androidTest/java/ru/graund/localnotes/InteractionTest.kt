package ru.graund.localnotes

import android.app.Activity
import android.app.Instrumentation
import android.content.*
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.PointF
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.provider.MediaStore
import android.view.*
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.*
import androidx.recyclerview.widget.RecyclerView
import androidx.recyclerview.widget.StaggeredGridLayoutManager
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.TimeUnit

@RunWith(AndroidJUnit4::class)
class InteractionTest {
    private val device=InstrumentationRegistry.getInstrumentation()
    private val context=device.targetContext
    private val db=Notes.get(context)
    private fun idle() {
        repeat(3) {
            device.waitForIdleSync()
            Notes.io.submit {}.get(10,TimeUnit.SECONDS)
        }
        device.waitForIdleSync()
    }
    private fun waitUntil(description: String,condition: () -> Boolean) {
        val limit=SystemClock.elapsedRealtime()+7000
        do {
            idle()
            if (condition()) return
            SystemClock.sleep(80)
        } while (SystemClock.elapsedRealtime()<limit)
        fail(description)
    }
    @Before fun prepare() {
        idle()
        context.settings.edit().clear().commit()
        device.runOnMainSync { Changes.clear() }
    }
    @After fun cleanup() {
        idle()
        device.runOnMainSync { Changes.clear() }
        context.settings.edit().clear().commit()
    }
    private fun View.tree(): List<View> = buildList {
        add(this@tree)
        if (this@tree is ViewGroup) for (i in 0 until childCount) addAll(getChildAt(i).tree())
    }
    private fun Activity.views()=window.decorView.tree()
    private fun Activity.body()=views().filterIsInstance<Writing>().single()
    private fun Activity.click(name: String) {
        val button=views().filterIsInstance<Button>().firstOrNull { it.text.toString()==name || it.contentDescription==name }
        assertNotNull("Нет кнопки $name",button)
        assertTrue(button!!.performClick())
    }
    private fun screenTap(down: Long,action: Int,x: Float,y: Float) {
        val event=MotionEvent.obtain(down,SystemClock.uptimeMillis(),action,x,y,0)
        event.source=InputDevice.SOURCE_TOUCHSCREEN
        device.sendPointerSync(event)
        event.recycle()
    }
    private fun tap(point: PointF) {
        val now=SystemClock.uptimeMillis()
        screenTap(now,MotionEvent.ACTION_DOWN,point.x,point.y)
        screenTap(now,MotionEvent.ACTION_UP,point.x,point.y)
    }
    private fun pressSheet(name: String) {
        waitUntil("Не удалось нажать $name") {
            val root=device.uiAutomation.rootInActiveWindow ?: return@waitUntil false
            root.findAccessibilityNodeInfosByText(name).any {
                (it.text?.toString()==name || it.contentDescription?.toString()==name) && it.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            }
        }
    }
    @Test fun typeFoldTapAndEditAgain() {
        val id=uid()
        ActivityScenario.launch<Editor>(Intent(context,Editor::class.java).putExtra("id",id)).use { screen ->
            idle()
            screen.onActivity { editor ->
                editor.click("Блок")
                val field=editor.body()
                assertEquals(2,field.selectionStart)
                field.onCreateInputConnection(android.view.inputmethod.EditorInfo())!!.commitText("Первая строка",1)
                editor.click("Свернуть")
                assertEquals(OBJECT,field.text.toString())
                assertEquals(1,field.text.getSpans(0,field.length(),Tag::class.java).size)
            }
            screen.recreate()
            idle()
            val point=PointF()
            waitUntil("Не отрисовался заголовок блока") {
                screen.onActivity { editor ->
                    val field=editor.body()
                    val tag=field.text.getSpans(0,field.length(),Tag::class.java).single()
                    val xy=IntArray(2)
                    field.getLocationOnScreen(xy)
                    if (!tag.hitArea.isEmpty) point.set(xy[0]+field.totalPaddingLeft+tag.hitArea.left+10,
                        xy[1]+field.totalPaddingTop+tag.hitArea.centerY()-field.scrollY)
                }
                point.x>0
            }
            tap(point)
            idle()
            screen.onActivity { editor ->
                val field=editor.body()
                assertTrue(field.text.toString().contains("Первая строка"))
                field.setSelection(2)
                field.onCreateInputConnection(android.view.inputmethod.EditorInfo())!!.commitText("Новая. ",1)
                editor.click("Свернуть")
                assertEquals(1,field.text.getSpans(0,field.length(),Tag::class.java).size)
            }
        }
        idle()
        val note=requireNotNull(db.read(id))
        assertEquals("Блок\nНовая. Первая строка",Documents.plain(note))
    }
    @Test fun insertPhotoChangeCoverAndResetFromEditor() {
        val id=uid()
        val file=File(context.cacheDir,uid()+".png")
        val bitmap=Bitmap.createBitmap(900,600,Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(Color.MAGENTA)
        file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG,100,it) }
        val result=Instrumentation.ActivityResult(Activity.RESULT_OK,Intent().setData(Uri.fromFile(file)))
        val filter=IntentFilter(if (Build.VERSION.SDK_INT>=33) MediaStore.ACTION_PICK_IMAGES else Intent.ACTION_OPEN_DOCUMENT)
        filter.addDataType("image/*")
        filter.addCategory(Intent.CATEGORY_OPENABLE)
        val monitor=device.addMonitor(filter,result,true)
        try {
            ActivityScenario.launch<Editor>(Intent(context,Editor::class.java).putExtra("id",id)).use { screen ->
                idle()
                screen.onActivity { editor ->
                    editor.body().setText("АБ")
                    editor.body().setSelection(1)
                    editor.click("Фото")
                }
                waitUntil("Не загрузилось изображение") {
                    var loaded=false
                    screen.onActivity { editor ->
                        val field=editor.body()
                        loaded=field.text.getSpans(0,field.length(),Tag::class.java).any { it.image!=null }
                    }
                    loaded
                }
                screen.onActivity { editor ->
                    assertEquals("А"+OBJECT+"Б",editor.body().text.toString())
                    editor.click("Фон")
                }
                pressSheet("Фото из галереи")
                waitUntil("Фон не сохранился") { db.cards().firstOrNull { it.id==id }?.style?.json()?.has("photo")==true }
                file.delete()
                val key=db.cards().first { it.id==id }.style.json().getString("photo")
                assertNotNull(context.bitmap(key,200))
                screen.recreate()
                idle()
                screen.onActivity { it.click("Фон") }
                pressSheet("Небо")
                waitUntil("Цвет не заменил фото") {
                    db.cards().firstOrNull { it.id==id }?.let { it.color==2 && !it.style.json().has("photo") }==true
                }
                assertEquals("А"+OBJECT+"Б",db.read(id)!!.body)
            }
        } finally { device.removeMonitor(monitor); file.delete() }
    }
    @Test fun holdAndDragFromDefaultSort() {
        val folder=uid()
        db.create(Note(folder,"Каталог","",0),"",true)
        db.create(Note(uid(),"Подпапка","",2),folder,true)
        val first=uid()
        val second=uid()
        db.create(Note(second,"Справа","Текст",1),folder)
        SystemClock.sleep(8)
        db.create(Note(first,"Слева","Текст",2),folder)
        context.settings.edit().putString("folder",folder).commit()
        ActivityScenario.launch<Home>(Intent(context,Home::class.java)).use { screen ->
            val a=PointF()
            val b=PointF()
            waitUntil("Нет карточек") {
                screen.onActivity { home ->
                    val list=home.views().filterIsInstance<RecyclerView>().single()
                    if (list.childCount<5) return@onActivity
                    val folderView=list.findViewHolderForAdapterPosition(1)!!.itemView
                    assertTrue((folderView.layoutParams as StaggeredGridLayoutManager.LayoutParams).isFullSpan)
                    assertTrue(folderView.tree().any { it.contentDescription=="Папка" })
                    fun center(index: Int,point: PointF) {
                        val v=list.findViewHolderForAdapterPosition(index)!!.itemView
                        val xy=IntArray(2)
                        v.getLocationOnScreen(xy)
                        point.set(xy[0]+v.width/2f,xy[1]+v.height/2f)
                    }
                    center(3,a)
                    center(4,b)
                }
                a.x>0 && b.x>a.x
            }
            val now=SystemClock.uptimeMillis()
            screenTap(now,MotionEvent.ACTION_DOWN,a.x,a.y)
            SystemClock.sleep(ViewConfiguration.getLongPressTimeout()+180L)
            for (i in 1..22) {
                screenTap(now,MotionEvent.ACTION_MOVE,a.x+(b.x-a.x)*i/20f,a.y)
                SystemClock.sleep(22)
            }
            screenTap(now,MotionEvent.ACTION_UP,b.x,a.y)
            waitUntil("Ручной порядок не сохранился") {
                val items=db.cards().associateBy { it.id }
                context.settings.getInt("sort",0)==3 && items.getValue(second).rank<items.getValue(first).rank
            }
            screen.recreate()
            idle()
            screen.onActivity { home ->
                val list=home.views().filterIsInstance<RecyclerView>().single()
                val card=list.findViewHolderForAdapterPosition(3)!!.itemView
                assertTrue(card.tree().filterIsInstance<TextView>().any { it.text.toString()=="Справа" })
            }
        }
    }
}
