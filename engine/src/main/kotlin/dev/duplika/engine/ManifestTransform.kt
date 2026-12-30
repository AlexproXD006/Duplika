package dev.duplika.engine

import com.reandroid.arsc.chunk.xml.AndroidManifestBlock
import com.reandroid.arsc.chunk.xml.ResXmlDocument
import com.reandroid.arsc.value.ValueType

internal object ManifestTransform {
    private val CLASS_ATTRS = arrayOf(Attr.named, Attr.backupAgent, Attr.manageSpaceActivity, Attr.parentActivityName, Attr.targetActivity, Attr.appComponentFactory)

    fun apply(m: AndroidManifestBlock, plan: RenamePlan, spec: CloneSpec, iconId: Int, isBase: Boolean) {
        val root = m.manifestElement ?: return
        val app = m.applicationElement
        root.drop(Attr.testOnly); app?.drop(Attr.testOnly)
        if (plan.active) {
            // Las clases conservan su nombre original, así que los nombres relativos deben fijarse antes de cambiar el paquete.
            val classed = listOfNotNull(app) + app?.children(*COMPONENT_TAGS).orEmpty() + root.children("instrumentation")
            for (e in classed) for (a in CLASS_ATTRS) e.str(a)?.let { n ->
                val full = if (n.startsWith(".")) plan.oldPkg + n else if ('.' !in n && n.isNotEmpty()) "${plan.oldPkg}.$n" else n
                if (full != n) e.setStr(a, full)
            }
            m.packageName = plan.newPkg
            // El UID compartido uniría los datos del clon con los del original (y exige la misma firma).
            root.drop(Attr.sharedUserId); root.drop(Attr.sharedUserLabel); root.removeAttributesWithName("sharedUserMaxSdkVersion")
            root.children("original-package").forEach { it.removeSelf() }
            rewriteStrings(m, plan)
            for (e in listOfNotNull(app) + app?.children(*COMPONENT_TAGS).orEmpty())
                e.str(Attr.taskAffinity)?.takeIf { it.isNotEmpty() }?.let { t ->
                    val n = RenamePlan.swap(t, plan.oldPkg, plan.newPkg)
                    e.setStr(Attr.taskAffinity, if (n == t) "${plan.newPkg}.${t.trimStart('.', ':')}" else n)
                }
        }
        spec.versionCode?.let { m.versionCode = it }
        if (!isBase || app == null) return
        spec.versionName?.let { m.versionName = it }
        val launchers = m.launcherActivities()
        spec.label?.let { l ->
            app.setStr(Attr.label, l)
            launchers.forEach { if (it.searchAttributeByResourceId(Attr.label.id) != null) it.setStr(Attr.label, l) }
        }
        if (iconId != 0) for (e in listOf(app) + launchers) {
            if (e === app || e.searchAttributeByResourceId(Attr.icon.id) != null) e.setRef(Attr.icon, iconId)
            if (e.searchAttributeByResourceId(Attr.roundIcon.id) != null) e.setRef(Attr.roundIcon, iconId)
        }
        if (spec.freeOrientation) {
            app.children("activity").forEach { it.drop(Attr.screenOrientation); it.drop(Attr.resizeableActivity) }
            app.setBool(Attr.resizeableActivity, true)
        }
        spec.allowBackup?.let { app.setBool(Attr.allowBackup, it) }
        spec.debuggable?.let { app.setBool(Attr.debuggable, it) }
        val target = m.targetSdkVersion ?: m.minSdkVersion ?: 1
        if (target < spec.minTargetSdk) m.setTargetSdkVersion(spec.minTargetSdk)
    }

    /** Sustituye valores completos que estén en el plan (permisos, autoridades, categorías con el paquete...). */
    fun rewriteStrings(doc: ResXmlDocument, plan: RenamePlan): Boolean {
        var changed = false
        for (e in doc.allElements()) for (a in e.attributes.asSequence().toList()) {
            if (a.valueType != ValueType.STRING) continue
            val s = a.valueAsString ?: continue
            val n = when {
                a.nameId == Attr.targetPackage.id && s == plan.oldPkg -> plan.newPkg
                a.nameId == Attr.authorities.id -> s.split(';').joinToString(";") { plan.authorities[it] ?: it }
                a.nameId == 0 && a.getName(false) == "package" -> s
                s == plan.oldPkg -> if (e.getName(false) == "data") s else plan.newPkg
                else -> plan.map[s] ?: s
            }
            if (n != s) { a.setValueAsString(n); changed = true }
        }
        return changed
    }
}
