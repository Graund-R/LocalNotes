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
        if (!textOnly) {
            val temp=File.createTempFile("manual-backup-",".zip",ctx.cacheDir)
            try {
                write(ctx,store,temp.outputStream())
                verify(ctx,temp)
                val expected=fileDigest(temp)
                requireNotNull(ctx.contentResolver.openOutputStream(uri,"wt")).use { out -> temp.inputStream().use { it.copyTo(out) } }
                val observed=requireNotNull(ctx.contentResolver.openInputStream(uri)).use { streamDigest(it) }
                check(expected.contentEquals(observed)) { "Выбранный ZIP не прошёл проверку записи" }
            } finally { temp.delete() }
            return
        }
        val output = requireNotNull(ctx.contentResolver.openOutputStream(uri,"wt"))
        ZipOutputStream(output.buffered()).use { zip ->
            store.cards(includeAll=true).filter { !it.folder && it.state!=PURGE }.forEachIndexed { index,c ->
                val safe = c.title.take(70).replace(Regex("[^\\p{L}\\p{N} _.-]"),"_")
                zip.putNextEntry(ZipEntry("${index+1} - $safe.txt"))
                zip.write(Documents.plain(requireNotNull(store.read(c.id))).toByteArray())
                zip.closeEntry()
            }
        }
    }
    internal fun write(ctx: Context,store: Notes,output: OutputStream) {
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
    data class Inspection(val notes: Int,val photos: Int)
    /** Check every entry CRC and the original v2 metadata table shape, without mutating data. */
    fun inspect(source: InputStream): Inspection {
        var noteCount=-1
        var photoCount=0
        val seen=hashSetOf<String>()
        val columns=listOf(15,3,3,5,4,2)
        ZipInputStream(source.buffered()).use { zip ->
            while (true) {
                val entry=zip.nextEntry ?: break
                val name=entry.name
                require(!entry.isDirectory && seen.add(name)) { "Повреждён ZIP: повторяющиеся или лишние записи" }
                when {
                    name=="localnotes-2.json" -> {
                        val json=JsonReader(zip.reader())
                        json.beginObject();require(json.nextName()=="settings")
                        JSONObject(json.nextString())
                        for ((index,table) in tables.withIndex()) {
                            require(json.nextName()==table)
                            json.beginArray();var count=0
                            while(json.hasNext()) {
                                json.beginArray();repeat(columns[index]) { json.nextString() };json.endArray();count++
                            }
                            json.endArray();if(table=="notes") noteCount=count
                        }
                        json.endObject();require(json.peek()==android.util.JsonToken.END_DOCUMENT)
                    }
                    name.matches(Regex("photos/[a-f0-9-]{36}")) -> {
                        val buffer=ByteArray(32768);while(zip.read(buffer)>=0) {};photoCount++
                    }
                    else -> error("Неверная копия LocalNotes")
                }
                zip.closeEntry()
            }
        }
        require(noteCount>=0) { "Файл не содержит копии LocalNotes" }
        return Inspection(noteCount,photoCount)
    }
    fun inspect(ctx: Context,uri: Uri): Inspection {
        val temp=File.createTempFile("inspect-backup-",".zip",ctx.cacheDir)
        try {
            requireNotNull(ctx.contentResolver.openInputStream(uri)).use { input -> temp.outputStream().use { input.copyTo(it) } }
            return verify(ctx,temp)
        } finally { temp.delete() }
    }
    /** Prove this snapshot can populate an isolated database, without changing user data or photos. */
    fun verify(ctx: Context,file: File): Inspection {
        val result=file.inputStream().use { inspect(it) }
        val name="verify-"+uid()+".db"
        val store=Notes(ctx,name)
        try { file.inputStream().use { load(ctx,store,it,true) } }
        finally { store.close();ctx.deleteDatabase(name) }
        return result
    }
    fun restore(ctx: Context,store: Notes,uri: Uri): () -> Unit {
        inspect(ctx,uri)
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
    private fun fileDigest(file: File): ByteArray = file.inputStream().use { streamDigest(it) }
    private fun streamDigest(input: InputStream): ByteArray {
        val md=java.security.MessageDigest.getInstance("SHA-256");val buffer=ByteArray(32768)
        while(true) { val n=input.read(buffer);if(n<0) break;if(n>0) md.update(buffer,0,n) }; return md.digest()
    }
    private fun load(ctx: Context,store: Notes,source: InputStream,verifyOnly: Boolean=false) {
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
                    fun verifyPhotos(marks: String) {
                        for(mark in marks.marks()) {
                            if(mark.optString("k")=="photo") {
                                val key=mark.optString("file")
                                require(key.matches(Regex("[a-f0-9-]{36}")) && File(stage,key).isFile) { "В копии отсутствует фото заметки или истории" }
                            }
                            if(mark.optString("k")=="block") mark.optString("marks").takeIf { it.isNotBlank() }?.let(::verifyPhotos)
                        }
                    }
                    val cards = store.cards(includeAll=true)
                    val lookup = cards.associateBy { it.id }
                    for (card in cards) {
                        require(card.color in 0..5 && card.state in 0..4)
                        val style=card.style.json()
                        for(key in listOf("photo","titlePhoto")) style.optString(key).takeIf { it.isNotBlank() }?.let {
                            require(it.matches(Regex("[a-f0-9-]{36}")) && File(stage,it).isFile) { "В копии отсутствует фото карточки" }
                        }
                        var parent = card.parent
                        val path = hashSetOf<String>()
                        while (parent.isNotEmpty()) {
                            val item = requireNotNull(lookup[parent])
                            require(item.folder && path.add(parent))
                            parent = item.parent
                        }
                        val n = requireNotNull(store.read(card.id))
                        if (n.marks.isNotEmpty()) {
                            Documents.decode(n.body,n.marks)
                            verifyPhotos(n.marks)
                        }
                    }
                    rawQuery("SELECT version FROM history",null).use { versions ->
                        while(versions.moveToNext()) {
                            val v=versions.getString(0)
                            val marks=buildString {
                                rawQuery("SELECT text FROM revisions WHERE version=? AND kind='marks' ORDER BY pos",arrayOf(v)).use { rows ->
                                    while(rows.moveToNext()) append(rows.getString(0))
                                }
                            }
                            verifyPhotos(marks)
                        }
                    }
                    if(!verifyOnly) stage.listFiles().orEmpty().filter { it!=metadata }.forEach {
                        val target = ctx.photoFile(it.name)
                        if (!target.exists()) check(it.renameTo(target))
                        else check(target.length()==it.length() && fileDigest(target).contentEquals(fileDigest(it))) { "Фото в копии конфликтует с существующим файлом" }
                    }
                    values
                }
            }
            if(verifyOnly) return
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
