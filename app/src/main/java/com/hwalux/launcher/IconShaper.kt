package com.hwalux.launcher

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.drawable.AdaptiveIconDrawable
import android.graphics.drawable.Drawable
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin

/**
 * Iconos uniformes: misma forma (superelipse suave) y mismo tamaño óptico para todas las apps.
 * - Iconos adaptativos: se recortan con la forma propia.
 * - Iconos clásicos que ya llenan el cuadro: se recortan igual.
 * - Iconos clásicos con transparencia (logos sueltos): van sobre una placa clara, reducidos.
 */
object IconShaper {
    const val ORIGINAL = 0
    const val UNIFORM = 1

    fun mode(ctx: Context) = ctx.getSharedPreferences(HomeSettings.FILE, Context.MODE_PRIVATE).getInt("icon_shape", UNIFORM)

    private var pathSize = -1
    private var cached: Path? = null

    /** Superelipse n=4.6, cercana a la de HarmonyOS, en un cuadro de [s] px. */
    @Synchronized fun shape(s: Int): Path {
        val p = cached
        if (p != null && pathSize == s) return p
        val path = Path()
        val r = s / 2f; val n = 4.6
        val steps = 160
        for (i in 0 until steps) {
            val t = 2 * Math.PI * i / steps
            val ct = cos(t); val st = sin(t)
            val x = r + r * Math.signum(ct) * abs(ct).pow(2.0 / n)
            val y = r + r * Math.signum(st) * abs(st).pow(2.0 / n)
            if (i == 0) path.moveTo(x.toFloat(), y.toFloat()) else path.lineTo(x.toFloat(), y.toFloat())
        }
        path.close()
        cached = path; pathSize = s
        return path
    }

    // Borra todo lo que queda FUERA de la forma (trazo inverso con antialias).
    private val maskPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.CLEAR) }
    private var outPath: Path? = null
    private var outSize = -1
    @Synchronized private fun outside(s: Int): Path {
        val p = outPath
        if (p != null && outSize == s) return p
        val n = Path(shape(s)); n.fillType = Path.FillType.INVERSE_WINDING
        outPath = n; outSize = s
        return n
    }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply { color = 0xFFF7F7F9.toInt() }

    /**
     * Todo se dibuja directamente al tamaño final (sin reescalar bitmaps) y la forma se
     * aplica con una máscara antialias, no con clipPath (que deja bordes dentados).
     * Se puede llamar desde varios hilos a la vez.
     */
    fun render(d: Drawable, px: Int, mode: Int): Bitmap {
        val bmp = Bitmap.createBitmap(px, px, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        if (d is PackIcon) { d.setBounds(0, 0, px, px); d.draw(c); return bmp }
        if (mode != UNIFORM) {
            d.setBounds(0, 0, px, px); d.draw(c)
            // EMUI entrega ya recortados los iconos de su tema, pero a los demás adaptativos les da
            // una máscara cuadrada: esos se redondean aquí.
            val k = (px * 0.03f).toInt()
            if (d is AdaptiveIconDrawable && Color.alpha(bmp.getPixel(k, k)) > 200) { fillCorners(bmp); c.drawPath(outside(px), maskPaint) }
            return bmp
        }
        if (d is AdaptiveIconDrawable) {
            // Las capas miden 108 dp y el área visible 72 dp: se amplían y se enmascaran.
            val ext = (px * 0.25f).toInt()
            val bg = d.background; val fg = d.foreground
            if (bg != null) { bg.setBounds(-ext, -ext, px + ext, px + ext); bg.draw(c) } else c.drawColor(Color.WHITE)
            if (fg != null) { fg.setBounds(-ext, -ext, px + ext, px + ext); fg.draw(c) }
            fillCorners(bmp)
            c.drawPath(outside(px), maskPaint)
            return bmp
        }
        // Icono clásico: ver si ya llena el cuadro (esquinas y bordes opacos).
        val probe = Bitmap.createBitmap(px, px, Bitmap.Config.ARGB_8888)
        d.setBounds(0, 0, px, px); d.draw(Canvas(probe))
        if (fillsSquare(probe)) {
            // Se amplía un poco (dibujando el drawable más grande, no el bitmap) para quitar
            // su forma original y se enmascara con la nuestra.
            c.drawColor(edgeColor(probe))
            val e = (px * 0.06f).toInt()
            d.setBounds(-e, -e, px + e, px + e); d.draw(c)
            d.setBounds(0, 0, px, px)
            fillCorners(bmp)
            c.drawPath(outside(px), maskPaint)
        } else {
            c.drawPath(shape(px), fillPaint)
            val m = (px * 0.17f).toInt()
            d.setBounds(m, m, px - m, px - m); d.draw(c)
            d.setBounds(0, 0, px, px)
        }
        probe.recycle()
        return bmp
    }

    /**
     * Hay iconos que son un cuadro de color ya redondeado sobre blanco. Si es más redondo que nuestra forma, en las esquinas asoma
     * un filo blanco: se rellena con el color que tiene al lado, hacia el centro. Si el blanco sigue hacia dentro es el fondo del
     * icono, y no se toca.
     */
    private fun fillCorners(b: Bitmap) {
        val s = b.width; if (s < 24 || b.height != s) return
        val px = IntArray(s * s); b.getPixels(px, 0, s, 0, 0, s, s)
        fun pale(c: Int) = Color.alpha(c) < 128 || minOf(Color.red(c), Color.green(c), Color.blue(c)) >= 226
        val corners = intArrayOf(0, s - 1, (s - 1) * s, s * s - 1)
        if (corners.none { pale(px[it]) }) return
        val out = BooleanArray(s * s); val queue = IntArray(s * s); var head = 0; var tail = 0
        val mid = (s - 1) / 2f; val deep = mid * 0.86f
        fun inner(i: Int) = (abs(i % s - mid) / deep).pow(4.6f) + (abs(i / s - mid) / deep).pow(4.6f) < 1f
        for (k in corners) if (pale(px[k]) && !out[k]) { out[k] = true; queue[tail++] = k }
        while (head < tail) {
            val i = queue[head++]; val x = i % s
            if (inner(i)) return
            for (n in 0 until 4) {
                val j = when (n) { 0 -> if (x > 0) i - 1 else -1; 1 -> if (x < s - 1) i + 1 else -1; 2 -> i - s; else -> i + s }
                if (j < 0 || j >= s * s || out[j] || !pale(px[j])) continue
                out[j] = true; queue[tail++] = j
            }
        }
        // El borde suavizado aún lleva blanco mezclado: el color se toma un poco más adentro, y él también se cambia.
        val soft = maxOf(2, s / 48)
        val wide = out.copyOf()
        for (q in 0 until tail) {
            val i = queue[q]; val x = i % s; val y = i / s
            for (yy in maxOf(0, y - soft)..minOf(s - 1, y + soft)) for (xx in maxOf(0, x - soft)..minOf(s - 1, x + soft)) wide[yy * s + xx] = true
        }
        // Entre la esquina y el lado recto queda un píxel tan mezclado que ya no parece blanco: el contorno entero se rehace igual.
        for (y in 0 until s) for (x in 0 until s) if (minOf(x, y, minOf(s - 1 - x, s - 1 - y)) < soft) wide[y * s + x] = true
        val new = px.copyOf()
        for (i in px.indices) if (wide[i]) {
            var x = (i % s).toFloat(); var y = (i / s).toFloat()
            val dx = mid - x; val dy = mid - y; val l = maxOf(abs(dx), abs(dy), 1f)
            var j = i
            while (wide[j]) { x += dx / l; y += dy / l; if (abs(x - mid) < 1f && abs(y - mid) < 1f) return; j = y.toInt() * s + x.toInt() }
            new[i] = px[j]
        }
        b.setPixels(new, 0, s, 0, 0, s, s)
    }

    /** Verdadero si el icono ocupa casi todo el cuadro (opaco a 12% del borde en los 4 lados). */
    private fun fillsSquare(b: Bitmap): Boolean {
        val s = b.width; val k = (s * 0.12f).toInt(); val mid = s / 2
        val pts = intArrayOf(k, mid, s - 1 - k, mid, mid, k, mid, s - 1 - k)
        var i = 0
        while (i < pts.size) { if (Color.alpha(b.getPixel(pts[i], pts[i + 1])) < 200) return false; i += 2 }
        return true
    }

    /** Color de fondo aproximado del icono (borde izquierdo a media altura). */
    private fun edgeColor(b: Bitmap): Int {
        val s = b.width
        val px = b.getPixel((s * 0.14f).toInt(), s / 2)
        return Color.rgb(Color.red(px), Color.green(px), Color.blue(px))
    }
}
