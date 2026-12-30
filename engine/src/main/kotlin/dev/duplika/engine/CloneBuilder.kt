package dev.duplika.engine

import com.reandroid.arsc.chunk.TableBlock
import com.reandroid.arsc.chunk.xml.ResXmlDocument
import dev.duplika.engine.dex.Dex
import dev.duplika.engine.dex.DexFormatException
import dev.duplika.engine.dex.DexRewriter
import dev.duplika.engine.zip.ApkZipWriter
import java.io.ByteArrayInputStream
import java.io.File
import java.util.concurrent.CancellationException

class BuildResult(val apks: List<File>, val packageName: String, val warnings: List<String>)

/** Aplica un proyecto y una especificación y produce los APK firmados. */
class CloneBuilder(
    private val project: ApkProject,
    private val spec: CloneSpec,
    private val key: SigningKey,
    private val outDir: File,
    private val progress: (Float, String) -> Unit = { _, _ -> },
    private val cancelled: () -> Boolean = { false },
) {
    private val warnings = LinkedHashSet<String>()

    fun build(): BuildResult {
        CloneSpec.validatePackage(spec.packageName)?.let { throw IllegalArgumentException("Identificador no válido: $it") }
        outDir.deleteRecursively(); outDir.mkdirs()
        progress(0f, "Analizando la app")
        val manifests = project.modules.map { project.manifest(it) }
        val plan = RenamePlan.compute(manifests, { id -> project.read(project.base, ApkProject.ARSC)?.let { ResourceTool.strings(parseTable(it), id) }.orEmpty() }, spec)
        val minSdk = manifests.first().minSdkVersion ?: 1
        val total = project.modules.sumOf { it.file.length() }.coerceAtLeast(1); var done = 0L
        val out = ArrayList<File>()
        for (m in project.modules) {
            val part = { f: Float, s: String -> progress((done + f * m.file.length()) / total, if (project.modules.size > 1) "${m.name}: $s" else s) }
            val unsigned = File(outDir, "${m.name}.unsigned"); val signed = File(outDir, "${m.name}.apk")
            try {
                writeModule(m, plan, unsigned, part)
                part(0.85f, "Firmando")
                key.sign(unsigned, signed, minSdk)
            } finally { unsigned.delete() }
            out += signed; done += m.file.length()
        }
        progress(1f, "Listo")
        return BuildResult(out, spec.packageName, warnings.toList())
    }

    private fun check() { if (cancelled()) throw CancellationException("Cancelado") }

    private fun writeModule(m: ApkProject.Module, plan: RenamePlan, out: File, part: (Float, String) -> Unit) {
        val isBase = m === project.base
        val extra = LinkedHashMap<String, ByteArray>()
        var iconId = 0
        val keys = needles(plan)

        // El identificador de la app se cambia en la tabla in situ; solo se carga entera si hay algo más que tocar.
        var arsc = project.read(m, ApkProject.ARSC); var arscChanged = false
        if (arsc != null) {
            check(); part(0.02f, "Recursos")
            val edits = project.resEdits.values.filter { it.module == m.name }
            val icon = spec.icon?.takeIf { isBase }
            if (edits.isNotEmpty() || icon != null || plan.active && containsAny(arsc, keys)) try {
                val t = parseTable(arsc); var touched = false
                edits.forEach { ResourceTool.apply(t, it); touched = true }
                if (plan.active) for (s in t.stringPool) { val v = s.get() ?: continue; val n = plan.map[v]; if (n != null && !s.hasStyle()) { s.set(n); touched = true } }
                if (icon != null) { iconId = ResourceTool.addIcon(t, extra, icon.image); touched = true }
                if (touched) { t.refreshFull(); arsc = t.bytes; arscChanged = true }
            } catch (e: OutOfMemoryError) { throw IllegalStateException("No hay memoria suficiente para editar los recursos de esta app. Quita el icono y los cambios de recursos y vuelve a intentarlo.") }
            if (plan.active && renameTablePackage(arsc!!, plan)) arscChanged = true
        } else if (isBase && spec.icon != null) warnings += "La app no tiene tabla de recursos: se mantiene el icono original."

        val man = project.manifest(m)
        ManifestTransform.apply(man, plan, spec, iconId, isBase)
        man.refreshFull()

        val smali = project.smaliEdits[m.name].orEmpty()
        val dexNames = project.dexNames(m)
        val files = project.files(m).filter { it.state != FileState.DELETED && !isSignature(it.path) }
        var codeChanged = smali.isNotEmpty() || project.stringEdits.isNotEmpty() || files.any { it.state != FileState.ORIGINAL && ApkProject.DEX.matches(it.path) }

        ApkZipWriter(out).use { w ->
            w.add(ApkProject.MANIFEST, man.bytes, false)
            if (arsc != null) { if (arscChanged || project.state(m, ApkProject.ARSC) != FileState.ORIGINAL) w.add(ApkProject.ARSC, arsc, true) else w.copy(m.zip, m.zip.entries.getValue(ApkProject.ARSC)) }
            arsc = null
            // Una clase repetida se resuelve por orden: el DEX con las clases editadas va el primero y tapa a las originales.
            val shift = if (smali.isNotEmpty()) 1 else 0
            if (shift == 1) {
                part(0.08f, "Ensamblando smali")
                val version = dexNames.maxOfOrNull { Dex(project.read(m, it)!!).version } ?: 35
                val d = CodeTool.assemble(smali.values, version)
                w.add("classes.dex", DexRewriter.replaceStrings(Dex(d), plan.forDex(Dex(d), project.stringEdits)) ?: d, false)
            }
            dexNames.forEachIndexed { i, n ->
                check(); part(0.1f + 0.4f * i / dexNames.size, "Código $n")
                val target = if (i + shift == 0) "classes.dex" else "classes${i + shift + 1}.dex"
                val bytes = project.read(m, n)!!
                val patched = if (plan.active || project.stringEdits.isNotEmpty()) try {
                    val d = Dex(bytes); DexRewriter.replaceStrings(d, plan.forDex(d, project.stringEdits))
                } catch (e: DexFormatException) { warnings += "$n: ${e.message}. Se deja sin cambios."; null } else null
                if (patched != null) { codeChanged = true; w.add(target, patched, false) }
                else if (project.state(m, n) == FileState.ORIGINAL) w.copy(m.zip, m.zip.entries.getValue(n), target)
                else w.add(target, bytes, false)
            }
            for ((k, v) in extra) w.add(k, v, k.endsWith(".png"))
            files.forEachIndexed { i, f ->
                if (i and 63 == 0) { check(); part(0.5f + 0.35f * i / files.size, "Archivos") }
                if (f.path == ApkProject.MANIFEST || f.path == ApkProject.ARSC || ApkProject.DEX.matches(f.path) || w.has(f.path)) return@forEachIndexed
                // Los perfiles de precompilación describen el DEX original; con otro DEX solo estorban.
                if (codeChanged && f.path.startsWith("assets/dexopt/")) return@forEachIndexed
                val e = m.zip.entries[f.path]
                if (plan.active && f.path.endsWith(".xml") && f.size < 4_000_000) {
                    val b = project.read(m, f.path)!!
                    val n = if (isBinaryXml(b) && containsAny(b, keys)) rewriteXml(f.path, b, plan) else null
                    if (n != null) { w.add(f.path, n, e?.stored ?: false); return@forEachIndexed }
                }
                if (f.state == FileState.ORIGINAL) w.copy(m.zip, e!!)
                else w.add(f.path, project.read(m, f.path)!!, e?.stored ?: STORE_EXT.any { f.path.endsWith(it) })
            }
        }
    }

    private fun rewriteXml(path: String, b: ByteArray, plan: RenamePlan): ByteArray? = try {
        val d = ResXmlDocument().apply { readBytes(ByteArrayInputStream(b)) }
        if (ManifestTransform.rewriteStrings(d, plan)) { d.refreshFull(); d.bytes } else null
    } catch (e: Exception) { warnings += "$path: no se pudo actualizar (${e.message})"; null }

    companion object {
        private val STORE_EXT = listOf(".so", ".png", ".jpg", ".webp", ".mp3", ".mp4", ".ogg")

        fun isSignature(p: String) = p == "stamp-cert-sha256" || p.startsWith("META-INF/") && p.count { it == '/' } == 1 &&
            (p == "META-INF/MANIFEST.MF" || p.endsWith(".SF") || p.endsWith(".RSA") || p.endsWith(".DSA") || p.endsWith(".EC"))

        private fun parseTable(b: ByteArray) = TableBlock().apply { readBytes(ByteArrayInputStream(b)) }
        fun isBinaryXml(b: ByteArray) = b.size > 8 && b[0] == 3.toByte() && b[1] == 0.toByte() && b[2] == 8.toByte() && b[3] == 0.toByte()

        private fun needles(plan: RenamePlan): List<ByteArray> {
            if (!plan.active) return emptyList()
            val s = plan.map.keys + plan.oldPkg
            return s.filter { k -> k == plan.oldPkg || !k.contains(plan.oldPkg) }.flatMap { listOf(it.toByteArray(), it.toByteArray(Charsets.UTF_16LE)) }
        }

        internal fun containsAny(b: ByteArray, keys: List<ByteArray>) = keys.any { indexOf(b, it) >= 0 }
        internal fun indexOf(b: ByteArray, k: ByteArray): Int {
            val f = k[0]
            outer@ for (i in 0..b.size - k.size) { if (b[i] != f) continue; for (j in 1 until k.size) if (b[i + j] != k[j]) continue@outer; return i }
            return -1
        }

        /** Cambia el nombre de paquete en la tabla (campo fijo de 128 caracteres UTF-16) para que getIdentifier() siga funcionando. */
        internal fun renameTablePackage(b: ByteArray, plan: RenamePlan): Boolean {
            fun u2(p: Int) = (b[p].toInt() and 0xff) or ((b[p + 1].toInt() and 0xff) shl 8)
            fun u4(p: Int) = u2(p) or (u2(p + 2) shl 16)
            var p = u2(2); var changed = false
            while (p + 8 <= b.size) {
                val size = u4(p + 4); if (size < 8) break
                if (u2(p) == 0x0200) {
                    val name = buildString { for (i in 0 until 128) { val c = u2(p + 12 + i * 2); if (c == 0) break; append(c.toChar()) } }
                    if (name == plan.oldPkg) {
                        for (i in 0 until 128) { val c = if (i < plan.newPkg.length) plan.newPkg[i].code else 0; b[p + 12 + i * 2] = c.toByte(); b[p + 13 + i * 2] = (c shr 8).toByte() }
                        changed = true
                    }
                }
                p += size
            }
            return changed
        }
    }
}
