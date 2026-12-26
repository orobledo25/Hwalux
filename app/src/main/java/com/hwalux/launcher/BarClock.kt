package com.hwalux.launcher

import android.graphics.Bitmap
import android.graphics.Paint
import android.graphics.Typeface
import kotlin.math.abs

/**
 * Dónde está la hora de la barra de estado: delante puede llevar iconos y cada teléfono la pone en su sitio. Se busca en la imagen que
 * el panel ya toma para su fondo, solo en la tira de arriba, comparando con la forma que tendría la hora; no se lee ni se guarda nada.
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
            val pen = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = SIZE * d; typeface = Typeface.create(Typeface.DEFAULT, 400, false) }
            val want = android.graphics.Rect().also { pen.getTextBounds(time, 0, time.length, it) }; val tw = want.width(); val th = want.height()
            if (tw < 4 || th < 4) return null
            // La hora tal como se vería: un icono puede medir lo mismo, pero no tiene su dibujo.
            val shape = Bitmap.createBitmap(tw, th, Bitmap.Config.ARGB_8888); android.graphics.Canvas(shape).drawText(time, -want.left.toFloat(), -want.top.toFloat(), pen)
            val mask = IntArray(tw * th); shape.getPixels(mask, 0, tw, 0, 0, tw, th); shape.recycle()
            val gap = (3.4f * d).toInt(); var x = 0; var best: BarClock? = null; var like = 0.45f
            // Trozos de tinta. Un «1» deja mucho aire a los lados y parte la hora en dos: se prueban también juntos los vecinos cercanos.
            val runs = ArrayList<IntArray>()
            while (x < w) {
                if (!ink[x]) { x++; continue }
                val from = x; var to = x; var miss = 0
                while (x < w && miss <= gap) { if (ink[x]) { to = x; miss = 0 } else miss++; x++ }
                runs.add(intArrayOf(from, to))
            }
            val far = (7f * d).toInt()
            for (i0 in runs.indices) for (i1 in i0 until runs.size) {
                if (i1 > i0 && runs[i1][0] - runs[i1 - 1][1] > far) break
                val from = runs[i0][0]; val to = runs[i1][1]
                val wide = to - from + 1; val err = abs(wide / want.width().toFloat() - 1f)
                if (err >= 0.12f) continue
                var a = h; var z = 0; var sum = 0; var n = 0
                for (i in from..to) { val back = lum(px[top * w + i]); for (y in top until low) { val v = lum(px[y * w + i]) - back; if (abs(v) > 70) { if (y < a) a = y; if (y > z) z = y; sum += v; n++ } } }
                // Un icono ancho no tiene la altura de unas cifras.
                val tall = (z - a + 1f) / want.height(); if (tall !in 0.8f..1.25f) continue
                val k = wide / want.width().toFloat()
                var both = 0; var any = 0
                for (y in 0 until th) for (i in 0 until tw) {
                    val sx = from + i * wide / tw; val sy = a + y * (z - a + 1) / th
                    val real = abs(lum(px[sy * w + sx]) - lum(px[top * w + sx])) > 70; val told = (mask[y * tw + i] ushr 24) > 110
                    if (real && told) both++; if (real || told) any++
                }
                val same = if (any > 0) both / any.toFloat() else 0f
                if (same <= like) continue
                like = same; best = BarClock(from.toFloat(), z + 1f - want.bottom * k, wide.toFloat(), n > 0 && sum < 0)
            }
            return best
        }
    }
}
