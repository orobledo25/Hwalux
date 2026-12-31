package com.hwalux.launcher

import android.content.Context
import android.graphics.Canvas
import android.graphics.ComposeShader
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.text.TextPaint
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowInsets
import android.view.WindowManager
import kotlin.math.abs
import kotlin.math.min

/** La muestra y el aviso real comparten el recorrido. El fondo propio evita fotografiar la app que hay debajo. */
internal class GlassBanner(ctx: Context, val notice: LockAlert, private val remove: (GlassBanner) -> Unit,
                           private val open: (LockAlert) -> Unit) : View(ctx) {
    private val d = resources.displayMetrics.density
    private val metrics = ctx.getSystemService(WindowManager::class.java).currentWindowMetrics
    private val lens = MusicIsland.camera(metrics, ctx.getSharedPreferences(HomeSettings.FILE, Context.MODE_PRIVATE), d)
    private val bar = metrics.windowInsets.getInsetsIgnoringVisibility(WindowInsets.Type.statusBars() or WindowInsets.Type.displayCutout()).top
    val edge = maxOf(bar.toFloat(), lens.y + lens.radius) + 2f * d
    val end = edge + 76f * d
    val high = (end + CardGlass.ROOM * d).toInt()
    val margin get() = maxOf(10f * d, width / 2f - 230f * d)
    private val dark = Prefs.isDark(ctx)
    private val glass = CardGlass(d, dark, true)
    // La luz atraviesa el bisel en diagonal. Con un color casi uniforme apenas se veía la refracción.
    private val span = metrics.bounds.width().toFloat()
    private val tintColors = if (Shade.lightTint(ctx)) Palettes.panelColors(ctx) else null
    private fun mix(base: Int, tint: Int, k: Float): Int {
        fun ch(s: Int): Int { val a = base ushr s and 255; val b = tint ushr s and 255; return (a + (b - a) * k + 0.5f).toInt().coerceIn(0, 255) }
        return (0xFF shl 24) or (ch(16) shl 16) or (ch(8) shl 8) or ch(0)
    }
    private val soft = ComposeShader(
        LinearGradient(0f, edge, span, end,
            if (dark) {
                val base = intArrayOf(0xFF517AA4.toInt(), 0xFF273951.toInt(), 0xFF343450.toInt(), 0xFF7167AA.toInt())
                tintColors?.let { intArrayOf(mix(base[0], it[0], 0.30f), mix(base[1], it[0], 0.16f), mix(base[2], it[1], 0.16f), mix(base[3], it[1], 0.30f)) } ?: base
            } else {
                val base = intArrayOf(0xFFA9D2FF.toInt(), 0xFFDCEBFF.toInt(), 0xFFEAE6FF.toInt(), 0xFFC7BAFF.toInt())
                tintColors?.let { intArrayOf(mix(base[0], Palettes.lighten(it[0], 0.58f), 0.32f), mix(base[1], Palettes.lighten(it[0], 0.80f), 0.20f), mix(base[2], Palettes.lighten(it[1], 0.80f), 0.20f), mix(base[3], Palettes.lighten(it[1], 0.58f), 0.32f)) } ?: base
            },
            floatArrayOf(0f, 0.26f, 0.72f, 1f), Shader.TileMode.CLAMP),
        LinearGradient(0f, edge, d * 15f, end,
            intArrayOf(0x65F2FBFF, 0x08CCEDFF, 0x00253565, 0x355FB8FF, 0x70FBF6FF.toInt()),
            floatArrayOf(0f, 0.24f, 0.62f, 0.90f, 1f), Shader.TileMode.CLAMP),
        PorterDuff.Mode.SRC_OVER)
    private val rim = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 0.85f * d
        shader = LinearGradient(0f, edge, span * 0.28f, end,
            intArrayOf(0xD9FFFFFF.toInt(), 0x42CEEEFF, 0x10FFFFFF, 0x80E2DAFF.toInt()),
            null, Shader.TileMode.MIRROR)
    }
    /** En claro, un hilo exterior azul-pizarra separa el cristal de fondos blancos sin añadir desenfoque por cuadro. */
    private val lightEdge = if (dark) null else Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 0.85f * d
        color = 0xFF1B2D54.toInt()
    }
    private fun ink(size: Float, weight: Int, lightColor: Int) = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = if (dark) -1 else lightColor
        textSize = size * d
        typeface = Typeface.create(Typeface.DEFAULT, weight, false)
        // En oscuro un halo oscuro separa las letras del cristal; en claro sin halo blanco para no lavar los trazos.
        if (dark) setShadowLayer(1.1f * d, 0f, 0.35f * d, 0xC5121830.toInt())
    }
    private val title = ink(if (dark) 15f else 15.5f, 650, 0xFF0B1020.toInt()).apply { if (!dark) letterSpacing = -0.01f }
    private val body = ink(14f, if (dark) 450 else 500, 0xFF1A2238.toInt())
    private val app = ink(if (dark) 11f else 11.5f, 600, 0xFF3A5282.toInt())
    private val icon = notice.icon?.constantState?.newDrawable(resources)?.mutate()
    private val box = RectF()
    private var progress = 0f
    private val spring = Spring { progress = it; invalidate() }
    private val timeout = Runnable { close() }
    private var leaving = false

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        spring.start(0f, 1f, 0f, 0.35f, 0.88f, 0.002f)
        postDelayed(timeout, 4500)
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(timeout)
        spring.cancel()
        super.onDetachedFromWindow()
    }

    private fun close() {
        if (leaving) return
        leaving = true
        removeCallbacks(timeout)
        spring.start(progress, 0f, spring.speed, 0.23f, 1f, 0.003f) { remove(this) }
    }

    override fun onDraw(c: Canvas) {
        val k = progress.coerceIn(0f, 1f)
        val x = lens.x + (width / 2f - lens.x) * k
        val y = lens.y + ((edge + end) / 2f - lens.y) * progress
        val r = lens.radius.coerceAtLeast(3f * d)
        val half = r + lens.flat + (width / 2f - margin - r - lens.flat) * k
        val h = r + (38f * d - r) * k
        box.set(x - half, y - h, x + half, y + h)
        val radius = min(h, r + (26f * d - r) * k)
        val opacity = if (dark) 0.72f else 0.87f
        glass.draw(c, box, radius, soft, min(opacity, k * 4f), 0.28f * (1f - k), 0f)
        lightEdge?.let { it.alpha = (k * 43).toInt(); c.drawRoundRect(box, radius, radius, it) }
        rim.alpha = (k * (if (dark) 235 else 210)).toInt()
        c.drawRoundRect(box, radius, radius, rim)
        // Cuando aparece el texto ya cabe a su ancho definitivo, sin cambiar de línea durante el vuelo.
        val a = ((k - 0.77f) / 0.23f).coerceIn(0f, 1f)
        if (a <= 0f) return
        c.save()
        c.scale(k, k, x, y)
        val left = x - width / 2f + margin
        icon?.let {
            it.alpha = (255 * a).toInt()
            it.setBounds((left + 15 * d).toInt(), (y - 20 * d).toInt(), (left + 55 * d).toInt(), (y + 20 * d).toInt())
            it.draw(c)
        }
        val tx = left + (if (icon != null) 67 else 18) * d
        val room = (2 * x - left - tx - 18 * d).coerceAtLeast(0f)
        app.alpha = (232 * a).toInt(); title.alpha = (255 * a).toInt(); body.alpha = (255 * a).toInt()
        val label = if (notice.app == notice.title) L("Ahora", "Now") else notice.app
        c.drawText(notice.fit.get(label, app, room), tx, y - 16f * d, app)
        c.drawText(notice.fit.get(notice.title, title, room), tx, y + 3f * d, title)
        c.drawText(notice.fit.get(notice.text, body, room), tx, y + 23f * d, body)
        c.restore()
    }

    private var downX = 0f
    private var downY = 0f
    private val slop = ViewConfiguration.get(ctx).scaledTouchSlop
    private var moved = false

    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (leaving) return false
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                if (progress < 0.9f || !box.contains(e.x, e.y)) return false
                downX = e.x; downY = e.y; moved = false
            }
            MotionEvent.ACTION_MOVE, MotionEvent.ACTION_UP -> {
                val dx = abs(e.x - downX); val dy = e.y - downY
                if (dx > slop || abs(dy) > slop) moved = true
                if (dy < -18 * d || dx > 36 * d) close()
                else if (e.actionMasked == MotionEvent.ACTION_UP && !moved) performClick()
            }
        }
        return true
    }

    override fun performClick(): Boolean {
        if (leaving) return false
        super.performClick()
        open(notice)
        if (isAttachedToWindow) close()
        return true
    }
}
