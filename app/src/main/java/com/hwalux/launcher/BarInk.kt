package com.hwalux.launcher

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Saca los iconos de una imagen de la barra de estado del escritorio y deja el fondo transparente. Con el fondo pegado, la copia tenía la luz
 * del momento del toque: al volver con el teléfono en otra postura, la franja salía de un tono parecido, pero no igual.
 */
object BarInk {
    private const val TERMS = 6
    /** Lo que puede apartarse el fondo de un degradado suave: por encima es una foto, y no se separa bien. */
    private const val ROUGH = 5.0

    /** [px], de [w]×[h], se cambia en el sitio. [ink]: 255 con iconos blancos, 0 con negros. Falso si el fondo no es liso; entonces no la toca. */
    fun cut(px: IntArray, w: Int, h: Int, ink: Int): Boolean {
        if (w < 64 || h < 16) return false
        val fit = Array(3) { DoubleArray(TERMS) }
        // El fondo es un degradado: se ajusta con muestras y se repite dejando fuera las que caen en un icono.
        var limit = 1000.0; var used = 0; var seen = 0
        for (round in 0 until 6) {
            val a = Array(TERMS) { DoubleArray(TERMS) }; val b = Array(3) { DoubleArray(TERMS) }; val t = DoubleArray(TERMS)
            used = 0; seen = 0; var sum = 0.0
            var y = 1
            while (y < h) {
                var x = 2
                while (x < w) {
                    seen++
                    terms(x, y, w, h, t); val p = px[y * w + x]
                    val d = if (round == 0) 0.0 else far(p, fit, t)
                    if (d <= limit) {
                        used++; sum += d
                        for (i in 0 until TERMS) { for (j in 0 until TERMS) a[i][j] += t[i] * t[j]; for (k in 0..2) b[k][i] += t[i] * (p shr (16 - 8 * k) and 255) }
                    }
                    x += 5
                }
                y += 3
            }
            if (used < seen / 3) return false
            for (k in 0..2) fit[k] = solve(a, b[k]) ?: return false
            limit = when (round) { 0 -> 60.0; 1 -> 30.0; 2 -> 16.0; else -> 9.0 }
            if (round == 5 && (sum / used > ROUGH || used < seen * 0.55)) return false
        }
        val t = DoubleArray(TERMS)
        for (y in 0 until h) for (x in 0 until w) {
            terms(x, y, w, h, t)
            val r = at(fit[0], t); val g = at(fit[1], t); val u = at(fit[2], t)
            val p = px[y * w + x]; val pr = p shr 16 and 255; val pg = p shr 8 and 255; val pb = p and 255
            val d = max(abs(pr - r), max(abs(pg - g), abs(pb - u)))
            if (d < 7.0) { px[y * w + x] = 0; continue }
            // Cuánto hay de tinta: lo que se ha movido el color desde el fondo hacia ella.
            val vr = ink - r; val vg = ink - g; val vu = ink - u; val len = vr * vr + vg * vg + vu * vu
            val m = if (len < 900.0) 0.0 else ((pr - r) * vr + (pg - g) * vg + (pb - u) * vu) / len
            val off = max(abs(r + vr * m - pr), max(abs(g + vg * m - pg), abs(u + vu * m - pb)))
            px[y * w + x] = if (m > 0.0 && off < 12.0 + 14.0 * m) (min(1.0, m) * 255).toInt() shl 24 or (ink shl 16) or (ink shl 8) or ink
            // La pila en verde, la cápsula o un aviso con color: tal como están.
            else (min(1.0, (d - 7.0) / 40.0) * 255).toInt() shl 24 or (p and 0xFFFFFF)
        }
        return true
    }

    private fun terms(x: Int, y: Int, w: Int, h: Int, t: DoubleArray) {
        val u = 2.0 * x / w - 1; val v = 2.0 * y / h - 1
        t[0] = 1.0; t[1] = u; t[2] = v; t[3] = u * u; t[4] = u * v; t[5] = u * u * u
    }
    private fun at(f: DoubleArray, t: DoubleArray): Double { var s = 0.0; for (i in 0 until TERMS) s += f[i] * t[i]; return s }
    private fun far(p: Int, f: Array<DoubleArray>, t: DoubleArray) =
        max(abs((p shr 16 and 255) - at(f[0], t)), max(abs((p shr 8 and 255) - at(f[1], t)), abs((p and 255) - at(f[2], t))))

    private fun solve(a0: Array<DoubleArray>, b0: DoubleArray): DoubleArray? {
        val n = TERMS; val a = Array(n) { a0[it].copyOf() }; val b = b0.copyOf()
        for (i in 0 until n) {
            var p = i; for (k in i + 1 until n) if (abs(a[k][i]) > abs(a[p][i])) p = k
            if (abs(a[p][i]) < 1e-9) return null
            val s = a[i]; a[i] = a[p]; a[p] = s; val q = b[i]; b[i] = b[p]; b[p] = q
            for (k in i + 1 until n) { val f = a[k][i] / a[i][i]; for (j in i until n) a[k][j] -= f * a[i][j]; b[k] -= f * b[i] }
        }
        val x = DoubleArray(n)
        for (i in n - 1 downTo 0) { var s = b[i]; for (j in i + 1 until n) s -= a[i][j] * x[j]; x[i] = s / a[i][i] }
        return x
    }
}
