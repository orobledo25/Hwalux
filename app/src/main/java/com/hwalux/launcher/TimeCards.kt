package com.hwalux.launcher

import android.app.AlarmManager
import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RenderNode
import android.graphics.Shader
import android.graphics.Typeface
import android.provider.AlarmClock
import android.text.TextPaint
import android.text.format.DateFormat
import android.widget.RemoteViews
import java.text.SimpleDateFormat
import java.time.ZonedDateTime
import java.util.Date
import java.util.Locale
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin

/** Los relojes en tarjeta, de 2 × 2: agujas y cifras. El de cristal, sin tarjeta, es [ClockWidget]. */
class DialWidget : AppWidgetProvider() {
    override fun onUpdate(ctx: Context, awm: AppWidgetManager, ids: IntArray) = TimeCard.plain(ctx, awm, ids, "dial_widget", 7)
}
class DigitsWidget : AppWidgetProvider() {
    override fun onUpdate(ctx: Context, awm: AppWidgetManager, ids: IntArray) = TimeCard.plain(ctx, awm, ids, "digits_widget", 8)
}

/** Lo común: se dibuja una vez por minuto, solo mientras se ve. Entre medias es una imagen quieta. */
abstract class TimeCard(ctx: Context) : LiveView(ctx) {
    protected fun text(weight: Int) = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Typeface.create(Typeface.DEFAULT, weight, false); textAlign = Paint.Align.CENTER }
    protected val bold = text(600); protected val num = text(400)
    protected val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    protected val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
    private val box = android.graphics.Rect()
    internal val paper = Paper(d)
    private val page = RenderNode("hg-time")
    /** Para la muestra del selector: una hora fija, que queda mejor. */
    internal var fixed: ZonedDateTime? = null
    protected val now: ZonedDateTime get() = fixed ?: ZonedDateTime.now()

    init { paper.dress(resources); setOnClickListener { openClock(context) } }

    private var counting = false
    private val tick = object : Runnable {
        override fun run() {
            renew(); removeCallbacks(this)
            postDelayed(this, 60_000L - System.currentTimeMillis() % 60_000L + 15L)
        }
    }
    private fun renew() {
        contentDescription = DateFormat.getTimeFormat(context).format(Date()) + ", " + Lang.longDate().format(Date())
        wroteW = 0; invalidate()
    }
    private val changes = object : BroadcastReceiver() { override fun onReceive(c: Context, i: Intent) = tick.run() }
    override fun onVisibilityAggregated(isVisible: Boolean) {
        super.onVisibilityAggregated(isVisible)
        if (isVisible == counting) return
        counting = isVisible
        val app = context.applicationContext
        try {
            if (isVisible) {
                app.registerReceiver(changes, IntentFilter(Intent.ACTION_TIME_CHANGED).apply { addAction(Intent.ACTION_TIMEZONE_CHANGED); addAction(Intent.ACTION_LOCALE_CHANGED); addAction(AlarmManager.ACTION_NEXT_ALARM_CLOCK_CHANGED) }, Context.RECEIVER_EXPORTED)
                tick.run()
            } else { app.unregisterReceiver(changes); removeCallbacks(tick) }
        } catch (_: Throwable) { }
    }
    override fun onConfigurationChanged(c: Configuration) { super.onConfigurationChanged(c); paper.dress(resources); renew() }

    override fun step(dt: Float) = false

    private var wroteW = 0; private var wroteH = 0; private var wroteCorner = 0f
    override fun paint(c: Canvas, soft: Shader) {
        val w = width.toFloat(); val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        if (!c.isHardwareAccelerated) { write(c, w, h); return }
        if (wroteW != width || wroteH != height || wroteCorner != corner || !page.hasDisplayList()) {
            wroteW = width; wroteH = height; wroteCorner = corner
            page.setPosition(0, 0, width, height); page.setUseCompositingLayer(true, null)
            val r = page.beginRecording(); try { write(r, w, h) } finally { page.endRecording() }
        }
        page.translationX = atX.roundToInt() - atX; page.translationY = atY.roundToInt() - atY
        c.drawRenderNode(page)
    }
    private fun write(c: Canvas, w: Float, h: Float) {
        paper.sheet(c, w, h)
        val s = min(w, h)
        c.save(); c.translate((w - s) / 2f, (h - s) / 2f); face(c, s, s / 150f); c.restore()
        paper.edge(c, w, h, corner)
    }
    /** El reloj, en un cuadrado de [s] px; [u]: una centésima y media de su lado. */
    protected abstract fun face(c: Canvas, s: Float, u: Float)

    protected fun brand(x0: Float, y0: Float, x1: Float, y1: Float) = LinearGradient(x0, y0, x1, y1, paper.a, paper.b, Shader.TileMode.CLAMP)
    /** Centrado en ([x], [y]). */
    protected fun put(c: Canvas, p: TextPaint, s: String, x: Float, y: Float, size: Float, color: Int, room: Float = 0f) {
        p.textSize = size; p.color = color
        if (room > 0f) { val need = p.measureText(s); if (need > room) p.textSize = size * room / need }
        c.drawText(s, x, y - (p.ascent() + p.descent()) / 2f, p)
    }
    /** Una cifra en ([x], [y]), centrada por lo que se ve: la letra reserva sitio para lo que baja de la línea, y las cifras no bajan. */
    protected fun figure(c: Canvas, p: TextPaint, s: String, x: Float, y: Float, size: Float, color: Int) {
        p.textSize = size; p.color = color; p.textAlign = Paint.Align.LEFT; p.getTextBounds(s, 0, s.length, box)
        c.drawText(s, x - box.exactCenterX(), y - box.exactCenterY(), p); p.textAlign = Paint.Align.CENTER
    }
    protected fun name(pattern: String, at: ZonedDateTime): String = SimpleDateFormat(pattern, Locale.getDefault()).format(Date.from(at.toInstant())).trimEnd('.').uppercase(Locale.getDefault())

    companion object {
        /** En otros launchers, el reloj lo pone el propio Android. */
        internal fun plain(ctx: Context, awm: AppWidgetManager, ids: IntArray, layout: String, code: Int) {
            val v = RemoteViews(ctx.packageName, ctx.resources.getIdentifier(layout, "layout", "com.hwalux.launcher"))
            v.setOnClickPendingIntent(ctx.resources.getIdentifier("t_root", "id", "com.hwalux.launcher"),
                PendingIntent.getActivity(ctx, code, Intent(AlarmClock.ACTION_SHOW_ALARMS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE))
            awm.updateAppWidget(ids, v)
        }
        /** La app de reloj del teléfono. */
        internal fun openClock(ctx: Context) {
            try {
                val pm = ctx.packageManager
                val ask = Intent(AlarmClock.ACTION_SHOW_ALARMS)
                // Con dos relojes y ninguno por defecto, Android contesta con su selector: entonces, el que traía el teléfono.
                val all = pm.queryIntentActivities(ask, 0).map { it.activityInfo }
                val set = pm.resolveActivity(ask, 0)?.activityInfo?.packageName
                val pkg = set?.takeIf { p -> all.any { it.packageName == p } }
                    ?: (all.firstOrNull { it.applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_SYSTEM != 0 } ?: all.firstOrNull())?.packageName ?: return
                pm.getLaunchIntentForPackage(pkg)?.let { ctx.startActivity(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            } catch (_: Throwable) { }
        }
    }
}

/** Analógico: las marcas siguen la forma de la tarjeta en vez de un círculo. Sin segundero, que obligaría a dibujar sin parar. */
class DialView(ctx: Context) : TimeCard(ctx) {
    /** Hasta dónde llega un cuadrado de esquinas redondas en la dirección [a]. */
    private fun reach(a: Double, r: Float): Float = r / (abs(sin(a)).pow(BEND) + abs(cos(a)).pow(BEND)).pow(1.0 / BEND).toFloat()

    override fun face(c: Canvas, s: Float, u: Float) {
        val m = s / 2f; val r = 65f * u; val t = now
        for (i in 0 until 60) {
            val a = i * PI / 30.0; val x = sin(a).toFloat(); val y = -cos(a).toFloat()
            val hour = i % 5 == 0; val far = reach(a, r)
            line.strokeWidth = (if (hour) 2.4f else 1.1f) * u; line.color = if (hour) paper.ink else paper.faint
            val near = far - (if (hour) 7.5f else 4f) * u
            c.drawLine(m + x * near, m + y * near, m + x * far, m + y * far, line)
        }
        for (n in 1..12) {
            val a = n * PI / 6.0; val at = reach(a, r) - 18f * u; val main = n % 3 == 0
            figure(c, if (main) bold else num, n.toString(), m + sin(a).toFloat() * at, m - cos(a).toFloat() * at, (if (main) 17f else 13f) * u, if (main) paper.ink else paper.sub)
        }
        val min = t.minute * 6f; val hr = (t.hour % 12) * 30f + t.minute * 0.5f
        // La fecha, donde no la tapen las agujas: debajo del centro o, si alguna pasa por ahí, encima.
        fun gap(to: Float) = min(turn(hr, to), turn(min, to))
        val under = gap(180f) >= 52f || gap(180f) >= gap(0f)
        put(c, bold, name("EEE", t) + " " + t.dayOfMonth, m, m + (if (under) 21f else -21f) * u, 9.5f * u, paper.accent, 40f * u)

        // La sombra cae siempre hacia abajo, gire lo que gire la aguja.
        for (pass in 0..1) {
            c.save(); if (pass == 0) c.translate(0f, 1.6f * u)
            hand(c, m, hr, 31f * u, 6.2f * u, if (pass == 0) SHADE else paper.ink, false, u)
            hand(c, m, min, 48f * u, 4.6f * u, if (pass == 0) SHADE else 0, true, u)
            c.restore()
        }
        fill.color = paper.ink; c.drawCircle(m, m, 5.2f * u, fill)
        fill.color = paper.top; c.drawCircle(m, m, 2.1f * u, fill)
    }
    /** Los grados que separan dos direcciones, por el lado corto. */
    private fun turn(a: Float, b: Float): Float { val g = abs(a - b) % 360f; return min(g, 360f - g) }
    private fun hand(c: Canvas, m: Float, deg: Float, long: Float, thick: Float, color: Int, tinted: Boolean, u: Float) {
        c.save(); c.rotate(deg, m, m)
        line.strokeWidth = thick
        if (color != 0) line.color = color else { line.color = -1; if (tinted) line.shader = brand(m, m - long, m, m) }
        c.drawLine(m, m + 7f * u, m, m - long, line)
        line.shader = null
        c.restore()
    }
    private companion object { const val BEND = 5.0; const val SHADE = 0x22000A28 }
}

/** Digital: la hora en dos renglones, con la letra del teléfono, como el calendario, y al lado, el día y la próxima alarma. */
class DigitsView(ctx: Context) : TimeCard(ctx) {
    private val bell = Path()
    private val big = text(500)

    override fun face(c: Canvas, s: Float, u: Float) {
        val t = now; val full = DateFormat.is24HourFormat(context)
        val h = if (full) t.hour else (t.hour + 11) % 12 + 1
        // Todas las cifras de la letra miden lo mismo: horas y minutos quedan en columna.
        val mid = 57f * u; val low = 133.5f * u
        big.textSize = 72f * u
        big.color = paper.ink; c.drawText("%02d".format(Locale.ROOT, h), mid, 69f * u, big)
        big.color = -1; big.shader = brand(16f * u, low - 53f * u, 98f * u, low)
        c.drawText("%02d".format(Locale.ROOT, t.minute), mid, low, big); big.shader = null

        val x = 121f * u; val room = 38f * u
        val next = if (fixed != null) null else try { context.getSystemService(AlarmManager::class.java).nextAlarmClock?.triggerTime } catch (_: Throwable) { null }
        // Solo la de las próximas 24 horas: la de otro día se leería como la de hoy.
        val rings = next != null && next - System.currentTimeMillis() in 0L until 86_400_000L
        // Sin alarma, lo que hay queda centrado junto a la hora.
        c.save(); if (!rings) c.translate(0f, (if (full) 34f else 21f) * u)
        put(c, bold, name("EEE", t), x, 21f * u, 13f * u, paper.accent, room)
        figure(c, num, t.dayOfMonth.toString(), x, 42f * u, 28f * u, paper.ink)
        put(c, bold, name("LLL", t), x, 62f * u, 11f * u, paper.sub, room)
        if (!full) put(c, bold, name("a", t).replace(".", "").replace("\u00A0", "").replace(" ", ""), x, 88f * u, 12f * u, paper.sub, room)
        c.restore()
        if (rings) {
            bellAt(c, x, 113f * u, 6.2f * u)
            put(c, num, SimpleDateFormat(if (full) "H:mm" else "h:mm", Locale.getDefault()).format(Date(next!!)), x, 129f * u, 12.5f * u, paper.ink, room)
        }
    }
    private fun bellAt(c: Canvas, x: Float, y: Float, r: Float) {
        bell.reset(); bell.moveTo(x - r, y + r * 0.62f); bell.cubicTo(x - r * 0.45f, y + r * 0.2f, x - r * 0.95f, y - r, x, y - r)
        bell.cubicTo(x + r * 0.95f, y - r, x + r * 0.45f, y + r * 0.2f, x + r, y + r * 0.62f); bell.close()
        fill.color = paper.accent; c.drawPath(bell, fill); c.drawCircle(x, y + r * 0.95f, r * 0.24f, fill)
    }
}
