package dev.duplika.engine
import dev.duplika.engine.dex.*
import java.io.File
import java.util.zip.ZipFile
import kotlin.test.*

val apkDir = File(System.getenv("DUPLIKA_APKS") ?: "none")
fun dexes(apk: File) = ZipFile(apk).use { z -> z.entries().asSequence().filter { it.name.matches(Regex("classes\\d*\\.dex")) }.associate { it.name to z.getInputStream(it).readBytes() } }

class DexTest {
    @Test fun rewriteAll() {
        val outDir = File(System.getenv("DUPLIKA_OUT") ?: "build/dexout").apply { deleteRecursively(); mkdirs() }
        for (apk in apkDir.listFiles { f -> f.name.endsWith(".apk") }!!) for ((n, b) in dexes(apk)) {
            val d = Dex(b)
            val t = System.currentTimeMillis()
            val c = DexRewriter.copy(d)
            val e = Dex(c)
            assertEquals(d.classNames(), e.classNames())
            assertContentEquals(c, DexRewriter.copy(e), "idempotente")
            val s = d.literalStringIds().stream().toArray().filter { d.string(it).startsWith("com.termux") || d.string(it).startsWith("org.schabi") }.associate { d.string(it) to d.string(it) + ".zz" } + mapOf("UTF-8" to "UTF-8ñ€x")
            val r = DexRewriter.replaceStrings(d, s)
            println("${apk.name} $n ${b.size} -> ${c.size} repl=${r?.size} ${System.currentTimeMillis() - t}ms")
            File(outDir, "${apk.nameWithoutExtension}-copy-$n").writeBytes(c)
            if (r != null) {
                val q = Dex(r); for (i in 1 until q.stringCount) assertTrue(q.string(i - 1) < q.string(i))
                File(outDir, "${apk.nameWithoutExtension}-repl-$n").writeBytes(r)
            }
            for (i in 0 until d.classCount step maxOf(1, d.classCount / 60)) {
                val x = DexRewriter.extract(d, listOf(i)); assertEquals(d.className(i), Dex(x).className(0))
                if (i % 7 == 0) File(outDir, "${apk.nameWithoutExtension}-one$i-$n").writeBytes(x)
            }
        }
    }
}
