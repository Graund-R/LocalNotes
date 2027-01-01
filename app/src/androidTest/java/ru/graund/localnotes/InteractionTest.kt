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
    @Test fun enterContinuesAndEndsLists() {
        ActivityScenario.launch<Editor>(Intent(context,Editor::class.java).putExtra("id",uid())).use { screen ->
            idle()
            screen.onActivity { editor ->
                val field=editor.body()
                val keyboard=field.onCreateInputConnection(android.view.inputmethod.EditorInfo())!!
                for ((first,next) in listOf("☐ Чай" to "☐ ","    ☑ Хлеб" to "    ☐ ","• Раз" to "• ","  9. Девять" to "  10. ")) {
                    field.setText(first)
                    field.setSelection(field.length())
                    keyboard.commitText("\n",1)
                    assertEquals(first+"\n"+next,field.text.toString())
                    assertEquals(field.length(),field.selectionStart)
                    field.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN,KeyEvent.KEYCODE_ENTER))
                    field.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP,KeyEvent.KEYCODE_ENTER))
                    assertEquals(first+"\n",field.text.toString())
                }
                field.setText("• ОдинДва")
                field.setSelection(6)
                keyboard.commitText("\n",1)
                assertEquals("• Один\n• Два",field.text.toString())
                field.setText("Текст")
                field.setSelection(5)
                keyboard.commitText("\n",1)
                assertEquals("Текст\n",field.text.toString())
            }
        }
    }

    @Test fun fullWidthTitleBandOnCardAndEditor() {
        val folder=uid()
        val id=uid()
        val name="Полоса "+id.take(5)
        db.create(Note(folder,"Заголовки","",0),"",true)
        db.create(Note(id,name,"Содержимое",2),folder)
        context.settings.edit().putString("folder",folder).commit()
        val custom=Color.parseColor("#642C3B")
        ActivityScenario.launch<Home>(Intent(context,Home::class.java)).use { screen ->
            fun checkBand(expected: Int?) {
                waitUntil("Полоса заголовка") {
                    var found=false
                    screen.onActivity { home ->
                        val title=home.views().filterIsInstance<TextView>().find { it.text.toString()==name } ?: return@onActivity
                        val band=title.parent as ViewGroup
                        val box=band.parent as View
                        val color=(band.background as android.graphics.drawable.ColorDrawable).color
                        found=band.width>0 && band.width==box.width && band.left==0 &&
                            band.tree().any { it.contentDescription=="Действия · "+name } &&
                            color!=Color.TRANSPARENT && color!=home.tints[2] && (expected==null || expected==color)
                    }
                    found
                }
            }
            checkBand(null)
            screen.onActivity { it.click("Действия · "+name) }
            pressSheet("Цвет заголовка")
            pressSheet("#642C3B")
            checkBand(custom)
        }
        ActivityScenario.launch<Editor>(Intent(context,Editor::class.java).putExtra("id",id)).use { screen ->
            idle()
            screen.onActivity { editor ->
                val field=editor.views().filterIsInstance<EditText>().single { it.hint=="Название" }
                val strip=field.parent as View
                assertEquals(custom,(strip.background as android.graphics.drawable.ColorDrawable).color)
                assertEquals(editor.body().width,strip.width)
                assertEquals(Color.WHITE,field.currentTextColor)
            }
        }
    }

    @Test fun previewGradientAndKeepTitleIndependent() {
        val id=uid()
        db.save(Note(id,"Заголовок","Содержимое",0))
        fun style()=db.cards().first { it.id==id }.style.json()
        ActivityScenario.launch<Editor>(Intent(context,Editor::class.java).putExtra("id",id)).use { screen ->
            idle()
            fun background() {
                screen.onActivity { it.click("Фон") }
                pressSheet("Градиент")
                pressSheet("Поменять цвета местами")
            }
            background()
            pressSheet("Отмена")
            idle()
            assertFalse(style().has("end"))
            background()
            pressSheet("Применить")
            waitUntil("Градиент") { style().has("end") }
            val first=style().getInt("bg")
            val last=style().getInt("end")
            assertNotEquals(first,last)
            screen.onActivity { it.click("Фон") }
            pressSheet("Цвет заголовка")
            pressSheet("Фон заголовка")
            pressSheet("#DE4438")
            waitUntil("Цвет полосы") { style().has("titleBg") }
            assertEquals(first,style().getInt("bg"))
            screen.recreate()
            idle()
            background()
            pressSheet("Применить")
            waitUntil("Поменять цвета") { style().optInt("bg")==last }
            assertEquals(first,style().getInt("end"))
            assertEquals(Color.parseColor("#DE4438"),style().getInt("titleBg"))
        }
    }

    @Test fun typeInColorAndMoveExistingNote() {
        val id=uid()
        val folder=uid()
        val name="Папка "+folder.take(5)
        db.create(Note(folder,name,"",0),"",true)
        db.save(Note(id,"Цвет","",0))
        ActivityScenario.launch<Editor>(Intent(context,Editor::class.java).putExtra("id",id)).use { screen ->
            idle()
            screen.onActivity { it.click("Цвет текста") }
            pressSheet("#DE4438")
            fun type(value: String) {
                idle()
                screen.onActivity {
                    val field=it.body()
                    field.setSelection(field.length())
                    field.onCreateInputConnection(android.view.inputmethod.EditorInfo())!!.commitText(value,1)
                    val content=field.text
                    val span=content.getSpans(0,content.length,android.text.style.ForegroundColorSpan::class.java).single()
                    assertEquals(Color.parseColor("#DE4438"),span.foregroundColor)
                    assertEquals(0,content.getSpanStart(span))
                    assertEquals(content.length,content.getSpanEnd(span))
                }
            }
            type("До")
            screen.recreate()
            type(" после")
            screen.onActivity { it.click("Действия с заметкой") }
            pressSheet("Папка")
            pressSheet(name)
            waitUntil("Перенос в папку") { db.cards(includeAll=true).any { it.id==id && it.parent==folder } }
            screen.onActivity { it.click("Действия с заметкой") }
            pressSheet("Папка")
            pressSheet("Без папки · главный экран")
            waitUntil("Возврат из папки") { db.cards(includeAll=true).any { it.id==id && it.parent=="" } }
            assertEquals("До после",db.read(id)!!.body)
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
                        loaded=field.text.getSpans(0,field.length(),Tag::class.java).any { it.image!=null && !it.imageBounds.isEmpty }
                    }
                    loaded
                }
                screen.onActivity { editor ->
                    val field=editor.body()
                    assertEquals("А"+OBJECT+"Б",field.text.toString())
                    val tag=field.text.getSpans(0,field.length(),Tag::class.java).single()
                    field.selectPhoto(tag)
                    val x=tag.imageBounds.right+field.totalPaddingLeft-field.scrollX
                    val y=tag.imageBounds.bottom+field.totalPaddingTop-field.scrollY
                    val now=SystemClock.uptimeMillis()
                    fun touch(action: Int,dx: Float) {
                        val e=MotionEvent.obtain(now,SystemClock.uptimeMillis(),action,x+dx,y,0)
                        field.onTouchEvent(e)
                        e.recycle()
                    }
                    touch(MotionEvent.ACTION_DOWN,0f)
                    touch(MotionEvent.ACTION_MOVE,-field.width*.25f)
                    touch(MotionEvent.ACTION_UP,-field.width*.25f)
                    assertTrue(tag.info.getInt("scale") in 15..79)
                    editor.click("Фон")
                }
                pressSheet("Фото из галереи")
                waitUntil("Фон не сохранился") { db.cards().firstOrNull { it.id==id }?.style?.json()?.has("photo")==true }
                file.delete()
                val key=db.cards().first { it.id==id }.style.json().getString("photo")
                assertNotNull(context.bitmap(key,200))
                screen.recreate()
                idle()
                waitUntil("Фото за текстом") {
                    var shown=false
                    screen.onActivity {
                        val field=it.body()
                        shown=(field.parent as View).background is android.graphics.drawable.LayerDrawable
                        assertTrue(field.text.getSpans(0,field.length(),Tag::class.java).single().info.getInt("scale") in 15..79)
                    }
                    shown
                }
                screen.onActivity { it.click("Фон") }
                pressSheet("Небо")
                waitUntil("Цвет не заменил фото") {
                    db.cards().firstOrNull { it.id==id }?.let { it.color==2 && !it.style.json().has("photo") }==true
                }
                assertEquals("А"+OBJECT+"Б",db.read(id)!!.body)
            }
        } finally { device.removeMonitor(monitor); file.delete() }
    }
    @Test fun holdToSelectTwoNotesAndMoveTogether() {
        val root=uid(); val target=uid(); val a=uid(); val b=uid()
        val rootName="Группа "+root.take(6); val targetName="Цель "+target.take(6)
        db.create(Note(root,rootName,"",0),"",true)
        db.create(Note(target,targetName,"",0),root,true)
        db.create(Note(a,"Первая "+a,"А",0),root)
        db.create(Note(b,"Вторая "+b,"Б",0),root)
        context.settings.edit().putString("folder",root).commit()
        ActivityScenario.launch<Home>(Intent(context,Home::class.java)).use { screen ->
            val p1=PointF(); val p2=PointF()
            waitUntil("Не видны обе карточки") {
                screen.onActivity { home ->
                    val list=home.views().filterIsInstance<RecyclerView>().single()
                    fun locate(id: String,point: PointF) {
                        val v=(0 until list.childCount).map { list.getChildAt(it) }.firstOrNull { box ->
                            box.tree().filterIsInstance<TextView>().any { it.text.toString().contains(id) }
                        } ?: return
                        val xy=IntArray(2); v.getLocationOnScreen(xy)
                        point.set(xy[0]+v.width/2f,xy[1]+v.height/2f)
                    }
                    locate(a,p1); locate(b,p2)
                }
                p1.x>0 && p2.x>0
            }
            val now=SystemClock.uptimeMillis()
            screenTap(now,MotionEvent.ACTION_DOWN,p1.x,p1.y)
            SystemClock.sleep(ViewConfiguration.getLongPressTimeout()+200L)
            screenTap(now,MotionEvent.ACTION_UP,p1.x,p1.y)
            waitUntil("Удержание не включило выбор") {
                var shown=false
                screen.onActivity { shown=it.views().filterIsInstance<TextView>().any { v -> v.text.toString()=="Выбрано · 1" } }
                shown
            }
            tap(p2)
            waitUntil("Не выбраны две карточки") {
                var shown=false
                screen.onActivity { shown=it.views().filterIsInstance<TextView>().any { v -> v.text.toString()=="Выбрано · 2" } }
                shown
            }
            screen.onActivity { it.click("Переместить выбранные в папку") }
            pressSheet("$rootName / $targetName")
            waitUntil("Обе заметки не перемещены") {
                db.cards().filter { it.id==a || it.id==b }.all { it.parent==target }
            }
            assertEquals("А",db.read(a)!!.body); assertEquals("Б",db.read(b)!!.body)
        }
    }

    @Test fun recolorOnGradientTwiceAndDisplayChecklistInk() {
        val folder=uid(); val id=uid(); val name="Список "+id.take(6)
        db.create(Note(folder,"Цветной список","",0),"",true)
        db.create(Note(id,name,"☐ Чай\n☐ Хлеб",0),folder)
        db.patch(listOf(id)) { ContentValues().apply {
            put("style",org.json.JSONObject().put("bg",Color.WHITE).put("end",Color.LTGRAY).put("preview",2).toString())
        } }
        ActivityScenario.launch<Editor>(Intent(context,Editor::class.java).putExtra("id",id)).use { screen ->
            idle()
            screen.onActivity { it.body().setSelection(2,5); it.click("Цвет текста") }
            pressSheet("#DE4438")
            screen.onActivity {
                assertEquals(2,it.body().selectionStart); assertEquals(5,it.body().selectionEnd)
                it.click("Цвет текста")
            }
            pressSheet("#305BD8")
            screen.onActivity {
                val field=it.body(); val span=field.text.getSpans(2,5,android.text.style.ForegroundColorSpan::class.java).single()
                assertEquals(Color.parseColor("#305BD8"),span.foregroundColor)
                assertEquals(2,field.selectionStart); assertEquals(5,field.selectionEnd)
            }
        }
        idle()
        context.settings.edit().putString("folder",folder).remove("open").commit()
        ActivityScenario.launch<Home>(Intent(context,Home::class.java)).use { screen ->
            waitUntil("Цвет чек-листа не показан на карточке") {
                var found=false
                screen.onActivity { home ->
                    val preview=home.views().filterIsInstance<TextView>().firstOrNull { it.text.toString()=="☐ Чай\n☐ Хлеб" }?.text as? android.text.Spanned
                    found=preview?.getSpans(2,5,android.text.style.ForegroundColorSpan::class.java)?.any {
                        it.foregroundColor==Color.parseColor("#305BD8")
                    } == true
                }
                found
            }
        }
    }

    @Test fun titleImageFromGalleryPersistsWithoutChangingBackground() {
        val folder=uid(); val id=uid(); val name="Ярлык "+id.take(6)
        db.create(Note(folder,"Ярлыки","",0),"",true)
        db.create(Note(id,name,"Текст",1),folder)
        val file=File(context.cacheDir,uid()+".png")
        val bitmap=Bitmap.createBitmap(96,96,Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(Color.BLUE)
        file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG,100,it) }
        val result=Instrumentation.ActivityResult(Activity.RESULT_OK,Intent().setData(Uri.fromFile(file)))
        val filter=IntentFilter(if (Build.VERSION.SDK_INT>=33) MediaStore.ACTION_PICK_IMAGES else Intent.ACTION_OPEN_DOCUMENT)
        filter.addDataType("image/*"); filter.addCategory(Intent.CATEGORY_OPENABLE)
        val monitor=device.addMonitor(filter,result,true)
        try {
            ActivityScenario.launch<Editor>(Intent(context,Editor::class.java).putExtra("id",id)).use { screen ->
                idle(); screen.onActivity { it.click("Действия с заметкой") }
                pressSheet("Картинка заголовка"); pressSheet("Выбрать картинку")
                waitUntil("Ярлык не записан") { db.cards().first { it.id==id }.style.json().has("titlePhoto") }
                val key=db.cards().first { it.id==id }.style.json().getString("titlePhoto")
                assertFalse(db.cards().first { it.id==id }.style.json().has("photo"))
                assertNotNull(context.bitmap(key,96)); file.delete()
                screen.recreate()
                waitUntil("Нет изображения рядом с названием") {
                    var found=false
                    screen.onActivity { editor ->
                        found=editor.views().filterIsInstance<EditText>().single { it.hint=="Название" }.compoundDrawables[0]!=null
                    }
                    found
                }
            }
            context.settings.edit().putString("folder",folder).remove("open").commit()
            ActivityScenario.launch<Home>(Intent(context,Home::class.java)).use { screen ->
                waitUntil("На карточке нет ярлыка") {
                    var shown=false
                    screen.onActivity { home ->
                        shown=home.views().filterIsInstance<ImageView>().any { it.contentDescription=="Картинка заголовка · $name" && it.drawable!=null }
                    }
                    shown
                }
                screen.onActivity { it.click("Действия · $name") }
                pressSheet("Картинка заголовка"); pressSheet("Убрать картинку")
                waitUntil("Ярлык не удалён") { !db.cards().first { it.id==id }.style.json().has("titlePhoto") }
                assertEquals("Текст",db.read(id)!!.body)
                assertEquals(1,db.read(id)!!.color)
            }
        } finally { device.removeMonitor(monitor); file.delete() }
    }

    @Test fun previewInkSurvivesTagExpansionAndChecklistFiltering() {
        val body="☐ "+OBJECT+" чай\nобычный\n☐ хлеб"
        val marks=org.json.JSONArray().put(org.json.JSONObject().put("k","photo").put("name","Фото").put("a",2).put("b",3))
            .put(org.json.JSONObject().put("k","ink").put("v",Color.RED).put("a",4).put("b",7)).toString()
        val preview=Documents.checkLines(Documents.styledPreview(body,marks)) as android.text.Spanned
        assertEquals("☐ ▧ Фото чай\n☐ хлеб",preview.toString())
        val ink=preview.getSpans(0,preview.length,android.text.style.ForegroundColorSpan::class.java).single()
        assertEquals(Color.RED,ink.foregroundColor)
        assertEquals("чай",preview.subSequence(preview.getSpanStart(ink),preview.getSpanEnd(ink)).toString())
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
