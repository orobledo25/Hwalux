package com.hwalux.launcher

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Los iconos de avisos con color (el verde de WhatsApp, el blanco de Gmail) no se pueden separar bien de una app de fondo claro: su blanco es
 * casi el del fondo, y se quedaban huecos mientras la app se cerraba. Aquí se rellenan con los del escritorio, guardados de la última vez que
 * se tocó, si son los mismos; y si no, con su baldosa tal como está en la app, que en EMUI mide lo mismo en todos.
 */
object BarTiles {
    private const val GAP = 8
    private const val SLIDE = 12
    private const val REACH = 40
    /** Lo que mide la baldosa respecto al alto de la barra, hasta que se ve una entera, y lo redondas que son sus esquinas. */
    private const val TILE = 0.29f
    private const val ROUND = 0.27f
    @Volatile private var tile = 0

    fun vivid(p: Int): Boolean { val r = p shr 16 and 255; val g = p shr 8 and 255; val b = p and 255; return maxOf(r, g, b) - minOf(r, g, b) > 70 }
    private fun gap(a: Int, b: Int) = maxOf(abs((a shr 16 and 255) - (b shr 16 and 255)), abs((a shr 8 and 255) - (b shr 8 and 255)), abs((a and 255) - (b and 255)))

    /** [out], los iconos ya recortados, se completa en el sitio. [raw]: la franja de la app tal cual, de [w]×[h]; [old]: la del escritorio sin fondo, o null. */
    fun fill(out: IntArray, raw: IntArray, w: Int, h: Int, old: IntArray?, oldH: Int) {
        fun own(x: Int, y: Int): Boolean { val p = raw[y * w + x]; return vivid(p) && gap(p, raw[y * w + 3]) >= 60 }
        val found = ArrayList<IntArray>()
        var x = 4
        while (x < w - 4) {
            if ((0 until h).count { own(x, it) } < 3) { x++; continue }
            // Un icono: columnas con color, aunque entre medias haya alguna sin él.
            val l = x; var r = x; var k = x + 1
            while (k < w - 4 && k - r <= GAP) { if ((0 until h).any { own(k, it) }) r = k; k++ }
            x = r + 1
            if (r - l < 14 || r - l > 3 * h) continue
            val rows = (0 until h).filter { y -> (l..r).any { own(it, y) } }
            val wide = r - l + 1; val high = rows.last() - rows.first() + 1
            if (abs(wide - high) <= 2 && high > h * 0.24f && high < h * 0.45f) tile = high
            found.add(intArrayOf(l, r, rows.first(), rows.last()))
        }
        for (f in found) if (old == null || !same(out, raw, w, h, old, oldH, f[0], f[1], ::own)) { if (!whole(out, raw, w, h, f)) inside(out, raw, w, h, f[0], f[1], ::own) }
    }

    private fun same(out: IntArray, raw: IntArray, w: Int, h: Int, old: IntArray, oldH: Int, l: Int, r: Int, own: (Int, Int) -> Boolean): Boolean {
        val rows = min(h, oldH); val spots = ArrayList<Int>()
        for (y in 0 until rows step 2) for (x in l..r step 2) if (own(x, y)) spots.add(y * w + x)
        if (spots.size < 12) return false
        // La hora puede haber cambiado de ancho y haberlos corrido un poco.
        var best = 0; var move = 0
        for (dx in -SLIDE..SLIDE) {
            if (l + dx < 0 || r + dx >= w) continue
            val n = spots.count { i -> val q = old[i + dx]; (q ushr 24) > 200 && gap(q, raw[i]) < 28 }
            if (n > best || n == best && abs(dx) < abs(move)) { best = n; move = dx }
        }
        if (best < spots.size * 0.85f) return false
        // Hasta donde llegue su baldosa, que puede ser más ancha que su color.
        fun bare(x: Int) = x < 0 || x >= w || (0 until rows).none { (old[it * w + x] ushr 24) > 20 }
        var a = l + move; var b = r + move
        while (l + move - a < REACH && !bare(a - 1)) a--
        while (b - r - move < REACH && !bare(b + 1)) b++
        for (x in max(a, move)..min(b, w - 1 + min(move, 0))) for (y in 0 until rows) out[y * w + x - move] = old[y * w + x]
        return true
    }

    /**
     * La baldosa de un icono blanco sobre una app clara, centrada en su dibujo. Falso si no es el caso: el fondo no es claro, no cabe, o a su
     * alrededor hay otra cosa.
     */
    private fun whole(out: IntArray, raw: IntArray, w: Int, h: Int, f: IntArray): Boolean {
        val back = raw[(f[2] + f[3]) / 2 * w + 3]
        if (min(back shr 16 and 255, min(back shr 8 and 255, back and 255)) < 200 || f[1] > w / 2) return false
        val size = if (tile > 0) tile else (h * TILE).toInt()
        if (f[1] - f[0] + 1 > size + 2 || f[3] - f[2] + 1 > size + 2) return false
        val l = Math.round((f[0] + f[1] + 1 - size) / 2f); val t = Math.round((f[2] + f[3] + 1 - size) / 2f)
        if (l < 0 || t < 0 || t + size > h || l + size > w) return false
        for (y in t until t + size) for (x in l until l + size) if ((x < f[0] - 1 || x > f[1] + 1) && (out[y * w + x] ushr 24) > 40) return false
        val mid = size / 2f; val round = size * ROUND; val flat = mid - round
        for (y in t until t + size) for (x in l until l + size) {
            val dx = max(0f, abs(x + 0.5f - l - mid) - flat); val dy = max(0f, abs(y + 0.5f - t - mid) - flat)
            val a = (round - kotlin.math.sqrt(dx * dx + dy * dy) + 0.5f).coerceIn(0f, 1f)
            if (a > 0f) out[y * w + x] = (a * 255).toInt() shl 24 or (raw[y * w + x] and 0xFFFFFF)
        }
        return true
    }

    private fun inside(out: IntArray, raw: IntArray, w: Int, h: Int, l: Int, r: Int, own: (Int, Int) -> Boolean) {
        for (y in 0 until h) {
            val a = (l..r).firstOrNull { own(it, y) } ?: continue; val b = (r downTo l).first { own(it, y) }
            for (x in a..b) out[y * w + x] = 0xFF000000.toInt() or (raw[y * w + x] and 0xFFFFFF)
        }
    }
}
