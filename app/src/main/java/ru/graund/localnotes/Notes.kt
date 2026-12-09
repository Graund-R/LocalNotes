package ru.graund.localnotes

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import java.util.concurrent.Executors

internal data class Card(val id: String, val title: String, val preview: String, val color: Int, val changed: Long)
internal data class Note(val id: String, val title: String, val body: String, val color: Int)

internal class Notes(context: Context, dbName: String = "localnotes.db") : SQLiteOpenHelper(context, dbName, null, 1) {
    companion object {
        const val CHUNK = 32768
        val io = Executors.newSingleThreadExecutor()
        @Volatile private var instance: Notes? = null
        fun get(context: Context): Notes = instance ?: synchronized(this) {
            instance ?: Notes(context.applicationContext).also { instance = it }
        }
    }

    override fun onConfigure(db: SQLiteDatabase) { db.setForeignKeyConstraintsEnabled(true) }
    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE notes (id TEXT PRIMARY KEY, title TEXT NOT NULL, preview TEXT NOT NULL, color INTEGER NOT NULL, changed INTEGER NOT NULL)")
        db.execSQL("CREATE INDEX notes_by_time ON notes(changed DESC, id)")
        db.execSQL("CREATE TABLE chunks (note TEXT REFERENCES notes(id) ON DELETE CASCADE, pos INTEGER, text TEXT NOT NULL, PRIMARY KEY(note,pos))")
    }
    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        error("Нет миграции базы с версии $oldVersion на $newVersion")
    }

    fun save(note: Note) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            val values = ContentValues().apply {
                put("id", note.id); put("title", note.title)
                put("preview", note.body.take(180)); put("color", note.color)
                put("changed", System.currentTimeMillis())
            }
            if (db.update("notes", values, "id=?", arrayOf(note.id)) == 0) db.insertOrThrow("notes", null, values)
            db.delete("chunks", "note=?", arrayOf(note.id))
            db.compileStatement("INSERT INTO chunks(note,pos,text) VALUES(?,?,?)").use { insert ->
                insert.bindString(1, note.id)
                var start = 0
                var part = 0L
                while (start < note.body.length) {
                    var end = (start + CHUNK).coerceAtMost(note.body.length)
                    if (end < note.body.length && Character.isHighSurrogate(note.body[end - 1])) end--
                    insert.bindLong(2, part++)
                    insert.bindString(3, note.body.substring(start, end))
                    insert.executeInsert()
                    start = end
                }
            }
            db.setTransactionSuccessful()
        } finally { db.endTransaction() }
    }

    private fun parts(id: String) = readableDatabase.rawQuery("SELECT text FROM chunks WHERE note=? ORDER BY pos", arrayOf(id))
    fun read(id: String): Note? {
        return readableDatabase.rawQuery("SELECT title,color FROM notes WHERE id=?", arrayOf(id)).use { meta ->
            if (!meta.moveToFirst()) return null
            val body = buildString { parts(id).use { while (it.moveToNext()) append(it.getString(0)) } }
            Note(id, meta.getString(0), body, meta.getInt(1))
        }
    }

    private fun containsText(id: String, query: String): Boolean {
        var tail = ""
        parts(id).use {
            while (it.moveToNext()) {
                val window = tail + it.getString(0)
                if (window.contains(query, ignoreCase = true)) return true
                tail = window.takeLast(query.length - 1)
            }
        }
        return false
    }

    fun cards(query: String = "", cancelled: () -> Boolean = { false }): List<Card> = buildList {
        readableDatabase.rawQuery("SELECT id,title,preview,color,changed FROM notes ORDER BY changed DESC,id", null).use {
            while (!cancelled() && it.moveToNext()) {
                val card = Card(it.getString(0), it.getString(1), it.getString(2), it.getInt(3), it.getLong(4))
                if (query.isEmpty() || card.title.contains(query, true) || card.preview.contains(query, true) || containsText(card.id, query)) add(card)
            }
        }
    }
}
