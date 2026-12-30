package dev.duplika

import android.app.Application
import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import dev.duplika.engine.ApkProject
import dev.duplika.engine.SigningKey
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import kotlin.concurrent.thread

class DuplikaApp : Application() {
    val store by lazy { Store(this) }

    override fun onCreate() {
        super.onCreate()
        // Restos de compilaciones anteriores: pueden ocupar cientos de MB.
        thread { store.work.deleteRecursively(); store.share.deleteRecursively() }
    }
}

data class ProjectInfo(val id: String, val title: String, val packageName: String, val version: String, val icon: File)
data class CloneInfo(val packageName: String, val label: String, val source: String)

/** Todo lo que la app guarda en su almacenamiento privado: proyectos, clave de firma y registro de clones. */
class Store(private val ctx: Context) {
    private val projectsDir = File(ctx.filesDir, "projects").apply { mkdirs() }
    private val keyFile = File(ctx.filesDir, "firma.p12")
    private val clonesFile = File(ctx.filesDir, "clones.json")
    private val pass = "duplika".toCharArray() // El fichero ya está protegido por el almacenamiento privado; al exportar se pide otra.
    val work = File(ctx.cacheDir, "work")
    val share = File(ctx.cacheDir, "share")

    fun projects(): List<ProjectInfo> = projectsDir.listFiles().orEmpty().sortedByDescending { it.lastModified() }.mapNotNull { d ->
        runCatching { JSONObject(File(d, "project.json").readText()).let { ProjectInfo(d.name, it.getString("title"), it.getString("package"), it.optString("version"), File(d, "icon.png")) } }.getOrNull()
    }

    fun open(id: String) = ApkProject.open(File(projectsDir, id))
    fun iconFile(id: String) = File(File(projectsDir, id), "icon.png")
    fun delete(id: String) { File(projectsDir, id).deleteRecursively() }

    fun create(inputs: List<File>, title: String?): String {
        val id = "p" + System.currentTimeMillis()
        ApkProject.create(File(projectsDir, id), inputs, title).use { p ->
            runCatching { IconMaker.sourceIcon(ctx, p.base.file, p.packageName)?.let { d -> iconFile(id).writeBytes(IconMaker.png(IconMaker.square(d, 192))) } }
        }
        return id
    }

    fun createFromInstalled(pkg: String): String {
        val i = ctx.packageManager.getApplicationInfo(pkg, 0)
        return create(listOf(File(i.sourceDir)) + i.splitSourceDirs.orEmpty().map { File(it) }, i.loadLabel(ctx.packageManager).toString())
    }

    fun createFromUris(uris: List<Uri>): String {
        val dir = File(ctx.cacheDir, "import").apply { deleteRecursively(); mkdirs() }
        try {
            val files = uris.mapIndexed { n, u ->
                val name = ctx.contentResolver.query(u, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
                File(dir, "$n-" + (name ?: "app.apk").replace(Regex("[^A-Za-z0-9._ -]"), "_")).also { f ->
                    (ctx.contentResolver.openInputStream(u) ?: error("No se puede leer el fichero")).use { s -> f.outputStream().use { s.copyTo(it) } }
                }
            }
            return create(files, null)
        } finally { dir.deleteRecursively() }
    }

    @Synchronized fun key(): SigningKey = SigningKey.loadOrCreate(keyFile, pass)
    fun exportKey(out: OutputStream, password: CharArray) = key().export(out, password)
    @Synchronized fun importKey(input: InputStream, password: CharArray) {
        val k = SigningKey.import(input, password)
        val tmp = File(keyFile.path + ".new"); tmp.outputStream().use { k.export(it, pass) }
        check(tmp.renameTo(keyFile)) { "No se pudo guardar la clave" }
    }

    @Synchronized fun clones(): List<CloneInfo> = runCatching {
        JSONArray(clonesFile.readText()).let { a -> List(a.length()) { i -> a.getJSONObject(i).let { CloneInfo(it.getString("p"), it.getString("l"), it.getString("s")) } } }
    }.getOrDefault(emptyList())

    @Synchronized fun registerClone(c: CloneInfo) {
        val all = clones().filter { it.packageName != c.packageName } + c
        clonesFile.writeText(JSONArray(all.map { JSONObject().put("p", it.packageName).put("l", it.label).put("s", it.source) }).toString())
    }

    fun installed(pkg: String) = runCatching { ctx.packageManager.getPackageInfo(pkg, 0) }.isSuccess
}
