package dev.duplika.engine

import com.reandroid.apk.APKLogger
import com.reandroid.apk.ApkModule
import com.reandroid.apk.ApkModuleXmlDecoder
import com.reandroid.apk.DexDecoder
import com.reandroid.apk.DexFileInputSource
import com.reandroid.archive.ByteInputSource
import com.reandroid.dex.model.DexFile
import dev.duplika.engine.dex.Dex
import dev.duplika.engine.dex.DexRewriter
import java.io.File
import java.io.OutputStream
import java.util.concurrent.*
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

data class ExportOptions(val libraries: Boolean = false, val smali: Boolean = true)

/** Vuelca el proyecto (con sus cambios) a un ZIP legible: Java, smali, manifiesto y recursos en texto, y el resto de archivos. */
class SourceExporter(
    private val project: ApkProject, private val tmp: File, private val options: ExportOptions,
    private val progress: (Float, String) -> Unit = { _, _ -> }, private val cancelled: () -> Boolean = { false },
) {
    private val used = HashSet<String>()
    private val problems = ConcurrentLinkedQueue<String>()
    private val written = AtomicInteger()

    fun export(out: OutputStream) {
        tmp.deleteRecursively(); tmp.mkdirs()
        try {
            ZipOutputStream(out.buffered(1 shl 16)).use { z ->
                project.modules.forEachIndexed { i, m ->
                    check(); progress(0.1f * i / project.modules.size, "Recursos y archivos" + if (m === project.base) "" else " de ${m.name}")
                    files(m, z, prefix(m))
                }
                code(z)
                put(z, "LEEME.txt", readme().toByteArray())
            }
        } finally { tmp.deleteRecursively() }
    }

    private fun check() { if (cancelled()) throw kotlin.coroutines.cancellation.CancellationException("Cancelado") }
    private fun prefix(m: ApkProject.Module) = if (m === project.base) "" else "splits/${m.name}/"

    /** Los nombres ofuscados suelen diferir solo en mayúsculas (a.java, A.java) y se pisarían al descomprimir en Windows. */
    private fun put(z: ZipOutputStream, path: String, data: ByteArray) = synchronized(z) { z.putNextEntry(ZipEntry(unique(path))); z.write(data); z.closeEntry() }
    private fun unique(path: String): String {
        if (used.add(path.lowercase())) return path
        val dot = path.lastIndexOf('.').let { if (it > path.lastIndexOf('/')) it else path.length }
        var n = 2
        while (true) { val p = path.substring(0, dot) + "_" + n++ + path.substring(dot); if (used.add(p.lowercase())) return p }
    }

    private fun files(m: ApkProject.Module, z: ZipOutputStream, prefix: String) {
        val dir = File(tmp, "res").apply { deleteRecursively(); mkdirs() }
        ApkModule.loadApkFile(m.file).use { apk ->
            apk.setAPKLogger(Silent)
            for (f in project.files(m)) when (f.state) {
                FileState.ORIGINAL -> Unit
                FileState.DELETED -> apk.removeInputSource(f.path)
                else -> apk.add(ByteInputSource(project.read(m, f.path)!!, f.path))
            }
            for (e in project.resEdits.values) if (e.module == m.name && apk.hasTableBlock()) ResourceTool.apply(apk.tableBlock, e)
            ApkModuleXmlDecoder(apk).apply { setLogErrors(true); dexDecoder = NoDex }.decode(dir)
        }
        for (f in dir.walkTopDown().filter { it.isFile }) {
            check()
            val rel = f.relativeTo(dir).invariantSeparatorsPath
            val res = Regex("resources/package_(\\d+)/res/(.*)").matchEntire(rel)
            val name = when {
                rel == ApkProject.MANIFEST -> rel
                res != null -> (if (res.groupValues[1] == "1") "res/" else "res-${res.groupValues[1]}/") + res.groupValues[2]
                rel.startsWith("root/") -> rel.removePrefix("root/").takeUnless { CloneBuilder.isSignature(it) }
                else -> null // Metadatos internos de ARSCLib.
            } ?: continue
            synchronized(z) { z.putNextEntry(ZipEntry(unique(prefix + name))); f.inputStream().use { it.copyTo(z) }; z.closeEntry() }
        }
        dir.deleteRecursively()
    }

    /** Prefijos de paquete que pertenecen a la app y no a sus librerías. */
    private fun ownPrefixes(): List<String> {
        val man = project.manifest(project.base); val app = man.applicationElement
        val names = listOf(project.packageName + ".x") + listOfNotNull(app?.str(Attr.named)) + man.launcherActivities().mapNotNull { it.str(Attr.targetActivity) ?: it.str(Attr.named) }
        return names.filter { it.count { c -> c == '.' } >= 2 }.map { it.split('.').take(2).joinToString("/", "L", "/") }
            .filterIndexed { i, p -> i == 0 || LIBS.none { p.startsWith(it) } }.distinct()
    }

    private fun code(z: ZipOutputStream) {
        val own = ownPrefixes(); val tool = CodeTool(project, File(tmp, "jadx"))
        fun wanted(n: String) = options.libraries || own.any { n.startsWith(it) }
        val seen = HashSet<String>(); var total = 0; val done = AtomicInteger()
        val sources = ArrayList<Triple<ApkProject.Module, String, List<List<Int>>>>()
        for (m in project.modules) for (n in project.dexNames(m)) {
            check()
            val d = open(m, n) ?: continue
            // La clase y sus internas van siempre en el mismo lote para que JADX las una en un solo fichero.
            val groups = LinkedHashMap<String, MutableList<Int>>()
            for (i in 0 until d.classCount) { val c = d.className(i); if (wanted(c) && seen.add(c)) groups.getOrPut(outer(c)) { ArrayList() }.add(i) }
            val batches = ArrayList<List<Int>>(); var cur = ArrayList<Int>()
            for (g in groups.toSortedMap().values) { if (cur.isNotEmpty() && cur.size + g.size > BATCH) { batches += cur; cur = ArrayList() }; cur.addAll(g) }
            if (cur.isNotEmpty()) batches += cur
            if (batches.isNotEmpty()) sources += Triple(m, n, batches); total += batches.sumOf { it.size }
        }
        val pool = Executors.newFixedThreadPool((Runtime.getRuntime().availableProcessors() / 2).coerceIn(1, 4))
        try {
            for ((m, n, batches) in sources) {
                val d = open(m, n) ?: continue
                val jobs = batches.map { b -> pool.submit { check(); batch(tool, m, d, b, z); val k = done.addAndGet(b.size); progress(0.1f + 0.9f * k / total, "Código: $k de $total clases") } }
                try { jobs.forEach { it.get() } } catch (e: ExecutionException) { throw e.cause ?: e }
            }
        } finally { pool.shutdownNow(); pool.awaitTermination(30, TimeUnit.SECONDS) }
    }

    private fun open(m: ApkProject.Module, n: String): Dex? = try { Dex(project.read(m, n)!!) } catch (e: dev.duplika.engine.dex.DexFormatException) { problems += "$n: ${e.message}"; null }

    private fun batch(tool: CodeTool, m: ApkProject.Module, d: Dex, ids: List<Int>, z: ZipOutputStream) {
        try {
            tool.decompile(m.name, d, ids) { name, code -> check(); put(z, "${prefix(m)}java/${name.replace('.', '/')}.java", code.toByteArray()); written.incrementAndGet() }
        } catch (e: kotlin.coroutines.cancellation.CancellationException) { throw e } catch (e: Throwable) {
            if (e is InterruptedException) throw e
            problems += "Java: ${d.className(ids.first())} y ${ids.size - 1} más: ${e.javaClass.simpleName} ${e.message.orEmpty()}"
        }
        if (!options.smali) return
        val edits = project.smaliEdits[m.name].orEmpty()
        try {
            DexFile.read(DexRewriter.extract(d, ids)).use { f ->
                for (c in f.first.iterator()) { check(); val t = c.key.typeName; put(z, "${prefix(m)}smali/${t.substring(1, t.length - 1)}.smali", (edits[t] ?: c.toSmali()).toByteArray()) }
            }
        } catch (e: java.io.IOException) { problems += "Smali: ${d.className(ids.first())} y ${ids.size - 1} más: ${e.message}" }
    }

    private fun readme() = buildString {
        appendLine("${project.title} · ${project.packageName} · ${project.versionName}")
        appendLine("Descompilado con Duplika (JADX y ARSCLib).\n")
        appendLine("java/                 Código Java reconstruido (${written.get()} ficheros). " + if (options.libraries) "Incluye librerías." else "Solo el de la app, sin librerías.")
        if (options.smali) appendLine("smali/                Código exacto de cada clase, editable en Duplika.")
        appendLine("AndroidManifest.xml   Manifiesto en texto.")
        appendLine("res/                  Recursos con sus nombres; los textos están en res/values*/.")
        appendLine("assets/, lib/, ...    Archivos tal cual.")
        if (project.modules.size > 1) appendLine("splits/               Partes adicionales de la app.")
        appendLine("\nEl Java es una reconstrucción para leer: normalmente no compila tal cual. Si el autor ofuscó la app, verás nombres como a, b, c; los originales no están en el APK.")
        if (problems.isNotEmpty()) { appendLine("\nNo se pudo descompilar:"); problems.forEach { appendLine("- $it") } }
    }

    private object NoDex : DexDecoder {
        override fun decodeDex(s: DexFileInputSource, dir: File) {}
        override fun decodeDex(m: ApkModule, dir: File) {}
    }
    private object Silent : APKLogger {
        override fun logMessage(msg: String?) {}
        override fun logError(msg: String?, tr: Throwable?) {}
        override fun logVerbose(msg: String?) {}
    }

    companion object {
        private const val BATCH = 120
        private val LIBS = listOf("Landroidx/", "Landroid/", "Lcom/google/", "Lcom/android/", "Lkotlin/", "Lio/flutter/", "Lcom/facebook/")
        private fun outer(c: String): String { val k = c.indexOf('$', c.lastIndexOf('/') + 2); return if (k > 0) c.substring(0, k) + ";" else c }
    }
}
