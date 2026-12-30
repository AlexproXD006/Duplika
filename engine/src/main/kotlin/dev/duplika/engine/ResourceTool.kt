package dev.duplika.engine

import com.reandroid.apk.AndroidFrameworks
import com.reandroid.arsc.chunk.PackageBlock
import com.reandroid.arsc.chunk.TableBlock
import com.reandroid.arsc.chunk.xml.AndroidManifestBlock
import com.reandroid.arsc.chunk.xml.ResXmlDocument
import com.reandroid.arsc.coder.ValueCoder
import com.reandroid.arsc.value.ValueType
import com.reandroid.arsc.value.Entry
import com.reandroid.arsc.value.ResConfig
import com.reandroid.xml.source.XMLStringParserSource
import java.io.ByteArrayInputStream

data class ResItem(val id: Int, val type: String, val name: String, val qualifiers: String, val value: String, val edited: Boolean)

/** Lectura y edición de resources.arsc y de los XML binarios de un módulo. */
class ResourceTool(private val project: ApkProject, private val module: ApkProject.Module) {
    val table: TableBlock = load(project, module)

    fun types(): Map<String, Int> {
        val r = java.util.TreeMap<String, Int>()
        for (e in table.resources) if (!e.isEmpty) r.merge(e.type ?: continue, 1, Int::plus)
        return r
    }

    /** Valores simples de un tipo; con [query] se filtra por nombre o por valor. */
    fun items(type: String, query: String = "", limit: Int = 500): List<ResItem> {
        val out = ArrayList<ResItem>()
        for (p in table.listPackages()) for (r in p.getResources(type)) for (e in r) {
            if (e == null || e.isNull || e.isComplex) continue
            val q = e.resConfig.qualifiers.orEmpty()
            val edit = project.resEdits["${module.name}|${r.resourceId}|$q"]
            val v = edit?.value ?: decode(e)
            val name = r.name ?: "0x%08x".format(r.resourceId)
            if (query.isNotEmpty() && !name.contains(query, true) && !v.contains(query, true)) continue
            out += ResItem(r.resourceId, type, name, q, v, edit != null)
            if (out.size >= limit) return out
        }
        return out
    }

    private fun decode(e: Entry): String = e.resValue?.let { if (it.valueType == ValueType.STRING) it.valueAsString else it.decodeValue(false) }.orEmpty()

    /** Comprueba y guarda un cambio. Lanza IllegalArgumentException si el valor no es válido para el tipo. */
    fun edit(item: ResItem, value: String) {
        val e = ResEdit(module.name, item.id, item.qualifiers, value)
        encode(find(table, e) ?: throw IllegalArgumentException("El recurso ya no existe"), value, dryRun = true)
        project.setResEdit(e)
    }

    fun revert(item: ResItem) { project.resEdits.remove("${module.name}|${item.id}|${item.qualifiers}"); project.save() }

    fun decodeXml(path: String): String {
        val b = project.read(module, path) ?: throw IllegalArgumentException("No existe $path")
        val doc = if (path == ApkProject.MANIFEST) AndroidManifestBlock.load(ByteArrayInputStream(b)) else ResXmlDocument().apply { readBytes(ByteArrayInputStream(b)) }
        doc.packageBlock = pkg()
        return doc.serializeToXml()
    }

    /** Compila XML de texto a binario contra los recursos de la app y el framework de Android. */
    fun encodeXml(path: String, xml: String): ByteArray {
        val manifest = path == ApkProject.MANIFEST
        val doc = if (manifest) AndroidManifestBlock() else ResXmlDocument()
        doc.packageBlock = pkg()
        val parser = XMLStringParserSource(path, xml).parser
        doc.parse(parser)
        doc.refreshFull()
        val out = doc.bytes
        if (manifest) AndroidManifestBlock.load(ByteArrayInputStream(out)).let {
            require(it.packageName == project.packageName) { "No cambies aquí el atributo package: usa el identificador de la pestaña Clonar, que actualiza también el resto de la app" }
            requireNotNull(it.applicationElement) { "Falta <application>" }
        }
        return out
    }

    private fun pkg(): PackageBlock = table.pickOne() ?: table.pickOrEmptyPackage()

    companion object {
        fun load(p: ApkProject, m: ApkProject.Module): TableBlock {
            val t = p.read(m, ApkProject.ARSC)?.let { TableBlock().apply { readBytes(ByteArrayInputStream(it)) } }
                ?: TableBlock.createEmpty()
            if (m !== p.base) p.read(p.base, ApkProject.ARSC)?.let { b -> t.addFramework(TableBlock().apply { readBytes(ByteArrayInputStream(b)) }) }
            t.addFramework(AndroidFrameworks.getLatest().tableBlock)
            return t
        }

        /** Texto del recurso de cadena [id] en la configuración por defecto o la primera disponible. */
        fun strings(t: TableBlock, id: Int, depth: Int = 0): List<String> {
            val out = LinkedHashSet<String>()
            for (e in t.getEntries(id, true)) {
                val v = e.resValue ?: continue
                if (v.valueType == ValueType.STRING) v.valueAsString?.let { out += it }
                else if (v.valueType == ValueType.REFERENCE && depth < 4 && v.data != id) out += strings(t, v.data, depth + 1)
            }
            return out.toList()
        }

        fun label(p: ApkProject): String? {
            val man = p.manifest(p.base); val app = man.applicationElement ?: return null
            val id = app.ref(Attr.label).takeIf { it != 0 } ?: man.launcherActivities().firstOrNull()?.ref(Attr.label)?.takeIf { it != 0 } ?: return null
            val t = TableBlock().apply { readBytes(ByteArrayInputStream(p.read(p.base, ApkProject.ARSC) ?: return null)) }
            return t.getEntries(id, true).asSequence().firstOrNull { it.isDefault }?.resValue?.takeIf { it.valueType == ValueType.STRING }?.valueAsString
                ?: strings(t, id).firstOrNull()
        }

        private fun find(t: TableBlock, e: ResEdit): Entry? =
            t.getEntries(e.id, true).asSequence().firstOrNull { it.resConfig.qualifiers.orEmpty() == e.qualifiers && it.resValue != null }

        fun apply(t: TableBlock, e: ResEdit) { encode(find(t, e) ?: return, e.value, false) }

        private fun encode(entry: Entry, value: String, dryRun: Boolean) {
            val v = entry.resValue!!
            val type = entry.typeName
            if (v.valueType == ValueType.STRING && !value.startsWith("@") || type == "string" && !value.startsWith("@")) {
                if (!dryRun) v.setValueAsString(value)
                return
            }
            val r = (if (value.startsWith("@") || value.startsWith("?")) ValueCoder.encodeReference(entry.packageBlock, value) else ValueCoder.encode(value))
                ?: throw IllegalArgumentException("Valor no reconocido para $type: $value")
            require(!r.isError) { "Valor no válido: ${r.error}" }
            val reference = r.valueType == ValueType.REFERENCE || r.valueType == ValueType.ATTRIBUTE
            val ok = reference || when (type) {
                "bool" -> r.valueType == ValueType.BOOLEAN
                "color" -> r.valueType.name.startsWith("COLOR")
                "integer" -> r.valueType == ValueType.DEC || r.valueType == ValueType.HEX
                "dimen" -> r.valueType == ValueType.DIMENSION || r.valueType == ValueType.FLOAT || r.valueType == ValueType.FRACTION
                else -> true
            }
            require(ok) { "«$value» no es un valor de tipo $type" }
            if (!dryRun) v.setValue(r)
        }

        /** Registra el icono como recurso nuevo (adaptable) y devuelve su id. No altera los iconos existentes. */
        fun addIcon(t: TableBlock, files: MutableMap<String, ByteArray>, image: ByteArray): Int {
            val p = t.pickOne() ?: return 0
            val img = p.getOrCreate(ResConfig.getDefault(), "drawable", "duplika_icon_image")
            img.setValueAsString("res/duplika_icon_image.png"); files["res/duplika_icon_image.png"] = image
            val icon = p.getOrCreate(ResConfig.getDefault(), "drawable", "duplika_icon")
            icon.setValueAsString("res/duplika_icon.xml")
            val doc = ResXmlDocument(); doc.packageBlock = p
            val drawable = 0x01010199; val color = 0x010101a5; val ns = "http://schemas.android.com/apk/res/android"
            val root = doc.newElement("adaptive-icon"); root.newNamespace(ns, "android")
            root.newElement("background").getOrCreateAndroidAttribute("drawable", drawable).let { it.setTypeAndData(ValueType.REFERENCE, img.resourceId) }
            root.newElement("foreground").newElement("color").getOrCreateAndroidAttribute("color", color).let { it.setTypeAndData(ValueType.COLOR_ARGB8, 0) }
            doc.refreshFull(); files["res/duplika_icon.xml"] = doc.bytes
            return icon.resourceId
        }
    }
}
