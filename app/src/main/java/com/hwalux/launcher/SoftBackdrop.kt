package com.hwalux.launcher

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Matrix
import android.graphics.RectF
import android.graphics.Shader
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * El fondo ya desenfocado, como textura pequeña que el cristal del escritorio muestrea directo.
 * Evita tres capas casi a pantalla completa por cuadro, que era lo que saturaba la GPU.
 */
class SoftBackdrop(/** Para leer encima: lo muy claro se apaga en oscuro, y lo muy oscuro se aclara en claro. */ private val calm: Boolean = false, private val panel: Boolean = false) {
    // Tres miniaturas en turno: el hilo de render puede seguir leyendo la del cuadro anterior.
    private val ring = arrayOfNulls<Bitmap>(3)
    private var turn = 0
    private var px = IntArray(0)
    private val key = FloatArray(13)
    private var lightShader: BitmapShader? = null
    private val matrix = Matrix()
    private var ex = FloatArray(0)
    private var ey = FloatArray(0)

    /**
     * La misma luz que Shaders.LIGHT (sin grano), a 24 columnas: es tan suave que, ampliada, difiere menos de un nivel de color.
     * Con la franja del desbloqueo, más fina, 48. Los puntos van de borde a borde, para que los bordes no queden planos.
     */
    fun light(w: Int, h: Int, time: Float, tiltX: Float, tiltY: Float, page: Float, palette: Int, dark: Boolean, wave: FloatArray): Shader {
        val now = floatArrayOf(wave[0], wave[1], wave[2], w.toFloat(), h.toFloat(), time, tiltX, tiltY, page, palette.toFloat(), if (dark) 1f else 0f, 1f, Palettes.level)
        val old = lightShader
        if (old != null && now.contentEquals(key)) return old
        now.copyInto(key)
        val tw = if (wave[2] > 0f) COLS * 2 else COLS; val th = max(2, (tw * h / w.toFloat()).roundToInt())
        val ux = 1f / (tw - 1); val uy = 1f / (th - 1)
        if (px.size != tw * th) { px = IntArray(tw * th); ring.fill(null) }
        val pal = Palettes.colors(palette, dark, Palettes.level)
        val a = w / h.toFloat()
        val t = time * 0.12f
        val parX = tiltX * 0.05f - page * 0.16f; val parY = tiltY * 0.04f
        val shift = wave[0]; val glow = wave[2]
        // Cada mancha: centro x, y, radio, fuerza y parallax.
        val blobs = floatArrayOf(
            a * (0.25f + 0.14f * sin(t * 1.1f)), 0.20f + 0.08f * cos(t * 0.9f), 0.36f, 0.90f, 1.0f,
            a * (0.85f + 0.12f * cos(t * 0.8f)), 0.42f + 0.10f * sin(t * 1.3f), 0.30f, 0.85f, 0.6f,
            a * (0.40f + 0.18f * sin(t * 0.7f + 2f)), 0.68f + 0.08f * sin(t * 1.1f), 0.34f, 0.80f, 1.4f,
            a * (0.90f + 0.08f * sin(t * 1.5f + 1f)), 0.88f + 0.06f * cos(t), 0.28f, 0.80f, 0.8f,
            a * (0.10f + 0.10f * cos(t * 1.2f + 3f)), 0.98f, 0.26f, 0.70f, 1.2f,
        )
        // exp(-(dx²+dy²)/r²) = exp(-dx²/r²)·exp(-dy²/r²): basta una tabla por columna y otra por fila.
        if (ex.size != 5 * tw || ey.size != 5 * th) { ex = FloatArray(5 * tw); ey = FloatArray(5 * th) }
        val ex = ex; val ey = ey; val px = px
        for (b in 0 until 5) {
            val cx = blobs[b * 5]; val cy = blobs[b * 5 + 1]; val r2 = blobs[b * 5 + 2] * blobs[b * 5 + 2]; val k = blobs[b * 5 + 4]
            for (x in 0 until tw) { val d = x * ux * a + parX * k - cx; ex[b * tw + x] = exp(-d * d / r2) * blobs[b * 5 + 3] }
            for (y in 0 until th) { val d = y * uy + shift + parY * k - cy; ey[b * th + y] = exp(-d * d / r2) }
        }
        val dl = sqrt(0.55f * 0.55f + 1f); val dirX = 0.55f / dl; val dirY = 1f / dl
        val bandAt = 0.55f + tiltX * 0.35f + tiltY * 0.15f
        val sweepK = (if (dark) 0.06f else 0.10f) * Palettes.level
        // La franja del desbloqueo, como en el shader.
        val wr = 0.08f + 0.14f * glow; val at = wave[1] * 2f
        val lit = FloatArray(3) {
            val c = if (at < 1f) pal[3 + it] + (pal[6 + it] - pal[3 + it]) * at else pal[6 + it] + (pal[12 + it] - pal[6 + it]) * (at - 1f)
            if (dark) c * 1.30f + 0.10f else c + (1f - c) * 0.45f
        }
        // La franja avanza lo mismo en cada columna: su campana sale multiplicando, sin una exponencial por punto.
        val step = a * dirX * ux; val bend = exp(-36f * step * step)
        val p0 = pal[0]; val p1 = pal[1]; val p2 = pal[2]
        var i = 0
        for (y in 0 until th) {
          val band = (y * uy + shift) * dirY - bandAt
          var s = exp(-band * band * 18f) * sweepK; var grow = exp(-18f * step * (2f * band + step))
          for (x in 0 until tw) {
            var r = p0; var g = p1; var bl = p2
            var o = 3; var ix = x; var iy = y
            while (o < 18) {
                val k = ex[ix] * ey[iy]; ix += tw; iy += th
                r += (pal[o] - r) * k; g += (pal[o + 1] - g) * k; bl += (pal[o + 2] - bl) * k
                o += 3
            }
            r += s; g += s; bl += s
            s *= grow; grow *= bend
            if (glow > 0f) {
                val ew = x * ux - 0.5f; val wy = y * uy - wave[1] - 0.16f * ew * ew
                val k = exp(-wy * wy / (wr * wr)) * glow * 0.85f
                r += (lit[0] - r) * k; g += (lit[1] - g) * k; bl += (lit[2] - bl) * k
            }
            px[i++] = (0xFF shl 24) or (min((r * 255f + 0.5f).toInt(), 255) shl 16) or (min((g * 255f + 0.5f).toInt(), 255) shl 8) or min((bl * 255f + 0.5f).toInt(), 255)
          }
        }
        turn = (turn + 1) % ring.size
        val bmp = ring[turn] ?: Bitmap.createBitmap(tw, th, Bitmap.Config.ARGB_8888).also { ring[turn] = it }
        bmp.setPixels(px, 0, tw, 0, 0, tw, th)
        matrix.setScale(w * ux, h * uy); matrix.preTranslate(-0.5f, -0.5f)
        return shaderOf(bmp).also { lightShader = it }
    }

    private var src: Bitmap? = null
    private var soft: Bitmap? = null
    private var softSigma = -1f
    private var softW = 0
    private var softDark = false

    /** La foto desenfocada (se prepara una vez) colocada en [dst], donde se dibuja la nítida. [hold]: se está moviendo, vale la que haya. */
    fun photo(photo: Bitmap, dst: RectF, blurPx: Float, dark: Boolean, hold: Boolean = false): Shader {
        val sigma = if (blurPx > 0.5f) 0.57735f * blurPx + 0.5f else 0f
        val dw = dst.width().roundToInt()
        if (src !== photo || soft == null || !hold && (abs(sigma - softSigma) > 0.5f || softW != dw || softDark != dark)) {
            src = photo; softSigma = sigma; softW = dw; softDark = dark
            soft = blurred(photo, dst, sigma, dark)
        }
        val b = soft!!
        matrix.setScale(dst.width() / b.width, dst.height() / b.height)
        matrix.postTranslate(dst.left, dst.top)
        return shaderOf(b)
    }

    private fun shaderOf(b: Bitmap) = BitmapShader(b, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply {
        filterMode = BitmapShader.FILTER_MODE_LINEAR
        setLocalMatrix(matrix)
    }

    private fun blurred(photo: Bitmap, dst: RectF, sigma: Float, dark: Boolean): Bitmap {
        val shrink = (sigma / 3f).coerceIn(1f, 10f)
        val tw = max(2, (dst.width() / shrink).roundToInt()); val th = max(2, (dst.height() / shrink).roundToInt())
        // Reducir a mitades promedia bien; de golpe dejaría puntos sueltos.
        var cur = photo
        while (cur.width > tw * 2 && cur.height > th * 2) cur = Bitmap.createScaledBitmap(cur, cur.width / 2, cur.height / 2, true)
        cur = Bitmap.createScaledBitmap(cur, tw, th, true)
        val p = IntArray(tw * th)
        cur.getPixels(p, 0, tw, 0, 0, tw, th)
        val s = sigma / shrink
        if (s > 0.3f) {
            // Tres cajas seguidas equivalen a un desenfoque gaussiano.
            val r = max(1, ((sqrt(4f * s * s + 1f) - 1f) / 2f).roundToInt())
            val q = IntArray(p.size)
            for (n in 0 until 3) { box(p, q, tw, th, r, true); box(q, p, tw, th, r, false) }
        }
        if (panel) for (i in p.indices) p[i] = panelTone(p[i], dark)
        else if (dark) for (i in p.indices) p[i] = (0xFF shl 24) or
            ((p[i] shr 16 and 255) * 4 / 5 shl 16) or ((p[i] shr 8 and 255) * 4 / 5 shl 8) or ((p[i] and 255) * 4 / 5)
        if (calm) for (i in p.indices) p[i] = calmed(p[i], dark)
        return Bitmap.createBitmap(p, tw, th, Bitmap.Config.ARGB_8888)
    }
    /** El velo del panel ya oscurece la imagen. Levantar solo las sombras conserva la silueta y el color de las ventanas.
     * Se calcula sobre la miniatura ya borrosa, nunca sobre el texto nítido ni en cada cuadro del gesto. */
    private fun panelTone(pixel: Int, dark: Boolean): Int {
        val red = pixel ushr 16 and 255; val green = pixel ushr 8 and 255; val blue = pixel and 255
        // Una ganancia para los tres canales evita que los azules viren a gris. El negro puro permanece negro.
        val factor = (if (dark) 146 else 208) + 14000 / (36 + maxOf(red, green, blue))
        return (255 shl 24) or ((red * factor shr 8) shl 16) or ((green * factor shr 8) shl 8) or (blue * factor shr 8)
    }
    /** Un widget blanco tras el cristal oscuro dejaba el texto blanco sin contraste. El color se conserva; solo cambia cuánta luz lleva. */
    private fun calmed(c: Int, dark: Boolean): Int {
        val r = c shr 16 and 255; val g = c shr 8 and 255; val b = c and 255; val l = (r * 54 + g * 183 + b * 19) / 256
        if (dark) {
            if (l <= 90) return c
            val k = (90f + (l - 90) * 0.2f) / l
            return (0xFF shl 24) or ((r * k).toInt() shl 16) or ((g * k).toInt() shl 8) or (b * k).toInt()
        }
        if (l >= 120) return c
        val up = ((120 - l) * 0.65f).toInt()
        return (0xFF shl 24) or (min(r + up, 255) shl 16) or (min(g + up, 255) shl 8) or min(b + up, 255)
    }

    /** Media móvil de 2r+1 por filas ([horizontal]) o columnas. */
    private fun box(from: IntArray, to: IntArray, w: Int, h: Int, r: Int, horizontal: Boolean) {
        val lines = if (horizontal) h else w; val len = if (horizontal) w else h
        val step = if (horizontal) 1 else w; val n = 2 * r + 1
        for (l in 0 until lines) {
            val base = if (horizontal) l * w else l
            var sr = 0; var sg = 0; var sb = 0
            for (k in -r..r) { val c = from[base + k.coerceIn(0, len - 1) * step]; sr += c shr 16 and 255; sg += c shr 8 and 255; sb += c and 255 }
            for (i in 0 until len) {
                to[base + i * step] = (0xFF shl 24) or ((sr + r) / n shl 16) or ((sg + r) / n shl 8) or ((sb + r) / n)
                val a = from[base + min(i + r + 1, len - 1) * step]; val d = from[base + max(i - r, 0) * step]
                sr += (a shr 16 and 255) - (d shr 16 and 255); sg += (a shr 8 and 255) - (d shr 8 and 255); sb += (a and 255) - (d and 255)
            }
        }
    }

    private companion object { const val COLS = 24 }
}
