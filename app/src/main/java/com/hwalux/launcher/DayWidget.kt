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
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.graphics.Typeface
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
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
    /** El cielo con clima va en su propio nodo: así la brisa breve de 4 s no regraba texto ni citas. */
    private val skyNode = RenderNode("hg-day-sky")
    private val page = RenderNode("hg-day")
    private val skyShader by lazy { RuntimeShader(ATMOSPHERE) }
    private val skyPaint by lazy { Paint().apply { shader = skyShader } }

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

    private fun redraw() { wroteW = 0; skyNode.discardDisplayList(); told = -1L; invalidate() }

    // ---------------- Brisa breve del cielo ----------------

    /** Segundos que le quedan de movimiento al volver al escritorio, tiempo acumulado y cuándo se animó. */
    private var breezeLeft = 0f
    private var breezeAge = 0f
    private var skyTime = (System.nanoTime() / 1_000_000L % 200_000L) / 1000f
    private var greetedAt = 0L
    private var partlyOff = false
    /** Estado interpolado del clima (nubes, lluvia, nieve, niebla, gris, tormenta) para transiciones suaves al arrastrar el sol. */
    private val curSky = FloatArray(6)
    private var skySeeded = false
    private val startBreeze = Runnable {
        if (!hasSkyMotion()) return@Runnable
        if (breezeLeft <= 0f) breezeAge = 0f
        breezeLeft = MOVE_S; greetedAt = SystemClock.uptimeMillis(); invalidate()
    }
    private fun hasSkyMotion(): Boolean {
        val w = weatherParams(activeSymbol())
        return w[0] > 0.01f || w[1] > 0.01f || w[2] > 0.01f || w[3] > 0.01f || curSky[0] > 0.01f || curSky[1] > 0.01f || curSky[2] > 0.01f || curSky[3] > 0.01f
    }
    private fun greet(now: Boolean) {
        if (fixed != 0L || !hasSkyMotion()) return
        if (!now && greetedAt != 0L && SystemClock.uptimeMillis() - greetedAt < AGAIN_MS) return
        removeCallbacks(startBreeze); postDelayed(startBreeze, 450L)
    }
    override fun onAttachedToWindow() { super.onAttachedToWindow(); greet(false) }
    override fun onDetachedFromWindow() { super.onDetachedFromWindow(); removeCallbacks(startBreeze); breezeLeft = 0f }
    override fun moved() {
        val edge = atX < -1f || atX + width > resources.displayMetrics.widthPixels + 1f
        if (partlyOff && !edge) greet(false)
        partlyOff = edge
    }
    override val ambient: Boolean get() = breezeLeft > 0f && hasSkyMotion()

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
                Ears.off(app, changes); removeCallbacks(minute); removeCallbacks(reread); removeCallbacks(startBreeze); breezeLeft = 0f
                if (watched) { watched = false; Ears.run { app.contentResolver.unregisterContentObserver(edited) } }
            }
        } catch (_: Throwable) { }
    }
    private fun watch() {
        if (watched || !Agenda.allowed(context)) return
        watched = true; val app = context.applicationContext; Ears.run { app.contentResolver.registerContentObserver(Agenda.uri, true, edited) }
    }
    /** Al volver de dar el permiso del calendario o al regresar al escritorio. */
    override fun onWindowFocusChanged(has: Boolean) {
        super.onWindowFocusChanged(has)
        if (has) {
            if (listening && agenda?.allowed == false && Agenda.allowed(context)) { watch(); fetch() }
            greet(false)
        } else removeCallbacks(startBreeze)
    }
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
            post {
                if (id == asked) {
                    val turned = o?.now?.symbol != sky?.now?.symbol
                    agenda = d; sky = o; rise = s.first; set = s.second; sunDay = today.toEpochDay(); redraw()
                    if (turned && isAttachedToWindow) greet(true)
                }
            }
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
        skySeeded = false
        redraw()
    }

    override fun step(dt: Float): Boolean {
        var need = false
        if (shown >= 0f) {
            if (holding) need = true
            else {
                // Suelto, vuelve al ahora con un rebote corto.
                val x = shown - real
                speed += (-150f * x - 13f * speed) * dt; shown = (shown + speed * dt).coerceIn(0f, 1f); wroteW = 0
                if (abs(shown - real) < 0.0012f && abs(speed) < 0.01f) { shown = -1f; speed = 0f } else need = true
            }
        }
        // Transición suave entre climas al arrastrar el sol a otras horas.
        val goal = weatherParams(activeSymbol())
        var blend = false
        if (!skySeeded) { goal.copyInto(curSky); skySeeded = true }
        else {
            val k = (1f - kotlin.math.exp(-dt * 8.5f)).coerceIn(0f, 1f)
            for (i in curSky.indices) {
                val diff = goal[i] - curSky[i]
                if (abs(diff) > 0.003f) { curSky[i] += diff * k; blend = true } else curSky[i] = goal[i]
            }
        }
        if (breezeLeft > 0f && hasSkyMotion()) {
            breezeLeft = (breezeLeft - dt).coerceAtLeast(0f); breezeAge += dt
            val enter = min(breezeAge / 0.55f, 1f)
            val exit = (breezeLeft / 1.8f).coerceIn(0f, 1f)
            skyTime += dt * enter * enter * (3f - 2f * enter) * exit * exit * (3f - 2f * exit)
            skyNode.discardDisplayList()
        } else if (breezeLeft > 0f) {
            breezeLeft = 0f
        }
        if (need || blend) skyNode.discardDisplayList()
        return need || blend
    }

    // ---------------- Dibujo ----------------

    private var wroteW = 0; private var wroteH = 0; private var wroteCorner = 0f

    /** El cristal deja ver el fondo desenfocado: se repite con el escritorio, y nada más. */
    override val rides: Boolean get() = true

    private fun activeSymbol(): String {
        val p = peek
        return (if (p != 0L) skyAt(p)?.symbol else null) ?: sky?.now?.symbol ?: "clearsky_day"
    }

    /** Convierte el símbolo de pronóstico en densidades sutiles de nubes, lluvia, nieve, niebla, velo gris y tormenta. */
    private fun weatherParams(symbol: String): FloatArray {
        val s = symbol.substringBefore('_')
        val force = when { s.startsWith("light") -> 0.45f; s.startsWith("heavy") -> 1f; else -> 0.72f }
        val storm = "thunder" in s; val sleet = "sleet" in s
        val rain = if ("rain" in s || sleet) force * (if (sleet) 0.6f else 1f) else 0f
        val snow = if ("snow" in s || sleet) force * (if (sleet) 0.6f else 1f) else 0f
        val showers = "showers" in s
        val clouds = when {
            storm || rain > 0f || snow > 0f -> if (showers) 0.68f else 0.88f
            s == "cloudy" -> 0.82f
            s == "partlycloudy" -> 0.52f
            s == "fair" -> 0.34f
            s == "fog" -> 0.48f
            else -> 0f
        }
        val grey = when {
            storm -> 0.90f
            rain > 0f || snow > 0f -> if (showers) 0.55f else 0.78f
            s == "cloudy" -> 0.62f
            s == "fog" -> 0.68f
            s == "partlycloudy" -> 0.16f
            else -> 0f
        }
        val fog = if (s == "fog") 1f else 0f
        return floatArrayOf(clouds, rain, snow, fog, grey, if (storm) 1f else 0f)
    }

    private fun skyColors(night: Boolean, sun: Boolean, k: Float): Pair<Int, Int> {
        val warm = 1f - ramp(0.2f, 0.5f, k); val dusk = ramp(0.8f, 1f, k)
        fun skyTone(blue: Int, dawn: Int, pink: Int) = WidgetTint.blend(WidgetTint.blend(blue, dawn, warm), pink, dusk)
        val a: Int; val b: Int
        if (!sun) { a = if (night) 0xFF10163A.toInt() else 0xFFCDD2F5.toInt(); b = if (night) 0xFF2B1F58.toInt() else 0xFFBFB6EA.toInt() }
        else if (night) { a = skyTone(0xFF1F3F8F.toInt(), 0xFF26356E.toInt(), 0xFF2C2F78.toInt()); b = skyTone(0xFF4A3A92.toInt(), 0xFF7A4A63.toInt(), 0xFF8A4468.toInt()) }
        else { a = skyTone(0xFFCFE2FF.toInt(), 0xFFDFE9FF.toInt(), 0xFFDAD4FF.toInt()); b = skyTone(0xFFDCD6FF.toInt(), 0xFFFFE6D2.toInt(), 0xFFFFD2CC.toInt()) }
        return Pair(a, b)
    }

    private fun setColor(name: String, c: Int) = skyShader.setFloatUniform(name, Color.red(c) / 255f, Color.green(c) / 255f, Color.blue(c) / 255f)

    /** Pasa la hora y el clima actual (o el de la hora a la que se arrastra el sol) al cielo translúcido. */
    private fun tuneSky(w: Float, h: Float, night: Boolean, tall: Boolean, u: Float, sun: Boolean, k: Float) {
        if (!skySeeded) { weatherParams(activeSymbol()).copyInto(curSky); skySeeded = true }
        val (baseA, baseB) = skyColors(night, sun, k)
        val clouds = curSky[0]; val rain = curSky[1]; val snow = curSky[2]; val fog = curSky[3]; val grey = curSky[4]; val storm = curSky[5]
        val overcastA = when {
            !sun -> if (night) 0xFF131932.toInt() else 0xFFBFC7DC.toInt()
            storm > 0.5f -> if (night) 0xFF1E2744.toInt() else 0xFFB8C4DB.toInt()
            rain > 0f -> if (night) 0xFF223452.toInt() else 0xFFC0CFE2.toInt()
            snow > 0f -> if (night) 0xFF2D415E.toInt() else 0xFFD4E0EE.toInt()
            else -> if (night) 0xFF293B5C.toInt() else 0xFFCCD7E8.toInt()
        }
        val overcastB = when {
            !sun -> if (night) 0xFF242B48.toInt() else 0xFFCDD4E4.toInt()
            storm > 0.5f -> if (night) 0xFF333D5E.toInt() else 0xFFC9D2E4.toInt()
            rain > 0f -> if (night) 0xFF364B6B.toInt() else 0xFFD0DCEB.toInt()
            snow > 0f -> if (night) 0xFF475E7B.toInt() else 0xFFE3ECF6.toInt()
            else -> if (night) 0xFF3F5275.toInt() else 0xFFDCE4F0.toInt()
        }
        // Solo un matiz atmosférico (máx. 46 %) para conservar siempre la calidez/hora y el aspecto cristal.
        val a = WidgetTint.blend(baseA, overcastA, grey * 0.46f)
        val b = WidgetTint.blend(baseB, overcastB, grey * 0.46f)
        val warm = 1f - ramp(0.2f, 0.5f, k); val dusk = ramp(0.8f, 1f, k)
        val lit = when {
            !sun -> if (night) 0xFF6B7AB0.toInt() else 0xFFF2F4FF.toInt()
            night -> WidgetTint.blend(WidgetTint.blend(0xFFDCEBFF.toInt(), 0xFFFFDFC6.toInt(), warm * 0.7f), 0xFFFFC9C0.toInt(), dusk * 0.75f)
            else -> WidgetTint.blend(WidgetTint.blend(0xFFFFFFFF.toInt(), 0xFFFFF5EB.toInt(), warm * 0.6f), 0xFFFFE5DD.toInt(), dusk * 0.65f)
        }
        val spare = max(h - (if (tall) 344f else 168f) * u, 0f)
        val listTop = h - 12f * u - (if (tall) 164f * u + min(spare * 0.3f, 30f * u) else 52f * u + min(spare * 0.25f, 12f * u))
        val flash = if (storm > 0.5f && breezeLeft > 0f) {
            val it = breezeAge - 1.2f
            if (it in 0f..0.7f) (0.20f * kotlin.math.exp(-it * 7f) * (0.75f + 0.25f * cos(it * 36f))) else 0f
        } else 0f
        skyShader.setFloatUniform("iSize", w, h)
        skyShader.setFloatUniform("iDp", d)
        skyShader.setFloatUniform("iTime", skyTime)
        skyShader.setFloatUniform("iDrift", k)
        skyShader.setFloatUniform("iCalm", listTop)
        skyShader.setFloatUniform("iDark", if (night) 1f else 0f)
        setColor("iTop", a); setColor("iLow", b); setColor("iLit", lit)
        skyShader.setFloatUniform("iCloud", clouds)
        skyShader.setFloatUniform("iRain", rain)
        skyShader.setFloatUniform("iSnow", snow)
        skyShader.setFloatUniform("iFog", fog)
        skyShader.setFloatUniform("iFlash", flash)
    }

    override fun paint(c: Canvas, soft: Shader) {
        val w = width.toFloat(); val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        back.shader = soft
        c.save(); c.translate(-atX, -atY); c.drawRect(atX - 1f, atY - 1f, atX + w + 1f, atY + h + 1f, back); c.restore()
        val night = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
        val tall = h > w * 0.72f
        val u = if (tall) min(w / 360f, h / 344f) else min(w / 360f, h / 168f)
        val arc = along(); val k = place
        if (!c.isHardwareAccelerated) {
            val (a, b) = skyColors(night, arc.sun, k)
            fill.shader = LinearGradient(0f, 0f, w, h, fade(a, 0.82f), fade(b, 0.82f), Shader.TileMode.CLAMP); c.drawRect(-1f, -1f, w + 1f, h + 1f, fill); fill.shader = null
            write(c, w, h); return
        }
        val stale = wroteW != width || wroteH != height || wroteCorner != corner
        if (stale || !skyNode.hasDisplayList()) {
            tuneSky(w, h, night, tall, u, arc.sun, k)
            skyNode.setPosition(0, 0, width, height); skyNode.setUseCompositingLayer(true, null)
            val r = skyNode.beginRecording(); try { r.drawRect(0f, 0f, w, h, skyPaint) } finally { skyNode.endRecording() }
        }
        if (stale || !page.hasDisplayList()) {
            wroteW = width; wroteH = height; wroteCorner = corner
            page.setPosition(0, 0, width, height); page.setUseCompositingLayer(true, null)
            val r = page.beginRecording(); try { write(r, w, h) } finally { page.endRecording() }
        }
        c.drawRenderNode(skyNode)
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
        val warm = 1f - ramp(0.2f, 0.5f, k); val dusk = ramp(0.8f, 1f, k)
        fun sky(blue: Int, dawn: Int, pink: Int) = WidgetTint.blend(WidgetTint.blend(blue, dawn, warm), pink, dusk)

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
        val starFade = (1f - curSky[0] * 0.75f).coerceIn(0.15f, 1f)
        if (!sun && night) for (i in 1..17) {
            fill.color = fade(ink, (0.25f + 0.12f * (i % 4)) * starFade)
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
        /** Brisa suave al volver al escritorio y pausa mínima antes de repetirla. */
        const val MOVE_S = 4.2f
        const val AGAIN_MS = 45_000L
        /** Cielo translúcido sobre el cristal: degradado por hora + nubes, lluvia, nieve o bruma contenidas encima de la lista. */
        const val ATMOSPHERE = """
float hash(float2 p) { p = fract(p * float2(0.1031, 0.1137)); p += dot(p, p.yx + 33.33); return abs(fract((p.x + p.y) * p.x * 0.713) * 2.0 - 1.0); }
float noise(float2 p) {
    float2 i = floor(p); float2 f = fract(p); f = f * f * (3.0 - 2.0 * f);
    return mix(mix(hash(i), hash(i + float2(1.0, 0.0)), f.x), mix(hash(i + float2(0.0, 1.0)), hash(i + float2(1.0, 1.0)), f.x), f.y);
}
float fbm(float2 p) {
    float v = 0.0; float a = 0.5;
    for (int i = 0; i < 4; i++) { v += a * noise(p); p = float2(p.x * 1.62 - p.y * 1.18, p.x * 1.18 + p.y * 1.62) + 7.3; a *= 0.5; }
    return v;
}
uniform float2 iSize;
uniform float iDp;
uniform float iTime;
uniform float iDrift;
uniform float iCalm;
uniform float iDark;
uniform float3 iTop;
uniform float3 iLow;
uniform float3 iLit;
uniform float iCloud;
uniform float iRain;
uniform float iSnow;
uniform float iFog;
uniform float iFlash;

half4 main(float2 p) {
    float2 uv = p / max(iSize, float2(1.0));
    float diag = clamp((uv.x * 0.45 + uv.y * 0.55), 0.0, 1.0);
    float3 col = mix(iTop, iLow, diag);
    float alpha = 0.80;
    float side = min(iSize.x, iSize.y);
    float2 u = p / max(side, 1.0);
    // Los efectos viven sobre todo arriba y se desvanecen antes de la tarjeta inferior de eventos.
    float upper = 1.0 - smoothstep(iCalm * 0.52, iCalm + 18.0 * iDp, p.y);

    if (iCloud > 0.005) {
        float2 q = float2(u.x * 1.35 + iTime * 0.042 + iDrift * 0.55, u.y * 2.15);
        float n = fbm(q + 0.34 * fbm(q * 1.35 - iTime * 0.022));
        float lift = fbm(q + float2(0.09, -0.15));
        float need = mix(0.68, 0.34, iCloud) + 0.14 * uv.y;
        float wisp = smoothstep(need, need + 0.25, n) * (0.28 + 0.72 * upper);
        float lit = clamp(0.62 + 2.1 * (n - lift), 0.28, 1.0);
        float3 shade = mix(mix(iTop, iLow, 0.45), iLit, lit);
        float strength = mix(0.40, 0.54, iDark);
        col = mix(col, shade, wisp * strength);
        alpha = min(alpha + wisp * 0.06, 0.88);
    }
    if (iFog > 0.005) {
        float f = 0.0;
        for (int i = 0; i < 2; i++) {
            float k = float(i);
            f += smoothstep(0.38, 0.82, noise(float2(u.x * (1.1 + 0.45 * k) + (iTime * 0.045 + iDrift * 0.4) * (1.0 - 2.0 * k), u.y * 4.2 + k * 7.0)));
        }
        float3 mist = mix(float3(0.92, 0.95, 1.0), float3(0.68, 0.75, 0.90), iDark);
        col = mix(col, mist, 0.16 * f * iFog * (0.35 + 0.65 * upper));
    }
    if (iRain > 0.005) {
        float3 dropTint = mix(float3(0.28, 0.48, 0.86), float3(0.76, 0.87, 1.0), iDark);
        for (int i = 0; i < 2; i++) {
            float k = float(i); float z = 1.0 - 0.25 * k;
            float2 q = float2(p.x + p.y * 0.14, p.y) / (iDp * z);
            float w = 13.0; float cx = floor(q.x / w); float h = hash(float2(cx, 5.0 + k * 17.0));
            float len = 76.0; float v = q.y / len - (iTime * (2.2 + 0.6 * h) + iDrift * 1.4) + h * 9.0;
            float on = step(1.0 - iRain * 0.52, hash(float2(cx + k * 31.0, floor(v))));
            float fy = fract(v); float fx = abs(fract(q.x / w) - 0.25 - 0.5 * h) * w;
            float drop = (1.0 - smoothstep(0.30, 0.90, fx)) * smoothstep(0.66, 0.90, fy) * (1.0 - smoothstep(0.95, 1.0, fy));
            float kDrop = drop * on * (0.24 - 0.06 * k) * upper;
            col = mix(col, dropTint, kDrop);
        }
    }
    if (iSnow > 0.005) {
        for (int i = 0; i < 2; i++) {
            float k = float(i); float cell = (26.0 - 5.0 * k) * iDp;
            float2 q = p + float2(sin((iTime * 0.65 + iDrift * 2.0) + k * 2.0 + p.y / (44.0 * iDp)) * 4.5 * iDp, -(iTime * (18.0 - 4.0 * k) + iDrift * 32.0) * iDp);
            float2 id = floor(q / cell); float h = hash(id + k * 19.0);
            float2 at = (float2(hash(id + 4.1 + k), hash(id + 8.7 + k)) * 0.6 + 0.2) * cell;
            float r = (0.85 + 1.1 * h) * (1.0 - 0.16 * k) * iDp;
            float e = length(q - id * cell - at);
            float fl = step(1.0 - iSnow * 0.72, hash(id + 41.0 + k)) * (0.68 - 0.18 * k) * (1.0 - smoothstep(r * 0.45, r * 1.15, e)) * upper;
            col = mix(col, float3(1.0), fl);
        }
    }
    col += float3(0.78, 0.85, 1.0) * iFlash * upper;
    // Grano imperceptible para evitar franjas en el degradado del cristal.
    col += (hash(p + 0.5) - 0.5) / 180.0;
    return half4(half3(clamp(col, float3(0.0), float3(1.0))) * half(alpha), half(alpha));
}
"""
    }
}
