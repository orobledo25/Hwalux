package com.hwalux.launcher

import android.content.res.Configuration
import android.content.res.Resources
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader

/** La tarjeta sólida de los widgets con mucho que leer: blanca de día y casi negra con el tema oscuro del teléfono. */
internal class Paper(private val d: Float) {
    var night = false; private set
    var top = 0; private set
    var low = 0; private set
    var ink = 0; private set
    var sub = 0; private set
    var faint = 0; private set
    var accent = 0; private set
    /** El degradado de color; el de día sirve también de noche cuando lleva letra blanca encima. */
    var a = 0; private set
    var b = 0; private set
    var deepA = 0; private set
    var deepB = 0; private set
    var hair = 0; private set
    /** Lo que va hundido en ella: el hueco de la pila, un botón. */
    var well = 0; private set
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rim = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }

    fun dress(r: Resources) {
        val tint = WidgetTint.now
        night = (r.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
        if (night) { top = 0xFF20222E.toInt(); low = 0xFF161821.toInt(); ink = 0xFFF3F4FA.toInt(); sub = 0xFFA3A8BC.toInt(); faint = 0xFF6A7086.toInt(); hair = 0x1FFFFFFF; well = 0xFF2D3040.toInt() }
        else { top = 0xFFFFFFFF.toInt(); low = 0xFFF5F6FC.toInt(); ink = 0xFF161A2B.toInt(); sub = 0xFF666C82.toInt(); faint = 0xFFA6ACBE.toInt(); hair = 0x14000000; well = 0xFFE9EBFB.toInt() }
        val t = if (night) tint.night else tint.day
        accent = t.ink; a = t.a; b = t.b; deepA = tint.day.a; deepB = tint.day.b
    }

    /** Las esquinas las recorta quien aloja el widget. */
    fun sheet(c: Canvas, w: Float, h: Float, from: Int = top, to: Int = low) {
        fill.shader = LinearGradient(0f, 0f, 0f, h, from, to, Shader.TileMode.CLAMP)
        c.drawRect(-1f, -1f, w + 1f, h + 1f, fill)
    }
    fun edge(c: Canvas, w: Float, h: Float, corner: Float) {
        rim.color = hair; rim.strokeWidth = d
        c.drawRoundRect(0.5f * d, 0.5f * d, w - 0.5f * d, h - 0.5f * d, corner, corner, rim)
    }
}
