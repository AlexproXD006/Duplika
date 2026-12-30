package dev.duplika

import android.content.Context
import android.graphics.*
import android.graphics.drawable.AdaptiveIconDrawable
import android.graphics.drawable.Drawable
import java.io.ByteArrayOutputStream
import java.io.File

data class IconChoice(val hue: Float = 0f, val badge: String = "", val image: Bitmap? = null) {
    val isOriginal get() = hue == 0f && badge.isEmpty() && image == null
}

object IconMaker {
    private const val SIZE = 432 // 108 dp a densidad xxxhdpi, el lienzo completo de un icono adaptable

    fun sourceIcon(ctx: Context, apk: File, pkg: String): Drawable? {
        val pm = ctx.packageManager
        // La app instalada tiene sus splits de densidad; el APK base suelto puede no traer el icono.
        runCatching { return pm.getApplicationIcon(pkg) }
        val i = pm.getPackageArchiveInfo(apk.path, 0)?.applicationInfo ?: return null
        i.sourceDir = apk.path; i.publicSourceDir = apk.path
        return i.loadIcon(pm)
    }

    private inline fun draw(size: Int, f: (Canvas) -> Unit) = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888).also { f(Canvas(it)) }

    /** Icono recortado como lo mostraría el lanzador (para listas). */
    fun square(d: Drawable, size: Int) = draw(size) { c ->
        if (d is AdaptiveIconDrawable) {
            c.clipPath(Path().apply { addRoundRect(0f, 0f, size.toFloat(), size.toFloat(), size * .3f, size * .3f, Path.Direction.CW) })
            val m = size / 4; for (l in listOfNotNull(d.background, d.foreground)) { l.setBounds(-m, -m, size + m, size + m); l.draw(c) }
        } else { d.setBounds(0, 0, size, size); d.draw(c) }
    }

    /** Lienzo completo a sangre para el icono del clon. */
    fun compose(d: Drawable?, choice: IconChoice): Bitmap {
        val base = draw(SIZE) { c ->
            val img = choice.image
            when {
                img != null -> { val s = minOf(img.width, img.height); c.drawBitmap(img, Rect((img.width - s) / 2, (img.height - s) / 2, (img.width + s) / 2, (img.height + s) / 2), Rect(0, 0, SIZE, SIZE), Paint(Paint.FILTER_BITMAP_FLAG)) }
                d is AdaptiveIconDrawable -> for (l in listOfNotNull(d.background, d.foreground)) { l.setBounds(0, 0, SIZE, SIZE); l.draw(c) }
                d != null -> { c.drawColor(Color.WHITE); val m = SIZE / 6; d.setBounds(m, m, SIZE - m, SIZE - m); d.draw(c) }
                else -> c.drawColor(Color.rgb(27, 59, 214))
            }
        }
        return draw(SIZE) { c ->
            c.drawBitmap(base, 0f, 0f, Paint().apply { if (choice.hue != 0f) colorFilter = ColorMatrixColorFilter(hue(choice.hue)) })
            if (choice.badge.isNotEmpty()) {
                val r = SIZE * .105f; val x = SIZE * .66f; val y = SIZE * .66f
                val p = Paint(Paint.ANTI_ALIAS_FLAG)
                p.color = Color.WHITE; c.drawCircle(x, y, r * 1.14f, p)
                p.color = Color.rgb(27, 59, 214); c.drawCircle(x, y, r, p)
                p.color = Color.WHITE; p.textAlign = Paint.Align.CENTER; p.typeface = Typeface.DEFAULT_BOLD; p.textSize = r * if (choice.badge.length > 1) 1.05f else 1.4f
                c.drawText(choice.badge, x, y - (p.ascent() + p.descent()) / 2, p)
            }
        }
    }

    /** Vista previa: la zona central que deja ver la máscara del lanzador. */
    fun preview(full: Bitmap): Bitmap = Bitmap.createBitmap(full, SIZE / 6, SIZE / 6, SIZE * 2 / 3, SIZE * 2 / 3)

    /** Tono predominante (0-360) ponderado por saturación, o null si el icono es gris. */
    fun mainHue(b: Bitmap): Float? {
        val bins = FloatArray(36); val hsv = FloatArray(3)
        for (y in 0 until b.height step 8) for (x in 0 until b.width step 8) { Color.colorToHSV(b.getPixel(x, y), hsv); bins[(hsv[0] / 10).toInt() % 36] += hsv[1] * hsv[2] }
        val i = bins.indices.maxBy { bins[it] }
        return if (bins[i] < 1f) null else i * 10f + 5f
    }

    fun png(b: Bitmap): ByteArray = ByteArrayOutputStream().also { b.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()

    /** Rotación de tono que conserva la luminancia: los grises, blancos y negros no cambian. */
    private fun hue(deg: Float): ColorMatrix {
        val a = Math.toRadians(deg.toDouble()); val c = Math.cos(a).toFloat(); val s = Math.sin(a).toFloat()
        val r = .213f; val g = .715f; val b = .072f
        return ColorMatrix(floatArrayOf(
            r + c * (1 - r) - s * r, g - c * g - s * g, b - c * b + s * (1 - b), 0f, 0f,
            r - c * r + s * .143f, g + c * (1 - g) + s * .140f, b - c * b - s * .283f, 0f, 0f,
            r - c * r - s * (1 - r), g - c * g + s * g, b + c * (1 - b) + s * b, 0f, 0f,
            0f, 0f, 0f, 1f, 0f,
        ))
    }
}
