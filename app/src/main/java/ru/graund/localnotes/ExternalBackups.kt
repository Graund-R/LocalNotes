package ru.graund.localnotes

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract as DC
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject

/** A destination supplies both write and read-back; success always requires matching bytes. */
internal interface BackupDestination {
    data class Document(val uri: String, val name: String, val size: Long = -1)
    val location: String
    fun create(name: String): Document
    fun output(document: Document): OutputStream
    fun input(document: Document): InputStream
    fun remove(document: Document): Boolean
    fun list(): List<Document>
}

internal data class ExternalCopy(val document: BackupDestination.Document, val size: Long, val sha: String, val time: Long, val location: String)

internal object ExternalBackups {
    private const val JOB = 61217
    private const val DELAY = 30_000L
    private const val KEEP = 8
    private const val STORE = "external-backups"
    fun prefs(ctx: Context) = ctx.getSharedPreferences(STORE,Context.MODE_PRIVATE)
    fun tree(ctx: Context): Uri? = prefs(ctx).getString("tree",null)?.let(Uri::parse)
    fun auto(ctx: Context) = prefs(ctx).getBoolean("auto",false)
    fun permitted(ctx: Context, uri: Uri): Boolean = ctx.contentResolver.persistedUriPermissions.any {
        it.uri==uri && it.isReadPermission && it.isWritePermission
    }
    fun localTree(uri: Uri): Boolean {
        if (uri.scheme!="content" || uri.authority !in setOf("com.android.externalstorage.documents","com.android.providers.downloads.documents") || !DC.isTreeUri(uri)) return false
        val path=runCatching { DC.getTreeDocumentId(uri).substringAfter(':').trimStart('/') }.getOrNull() ?: return false
        return path.isNotBlank() && path.split('/').firstOrNull()?.equals("Android",ignoreCase=true)!=true
    }
    fun location(uri: Uri): String {
        val id=runCatching { DC.getTreeDocumentId(uri) }.getOrDefault(uri.authority.orEmpty())
        return if (id.startsWith("primary:")) "Внутренняя память / "+id.removePrefix("primary:") else id.replace(":"," / ")
    }
    fun choose(ctx: Context, uri: Uri, flags: Int) {
        require(localTree(uri)) { "Выберите локальную общую папку, например Documents/LocalNotes, не Android/data и не облако" }
        val modes=Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        require(flags and modes==modes) { "Разрешение на чтение и запись не предоставлено" }
        ctx.contentResolver.takePersistableUriPermission(uri,flags and modes)
        require(permitted(ctx,uri)) { "Android не сохранил доступ к папке" }
        val previous=tree(ctx)
        if (previous==uri) { prefs(ctx).edit().remove("error").apply(); return }
        // Changing the destination never writes anything, and requires a separate opt-in for auto copies.
        check(prefs(ctx).edit().clear().putString("tree",uri.toString()).putBoolean("auto",false).commit()) {
            "Не удалось сохранить выбор папки; прежний доступ не освобождён"
        }
        cancel(ctx)
        if (previous!=null) runCatching { ctx.contentResolver.releasePersistableUriPermission(previous,modes) }
    }
    fun status(ctx: Context): String {
        val p=prefs(ctx)
        val uri=tree(ctx) ?: return "Внешние копии не настроены; внутренние исчезнут при удалении приложения."
        if (!permitted(ctx,uri)) return "Нет доступа к внешней папке: ${location(uri)}. Выберите её заново."
        val last=p.getString("lastName",null)
        val error=p.getString("error",null)
        val time=p.getLong("lastTime",0)
        val result=if (last==null) "Папка выбрана, проверенной копии пока нет." else "Проверена: $last · ${date(time)}"
        return "Внешняя папка: ${location(uri)}\n$result\nАвтокопии: ${if (auto(ctx)) "включены" else "выключены"}"+
            (if (p.getBoolean("pending",false) && auto(ctx)) " · есть несохранённые внешне изменения" else "")+
            (if (error.isNullOrBlank()) "" else "\nОшибка: $error")
    }
    fun date(time: Long) = SimpleDateFormat("dd.MM.yyyy HH:mm:ss",Locale.getDefault()).format(Date(time))
    private fun stamp(time: Long) = SimpleDateFormat("yyyy-MM-dd_HH-mm-ss-SSS",Locale.US).format(Date(time))
    fun enable(ctx: Context, enabled: Boolean) {
        if (enabled) require(tree(ctx)?.let { permitted(ctx,it) }==true) { "Сначала выберите доступную внешнюю папку" }
        check(prefs(ctx).edit().putBoolean("auto",enabled).putBoolean("pending",enabled).remove("error").commit()) { "Не удалось сохранить настройки автокопий" }
        if (enabled) schedule(ctx) else cancel(ctx)
    }
    private fun scheduler(ctx: Context)=ctx.getSystemService(JobScheduler::class.java)
    private fun cancel(ctx: Context) { runCatching { scheduler(ctx).cancel(JOB) } }
    private fun schedule(ctx: Context) {
        runCatching {
            check(scheduler(ctx).schedule(JobInfo.Builder(JOB,ComponentName(ctx,ExternalBackupJob::class.java))
                .setMinimumLatency(DELAY).setOverrideDeadline(5*60_000L).build())==JobScheduler.RESULT_SUCCESS) { "Android не поставил автокопию в очередь" }
        }.onFailure { prefs(ctx).edit().putString("error",it.message ?: "Не удалось запланировать автокопию").apply() }
    }
    fun changed(ctx: Context) {
        // Scheduling must never turn a successfully committed note into a failed save.
        runCatching {
            if (auto(ctx)) { prefs(ctx).edit().putBoolean("pending",true).commit(); schedule(ctx) }
        }.onFailure { prefs(ctx).edit().putString("error",it.message ?: "Не удалось запланировать автокопию").apply() }
    }
    fun resume(ctx: Context) {
        if (auto(ctx) && prefs(ctx).getBoolean("pending",false) && runCatching { scheduler(ctx).getPendingJob(JOB)==null }.getOrDefault(false)) schedule(ctx)
    }
    fun destination(ctx: Context): BackupDestination {
        val uri=tree(ctx) ?: error("Внешние копии не настроены")
        require(localTree(uri) && permitted(ctx,uri)) { "Доступ к внешней папке потерян; выберите её заново" }
        return SafDestination(ctx,uri)
    }
    /** Runs on Notes.io, after DB writes. A previous verified copy is never overwritten. */
    fun write(ctx: Context, store: Notes, automatic: Boolean, testDestination: BackupDestination? = null): ExternalCopy? {
        val p=prefs(ctx)
        if (automatic && (!auto(ctx) || !p.getBoolean("pending",false))) return null
        try {
            val dest=testDestination ?: destination(ctx)
            val result=writeTo(ctx,store,dest,automatic)
            val edit=p.edit().putString("lastName",result.document.name).putLong("lastTime",result.time)
                .putString("lastUri",result.document.uri).putString("lastSha",result.sha).putLong("lastSize",result.size)
                .putBoolean("pending",false).remove("error")
            if (automatic) {
                val owned=runCatching { JSONArray(p.getString("ownedAuto","[]")) }.getOrDefault(JSONArray())
                val entries=(0 until owned.length()).mapNotNull { owned.optJSONObject(it) }.toMutableList()
                entries.add(JSONObject().put("uri",result.document.uri).put("name",result.document.name).put("sha",result.sha).put("size",result.size))
                val available=runCatching { dest.list().associateBy { it.uri } }.getOrNull()
                if (available!=null) entries.removeAll { it.getString("uri") !in available }
                // Provider document IDs can be reused. Verify both name and bytes before removing an old owned snapshot.
                while (entries.size>KEEP) {
                    val oldest=entries.first()
                    val doc=available?.get(oldest.getString("uri"))
                    val same=doc!=null && doc.name==oldest.getString("name") && doc.name.startsWith("LocalNotes-auto-") &&
                        runCatching { dest.input(doc).use { hash(it) } == (oldest.getLong("size") to oldest.getString("sha")) }.getOrDefault(false)
                    if (same && doc!=null && runCatching { dest.remove(doc) }.getOrDefault(false)) entries.removeAt(0)
                    else { edit.putString("error","Старая автокопия не удалена: её исходные байты не подтверждены");break }
                }
                edit.putString("ownedAuto",JSONArray(entries).toString())
            }
            check(edit.commit()) { "ZIP записан, но не удалось сохранить сведения о проверке; проверьте его вручную" }
            return result
        } catch (e: Exception) {
            p.edit().putString("error",e.message ?: "Не удалось записать ZIP").apply()
            throw e
        }
    }
    fun verifyLast(ctx: Context, testDestination: BackupDestination? = null): String {
        val p=prefs(ctx)
        try {
            val dest=testDestination ?: destination(ctx)
            val uri=requireNotNull(p.getString("lastUri",null)) { "Проверенная внешняя копия ещё не создана" }
            val doc=requireNotNull(dest.list().firstOrNull { it.uri==uri }) { "Последний внешний ZIP не найден" }
            val observed=dest.input(doc).use { hash(it) }
            check(observed.first==p.getLong("lastSize",-1) && observed.second==p.getString("lastSha",null)) { "Последний внешний ZIP изменился или повреждён" }
            p.edit().remove("error").apply()
            return "ZIP найден и повторно проверен: ${doc.name} · ${observed.first} Б · ${dest.location}"
        } catch(e: Exception) {
            p.edit().putString("error",e.message ?: "ZIP не прошёл проверку").apply();throw e
        }
    }
    internal fun writeTo(ctx: Context, store: Notes, dest: BackupDestination, automatic: Boolean): ExternalCopy {
        val time=System.currentTimeMillis()
        val name="LocalNotes-${if (automatic) "auto" else "backup"}-${stamp(time)}-${UUID.randomUUID().toString().take(8)}.zip"
        val temp=File.createTempFile("external-",".zip",ctx.cacheDir)
        var created: BackupDestination.Document? = null
        try {
            Backup.write(ctx,store,temp.outputStream())
            Backup.verify(ctx,temp)
            val expected=temp.inputStream().use { hash(it) }
            val doc=dest.create(name).also { created=it }
            dest.output(doc).use { output -> temp.inputStream().use { it.copyTo(output) } }
            val observed=dest.input(doc).use { hash(it) }
            check(expected==observed) { "ZIP записан не полностью: внешняя копия не прошла проверку" }
            return ExternalCopy(doc,expected.first,expected.second,time,dest.location)
        } catch (e: Exception) {
            // Delete only the failed, newly-created document, never a previous backup.
            created?.let { runCatching { dest.remove(it) } }
            throw e
        } finally { temp.delete() }
    }
    private fun hash(input: InputStream): Pair<Long,String> {
        val digest=MessageDigest.getInstance("SHA-256")
        val buffer=ByteArray(32768)
        var size=0L
        while (true) { val n=input.read(buffer); if (n<0) break; if(n>0) { digest.update(buffer,0,n);size+=n } }
        return size to digest.digest().joinToString("") { "%02x".format(it) }
    }
}

private class SafDestination(private val ctx: Context, private val tree: Uri): BackupDestination {
    private val cr=ctx.contentResolver
    private val root=DC.buildDocumentUriUsingTree(tree,DC.getTreeDocumentId(tree))
    override val location=ExternalBackups.location(tree)
    override fun create(name: String): BackupDestination.Document {
        val uri=requireNotNull(DC.createDocument(cr,root,"application/zip",name)) { "Папка не разрешила создать файл" }
        val actual=runCatching { cr.query(uri,arrayOf(DC.Document.COLUMN_DISPLAY_NAME),null,null,null)?.use { if(it.moveToFirst()) it.getString(0) else name } }.getOrNull() ?: name
        return BackupDestination.Document(uri.toString(),actual)
    }
    override fun output(document: BackupDestination.Document)=requireNotNull(cr.openOutputStream(Uri.parse(document.uri),"wt")) { "Не удалось открыть внешний ZIP для записи" }
    override fun input(document: BackupDestination.Document)=requireNotNull(cr.openInputStream(Uri.parse(document.uri))) { "Не удалось прочитать внешний ZIP для проверки" }
    override fun remove(document: BackupDestination.Document)=DC.deleteDocument(cr,Uri.parse(document.uri))
    override fun list(): List<BackupDestination.Document> = buildList {
        val children=DC.buildChildDocumentsUriUsingTree(tree,DC.getTreeDocumentId(tree))
        val projection=arrayOf(DC.Document.COLUMN_DOCUMENT_ID,DC.Document.COLUMN_DISPLAY_NAME,DC.Document.COLUMN_SIZE,DC.Document.COLUMN_MIME_TYPE)
        requireNotNull(cr.query(children,projection,null,null,null)) { "Папка недоступна" }.use {
            while (it.moveToNext()) {
                if(it.getString(3)==DC.Document.MIME_TYPE_DIR) continue
                val name=it.getString(1).orEmpty()
                if(!name.startsWith("LocalNotes-") || !name.endsWith(".zip",true)) continue
                val u=DC.buildDocumentUriUsingTree(tree,it.getString(0))
                add(BackupDestination.Document(u.toString(),name,if(it.isNull(2)) -1 else it.getLong(2)))
            }
        }
    }.sortedByDescending { it.name.substringAfter("LocalNotes-auto-").substringAfter("LocalNotes-backup-") }
}

class ExternalBackupJob: JobService() {
    override fun onStartJob(params: JobParameters): Boolean {
        Notes.io.execute {
            runCatching { ExternalBackups.write(applicationContext,Notes.get(applicationContext),true) }
            jobFinished(params,false)
        }
        return true
    }
    override fun onStopJob(params: JobParameters): Boolean = true
}
