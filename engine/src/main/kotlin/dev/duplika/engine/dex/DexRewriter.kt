package dev.duplika.engine.dex

import java.security.MessageDigest
import java.util.BitSet
import java.util.zip.Adler32

/**
 * Reescribe un DEX completo o un subconjunto de clases, cambiando de paso cadenas literales.
 *
 * El formato exige que las tablas de identificadores estén ordenadas, así que cambiar una cadena
 * desplaza índices por todo el fichero. En lugar de materializar el DEX como objetos, se recorre
 * el original traduciendo índices sobre la marcha y se emite uno nuevo sección a sección.
 */
class DexRewriter private constructor(
    private val d: Dex,
    private val classes: IntArray,
    private val subset: Boolean,
    private val replace: Map<Int, String>,
) {
    private interface Ref {
        fun s(i: Int): Int; fun t(i: Int): Int; fun p(i: Int): Int; fun f(i: Int): Int
        fun m(i: Int): Int; fun cs(i: Int): Int; fun mh(i: Int): Int
    }

    // ---- Pasada 1: qué identificadores se usan (solo al extraer un subconjunto) ----

    private inner class Collect : Ref {
        val s = BitSet(); val t = BitSet(); val p = BitSet(); val f = BitSet(); val m = BitSet(); val cs = BitSet(); val mh = BitSet()
        private val scratch = Buf()
        override fun s(i: Int): Int { s.set(i); return i }
        override fun t(i: Int): Int { if (!t[i]) { t.set(i); s(d.typeString(i)) }; return i }
        override fun p(i: Int): Int {
            if (!p[i]) { p.set(i); s(d.protoShorty(i)); t(d.protoReturn(i)); types(d.protoParams(i)) }
            return i
        }
        override fun f(i: Int): Int {
            if (!f[i]) { f.set(i); t(d.fieldClass(i)); t(d.fieldType(i)); s(d.fieldName(i)) }
            return i
        }
        override fun m(i: Int): Int {
            if (!m[i]) { m.set(i); t(d.methodClass(i)); p(d.methodProto(i)); s(d.methodName(i)) }
            return i
        }
        override fun cs(i: Int): Int {
            if (!cs[i]) { cs.set(i); scratch.n = 0; array(Cur(d, d.callSite(i)), scratch, this) }
            return i
        }
        override fun mh(i: Int): Int {
            if (!mh[i]) { mh.set(i); if (d.methodHandleKind(i) < 4) f(d.methodHandleRef(i)) else m(d.methodHandleRef(i)) }
            return i
        }
        fun types(off: Int) { if (off != 0) for (k in 0 until d.u4(off)) t(d.u2(off + 4 + k * 2)) }
    }

    // ---- Pasada 2: traducción índice viejo -> índice nuevo ----

    private inner class Remap(c: Collect?) : Ref {
        val types = ids(c?.t, d.typeCount); val protos = ids(c?.p, d.protoCount); val fields = ids(c?.f, d.fieldCount)
        val methods = ids(c?.m, d.methodCount); val callSites = ids(c?.cs, d.callSiteCount); val handles = ids(c?.mh, d.methodHandleCount)
        private val tm = inv(types, d.typeCount); private val pm = inv(protos, d.protoCount); private val fm = inv(fields, d.fieldCount)
        private val mm = inv(methods, d.methodCount); private val cm = inv(callSites, d.callSiteCount); private val hm = inv(handles, d.methodHandleCount)
        private val sm = IntArray(d.stringCount) { -1 }
        /** Tabla nueva: >=0 cadena original, <0 cadena nueva número -(x)-1. */
        val strings: IntArray
        val added: List<String>

        init {
            val used = c?.s
            val kept = BitSet(d.stringCount)
            if (used == null) kept.set(0, d.stringCount) else kept.or(used)
            replace.keys.forEach { kept.clear(it) }
            val fresh = java.util.TreeMap<String, Int>()
            val aliases = HashMap<String, Int>()
            for ((old, s) in replace) if (used == null || used[old]) {
                val at = d.findString(s)
                if (at >= 0 && at !in replace) { kept.set(at); aliases[s] = at } else fresh[s] = if (at >= 0) at else -at - 1
            }
            added = fresh.keys.toList()
            val pos = IntArray(added.size) { fresh.getValue(added[it]) }
            val out = IntArray(kept.cardinality() + added.size)
            var n = 0; var a = 0; var i = kept.nextSetBit(0)
            while (i >= 0 || a < added.size) {
                if (a < added.size && (i < 0 || pos[a] <= i)) out[n++] = -(a++) - 1
                else { sm[i] = n; out[n++] = i; i = kept.nextSetBit(i + 1) }
            }
            strings = out
            val newIndex = HashMap<String, Int>()
            for (k in out.indices) if (out[k] < 0) newIndex[added[-out[k] - 1]] = k
            for ((old, s) in replace) sm[old] = newIndex[s] ?: aliases[s]?.let { sm[it] } ?: -1
        }

        private fun ids(b: BitSet?, count: Int): IntArray =
            if (b == null) IntArray(count) { it } else IntArray(b.cardinality()).also { r ->
                var i = b.nextSetBit(0); var n = 0
                while (i >= 0) { r[n++] = i; i = b.nextSetBit(i + 1) }
            }
        private fun inv(ids: IntArray, count: Int) = IntArray(count) { -1 }.also { r -> ids.forEachIndexed { n, o -> r[o] = n } }

        override fun s(i: Int) = sm[i]; override fun t(i: Int) = tm[i]; override fun p(i: Int) = pm[i]
        override fun f(i: Int) = fm[i]; override fun m(i: Int) = mm[i]; override fun cs(i: Int) = cm[i]; override fun mh(i: Int) = hm[i]
    }

    // ---- Traducción de cada estructura ----

    private fun index(o: Buf, type: Int, v: Int) {
        val size = if (v ushr 8 == 0) 1 else if (v ushr 16 == 0) 2 else if (v ushr 24 == 0) 3 else 4
        o.u1(((size - 1) shl 5) or type)
        for (k in 0 until size) o.u1(v ushr (8 * k))
    }

    private fun value(c: Cur, o: Buf, r: Ref) {
        val h = c.u1(); val arg = h ushr 5; val type = h and 0x1f
        fun raw(): Int { var v = 0; for (k in 0..arg) v = v or (c.u1() shl (8 * k)); return v }
        when (type) {
            0x15 -> index(o, type, r.p(raw())); 0x16 -> index(o, type, r.mh(raw()))
            0x17 -> index(o, type, r.s(raw())); 0x18 -> index(o, type, r.t(raw()))
            0x19, 0x1b -> index(o, type, r.f(raw())); 0x1a -> index(o, type, r.m(raw()))
            0x1c -> { o.u1(h); array(c, o, r) }
            0x1d -> { o.u1(h); annotation(c, o, r) }
            0x1e, 0x1f -> o.u1(h)
            else -> { o.u1(h); repeat(arg + 1) { o.u1(c.u1()) } }
        }
    }

    private fun array(c: Cur, o: Buf, r: Ref) { val n = c.uleb(); o.uleb(n); repeat(n) { value(c, o, r) } }

    private fun annotation(c: Cur, o: Buf, r: Ref) {
        o.uleb(r.t(c.uleb())); val n = c.uleb(); o.uleb(n)
        repeat(n) { o.uleb(r.s(c.uleb())); value(c, o, r) }
    }

    private fun debug(off: Int, o: Buf, r: Ref) {
        val c = Cur(d, off)
        fun sp1() { val v = c.uleb(); o.uleb(if (v == 0) 0 else r.s(v - 1) + 1) }
        fun tp1() { val v = c.uleb(); o.uleb(if (v == 0) 0 else r.t(v - 1) + 1) }
        o.uleb(c.uleb()); val n = c.uleb(); o.uleb(n); repeat(n) { sp1() }
        while (true) {
            val op = c.u1(); o.u1(op)
            when (op) {
                0 -> return
                1, 5, 6 -> o.uleb(c.uleb())
                2 -> o.sleb(c.sleb())
                3 -> { o.uleb(c.uleb()); sp1(); tp1() }
                4 -> { o.uleb(c.uleb()); sp1(); tp1(); sp1() }
                9 -> sp1()
            }
        }
    }

    private fun code(off: Int, debugOff: Int, o: Buf, r: Ref) {
        val tries = d.u2(off + 6); val units = d.u4(off + 12)
        val start = o.n
        o.bytes(d.b, off, 16 + units * 2)
        o.put4(start + 8, debugOff)
        val delta = start - off
        d.forEachInsn(off) { p, op ->
            when (Ops.kind(op)) {
                Ops.STRING -> o.put2(p + 2 + delta, r.s(d.u2(p + 2)).also {
                    if (it > 0xffff) throw DexFormatException("El cambio desborda el índice de 16 bits de const-string")
                })
                Ops.STRING32 -> o.put4(p + 2 + delta, r.s(d.u4(p + 2)))
                Ops.TYPE -> o.put2(p + 2 + delta, r.t(d.u2(p + 2)))
                Ops.FIELD -> o.put2(p + 2 + delta, r.f(d.u2(p + 2)))
                Ops.METHOD -> o.put2(p + 2 + delta, r.m(d.u2(p + 2)))
                Ops.POLY -> { o.put2(p + 2 + delta, r.m(d.u2(p + 2))); o.put2(p + 6 + delta, r.p(d.u2(p + 6))) }
                Ops.CALL_SITE -> o.put2(p + 2 + delta, r.cs(d.u2(p + 2)))
                Ops.HANDLE -> o.put2(p + 2 + delta, r.mh(d.u2(p + 2)))
                Ops.PROTO -> o.put2(p + 2 + delta, r.p(d.u2(p + 2)))
            }
        }
        if (tries == 0) return
        var p = off + 16 + units * 2
        if (units and 1 != 0) { o.u2(0); p += 2 }
        val triesOut = o.n
        o.bytes(d.b, p, tries * 8)
        val list = p + tries * 8; val listOut = o.n
        val c = Cur(d, list); val moved = IntMap(tries)
        val n = c.uleb(); o.uleb(n)
        repeat(n) {
            moved[c.p - list] = o.n - listOut
            val size = c.sleb(); o.sleb(size)
            repeat(Math.abs(size)) { o.uleb(r.t(c.uleb())); o.uleb(c.uleb()) }
            if (size <= 0) o.uleb(c.uleb())
        }
        for (k in 0 until tries) o.put2(triesOut + k * 8 + 6, moved[d.u2(p + k * 8 + 6)])
    }

    private fun classData(off: Int, o: Buf, r: Ref, codeOff: (Int) -> Int) {
        val c = Cur(d, off)
        val n = IntArray(4) { c.uleb() }
        n.forEach { o.uleb(it) }
        for (g in 0..3) {
            var old = 0; var prev = 0
            repeat(n[g]) {
                old += c.uleb()
                val now = if (g < 2) r.f(old) else r.m(old)
                o.uleb(now - prev); prev = now
                o.uleb(c.uleb())
                if (g >= 2) o.uleb(codeOff(c.uleb()))
            }
        }
    }

    // ---- Anotaciones: directorio -> (conjuntos, listas de conjuntos) ----

    private inline fun directory(off: Int, set: (Int) -> Unit, refList: (Int) -> Unit) {
        if (d.u4(off) != 0) set(d.u4(off))
        val n = d.u4(off + 4) + d.u4(off + 8)
        for (k in 0 until n) set(d.u4(off + 16 + k * 8 + 4))
        for (k in 0 until d.u4(off + 12)) refList(d.u4(off + 16 + (n + k) * 8 + 4))
    }

    private fun annotationSets(cls: Int, f: (Int) -> Unit) {
        val dir = d.classDef(cls, 5)
        if (dir != 0) directory(dir, f) { l -> for (k in 0 until d.u4(l)) { val s = d.u4(l + 4 + k * 4); if (s != 0) f(s) } }
    }

    private fun collect(): Collect {
        val c = Collect(); val o = Buf()
        for (k in classes) {
            c.t(d.classDef(k, 0))
            d.classDef(k, 2).let { if (it != -1) c.t(it) }
            c.types(d.classDef(k, 3))
            d.classDef(k, 4).let { if (it != -1) c.s(it) }
            d.classDef(k, 6).let { if (it != 0) { o.n = 0; classData(it, o, c) { 0 } } }
            d.classDef(k, 7).let { if (it != 0) { o.n = 0; array(Cur(d, it), o, c) } }
            d.forEachCode(k) { _, code ->
                o.n = 0; code(code, 0, o, c)
                val dbg = d.u4(code + 8); if (dbg != 0) { o.n = 0; debug(dbg, o, c) }
            }
            annotationSets(k) { s ->
                for (i in 0 until d.u4(s)) { o.n = 0; annotation(Cur(d, d.u4(s + 4 + i * 4) + 1), o, c) }
            }
        }
        return c
    }

    private class Section(val type: Int, val count: Int, val off: Int)

    private fun write(): ByteArray {
        val r = Remap(if (subset) collect() else null)
        val o = Buf(if (subset) 16384 else d.b.size + 65536)
        val sections = ArrayList<Section>()

        var top = 0x70
        fun table(type: Int, count: Int, size: Int): Int {
            if (count == 0) return 0
            val at = top; top += count * size; sections += Section(type, count, at); return at
        }
        sections += Section(0, 1, 0)
        val strOff = table(1, r.strings.size, 4); val typeOff = table(2, r.types.size, 4)
        val protoOff = table(3, r.protos.size, 12); val fieldOff = table(4, r.fields.size, 8)
        val methodOff = table(5, r.methods.size, 8); val classOff = table(6, classes.size, 32)
        val csOff = table(7, r.callSites.size, 4); val mhOff = table(8, r.handles.size, 8)
        o.zeros(top)

        /** Emite cada elemento distinto una sola vez y devuelve la traducción de offsets. */
        fun section(type: Int, align: Boolean, visit: (emit: (Int, () -> Unit) -> Unit) -> Unit): IntMap {
            val m = IntMap(); var first = 0
            visit { old, body ->
                if (old != 0 && old !in m) {
                    if (align) o.align4()
                    if (m.size == 0) first = o.n
                    m[old] = o.n; body()
                }
            }
            if (m.size > 0) sections += Section(type, m.size, first)
            return m
        }

        // Cadenas
        sections += Section(0x2002, r.strings.size, o.n)
        r.strings.forEachIndexed { n, s ->
            o.put4(strOff + n * 4, o.n)
            if (s >= 0) {
                val p = d.stringDataOff(s); val c = Cur(d, p); c.uleb()
                o.bytes(d.b, p, c.p - p + d.cstrLen(c.p) + 1)
            } else mutf8(r.added[-s - 1], o)
        }

        val typeLists = section(0x1001, true) { emit ->
            fun list(off: Int) = emit(off) { val n = d.u4(off); o.u4(n); for (k in 0 until n) o.u2(r.t(d.u2(off + 4 + k * 2))) }
            r.protos.forEach { list(d.protoParams(it)) }
            classes.forEach { list(d.classDef(it, 3)) }
        }
        val debugs = section(0x2003, false) { emit ->
            for (k in classes) d.forEachCode(k) { _, c -> val x = d.u4(c + 8); emit(x) { debug(x, o, r) } }
        }
        val codes = section(0x2001, true) { emit ->
            for (k in classes) d.forEachCode(k) { _, c -> emit(c) { code(c, debugs[d.u4(c + 8)], o, r) } }
        }
        val annotations = section(0x2004, false) { emit ->
            for (k in classes) annotationSets(k) { s ->
                for (i in 0 until d.u4(s)) { val a = d.u4(s + 4 + i * 4); emit(a) { o.u1(d.u1(a)); annotation(Cur(d, a + 1), o, r) } }
            }
        }
        val sets = section(0x1003, true) { emit ->
            for (k in classes) annotationSets(k) { s ->
                emit(s) { val n = d.u4(s); o.u4(n); for (i in 0 until n) o.u4(annotations[d.u4(s + 4 + i * 4)]) }
            }
        }
        val refLists = section(0x1002, true) { emit ->
            for (k in classes) d.classDef(k, 5).let { dir ->
                if (dir != 0) directory(dir, {}) { l -> emit(l) { val n = d.u4(l); o.u4(n); for (i in 0 until n) o.u4(sets[d.u4(l + 4 + i * 4)]) } }
            }
        }
        val directories = section(0x2006, true) { emit ->
            for (k in classes) d.classDef(k, 5).let { dir ->
                emit(dir) {
                    val nf = d.u4(dir + 4); val nm = d.u4(dir + 8); val np = d.u4(dir + 12)
                    o.u4(sets[d.u4(dir)]); o.u4(nf); o.u4(nm); o.u4(np)
                    for (i in 0 until nf + nm + np) {
                        val p = dir + 16 + i * 8; val x = d.u4(p)
                        o.u4(if (i < nf) r.f(x) else r.m(x))
                        o.u4(if (i < nf + nm) sets[d.u4(p + 4)] else refLists[d.u4(p + 4)])
                    }
                }
            }
        }
        val arrays = section(0x2005, false) { emit ->
            for (k in classes) d.classDef(k, 7).let { a -> emit(a) { array(Cur(d, a), o, r) } }
            r.callSites.forEach { val a = d.callSite(it); emit(a) { array(Cur(d, a), o, r) } }
        }
        val datas = section(0x2000, false) { emit ->
            for (k in classes) d.classDef(k, 6).let { x -> emit(x) { classData(x, o, r) { codes[it] } } }
        }

        // Tablas de identificadores
        r.types.forEachIndexed { n, i -> o.put4(typeOff + n * 4, r.s(d.typeString(i))) }
        r.protos.forEachIndexed { n, i ->
            val p = protoOff + n * 12
            o.put4(p, r.s(d.protoShorty(i))); o.put4(p + 4, r.t(d.protoReturn(i))); o.put4(p + 8, typeLists[d.protoParams(i)])
        }
        r.fields.forEachIndexed { n, i ->
            val p = fieldOff + n * 8
            o.put2(p, r.t(d.fieldClass(i))); o.put2(p + 2, r.t(d.fieldType(i))); o.put4(p + 4, r.s(d.fieldName(i)))
        }
        r.methods.forEachIndexed { n, i ->
            val p = methodOff + n * 8
            o.put2(p, r.t(d.methodClass(i))); o.put2(p + 2, r.p(d.methodProto(i))); o.put4(p + 4, r.s(d.methodName(i)))
        }
        classes.forEachIndexed { n, i ->
            val p = classOff + n * 32
            o.put4(p, r.t(d.classDef(i, 0))); o.put4(p + 4, d.classDef(i, 1))
            o.put4(p + 8, d.classDef(i, 2).let { if (it == -1) -1 else r.t(it) })
            o.put4(p + 12, typeLists[d.classDef(i, 3)])
            o.put4(p + 16, d.classDef(i, 4).let { if (it == -1) -1 else r.s(it) })
            o.put4(p + 20, directories[d.classDef(i, 5)]); o.put4(p + 24, datas[d.classDef(i, 6)]); o.put4(p + 28, arrays[d.classDef(i, 7)])
        }
        r.callSites.forEachIndexed { n, i -> o.put4(csOff + n * 4, arrays[d.callSite(i)]) }
        r.handles.forEachIndexed { n, i ->
            val p = mhOff + n * 8; val kind = d.methodHandleKind(i); val ref = d.methodHandleRef(i)
            o.put2(p, kind); o.put2(p + 4, if (kind < 4) r.f(ref) else r.m(ref))
        }

        // Mapa y cabecera
        o.align4()
        val mapOff = o.n
        sections += Section(0x1000, 1, mapOff)
        o.u4(sections.size)
        sections.sortBy { it.off }
        for (s in sections) { o.u2(s.type); o.u2(0); o.u4(s.count); o.u4(s.off) }
        val a = o.a
        System.arraycopy(d.b, 0, a, 0, 8)
        fun h(p: Int, v: Int) = o.put4(p, v)
        h(32, o.n); h(36, 0x70); h(40, 0x12345678); h(44, 0); h(48, 0); h(52, mapOff)
        h(56, r.strings.size); h(60, strOff); h(64, r.types.size); h(68, typeOff); h(72, r.protos.size); h(76, protoOff)
        h(80, r.fields.size); h(84, fieldOff); h(88, r.methods.size); h(92, methodOff); h(96, classes.size); h(100, classOff)
        h(104, o.n - top); h(108, top)
        val out = if (a.size == o.n) a else a.copyOf(o.n)
        fixChecksums(out)
        return out
    }

    private fun mutf8(s: String, o: Buf) {
        o.uleb(s.length)
        for (ch in s) {
            val c = ch.code
            when {
                c in 1..0x7f -> o.u1(c)
                c < 0x800 -> { o.u1(0xc0 or (c shr 6)); o.u1(0x80 or (c and 0x3f)) }
                else -> { o.u1(0xe0 or (c shr 12)); o.u1(0x80 or ((c shr 6) and 0x3f)); o.u1(0x80 or (c and 0x3f)) }
            }
        }
        o.u1(0)
    }

    companion object {
        /**
         * Cambia cadenas literales en todo el DEX. Las cadenas que además son nombres de tipo, campo,
         * método o firma no se tocan, para no romper el enlazado. Devuelve null si no hay nada que cambiar.
         */
        fun replaceStrings(d: Dex, map: Map<String, String>): ByteArray? {
            val ids = HashMap<Int, String>()
            for ((k, v) in map) if (k != v) d.findString(k).let { if (it >= 0) ids[it] = v }
            if (ids.isEmpty()) return null
            for (i in 0 until d.typeCount) ids.remove(d.typeString(i))
            for (i in 0 until d.protoCount) ids.remove(d.protoShorty(i))
            for (i in 0 until d.fieldCount) ids.remove(d.fieldName(i))
            for (i in 0 until d.methodCount) ids.remove(d.methodName(i))
            if (ids.isEmpty()) return null
            return DexRewriter(d, IntArray(d.classCount) { it }, false, ids).write()
        }

        /** Extrae solo las clases indicadas a un DEX pequeño y autónomo. */
        fun extract(d: Dex, classes: Collection<Int>): ByteArray =
            DexRewriter(d, classes.toSortedSet().toIntArray(), true, emptyMap()).write()

        /** Copia íntegra sin cambios semánticos (para pruebas). */
        fun copy(d: Dex): ByteArray = DexRewriter(d, IntArray(d.classCount) { it }, false, emptyMap()).write()

        fun fixChecksums(dex: ByteArray) {
            val sha = MessageDigest.getInstance("SHA-1").run { update(dex, 32, dex.size - 32); digest() }
            System.arraycopy(sha, 0, dex, 12, 20)
            val v = Adler32().run { update(dex, 12, dex.size - 12); value.toInt() }
            for (k in 0..3) dex[8 + k] = (v ushr (8 * k)).toByte()
        }
    }
}
