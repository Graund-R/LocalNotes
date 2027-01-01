package ru.graund.localnotes

import android.app.Activity
import android.app.Instrumentation
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.TextView
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.Assert.*
import org.junit.runner.RunWith
import java.io.File
import java.io.OutputStream
import java.util.concurrent.TimeUnit

@RunWith(AndroidJUnit4::class)
class ExternalBackupTest {
    private val context get()=ApplicationProvider.getApplicationContext<Context>()
    @Before fun init() { ExternalBackups.prefs(context).edit().clear().commit() }
    @After fun reset() { runCatching { ExternalBackups.enable(context,false) }; ExternalBackups.prefs(context).edit().clear().commit() }
    private fun withStore(run:(Notes,File)->Unit) {
        val name=uid()+".db";val store=Notes(context,name);val folder=File(context.cacheDir,uid()).apply { mkdirs() }
        try { run(store,folder) } finally { store.close();context.deleteDatabase(name);folder.deleteRecursively() }
    }
    private class FakeFolder(val root: File) : BackupDestination {
        var corruptWrite=false
        override val location="Тестовая локальная папка"
        override fun create(name:String): BackupDestination.Document {
            val f=File(root,name);check(f.createNewFile());return document(f)
        }
        private fun document(f:File)=BackupDestination.Document(Uri.fromFile(f).toString(),f.name,f.length())
        private fun file(doc:BackupDestination.Document)=File(Uri.parse(doc.uri).path!!)
        override fun output(document: BackupDestination.Document): OutputStream {
            if(!corruptWrite) return file(document).outputStream()
            return object:OutputStream(){ override fun write(b:Int){};override fun write(bytes:ByteArray,off:Int,len:Int){} }
        }
        override fun input(document: BackupDestination.Document)=file(document).inputStream()
        override fun remove(document: BackupDestination.Document)=file(document).delete()
        override fun list()=root.listFiles().orEmpty().filter { it.isFile }.map(::document)
    }
    @Test fun oldZipAndNewVerifiedCopyRestoreFoldersPhotosAndColors() = withStore { db,folder ->
        val key=uid();val photo=context.photoFile(key)
        val bitmap=Bitmap.createBitmap(20,20,Bitmap.Config.ARGB_8888);bitmap.eraseColor(Color.BLUE)
        photo.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG,100,it) }
        try {
            val root=Note(uid(),"Папка","",1);db.create(root,"",true)
            val marks=org.json.JSONArray().put(org.json.JSONObject().put("k","photo").put("id",uid()).put("file",key).put("a",0).put("b",1))
                .put(org.json.JSONObject().put("k","ink").put("v",Color.RED).put("a",1).put("b",4)).toString()
            val n=Note(uid(),"Ярлык",OBJECT+"чай",2,marks);db.create(n,root.id)
            db.patch(listOf(n.id)) { ContentValues().apply { put("style",org.json.JSONObject().put("titlePhoto",key).put("bg",Color.YELLOW).toString()) } }
            val old=File(folder,"LocalNotes-old.zip")
            // v0.2.5 export entry point and ZIP v2 format are unchanged.
            Backup.export(context,db,Uri.fromFile(old),false)
            assertEquals(2,Backup.inspect(context,Uri.fromFile(old)).notes)
            val copy=ExternalBackups.writeTo(context,db,FakeFolder(folder),false)
            val uri=Uri.parse(copy.document.uri);assertTrue(File(uri.path!!).isFile);assertTrue(copy.sha.length==64)
            db.save(n.copy(body="Новая запись",marks=""));Backup.restore(context,db,Uri.fromFile(old));assertEquals(n,db.read(n.id))
            db.save(n.copy(body="Изменено снова",marks=""));Backup.restore(context,db,uri)
            assertEquals(n,db.read(n.id));val card=db.cards().first { it.id==n.id };assertEquals(root.id,card.parent);assertEquals(key,card.style.json().getString("titlePhoto"));assertNotNull(context.bitmap(key,20))
            val broken=File(folder,"broken.zip").apply { writeText("not a zip") }
            assertTrue(runCatching { Backup.restore(context,db,Uri.fromFile(broken)) }.isFailure);assertEquals(n,db.read(n.id))
        } finally { photo.delete() }
    }
    @Test fun incompleteCopyIsRejectedAndPreviousFileSurvives() = withStore { db,folder ->
        db.save(Note(uid(),"Данные","Текст",0)); val fake=FakeFolder(folder)
        val first=ExternalBackups.writeTo(context,db,fake,false);val file=File(Uri.parse(first.document.uri).path!!);val original=file.readBytes()
        fake.corruptWrite=true
        assertTrue(runCatching { ExternalBackups.writeTo(context,db,fake,false) }.isFailure)
        assertEquals(1,folder.listFiles()!!.size);assertArrayEquals(original,file.readBytes())
    }
    @Test fun autoOptInPendingAndOwnedRetention() = withStore { db,folder ->
        val prefs=ExternalBackups.prefs(context);val fake=FakeFolder(folder)
        db.save(Note(uid(),"Данные","Текст",0));prefs.edit().putBoolean("pending",true).commit()
        assertNull(ExternalBackups.write(context,db,true,fake));assertEquals(0,folder.listFiles()!!.size)
        assertTrue(runCatching { ExternalBackups.enable(context,true) }.isFailure)
        prefs.edit().putBoolean("auto",true).putBoolean("pending",true).commit()
        val unrelated=File(folder,"LocalNotes-auto-foreign.zip").apply { writeText("foreign") }
        val manual=ExternalBackups.write(context,db,false,fake)!!
        for(i in 0..10) {
            prefs.edit().putBoolean("pending",true).commit()
            val result=ExternalBackups.write(context,db,true,fake);assertNotNull(result);assertFalse(prefs.getBoolean("pending",true))
        }
        assertEquals(9,folder.listFiles()!!.count { it.name.startsWith("LocalNotes-auto-") })
        assertEquals("foreign",unrelated.readText());assertTrue(File(Uri.parse(manual.document.uri).path!!).exists())
        assertNull(ExternalBackups.write(context,db,true,fake));assertEquals(64,prefs.getString("lastSha","")!!.length)
        assertTrue(ExternalBackups.verifyLast(context,fake).contains("повторно проверен"))
        val last=File(Uri.parse(prefs.getString("lastUri",null)).path!!);last.delete()
        assertTrue(runCatching { ExternalBackups.verifyLast(context,fake) }.isFailure)
        assertTrue(prefs.getString("error","")!!.contains("не найден"))
        assertTrue(File(Uri.parse(manual.document.uri).path!!).exists())
    }
    @Test fun missingReferencedPhotoRejectsCopyBeforeWritingAndPreservesPrevious() = withStore { db,folder ->
        val note=Note(uid(),"Данные","Текст",0)
        db.save(note)
        val fake=FakeFolder(folder)
        val first=ExternalBackups.writeTo(context,db,fake,false)
        val previous=File(Uri.parse(first.document.uri).path!!)
        val original=previous.readBytes()
        val key=uid()
        val missing=note.copy(body=OBJECT,marks=org.json.JSONArray().put(org.json.JSONObject().put("k","photo").put("id",uid()).put("file",key).put("a",0).put("b",1)).toString())
        db.save(missing,forceHistory=true)
        assertTrue(runCatching { ExternalBackups.writeTo(context,db,fake,false) }.isFailure)
        assertEquals(1,folder.listFiles()!!.size);assertArrayEquals(original,previous.readBytes())
        // Missing historical photo must also prevent declaring a restorable copy.
        db.save(note,forceHistory=true)
        assertTrue(runCatching { ExternalBackups.writeTo(context,db,fake,false) }.isFailure)
        assertArrayEquals(original,previous.readBytes())
    }
    @Test fun modifiedOlderAutoFileIsNeverDeleted() = withStore { db,folder ->
        val prefs=ExternalBackups.prefs(context);val fake=FakeFolder(folder)
        db.save(Note(uid(),"Данные","Текст",0))
        prefs.edit().putBoolean("auto",true).putBoolean("pending",true).commit()
        val oldest=ExternalBackups.write(context,db,true,fake)!!
        val foreign=File(Uri.parse(oldest.document.uri).path!!).apply { writeText("replaced independently") }
        repeat(9) {
            prefs.edit().putBoolean("pending",true).commit()
            assertNotNull(ExternalBackups.write(context,db,true,fake))
        }
        assertEquals("replaced independently",foreign.readText())
    }
    @Test fun rejectedOrRevokedFolderDoesNotSetUpOrClaimSuccess() = withStore { db,_ ->
        val cloud=Uri.parse("content://com.example.cloud/tree/documents")
        val local=Uri.parse("content://com.android.externalstorage.documents/tree/primary%3ADocuments%2FLocalNotes")
        val private=Uri.parse("content://com.android.externalstorage.documents/tree/primary%3AAndroid%2Fdata")
        assertFalse(ExternalBackups.localTree(cloud));assertTrue(ExternalBackups.localTree(local));assertFalse(ExternalBackups.localTree(private))
        assertTrue(runCatching { ExternalBackups.choose(context,local,0) }.isFailure)
        assertNull(ExternalBackups.tree(context));assertTrue(ExternalBackups.status(context).contains("не настроены"))
        val n=Note(uid(),"Не терять","Текст",0);db.save(n)
        ExternalBackups.prefs(context).edit().putString("tree",local.toString()).putBoolean("auto",true).putBoolean("pending",true).commit()
        assertTrue(runCatching { ExternalBackups.write(context,db,true) }.isFailure);assertEquals(n,db.read(n.id))
        assertTrue(ExternalBackups.status(context).contains("Нет доступа"));assertNull(ExternalBackups.prefs(context).getString("lastName",null));assertTrue(ExternalBackups.prefs(context).getBoolean("pending",false))
    }
    private fun View.tree():List<View> = buildList { add(this@tree);if(this@tree is ViewGroup) for(i in 0 until childCount) addAll(getChildAt(i).tree()) }
    @Test fun homeShowsRiskAndDeniedPickerDoesNotPretendBackupExists() {
        val inst=InstrumentationRegistry.getInstrumentation()
        context.settings.edit().remove("open").commit()
        val picker=Instrumentation.ActivityResult(Activity.RESULT_OK,Intent().setData(Uri.parse("content://com.android.externalstorage.documents/tree/primary%3ADocuments%2FLocalNotes")))
        val monitor=inst.addMonitor(IntentFilter(Intent.ACTION_OPEN_DOCUMENT_TREE),picker,true)
        try {
            ActivityScenario.launch<Home>(Intent(context,Home::class.java)).use { screen ->
                screen.onActivity { home ->
                    val status=home.window.decorView.tree().filterIsInstance<TextView>().first { it.contentDescription=="Состояние внешних резервных копий" }
                    assertTrue(status.text.toString().contains("внутренние исчезнут"));assertTrue(status.performClick())
                }
                val limit=android.os.SystemClock.elapsedRealtime()+5000
                var clicked=false
                while(!clicked && android.os.SystemClock.elapsedRealtime()<limit) {
                    inst.waitForIdleSync();val root=inst.uiAutomation.rootInActiveWindow
                    clicked=root?.findAccessibilityNodeInfosByText("Выбрать внешнюю папку")?.any { it.performAction(AccessibilityNodeInfo.ACTION_CLICK) }==true
                    if(!clicked) android.os.SystemClock.sleep(80)
                }
                assertTrue(clicked);inst.waitForIdleSync();assertTrue(monitor.hits>0)
                repeat(2) { Notes.io.submit {}.get(10,TimeUnit.SECONDS);inst.waitForIdleSync() }
                assertNull(ExternalBackups.tree(context));assertFalse(ExternalBackups.auto(context))
                screen.onActivity { home -> assertTrue(home.window.decorView.tree().filterIsInstance<TextView>().any { it.text.toString().contains("Внешние копии не настроены") }) }
            }
        } finally { inst.removeMonitor(monitor) }
    }
}
