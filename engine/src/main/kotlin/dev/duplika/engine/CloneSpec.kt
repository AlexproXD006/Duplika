package dev.duplika.engine

/** [image]: PNG cuadrado a sangre completa (el lanzador aplica su propia máscara). */
class IconSpec(val image: ByteArray)

data class CloneSpec(
    val packageName: String,
    val label: String? = null,
    val versionName: String? = null,
    val versionCode: Int? = null,
    val icon: IconSpec? = null,
    val replacePackageInCode: Boolean = true,
    val renameActions: Boolean = false,
    val freeOrientation: Boolean = false,
    val allowBackup: Boolean? = null,
    val debuggable: Boolean? = null,
    /** Android 14+ rechaza apps con un targetSdk demasiado antiguo (24 en Android 16 y 17). */
    val minTargetSdk: Int = 24,
) {
    companion object {
        private val PKG = Regex("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)+")
        private val RESERVED = setOf("abstract", "boolean", "break", "byte", "case", "catch", "char", "class", "const", "continue", "default", "do", "double", "else", "enum", "extends", "final", "float", "for", "if", "int", "interface", "long", "native", "new", "package", "private", "public", "return", "short", "static", "super", "switch", "this", "throw", "try", "void", "while")

        fun validatePackage(p: String): String? = when {
            p.length > 127 -> "Máximo 127 caracteres"
            !PKG.matches(p) -> "Usa letras, números y _ en al menos dos partes separadas por puntos"
            p.split('.').any { it in RESERVED } -> "Contiene una palabra reservada"
            else -> null
        }

        /** Primer identificador libre con la forma paquete.clon1, .clon2, ... */
        fun suggestPackage(original: String, taken: (String) -> Boolean): String {
            var n = 1
            while (taken("$original.clon$n")) n++
            return "$original.clon$n"
        }
    }
}
