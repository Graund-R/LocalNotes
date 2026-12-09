package ru.graund.localnotes

import android.content.Context
import android.content.Intent
import android.os.SystemClock
import android.util.Log
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID
import java.util.concurrent.TimeUnit

@RunWith(AndroidJUnit4::class)
class NotesTest {
    private val context get() = ApplicationProvider.getApplicationContext<Context>()
    @Test fun savesLargeDocumentsAndFindsTextAcrossChunks() {
        val name = "bench-${UUID.randomUUID()}.db"
        val store = Notes(context,name)
        try {
            for (size in listOf(10_000,100_000,1_000_000)) {
                val body = "я".repeat(size)
                val note = Note("n$size","Дневник",body,2)
                val start = SystemClock.elapsedRealtimeNanos()
                store.save(note)
                val saved = SystemClock.elapsedRealtimeNanos()
                assertEquals(note,store.read(note.id))
                val loaded = SystemClock.elapsedRealtimeNanos()
                Log.i("LocalNotesBench","chars=$size saveMs=${(saved-start)/1e6} openMs=${(loaded-saved)/1e6}")
            }
            val mixed = "а".repeat(Notes.CHUNK-2) + "доПосле🌿" + "я".repeat(Notes.CHUNK-10) + "🌿"
            val note = Note("mixed","Поиск",mixed,3)
            store.save(note)
            assertEquals(note,store.read(note.id))
            assertEquals(listOf("mixed"),store.cards("ДОПОСЛЕ").map { it.id })
            store.save(note.copy(body=""))
            assertEquals("",store.read("mixed")?.body)
            for (i in 1..1000) store.save(Note("c$i","Запись $i","Текст $i",0))
            val begin = SystemClock.elapsedRealtime()
            assertEquals(1004,store.cards().size)
            Log.i("LocalNotesBench","cards=1004 listMs=${SystemClock.elapsedRealtime()-begin}")
        } finally { store.close(); context.deleteDatabase(name) }
    }

    private fun findBody(v: View): EditText? {
        if (v is EditText && v.hint == "Начните писать…") return v
        if (v is ViewGroup) for (i in 0 until v.childCount) findBody(v.getChildAt(i))?.let { return it }
        return null
    }
    private fun drainIo() {
        Notes.io.submit {}.get(10,TimeUnit.SECONDS)
        androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().waitForIdleSync()
    }
    @Test fun editSurvivesRecreationAndSelectionReplacement() {
        val id = UUID.randomUUID().toString()
        ActivityScenario.launch<Editor>(Intent(context,Editor::class.java).putExtra("id",id)).use { screen ->
            drainIo()
            screen.onActivity {
                val body = findBody(it.window.decorView)!!
                body.setText("Раз два три"); body.setSelection(4,7)
                body.text.replace(body.selectionStart,body.selectionEnd,"пять")
            }
            screen.recreate()
            drainIo()
            screen.onActivity { assertEquals("Раз пять три",findBody(it.window.decorView)!!.text.toString()) }
        }
        drainIo()
        assertEquals("Раз пять три",Notes.get(context).read(id)?.body)
    }
}
