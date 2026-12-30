package dev.duplika.engine

import com.reandroid.arsc.chunk.xml.AndroidManifestBlock
import dev.duplika.engine.dex.Dex

/**
 * Qué cadenas hay que renombrar para que original y clon convivan. Android rechaza la instalación si dos
 * apps declaran el mismo proveedor o el mismo permiso, así que esos nombres cambian aquí y en el código.
 */
class RenamePlan(val oldPkg: String, val newPkg: String, val map: Map<String, String>, val authorities: Map<String, String>) {
    val active get() = oldPkg != newPkg

    /** Mapa exacto de cadenas para un DEX concreto, incluidas las URIs content:// derivadas. */
    fun forDex(d: Dex, userEdits: Map<String, String>): Map<String, String> {
        val out = HashMap<String, String>(map)
        val scheme = "content://"
        if (authorities.isNotEmpty()) {
            var i = d.findString(scheme).let { if (it < 0) -it - 1 else it }
            while (i < d.stringCount) {
                val s = d.string(i++)
                if (!s.startsWith(scheme)) break
                val end = s.indexOf('/', scheme.length).let { if (it < 0) s.length else it }
                authorities[s.substring(scheme.length, end)]?.let { out[s] = scheme + it + s.substring(end) }
            }
        }
        // Rutas absolutas al almacenamiento privado escritas a mano en el código.
        if (active) for (root in arrayOf("/data/data/", "/data/user/0/")) {
            var i = d.findString(root + oldPkg).let { if (it < 0) -it - 1 else it }
            while (i < d.stringCount) {
                val s = d.string(i++)
                if (!s.startsWith(root + oldPkg)) break
                swap(s, oldPkg, newPkg).let { if (it != s) out[s] = it }
            }
        }
        for ((k, v) in userEdits) out[k] = map[v] ?: v
        return out
    }

    companion object {
        /** Sustituye [old] solo como nombre completo, no como prefijo de otra palabra (com.foo ≠ com.foobar). */
        fun swap(s: String, old: String, new: String): String =
            Regex("(?<![A-Za-z0-9_])" + Regex.escape(old) + "(?![A-Za-z0-9_])").replace(s, Regex.escapeReplacement(new))

        fun compute(manifests: List<AndroidManifestBlock>, resolve: (Int) -> List<String>, spec: CloneSpec): RenamePlan {
            val old = manifests.first().packageName!!; val new = spec.packageName
            if (old == new) return RenamePlan(old, new, emptyMap(), emptyMap())
            val map = LinkedHashMap<String, String>(); val auth = LinkedHashMap<String, String>()
            val tail = new.substringAfterLast('.')
            fun rename(s: String) = swap(s, old, new).let { if (it == s) "$s.$tail" else it }
            for (m in manifests) {
                val root = m.manifestElement ?: continue
                for (p in root.children("permission", "permission-group", "permission-tree")) p.str(Attr.named)?.let { map[it] = rename(it) }
                for (p in m.applicationElement?.children("provider").orEmpty()) {
                    val names = p.str(Attr.authorities)?.let { listOf(it) } ?: p.ref(Attr.authorities).takeIf { it != 0 }?.let(resolve).orEmpty()
                    for (a in names.flatMap { it.split(';') }) if (a.isNotBlank()) auth[a] = rename(a)
                }
                if (spec.renameActions) for (e in m.allElements()) if (e.getName(false) == "action")
                    e.str(Attr.named)?.let { a -> if (swap(a, old, new) != a) map[a] = swap(a, old, new) }
            }
            map.putAll(auth)
            if (spec.replacePackageInCode) map[old] = new
            return RenamePlan(old, new, map, auth)
        }
    }
}
