package dev.duplika.engine

import com.reandroid.arsc.chunk.xml.ResXmlElement

data class Component(val tag: String, val name: String, val enabled: Boolean, val exported: Boolean?, val launcher: Boolean, internal val index: Int)

/** Edición guiada del manifiesto: cada cambio se guarda al momento como overlay del proyecto. */
class ManifestEditor(private val project: ApkProject, private val module: ApkProject.Module) {
    private val doc = project.manifest(module)
    private val app: ResXmlElement? get() = doc.applicationElement

    private fun save() { doc.refreshFull(); project.write(module, ApkProject.MANIFEST, doc.bytes) }

    fun permissions(): List<String> = doc.usesPermissions.distinct().sorted()

    fun removePermission(name: String) {
        doc.manifestElement.children().filter { it.getName(false).startsWith("uses-permission") && it.str(Attr.named) == name }.forEach { it.removeSelf() }
        save()
    }

    fun addPermission(name: String) {
        require(Regex("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z0-9_]+)+").matches(name)) { "Nombre de permiso no válido" }
        if (name !in permissions()) { doc.addUsesPermission(name); save() }
    }

    fun flag(a: Attr): Boolean? = app?.bool(a)
    fun setFlag(a: Attr, v: Boolean) { app?.setBool(a, v); save() }

    private fun elements() = app?.children(*COMPONENT_TAGS).orEmpty()

    fun components(): List<Component> {
        val launchers = doc.launcherActivities()
        return elements().mapIndexed { i, e -> Component(e.getName(false), e.str(Attr.named).orEmpty(), e.bool(Attr.enabled) ?: true, e.bool(Attr.exported), launchers.any { it === e }, i) }
    }
    fun setEnabled(c: Component, v: Boolean) { elements()[c.index].setBool(Attr.enabled, v); save() }
    fun setExported(c: Component, v: Boolean) { elements()[c.index].setBool(Attr.exported, v); save() }
}
