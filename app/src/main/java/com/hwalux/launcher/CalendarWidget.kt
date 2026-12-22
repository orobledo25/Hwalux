package com.hwalux.launcher

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RenderNode
import android.graphics.Shader
import android.graphics.Typeface
import android.widget.RemoteViews
import java.text.DateFormatSymbols
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale
import kotlin.math.min
import kotlin.math.roundToInt

/** El día de hoy sobre el cristal: con su semana en 2 × 2 y con el mes entero en 4 × 2. No lee la agenda, así que no pide permiso. */
class CalendarWidget : AppWidgetProvider() {
    override fun onUpdate(ctx: Context, awm: AppWidgetManager, ids: IntArray) {
        // Para otros launchers: la fecha la pone el propio sistema.
        val v = RemoteViews(ctx.packageName, ctx.resources.getIdentifier("calendar_widget", "layout", "com.hwalux.launcher"))
        val open = open(ctx)
        if (open != null) v.setOnClickPendingIntent(ctx.resources.getIdentifier("c_root", "id", "com.hwalux.launcher"),
            PendingIntent.getActivity(ctx, 4, open, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE))
        awm.updateAppWidget(ids, v)
    }

    companion object {
        private const val HUAWEI_CALENDAR = "com.huawei.calendar"
        fun open(ctx: Context): Intent? = (ctx.packageManager.getLaunchIntentForPackage(HUAWEI_CALENDAR)
            ?: Intent.makeMainSelectorActivity(Intent.ACTION_MAIN, Intent.CATEGORY_APP_CALENDAR).takeIf { it.resolveActivity(ctx.packageManager) != null })
            ?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
}

/** El calendario en Hwalux. Se dibuja una vez al día: el resto del tiempo es una imagen quieta. */
class CalendarView(ctx: Context) : LiveView(ctx) {
    private fun text(weight: Int) = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Typeface.create(Typeface.DEFAULT, weight, false) }
    private val big = text(300); private val title = text(500); private val num = text(400); private val bold = text(600)
    private val mark = Paint(Paint.ANTI_ALIAS_FLAG)

    private val label = RenderNode("hg-calendar")
    private var today: Calendar = Calendar.getInstance()
    /** Desde y hasta cuándo vale lo dibujado. */
    private var from = 0L
    private var until = 0L

    init {
        setOnClickListener { try { CalendarWidget.open(context)?.let { context.startActivity(it) } } catch (_: Throwable) { } }
        read()
    }

    private fun read() {
        val c = Calendar.getInstance()
        today = c.clone() as Calendar
        c.set(Calendar.HOUR_OF_DAY, 0); c.set(Calendar.MINUTE, 0); c.set(Calendar.SECOND, 0); c.set(Calendar.MILLISECOND, 0)
        from = c.timeInMillis
        c.add(Calendar.DAY_OF_MONTH, 1); until = c.timeInMillis
        contentDescription = Lang.longDate().format(today.time)
        label.discardDisplayList()
        invalidate()
    }

    private val changes = object : BroadcastReceiver() { override fun onReceive(c: Context, i: Intent) = read() }
    private var listening = false
    override fun onVisibilityAggregated(isVisible: Boolean) {
        super.onVisibilityAggregated(isVisible)
        if (isVisible == listening) return
        listening = isVisible
        val app = context.applicationContext
        try {
            if (isVisible) {
                app.registerReceiver(changes, IntentFilter(Intent.ACTION_DATE_CHANGED).apply { addAction(Intent.ACTION_TIME_CHANGED); addAction(Intent.ACTION_TIMEZONE_CHANGED); addAction(Intent.ACTION_LOCALE_CHANGED) }, Context.RECEIVER_EXPORTED)
                read(); midnight()
            } else { app.unregisterReceiver(changes); removeCallbacks(turn) }
        } catch (_: Throwable) { }
    }
    // El aviso del sistema puede retrasarse; con el escritorio a la vista a medianoche, cambia a su hora.
    private val turn = Runnable { read(); midnight() }
    private fun midnight() { removeCallbacks(turn); postDelayed(turn, (until - System.currentTimeMillis()).coerceAtLeast(0L) + 50L) }

    override fun step(dt: Float) = false

    private var wroteW = 0; private var wroteH = 0; private var wroteWhite = false

    override fun paint(c: Canvas, soft: Shader) {
        val w = width.toFloat(); val h = height.toFloat()
        if (System.currentTimeMillis().let { it >= until || it < from }) read()
        if (!c.isHardwareAccelerated) { write(c, w, h); return }
        if (wroteW != width || wroteH != height || wroteWhite != whiteText || !label.hasDisplayList()) {
            wroteW = width; wroteH = height; wroteWhite = whiteText
            label.setPosition(0, 0, width, height); label.setUseCompositingLayer(true, null)
            val r = label.beginRecording(); try { write(r, w, h) } finally { label.endRecording() }
        }
        label.translationX = atX.roundToInt() - atX; label.translationY = atY.roundToInt() - atY
        c.drawRenderNode(label)
    }

    private fun name(pattern: String): String = SimpleDateFormat(pattern, Locale.getDefault()).format(today.time).replaceFirstChar { it.titlecase(Locale.getDefault()) }

    private fun write(c: Canvas, w: Float, h: Float) {
        val ink = if (whiteText) Color.WHITE else 0xDE141A2E.toInt()
        for (p in arrayOf(big, title, num, bold)) {
            p.color = ink; p.textAlign = Paint.Align.LEFT
            if (whiteText) p.setShadowLayer(6f * d, 0f, d, 0x59000000) else p.clearShadowLayer()
        }
        val wide = w > h * 1.35f
        val k = if (wide) min(h / (150f * d), w / (318f * d)) else min(w, h) / (150f * d)
        val u = d * k
        val left = 20f * u
        val room = if (wide) w * 0.40f - left else w - 2f * left
        title.textSize = 15f * u
        val month = if (wide) "" else name("LLL").trimEnd('.')
        num.textSize = 14f * u
        fit(title, name("EEEE"), room - (if (month.isEmpty()) 0f else num.measureText(month) + 8f * u)) { c.drawText(it, left, 33f * u, title) }
        if (month.isNotEmpty()) { num.textAlign = Paint.Align.RIGHT; num.alpha = ALPHA; c.drawText(month, w - left, 33f * u, num) }
        big.textSize = (if (wide) 66f else 58f) * u
        val day = today.get(Calendar.DAY_OF_MONTH).toString()
        if (wide) {
            c.drawText(day, left - 3f * u, h / 2f + 28f * u, big)
            num.textSize = 13.5f * u; num.alpha = ALPHA; num.textAlign = Paint.Align.LEFT
            fit(num, name("LLLL"), room) { c.drawText(it, left, h - 20f * u, num) }
            grid(c, w * 0.42f, 18f * u, w - 16f * u, h - 14f * u, u)
        } else {
            c.drawText(day, left - 3f * u, h / 2f + 22f * u, big)
            week(c, 14f * u, w - 14f * u, h - 25f * u, u)
        }
    }

    /** Escribe [s] en [p] y, si no cabe en [room], con la letra algo menor. */
    private inline fun fit(p: Paint, s: String, room: Float, draw: (String) -> Unit) {
        val was = p.textSize; val need = p.measureText(s)
        if (need > room && need > 0f) p.textSize = was * (room / need)
        draw(s); p.textSize = was
    }

    /** El de hoy, sobre un círculo azul-morado. */
    private fun dayAt(c: Canvas, n: Int, x: Float, y: Float, size: Float, now: Boolean, faint: Boolean) {
        val p = if (now) bold else num
        p.textSize = size; p.textAlign = Paint.Align.CENTER
        if (now) {
            val r = size * 0.92f
            mark.shader = LinearGradient(x - r, y - r, x + r, y + r, 0xFF4F8BFF.toInt(), 0xFF6B45F5.toInt(), Shader.TileMode.CLAMP)
            c.drawCircle(x, y, r, mark)
            p.color = Color.WHITE; p.clearShadowLayer()
        } else p.alpha = if (faint) FAINT else ALPHA
        c.drawText(n.toString(), x, y - (p.ascent() + p.descent()) / 2f, p)
    }

    /** La semana de hoy. */
    private fun week(c: Canvas, l: Float, r: Float, y: Float, u: Float) {
        val cal = today.clone() as Calendar
        cal.add(Calendar.DAY_OF_MONTH, -((cal.get(Calendar.DAY_OF_WEEK) - cal.firstDayOfWeek + 7) % 7))
        val step = (r - l) / 7f
        for (i in 0 until 7) {
            val now = cal.get(Calendar.DAY_OF_YEAR) == today.get(Calendar.DAY_OF_YEAR)
            dayAt(c, cal.get(Calendar.DAY_OF_MONTH), l + step * (i + 0.5f), y, 10.5f * u, now, rest(cal.get(Calendar.DAY_OF_WEEK)))
            cal.add(Calendar.DAY_OF_MONTH, 1)
        }
    }
    private fun rest(weekday: Int) = weekday == Calendar.SATURDAY || weekday == Calendar.SUNDAY

    private fun grid(c: Canvas, l: Float, t: Float, r: Float, b: Float, u: Float) {
        val cal = today.clone() as Calendar
        cal.set(Calendar.DAY_OF_MONTH, 1)
        val start = cal.firstDayOfWeek
        val skip = (cal.get(Calendar.DAY_OF_WEEK) - start + 7) % 7
        val days = cal.getActualMaximum(Calendar.DAY_OF_MONTH)
        val rows = (skip + days + 6) / 7
        val step = (r - l) / 7f; val line = min((b - t) / (rows + 1), 21f * u)
        val top = t + ((b - t) - line * (rows + 1)) / 2f
        // Las iniciales de cada idioma: en español el miércoles es X.
        val names = DateFormatSymbols.getInstance(Locale.getDefault()).shortWeekdays
        num.textAlign = Paint.Align.CENTER; num.textSize = 10f * u; num.alpha = FAINT
        for (i in 0 until 7) {
            val wd = (start - 1 + i) % 7 + 1
            val s = if (Lang.es && wd == Calendar.WEDNESDAY) "X" else names[wd].take(1).uppercase(Locale.getDefault())
            c.drawText(s, l + step * (i + 0.5f), top + line / 2f - (num.ascent() + num.descent()) / 2f, num)
        }
        val size = min(11.5f * u, line * 0.62f)
        for (n in 1..days) {
            val at = skip + n - 1
            dayAt(c, n, l + step * (at % 7 + 0.5f), top + line * (at / 7 + 1.5f), size, n == today.get(Calendar.DAY_OF_MONTH), rest((start - 1 + at) % 7 + 1))
        }
    }

    private companion object { const val ALPHA = 225; const val FAINT = 150 }
}
