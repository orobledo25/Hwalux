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
import android.database.ContentObserver
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.RenderNode
import android.graphics.Shader
import android.graphics.Typeface
import android.os.Handler
import android.os.Looper
import android.provider.AlarmClock
import android.text.TextPaint
import android.text.TextUtils
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.widget.RemoteViews
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * «Tu día»: una tarjeta de cristal que cambia con el momento. Por la mañana y por la tarde, el tiempo y lo que sigue; por la noche, la
 * alarma y la batería. El sol recorre su arco con la hora de verdad del sitio, y se arrastra para asomarse a lo que viene. En 4 × 2, lo
 * primero; en 4 × 4, la lista.
 */
class DayWidget : AppWidgetProvider() {
    override fun onUpdate(ctx: Context, awm: AppWidgetManager, ids: IntArray) {
        // Para otros launchers: el día, que lo pone el propio sistema.
        val v = RemoteViews(ctx.packageName, ctx.resources.getIdentifier("calendar_widget", "layout", "com.hwalux.launcher"))
        val open = Agenda.app(ctx)
        if (open != null) v.setOnClickPendingIntent(ctx.resources.getIdentifier("c_root", "id", "com.hwalux.launcher"),
            PendingIntent.getActivity(ctx, 5, open, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE))
        awm.updateAppWidget(ids, v)
    }
}

/** «Tu día» en Hwalux. Cambia una vez por minuto y solo mientras se ve; entre medias es una imagen quieta sobre el cristal. */
class DayView(ctx: Context) : LiveView(ctx) {
    private fun text(weight: Int) = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Typeface.create(Typeface.DEFAULT, weight, false) }
    private val big = text(500); private val soft5 = text(500); private val value = text(600); private val bold = text(700)
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG or Paint.DITHER_FLAG)
    private val back = Paint(Paint.DITHER_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
    private val path = Path(); private val box = RectF()
    private val page = RenderNode("hg-day")

    // ---------------- Datos ----------------

    private var agenda: Agenda.Data? = null
    private var sky: Weather.Outlook? = null
    private var power = Battery.Now(0, false, false, 0, -1L, 0f, 0f, "")
    private var alarm = 0L
    private var skyAt = -1L; private var readAt = 0L
    /** Cuándo sale y se pone el sol hoy, y de qué día es la cuenta. */
    private var rise = 0L; private var set = 0L; private var sunDay = Long.MIN_VALUE
    /** Para el selector y la bienvenida: una hora fija y datos inventados. */
    private var fixed = 0L
    private val clock: Long get() = if (fixed != 0L) fixed else System.currentTimeMillis()

    private class Row(val icon: Int, val title: String, val side: String, val note: String, val act: () -> Unit)
    private class Spot(val box: RectF, val act: () -> Unit)
    private val spots = ArrayList<Spot>()
    private var tx = 0f; private var ty = 0f

    init {
        setOnClickListener { try { (spots.firstOrNull { it.box.contains(tx, ty) }?.act ?: ::openTop)() } catch (_: Throwable) { } }
    }
    @android.annotation.SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        tx = e.x; ty = e.y
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                if (hypot(tx - px(place), ty - py(place)) < 32f * unit) {
                    holding = true; downX = tx; downY = ty; downAt = e.eventTime; shift = place - turnAt(tx, ty); speed = 0f; mark = -1
                    performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                }
            }
            MotionEvent.ACTION_MOVE -> if (holding && (shown >= 0f || hypot(tx - downX, ty - downY) > 4f * d)) { drag(); wake() }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> if (holding) {
                holding = false
                if (e.actionMasked == MotionEvent.ACTION_UP && shown < 0f && e.eventTime - downAt < 300L) performClick() else wake()
                return true
            }
        }
        return if (holding) true else super.onTouchEvent(e)
    }

    // ---------------- El sol, con el dedo ----------------

    /** Dónde se ve el sol mientras se arrastra o vuelve; negativo, en su sitio. */
    private var shown = -1f; private var speed = 0f
    private var shift = 0f; private var downX = 0f; private var downY = 0f; private var downAt = 0L; private var mark = -1
    private val real: Float get() = along().at
    private val place: Float get() = if (shown >= 0f) shown else real
    /** La hora a la que se asoma, de cinco en cinco minutos, o 0: lo de ahora. Hacia atrás no hay nada que ver. */
    private val peek: Long get() {
        val a = along(); if (shown < 0f || shown <= a.at + 0.008f) return 0L
        return (a.from + ((a.to - a.from) * shown).toLong()) / 300_000L * 300_000L
    }
    private fun drag() {
        val a = along(); val t = (turnAt(tx, ty) + shift).coerceIn(0f, 1f)
        // Lo que ya pasó cede un poco y no va más allá.
        shown = if (t < a.at) max(a.at - (a.at - t) * 0.12f, 0f) else t
        val p = peek
        if (p != 0L) {
            val m = (p / HOUR).toInt() * 64 + agenda?.next.orEmpty().count { !it.allDay && it.begin <= p }.coerceAtMost(63)
            if (mark >= 0 && m != mark) performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            mark = m
        }
        wroteW = 0
    }

    // El arco: un trozo de elipse, redondo de verdad.
    private var unit = 1f; private var midX = 0f; private var wideX = 1f; private var baseY = 0f; private var riseY = 1f
    private fun px(t: Float) = midX - wideX * cos((PI * (EDGE + (1 - 2 * EDGE) * t)).toFloat()) / cos((PI * EDGE).toFloat())
    private fun py(t: Float): Float { val s = sin((PI * EDGE).toFloat()); return baseY - riseY * (sin((PI * (EDGE + (1 - 2 * EDGE) * t)).toFloat()) - s) / (1f - s) }
    /** Qué momento del arco queda en la dirección del dedo. */
    private fun turnAt(x: Float, y: Float): Float {
        val a = atan2(max((baseY - y) / riseY, 0f) + 0.12f, (midX - x) / wideX) / PI.toFloat()
        return ((a - EDGE) / (1f - 2f * EDGE)).toFloat().coerceIn(0f, 1f)
    }

    private fun openTop() {
        if (evening && alarm > 0L) context.startActivity(Intent(AlarmClock.ACTION_SHOW_ALARMS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        else context.startActivity(WeatherWidget.open(context, sky != null))
    }

    private fun redraw() { wroteW = 0; told = -1L; invalidate() }

    private var listening = false
    private val changes = object : BroadcastReceiver() { override fun onReceive(c: Context, i: Intent) { sunDay = Long.MIN_VALUE; look(true) } }
    private val reread = Runnable { if (listening) fetch() }
    private val edited = object : ContentObserver(Handler(Looper.getMainLooper())) {
        // Al sincronizar avisa muchas veces seguidas: se lee una.
        override fun onChange(self: Boolean) { removeCallbacks(reread); postDelayed(reread, 600L) }
    }
    private var watched = false
    private val minute = Runnable { look(false) }

    override fun onVisibilityAggregated(isVisible: Boolean) {
        super.onVisibilityAggregated(isVisible)
        if (isVisible == listening) return
        listening = isVisible
        val app = context.applicationContext
        try {
            if (isVisible) {
                Ears.on(app, changes, IntentFilter(Intent.ACTION_DATE_CHANGED).apply {
                    for (a in arrayOf(Intent.ACTION_TIME_CHANGED, Intent.ACTION_TIMEZONE_CHANGED, Intent.ACTION_LOCALE_CHANGED, Intent.ACTION_POWER_CONNECTED, Intent.ACTION_POWER_DISCONNECTED, AlarmManager.ACTION_NEXT_ALARM_CLOCK_CHANGED)) addAction(a)
                })
                watch(); look(false)
            } else {
                Ears.off(app, changes); removeCallbacks(minute); removeCallbacks(reread)
                if (watched) { watched = false; Ears.run { app.contentResolver.unregisterContentObserver(edited) } }
            }
        } catch (_: Throwable) { }
    }
    private fun watch() {
        if (watched || !Agenda.allowed(context)) return
        watched = true; val app = context.applicationContext; Ears.run { app.contentResolver.registerContentObserver(Agenda.uri, true, edited) }
    }
    /** Al volver de dar el permiso del calendario. */
    override fun onWindowFocusChanged(has: Boolean) { super.onWindowFocusChanged(has); if (has && listening && agenda?.allowed == false && Agenda.allowed(context)) { watch(); fetch() } }
    override fun onConfigurationChanged(c: Configuration) { super.onConfigurationChanged(c); redraw() }

    /** Lo de este minuto. Lo que cuesta leer (calendario y pronóstico) solo si ha cambiado o ha pasado un rato. */
    private fun look(all: Boolean) {
        if (fixed != 0L) return
        val now = System.currentTimeMillis()
        try { power = Battery.read(context) } catch (_: Throwable) { }
        alarm = try { context.getSystemService(AlarmManager::class.java).nextAlarmClock?.triggerTime?.takeIf { it - now in 0L until DAY } ?: 0L } catch (_: Throwable) { 0L }
        if (all || agenda == null || now - readAt !in 0L until 15 * 60_000L || Weather.updatedAt(context) != skyAt) fetch()
        redraw()
        removeCallbacks(minute)
        if (listening) postDelayed(minute, 60_000L - now % 60_000L + 40L)
    }
    private var asked = 0
    private fun fetch() {
        val app = context.applicationContext; val id = ++asked; val today = LocalDate.now()
        readAt = System.currentTimeMillis(); skyAt = Weather.updatedAt(app)
        Agenda.load(app, today, today) { d ->
            val o = try { if (Weather.enabled(app)) Weather.outlook(app) else null } catch (_: Throwable) { null }
            val s = sunOf(app, today)
            post { if (id == asked) { agenda = d; sky = o; rise = s.first; set = s.second; sunDay = today.toEpochDay(); redraw() } }
        }
    }

    /** Sin saber dónde está, un día corriente: de siete a siete. */
    private fun sunOf(ctx: Context, day: LocalDate): Pair<Long, Long> {
        val z = ZoneId.systemDefault(); val from = day.atStartOfDay(z).toInstant().toEpochMilli()
        val plain = Pair(from + 7 * HOUR, from + 19 * HOUR)
        var up = 0L; var down = 0L; var was = Weather.sunAt(ctx, from)
        if (was.isNaN()) return plain
        for (i in 1..288) {
            val t = from + i * 300_000L; val a = Weather.sunAt(ctx, t)
            if (was < LOW && a >= LOW && up == 0L) up = t
            if (was >= LOW && a < LOW) down = t
            was = a
        }
        return if (up in 1 until down) Pair(up, down) else plain
    }

    private val hour: Int get() = Instant.ofEpochMilli(clock).atZone(ZoneId.systemDefault()).hour
    /** De noche importa mañana: la alarma, la carga y lo primero que hay. */
    private val evening: Boolean get() = hour >= 20 || hour < 4

    /** Dónde va el sol en su arco (o la luna en el suyo), de 0 a 1. */
    private class Arc(val sun: Boolean, val from: Long, val to: Long, val at: Float)
    private fun along(): Arc {
        val now = clock
        if (set <= rise) return Arc(!evening, now - 6 * HOUR, now + 6 * HOUR, 0.5f)
        val (a, b) = if (now in rise until set) Pair(rise, set) else if (now >= set) Pair(set, rise + DAY) else Pair(set - DAY, rise)
        return Arc(now in rise until set, a, b, ((now - a).toFloat() / (b - a)).coerceIn(0f, 1f))
    }

    private fun at(ms: Long): String = android.text.format.DateFormat.getTimeFormat(context).format(Date(ms))
    private fun span(ms: Long): String { val m = ((ms + 59_999L) / 60_000L).toInt(); return if (m >= 60) (if (m % 60 == 0) "${m / 60} h" else "${m / 60} h ${m % 60} min") else "$m min" }

    /** Lo grande y lo que va debajo. */
    private fun head(p: Long): Pair<String, String> {
        val now = clock; val o = sky
        if (p != 0L) return skyAt(p)?.let { Pair(Weather.degrees(it.tempC), "${at(p)} · ${Weather.describe(it.symbol)}") } ?: Pair(at(p), L("A esa hora", "At that time"))
        if (evening && alarm > now) return Pair(at(alarm), L("Alarma, en ${span(alarm - now)}", "Alarm in ${span(alarm - now)}"))
        // Sin pronóstico todavía: un saludo, y la fecha entera debajo.
        if (o == null) return Pair(if (evening) L("Buenas noches", "Good night") else if (hour < 12) L("Buenos días", "Good morning") else L("Buenas tardes", "Good afternoon"),
            java.text.SimpleDateFormat(android.text.format.DateFormat.getBestDateTimePattern(Locale.getDefault(), "EEEEdMMMM"), Locale.getDefault()).format(Date(now)).replaceFirstChar { it.titlecase(Locale.getDefault()) })
        val what = Weather.describe(o.now.symbol)
        // Por la mañana importa a cuánto llegará; por la tarde, a cuánto bajará.
        val more = if (hour in 4 until 13) o.hi?.let { L("máx. ", "high ") + Weather.degrees(it) } else o.lo?.let { L("mín. ", "low ") + Weather.degrees(it) }
        return Pair(Weather.degrees(o.now.tempC), if (more == null) what else "$what · $more")
    }

    private fun wet(s: String) = "rain" in s || "sleet" in s || "snow" in s || "thunder" in s || "showers" in s

    private fun skyAt(p: Long) = sky?.ahead?.minByOrNull { abs(it.at - p) }?.takeIf { abs(it.at - p) <= HOUR }

    /** Lo que hay a la hora [p]: en qué se estará, o lo primero que viene después. */
    private fun rowsAt(p: Long): List<Row> {
        val a = agenda; val out = ArrayList<Row>(); val none = {}
        if (a?.allowed == true) {
            val z = ZoneId.systemDefault(); val day = Instant.ofEpochMilli(p).atZone(z).toLocalDate().toEpochDay()
            for (e in a.next.filter { !it.allDay && it.end > p && it.from <= day }.take(2)) out.add(Row(CAL, e.title.replace('\n', ' '), at(e.begin),
                if (e.begin <= p) L("Hasta las ${at(e.end)}", "Until ${at(e.end)}") else L("Después, a las ${at(e.begin)}", "Later, at ${at(e.begin)}"), none))
            if (out.isEmpty()) out.add(Row(CAL, L("Libre", "Free"), "", L("Desde las ${at(p)}, nada más", "Nothing after ${at(p)}"), none))
        }
        // Arriba ya se lee el cielo de esa hora: aquí, si hará falta paraguas.
        skyAt(p)?.let { now ->
            val next = if (wet(now.symbol)) null else sky?.ahead?.firstOrNull { it.at > p && it.at - p < 8 * HOUR && wet(it.symbol) }
            out.add(if (wet(now.symbol)) Row(RAIN, Weather.describe(now.symbol), at(p), "", none)
            else if (next != null) Row(RAIN, Weather.describe(next.symbol) + L(" más tarde", " later"), at(next.at), "", none)
            else Row(RAIN, L("Sin lluvia a esa hora", "No rain at that time"), "", "", none))
        }
        return if (out.isEmpty()) rows() else out
    }

    private fun rows(): List<Row> {
        val now = clock; val z = ZoneId.systemDefault(); val today = Instant.ofEpochMilli(now).atZone(z).toLocalDate()
        // Pasada la medianoche, «mañana» es el día que empieza al levantarse.
        val next = if (hour < 4) today else today.plusDays(1)
        val out = ArrayList<Row>(); val a = agenda
        val ev = a?.next.orEmpty().filter { it.end > now }
        val battery = Row(BAT, if (power.charging || power.full) power.text.ifEmpty { L("Cargando", "Charging") } else if (power.left > 0L) L("Batería, para unas ${Battery.about(power.left)}", "Battery, about ${Battery.about(power.left)} left") else L("Batería", "Battery"),
            "${power.level} %", when { power.charging || power.full -> L("Al ${power.level} %", "At ${power.level}%"); evening && power.level <= 45 -> L("Al ${power.level} % · cárgala antes de dormir", "At ${power.level}% · charge it before bed"); else -> L("Al ${power.level} %", "At ${power.level}%") }) { context.startActivity(Battery.settings()) }
        fun event(e: Agenda.Event, pre: String) = Row(CAL, pre + e.title.replace('\n', ' '), if (e.allDay) L("Todo el día", "All day") else at(e.begin),
            when { e.allDay -> L("Todo el día", "All day"); e.begin <= now -> L("Ahora · hasta las ${at(e.end)}", "Now · until ${at(e.end)}"); else -> L("En ${span(e.begin - now)} · ${at(e.begin)}", "In ${span(e.begin - now)} · ${at(e.begin)}") }) { Agenda.openEvent(context, e) }
        val low = power.level in 1..20 && !power.charging
        if (low || evening && !power.full) out.add(battery)
        val until = (if (evening) next else today).toEpochDay()
        // Lo de todo el día no tiene hora: va detrás de lo que sí la tiene.
        val list = ev.filter { it.from <= until }.sortedBy { it.allDay }
        for (e in list.take(2)) out.add(event(e, if (evening && e.from == next.toEpochDay() && next != today) L("Mañana: ", "Tomorrow: ") else ""))
        if (a != null && !a.allowed) out.add(Row(CAL, L("Mostrar tus eventos", "Show your events"), "", L("Toca para dar permiso al calendario", "Tap to allow calendar access")) { HomeActivity.current?.askCalendar() })
        else if (a != null && list.isEmpty()) out.add(Row(CAL, if (evening) L("Mañana, sin eventos", "Nothing tomorrow") else L("Nada más por hoy", "Nothing else today"), "", ev.firstOrNull()?.let { L("Después: ", "Next: ") + it.title.replace('\n', ' ') } ?: L("Toca para añadir algo", "Tap to add something")) { Agenda.add(context) })
        sky?.let { o ->
            val open = { context.startActivity(WeatherWidget.open(context, true)) }
            if (evening) {
                val h = o.ahead.filter { Instant.ofEpochMilli(it.at).atZone(z).let { t -> t.toLocalDate() == next && t.hour in 5..22 } }
                if (h.size >= 8) {
                    val noon = h.minByOrNull { kotlin.math.abs(Instant.ofEpochMilli(it.at).atZone(z).hour - 13) }!!
                    val s = h.firstOrNull { wet(it.symbol) } ?: noon
                    out.add(Row(RAIN, L("Mañana, ", "Tomorrow, ") + Weather.describe(s.symbol).replaceFirstChar { it.lowercase() }, "${Weather.degrees(h.minOf { it.tempC })} / ${Weather.degrees(h.maxOf { it.tempC })}", "") { open() })
                }
            } else {
                val end = today.plusDays(1).atStartOfDay(z).toInstant().toEpochMilli()
                val r = if (wet(o.now.symbol)) null else o.ahead.firstOrNull { it.at in now until end && wet(it.symbol) }
                out.add(if (wet(o.now.symbol)) Row(RAIN, Weather.describe(o.now.symbol), L("Ahora", "Now"), "") { open() }
                else if (r != null) Row(RAIN, Weather.describe(r.symbol) + L(" más tarde", " later"), at(r.at), "") { open() }
                else Row(RAIN, L("Sin lluvia hoy", "No rain today"), "", "") { open() })
            }
        }
        if (out.size < 3 && out.none { it.icon == BAT } && power.level > 0) out.add(battery)
        return out.take(3)
    }

    /** Datos de muestra: [h] y [m], la hora que enseña. */
    internal fun sample(h: Int = 7, m: Int = 40) {
        val z = ZoneId.systemDefault(); val t = LocalDate.now()
        fun ms(hh: Int, mm: Int, plus: Long = 0L) = t.plusDays(plus).atTime(hh, mm).atZone(z).toInstant().toEpochMilli()
        fun ev(s: String, a: Long, day: Long = 0L) = Agenda.Event(-1L, s, a, a + HOUR, false, 0xFF4F8BFF.toInt(), t.toEpochDay() + day, t.toEpochDay() + day)
        fixed = ms(h, m); rise = ms(6, 30); set = ms(19, 10); alarm = if (h >= 12) ms(6, 30, 1) else 0L
        val night = h >= 20
        power = Battery.Now(if (night) 34 else 82, false, false, 27, 6 * HOUR, 5.5f, 0f, "")
        agenda = Agenda.Data(true, emptyMap(), listOf(ev(L("Desayuno con Ana", "Breakfast with Ana"), ms(8, 30)), ev(L("Entrega del proyecto", "Project due"), ms(11, 0)), ev(L("Dentista", "Dentist"), ms(16, 30)),
            ev(L("Cena en familia", "Family dinner"), ms(20, 0)), ev(L("Reunión de equipo", "Team meeting"), ms(9, 0, 1), 1L)), 27, 15, "clearsky_day")
        val ahead = (1..36).map { val a = fixed + it * HOUR; Weather.Hour(a, 14 + (12 * sin(Math.PI * Instant.ofEpochMilli(a).atZone(z).hour / 24)).toInt(), if (h in 12..19 && it == 4) "rain" else "clearsky_day") }
        sky = Weather.Outlook(Weather.Now(if (h < 12) 18 else 26, if (h in 12..19) "partlycloudy_day" else "clearsky_day"), 27, 15, ahead.take(6), ahead)
        redraw()
    }

    override fun step(dt: Float): Boolean {
        if (shown < 0f) return false
        if (holding) return true
        // Suelto, vuelve al ahora con un rebote corto.
        val x = shown - real
        speed += (-150f * x - 13f * speed) * dt; shown = (shown + speed * dt).coerceIn(0f, 1f); wroteW = 0
        if (abs(shown - real) < 0.0012f && abs(speed) < 0.01f) { shown = -1f; speed = 0f; return false }
        return true
    }

    // ---------------- Dibujo ----------------

    private var wroteW = 0; private var wroteH = 0; private var wroteCorner = 0f

    /** El cristal deja ver el fondo desenfocado: se repite con el escritorio, y nada más. */
    override val rides: Boolean get() = true

    override fun paint(c: Canvas, soft: Shader) {
        val w = width.toFloat(); val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        back.shader = soft
        c.save(); c.translate(-atX, -atY); c.drawRect(atX - 1f, atY - 1f, atX + w + 1f, atY + h + 1f, back); c.restore()
        if (!c.isHardwareAccelerated) { write(c, w, h); return }
        if (wroteW != width || wroteH != height || wroteCorner != corner || !page.hasDisplayList()) {
            wroteW = width; wroteH = height; wroteCorner = corner
            page.setPosition(0, 0, width, height); page.setUseCompositingLayer(true, null)
            val r = page.beginRecording(); try { write(r, w, h) } finally { page.endRecording() }
        }
        page.translationX = atX.roundToInt() - atX; page.translationY = atY.roundToInt() - atY
        c.drawRenderNode(page)
    }

    /** De qué hora son los textos: arrastrando, solo se rehacen al cambiar. */
    private var told = -1L; private var tops = Pair("", ""); private var list = emptyList<Row>()
    private var ink = 0
    private fun ramp(a: Float, b: Float, x: Float): Float { val t = ((x - a) / (b - a)).coerceIn(0f, 1f); return t * t * (3f - 2f * t) }
    private fun fade(color: Int, k: Float) = Color.argb((Color.alpha(color) * k).toInt().coerceIn(0, 255), Color.red(color), Color.green(color), Color.blue(color))
    private fun put(c: Canvas, p: TextPaint, s: String, x: Float, y: Float, size: Float, color: Int, room: Float = 0f, align: Paint.Align = Paint.Align.LEFT) {
        p.textSize = size; p.color = color; p.textAlign = align
        c.drawText(if (room > 0f) TextUtils.ellipsize(s, p, room, TextUtils.TruncateAt.END).toString() else s, x, y, p)
    }

    private fun write(c: Canvas, w: Float, h: Float) {
        spots.clear()
        val night = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
        val tall = h > w * 0.72f
        val u = if (tall) min(w / 360f, h / 344f) else min(w / 360f, h / 168f)
        val arc = along(); val sun = arc.sun; val k = place; val p = peek
        if (p != told) { told = p; tops = head(p); list = if (p != 0L) rowsAt(p) else rows() }
        ink = if (night) Color.WHITE else 0xFF1C2440.toInt()
        // Los colores del cielo: cálidos por la mañana, azules por la tarde, rosados al ponerse el sol y casi negros o lila de noche.
        val warm = 1f - ramp(0.2f, 0.5f, k); val dusk = ramp(0.8f, 1f, k)
        fun sky(blue: Int, dawn: Int, pink: Int) = WidgetTint.blend(WidgetTint.blend(blue, dawn, warm), pink, dusk)
        val a: Int; val b: Int
        if (!sun) { a = if (night) 0xFF10163A.toInt() else 0xFFCDD2F5.toInt(); b = if (night) 0xFF2B1F58.toInt() else 0xFFBFB6EA.toInt() }
        else if (night) { a = sky(0xFF1F3F8F.toInt(), 0xFF26356E.toInt(), 0xFF2C2F78.toInt()); b = sky(0xFF4A3A92.toInt(), 0xFF7A4A63.toInt(), 0xFF8A4468.toInt()) }
        else { a = sky(0xFFCFE2FF.toInt(), 0xFFDFE9FF.toInt(), 0xFFDAD4FF.toInt()); b = sky(0xFFDCD6FF.toInt(), 0xFFFFE6D2.toInt(), 0xFFFFD2CC.toInt()) }
        fill.shader = LinearGradient(0f, 0f, w, h, fade(a, 0.82f), fade(b, 0.82f), Shader.TileMode.CLAMP); c.drawRect(-1f, -1f, w + 1f, h + 1f, fill); fill.shader = null

        // Lo que la tarjeta tenga de más alta se reparte entre los textos, el arco y la lista.
        val spare = max(h - (if (tall) 344f else 168f) * u, 0f); val down = min(spare * 0.35f, 16f * u)
        val listTop = h - 12f * u - (if (tall) 164f * u + min(spare * 0.3f, 30f * u) else 52f * u + min(spare * 0.25f, 12f * u))
        // El arco: a lo ancho si hay sitio; si no, a la derecha de la temperatura.
        val x0 = (if (tall) 28f else 204f) * u; val x1 = w - 28f * u
        unit = u; midX = (x0 + x1) / 2f; wideX = (x1 - x0) / 2f
        val roof = if (tall) 90f * u + down else 26f * u; val floor = listTop - (if (tall) 20f else 14f) * u
        riseY = min(floor - roof, wideX * 0.94f).coerceAtLeast(20f * u); baseY = floor - (floor - roof - riseY).coerceAtLeast(0f) * 0.5f
        val sx = px(k); val sy = py(k)
        val glow = if (!sun) 0xFFAAB4FF.toInt() else sky(0xFFFFB14A.toInt(), 0xFFFFC46B.toInt(), 0xFFFF9068.toInt())
        halo(c, w, h, sx, sy, (if (tall) 170f else 150f) * u, glow, if (night) 0.35f else 0.52f)
        if (!sun && night) for (i in 1..17) {
            fill.color = fade(ink, 0.25f + 0.12f * (i % 4))
            c.drawCircle((37 * i * i + 61 * i) % 340 / 360f * w + 10f * u, ((29 * i * i + 17 * i) % 110 + 8f) * u, (0.7f + 0.25f * (i % 3)) * u, fill)
        }
        path.reset(); for (i in 0..40) { val t = i / 40f; if (i == 0) path.moveTo(px(t), py(t)) else path.lineTo(px(t), py(t)) }
        line.color = fade(ink, 0.30f); line.strokeWidth = 2f * u; line.pathEffect = DashPathEffect(floatArrayOf(0.1f, 7f * u), 0f); c.drawPath(path, line); line.pathEffect = null
        path.reset(); for (i in 0..40) { val t = k * i / 40f; if (i == 0) path.moveTo(px(t), py(t)) else path.lineTo(px(t), py(t)) }
        line.color = fade(ink, 0.6f); line.strokeWidth = 2.4f * u; c.drawPath(path, line)
        // Las citas, puntos de luz a su hora: crecen cuando el sol les pasa cerca.
        val seen = max(clock, p)
        for (e in agenda?.next.orEmpty()) {
            if (e.allDay || e.begin <= arc.from || e.begin >= arc.to) continue
            val t = (e.begin - arc.from).toFloat() / (arc.to - arc.from); val x = px(t); val y = py(t)
            val near = (1f - abs(t - k) / 0.12f).coerceIn(0f, 1f); val on = if (e.end <= seen) 0.45f else 1f
            halo(c, w, h, x, y, (10f + 6f * near) * u, e.color, 0.55f * on)
            fill.color = fade(Color.WHITE, on); c.drawCircle(x, y, (4.1f + 1.4f * near) * u, fill)
            fill.color = fade(e.color, on); c.drawCircle(x, y, (2.8f + 1.2f * near) * u, fill)
        }
        halo(c, w, h, sx, sy, 46f * u, glow, if (sun) 0.75f else 0.5f)
        if (sun) { fill.color = WidgetTint.blend(Color.WHITE, glow, 0.35f); c.drawCircle(sx, sy, (if (holding) 13f else 11f) * u, fill) } else moon(c, sx, sy, (if (holding) 11f else 9f) * u)

        val (top, sub) = tops
        val room = (if (tall) w - 44f * u else x0 - 26f * u)
        big.letterSpacing = -0.02f; big.textSize = 46f * u
        val full = 46f * u + down * 0.35f; big.textSize = full
        val need = big.measureText(top); val size = if (need > room) full * room / need else full
        put(c, big, top, 22f * u, 50f * u + down, size, ink)
        soft5.textSize = 14.5f * u; val wide = soft5.measureText(sub)
        put(c, soft5, sub, 22f * u, 73f * u + down, if (wide > room) maxOf(14.5f * u * room / wide, 12f * u) else 14.5f * u, fade(ink, 0.84f), room)

        val rows = list
        if (p == 0L && !holding) contentDescription = L("Tu día. ", "Your day. ") + "$top, $sub. " + rows.joinToString(". ") { "${it.title} ${it.side}" }
        box.set(12f * u, listTop, w - 12f * u, h - 12f * u)
        fill.color = if (night) 0xA80C1238.toInt() else 0xB8FFFFFF.toInt(); c.drawRoundRect(box, 20f * u, 20f * u, fill)
        if (tall) {
            val each = box.height() / 3f
            for ((i, r) in rows.withIndex()) {
                val y = box.top + each * i; val my = y + each / 2f
                if (i > 0) { line.color = fade(ink, 0.12f); line.strokeWidth = d; c.drawLine(box.left + 14f * u, y, box.right - 14f * u, y, line) }
                icon(c, r.icon, box.left + 25f * u, my, u)
                val p = if (i == 0) bold else value
                p.textSize = 14.5f * u; val sideW = if (r.side.isEmpty()) 0f else p.measureText(r.side) + 10f * u
                if (sideW > 0f) put(c, p, r.side, box.right - 14f * u, my + 5.2f * u, 14.5f * u, fade(ink, if (i == 0) 1f else 0.78f), align = Paint.Align.RIGHT)
                put(c, if (i == 0) bold else soft5, r.title, box.left + 48f * u, my + 5.5f * u, 15.5f * u, ink, box.width() - 62f * u - sideW)
                spots.add(Spot(RectF(box.left, y, box.right, y + each), r.act))
            }
        } else rows.firstOrNull()?.let { r ->
            val my = box.centerY()
            icon(c, r.icon, box.left + 25f * u, my, u)
            val under = r.note.ifEmpty { r.side }
            put(c, bold, if (r.icon == BAT && !power.charging && !power.full) L("Batería", "Battery") else r.title, box.left + 48f * u, if (under.isEmpty()) my + 5.5f * u else my - 3f * u, 16f * u, ink, box.width() - 62f * u)
            if (under.isNotEmpty()) put(c, soft5, under, box.left + 48f * u, my + 15f * u, 13.5f * u, fade(ink, 0.8f), box.width() - 62f * u)
            spots.add(Spot(RectF(box), r.act))
        }
        // El canto coge la luz por arriba, como los demás cristales.
        line.strokeWidth = 1.2f * d; line.shader = LinearGradient(0f, 0f, 0f, h, if (night) 0x66FFFFFF else 0xCCFFFFFF.toInt(), if (night) 0x1FFFFFFF else 0x40FFFFFF, Shader.TileMode.CLAMP); line.color = Color.WHITE
        c.drawRoundRect(0.6f * d, 0.6f * d, w - 0.6f * d, h - 0.6f * d, corner, corner, line); line.shader = null
    }

    private fun halo(c: Canvas, w: Float, h: Float, x: Float, y: Float, r: Float, color: Int, k: Float) {
        fill.color = Color.WHITE
        fill.shader = RadialGradient(x, y, r, intArrayOf(fade(color, k), fade(color, k * 0.35f), fade(color, 0f)), floatArrayOf(0f, 0.45f, 1f), Shader.TileMode.CLAMP)
        c.drawRect(maxOf(x - r, 0f), maxOf(y - r, 0f), min(x + r, w), min(y + r, h), fill); fill.shader = null
    }

    private val cut = Path()
    private fun moon(c: Canvas, x: Float, y: Float, r: Float) {
        path.reset(); path.addCircle(x, y, r, Path.Direction.CW)
        cut.reset(); cut.addCircle(x + r * 0.55f, y - r * 0.5f, r * 0.82f, Path.Direction.CW)
        path.op(cut, Path.Op.DIFFERENCE); fill.color = 0xFFF4F5FF.toInt(); c.drawPath(path, fill)
    }

    /** Dibujos de trazo, en un cuadro de 22. */
    private fun icon(c: Canvas, what: Int, x: Float, y: Float, u: Float) {
        line.color = ink; line.strokeWidth = 1.6f * u
        when (what) {
            CAL -> {
                c.drawRoundRect(x - 7.5f * u, y - 6.8f * u, x + 7.5f * u, y + 7.4f * u, 2.6f * u, 2.6f * u, line)
                c.drawLine(x - 7.5f * u, y - 2.1f * u, x + 7.5f * u, y - 2.1f * u, line)
                for (s in intArrayOf(-1, 1)) c.drawLine(x + s * 3.3f * u, y - 8.6f * u, x + s * 3.3f * u, y - 5.4f * u, line)
            }
            BAT -> {
                c.drawRoundRect(x - 8.6f * u, y - 4.6f * u, x + 6.6f * u, y + 4.6f * u, 2.9f * u, 2.9f * u, line)
                c.drawLine(x + 9.2f * u, y - 1.4f * u, x + 9.2f * u, y + 1.4f * u, line)
                fill.color = ink; c.drawRoundRect(x - 6.2f * u, y - 2.2f * u, x - 6.2f * u + 10.4f * u * (power.level / 100f).coerceIn(0.12f, 1f), y + 2.2f * u, 1.2f * u, 1.2f * u, fill)
            }
            else -> {
                path.reset(); path.moveTo(x, y - 8f * u); path.cubicTo(x + 2.8f * u, y - 4.2f * u, x + 5.2f * u, y - 1.4f * u, x + 5.2f * u, y + 1.8f * u)
                path.arcTo(x - 5.2f * u, y - 3.4f * u, x + 5.2f * u, y + 7f * u, 0f, 180f, false)
                path.cubicTo(x - 5.2f * u, y - 1.4f * u, x - 2.8f * u, y - 4.2f * u, x, y - 8f * u); path.close(); c.drawPath(path, line)
            }
        }
    }

    private companion object {
        const val CAL = 0; const val BAT = 1; const val RAIN = 2
        const val HOUR = 3_600_000L; const val DAY = 24 * HOUR
        /** El sol se da por puesto cuando su borde toca el horizonte. */
        const val LOW = -0.83f
        /** Lo que le falta al arco por cada lado para ser media elipse. */
        const val EDGE = 0.07f
    }
}
