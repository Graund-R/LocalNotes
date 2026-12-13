package ru.graund.localnotes

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.util.JsonReader
import android.util.JsonWriter
import java.io.*
import java.util.zip.*
import org.json.JSONObject

internal object Backup {
    private val tables = listOf("notes","chunks","marks","history","revisions","deletion")
    fun export(ctx: Context, store: Notes, uri: Uri, textOnly: Boolean) {
        val output = requireNotNull(ctx.contentResolver.openOutputStream(uri,"wt"))
        if (!textOnly) write(ctx,store,output)
        else ZipOutputStream(output.buffered()).use { zip ->
            store.cards(includeAll=true).filter { !it.folder && it.state!=PURGE }.forEachIndexed { index,c ->
                val safe = c.title.take(70).replace(Regex("[^\\p{L}\\p{N} _.-]"),"_")
                zip.putNextEntry(ZipEntry("${index+1} - $safe.txt"))
                zip.write(Documents.plain(requireNotNull(store.read(c.id))).toByteArray())
                zip.closeEntry()
            }
        }
    }
    private fun write(ctx: Context,store: Notes,output: OutputStream) {
        ZipOutputStream(output.buffered()).use { zip ->
            zip.putNextEntry(ZipEntry("localnotes-2.json"))
            val json = JsonWriter(zip.writer())
            json.beginObject().name("settings").value(JSONObject(ctx.settings.all.filterKeys { it!="open" }).toString())
            for (table in tables) {
                json.name(table).beginArray()
                store.readableDatabase.rawQuery("SELECT * FROM $table",null).use { rows ->
                    while (rows.moveToNext()) {
                        json.beginArray()
                        for (i in 0 until rows.columnCount) json.value(rows.getString(i))
                        json.endArray()
                    }
                }
                json.endArray()
            }
            json.endObject(); json.flush(); zip.closeEntry()
            File(ctx.filesDir,"photos").listFiles().orEmpty().filter { it.isFile }.forEach { file ->
                zip.putNextEntry(ZipEntry("photos/"+file.name))
                file.inputStream().use { it.copyTo(zip) }; zip.closeEntry()
            }
        }
    }
    fun restore(ctx: Context,store: Notes,uri: Uri): () -> Unit {
        val previous = File.createTempFile("previous-",".zip",ctx.cacheDir)
        write(ctx,store,previous.outputStream())
        try {
            requireNotNull(ctx.contentResolver.openInputStream(uri)).use { load(ctx,store,it) }
        } catch (e: Exception) { previous.delete(); throw e }
        android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
            Notes.io.execute { previous.delete() }
        },15000)
        return {
            previous.inputStream().use { load(ctx,store,it) }
            android.os.Handler(android.os.Looper.getMainLooper()).post { Changes.active?.recreate() }
        }
    }
    private fun load(ctx: Context,store: Notes,source: InputStream) {
        val stage = File(ctx.cacheDir,uid()).apply { mkdirs() }
        try {
            ZipInputStream(source.buffered()).use { zip ->
                while (true) {
                    val entry = zip.nextEntry ?: break
                    val name = entry.name
                    require(name=="localnotes-2.json" || name.matches(Regex("photos/[a-f0-9-]{36}"))) { "Неверная копия LocalNotes" }
                    val file = File(stage,name.substringAfterLast('/'))
                    require(file.createNewFile())
                    file.outputStream().use { zip.copyTo(it) }; zip.closeEntry()
                }
            }
            val metadata = File(stage,"localnotes-2.json")
            require(metadata.exists()) { "Файл не содержит копии LocalNotes" }
            val prefs = store.writableDatabase.atomic {
                JsonReader(metadata.reader()).use { json ->
                    json.beginObject()
                    require(json.nextName()=="settings")
                    val values = JSONObject(json.nextString())
                    for (table in tables.reversed()) delete(table,null,null)
                    for (table in tables) {
                        require(json.nextName()==table)
                        val columns = rawQuery("SELECT * FROM $table LIMIT 0",null).use { it.columnNames }
                        json.beginArray()
                        while (json.hasNext()) {
                            json.beginArray()
                            val row = ContentValues()
                            for (column in columns) row.put(column,json.nextString())
                            json.endArray()
                            insertOrThrow(table,null,row)
                        }
                        json.endArray()
                    }
                    json.endObject()
                    require(json.peek()==android.util.JsonToken.END_DOCUMENT)
                    val cards = store.cards(includeAll=true)
                    val lookup = cards.associateBy { it.id }
                    for (card in cards) {
                        require(card.color in 0..5 && card.state in 0..4)
                        card.style.json()
                        var parent = card.parent
                        val path = hashSetOf<String>()
                        while (parent.isNotEmpty()) {
                            val item = requireNotNull(lookup[parent])
                            require(item.folder && path.add(parent))
                            parent = item.parent
                        }
                        val n = requireNotNull(store.read(card.id))
                        if (n.marks.isNotEmpty()) Documents.decode(n.body,n.marks)
                    }
                    stage.listFiles().orEmpty().filter { it!=metadata }.forEach {
                        val target = ctx.photoFile(it.name)
                        if (!target.exists()) check(it.renameTo(target))
                    }
                    values
                }
            }
            val edit = ctx.settings.edit().clear()
            for (key in prefs.keys()) when (val value=prefs.get(key)) {
                is Boolean -> edit.putBoolean(key,value)
                is Int -> edit.putInt(key,value)
                is String -> edit.putString(key,value)
            }
            edit.apply()
        } finally { stage.deleteRecursively() }
    }
}
