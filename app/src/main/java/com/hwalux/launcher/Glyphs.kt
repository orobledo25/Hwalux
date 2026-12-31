package com.hwalux.launcher

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import kotlin.math.max

const val G_INFO = 1; const val G_DOCK = 2; const val G_FOLDER = 3; const val G_TRASH = 4; const val G_WIDGET = 5
const val G_IMAGE = 6; const val G_SETTINGS = 7; const val G_THEME = 8; const val G_EDIT = 9; const val G_RESIZE = 10
const val G_REMOVE = 11; const val G_OUT = 12; const val G_HOME = 13; const val G_BACK = 14; const val G_PHONE = 15; const val G_CONFIG = 16
const val G_FLOAT = 17; const val G_SPLIT = 18; const val G_CHECK = 19; const val G_PAGES = 20; const val G_MUSIC = 21; const val G_SUN = 22
const val G_SWIPE = 23; const val G_BARS = 24; const val G_KEY = 25; const val G_HEART = 26; const val G_LOCK = 27
const val G_APART = 28
/** Opciones que un menú enseña dibujadas. */
const val LOOK_EVEN = 1; const val LOOK_NEST = 2


/** Iconos de línea compartidos por los menús del escritorio y los Ajustes. */
object Glyphs {
    /** Iconos de línea para los menús (dibujados, sin recursos). [s] = lado de referencia. */
    fun draw(c: Canvas, id: Int, cx: Float, cy: Float, s: Float, gp: Paint) {
        if (id == 0) return
        gp.strokeWidth = max(1.5f, s * 0.085f); gp.style = Paint.Style.STROKE
        val h = s * 0.42f
        val r = RectF()
        when (id) {
            G_MUSIC -> {
                c.drawLine(cx - h * 0.35f, cy + h * 0.55f, cx - h * 0.35f, cy - h * 0.72f, gp)
                c.drawLine(cx + h * 0.75f, cy + h * 0.35f, cx + h * 0.75f, cy - h * 0.92f, gp)
                c.drawLine(cx - h * 0.35f, cy - h * 0.72f, cx + h * 0.75f, cy - h * 0.92f, gp)
                gp.style = Paint.Style.FILL; c.drawCircle(cx - h * 0.6f, cy + h * 0.6f, h * 0.3f, gp); c.drawCircle(cx + h * 0.5f, cy + h * 0.4f, h * 0.3f, gp); gp.style = Paint.Style.STROKE
            }
            G_LOCK -> {
                r.set(cx - h * 0.78f, cy - h * 0.12f, cx + h * 0.78f, cy + h * 0.95f); c.drawRoundRect(r, h * 0.3f, h * 0.3f, gp)
                r.set(cx - h * 0.46f, cy - h * 0.98f, cx + h * 0.46f, cy - h * 0.06f); c.drawArc(r, 180f, 180f, false, gp)
                c.drawLine(cx - h * 0.46f, cy - h * 0.52f, cx - h * 0.46f, cy - h * 0.12f, gp); c.drawLine(cx + h * 0.46f, cy - h * 0.52f, cx + h * 0.46f, cy - h * 0.12f, gp)
            }
            G_SWIPE -> {
                c.drawLine(cx, cy + h * 0.45f, cx, cy - h * 0.9f, gp)
                c.drawLine(cx, cy - h * 0.9f, cx - h * 0.5f, cy - h * 0.38f, gp); c.drawLine(cx, cy - h * 0.9f, cx + h * 0.5f, cy - h * 0.38f, gp)
                c.drawLine(cx - h * 0.7f, cy + h * 0.95f, cx + h * 0.7f, cy + h * 0.95f, gp)
            }
            G_BARS -> {
                r.set(cx - h * 0.72f, cy - h, cx + h * 0.72f, cy + h); c.drawRoundRect(r, h * 0.35f, h * 0.35f, gp)
                c.drawLine(cx - h * 0.38f, cy - h * 0.6f, cx + h * 0.38f, cy - h * 0.6f, gp); c.drawLine(cx - h * 0.22f, cy + h * 0.64f, cx + h * 0.22f, cy + h * 0.64f, gp)
            }
            G_HEART -> {
                val p = android.graphics.Path(); p.moveTo(cx, cy + h * 0.88f)
                p.cubicTo(cx - h * 1.35f, cy - h * 0.05f, cx - h * 0.78f, cy - h * 1.12f, cx, cy - h * 0.38f)
                p.cubicTo(cx + h * 0.78f, cy - h * 1.12f, cx + h * 1.35f, cy - h * 0.05f, cx, cy + h * 0.88f); p.close()
                gp.strokeJoin = Paint.Join.ROUND; c.drawPath(p, gp)
            }
            G_KEY -> {
                c.drawCircle(cx - h * 0.45f, cy, h * 0.45f, gp)
                c.drawLine(cx, cy, cx + h * 0.95f, cy, gp); c.drawLine(cx + h * 0.9f, cy, cx + h * 0.9f, cy + h * 0.45f, gp); c.drawLine(cx + h * 0.5f, cy, cx + h * 0.5f, cy + h * 0.36f, gp)
            }
            G_SUN -> {
                c.drawCircle(cx, cy, h * 0.42f, gp)
                for (k in 0 until 8) { val a = k * Math.PI / 4.0; val x = kotlin.math.cos(a).toFloat(); val y = kotlin.math.sin(a).toFloat()
                    c.drawLine(cx + x * h * 0.7f, cy + y * h * 0.7f, cx + x * h, cy + y * h, gp) }
            }
            G_INFO -> { c.drawCircle(cx, cy, h, gp); c.drawLine(cx, cy - h * 0.05f, cx, cy + h * 0.45f, gp); c.drawPoint(cx, cy - h * 0.42f, gp) }
            G_DOCK -> { r.set(cx - h, cy - h, cx + h, cy + h); c.drawRoundRect(r, h * 0.35f, h * 0.35f, gp); c.drawLine(cx - h * 0.55f, cy + h * 0.45f, cx + h * 0.55f, cy + h * 0.45f, gp) }
            G_CHECK -> { c.drawLine(cx - h * 0.8f, cy + h * 0.05f, cx - h * 0.2f, cy + h * 0.6f, gp); c.drawLine(cx - h * 0.2f, cy + h * 0.6f, cx + h * 0.85f, cy - h * 0.6f, gp) }
            G_FLOAT -> {
                r.set(cx - h, cy - h * 0.8f, cx + h, cy + h * 0.8f); c.drawRoundRect(r, h * 0.3f, h * 0.3f, gp)
                gp.style = Paint.Style.FILL; r.set(cx - h * 0.05f, cy - h * 0.05f, cx + h * 0.65f, cy + h * 0.48f); c.drawRoundRect(r, h * 0.16f, h * 0.16f, gp); gp.style = Paint.Style.STROKE
            }
            G_SPLIT -> {
                r.set(cx - h * 0.8f, cy - h, cx + h * 0.8f, cy - h * 0.16f); c.drawRoundRect(r, h * 0.25f, h * 0.25f, gp)
                r.set(cx - h * 0.8f, cy + h * 0.16f, cx + h * 0.8f, cy + h); c.drawRoundRect(r, h * 0.25f, h * 0.25f, gp)
            }
            G_FOLDER -> {
                r.set(cx - h, cy - h * 0.75f, cx + h, cy + h * 0.8f); c.drawRoundRect(r, h * 0.25f, h * 0.25f, gp)
                c.drawLine(cx - h, cy - h * 0.3f, cx + h, cy - h * 0.3f, gp)
            }
            G_TRASH -> {
                c.drawLine(cx - h, cy - h * 0.6f, cx + h, cy - h * 0.6f, gp)
                c.drawLine(cx - h * 0.35f, cy - h * 0.6f, cx - h * 0.25f, cy - h, gp); c.drawLine(cx - h * 0.25f, cy - h, cx + h * 0.25f, cy - h, gp); c.drawLine(cx + h * 0.25f, cy - h, cx + h * 0.35f, cy - h * 0.6f, gp)
                r.set(cx - h * 0.72f, cy - h * 0.6f, cx + h * 0.72f, cy + h); c.drawRoundRect(r, h * 0.2f, h * 0.2f, gp)
            }
            G_WIDGET -> {
                val q = h * 0.85f; val g = h * 0.15f
                r.set(cx - q - g, cy - q - g, cx - g, cy - g); c.drawRoundRect(r, q * 0.3f, q * 0.3f, gp)
                r.set(cx + g, cy - q - g, cx + q + g, cy - g); c.drawRoundRect(r, q * 0.3f, q * 0.3f, gp)
                r.set(cx - q - g, cy + g, cx - g, cy + q + g); c.drawRoundRect(r, q * 0.3f, q * 0.3f, gp)
                r.set(cx + g, cy + g, cx + q + g, cy + q + g); c.drawRoundRect(r, q * 0.3f, q * 0.3f, gp)
            }
            G_IMAGE -> {
                r.set(cx - h, cy - h * 0.8f, cx + h, cy + h * 0.8f); c.drawRoundRect(r, h * 0.25f, h * 0.25f, gp)
                val path = Path(); path.moveTo(cx - h * 0.75f, cy + h * 0.55f); path.lineTo(cx - h * 0.2f, cy - h * 0.05f); path.lineTo(cx + h * 0.15f, cy + h * 0.3f); path.lineTo(cx + h * 0.4f, cy + h * 0.1f); path.lineTo(cx + h * 0.75f, cy + h * 0.55f)
                c.drawPath(path, gp); c.drawCircle(cx + h * 0.4f, cy - h * 0.35f, h * 0.13f, gp)
            }
            G_SETTINGS -> {
                c.drawCircle(cx, cy, h * 0.35f, gp)
                for (k in 0 until 8) {
                    val ang = Math.PI * k / 4
                    val ca = kotlin.math.cos(ang).toFloat(); val sa = kotlin.math.sin(ang).toFloat()
                    c.drawLine(cx + ca * h * 0.62f, cy + sa * h * 0.62f, cx + ca * h, cy + sa * h, gp)
                }
                c.drawCircle(cx, cy, h * 0.68f, gp)
            }
            G_THEME -> {
                c.drawCircle(cx, cy, h, gp)
                gp.style = Paint.Style.FILL; r.set(cx - h, cy - h, cx + h, cy + h); c.drawArc(r, 90f, 180f, true, gp); gp.style = Paint.Style.STROKE
            }
            G_EDIT -> {
                c.drawLine(cx - h * 0.7f, cy + h * 0.7f, cx + h * 0.55f, cy - h * 0.55f, gp)
                c.drawLine(cx - h * 0.7f, cy + h * 0.7f, cx - h * 0.8f, cy + h * 0.9f, gp)
                c.drawLine(cx + h * 0.3f, cy - h * 0.8f, cx + h * 0.8f, cy - h * 0.3f, gp)
                c.drawLine(cx - h * 0.1f, cy + h * 0.95f, cx + h, cy + h * 0.95f, gp)
            }
            G_RESIZE -> {
                c.drawLine(cx - h * 0.8f, cy + h * 0.8f, cx + h * 0.8f, cy - h * 0.8f, gp)
                c.drawLine(cx + h * 0.8f, cy - h * 0.8f, cx + h * 0.15f, cy - h * 0.8f, gp); c.drawLine(cx + h * 0.8f, cy - h * 0.8f, cx + h * 0.8f, cy - h * 0.15f, gp)
                c.drawLine(cx - h * 0.8f, cy + h * 0.8f, cx - h * 0.15f, cy + h * 0.8f, gp); c.drawLine(cx - h * 0.8f, cy + h * 0.8f, cx - h * 0.8f, cy + h * 0.15f, gp)
            }
            // Una carpeta que se deshace: sus cuatro apps, cada una por su lado.
            G_APART -> for (k in 0..3) {
                val x = cx + (if (k % 2 == 0) -1f else 1f) * h * 0.66f; val y = cy + (if (k < 2) -1f else 1f) * h * 0.66f
                r.set(x - h * 0.31f, y - h * 0.31f, x + h * 0.31f, y + h * 0.31f); c.drawRoundRect(r, h * 0.2f, h * 0.2f, gp)
            }
            G_REMOVE -> { c.drawCircle(cx, cy, h, gp); c.drawLine(cx - h * 0.5f, cy, cx + h * 0.5f, cy, gp) }
            G_OUT -> {
                r.set(cx - h, cy - h * 0.2f, cx + h, cy + h); c.drawRoundRect(r, h * 0.2f, h * 0.2f, gp)
                c.drawLine(cx, cy + h * 0.4f, cx, cy - h, gp); c.drawLine(cx, cy - h, cx - h * 0.4f, cy - h * 0.6f, gp); c.drawLine(cx, cy - h, cx + h * 0.4f, cy - h * 0.6f, gp)
            }
            G_HOME -> {
                val path = Path(); path.moveTo(cx - h, cy - h * 0.05f); path.lineTo(cx, cy - h); path.lineTo(cx + h, cy - h * 0.05f)
                c.drawPath(path, gp); r.set(cx - h * 0.7f, cy - h * 0.3f, cx + h * 0.7f, cy + h); c.drawRect(r, gp)
            }
            G_BACK -> {
                c.drawLine(cx - h, cy, cx + h, cy, gp); c.drawLine(cx - h, cy, cx - h * 0.45f, cy - h * 0.55f, gp); c.drawLine(cx - h, cy, cx - h * 0.45f, cy + h * 0.55f, gp)
            }
            G_PHONE -> { r.set(cx - h * 0.6f, cy - h, cx + h * 0.6f, cy + h); c.drawRoundRect(r, h * 0.25f, h * 0.25f, gp); c.drawLine(cx - h * 0.15f, cy + h * 0.7f, cx + h * 0.15f, cy + h * 0.7f, gp) }
            G_PAGES -> {
                r.set(cx - h, cy - h * 0.75f, cx + h * 0.1f, cy + h * 0.75f); c.drawRoundRect(r, h * 0.28f, h * 0.28f, gp)
                c.drawLine(cx + h * 0.5f, cy - h * 0.6f, cx + h * 0.5f, cy + h * 0.6f, gp)
                c.drawLine(cx + h * 0.95f, cy - h * 0.35f, cx + h * 0.95f, cy + h * 0.35f, gp)
            }
            G_CONFIG -> {
                c.drawLine(cx - h, cy - h * 0.5f, cx + h, cy - h * 0.5f, gp); c.drawLine(cx - h, cy + h * 0.5f, cx + h, cy + h * 0.5f, gp)
                gp.style = Paint.Style.FILL
                c.drawCircle(cx - h * 0.35f, cy - h * 0.5f, h * 0.22f, gp); c.drawCircle(cx + h * 0.4f, cy + h * 0.5f, h * 0.22f, gp)
                gp.style = Paint.Style.STROKE
            }
        }
    }

}
