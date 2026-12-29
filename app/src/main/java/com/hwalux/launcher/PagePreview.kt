package com.hwalux.launcher

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.os.SystemClock
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.tanh

/** Formas de pasar de página y su muestra en pequeño: dos páginas que van y vienen. */
object PagePreview {
    const val TIDE = 0; const val CLASSIC = 1; const val DEPTH = 2
    /** En el orden en que se ofrecen. */
    val ORDER = intArrayOf(TIDE, DEPTH, CLASSIC)
    fun name(fx: Int) = when (fx) { TIDE -> L("Marea", "Tide"); DEPTH -> L("Profundidad", "Depth"); else -> L("Clásica", "Classic") }

    /** Tamaño de una página a distancia [p] (0 = delante, ±1 = fuera). */
    fun depthScale(p: Float): Float { val t = min(abs(p), 1f); return 1f - 0.16f * t * t * (3f - 2f * t) }
    /** Lo que se arrima hacia el centro, en anchos de página, para que el hueco entre las dos no crezca. */
    fun depthShift(p: Float, s: Float) = -p.coerceIn(-1f, 1f) * (1f - s) * 0.5f

    private const val LOOP = 2600f
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val box = RectF()

    private fun smooth(x: Float): Float { val t = x.coerceIn(0f, 1f); return t * t * t * (t * (6f * t - 15f) + 10f) }
    private fun at(ms: Float): Float {
        val t = ((ms % LOOP) + LOOP) % LOOP / LOOP
        return if (t < 0.5f) smooth((t - 0.12f) / 0.26f) else 1f - smooth((t - 0.62f) / 0.26f)
    }

    fun draw(c: Canvas, r: RectF, fx: Int, dark: Boolean, alpha: Int) {
        val ms = (SystemClock.uptimeMillis() % LOOP.toLong()).toFloat()
        val pos = at(ms)
        val w = r.width(); val h = r.height(); val rad = w * 0.2f
        val base = if (dark) 255 else 20
        paint.color = Color.argb(alpha * (if (dark) 26 else 18) / 255, base, base, base)
        c.drawRoundRect(r, rad, rad, paint)
        c.save(); c.clipRect(r)
        // Se pasa un poco y vuelve, como la de verdad.
        val lag = if (fx == TIDE) pos - at(ms - 110f) - 0.55f * (at(ms - 130f) - at(ms - 240f)) else 0f
        val cell = w / 3.4f; val size = cell * 0.6f; val x0 = (w - 3 * cell) / 2f; val y0 = (h - 4 * cell) / 2f
        for (page in 0..1) {
            val p = page - pos
            if (abs(p) >= 1f) continue
            // La primera en blanco y la segunda en el azul-morado de la casa: se ve quién entra y quién sale.
            if (page == 0) paint.color = Color.argb(alpha * (if (dark) 215 else 150) / 255, if (dark) 255 else 60, if (dark) 255 else 66, if (dark) 255 else 92)
            else paint.color = Color.argb(alpha * 235 / 255, 0x7B, 0x7C, 0xFF)
            val s = if (fx == DEPTH) depthScale(p) else 1f
            val left = r.left + (p + if (fx == DEPTH) depthShift(p, s) else 0f) * w
            c.save(); c.scale(s, s, left + w / 2f, r.centerY())
            for (row in 0..3) for (col in 0..2) {
                if (page == 1 && row == 0 && col > 0 || page == 0 && row == 3 && col == 2) continue
                val wide = page == 1 && row == 0
                var x = left + x0 + col * cell + (cell - size) / 2f
                val y = r.top + y0 + row * cell + (cell - size) / 2f
                var grow = 0f
                if (lag != 0f) {
                    // El dedo, al borde hacia el que se tira: lo lejano llega después.
                    val from = r.left + (if (lag > 0f) w * 0.8f else w * 0.2f)
                    val far = min(abs(x + size / 2f - from) / cell + 0.35f * abs(row - 2f), 5f)
                    x += far * cell * 0.2f * tanh(lag * 3.2f)
                    grow = ((x + size / 2f - from) / cell).coerceIn(-1f, 1f) * 0.24f * tanh(lag * 3.2f)
                }
                val wd = if (wide) 2 * cell + size else size
                box.set(x - wd * grow / 2f, y + size * grow * 0.28f, x + wd * (1f + grow / 2f), y + size * (1f - grow * 0.28f))
                c.drawRoundRect(box, size * 0.3f, size * 0.3f, paint)
            }
            c.restore()
        }
        c.restore()
    }
}

/** Las transiciones con su muestra, para tocar la que gusta (Ajustes). */
class FxPicker(ctx: Context, private val dark: Boolean, private val accent: Int, private var now: Int, private val onPick: (Int) -> Unit) : View(ctx) {
    private val d = resources.displayMetrics.density
    private val text = android.text.TextPaint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 13f * resources.displayMetrics.scaledDensity; textAlign = Paint.Align.CENTER }
    private val rim = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 2f * d; color = accent }
    private val r = RectF()
    private val seen = android.graphics.Rect()

    override fun onMeasure(w: Int, h: Int) = setMeasuredDimension(MeasureSpec.getSize(w), (136f * d).toInt())

    override fun onDraw(c: Canvas) {
        val cw = width / PagePreview.ORDER.size.toFloat()
        for ((i, fx) in PagePreview.ORDER.withIndex()) {
            val cx = cw * (i + 0.5f)
            r.set(cx - 32f * d, 8f * d, cx + 32f * d, 104f * d)
            PagePreview.draw(c, r, fx, dark, 255)
            if (fx == now) { r.inset(-3f * d, -3f * d); c.drawRoundRect(r, 15f * d, 15f * d, rim) }
            text.color = if (fx == now) accent else if (dark) 0xCCFFFFFF.toInt() else 0x99000000.toInt()
            c.drawText(PagePreview.name(fx), cx, 126f * d, text)
        }
        // Solo se mueve mientras se ve.
        if (isShown && getGlobalVisibleRect(seen)) postInvalidateOnAnimation() else postInvalidateDelayed(400)
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (e.actionMasked == MotionEvent.ACTION_UP) {
            val fx = PagePreview.ORDER[(e.x / width * PagePreview.ORDER.size).toInt().coerceIn(0, PagePreview.ORDER.size - 1)]
            if (fx != now) { now = fx; performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK); onPick(fx); announceForAccessibility(PagePreview.name(fx)) }
            invalidate()
        }
        return true
    }
}
