package dev.duplika.engine
import java.io.ByteArrayOutputStream
import java.io.File
import java.awt.image.BufferedImage
import javax.imageio.ImageIO
import kotlin.test.*

class CloneTest {
    private val out = File(System.getenv("DUPLIKA_OUT") ?: "build/out").parentFile.resolve("clones").apply { mkdirs() }
    private val key by lazy { SigningKey.loadOrCreate(File(out, "test.p12"), "x".toCharArray()) }
    private fun png() = ByteArrayOutputStream().also { ImageIO.write(BufferedImage(432, 432, BufferedImage.TYPE_INT_ARGB).apply { createGraphics().run { color = java.awt.Color(0x3366ff); fillRect(0, 0, 432, 432) } }, "png", it) }.toByteArray()

    private fun project(n: String) = ApkProject.create(File(out, "p-$n-${System.nanoTime()}"), listOf(File(apkDir, "$n.apk")))
    private fun build(p: ApkProject, s: CloneSpec, name: String): BuildResult {
        val t = System.currentTimeMillis()
        val r = CloneBuilder(p, s, key, File(out, name)).build()
        println("$name: ${System.currentTimeMillis() - t} ms, ${r.apks.map { it.length() }}, avisos=${r.warnings}")
        return r
    }

    @Test fun simple() {
        for (n in listOf("newpipe", "termux")) {
            val p = project(n)
            println("$n: ${p.title} ${p.packageName} ${p.versionName}"); Analyzer.run(p).forEach { println("   $it") }
            val r = build(p, CloneSpec(p.packageName + ".clon1", label = "${p.title} 2", icon = IconSpec(png()), freeOrientation = true), "simple-$n")
            // El resultado debe poder importarse y clonarse otra vez.
            val q = ApkProject.create(File(out, "re-$n"), r.apks); assertEquals(p.packageName + ".clon1", q.packageName); assertEquals("${p.title} 2", q.title)
            val left = q.manifest(q.base).applicationElement!!.children("provider").mapNotNull { it.str(Attr.authorities) }
            println("   proveedores: $left"); assertTrue(left.all { "clon1" in it })
            q.close(); p.close()
        }
    }

    @Test fun advanced() {
        val p = project("newpipe"); val code = CodeTool(p, File(out, "tmp")); val m = p.base
        val classes = code.classes(m); println("clases: ${classes.size}")
        val c = classes.first { it.descriptor == "Lorg/schabi/newpipe/MainActivity;" }
        var t = System.currentTimeMillis()
        val smali = code.smali(c); println("smali ${smali.length} en ${System.currentTimeMillis() - t} ms\n" + smali.lines().take(12).joinToString("\n"))
        t = System.currentTimeMillis()
        val java = code.java(c); println("java ${java.length} en ${System.currentTimeMillis() - t} ms\n" + java.lines().filter { "import" !in it }.take(30).joinToString("\n"))
        assertTrue("class MainActivity" in java)
        assertFails { code.saveSmali(c, smali.replaceFirst("invoke-", "invocar-")) }
        val i = smali.indexOf("const-string"); val q0 = smali.indexOf('"', i); val q1 = smali.indexOf('"', q0 + 1)
        code.saveSmali(c, smali.substring(0, q0 + 1) + "EDITADO_POR_SMALI" + smali.substring(q1))
        assertTrue("EDITADO_POR_SMALI" in code.java(c))

        val hits = code.searchStrings("newpipe.net"); println("cadenas: ${hits.map { it.text }}"); println("usos: ${code.usages(hits[0].text)}")
        code.setString(hits[0].text, "https://example.org/clon")

        val r = ResourceTool(p, m); println("tipos: ${r.types()}")
        val s = r.items("string", "app_name").first(); println(s); r.edit(s, "Tubería ñ")
        val col = r.items("color").first { it.value.startsWith("#") }; println(col); r.edit(col, "#ff00ff00")
        assertFails { r.edit(col, "hola") }
        val b = r.items("bool").first(); r.edit(b, if (b.value == "true") "false" else "true")

        val xml = r.decodeXml("AndroidManifest.xml"); println(xml.lines().take(12).joinToString("\n"))
        val edited = xml.replace("android:allowBackup=\"true\"", "android:allowBackup=\"false\"").replace("<application", "<uses-permission android:name=\"android.permission.CAMERA\" />\n<application")
        p.write(m, "AndroidManifest.xml", r.encodeXml("AndroidManifest.xml", edited))
        assertFails { r.encodeXml("AndroidManifest.xml", "<manifest><x></manifest>") }
        // Ida y vuelta de todos los XML de res/
        var ok = 0; val bad = ArrayList<String>()
        for (f in p.files(m).filter { it.path.startsWith("res/") && it.path.endsWith(".xml") }) runCatching {
            val a = r.decodeXml(f.path); assertEquals(a, run { p.write(m, "tmp.xml", r.encodeXml(f.path, a)); r.decodeXml("tmp.xml") })
        }.onSuccess { ok++ }.onFailure { bad += f.path + ": " + it.message?.take(120) }
        p.revert(m, "tmp.xml"); println("XML ida y vuelta: ok=$ok mal=${bad.size} ${bad.take(5)}")
        p.write(m, "assets/nuevo.txt", "hola".toByteArray()); println("ediciones=${p.editCount()}")
        p.close()
        val q = ApkProject.open(p.dir)
        build(q, CloneSpec("com.otro.nombre", label = "Otro", versionName = "9.9", renameActions = true, debuggable = true), "advanced")
        build(q, CloneSpec(q.packageName), "samepkg")
        q.close()
    }
}

class SplitTest {
    /** Paquete .apks real de bundletool: todos los módulos deben cambiar de identificador y quedar firmados con la misma clave. */
    @Test fun splits() {
        val f = File(System.getenv("DUPLIKA_SPLITS") ?: return); val out = f.parentFile.resolve("clones")
        val p = ApkProject.create(File(out, "p-split"), listOf(f)); println("${p.title} ${p.modules.size} módulos: ${p.modules.map { it.name }.take(8)}")
        Analyzer.run(p).forEach { println("   $it") }
        val r = CloneBuilder(p, CloneSpec("dev.duplika.clon1", label = "Duplika 2"), SigningKey.loadOrCreate(File(out, "test.p12"), "x".toCharArray()), File(out, "split")).build()
        println("avisos=${r.warnings}"); assertEquals(p.modules.size, r.apks.size)
        val q = ApkProject.create(File(out, "p-split2"), r.apks); assertEquals("dev.duplika.clon1", q.packageName); q.close()
        // Un split suelto o mezclado debe rechazarse con un mensaje claro.
        println(assertFails { ApkProject.create(File(out, "p-bad"), listOf(p.modules[1].file)) }.message)
        println(assertFails { ApkProject.create(File(out, "p-bad"), listOf(f, File(apkDir, "newpipe.apk"))) }.message)
        assertFalse(File(out, "p-bad").exists()); p.close()
    }
}

class ExportTest {
    @Test fun sources() {
        val out = File(System.getenv("DUPLIKA_OUT")).parentFile.resolve("clones")
        val p = ApkProject.create(File(out, "p-export"), listOf(File(apkDir, "newpipe.apk")))
        val r = ResourceTool(p, p.base); r.edit(r.items("string", "app_name").first(), "Editado & <raro>")
        for (libs in listOf(false, true)) {
            val f = File(out, "fuentes-$libs.zip"); val t = System.currentTimeMillis()
            SourceExporter(p, File(out, "tmp-export"), ExportOptions(libs, true)).export(f.outputStream())
            java.util.zip.ZipFile(f).use { z ->
                val n = z.entries().asSequence().map { it.name }.toList()
                println("librerías=$libs ${System.currentTimeMillis() - t} ms, ${f.length() / 1024} KB, java=${n.count { it.endsWith(".java") }} smali=${n.count { it.endsWith(".smali") }} res=${n.count { it.startsWith("res/") }}")
                println(n.groupingBy { it.substringBefore('/') }.eachCount())
                println(z.getInputStream(z.getEntry("LEEME.txt")).reader().readText())
                assertTrue("class MainActivity" in z.getInputStream(z.getEntry("java/org/schabi/newpipe/MainActivity.java")).reader().readText())
                assertTrue("Editado &amp; &lt;raro" in z.getInputStream(z.getEntry("res/values/strings.xml")).reader().readText())
                assertFalse(n.any { it.endsWith(".dex") })
            }
        }
        var c = 0; assertFails { SourceExporter(p, File(out, "tmp-export"), ExportOptions(), cancelled = { ++c > 5 }).export(java.io.ByteArrayOutputStream()) }
        p.close()
    }
}
