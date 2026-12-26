package com.hwalux.launcher

import android.graphics.Bitmap
import android.graphics.Paint
import android.graphics.Typeface
import kotlin.math.abs

/**
 * Dónde está la hora de la barra de estado: delante puede llevar iconos y cada teléfono la pone en su sitio. Se busca en la imagen que
 * el panel ya toma para su fondo, solo en la tira de arriba y solo por el ancho que tendría; no se lee ni se guarda nada.
 */
/** [left] y [wide]: la tinta de la hora, de borde a borde; [base]: donde se apoyan las cifras. */
internal class BarClock(val left: Float, val base: Float, val wide: Float, val darkInk: Boolean) {
    companion object {
        /** Lo que mide la letra de la barra en EMUI, en dp. */
        const val SIZE = 14.5f
        fun guess(d: Float) = BarClock(46.6f * d, 31.2f * d, 36f * d, false)

        fun find(b: Bitmap, bar: Int, time: String, d: Float): BarClock? {
            val w = (b.width * 0.42f).toInt(); val h = bar.coerceAtMost(b.height); if (w < 8 || h < 8) return null
            val px = IntArray(w * h); b.getPixels(px, 0, w, 0, 0, w, h)
            fun lum(p: Int) = ((p shr 16 and 255) * 54 + (p shr 8 and 255) * 183 + (p and 255) * 19) shr 8
            // La primera fila de la tira no lleva letras: hace de fondo de su columna.
            val ink = BooleanArray(w); val top = h / 6; val low = h - h / 10
            for (x in 0 until w) { val back = lum(px[top * w + x]); for (y in top until low) if (abs(lum(px[y * w + x]) - back) > 70) { ink[x] = true; break } }
            val want = Paint().run { textSize = SIZE * d; typeface = Typeface.create(Typeface.DEFAULT, 400, false); val r = android.graphics.Rect(); getTextBounds(time, 0, time.length, r); r }
            val gap = (3.4f * d).toInt(); var x = 0; var best: BarClock? = null; var off = 0.12f
            while (x < w) {
                if (!ink[x]) { x++; continue }
                val from = x; var to = x; var miss = 0
                while (x < w && miss <= gap) { if (ink[x]) { to = x; miss = 0 } else miss++; x++ }
                val wide = to - from + 1; val err = abs(wide / want.width().toFloat() - 1f)
                if (err >= off) continue
                var a = h; var z = 0; var sum = 0; var n = 0
                for (i in from..to) { val back = lum(px[top * w + i]); for (y in top until low) { val v = lum(px[y * w + i]) - back; if (abs(v) > 70) { if (y < a) a = y; if (y > z) z = y; sum += v; n++ } } }
                // Un icono ancho no tiene la altura de unas cifras.
                val tall = (z - a + 1f) / want.height(); if (tall !in 0.8f..1.25f) continue
                val k = wide / want.width().toFloat()
                off = err; best = BarClock(from.toFloat(), z + 1f - want.bottom * k, wide.toFloat(), n > 0 && sum < 0)
            }
            return best
        }
    }
}
