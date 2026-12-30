package dev.duplika.engine.zip

import java.io.*
import java.util.zip.CRC32
import java.util.zip.Deflater
import java.util.zip.Inflater
import java.util.zip.InflaterInputStream

class ZipEntryInfo internal constructor(
    val name: String, val method: Int, val crc: Int, val compressedSize: Long, val size: Long, internal val headerOffset: Long,
) {
    val stored get() = method != 8 // Android trata como STORED cualquier método que no sea DEFLATE
}

/**
 * Lector ZIP basado en el directorio central. Permite copiar entradas sin recomprimirlas, e ignora
 * (igual que Android) cabeceras locales y flags manipulados para confundir a otras herramientas.
 */
class ApkZip(val file: File) : Closeable {
    private val raf = RandomAccessFile(file, "r")
    val entries: Map<String, ZipEntryInfo>

    init {
        try { entries = readDirectory() } catch (e: Throwable) { raf.close(); throw e }
    }

    private fun readDirectory(): Map<String, ZipEntryInfo> {
        val len = raf.length()
        val tail = ByteArray(minOf(len, 65557L).toInt())
        raf.seek(len - tail.size); raf.readFully(tail)
        var e = tail.size - 22
        while (e >= 0 && le4(tail, e) != 0x06054b50) e--
        if (e < 0) throw IOException("${file.name}: no es un APK/ZIP válido")
        val count = le2(tail, e + 10); val size = le4(tail, e + 12).toLong() and 0xffffffffL; val off = le4(tail, e + 16).toLong() and 0xffffffffL
        if (off + size > len) throw IOException("${file.name}: directorio ZIP truncado")
        val cd = ByteArray(size.toInt())
        raf.seek(off); raf.readFully(cd)
        val out = LinkedHashMap<String, ZipEntryInfo>(count * 2)
        var p = 0
        while (p + 46 <= cd.size && le4(cd, p) == 0x02014b50) {
            val n = le2(cd, p + 28)
            val name = String(cd, p + 46, n, Charsets.UTF_8)
            val m = le2(cd, p + 10); val us = le4(cd, p + 24).toLong() and 0xffffffffL; val cs = le4(cd, p + 20).toLong() and 0xffffffffL
            if (!name.endsWith("/") && name !in out)
                out[name] = ZipEntryInfo(name, m, le4(cd, p + 16), if (m == 8) cs else us, us, le4(cd, p + 42).toLong() and 0xffffffffL)
            p += 46 + n + le2(cd, p + 30) + le2(cd, p + 32)
        }
        return out
    }

    /** Bytes tal cual están en el ZIP (posiblemente comprimidos). */
    fun rawStream(e: ZipEntryInfo): InputStream {
        val h = ByteArray(30)
        synchronized(raf) { raf.seek(e.headerOffset); raf.readFully(h) }
        if (le4(h, 0) != 0x04034b50) throw IOException("Cabecera local dañada: ${e.name}")
        var pos = e.headerOffset + 30 + le2(h, 26) + le2(h, 28)
        val end = pos + e.compressedSize
        return object : InputStream() {
            private val one = ByteArray(1)
            override fun read() = if (read(one, 0, 1) < 0) -1 else one[0].toInt() and 0xff
            override fun read(b: ByteArray, o: Int, l: Int): Int {
                if (l == 0) return 0
                if (pos >= end) return -1
                synchronized(raf) {
                    raf.seek(pos)
                    val r = raf.read(b, o, minOf(l.toLong(), end - pos).toInt())
                    if (r > 0) pos += r
                    return r
                }
            }
        }
    }

    fun stream(e: ZipEntryInfo): InputStream {
        val raw = rawStream(e)
        if (e.stored) return raw
        val inf = Inflater(true)
        // El byte extra lo exige Inflater con nowrap=true.
        return object : InflaterInputStream(SequenceInputStream(raw, ByteArrayInputStream(ByteArray(1))), inf, 16384) {
            override fun close() { super.close(); inf.end() }
        }
    }

    fun read(name: String): ByteArray? = entries[name]?.let { read(it) }
    fun read(e: ZipEntryInfo): ByteArray {
        if (e.size > Int.MAX_VALUE - 16) throw IOException("${e.name}: demasiado grande")
        return stream(e).use { s ->
            val b = ByteArray(e.size.toInt()); var n = 0
            while (n < b.size) { val r = s.read(b, n, b.size - n); if (r < 0) break; n += r }
            if (n == b.size) b else b.copyOf(n)
        }
    }

    override fun close() = raf.close()

    internal companion object {
        fun le2(b: ByteArray, p: Int) = (b[p].toInt() and 0xff) or ((b[p + 1].toInt() and 0xff) shl 8)
        fun le4(b: ByteArray, p: Int) = le2(b, p) or (le2(b, p + 2) shl 16)
    }
}

/** Escritor ZIP con la alineación que exige Android: 4 bytes en general y 16 KB para librerías nativas sin comprimir. */
class ApkZipWriter(file: File) : Closeable {
    private val out = BufferedOutputStream(FileOutputStream(file), 1 shl 16)
    private var pos = 0L
    private val central = ByteArrayOutputStream()
    private var count = 0
    private val names = HashSet<String>()

    fun has(name: String) = name in names

    fun copy(zip: ApkZip, e: ZipEntryInfo, name: String = e.name) {
        header(name, if (e.stored) 0 else 8, e.crc, e.compressedSize, e.size)
        zip.rawStream(e).use { s ->
            val b = ByteArray(1 shl 16); var left = e.compressedSize
            while (left > 0) { val r = s.read(b, 0, minOf(left, b.size.toLong()).toInt()); if (r < 0) throw IOException("Entrada truncada: ${e.name}"); out.write(b, 0, r); left -= r }
        }
        pos += e.compressedSize
    }

    fun add(name: String, data: ByteArray, store: Boolean) {
        val crc = CRC32().apply { update(data) }.value.toInt()
        if (store || data.isEmpty()) { header(name, 0, crc, data.size.toLong(), data.size.toLong()); out.write(data); pos += data.size; return }
        val d = Deflater(6, true)
        val bos = ByteArrayOutputStream(data.size / 2 + 64); val b = ByteArray(1 shl 15)
        d.setInput(data); d.finish()
        while (!d.finished()) bos.write(b, 0, d.deflate(b))
        d.end()
        header(name, 8, crc, bos.size().toLong(), data.size.toLong())
        bos.writeTo(out); pos += bos.size()
    }

    private fun header(name: String, method: Int, crc: Int, cs: Long, us: Long) {
        if (!names.add(name)) throw IOException("Entrada duplicada: $name")
        if (pos + cs > 0xfffffff0L) throw IOException("APK de más de 4 GB")
        val n = name.toByteArray(Charsets.UTF_8)
        val align = if (method != 0) 0 else if (name.endsWith(".so")) 16384 else 4
        var extra = 0
        if (align > 0) {
            val base = pos + 30 + n.size + 6
            extra = 6 + ((align - base % align) % align).toInt()
        }
        val h = ByteArrayOutputStream(64)
        fun w2(o: ByteArrayOutputStream, v: Int) { o.write(v); o.write(v shr 8) }
        fun w4(o: ByteArrayOutputStream, v: Int) { w2(o, v); w2(o, v ushr 16) }
        fun common(o: ByteArrayOutputStream) {
            w2(o, 0x0800); w2(o, method); w2(o, 0); w2(o, 0x0221)
            w4(o, crc); w4(o, cs.toInt()); w4(o, us.toInt()); w2(o, n.size)
        }
        w4(h, 0x04034b50); w2(h, 20); common(h); w2(h, extra); h.write(n)
        if (extra > 0) { w2(h, 0xd935); w2(h, extra - 4); w2(h, align); h.write(ByteArray(extra - 6)) }
        val c = central
        w4(c, 0x02014b50); w2(c, 20); w2(c, 20); common(c); w2(c, 0); w2(c, 0); w2(c, 0); w2(c, 0); w4(c, 0); w4(c, pos.toInt()); c.write(n)
        h.writeTo(out); pos += h.size(); count++
    }

    override fun close() {
        val e = ByteArrayOutputStream()
        fun w2(v: Int) { e.write(v); e.write(v shr 8) }
        fun w4(v: Int) { w2(v); w2(v ushr 16) }
        if (count > 0xffff) { out.close(); throw IOException("Demasiadas entradas: $count") }
        w4(0x06054b50); w2(0); w2(0); w2(count); w2(count); w4(central.size()); w4(pos.toInt()); w2(0)
        central.writeTo(out); e.writeTo(out); out.close()
    }
}
