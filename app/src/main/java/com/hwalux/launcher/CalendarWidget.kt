package com.hwalux.launcher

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
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.RenderNode
import android.graphics.Shader
import android.graphics.Typeface
import android.os.Handler
import android.os.Looper
import android.text.TextPaint
import android.text.TextUtils
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.widget.RemoteViews
import java.text.DateFormatSymbols
import java.text.SimpleDateFormat
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.util.Calendar
import java.util.Date
import java.util.Locale
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * El calendario, en una tarjeta sólida: una hoja con el día en 2 × 2, el mes junto a los eventos en 4 × 2 y todo junto en 4 × 4.
 * Los eventos son opcionales: sin permiso se ve igual el mes.
 */
class CalendarWidget : AppWidgetProvider() {
    override fun onUpdate(ctx: Context, awm: AppWidgetManager, ids: IntArray) {
        // Para otros launchers: la fecha la pone el propio sistema.
        val v = RemoteViews(ctx.packageName, ctx.resources.getIdentifier("calendar_widget", "layout", "com.hwalux.launcher"))
        val open = Agenda.app(ctx)
        if (open != null) v.setOnClickPendingIntent(ctx.resources.getIdentifier("c_root", "id", "com.hwalux.launcher"),
            PendingIntent.getActivity(ctx, 4, open, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE))
        awm.updateAppWidget(ids, v)
    }
}

/** El calendario en Hwalux. Se dibuja cuando cambia algo (el día, un evento que acaba, el tema): el resto del tiempo es una imagen quieta. */
class CalendarView(ctx: Context) : LiveView(ctx) {
    private fun text(weight: Int) = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Typeface.create(Typeface.DEFAULT, weight, false) }
    private val big = text(400); private val bold = text(600); private val num = text(400)
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
    private val path = Path()

    private val page = RenderNode("hg-calendar")
    private var today: LocalDate = LocalDate.now()
    /** El mes que se mira: el de hoy, salvo que se pase con las flechas. */
    private var month: YearMonth = YearMonth.from(today)
    private var data: Agenda.Data? = null
    private var asked = 0

    // ---- Colores: blanca de día, casi negra con el tema oscuro del teléfono. ----
    private var night = false
    private var paperTop = 0; private var paperLow = 0
    private var ink = 0; private var sub = 0; private var faint = 0; private var accent = 0; private var hair = 0
    private fun dress() {
        night = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
        if (night) { paperTop = 0xFF20222E.toInt(); paperLow = 0xFF161821.toInt(); ink = 0xFFF3F4FA.toInt(); sub = 0xFFA3A8BC.toInt(); faint = 0xFF6A7086.toInt(); accent = 0xFF97A0FF.toInt(); hair = 0x1FFFFFFF }
        else { paperTop = 0xFFFFFFFF.toInt(); paperLow = 0xFFF5F6FC.toInt(); ink = 0xFF161A2B.toInt(); sub = 0xFF666C82.toInt(); faint = 0xFFA6ACBE.toInt(); accent = 0xFF4A55E8.toInt(); hair = 0x14000000 }
    }

    // ---- Lo que se toca. ----
    private class Spot(val box: RectF, val act: () -> Unit)
    private val spots = ArrayList<Spot>()
    private var tx = 0f; private var ty = 0f

    init {
        dress()
        setOnClickListener {
            val s = spots.firstOrNull { it.box.contains(tx, ty) }
            if (s != null) s.act() else try { Agenda.app(context)?.let { context.startActivity(it) } } catch (_: Throwable) { }
        }
        read()
    }
    @android.annotation.SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean { tx = e.x; ty = e.y; return super.onTouchEvent(e) }

    private fun redraw() { page.discardDisplayList(); invalidate() }

    // ---------------- Datos ----------------

    /** Hasta cuándo vale lo dibujado: la medianoche o el final del próximo evento de hoy. */
    private var until = 0L
    private fun read() {
        val now = LocalDate.now()
        if (now != today) { today = now; month = YearMonth.from(now) }
        contentDescription = Lang.longDate().format(Date())
        plan()
        redraw()
        if (listening) fetch()
    }
    private fun fetch() {
        val id = ++asked; val first = month.atDay(1); val last = month.atEndOfMonth()
        Agenda.load(context.applicationContext, first, last) { d -> post { if (id == asked) { data = d; plan(); redraw() } } }
    }
    private fun plan() {
        val now = System.currentTimeMillis()
        val midnight = today.plusDays(1).atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()
        until = data?.next?.map { it.end }?.filter { it in (now + 1) until midnight }?.minOrNull() ?: midnight
        removeCallbacks(turn)
        if (listening) postDelayed(turn, (until - now).coerceAtLeast(0L) + 50L)
    }
    private val turn = Runnable { read() }

    private val changes = object : BroadcastReceiver() { override fun onReceive(c: Context, i: Intent) = read() }
    private val moreEvents = Runnable { if (listening) fetch() }
    private val edited = object : ContentObserver(Handler(Looper.getMainLooper())) {
        // Al sincronizar avisa muchas veces seguidas: se lee una.
        override fun onChange(self: Boolean) { removeCallbacks(moreEvents); postDelayed(moreEvents, 600L) }
    }
    private var watched = false
    private var listening = false
    override fun onVisibilityAggregated(isVisible: Boolean) {
        super.onVisibilityAggregated(isVisible)
        if (isVisible == listening) return
        listening = isVisible
        val app = context.applicationContext
        try {
            if (isVisible) {
                app.registerReceiver(changes, IntentFilter(Intent.ACTION_DATE_CHANGED).apply { addAction(Intent.ACTION_TIME_CHANGED); addAction(Intent.ACTION_TIMEZONE_CHANGED); addAction(Intent.ACTION_LOCALE_CHANGED) }, Context.RECEIVER_EXPORTED)
                month = YearMonth.from(LocalDate.now()); watch(); read()
            } else { app.unregisterReceiver(changes); removeCallbacks(turn); removeCallbacks(moreEvents); if (watched) { watched = false; app.contentResolver.unregisterContentObserver(edited) } }
        } catch (_: Throwable) { }
    }
    private fun watch() {
        if (watched || !Agenda.allowed(context)) return
        try { context.applicationContext.contentResolver.registerContentObserver(Agenda.uri, true, edited); watched = true } catch (_: Throwable) { }
    }
    /** Al volver de dar el permiso. */
    override fun onWindowFocusChanged(has: Boolean) { super.onWindowFocusChanged(has); if (has && listening && data?.allowed == false && Agenda.allowed(context)) { watch(); fetch() } }
    override fun onConfigurationChanged(c: Configuration) { super.onConfigurationChanged(c); dress(); redraw() }

    private fun turnMonth(by: Long) { performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK); month = month.plusMonths(by); redraw(); fetch() }

    /** Para el selector. */
    internal fun sample() { data = Agenda.sample() }

    override fun step(dt: Float) = false

    // ---------------- Dibujo ----------------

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

    private fun name(pattern: String, day: LocalDate = today): String =
        SimpleDateFormat(pattern, Locale.getDefault()).format(Date(day.atTime(12, 0).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli())).replaceFirstChar { it.titlecase(Locale.getDefault()) }

    private fun write(c: Canvas, w: Float, h: Float) {
        spots.clear()
        fill.shader = LinearGradient(0f, 0f, 0f, h, paperTop, paperLow, Shader.TileMode.CLAMP); fill.alpha = 255
        c.drawRect(-1f, -1f, w + 1f, h + 1f, fill); fill.shader = null
        when {
            w >= 230f * d && h >= 230f * d -> whole(c, w, h, w / (318f * d) * d)
            w > h * 1.35f -> half(c, w, h, min(h / (150f * d), w / (318f * d)) * d)
            else -> leaf(c, w, h, min(w, h) / (150f * d) * d)
        }
        line.color = hair; line.strokeWidth = d
        c.drawRoundRect(0.5f * d, 0.5f * d, w - 0.5f * d, h - 0.5f * d, corner, corner, line)
    }

    private fun brand(x0: Float, y0: Float, x1: Float, y1: Float) = LinearGradient(x0, y0, x1, y1, 0xFF4F8BFF.toInt(), 0xFF6B45F5.toInt(), Shader.TileMode.CLAMP)

    private fun put(c: Canvas, p: TextPaint, s: String, x: Float, y: Float, size: Float, color: Int, align: Paint.Align = Paint.Align.LEFT, room: Float = 0f) {
        p.textSize = size; p.color = color; p.textAlign = align
        if (room > 0f) { val need = p.measureText(s); if (need > room) p.textSize = size * room / need }
        c.drawText(s, x, y, p)
    }
    private fun mid(p: Paint) = -(p.ascent() + p.descent()) / 2f

    /** 2 × 2: una hoja de calendario. */
    private fun leaf(c: Canvas, w: Float, h: Float, u: Float) {
        val band = 41f * u
        fill.shader = brand(0f, 0f, w, band * 1.6f); c.drawRect(-1f, -1f, w + 1f, band, fill); fill.shader = null
        bold.letterSpacing = 0.05f
        put(c, bold, name("LLLL").uppercase(Locale.getDefault()), w / 2f, band / 2f + 7f * u, 15.5f * u, Color.WHITE, Paint.Align.CENTER, w - 28f * u)
        bold.letterSpacing = 0f
        val left = h - band
        put(c, big, today.dayOfMonth.toString(), w / 2f, band + left * 0.60f, 68f * u, ink, Paint.Align.CENTER)
        put(c, num, name("EEEE"), w / 2f, band + left * 0.83f, 16f * u, ink, Paint.Align.CENTER, w - 28f * u)
        // Un punto por cada cosa que queda hoy.
        val now = System.currentTimeMillis()
        val rest = data?.next?.filter { it.from <= today.toEpochDay() && it.end > now }?.take(4) ?: return
        for ((i, e) in rest.withIndex()) { fill.color = e.color; c.drawCircle(w / 2f + (i - (rest.size - 1) / 2f) * 8f * u, h - 9f * u, 2.3f * u, fill) }
    }

    /** 4 × 2: el mes y, al lado, lo que viene. */
    private fun half(c: Canvas, w: Float, h: Float, u: Float) {
        val cut = w * 0.485f
        monthly(c, 12f * u, 10f * u, cut - 4f * u, h - 9f * u, u, false)
        line.color = hair; line.strokeWidth = d; c.drawLine(cut + 3f * u, 18f * u, cut + 3f * u, h - 18f * u, line)
        agenda(c, cut + 15f * u, 12f * u, w - 15f * u, h - 11f * u, u, false)
    }

    /** 4 × 4: el día en grande, el mes y la lista. */
    private fun whole(c: Canvas, w: Float, h: Float, u: Float) {
        val top = min(172f * u, h * 0.52f); val col = 104f * u
        put(c, num, name("LLLL"), 18f * u, 34f * u, 14f * u, sub, room = col - 20f * u)
        put(c, bold, name("EEEE"), 18f * u, 55f * u, 18f * u, accent, room = col - 20f * u)
        put(c, big, today.dayOfMonth.toString(), 15f * u, top - 22f * u, 76f * u, ink, room = col - 14f * u)
        spots.add(Spot(RectF(0f, 0f, col, top)) { Agenda.openDay(context, today) })
        monthly(c, col + 8f * u, 13f * u, w - 14f * u, top - 8f * u, u, true)
        line.color = hair; line.strokeWidth = d; c.drawLine(18f * u, top, w - 18f * u, top, line)
        agenda(c, 18f * u, top + 9f * u, w - 18f * u, h - 12f * u, u, true)
    }

    private fun chevron(c: Canvas, x: Float, y: Float, to: Float, u: Float) {
        line.color = sub; line.strokeWidth = 1.7f * u
        path.reset(); path.moveTo(x - to * 2f * u, y - 4f * u); path.lineTo(x + to * 2f * u, y); path.lineTo(x - to * 2f * u, y + 4f * u); c.drawPath(path, line)
    }

    private fun rest(weekday: Int) = weekday == Calendar.SATURDAY || weekday == Calendar.SUNDAY

    /** El mes, con sus flechas y un punto en los días que tienen algo. */
    private fun monthly(c: Canvas, l: Float, t: Float, r: Float, b: Float, u: Float, roomy: Boolean) {
        val first = month.atDay(1)
        val step = (r - l) / 7f; val headY = t + 9f * u; val mx = (l + r) / 2f
        val name = name("LLL", first).trimEnd('.'); val year = month.year.toString()
        bold.textSize = (if (roomy) 14.5f else 13f) * u
        val gap = 4f * u; val a = bold.measureText(name); val z = bold.measureText(year); val x0 = mx - (a + gap + z) / 2f
        val size = bold.textSize
        put(c, bold, name, x0, headY + mid(bold), size, ink); put(c, bold, year, x0 + a + gap, headY + mid(bold), size, accent)
        chevron(c, l + step / 2f, headY, -1f, u); chevron(c, r - step / 2f, headY, 1f, u)
        spots.add(Spot(RectF(l - 12f * u, t - 12f * u, l + step * 1.7f, headY + 13f * u)) { turnMonth(-1) })
        spots.add(Spot(RectF(r - step * 1.7f, t - 12f * u, r + 12f * u, headY + 13f * u)) { turnMonth(1) })

        val start = Calendar.getInstance().firstDayOfWeek
        val weekday = first.dayOfWeek.value % 7 + 1
        val skip = (weekday - start + 7) % 7; val days = month.lengthOfMonth()
        val rows = (skip + days + 6) / 7
        val top = headY + 12f * u
        val row = min((b - top) / (rows + 0.85f), 23f * u)
        val names = DateFormatSymbols.getInstance(Locale.getDefault()).shortWeekdays
        for (i in 0 until 7) {
            val wd = (start - 1 + i) % 7 + 1
            // Las iniciales de cada idioma: en español el miércoles es X.
            val s = if (Lang.es && wd == Calendar.WEDNESDAY) "X" else names[wd].take(1).uppercase(Locale.getDefault())
            num.textSize = 9.5f * u
            put(c, num, s, l + step * (i + 0.5f), top + row * 0.42f + mid(num), 9.5f * u, if (rest(wd)) accent else sub, Paint.Align.CENTER)
        }
        val s = min((if (roomy) 12f else 11f) * u, row * 0.66f)
        val marks = data?.marks
        for (n in 1..days) {
            val at = skip + n - 1; val day = month.atDay(n)
            val x = l + step * (at % 7 + 0.5f); val y = top + row * (at / 7 + 0.85f + 0.5f)
            val now = day == today
            if (now) {
                val rr = min(row * 0.49f, step * 0.47f)
                fill.shader = brand(x - rr, y - rr, x + rr, y + rr); c.drawCircle(x, y, rr, fill); fill.shader = null
            }
            val p = if (now) bold else num
            p.textSize = s
            val mark = marks?.get(day.toEpochDay())
            val up = if (mark != null) row * 0.07f else 0f
            put(c, p, n.toString(), x, y - up + mid(p), s, if (now) Color.WHITE else if (day < today) faint else ink, Paint.Align.CENTER)
            if (mark != null) { fill.color = if (now) Color.WHITE else mark; c.drawCircle(x, y + row * 0.35f, 1.35f * u, fill) }
        }
        val grid = RectF(l, top + row * 0.85f, r, top + row * (rows + 0.85f)); val seen = month
        spots.add(Spot(grid) {
            val n = ((ty - grid.top) / row).toInt() * 7 + ((tx - grid.left) / step).toInt().coerceIn(0, 6) - skip + 1
            if (n in 1..days) Agenda.openDay(context, seen.atDay(n)) else try { Agenda.app(context)?.let { context.startActivity(it) } } catch (_: Throwable) { }
        })
    }

    private fun hour(ms: Long): String = android.text.format.DateFormat.getTimeFormat(context).format(Date(ms))

    /** Cuándo es, dicho desde hoy. */
    private fun whenIs(e: Agenda.Event): String {
        val day = LocalDate.ofEpochDay(e.from)
        val pre = when { e.from <= today.toEpochDay() -> ""; day == today.plusDays(1) -> L("Mañana", "Tomorrow"); else -> Lang.day().format(Date(e.begin)).replaceFirstChar { it.titlecase(Locale.getDefault()) } }
        val at = if (e.allDay) L("Todo el día", "All day") else if (pre.isEmpty()) "${hour(e.begin)} – ${hour(e.end)}" else hour(e.begin)
        return if (pre.isEmpty()) at else "$pre · $at"
    }

    private fun agenda(c: Canvas, l: Float, t: Float, r: Float, b: Float, u: Float, roomy: Boolean) {
        val headY = t + 9f * u; val q = data
        bold.textSize = 13f * u
        put(c, bold, L("HOY", "TODAY"), l, headY + mid(bold), 13f * u, accent)
        if (roomy) { val x = l + bold.measureText(L("HOY", "TODAY")) + 7f * u; num.textSize = 13f * u; put(c, num, Lang.shortDate().format(Date()), x, headY + mid(num), 13f * u, sub) }
        if (q?.hi != null && q.lo != null && q.symbol != null) {
            // El tiempo de hoy, en su pastilla de cielo: sobre blanco las nubes no se verían.
            val s = "${Weather.degrees(q.hi)}/${Weather.degrees(q.lo)}"
            bold.textSize = 10.5f * u
            val pw = bold.measureText(s) + 27f * u; val ph = 18f * u; val dark = q.symbol.endsWith("_night")
            fill.shader = LinearGradient(r - pw, headY - ph / 2f, r, headY + ph / 2f, if (dark) 0xFF1D2A66.toInt() else 0xFF3F86EE.toInt(), if (dark) 0xFF3D4C9C.toInt() else 0xFF6FB2F8.toInt(), Shader.TileMode.CLAMP)
            c.drawRoundRect(r - pw, headY - ph / 2f, r, headY + ph / 2f, ph / 2f, ph / 2f, fill); fill.shader = null
            WeatherIcon.draw(c, q.symbol, r - pw + 12f * u, headY, 13f * u)
            put(c, bold, s, r - 7f * u, headY + mid(bold), 10.5f * u, Color.WHITE, Paint.Align.RIGHT)
        }
        val top = headY + 14f * u
        if (q == null) return
        if (!q.allowed) { invite(c, l, top, r, b, u); return }

        val now = System.currentTimeMillis()
        val coming = q.next.filter { it.end > now }
        val each = 33f * u
        val fits = ((b - top + 3f * u) / each).toInt().coerceAtLeast(1)
        var y = top; var slots = fits
        if (coming.none { it.from <= today.toEpochDay() }) {
            put(c, num, L("Nada más por hoy", "Nothing else today"), l, y + 12f * u, 12f * u, sub, room = r - l)
            y += 21f * u; slots = ((b - y + 3f * u) / each).toInt()
        }
        val plus = 12f * u; val px = r - plus; val py = b - plus
        for (e in coming.take(slots)) {
            fill.color = e.color
            if (e.allDay) c.drawRoundRect(l + 1.5f * u, y + 2f * u, l + 4.5f * u, y + 26f * u, 1.5f * u, 1.5f * u, fill) else c.drawCircle(l + 4f * u, y + 6.5f * u, 4f * u, fill)
            val x = l + 14f * u
            // La última fila deja sitio al botón de añadir.
            val room = (if (y + each > py - plus - 2f * u) px - plus - 5f * u else r) - x
            num.textSize = 10.5f * u; val at = TextUtils.ellipsize(whenIs(e), num, room, TextUtils.TruncateAt.END).toString()
            put(c, num, at, x, y + 6.5f * u + mid(num), 10.5f * u, sub)
            bold.textSize = 12.5f * u; val s = TextUtils.ellipsize(e.title.replace('\n', ' '), bold, room, TextUtils.TruncateAt.END).toString()
            put(c, bold, s, x, y + 21f * u + mid(bold), 12.5f * u, ink)
            spots.add(Spot(RectF(l - 6f * u, y - 2f * u, x + room, y + each - 2f * u)) { Agenda.openEvent(context, e) })
            y += each
        }
        fill.color = if (night) 0xFF2D3040.toInt() else 0xFFE9EBFB.toInt(); c.drawCircle(px, py, plus, fill)
        line.color = accent; line.strokeWidth = 1.8f * u
        c.drawLine(px - 4.6f * u, py, px + 4.6f * u, py, line); c.drawLine(px, py - 4.6f * u, px, py + 4.6f * u, line)
        spots.add(0, Spot(RectF(px - 20f * u, py - 20f * u, px + 20f * u, py + 20f * u)) { Agenda.add(context) })
    }

    /** Sin permiso: para qué sirve y el botón que lo pide. */
    private fun invite(c: Canvas, l: Float, t: Float, r: Float, b: Float, u: Float) {
        put(c, num, L("Aquí pueden salir", "Your events can"), l, t + 13f * u, 12.5f * u, sub, room = r - l)
        put(c, num, L("tus eventos", "show up here"), l, t + 29f * u, 12.5f * u, sub, room = r - l)
        val s = L("Mostrar eventos", "Show events"); bold.textSize = 12.5f * u
        val pw = min(bold.measureText(s) + 26f * u, r - l); val y = min(t + 44f * u, b - 28f * u)
        fill.shader = brand(l, y, l + pw, y + 28f * u); c.drawRoundRect(l, y, l + pw, y + 28f * u, 14f * u, 14f * u, fill); fill.shader = null
        put(c, bold, s, l + pw / 2f, y + 14f * u + mid(bold), 12.5f * u, Color.WHITE, Paint.Align.CENTER, pw - 16f * u)
        spots.add(Spot(RectF(l - 8f * u, y - 10f * u, l + pw + 8f * u, y + 38f * u)) { HomeActivity.current?.askCalendar() })
    }
}
