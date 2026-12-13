package ru.graund.localnotes

import android.content.ContentValues
import android.database.sqlite.SQLiteDatabase
import android.database.DatabaseUtils
import java.util.UUID

internal const val NORMAL = 0
internal const val ARCHIVE = 1
internal const val TRASH = 2
internal const val PURGE = 3
internal const val TEMPLATE = 4
internal data class Card(
    val id: String, val title: String, val preview: String, val color: Int, val changed: Long,
    val parent: String = "", val folder: Boolean = false, val state: Int = 0,
    val pinned: Boolean = false, val rank: Long = 0, val tags: String = "", val style: String = "",
    val created: Long = changed, val previous: Int = 0, val elements: String = ""
)
internal data class Note(val id: String, val title: String, val body: String, val color: Int, val marks: String = "")
internal fun uid() = UUID.randomUUID().toString()

internal fun SQLiteDatabase.upgradeCatalog() {
    for (field in listOf("parent TEXT DEFAULT ''","folder INTEGER DEFAULT 0","state INTEGER DEFAULT 0",
        "pinned INTEGER DEFAULT 0","rank INTEGER DEFAULT 0","tags TEXT DEFAULT ''","style TEXT DEFAULT ''",
        "created INTEGER DEFAULT 0","previous INTEGER DEFAULT 0","elements TEXT DEFAULT ''")) {
        execSQL("ALTER TABLE notes ADD COLUMN $field NOT NULL")
    }
    execSQL("UPDATE notes SET created=changed,rank=-changed")
    execSQL("CREATE TABLE deletion(id TEXT PRIMARY KEY,due INTEGER)")
    execSQL("CREATE INDEX location ON notes(parent,state,rank)")
    execSQL("CREATE TABLE marks(note TEXT REFERENCES notes(id) ON DELETE CASCADE,pos INTEGER,text TEXT NOT NULL,PRIMARY KEY(note,pos))")
    execSQL("CREATE TABLE history(version INTEGER PRIMARY KEY AUTOINCREMENT,note TEXT REFERENCES notes(id) ON DELETE CASCADE,stamp INTEGER,title TEXT,color INTEGER)")
    execSQL("CREATE TABLE revisions(version INTEGER REFERENCES history(version) ON DELETE CASCADE,kind TEXT,pos INTEGER,text TEXT NOT NULL,PRIMARY KEY(version,kind,pos))")
}
internal inline fun <T> SQLiteDatabase.atomic(block: SQLiteDatabase.() -> T): T {
    beginTransaction()
    try { return block().also { setTransactionSuccessful() } } finally { endTransaction() }
}

internal fun Notes.patch(ids: Collection<String>, changes: (Card) -> ContentValues): () -> Unit {
    val db = writableDatabase
    val undo = db.atomic {
        val records = cards(includeAll = true).associateBy { it.id }
        ids.distinct().associateWith { id ->
            val card = requireNotNull(records[id])
            val values = changes(card)
            val old = ContentValues()
            rawQuery("SELECT * FROM notes WHERE id=?",arrayOf(id)).use { cursor ->
                check(cursor.moveToFirst())
                for (key in values.keySet()) {
                    val index = cursor.getColumnIndexOrThrow(key)
                    old.put(key,cursor.getString(index))
                }
            }
            if (values.getAsInteger("state") == PURGE) {
                execSQL("INSERT OR REPLACE INTO deletion VALUES(?,?)",arrayOf(id,System.currentTimeMillis()+10000))
            }
            update("notes",values,"id=?",arrayOf(id))
            old
        }
    }
    return { db.atomic { undo.forEach { (id,values) -> update("notes",values,"id=?",arrayOf(id)) } } }
}

internal fun descendants(records: List<Card>, roots: Collection<String>): Set<String> {
    val children = records.groupBy { it.parent }
    val seen = roots.toMutableSet()
    val queue = ArrayDeque(roots)
    while (queue.isNotEmpty()) {
        for (c in children[queue.removeFirst()].orEmpty()) if (seen.add(c.id)) queue.addLast(c.id)
    }
    return seen
}
internal fun Notes.changeState(ids: Collection<String>, target: Int): () -> Unit {
    val records = cards(includeAll = true)
    val map = records.associateBy { it.id }
    val affected = if (target == PURGE) descendants(records,ids) else ids.toSet()
    val undo = patch(affected) { card ->
        ContentValues().apply {
            val state = if (target == NORMAL && card.state == TRASH) card.previous else target
            if (target == TRASH) put("previous",card.state)
            put("state",state)
            if (target == NORMAL && !availableParent(card.parent,map)) put("parent","")
        }
    }
    if (target == PURGE) {
        android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
            Notes.io.execute { purge() }
        }, 10500)
    }
    return undo
}
internal fun availableParent(parent: String, map: Map<String,Card>): Boolean {
    var id = parent
    val visited = hashSetOf<String>()
    while (id.isNotEmpty()) {
        val card = map[id] ?: return false
        if (!visited.add(id) || card.state != NORMAL || !card.folder) return false
        id = card.parent
    }
    return true
}
internal fun Notes.purge() {
    writableDatabase.delete("notes","state=3 AND id IN (SELECT id FROM deletion WHERE due<=?)",arrayOf(System.currentTimeMillis().toString()))
    writableDatabase.execSQL("DELETE FROM deletion WHERE id NOT IN (SELECT id FROM notes WHERE state=3)")
}
internal fun Notes.move(ids: Collection<String>, parent: String): () -> Unit {
    val all = cards(includeAll = true)
    require(parent !in descendants(all,ids) && availableParent(parent,all.associateBy { it.id })) { "Нельзя переместить папку внутрь себя" }
    return patch(ids) { ContentValues().apply { put("parent",parent) } }
}
internal fun Notes.create(note: Note, parent: String, folder: Boolean = false, original: Card? = null): () -> Unit {
    writableDatabase.atomic {
        save(note)
        val attrs = ContentValues().apply {
            put("parent",parent); put("folder",folder)
            if (original != null) { put("style",original.style); put("tags",original.tags) }
        }
        update("notes",attrs,"id=?",arrayOf(note.id))
    }
    return {
        writableDatabase.atomic {
            val current = read(note.id)
            if (current != null) {
                update("notes",ContentValues().apply { put("parent",parent) },"parent=?",arrayOf(note.id))
                if (current==note) delete("notes","id=?",arrayOf(note.id))
                else update("notes",ContentValues().apply { put("state",TRASH) },"id=?",arrayOf(note.id))
            }
        }
    }
}
internal fun Notes.versions(id: String): List<Pair<Long,Long>> = buildList {
    readableDatabase.rawQuery("SELECT version,stamp FROM history WHERE note=? ORDER BY version DESC",arrayOf(id)).use {
        while (it.moveToNext()) add(it.getLong(0) to it.getLong(1))
    }
}
internal fun Notes.version(id: String, version: Long): Note {
    val db = readableDatabase
    fun load(kind: String) = buildString {
        db.rawQuery("SELECT text FROM revisions WHERE version=? AND kind=? ORDER BY pos",arrayOf(version.toString(),kind)).use {
            while (it.moveToNext()) append(it.getString(0))
        }
    }
    return db.rawQuery("SELECT title,color FROM history WHERE version=? AND note=?",arrayOf(version.toString(),id)).use {
        check(it.moveToFirst())
        Note(id,it.getString(0),load("chunks"),it.getInt(1),load("marks"))
    }
}
internal fun SQLiteDatabase.snapshot(id: String, force: Boolean) {
    if (!force && DatabaseUtils.longForQuery(this,"SELECT coalesce(max(stamp),0) FROM history WHERE note=?",arrayOf(id)) > System.currentTimeMillis()-60000) return
    execSQL("INSERT INTO history(note,stamp,title,color) SELECT id,?,title,color FROM notes WHERE id=?",arrayOf(System.currentTimeMillis(),id))
    val v = DatabaseUtils.longForQuery(this,"SELECT last_insert_rowid()",null)
    for (kind in listOf("chunks","marks")) execSQL("INSERT INTO revisions SELECT ?,?,pos,text FROM $kind WHERE note=?",arrayOf(v,kind,id))
    execSQL("DELETE FROM history WHERE note=? AND version NOT IN (SELECT version FROM history WHERE note=? ORDER BY version DESC LIMIT 10)",arrayOf(id,id))
}
