package dev.duplika.engine

import com.reandroid.dex.model.DexFile
import com.reandroid.dex.smali.SmaliReader
import dev.duplika.engine.dex.Dex
import dev.duplika.engine.dex.DexRewriter
import jadx.api.CommentsLevel
import jadx.api.JadxArgs
import jadx.api.JadxDecompiler
import jadx.plugins.input.dex.DexInputPlugin
import java.io.File

data class ClassRef(val module: String, val dex: String, val index: Int, val descriptor: String) {
    val javaName get() = descriptor.substring(1, descriptor.length - 1).replace('/', '.')
}
data class StringHit(val text: String, val module: String, val dex: String, val stringId: Int)

/**
 * Navegación, descompilación (smali con ARSCLib y Java con JADX) y edición de clases. Las clases se
 * extraen a un DEX mínimo antes de pasarlas a esas librerías: cargarles la app entera agotaría la memoria del móvil.
 */
class CodeTool(private val project: ApkProject, private val tmp: File) {
    private var cacheKey = ""
    private var cached: Dex? = null

    @Synchronized private fun dex(module: String, name: String): Dex {
        val m = project.module(module); val key = "$module/$name/${project.state(m, name)}"
        cached?.let { if (cacheKey == key) return it }
        cached = null
        return Dex(project.read(m, name) ?: throw IllegalArgumentException("No existe $name")).also { cached = it; cacheKey = key }
    }

    fun classes(module: ApkProject.Module): List<ClassRef> {
        val out = ArrayList<ClassRef>(); val seen = HashSet<String>()
        for (n in project.dexNames(module)) { val d = dex(module.name, n); for (i in 0 until d.classCount) { val c = d.className(i); if (seen.add(c)) out += ClassRef(module.name, n, i, c) } }
        return out.sortedBy { it.descriptor.dropLast(1) }
    }

    fun smali(c: ClassRef, original: Boolean = false): String {
        if (!original) project.smaliEdits[c.module]?.get(c.descriptor)?.let { return it }
        val f = DexFile.read(DexRewriter.extract(dex(c.module, c.dex), listOf(c.index)))
        return f.use { it.first.iterator().next().toSmali() }
    }

    /** Java aproximado de la clase y sus internas. Solo lectura: la edición se hace sobre smali. */
    fun java(c: ClassRef): String {
        val d = dex(c.module, c.dex)
        val outer = c.descriptor.removeSuffix(";").let { s -> val slash = s.lastIndexOf('/'); val k = s.indexOf('$', slash + 2); if (k > 0) s.substring(0, k) else s }
        val group = (0 until d.classCount).filter { val n = d.className(it); n == "$outer;" || n.startsWith("$outer$") }
        val slice = if (group.isEmpty()) listOf(c.index) else group
        val want = outer.substring(1).replace('/', '.'); var first: String? = null; var exact: String? = null
        decompile(c.module, d, slice) { name, code -> if (first == null) first = code; if (name == want) exact = code }
        return exact ?: first ?: "// JADX no pudo leer esta clase"
    }

    /** Descompila un grupo de clases de [d]; las que estén editadas se toman de su versión editada. */
    internal fun decompile(module: String, d: Dex, slice: List<Int>, each: (rawName: String, code: String) -> Unit) {
        tmp.mkdirs()
        val edits = project.smaliEdits[module].orEmpty()
        val (changed, kept) = slice.partition { edits.isNotEmpty() && d.className(it) in edits }
        val inputs = ArrayList<File>()
        fun input(b: ByteArray) { inputs += File.createTempFile("java", ".dex", tmp).also { it.writeBytes(b) } }
        try {
            if (kept.isNotEmpty()) input(DexRewriter.extract(d, kept))
            if (changed.isNotEmpty()) input(assemble(changed.map { edits.getValue(d.className(it)) }, d.version))
            val args = JadxArgs().apply {
                inputFiles = inputs; outDir = tmp; isSkipResources = true; threadsCount = 1
                isShowInconsistentCode = true; isDebugInfo = false; commentsLevel = CommentsLevel.WARN; pluginLoader = OnlyDex
            }
            JadxDecompiler(args).use { j -> j.load(); for (k in j.classes) { each(k.rawName, k.code); k.unload() } }
        } finally { inputs.forEach { it.delete() } }
    }

    /** Valida (ensambla) y guarda el smali editado. */
    fun saveSmali(c: ClassRef, text: String) {
        val out = Dex(assemble(listOf(text), dex(c.module, c.dex).version))
        require(out.classCount == 1) { "Debe haber exactamente una clase en el editor" }
        require(out.className(0) == c.descriptor) { "La directiva .class debe seguir siendo ${c.descriptor}" }
        project.smaliEdits.getOrPut(c.module) { LinkedHashMap() }[c.descriptor] = text
        project.save()
    }

    fun revertSmali(c: ClassRef) { project.smaliEdits[c.module]?.remove(c.descriptor); project.save() }

    /** Cadenas literales del código que contienen [query]. */
    fun searchStrings(query: String, limit: Int = 300, cancelled: () -> Boolean = { false }): List<StringHit> {
        val out = LinkedHashMap<String, StringHit>()
        for (m in project.modules) for (n in project.dexNames(m)) {
            val d = dex(m.name, n); val used = d.literalStringIds()
            var i = used.nextSetBit(0)
            while (i >= 0) {
                if (cancelled()) return out.values.toList()
                val s = d.string(i)
                if (s.contains(query, true) && s !in out) { out[s] = StringHit(s, m.name, n, i); if (out.size >= limit) return out.values.toList() }
                i = used.nextSetBit(i + 1)
            }
        }
        return out.values.toList()
    }

    fun usages(text: String): List<ClassRef> {
        val out = ArrayList<ClassRef>()
        for (m in project.modules) for (n in project.dexNames(m)) {
            val d = dex(m.name, n); val id = d.findString(text)
            if (id >= 0) d.classesUsingStrings(setOf(id)).keys.forEach { out += ClassRef(m.name, n, it, d.className(it)) }
        }
        return out
    }

    fun setString(original: String, value: String?) {
        if (value == null || value == original) project.stringEdits.remove(original) else project.stringEdits[original] = value
        project.save()
    }

    /** Carga explícita: el descubrimiento por ServiceLoader no es fiable en Android. */
    private object OnlyDex : jadx.api.plugins.loader.JadxPluginLoader {
        override fun load(): List<jadx.api.plugins.JadxPlugin> = listOf(DexInputPlugin())
        override fun close() {}
    }

    companion object {
        fun assemble(sources: Collection<String>, version: Int): ByteArray {
            val f = DexFile.createDefault()
            return f.use {
                it.version = version
                for (s in sources) it.orCreateFirst.fromSmaliAll(SmaliReader.of(s))
                it.refreshFull()
                it.bytes
            }
        }
    }
}
