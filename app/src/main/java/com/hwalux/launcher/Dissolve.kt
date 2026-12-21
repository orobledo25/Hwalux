package com.hwalux.launcher

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import kotlin.math.PI
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.random.Random

/**
 * Un icono o widget que se deshace en partículas de sus propios colores. La imagen se corta en
 * cuadritos: una ola la recorre en diagonal y cada uno sale volando y encoge hasta desaparecer.
 * Todo va en una sola orden de dibujo (una malla con la imagen como textura).
 *
 * [crush]: pulverizar (desinstalar): tiembla, se rompe en polvo fino y sale disparado. Si no, es un
 * desvanecido corto y discreto (quitar del escritorio: la app sigue instalada).
 * [rect]: sitio de la imagen, en contenido (o en pantalla si [fixed]). [label]: su nombre, que se funde.
 * [spread]: cuánto se alejan las partículas (1 = lo de siempre). Con [fine], las más pequeñas que caben,
 * repartidas por toda la imagen aunque sea alargada (una tarjeta), no solo por su lado mayor.
 */
class Dissolve(image: Bitmap, val rect: RectF, val fixed: Boolean, val label: String?, private val crush: Boolean,
               private val density: Float, scale: Float, spread: Float = 1f, fine: Boolean = false) {
    private val durationMs = (if (crush) 1500f else 760f) * scale
    private val cell = if (fine) max(1.2f * density, kotlin.math.sqrt(rect.width() * rect.height() / MAX_FINE))
        else max((if (crush) 0.95f else 1.5f) * density, max(rect.width(), rect.height()) / MAX_SIDE)
    private val nx = max(1, (rect.width() / cell).roundToInt())
    private val ny = max(1, (rect.height() / cell).roundToInt())
    private val count = nx * ny
    private val verts = FloatArray(count * 8)
    private val tex = FloatArray(count * 8)
    private val index = ShortArray(count * 6)
    // Por partícula: cuándo sale, hacia dónde (dp) y la fase de su vaivén.
    private val start = FloatArray(count)
    private val vx = FloatArray(count)
    private val vy = FloatArray(count)
    private val phase = FloatArray(count)
    /** Ya terminó: se quedó reducida a un punto, invisible, y no hace falta volver a calcularla. */
    private val gone = BooleanArray(count)
    private val sway = (if (crush) 11f else 3f) * density * spread
    /** Parte de la animación que tarda la ola en recorrer la imagen. */
    private val lag = if (crush) 0.45f else 0.4f
    /** Parte inicial en la que aún está entero y tiembla. */
    private val shake = if (crush) 0.12f else 0f
    private val paint = Paint().apply {
        shader = BitmapShader(image, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply { filterMode = BitmapShader.FILTER_MODE_LINEAR }
    }
    private var startedAt = 0L
    /** Avance del último cuadro dibujado. */
    var shown = 0f
        private set

    // Unas pocas partículas destellan al soltarse: una chispa fina que se enciende y se apaga enseguida.
    private val glints = IntArray(if (crush) 12 else 8)
    private val spark = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFFFFFFF.toInt(); strokeCap = Paint.Cap.ROUND; blendMode = android.graphics.BlendMode.PLUS }

    init {
        val rnd = Random(count * 31 + rect.left.toInt())
        for (g in glints.indices) glints[g] = rnd.nextInt(count)
        val tw = image.width / nx.toFloat(); val th = image.height / ny.toFloat()
        for (i in 0 until count) {
            val x = i % nx; val y = i / nx; val o = i * 8
            tex[o] = x * tw; tex[o + 1] = y * th; tex[o + 2] = (x + 1) * tw; tex[o + 3] = y * th
            tex[o + 4] = (x + 1) * tw; tex[o + 5] = (y + 1) * th; tex[o + 6] = x * tw; tex[o + 7] = (y + 1) * th
            val v = i * 4; val k = i * 6
            index[k] = v.toShort(); index[k + 1] = (v + 1).toShort(); index[k + 2] = (v + 2).toShort()
            index[k + 3] = v.toShort(); index[k + 4] = (v + 2).toShort(); index[k + 5] = (v + 3).toShort()
            // La ola entra por la esquina superior derecha, por donde se las lleva el aire.
            val wave = 0.6f * (1f - (x + 0.5f) / nx) + 0.4f * (y + 0.5f) / ny
            start[i] = shake + lag * (0.82f * wave + 0.18f * rnd.nextFloat())
            if (crush) {
                // Estallido desde el centro más el viento; unas pocas llegan mucho más lejos.
                val far = 0.35f + 0.65f * rnd.nextFloat() + if (rnd.nextFloat() < 0.12f) 0.9f else 0f
                vx[i] = (((x + 0.5f) / nx - 0.5f) * 90f + 46f + 34f * (rnd.nextFloat() - 0.5f)) * far * density
                vy[i] = (((y + 0.5f) / ny - 0.5f) * 80f - 62f + 40f * (rnd.nextFloat() - 0.5f)) * far * density
            } else {
                vx[i] = (2f + 13f * rnd.nextFloat()) * density * spread
                vy[i] = -(4f + 18f * rnd.nextFloat()) * density * spread
            }
            phase[i] = rnd.nextFloat() * 2f * PI.toFloat()
        }
    }

    /** 0..1 a la hora [now]; con [hold] espera entero (aún hay algo delante). */
    fun progress(now: Long, hold: Boolean): Float {
        if (hold && startedAt == 0L) return 0f
        if (startedAt == 0L) startedAt = now
        shown = ((now - startedAt) / durationMs).coerceIn(0f, 1f)
        return shown
    }

    fun draw(c: Canvas, p: Float, dx: Float) {
        val w = rect.width() / nx; val h = rect.height() / ny
        // Al pulverizar, primero se encoge un pelo y vibra.
        val s = if (shake > 0f) (p / shake).coerceIn(0f, 1f) else 0f
        val squeeze = 1f - 0.07f * s * s
        val jitter = if (s < 1f) sin(s * 34f) * 1.6f * density * s else 0f
        val mx = rect.centerX() + dx + jitter; val my = rect.centerY()
        val span = 1f - shake - lag
        for (i in 0 until count) {
            if (gone[i]) continue
            val age = ((p - start[i]) / span).coerceIn(0f, 1f)
            if (age >= 1f) gone[i] = true
            // Arranca despacio y el aire la acelera.
            val go = age * age * (1.6f - 0.6f * age)
            val k = 1f - age * age * age.coerceAtLeast(0.35f)
            val size = if (age >= 1f) 0f else k * (1f - 0.35f * min(age * 4f, 1f))
            val cx = mx + (i % nx + 0.5f - nx / 2f) * w * squeeze + vx[i] * go + sway * age * sin(phase[i] + age * 5f)
            val cy = my + (i / nx + 0.5f - ny / 2f) * h * squeeze + vy[i] * go + sway * 0.7f * age * sin(phase[i] * 1.7f + age * 4f)
            val hw = w * 0.5f * size; val hh = h * 0.5f * size
            val o = i * 8
            verts[o] = cx - hw; verts[o + 1] = cy - hh; verts[o + 2] = cx + hw; verts[o + 3] = cy - hh
            verts[o + 4] = cx + hw; verts[o + 5] = cy + hh; verts[o + 6] = cx - hw; verts[o + 7] = cy + hh
        }
        c.drawVertices(Canvas.VertexMode.TRIANGLES, verts.size, verts, 0, tex, 0, null, 0, index, 0, index.size, paint)
        for (i in glints) {
            val age = ((p - start[i]) / span).coerceIn(0f, 1f)
            if (age <= 0f || age >= 0.55f) continue
            val a = sin(PI.toFloat() * age / 0.55f) * 0.8f
            val o = i * 8; val x = (verts[o] + verts[o + 2]) / 2f; val y = (verts[o + 1] + verts[o + 5]) / 2f
            val len = (1.1f + 1.3f * a) * density
            spark.alpha = (38 * a).toInt(); c.drawCircle(x, y, 1.8f * density * a, spark)
            spark.alpha = (175 * a).toInt(); spark.strokeWidth = 0.65f * density
            c.drawLine(x - len, y, x + len, y, spark); c.drawLine(x, y - len, x, y + len, spark)
        }
    }

    private companion object {
        /** Cuadritos por lado como mucho: más no caben en los índices de la malla. */
        const val MAX_SIDE = 90f
        /** Partículas como mucho con [fine]: los vértices de la malla tienen que caber en sus índices (4 por partícula). */
        const val MAX_FINE = 7000f
    }
}
