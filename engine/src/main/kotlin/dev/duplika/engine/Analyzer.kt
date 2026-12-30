package dev.duplika.engine

import dev.duplika.engine.dex.Dex

enum class Level { OK, INFO, WARNING, BLOCKER }
data class Finding(val level: Level, val title: String, val detail: String)

/** Avisa antes de clonar de lo que probablemente dejará de funcionar. Es una estimación por indicios. */
object Analyzer {
    fun run(p: ApkProject): List<Finding> {
        val out = ArrayList<Finding>()
        val libs = p.modules.flatMap { m -> m.zip.entries.keys.filter { it.startsWith("lib/") }.map { it.substringAfterLast('/') } }.toSet()
        if (libs.any { it.startsWith("libpairip") }) out += Finding(Level.BLOCKER, "Protección de Google Play (PairIP)", "Comprueba la firma y el origen al arrancar. Lo normal es que el clon se cierre nada más abrirse.")
        val man = p.manifest(p.base)
        val perms = man.usesPermissions.toSet()
        var integrity = false; var license = "com.android.vending.CHECK_LICENSE" in perms; var signature = false; var google = false; var maps = false; var paths = false
        for (m in p.modules) for (n in p.dexNames(m)) {
            val d = runCatching { Dex(p.read(m, n)!!) }.getOrElse { out += Finding(Level.WARNING, "$n no se puede modificar", it.message.orEmpty()); null } ?: continue
            fun has(s: String) = d.findString(s) >= 0
            if (has("com.google.android.play.core.integrityservice.BIND_INTEGRITY_SERVICE")) integrity = true
            if (has("com.android.vending.licensing.ILicensingService")) license = true
            if (has("Lcom/google/android/gms/auth/api/signin/GoogleSignInOptions;") || has("Lcom/google/firebase/auth/FirebaseAuth;")) google = true
            if (has("Lcom/google/android/gms/maps/GoogleMap;")) maps = true
            val root = "/data/data/${p.packageName}"
            d.findString(root).let { val i = if (it < 0) -it - 1 else it; if (i < d.stringCount && d.string(i).startsWith(root)) paths = true }
            if (!signature) for (i in 0 until d.fieldCount) {
                if (d.string(d.fieldName(i)).let { it == "signatures" || it == "signingInfo" } && d.typeName(d.fieldClass(i)) == "Landroid/content/pm/PackageInfo;") { signature = true; break }
            }
        }
        if (integrity) out += Finding(Level.WARNING, "Play Integrity", "El servidor de la app puede rechazar el clon porque no viene de Google Play.")
        if (license) out += Finding(Level.WARNING, "Licencia de Google Play", "La comprobación de licencia fallará con otro identificador.")
        if (signature) out += Finding(Level.INFO, "Lee su propia firma", "A menudo es una librería sin consecuencias, pero algunas apps se cierran si la firma cambia.")
        if (google) out += Finding(Level.INFO, "Inicio de sesión con Google", "Está ligado a la firma original y suele fallar en el clon. Usa correo y contraseña si la app lo permite.")
        if (maps) out += Finding(Level.INFO, "Google Maps", "El mapa puede salir en blanco: la clave está restringida a la app original.")
        if (paths) out += Finding(Level.WARNING, "Rutas fijas en el código", "Usa rutas absolutas con su identificador. Se corrigen en el código Java, pero no dentro de librerías nativas ni de datos que descargue.")
        if (man.manifestElement.str(Attr.sharedUserId) != null) out += Finding(Level.INFO, "UID compartido", "El clon se separa del grupo: no verá los datos ni complementos de las apps hermanas.")
        val app = man.applicationElement
        val required = man.manifestElement.searchAttributeByResourceId(Attr.requiredSplitTypes.id)?.valueAsString.orEmpty().isNotEmpty() || app?.bool(Attr.isSplitRequired) == true || man.manifestElement.bool(Attr.isSplitRequired) == true
        if (required && p.modules.size == 1) out += Finding(Level.BLOCKER, "Faltan splits", "Este APK es solo una parte de la app. Clónala desde «App instalada» o usa el paquete .apks/.xapk completo.")
        val abis = p.modules.flatMap { m -> m.zip.entries.keys.filter { it.startsWith("lib/") }.map { it.split('/')[1] } }.toSet()
        if (abis.isNotEmpty() && "arm64-v8a" !in abis) out += Finding(Level.BLOCKER, "Sin librerías de 64 bits", "Solo incluye ${abis.joinToString()}. El Galaxy S25 Ultra únicamente ejecuta apps arm64-v8a.")
        p.notes.forEach { out += Finding(Level.WARNING, "Datos adicionales", it) }
        if (out.none { it.level >= Level.WARNING }) out.add(0, Finding(Level.OK, "Sin obstáculos detectados", "No se han encontrado protecciones conocidas que impidan el clon."))
        return out.sortedByDescending { if (it.level == Level.OK) 99 else it.level.ordinal }
    }
}
