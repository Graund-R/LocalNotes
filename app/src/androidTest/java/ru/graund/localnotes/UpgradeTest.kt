package ru.graund.localnotes

import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.TimeUnit

@RunWith(AndroidJUnit4::class)
class UpgradeTest {
    private val context get() = ApplicationProvider.getApplicationContext<Context>()
    private fun database(test: (Notes) -> Unit) {
        val name = uid()+".db"
        val store = Notes(context,name)
        try { test(store) } finally { store.close(); context.deleteDatabase(name) }
    }
    @Test fun upgradeFromFirstReleaseAndUndoChanges() = database { db ->
        context.openOrCreateDatabase(db.databaseName,0,null).use { sql ->
            sql.execSQL("CREATE TABLE notes (id TEXT PRIMARY KEY,title TEXT NOT NULL,preview TEXT NOT NULL,color INTEGER NOT NULL,changed INTEGER NOT NULL)")
            sql.execSQL("CREATE TABLE chunks (note TEXT REFERENCES notes(id) ON DELETE CASCADE,pos INTEGER,text TEXT NOT NULL,PRIMARY KEY(note,pos))")
            sql.execSQL("INSERT INTO notes VALUES('v1','Старая','Привет',3,41)")
            sql.execSQL("INSERT INTO chunks VALUES('v1',0,'Привет 🌿')")
            sql.version=1
        }
        val original = Note("v1","Старая","Привет 🌿",3)
        assertEquals(original,db.read("v1"))
        assertEquals(41L,db.cards().single().created)
        db.create(Note("root","Папка","",0),"",true)
        db.create(Note("child","Внутри","",0),"root",true)
        assertTrue(runCatching { db.move(listOf("root"),"child") }.isFailure)
        db.move(listOf("v1"),"child")
        val archived = db.changeState(listOf("v1"),ARCHIVE)
        assertTrue(db.cards().none { it.id=="v1" })
        val trashed = db.changeState(listOf("v1"),TRASH)
        fun status() = db.cards(includeAll=true).first { it.id=="v1" }.state
        assertEquals(TRASH,status())
        trashed(); assertEquals(ARCHIVE,status())
        archived(); assertEquals(NORMAL,status())
        val remove = db.changeState(listOf("root"),TRASH)
        assertFalse(availableParent("child",db.cards(includeAll=true).associateBy { it.id }))
        remove()
        assertEquals(original,db.read("v1"))
        db.save(original.copy(body="Правка"))
        assertEquals(original,db.version("v1",db.versions("v1").first().first))
    }

    @Test fun backupRoundTripAndFailedRestore() = database { db ->
        val file = File(context.cacheDir,uid()+".zip")
        try {
            val uri = Uri.fromFile(file)
            val note = Note("n","Тест",OBJECT,2,"""[{"k":"block","name":"Блок","body":"Скрыто","a":0,"b":1,"id":"b"}]""")
            db.create(Note("f","Папка","",1),"",true)
            db.create(note,"f")
            assertEquals("n",db.cards("скрыто").single().id)
            Backup.export(context,db,uri,false)
            db.save(note.copy(body="Изменено",marks=""))
            val undo = Backup.restore(context,db,uri)
            assertEquals(note,db.read("n"))
            assertEquals("f",db.cards().first { it.id=="n" }.parent)
            undo()
            assertEquals("Изменено",db.read("n")!!.body)
            file.writeText("broken")
            assertTrue(runCatching { Backup.restore(context,db,uri) }.isFailure)
            assertEquals("Изменено",db.read("n")!!.body)
        } finally { file.delete() }
    }

    private fun idle() {
        repeat(2) {
            Notes.io.submit {}.get(10,TimeUnit.SECONDS)
            InstrumentationRegistry.getInstrumentation().waitForIdleSync()
        }
    }
    private fun views(v: View): List<View> = buildList {
        add(v)
        if (v is ViewGroup) for (i in 0 until v.childCount) addAll(views(v.getChildAt(i)))
    }
    @Test fun darkHomeAndUndoBanner() {
        context.settings.edit().clear().putInt("theme",2).commit()
        val db = Notes.get(context)
        val note = Note(uid(),"Демо","Пример текста",2)
        db.save(note)
        ActivityScenario.launch<Home>(Intent(context,Home::class.java)).use { screen ->
            idle()
            screen.onActivity { home ->
                assertTrue(home.dark)
                assertTrue(Color.luminance(home.paper)<0.1)
                val rv = views(home.window.decorView).filterIsInstance<androidx.recyclerview.widget.RecyclerView>().single()
                assertTrue(rv.layoutManager is androidx.recyclerview.widget.StaggeredGridLayoutManager)
                home.mutate("В архиве",{ changeState(listOf(note.id),ARCHIVE) })
            }
            idle()
            screen.onActivity { home ->
                val undo = views(home.window.decorView).filterIsInstance<TextView>().first { it.text.toString()=="Отменить" }
                undo.performClick()
            }
            idle()
            assertTrue(db.cards().any { it.id==note.id })
        }
        context.settings.edit().clear().commit()
    }

    @Test fun collapsedBlockAndLargeInternalCopySurviveReopen() {
        val db = Notes.get(context)
        val note = Note(uid(),"Скрытое","А"+OBJECT+"Б",1,
            """[{"k":"block","name":"Раздел","body":"Найди меня","a":1,"b":2,"id":"b"}]""")
        db.save(note)
        val intent = Intent(context,Editor::class.java).putExtra("id",note.id)
        ActivityScenario.launch<Editor>(intent).use { screen ->
            idle()
            screen.onActivity { editor ->
                val field = views(editor.window.decorView).filterIsInstance<Writing>().single()
                assertEquals(1,field.text.getSpans(0,field.length(),Tag::class.java).size)
                field.append("Я".repeat(100001))
                field.setSelection(3,field.length())
                assertTrue(field.onTextContextMenuItem(android.R.id.cut))
                assertEquals(3,field.length())
                field.setSelection(3)
                field.pasteCopy()
                assertEquals(100004,field.length())
            }
            screen.recreate()
            idle()
            screen.onActivity { editor ->
                val field = views(editor.window.decorView).filterIsInstance<Writing>().single()
                assertEquals(100004,field.length())
                assertEquals(1,field.text.getSpans(0,field.length(),Tag::class.java).size)
            }
        }
        idle()
        assertTrue(db.cards("найди меня").any { it.id==note.id })
        context.settings.edit().remove("open").commit()
    }
}
