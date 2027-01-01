package ru.graund.localnotes

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import java.util.concurrent.Executors

internal class Notes(context: Context, dbName: String = "localnotes.db") : SQLiteOpenHelper(context, dbName, null, 2) {
    private val appContext=context.applicationContext
    private val primary=dbName=="localnotes.db"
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
        db.upgradeCatalog()
    }
    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) db.upgradeCatalog()
    }

    fun save(note: Note, parent: String = "", forceHistory: Boolean = false) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            val values = ContentValues().apply {
                put("id", note.id); put("title", note.title)
                put("preview", Documents.preview(note)); put("elements",Documents.elements(note)); put("color", note.color)
                put("changed", System.currentTimeMillis())
            }
            val exists = android.database.DatabaseUtils.longForQuery(db,"SELECT count(*) FROM notes WHERE id=?",arrayOf(note.id)) > 0
            if (exists) {
                db.snapshot(note.id,forceHistory)
                db.update("notes",values,"id=?",arrayOf(note.id))
            } else {
                values.put("created",System.currentTimeMillis())
                values.put("rank",-System.currentTimeMillis())
                values.put("parent",parent)
                values.put("style","{\"titleDefault\":true}")
                db.insertOrThrow("notes",null,values)
            }
            fun write(table: String,text: String) {
                db.delete(table, "note=?", arrayOf(note.id))
                db.compileStatement("INSERT INTO $table(note,pos,text) VALUES(?,?,?)").use { insert ->
                    insert.bindString(1, note.id)
                    var start = 0
                    var part = 0L
                    while (start < text.length) {
                        var end = (start + CHUNK).coerceAtMost(text.length)
                        if (end < text.length && Character.isHighSurrogate(text[end - 1])) end--
                        insert.bindLong(2, part++)
                        insert.bindString(3, text.substring(start, end))
                        insert.executeInsert()
                        start = end
                    }
                }
            }
            write("chunks",note.body)
            write("marks",note.marks)
            db.setTransactionSuccessful()
        } finally { db.endTransaction() }
        if (primary) ExternalBackups.changed(appContext)
    }

    private fun parts(id: String, table: String = "chunks") = readableDatabase.rawQuery("SELECT text FROM $table WHERE note=? ORDER BY pos", arrayOf(id))
    fun readStyledPreview(id: String): CharSequence {
        val body=readableDatabase.rawQuery("SELECT text FROM chunks WHERE note=? ORDER BY pos LIMIT 1",arrayOf(id)).use {
            if (it.moveToFirst()) it.getString(0) else ""
        }
        val marks=buildString { parts(id,"marks").use { while (it.moveToNext()) append(it.getString(0)) } }
        return Documents.styledPreview(body,marks)
    }
    fun read(id: String): Note? {
        return readableDatabase.rawQuery("SELECT title,color FROM notes WHERE id=?", arrayOf(id)).use { meta ->
            if (!meta.moveToFirst()) return null
            val body = buildString { parts(id).use { while (it.moveToNext()) append(it.getString(0)) } }
            val marks = buildString { parts(id,"marks").use { while (it.moveToNext()) append(it.getString(0)) } }
            Note(id, meta.getString(0), body, meta.getInt(1),marks)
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

    fun cards(query: String = "", includeAll: Boolean = false, cancelled: () -> Boolean = { false }): List<Card> = buildList {
        readableDatabase.rawQuery("SELECT * FROM notes ORDER BY changed DESC,id", null).use {
            while (!cancelled() && it.moveToNext()) {
                val card = Card(it.getString(0), it.getString(1), it.getString(2), it.getInt(3), it.getLong(4),
                    it.getString(5),it.getInt(6)!=0,it.getInt(7),it.getInt(8)!=0,it.getLong(9),
                    it.getString(10),it.getString(11),it.getLong(12),it.getInt(13),it.getString(14))
                if (!includeAll && card.state != NORMAL) continue
                if (query.isEmpty() || card.title.contains(query, true) || card.tags.contains(query,true) || card.preview.contains(query, true) || containsText(card.id, query) || (card.elements.contains("block") && Documents.plain(read(card.id)!!).contains(query,true))) add(card)
            }
        }
    }
}
