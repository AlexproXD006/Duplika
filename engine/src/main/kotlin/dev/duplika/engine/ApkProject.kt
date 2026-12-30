package dev.duplika.engine

import com.reandroid.arsc.chunk.xml.AndroidManifestBlock
import com.reandroid.json.JSONArray
import com.reandroid.json.JSONObject
import dev.duplika.engine.zip.ApkZip
import java.io.*

enum class FileState { ORIGINAL, MODIFIED, ADDED, DELETED }
data class FileInfo(val path: String, val size: Long, val state: FileState)

/** Cambio de un valor de recurso: identificado por id y configuración (idioma, densidad, ...). */
data class ResEdit(val module: String, val id: Int, val qualifiers: String, val value: String)

/**
 * Proyecto de edición. Los APK originales no se tocan nunca: los cambios se guardan aparte y se
 * aplican al compilar, así que cualquier edición se puede revertir.
 */
class ApkProject private constructor(val dir: File) : Closeable {
    class Module(val name: String, val file: File) { val zip by lazy { ApkZip(file) } }

    private val meta = File(dir, "project.json")
    private val overlayDir = File(dir, "overlay").apply { mkdirs() }
    var modules: List<Module> = emptyList(); private set
    val base get() = modules.first()
    var title = ""; private set
    var packageName = ""; private set
    var versionName = ""; private set
    var notes: List<String> = emptyList(); private set

    /** módulo -> (ruta -> fichero de overlay, o "" si está borrado) */
    private val overlay = LinkedHashMap<String, LinkedHashMap<String, String>>()
    private var nextId = 0
    /** Cadenas del código: original -> nueva. */
    val stringEdits = LinkedHashMap<String, String>()
    /** Clases editadas: módulo -> (descriptor -> smali). */
    val smaliEdits = LinkedHashMap<String, LinkedHashMap<String, String>>()
    val resEdits = LinkedHashMap<String, ResEdit>()

    fun module(name: String) = modules.first { it.name == name }

    @Synchronized fun read(module: Module, path: String): ByteArray? {
        val o = overlay[module.name]?.get(path)
        return when { o == null -> module.zip.read(path); o.isEmpty() -> null; else -> File(overlayDir, o).readBytes() }
    }
    fun readOriginal(module: Module, path: String) = module.zip.read(path)
    @Synchronized fun overlayBytes(module: Module, path: String): ByteArray? =
        overlay[module.name]?.get(path)?.takeIf { it.isNotEmpty() }?.let { File(overlayDir, it).readBytes() }

    @Synchronized fun state(module: Module, path: String): FileState {
        val o = overlay[module.name]?.get(path) ?: return FileState.ORIGINAL
        return if (o.isEmpty()) FileState.DELETED else if (path in module.zip.entries) FileState.MODIFIED else FileState.ADDED
    }

    @Synchronized fun write(module: Module, path: String, data: ByteArray) {
        val clean = path.trim().trimStart('/')
        require(clean.isNotEmpty() && clean.split('/').none { it == ".." || it.isEmpty() }) { "Ruta no válida: $path" }
        val m = overlay.getOrPut(module.name) { LinkedHashMap() }
        val id = m[clean]?.takeIf { it.isNotEmpty() } ?: "f${nextId++}"
        File(overlayDir, id).writeBytes(data)
        m[clean] = id; save()
    }
    @Synchronized fun delete(module: Module, path: String) {
        revert(module, path)
        if (path in module.zip.entries) { overlay.getOrPut(module.name) { LinkedHashMap() }[path] = ""; save() }
    }
    @Synchronized fun revert(module: Module, path: String) {
        overlay[module.name]?.remove(path)?.takeIf { it.isNotEmpty() }?.let { File(overlayDir, it).delete() }
        save()
    }
    @Synchronized fun revertAll() {
        overlay.clear(); overlayDir.listFiles()?.forEach { it.delete() }
        stringEdits.clear(); smaliEdits.clear(); resEdits.clear(); save()
    }

    @Synchronized fun files(module: Module): List<FileInfo> {
        val o = overlay[module.name].orEmpty()
        val out = ArrayList<FileInfo>()
        for (e in module.zip.entries.values) {
            val x = o[e.name]
            out += FileInfo(e.name, if (x.isNullOrEmpty()) e.size else File(overlayDir, x).length(),
                if (x == null) FileState.ORIGINAL else if (x.isEmpty()) FileState.DELETED else FileState.MODIFIED)
        }
        for ((p, x) in o) if (x.isNotEmpty() && p !in module.zip.entries) out += FileInfo(p, File(overlayDir, x).length(), FileState.ADDED)
        return out.sortedBy { it.path }
    }

    @Synchronized fun editCount() = overlay.values.sumOf { it.size } + stringEdits.size + smaliEdits.values.sumOf { it.size } + resEdits.size

    fun dexNames(module: Module) = files(module).filter { it.state != FileState.DELETED && DEX.matches(it.path) }.map { it.path }.sortedBy { dexIndex(it) }

    fun manifest(module: Module): AndroidManifestBlock =
        AndroidManifestBlock.load(ByteArrayInputStream(read(module, MANIFEST) ?: throw IOException("${module.name}: falta $MANIFEST")))

    fun setResEdit(e: ResEdit) { resEdits["${e.module}|${e.id}|${e.qualifiers}"] = e; save() }

    @Synchronized fun save() {
        val j = JSONObject()
        j.put("title", title); j.put("package", packageName); j.put("version", versionName); j.put("nextId", nextId)
        j.put("modules", JSONArray().apply { modules.forEach { put(it.name) } })
        j.put("notes", JSONArray().apply { notes.forEach { put(it) } })
        fun obj(m: Map<String, String>) = JSONObject().apply { m.forEach { (k, v) -> put(k, v) } }
        j.put("overlay", JSONObject().apply { overlay.forEach { (k, v) -> put(k, obj(v)) } })
        j.put("strings", obj(stringEdits))
        j.put("smali", JSONObject().apply { smaliEdits.forEach { (k, v) -> put(k, obj(v)) } })
        j.put("res", JSONArray().apply { resEdits.values.forEach { put(JSONObject().apply { put("m", it.module); put("id", it.id); put("q", it.qualifiers); put("v", it.value) }) } })
        val tmp = File(dir, "project.tmp"); tmp.writeText(j.toString()); if (!tmp.renameTo(meta)) { meta.delete(); tmp.renameTo(meta) }
    }

    private fun load() {
        val j = JSONObject(meta.readText())
        title = j.optString("title", ""); packageName = j.optString("package", ""); versionName = j.optString("version", ""); nextId = j.optInt("nextId", 0)
        modules = j.getJSONArray("modules").let { a -> List(a.length()) { a.getString(it) } }.map { Module(it, moduleFile(it)) }
        notes = j.optJSONArray("notes")?.let { a -> List(a.length()) { a.getString(it) } }.orEmpty()
        fun map(o: JSONObject?) = LinkedHashMap<String, String>().also { r -> o?.keySet()?.forEach { k -> r[k] = o.getString(k) } }
        j.optJSONObject("overlay")?.let { o -> o.keySet().forEach { overlay[it] = map(o.getJSONObject(it)) } }
        stringEdits.putAll(map(j.optJSONObject("strings")))
        j.optJSONObject("smali")?.let { o -> o.keySet().forEach { smaliEdits[it] = map(o.getJSONObject(it)) } }
        j.optJSONArray("res")?.let { a -> for (i in 0 until a.length()) a.getJSONObject(i).let { o ->
            val e = ResEdit(o.getString("m"), o.getInt("id"), o.getString("q"), o.getString("v")); resEdits["${e.module}|${e.id}|${e.qualifiers}"] = e } }
    }

    private fun moduleFile(name: String) = File(File(dir, "modules"), "$name.apk")
    override fun close() { modules.forEach { runCatching { it.zip.close() } } }

    companion object {
        const val MANIFEST = "AndroidManifest.xml"
        const val ARSC = "resources.arsc"
        val DEX = Regex("classes(\\d*)\\.dex")
        fun dexIndex(name: String) = DEX.matchEntire(name)!!.groupValues[1].ifEmpty { "1" }.toInt()

        fun open(dir: File) = ApkProject(dir).apply { load() }

        /** Crea un proyecto a partir de uno o varios APK, o de un paquete .apks/.xapk/.apkm. */
        fun create(dir: File, inputs: List<File>, title: String? = null): ApkProject {
            dir.deleteRecursively()
            val mods = File(dir, "modules").apply { mkdirs() }
            try {
                val apks = ArrayList<File>(); val notes = ArrayList<String>()
                for (f in inputs) ApkZip(f).use { z ->
                    if (MANIFEST in z.entries) { apks += f.copyTo(File(mods, "in${apks.size}.tmp")) }
                    else {
                        var inner = z.entries.values.filter { it.name.endsWith(".apk", true) }
                        // Los .apks de bundletool traen variantes completas además de los splits.
                        if (inner.any { it.name.startsWith("splits/") }) {
                            // «base-master_2.apk» es la variante para Android más moderno de «base-master.apk».
                            val variant = Regex("""^(.*?)(?:_(?!64\.apk)(\d+))?\.apk$""")
                            inner = inner.filter { it.name.startsWith("splits/") }.groupBy { variant.find(it.name)!!.groupValues[1] }
                                .values.map { g -> g.maxBy { variant.find(it.name)!!.groupValues[2].toIntOrNull() ?: 1 } }
                        }
                        else if (inner.any { it.name.startsWith("standalones/") }) inner = inner.filter { it.name.startsWith("standalones/") }.take(1)
                        if (inner.isEmpty()) throw IOException("${f.name}: no contiene ningún APK")
                        for (e in inner) { val t = File(mods, "in${apks.size}.tmp"); z.stream(e).use { s -> t.outputStream().use { s.copyTo(it) } }; apks += t }
                        if (z.entries.keys.any { it.endsWith(".obb", true) }) notes += "El paquete trae datos OBB: Android no permite copiarlos para otra app, el clon tendrá que descargarlos por su cuenta."
                    }
                }
                val p = ApkProject(dir)
                val found = LinkedHashMap<String, File>(); var man: AndroidManifestBlock? = null
                for (t in apks) {
                    val m = ApkZip(t).use { z -> AndroidManifestBlock.load(ByteArrayInputStream(z.read(MANIFEST) ?: throw IOException("APK sin manifiesto"))) }
                    val split = m.split?.takeIf { it.isNotEmpty() }
                    if (split == null) {
                        if (man != null) throw IOException("Hay más de un APK base: elige los ficheros de una sola app")
                        man = m
                    }
                    val name = (split ?: "base").replace(Regex("[^A-Za-z0-9._-]"), "_")
                    if (found.put(name, t) != null) throw IOException("Módulo repetido: $name")
                }
                val b = man ?: throw IOException("Falta el APK base (solo hay splits)")
                p.modules = (listOf("base") + (found.keys - "base").sorted()).map { n ->
                    val dst = p.moduleFile(n); if (!found.getValue(n).renameTo(dst)) throw IOException("No se pudo guardar $n"); Module(n, dst)
                }
                for (m in p.modules.drop(1)) if (p.manifest(m).packageName != b.packageName) throw IOException("El split ${m.name} es de otra app")
                p.packageName = b.packageName ?: throw IOException("El manifiesto no declara paquete")
                p.versionName = b.versionName.orEmpty()
                p.title = title ?: b.applicationLabelString?.takeIf { it.isNotBlank() } ?: ResourceTool.label(p) ?: p.packageName
                p.notes = notes; p.save()
                return p
            } catch (e: Throwable) { dir.deleteRecursively(); throw e }
        }
    }
}
