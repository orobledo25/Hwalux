package com.hwalux.launcher

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.os.SystemClock
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.sin
import kotlin.random.Random

/**
 * El brillo estelar de una barra al subir: del frente se desprenden motas finas y alguna estrella de cuatro puntas, que titilan, se
 * frenan y se quedan atrás. Solo existe mientras sube y poco más de medio segundo después: quieto no pide ni un cuadro.
 */
internal class Stardust(private val d: Float, private val dark: Boolean) {
    private val n = 72
    private val x = FloatArray(n); private val y = FloatArray(n); private val vx = FloatArray(n); private val vy = FloatArray(n)
    private val age = FloatArray(n) { 9f }; private val life = FloatArray(n) { 1f }; private val size = FloatArray(n); private val beat = FloatArray(n)
    private val star = BooleanArray(n); private val tone = IntArray(n)
    private var next = 0; private var owed = 0f
    private var last = -1f; private var then = 0L
    private var glow = 0f

    /** Sobre el relleno blanco del tema claro el blanco no se ve: allí brilla en azul y violeta. */
    private val tones = if (dark) intArrayOf(0xFFFFFFFF.toInt(), 0xFFDCE4FF.toInt(), 0xFFE9D8FF.toInt()) else intArrayOf(0xFF4F6BFF.toInt(), 0xFF7B5CFF.toInt(), 0xFF3E8BFF.toInt())
    private val ink = Paint(Paint.ANTI_ALIAS_FLAG)
    /** Resplandor de radio 1, que se coloca y se agranda con el lienzo: así no se crea nada por cuadro. */
    private val halo = Paint(Paint.ANTI_ALIAS_FLAG).apply { val c = tones[0] and 0xFFFFFF
        shader = RadialGradient(0f, 0f, 1f, intArrayOf(c or (0xD0 shl 24), c or (0x46 shl 24), c), floatArrayOf(0f, 0.42f, 1f), Shader.TileMode.CLAMP) }
    private val spark = Path().apply { moveTo(0f, -1f); quadTo(0.1f, -0.1f, 1f, 0f); quadTo(0.1f, 0.1f, 0f, 1f); quadTo(-0.1f, 0.1f, -1f, 0f); quadTo(-0.1f, -0.1f, 0f, -1f); close() }

    fun clear() { last = -1f; glow = 0f; owed = 0f; age.fill(9f) }

    /** [front]: hasta dónde llega el relleno, en px desde el borde. Devuelve si sigue vivo y hay que pintar otro cuadro. */
    fun draw(c: Canvas, r: RectF, front: Float, alpha: Float): Boolean {
        val now = SystemClock.uptimeMillis()
        val dt = if (then == 0L) 0.008f else ((now - then) / 1000f).coerceIn(0f, 0.04f); then = now
        val up = if (last < 0f) 0f else front - last; last = front
        glow = max(glow * exp(-5f * dt), if (up > 0f) (up / (5f * d)).coerceAtMost(1f) else 0f)
        if (up > 0f) {
            // Una mota cada pocos píxeles recorridos: más rápido, más estela; sin llenar la barra.
            owed = (owed + up / (3.2f * d)).coerceAtMost(9f)
            while (owed >= 1f) { owed -= 1f; born(front - Random.nextFloat() * up, r.height()) }
        }
        var alive = glow > 0.01f
        if (glow > 0.01f) {
            val s = (20f + 12f * glow) * d
            c.save(); c.translate(r.left + front, r.centerY()); c.scale(s, r.height() * 0.62f)
            halo.alpha = (255 * alpha * glow * (if (dark) 0.75f else 0.5f)).toInt(); c.drawCircle(0f, 0f, 1f, halo); c.restore()
        }
        for (i in 0 until n) {
            if (age[i] >= life[i]) continue
            alive = true
            age[i] += dt; val slow = exp(-2.6f * dt); vx[i] *= slow; vy[i] *= slow
            x[i] += vx[i] * dt; y[i] += vy[i] * dt
            val t = (age[i] / life[i]).coerceIn(0f, 1f)
            // Aparece enseguida, titila y se va despacio.
            val seen = (t / 0.12f).coerceAtMost(1f) * (1f - t) * (0.62f + 0.38f * sin(beat[i] + age[i] * 19f))
            if (seen <= 0.01f) continue
            ink.color = tones[tone[i]]; ink.alpha = (255 * alpha * (seen * 1.25f).coerceAtMost(1f)).toInt()
            val px = r.left + x[i]; val py = r.top + y[i]
            if (star[i]) { val s = size[i] * (0.55f + 0.45f * seen); c.save(); c.translate(px, py); c.scale(s, s); c.drawPath(spark, ink); c.restore() }
            else c.drawCircle(px, py, size[i], ink)
        }
        if (!alive) then = 0L
        return alive
    }

    private fun born(at: Float, tall: Float) {
        val i = next; next = (next + 1) % n
        x[i] = at; y[i] = tall * (0.14f + 0.72f * Random.nextFloat())
        // Casi todas se quedan atrás; alguna salta por delante del frente.
        vx[i] = (if (Random.nextFloat() < 0.28f) 20f + 60f * Random.nextFloat() else -(8f + 62f * Random.nextFloat())) * d
        vy[i] = (Random.nextFloat() - 0.5f) * 34f * d
        age[i] = 0f; life[i] = 0.42f + 0.5f * Random.nextFloat(); beat[i] = Random.nextFloat() * 6.28f; tone[i] = Random.nextInt(tones.size)
        star[i] = Random.nextFloat() < 0.3f
        size[i] = (if (star[i]) 3.2f + 3.6f * Random.nextFloat() else 0.5f + 0.7f * Random.nextFloat()) * d
    }
}
