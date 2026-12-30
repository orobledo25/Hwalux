package com.hwalux.launcher

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.os.SystemClock
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.sin
import kotlin.random.Random

/**
 * Partículas luminosas que fluyen hacia arriba dentro del relleno de brillo y volumen (estilo HarmonyOS).
 * Se recortan al nivel actual en [Levels], suben hacia el frente al aumentar el control y se disuelven al
 * soltar para mantener 0 cuadros en reposo.
 */
internal class Stardust(private val d: Float, private val dark: Boolean, accent: IntArray = intArrayOf(0xFF0A59F7.toInt(), 0xFF2470FF.toInt())) {
    private val n = 88
    private val x = FloatArray(n); private val y = FloatArray(n); private val vx = FloatArray(n); private val vy = FloatArray(n)
    private val age = FloatArray(n) { 9f }; private val life = FloatArray(n) { 1f }; private val size = FloatArray(n); private val phase = FloatArray(n)
    private val tone = IntArray(n)
    private var next = 0; private var owed = 0f
    private var last = -1f; private var then = 0L
    private var glow = 0f

    /**
     * En oscuro el frente encendido bajo el dedo llega casi a blanco: tonos aclarados del acento del panel con
     * destellos hielo mantienen contraste en todo el relleno. En claro destacan en el tono vivo del panel.
     */
    private val tones = if (dark) intArrayOf(Palettes.lighten(accent[0], 0.40f), Palettes.lighten(accent[1], 0.24f), Palettes.lighten(accent[0], 0.65f), 0xFFF4FAFF.toInt())
        else intArrayOf(accent[0], accent[1], Palettes.lighten(accent[1], 0.20f))
    private val ink = Paint(Paint.ANTI_ALIAS_FLAG)
    /** Resplandor interior del frente en radio 1, escalado en el lienzo para no reservar memoria por cuadro. */
    private val halo = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        val c = (if (dark) Palettes.lighten(accent[0], 0.42f) else accent[0]) and 0xFFFFFF
        shader = RadialGradient(0f, 0f, 1f, intArrayOf(c or (0xC0 shl 24), c or (0x40 shl 24), c), floatArrayOf(0f, 0.45f, 1f), Shader.TileMode.CLAMP)
    }

    fun clear() { then = 0L; last = -1f; glow = 0f; owed = 0f; age.fill(9f) }

    /** [front]: altura del relleno actual en px desde la base. Devuelve si sigue animando y pide otro cuadro. */
    fun draw(c: Canvas, r: RectF, front: Float, alpha: Float): Boolean {
        val now = SystemClock.uptimeMillis()
        val dt = if (then == 0L) 0.008f else ((now - then) / 1000f).coerceIn(0f, 0.04f); then = now
        val delta = if (last < 0f) 0f else front - last; last = front
        val up = delta.coerceAtLeast(0f)
        glow = max(glow * exp(-5.6f * dt), if (up > 0f) (up / (d * (1.8f + dt * 210f))).coerceAtMost(1f) else 0f)
        if (up > 0f && front > 4f * d) {
            // Al subir nacen micro-partículas dentro del cuerpo relleno que fluyen hacia el frente superior.
            val surge = (up / (dt.coerceAtLeast(0.008f) * d)).coerceIn(0f, 420f)
            owed = (owed + up / (1.45f * d)).coerceAtMost(14f)
            while (owed >= 1f) { owed -= 1f; born(front, r.height(), surge, rising = true) }
        } else if (delta < -0.5f * d && front > 8f * d) {
            // Al bajar, un rastro muy sutil acompaña el descenso dentro del relleno sin sobrecargar.
            owed = (owed + abs(delta) / (6.5f * d)).coerceAtMost(4f)
            while (owed >= 1f) { owed -= 1f; born(front, r.height(), 0f, rising = false) }
        }
        var alive = glow > 0.01f
        if (alpha > 0.01f && glow > 0.01f && front > 2f * d) {
            // Luz interior pegada justo debajo del frente que se está llenando.
            val depth = minOf(front * 0.65f, (26f + 16f * glow) * d)
            c.save(); c.translate(r.left + front - depth * 0.18f, r.centerY()); c.scale(depth, r.height() * 0.68f)
            halo.alpha = (255 * alpha * glow * (if (dark) 0.58f else 0.44f)).toInt(); c.drawCircle(0f, 0f, 1f, halo); c.restore()
        }
        val drag = exp(-2.5f * dt)
        val crest = (front - 2.5f * d).coerceAtLeast(0f)
        for (i in 0 until n) {
            if (age[i] >= life[i]) continue
            alive = true
            age[i] += dt
            // Si el nivel baja, las partículas que quedaron arriba se acompañan hacia dentro para no cortarse de golpe.
            if (delta < 0f && x[i] > crest) x[i] = crest - Random.nextFloat() * 4f * d
            vx[i] *= drag; vy[i] *= drag
            x[i] += vx[i] * dt; y[i] += vy[i] * dt
            // Al acercarse al borde superior del relleno se asientan suavemente en vez de escaparse.
            if (x[i] > crest) { x[i] = crest; vx[i] *= 0.25f }
            if (x[i] < 0f) { x[i] = 0f; vx[i] = abs(vx[i]) * 0.3f }
            if (alpha <= 0.01f || front <= 1f) continue
            val t = (age[i] / life[i]).coerceIn(0f, 1f)
            val seen = (t / 0.14f).coerceAtMost(1f) * (1f - t) * (1f - 0.55f * t * t)
            if (seen <= 0.01f) continue
            // Un poco más brillantes cuando llegan cerca del borde superior que se está llenando.
            val nearTop = if (front > 1f) ((x[i] / front - 0.55f) / 0.45f).coerceIn(0f, 1f) else 0f
            val px = r.left + x[i]
            val py = (r.top + y[i] + sin(phase[i] + t * 5.2f) * 2.6f * d * t).coerceIn(r.top + 2f * d, r.bottom - 2f * d)
            val radius = size[i] * (0.76f + 0.28f * (1f - t) + 0.14f * nearTop)
            ink.color = tones[tone[i]]
            if (size[i] > 0.62f * d) {
                ink.alpha = ((42 + 20 * nearTop) * alpha * seen).toInt().coerceAtMost(255)
                c.drawCircle(px, py, radius * 1.7f, ink)
            }
            ink.alpha = ((196 + 50 * nearTop) * alpha * seen).toInt().coerceAtMost(255)
            c.drawCircle(px, py, radius, ink)
        }
        if (!alive) then = 0L
        return alive
    }

    private fun born(front: Float, wide: Float, surge: Float, rising: Boolean) {
        val i = next; next = (next + 1) % n
        // Nacen repartidas por el interior del relleno (más concentradas en la zona media-alta que va subiendo).
        val spread = Random.nextFloat()
        val depthFromTop = front * (0.08f + 0.78f * spread * spread)
        x[i] = (front - depthFromTop).coerceAtLeast(1.5f * d)
        y[i] = wide * (0.10f + 0.80f * Random.nextFloat())
        if (rising) {
            // Siempre ascienden hacia el frente de llenado, con un ligero impulso extra según la velocidad del dedo.
            vx[i] = (34f + Random.nextFloat() * 72f + surge * 0.14f) * d
            vy[i] = (Random.nextFloat() - 0.5f) * 24f * d
            life[i] = 0.42f + 0.34f * Random.nextFloat()
        } else {
            vx[i] = -(14f + Random.nextFloat() * 28f) * d
            vy[i] = (Random.nextFloat() - 0.5f) * 18f * d
            life[i] = 0.24f + 0.22f * Random.nextFloat()
        }
        age[i] = 0f; phase[i] = Random.nextFloat() * 6.283f
        // En oscuro reservamos el blanco hielo para el cuerpo inferior donde el fondo es más oscuro.
        tone[i] = if (dark && depthFromTop < front * 0.32f) Random.nextInt(tones.size - 1) else Random.nextInt(tones.size)
        val depth = Random.nextFloat()
        size[i] = (0.28f + 0.62f * depth * depth) * d
    }
}
