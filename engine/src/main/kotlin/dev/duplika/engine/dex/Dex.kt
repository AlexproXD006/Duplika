package dev.duplika.engine.dex

class DexFormatException(msg: String) : Exception(msg)

/**
 * Lector DEX perezoso: solo guarda el array original y lee tablas bajo demanda, de modo que abrir
 * un DEX de 10 MB cuesta 10 MB y no cientos.
 */
class Dex(val b: ByteArray) {
    val version: Int
    val stringCount: Int; private val stringOff: Int
    val typeCount: Int; private val typeOff: Int
    val protoCount: Int; private val protoOff: Int
    val fieldCount: Int; private val fieldOff: Int
    val methodCount: Int; private val methodOff: Int
    val classCount: Int; private val classOff: Int
    var callSiteCount = 0; private set
    private var callSiteOff = 0
    var methodHandleCount = 0; private set
    private var methodHandleOff = 0

    init {
        if (b.size < 0x70 || b[0] != 'd'.code.toByte() || b[1] != 'e'.code.toByte() || b[2] != 'x'.code.toByte() || b[3] != 10.toByte())
            throw DexFormatException("No es un fichero DEX")
        version = String(b, 4, 3, Charsets.ISO_8859_1).toIntOrNull() ?: throw DexFormatException("Versión DEX ilegible")
        if (version >= 41) throw DexFormatException("DEX v$version (contenedor) no soportado")
        stringCount = u4(56); stringOff = u4(60)
        typeCount = u4(64); typeOff = u4(68)
        protoCount = u4(72); protoOff = u4(76)
        fieldCount = u4(80); fieldOff = u4(84)
        methodCount = u4(88); methodOff = u4(92)
        classCount = u4(96); classOff = u4(100)
        val map = u4(52)
        if (map != 0) for (i in 0 until u4(map)) {
            val p = map + 4 + i * 12
            when (u2(p)) {
                7 -> { callSiteCount = u4(p + 4); callSiteOff = u4(p + 8) }
                8 -> { methodHandleCount = u4(p + 4); methodHandleOff = u4(p + 8) }
            }
        }
    }

    fun u1(p: Int) = b[p].toInt() and 0xff
    fun u2(p: Int) = (b[p].toInt() and 0xff) or ((b[p + 1].toInt() and 0xff) shl 8)
    fun u4(p: Int) = u2(p) or (u2(p + 2) shl 16)

    fun stringDataOff(i: Int) = u4(stringOff + i * 4)
    fun typeString(i: Int) = u4(typeOff + i * 4)
    fun protoShorty(i: Int) = u4(protoOff + i * 12)
    fun protoReturn(i: Int) = u4(protoOff + i * 12 + 4)
    fun protoParams(i: Int) = u4(protoOff + i * 12 + 8)
    fun fieldClass(i: Int) = u2(fieldOff + i * 8)
    fun fieldType(i: Int) = u2(fieldOff + i * 8 + 2)
    fun fieldName(i: Int) = u4(fieldOff + i * 8 + 4)
    fun methodClass(i: Int) = u2(methodOff + i * 8)
    fun methodProto(i: Int) = u2(methodOff + i * 8 + 2)
    fun methodName(i: Int) = u4(methodOff + i * 8 + 4)
    /** Campo [f] (0..7) de la definición de clase [i], en el orden del formato DEX. */
    fun classDef(i: Int, f: Int) = u4(classOff + i * 32 + f * 4)
    fun callSite(i: Int) = u4(callSiteOff + i * 4)
    fun methodHandleKind(i: Int) = u2(methodHandleOff + i * 8)
    fun methodHandleRef(i: Int) = u2(methodHandleOff + i * 8 + 4)

    /** Longitud en bytes MUTF-8 de la cadena que empieza en [p] (sin el NUL final). */
    fun cstrLen(p: Int): Int { var q = p; while (b[q] != 0.toByte()) q++; return q - p }

    fun string(i: Int): String {
        val c = Cur(this, stringDataOff(i))
        val out = CharArray(c.uleb())
        var p = c.p
        for (k in out.indices) {
            val x = u1(p++)
            out[k] = when {
                x < 0x80 -> x
                x and 0xe0 == 0xc0 -> ((x and 0x1f) shl 6) or (u1(p++) and 0x3f)
                else -> { val y = u1(p++); ((x and 0x0f) shl 12) or ((y and 0x3f) shl 6) or (u1(p++) and 0x3f) }
            }.toChar()
        }
        return String(out)
    }

    /** Índice de [s] en la tabla (ordenada por UTF-16) o -(punto de inserción)-1. */
    fun findString(s: String): Int {
        var lo = 0; var hi = stringCount - 1
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            val c = string(mid).compareTo(s)
            if (c < 0) lo = mid + 1 else if (c > 0) hi = mid - 1 else return mid
        }
        return -(lo + 1)
    }

    fun typeName(i: Int) = string(typeString(i))
    fun className(i: Int) = typeName(classDef(i, 0))
    fun classNames(): List<String> = List(classCount) { className(it) }

    fun findClass(descriptor: String): Int = (0 until classCount).firstOrNull { className(it) == descriptor } ?: -1

    /** Recorre los `code_item` de la clase [i]. */
    fun forEachCode(i: Int, f: (methodIdx: Int, codeOff: Int) -> Unit) {
        val off = classDef(i, 6)
        if (off == 0) return
        val c = Cur(this, off)
        val sf = c.uleb(); val inf = c.uleb(); val dm = c.uleb(); val vm = c.uleb()
        repeat(sf + inf) { c.uleb(); c.uleb() }
        for (count in intArrayOf(dm, vm)) {
            var idx = 0
            repeat(count) { idx += c.uleb(); c.uleb(); val code = c.uleb(); if (code != 0) f(idx, code) }
        }
    }

    /** Recorre las instrucciones de un `code_item`: posición en bytes y opcode. */
    inline fun forEachInsn(codeOff: Int, f: (pos: Int, op: Int) -> Unit) {
        val base = codeOff + 16
        val end = base + u4(codeOff + 12) * 2
        var p = base
        while (p < end) {
            val op = u1(p)
            val units = if (op == 0 && u1(p + 1) != 0) payloadUnits(p) else Ops.length(op)
            if (op != 0) f(p, op)
            p += units * 2
        }
    }

    fun payloadUnits(p: Int): Int = when (u2(p)) {
        0x0100 -> u2(p + 2) * 2 + 4
        0x0200 -> u2(p + 2) * 4 + 2
        0x0300 -> ((u4(p + 4).toLong() * u2(p + 2) + 1) / 2 + 4).toInt()
        else -> 1
    }

    /** Clases cuyo código carga alguna de las cadenas indicadas. */
    fun classesUsingStrings(ids: Set<Int>): Map<Int, Set<Int>> {
        val r = LinkedHashMap<Int, MutableSet<Int>>()
        for (c in 0 until classCount) forEachCode(c) { _, code ->
            forEachInsn(code) { p, op ->
                val s = if (op == 0x1a) u2(p + 2) else if (op == 0x1b) u4(p + 2) else -1
                if (s >= 0 && s in ids) r.getOrPut(c) { LinkedHashSet() }.add(s)
            }
        }
        return r
    }

    /** Todas las cadenas literales que carga el código (excluye nombres de clases, métodos, etc.). */
    fun literalStringIds(): java.util.BitSet {
        val used = java.util.BitSet(stringCount)
        for (c in 0 until classCount) forEachCode(c) { _, code ->
            forEachInsn(code) { p, op -> if (op == 0x1a) used.set(u2(p + 2)) else if (op == 0x1b) used.set(u4(p + 2)) }
        }
        return used
    }
}

/** Cursor de lectura con LEB128. */
class Cur(private val d: Dex, var p: Int) {
    fun u1() = d.u1(p++)
    fun uleb(): Int {
        var r = 0; var s = 0
        while (true) { val x = d.u1(p++); r = r or ((x and 0x7f) shl s); if (x and 0x80 == 0) return r; s += 7 }
    }
    fun sleb(): Int {
        var r = 0; var s = 0
        while (true) {
            val x = d.u1(p++); r = r or ((x and 0x7f) shl s); s += 7
            if (x and 0x80 == 0) return if (s < 32 && x and 0x40 != 0) r or (-1 shl s) else r
        }
    }
}

/** Tabla de instrucciones Dalvik: longitud (en unidades de 16 bits) y tipo de índice que contienen. */
object Ops {
    const val NONE = 0; const val STRING = 1; const val STRING32 = 2; const val TYPE = 3; const val FIELD = 4
    const val METHOD = 5; const val POLY = 6; const val CALL_SITE = 7; const val HANDLE = 8; const val PROTO = 9

    private val len = ByteArray(256) { 1 }
    private val kind = ByteArray(256)

    private fun l(r: IntRange, n: Int) = r.forEach { len[it] = n.toByte() }
    private fun k(r: IntRange, n: Int) = r.forEach { kind[it] = n.toByte() }

    init {
        for (o in intArrayOf(0x02, 0x05, 0x08, 0x13, 0x15, 0x16, 0x19, 0x1a, 0x1c, 0x1f, 0x20, 0x22, 0x23, 0x29)) l(o..o, 2)
        for (o in intArrayOf(0x03, 0x06, 0x09, 0x14, 0x17, 0x1b, 0x24, 0x25, 0x26, 0x2a, 0x2b, 0x2c)) l(o..o, 3)
        l(0x18..0x18, 5)
        l(0x2d..0x3d, 2); l(0x44..0x6d, 2); l(0x6e..0x72, 3); l(0x74..0x78, 3)
        l(0x90..0xaf, 2); l(0xd0..0xe2, 2)
        l(0xfa..0xfb, 4); l(0xfc..0xfd, 3); l(0xfe..0xff, 2)
        k(0x1a..0x1a, STRING); k(0x1b..0x1b, STRING32)
        for (o in intArrayOf(0x1c, 0x1f, 0x20, 0x22, 0x23, 0x24, 0x25)) k(o..o, TYPE)
        k(0x52..0x6d, FIELD); k(0x6e..0x72, METHOD); k(0x74..0x78, METHOD)
        k(0xfa..0xfb, POLY); k(0xfc..0xfd, CALL_SITE); k(0xfe..0xfe, HANDLE); k(0xff..0xff, PROTO)
    }

    fun length(op: Int): Int = len[op].toInt()
    fun kind(op: Int): Int = kind[op].toInt()
}
