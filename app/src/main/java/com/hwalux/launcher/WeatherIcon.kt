package com.hwalux.launcher

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

/** Iconos de clima dibujados a mano (estilo EMUI: sol amarillo, nubes claras). */
object WeatherIcon {
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }
    private const val SUN = 0xFFFFC93C.toInt()
    private const val MOON = 0xFFF5E6A8.toInt()
    private const val CLOUD = 0xFFF2F5FA.toInt()
    private const val RAIN = 0xFF5AB0FF.toInt()
    private const val BOLT = 0xFFFFD43B.toInt()

    private class Stamp(val symbol: String, val size: Float, val image: Bitmap)
    private val stamps = ArrayList<Stamp>()
    private var askSymbol = ""
    private var askSize = 0f
    private val smooth = Paint(Paint.FILTER_BITMAP_FLAG)

    /**
     * Lo mismo que [draw], de una imagen ya hecha: las líneas con sombra obligaban a la GPU a desenfocar cada rayo del sol o gota
     * de lluvia en cada cuadro. Mientras el tamaño va cambiando se dibuja entero.
     */
    fun stamp(c: Canvas, symbol: String, cx: Float, cy: Float, s: Float) {
        var hit: Stamp? = null
        for (k in stamps.indices) if (stamps[k].size == s && stamps[k].symbol == symbol) { hit = stamps[k]; break }
        if (hit == null) {
            val again = askSymbol == symbol && askSize == s
            askSymbol = symbol; askSize = s
            val px = ceil(s * 1.3f).toInt()
            if (!again || px !in 2..600) { draw(c, symbol, cx, cy, s); return }
            val b = Bitmap.createBitmap(px, px, Bitmap.Config.ARGB_8888)
            draw(Canvas(b), symbol, px / 2f, px / 2f, s); b.prepareToDraw()
            if (stamps.size >= 4) stamps.removeAt(0)
            hit = Stamp(symbol, s, b).also { stamps.add(it) }
        }
        val half = hit.image.width / 2f
        // En un píxel entero, o la imagen saldría algo blanda.
        c.drawBitmap(hit.image, (cx - half).roundToInt().toFloat(), (cy - half).roundToInt().toFloat(), smooth)
    }

    /** Dibuja el icono de [symbol] (códigos de MET Norway) centrado en (cx, cy) con tamaño [s]. */
    fun draw(c: Canvas, symbol: String, cx: Float, cy: Float, s: Float) {
        val night = symbol.endsWith("_night") || symbol.endsWith("_polartwilight")
        fill.setShadowLayer(s * 0.06f, 0f, s * 0.02f, 0x33000000)
        stroke.setShadowLayer(s * 0.06f, 0f, s * 0.02f, 0x33000000)
        when {
            symbol.contains("thunder") -> { cloud(c, cx, cy - s * 0.08f, s); bolt(c, cx, cy + s * 0.22f, s) }
            symbol.contains("snow") || symbol.contains("sleet") -> { cloud(c, cx, cy - s * 0.1f, s); flakes(c, cx, cy + s * 0.28f, s) }
            symbol.contains("rain") || symbol.contains("drizzle") -> { cloud(c, cx, cy - s * 0.1f, s); drops(c, cx, cy + s * 0.28f, s) }
            symbol.contains("fog") -> fog(c, cx, cy, s)
            symbol.startsWith("partlycloudy") || symbol.startsWith("fair") -> {
                if (night) moon(c, cx - s * 0.16f, cy - s * 0.14f, s * 0.75f) else sun(c, cx - s * 0.16f, cy - s * 0.14f, s * 0.75f)
                cloud(c, cx + s * 0.08f, cy + s * 0.1f, s * 0.8f)
            }
            symbol.startsWith("clearsky") -> if (night) moon(c, cx, cy, s) else sun(c, cx, cy, s)
            else -> cloud(c, cx, cy, s)
        }
        fill.clearShadowLayer(); stroke.clearShadowLayer()
    }

    private fun sun(c: Canvas, cx: Float, cy: Float, s: Float) {
        fill.color = SUN
        c.drawCircle(cx, cy, s * 0.22f, fill)
        stroke.color = SUN; stroke.strokeWidth = s * 0.07f
        for (i in 0 until 8) {
            val a = (i * Math.PI / 4).toFloat()
            val r0 = s * 0.33f; val r1 = s * 0.46f
            c.drawLine(cx + cos(a) * r0, cy + sin(a) * r0, cx + cos(a) * r1, cy + sin(a) * r1, stroke)
        }
    }

    private fun moon(c: Canvas, cx: Float, cy: Float, s: Float) {
        val p = Path()
        p.addCircle(cx, cy, s * 0.34f, Path.Direction.CW)
        val cut = Path()
        cut.addCircle(cx + s * 0.18f, cy - s * 0.14f, s * 0.30f, Path.Direction.CW)
        p.op(cut, Path.Op.DIFFERENCE)
        fill.color = MOON
        c.drawPath(p, fill)
    }

    private fun cloud(c: Canvas, cx: Float, cy: Float, s: Float) {
        val p = Path()
        p.addCircle(cx - s * 0.18f, cy + s * 0.04f, s * 0.18f, Path.Direction.CW)
        p.addCircle(cx + s * 0.02f, cy - s * 0.08f, s * 0.24f, Path.Direction.CW)
        p.addCircle(cx + s * 0.24f, cy + s * 0.06f, s * 0.16f, Path.Direction.CW)
        p.addRoundRect(cx - s * 0.36f, cy + s * 0.02f, cx + s * 0.40f, cy + s * 0.22f, s * 0.1f, s * 0.1f, Path.Direction.CW)
        p.op(Path(), Path.Op.UNION)
        fill.color = CLOUD
        c.drawPath(p, fill)
    }

    private fun drops(c: Canvas, cx: Float, cy: Float, s: Float) {
        stroke.color = RAIN; stroke.strokeWidth = s * 0.07f
        for (i in -1..1) {
            val x = cx + i * s * 0.2f
            c.drawLine(x + s * 0.04f, cy - s * 0.06f, x - s * 0.03f, cy + s * 0.1f, stroke)
        }
    }

    private fun flakes(c: Canvas, cx: Float, cy: Float, s: Float) {
        fill.color = CLOUD
        for (i in -1..1) c.drawCircle(cx + i * s * 0.2f, cy + (if (i == 0) s * 0.05f else 0f), s * 0.05f, fill)
    }

    private fun bolt(c: Canvas, cx: Float, cy: Float, s: Float) {
        val p = Path()
        p.moveTo(cx + s * 0.04f, cy - s * 0.16f)
        p.lineTo(cx - s * 0.1f, cy + s * 0.04f)
        p.lineTo(cx + s * 0.01f, cy + s * 0.04f)
        p.lineTo(cx - s * 0.05f, cy + s * 0.2f)
        p.lineTo(cx + s * 0.12f, cy - s * 0.02f)
        p.lineTo(cx + s * 0.01f, cy - s * 0.02f)
        p.close()
        fill.color = BOLT
        c.drawPath(p, fill)
    }

    private fun fog(c: Canvas, cx: Float, cy: Float, s: Float) {
        stroke.color = CLOUD; stroke.strokeWidth = s * 0.08f
        for (i in -1..1) {
            val y = cy + i * s * 0.18f
            val off = if (i == 0) s * 0.06f else 0f
            c.drawLine(cx - s * 0.34f + off, y, cx + s * 0.34f + off, y, stroke)
        }
    }
}
