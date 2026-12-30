package dev.duplika.engine.dex

/** Buffer de bytes little-endian que crece, con posiciones absolutas (base del fichero DEX de salida). */
internal class Buf(initial: Int = 1024) {
    var a = ByteArray(initial)
        private set
    var n = 0

    private fun need(k: Int) {
        if (n + k > a.size) a = a.copyOf(maxOf(a.size + (a.size shr 1), n + k))
    }

    fun u1(v: Int) { need(1); a[n++] = v.toByte() }
    fun u2(v: Int) { need(2); a[n++] = v.toByte(); a[n++] = (v shr 8).toByte() }
    fun u4(v: Int) { need(4); put4(n, v); n += 4 }
    fun put2(p: Int, v: Int) { a[p] = v.toByte(); a[p + 1] = (v shr 8).toByte() }
    fun put4(p: Int, v: Int) {
        a[p] = v.toByte(); a[p + 1] = (v shr 8).toByte(); a[p + 2] = (v shr 16).toByte(); a[p + 3] = (v shr 24).toByte()
    }

    fun uleb(value: Int) {
        var v = value
        while (v and 0x7f.inv() != 0) { u1((v and 0x7f) or 0x80); v = v ushr 7 }
        u1(v)
    }

    fun sleb(value: Int) {
        var v = value
        while (true) {
            val b = v and 0x7f
            v = v shr 7
            if ((v == 0 && b and 0x40 == 0) || (v == -1 && b and 0x40 != 0)) { u1(b); return }
            u1(b or 0x80)
        }
    }

    fun bytes(src: ByteArray, off: Int, len: Int) { need(len); System.arraycopy(src, off, a, n, len); n += len }
    fun zeros(k: Int) { need(k); java.util.Arrays.fill(a, n, n + k, 0); n += k }
    fun align4() { while (n and 3 != 0) u1(0) }
}

/** Mapa Int->Int de direccionamiento abierto; la clave 0 no se usa (offset 0 = "sin dato" en DEX). */
internal class IntMap(cap: Int = 64) {
    private var k = IntArray(Integer.highestOneBit(maxOf(cap, 16)) * 2)
    private var v = IntArray(k.size)
    var size = 0
        private set

    private fun slot(key: Int, keys: IntArray): Int {
        var i = (key * -0x61c88647 ushr 7) and (keys.size - 1)
        while (keys[i] != 0 && keys[i] != key) i = (i + 1) and (keys.size - 1)
        return i
    }

    operator fun contains(key: Int) = k[slot(key, k)] == key && key != 0
    operator fun get(key: Int): Int {
        if (key == 0) return 0
        val i = slot(key, k)
        check(k[i] == key) { "offset DEX sin mapear: $key" }
        return v[i]
    }

    operator fun set(key: Int, value: Int) {
        if (size * 2 >= k.size) {
            val ok = k; val ov = v
            k = IntArray(ok.size * 2); v = IntArray(k.size)
            for (i in ok.indices) if (ok[i] != 0) { val s = slot(ok[i], k); k[s] = ok[i]; v[s] = ov[i] }
        }
        val i = slot(key, k)
        if (k[i] == 0) { k[i] = key; size++ }
        v[i] = value
    }
}
