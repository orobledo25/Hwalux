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
import android.os.SystemClock
import android.text.TextPaint
import android.text.TextUtils
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.ViewConfiguration
import android.widget.RemoteViews
import java.text.DateFormatSymbols
import java.text.SimpleDateFormat
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.util.Calendar
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.hypot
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
    private val box = android.graphics.Rect()

    private val page = RenderNode("hg-calendar")
    private var today: LocalDate = LocalDate.now()
    /** El mes que se mira: el de hoy, salvo que se pase con las flechas. */
    private var month: YearMonth = YearMonth.from(today)
    /** Día elegido en la cuadrícula: por defecto hoy; tocar otro día enseña sus eventos aquí mismo. */
    private var selected: LocalDate = today
    /** Mes al que pertenece [data.month], para conservar eventos del día elegido si luego se hojea otro mes. */
    private var dataMonth: YearMonth = month
    private var pickedDay: LocalDate? = null
    private var pickedEvents: List<Agenda.Event> = emptyList()
    private var data: Agenda.Data? = null
    private var asked = 0

    private val paper = Paper(d)
    private val ink get() = paper.ink; private val sub get() = paper.sub
    private val faint get() = paper.faint; private val accent get() = paper.accent; private val hair get() = paper.hair

    // ---- Desplazamiento vertical de la lista de eventos (4 × 2 y 4 × 4). ----
    private val slop = ViewConfiguration.get(ctx).scaledTouchSlop.toFloat()
    private var hasList = false
    private val listRect = RectF()
    private var listU = d
    private var listEach = 33f * d
    private var listHeadOff = 0f
    private var listEmptyToday = false
    /** Una fila con sus textos ya hechos: a lo ancho y, recortados, para cuando pasa junto al «+». Dar formato a las horas en cada cuadro frenaba la lista. */
    private class Row(val event: Agenda.Event, val hours: String, val title: String, val hoursCut: String, val titleCut: String)
    private var listRows: List<Row> = emptyList()
    private var plusX = 0f; private var plusY = 0f; private var plusR = 0f
    private var scroll = 0f
    private var maxScroll = 0f
    private var scrollV = 0f
    private var overscroll = 0f
    private var barAlpha = 0f
    private var barHold = 0f
    private var downX = 0f; private var downY = 0f; private var lastY = 0f
    private var downInList = false
    private var scrolling = false
    /** Este toque ha frenado la lista en marcha: solo la para, no abre el evento que quede debajo. */
    private var braked = false
    private var tracker: VelocityTracker? = null

    // ---- Lo que se toca. ----
    private class Spot(val box: RectF, val act: () -> Unit)
    private val spots = ArrayList<Spot>()
    private var tx = 0f; private var ty = 0f

    init {
        paper.dress(resources)
        setOnClickListener {
            // El botón «+» va siempre por encima de la lista desplazable.
            if (hasList && inPlus(tx, ty)) { Agenda.add(context, selected); return@setOnClickListener }
            val s = spots.firstOrNull { it.box.contains(tx, ty) }
            if (s != null) { s.act(); return@setOnClickListener }
            if (hasList && listRect.contains(tx, ty)) {
                val yIn = ty - listRect.top + scroll - listHeadOff
                val idx = if (yIn >= 0f && listEach > 0f) (yIn / listEach).toInt() else -1
                val ev = listRows.getOrNull(idx)?.event
                if (ev != null) { Agenda.openEvent(context, ev); return@setOnClickListener }
            }
            try { Agenda.app(context)?.let { context.startActivity(it) } } catch (_: Throwable) { }
        }
        read()
    }
    private fun inPlus(x: Float, y: Float) = plusR > 0f && hypot(x - plusX, y - plusY) <= plusR + 8f * listU
    private fun dropTracker() { tracker?.recycle(); tracker = null }
    private fun resetScroll() { scroll = 0f; scrollV = 0f; overscroll = 0f; barAlpha = 0f; barHold = 0f; scrolling = false; holding = false }

    /** Avisa a HomeView si la lista aún tiene recorrido en [direction] (1 = subir contenido, -1 = bajarlo). */
    override fun canScrollVertically(direction: Int): Boolean {
        if (!downInList || maxScroll <= 0.5f) return false
        return if (direction > 0) scroll < maxScroll - 0.5f else scroll > 0.5f
    }

    @android.annotation.SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        tx = e.x; ty = e.y
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = e.x; downY = e.y; lastY = e.y
                scrolling = false; holding = false; braked = false
                downInList = hasList && !inPlus(e.x, e.y) && e.x >= listRect.left - 8f * listU && e.x <= listRect.right + 12f * listU && e.y >= listRect.top - 4f * listU && e.y <= listRect.bottom + 4f * listU
                dropTracker()
                if (downInList && maxScroll > 0.5f) {
                    braked = scrollV != 0f; scrollV = 0f
                    tracker = VelocityTracker.obtain().apply { addMovement(e) }
                }
            }
            MotionEvent.ACTION_MOVE -> {
                if (downInList && maxScroll > 0.5f) {
                    tracker?.addMovement(e)
                    val dx = e.x - downX; val dy = e.y - downY
                    if (!scrolling && abs(dy) > slop * 0.65f && abs(dy) >= abs(dx)) {
                        scrolling = true; holding = true
                        isPressed = false; cancelLongPress()
                        parent?.requestDisallowInterceptTouchEvent(true)
                        lastY = e.y
                    }
                    if (scrolling) {
                        val stepY = lastY - e.y; lastY = e.y
                        val next = scroll + stepY
                        when {
                            next < 0f -> { scroll = 0f; overscroll = (overscroll + next * 0.35f).coerceAtLeast(-22f * d) }
                            next > maxScroll -> { scroll = maxScroll; overscroll = (overscroll + (next - maxScroll) * 0.35f).coerceAtMost(22f * d) }
                            else -> { scroll = next; overscroll *= 0.5f; if (abs(overscroll) < 0.25f) overscroll = 0f }
                        }
                        barAlpha = 1f; barHold = 0.55f
                        invalidate()
                        return true
                    }
                }
            }
            MotionEvent.ACTION_UP -> {
                if (scrolling) {
                    tracker?.apply {
                        addMovement(e); computeCurrentVelocity(1000, 1100f * d)
                        scrollV = if (abs(yVelocity) > 90f * d) -yVelocity else 0f
                    }
                    dropTracker()
                    scrolling = false; holding = false
                    barHold = 0.55f
                    wake()
                    return true
                }
                dropTracker()
                if (braked) {
                    braked = false
                    // Cancelado y no soltado: así Android no da el toque por bueno.
                    val off = MotionEvent.obtain(e).apply { action = MotionEvent.ACTION_CANCEL }
                    super.onTouchEvent(off); off.recycle()
                    return true
                }
            }
            MotionEvent.ACTION_CANCEL -> {
                dropTracker()
                if (scrolling) { scrolling = false; holding = false; barHold = 0.4f; wake(); return true }
            }
        }
        return super.onTouchEvent(e)
    }
    override fun onDetachedFromWindow() { super.onDetachedFromWindow(); dropTracker() }

    /** Se vuelve a escribir al dibujar. Hasta entonces se queda la imagen de antes: borrada ya, con el cajón delante el widget desaparecía. */
    private fun redraw() { wroteW = 0; invalidate() }

    // ---------------- Datos ----------------

    /** Hasta cuándo vale lo dibujado: la medianoche o el final del próximo evento de hoy. */
    private var until = 0L
    private fun read() {
        val now = LocalDate.now()
        if (now != today) {
            // Otro día: el que se eligió ayer ya no dice nada.
            today = now; showToday()
        }
        contentDescription = Lang.longDate().format(Date())
        plan()
        redraw()
        if (listening) fetch()
    }
    private fun fetch() {
        val id = ++asked; val seen = month; val first = seen.atDay(1); val last = seen.atEndOfMonth()
        Agenda.load(context.applicationContext, first, last) { d ->
            post {
                if (id == asked) {
                    data = d; dataMonth = seen
                    if (selected != today && YearMonth.from(selected) == seen) cachePicked(selected, d.month)
                    plan(); redraw()
                }
            }
        }
    }
    private fun cachePicked(day: LocalDate, source: List<Agenda.Event>) {
        val ep = day.toEpochDay()
        pickedDay = day
        pickedEvents = source.filter { it.from <= ep && it.to >= ep }
    }
    private fun selectDay(day: LocalDate) {
        performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        selected = day
        if (day == today) { pickedDay = null; pickedEvents = emptyList() }
        else if (YearMonth.from(day) == dataMonth) data?.month?.let { cachePicked(day, it) }
        resetScroll()
        redraw()
    }
    private fun showToday() { selected = today; month = YearMonth.from(today); pickedDay = null; pickedEvents = emptyList(); resetScroll() }
    private fun goToday() {
        performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        val needFetch = month != YearMonth.from(today)
        showToday()
        redraw()
        if (needFetch) fetch()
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
    /** Cuándo se dejó de ver. Tras un rato fuera vuelve a hoy; si solo se abrió un evento, sigue el día elegido. */
    private var leftAt = 0L
    override fun onVisibilityAggregated(isVisible: Boolean) {
        super.onVisibilityAggregated(isVisible)
        if (isVisible == listening) return
        listening = isVisible
        val app = context.applicationContext
        try {
            if (isVisible) {
                Ears.on(app, changes, IntentFilter(Intent.ACTION_DATE_CHANGED).apply { addAction(Intent.ACTION_TIME_CHANGED); addAction(Intent.ACTION_TIMEZONE_CHANGED); addAction(Intent.ACTION_LOCALE_CHANGED) })
                if (leftAt != 0L && SystemClock.elapsedRealtime() - leftAt > AWAY_MS) showToday()
                watch(); read()
            } else { leftAt = SystemClock.elapsedRealtime(); Ears.off(app, changes); removeCallbacks(turn); removeCallbacks(moreEvents); if (watched) { watched = false; Ears.run { app.contentResolver.unregisterContentObserver(edited) } } }
        } catch (_: Throwable) { }
    }
    private fun watch() {
        if (watched || !Agenda.allowed(context)) return
        watched = true; val app = context.applicationContext; Ears.run { app.contentResolver.registerContentObserver(Agenda.uri, true, edited) }
    }
    /** Al volver de dar el permiso. */
    override fun onWindowFocusChanged(has: Boolean) { super.onWindowFocusChanged(has); if (has && listening && data?.allowed == false && Agenda.allowed(context)) { watch(); fetch() } }
    override fun onConfigurationChanged(c: Configuration) { super.onConfigurationChanged(c); paper.dress(resources); redraw() }

    private fun turnMonth(by: Long) { performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK); month = month.plusMonths(by); redraw(); fetch() }

    /** Para el selector. */
    internal fun sample() { data = Agenda.sample() }

    override fun step(dt: Float): Boolean {
        if (scrolling) return true
        var moving = false
        if (abs(scrollV) > 0f) {
            scroll += scrollV * dt
            scrollV *= exp(-7.8f * dt)
            if (scroll < 0f) {
                overscroll = (overscroll + scroll * 0.45f).coerceAtLeast(-18f * d)
                scroll = 0f; scrollV = 0f
            } else if (scroll > maxScroll) {
                overscroll = (overscroll + (scroll - maxScroll) * 0.45f).coerceAtMost(18f * d)
                scroll = maxScroll; scrollV = 0f
            } else if (abs(scrollV) < 14f * d) {
                scrollV = 0f
            }
            moving = scrollV != 0f
        }
        if (abs(overscroll) > 0f) {
            overscroll *= exp(-14f * dt)
            if (abs(overscroll) < 0.25f) overscroll = 0f else moving = true
        }
        if (!moving && barAlpha > 0f) {
            if (barHold > 0f) { barHold = (barHold - dt).coerceAtLeast(0f); moving = true }
            else { barAlpha = (barAlpha - dt * 2.8f).coerceAtLeast(0f); if (barAlpha > 0f) moving = true }
        }
        return moving
    }

    // ---------------- Dibujo ----------------

    private var wroteW = 0; private var wroteH = 0; private var wroteCorner = 0f

    override fun paint(c: Canvas, soft: Shader) {
        val w = width.toFloat(); val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        if (!c.isHardwareAccelerated) { write(c, w, h); if (hasList) drawEvents(c); return }
        if (wroteW != width || wroteH != height || wroteCorner != corner || !page.hasDisplayList()) {
            wroteW = width; wroteH = height; wroteCorner = corner
            page.setPosition(0, 0, width, height); page.setUseCompositingLayer(true, null)
            val r = page.beginRecording(); try { write(r, w, h) } finally { page.endRecording() }
        }
        val dx = atX.roundToInt() - atX; val dy = atY.roundToInt() - atY
        page.translationX = dx; page.translationY = dy
        c.drawRenderNode(page)
        if (hasList) {
            c.save(); c.translate(dx, dy); drawEvents(c); c.restore()
        }
    }

    private fun name(pattern: String, day: LocalDate = today): String =
        SimpleDateFormat(pattern, Locale.getDefault()).format(Date(day.atTime(12, 0).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli())).replaceFirstChar { it.titlecase(Locale.getDefault()) }

    private fun write(c: Canvas, w: Float, h: Float) {
        spots.clear()
        hasList = false; plusR = 0f; maxScroll = 0f; listRows = emptyList()
        paper.sheet(c, w, h)
        when {
            w >= 230f * d && h >= 230f * d -> whole(c, w, h, w / (318f * d) * d)
            w > h * 1.35f -> half(c, w, h, min(h / (150f * d), w / (318f * d)) * d)
            else -> leaf(c, w, h, min(w, h) / (150f * d) * d)
        }
        paper.edge(c, w, h, corner)
    }

    private fun brand(x0: Float, y0: Float, x1: Float, y1: Float) = LinearGradient(x0, y0, x1, y1, paper.deepA, paper.deepB, Shader.TileMode.CLAMP)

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
        // La letra deja un margen a la izquierda de cada cifra, y a este tamaño se nota: se quita, y el día empieza donde los textos.
        val day = today.dayOfMonth.toString(); big.textSize = 76f * u; big.textAlign = Paint.Align.LEFT; big.getTextBounds(day, 0, day.length, box)
        put(c, big, day, 18f * u - box.left, top - 22f * u, 76f * u, ink, room = col - 8f * u)
        spots.add(Spot(RectF(0f, 0f, col, top)) { if (selected != today) goToday() else Agenda.openDay(context, today) })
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
            val isToday = day == today
            val isPicked = day == selected
            val rr = min(row * 0.49f, step * 0.47f)
            if (isPicked) {
                fill.shader = brand(x - rr, y - rr, x + rr, y + rr); c.drawCircle(x, y, rr, fill); fill.shader = null
            } else if (isToday) {
                // Al mirar otro día, hoy conserva un aro sutil para no perder la referencia.
                line.color = accent; line.strokeWidth = 1.4f * u; c.drawCircle(x, y, rr - 0.7f * u, line)
            }
            val p = if (isPicked || isToday) bold else num
            p.textSize = s
            val mark = marks?.get(day.toEpochDay())
            val up = if (mark != null) row * 0.07f else 0f
            val tc = when { isPicked -> Color.WHITE; isToday -> accent; day < today -> faint; else -> ink }
            put(c, p, n.toString(), x, y - up + mid(p), s, tc, Paint.Align.CENTER)
            if (mark != null) { fill.color = if (isPicked) Color.WHITE else mark; c.drawCircle(x, y + row * 0.35f, 1.35f * u, fill) }
        }
        val grid = RectF(l, top + row * 0.85f, r, top + row * (rows + 0.85f)); val seen = month
        spots.add(Spot(grid) {
            val n = ((ty - grid.top) / row).toInt() * 7 + ((tx - grid.left) / step).toInt().coerceIn(0, 6) - skip + 1
            if (n in 1..days) {
                val day = seen.atDay(n)
                // Primer toque: enseña el día en el propio widget. Segundo toque sobre el mismo día: abre el calendario.
                if (day == selected) Agenda.openDay(context, day) else selectDay(day)
            } else try { Agenda.app(context)?.let { context.startActivity(it) } } catch (_: Throwable) { }
        })
    }

    /** Cuándo es, relativo al día seleccionado. */
    private fun whenIs(e: Agenda.Event, clock: java.text.DateFormat): String {
        val ep = selected.toEpochDay()
        if (e.allDay || (e.from < ep && e.to > ep)) return L("Todo el día", "All day")
        return "${clock.format(Date(e.begin))} – ${clock.format(Date(e.end))}"
    }

    /** Etiqueta corta de cabecera para el día elegido. */
    private fun headTitle(): String = when (selected) {
        today -> L("HOY", "TODAY")
        today.plusDays(1) -> L("MAÑANA", "TOMORROW")
        today.minusDays(1) -> L("AYER", "YESTERDAY")
        else -> name("EEE d MMM", selected).replace(".", "").uppercase(Locale.getDefault())
    }

    private fun agenda(c: Canvas, l: Float, t: Float, r: Float, b: Float, u: Float, roomy: Boolean) {
        val headY = t + 9f * u; val q = data; val viewingToday = selected == today
        var rightBound = r
        if (viewingToday) {
            if (q?.hi != null && q.lo != null && q.symbol != null) {
                // El tiempo de hoy, en su pastilla de cielo: sobre blanco las nubes no se verían.
                val s = "${Weather.degrees(q.hi)}/${Weather.degrees(q.lo)}"
                bold.textSize = 10.5f * u
                val pw = bold.measureText(s) + 27f * u; val ph = 18f * u; val dark = q.symbol.endsWith("_night")
                fill.shader = LinearGradient(r - pw, headY - ph / 2f, r, headY + ph / 2f, if (dark) 0xFF1D2A66.toInt() else 0xFF3F86EE.toInt(), if (dark) 0xFF3D4C9C.toInt() else 0xFF6FB2F8.toInt(), Shader.TileMode.CLAMP)
                c.drawRoundRect(r - pw, headY - ph / 2f, r, headY + ph / 2f, ph / 2f, ph / 2f, fill); fill.shader = null
                WeatherIcon.draw(c, q.symbol, r - pw + 12f * u, headY, 13f * u)
                put(c, bold, s, r - 7f * u, headY + mid(bold), 10.5f * u, Color.WHITE, Paint.Align.RIGHT)
                rightBound = r - pw - 6f * u
            }
        } else {
            // Pastilla discreta para volver a hoy en un toque.
            val back = L("Hoy", "Today")
            bold.textSize = 10.5f * u
            val pw = bold.measureText(back) + 16f * u; val ph = 18f * u
            fill.color = paper.well
            c.drawRoundRect(r - pw, headY - ph / 2f, r, headY + ph / 2f, ph / 2f, ph / 2f, fill)
            put(c, bold, back, r - pw / 2f, headY + mid(bold), 10.5f * u, accent, Paint.Align.CENTER)
            spots.add(Spot(RectF(r - pw - 8f * u, t - 6f * u, r + 8f * u, headY + ph / 2f + 6f * u)) { goToday() })
            rightBound = r - pw - 6f * u
        }
        val title = headTitle()
        bold.textSize = 13f * u
        put(c, bold, title, l, headY + mid(bold), 13f * u, accent, room = (rightBound - l).coerceAtLeast(24f * u))
        if (roomy && viewingToday) {
            val x = l + bold.measureText(title) + 7f * u
            val rem = rightBound - x
            if (rem > 24f * u) { num.textSize = 13f * u; put(c, num, Lang.shortDate().format(Date()), x, headY + mid(num), 13f * u, sub, room = rem) }
        }
        val top = headY + 14f * u
        if (q == null) return
        if (!q.allowed) { invite(c, l, top, r, b, u); return }

        // Prepara la zona desplazable que se dibuja encima del RenderNode fijo para no regrabar el mes al deslizar.
        val now = System.currentTimeMillis()
        val ep = selected.toEpochDay()
        val items = if (viewingToday) {
            // En HOY solo se muestran los eventos de hoy para que el scroll no brinque a días futuros bajo el título HOY.
            q.next.filter { it.from <= ep && it.to >= ep && it.end > now }
        } else {
            val src = if (YearMonth.from(selected) == dataMonth) q.month else if (pickedDay == selected) pickedEvents else q.month
            src.filter { it.from <= ep && it.to >= ep }
        }
        val each = 33f * u
        val emptyToday = viewingToday && items.isEmpty()
        val headOff = if (emptyToday) 21f * u else 0f
        val viewH = (b - top).coerceAtLeast(1f)
        val rawH = headOff + items.size * each
        // Si hay scroll, se deja un pequeño margen al final para que el último evento suba por encima del botón «+».
        val totalH = if (rawH > viewH + 1f) rawH + 22f * u else rawH
        hasList = true
        listRect.set(l, top, r, b)
        listU = u; listEach = each; listHeadOff = headOff; listEmptyToday = emptyToday
        plusR = 12f * u; plusX = r - plusR; plusY = b - plusR
        val clock = android.text.format.DateFormat.getTimeFormat(context)
        val wide = (r - l - 14f * u).coerceAtLeast(20f * u); val tight = (plusX - plusR - 5f * u - l - 14f * u).coerceAtLeast(20f * u)
        num.textSize = 10.5f * u; bold.textSize = 12.5f * u
        fun cut(s: String, p: TextPaint, room: Float) = TextUtils.ellipsize(s, p, room, TextUtils.TruncateAt.END).toString()
        listRows = items.map { e ->
            val at = whenIs(e, clock); val name = e.title.replace('\n', ' ')
            Row(e, cut(at, num, wide), cut(name, bold, wide), cut(at, num, tight), cut(name, bold, tight))
        }
        maxScroll = (totalH - viewH).coerceAtLeast(0f)
        scroll = scroll.coerceIn(0f, maxScroll)
    }

    /** Lista desplazable de eventos + barrita discreta + botón «+» fijo en su esquina. */
    private fun drawEvents(c: Canvas) {
        val u = listU; val l = listRect.left; val top = listRect.top; val r = listRect.right; val b = listRect.bottom
        val each = listEach; val shift = scroll + overscroll
        c.save()
        c.clipRect(l - 6f * u, top - 2f * u, r + 5f * u, b + 2f * u)
        var y = top - shift
        if (listEmptyToday) {
            if (y + 21f * u >= top - 2f * u) put(c, num, L("Nada más por hoy", "Nothing else today"), l, y + 12f * u, 12f * u, sub, room = r - l)
            y += 21f * u
        } else if (listRows.isEmpty() && selected != today) {
            put(c, num, L("Sin eventos", "No events"), l, y + 12f * u, 12f * u, sub, room = r - l)
        }
        val clearTop = plusY - plusR - 2f * u
        for (row in listRows) {
            val e = row.event
            if (y + each < top - 2f * u) { y += each; continue }
            if (y > b + 2f * u) break
            fill.color = e.color
            if (e.allDay) c.drawRoundRect(l + 1.5f * u, y + 2f * u, l + 4.5f * u, y + 26f * u, 1.5f * u, 1.5f * u, fill)
            else c.drawCircle(l + 4f * u, y + 6.5f * u, 4f * u, fill)
            val x = l + 14f * u
            // Solo recorta el ancho de la fila que pasa junto al botón «+».
            val tight = y + each > clearTop && y < b
            num.textSize = 10.5f * u
            put(c, num, if (tight) row.hoursCut else row.hours, x, y + 6.5f * u + mid(num), 10.5f * u, sub)
            bold.textSize = 12.5f * u
            put(c, bold, if (tight) row.titleCut else row.title, x, y + 21f * u + mid(bold), 12.5f * u, ink)
            y += each
        }
        c.restore()
        // Barrita fina que solo sale mientras se desliza y se apaga sola (0 fps en reposo).
        if (maxScroll > 0.5f && barAlpha > 0.01f) {
            val trackTop = top + 2f * u
            val trackBot = (clearTop - 5f * u).coerceAtLeast(trackTop + 18f * u)
            val trackH = trackBot - trackTop
            val viewH = (b - top).coerceAtLeast(1f)
            val thumbH = (trackH * viewH / (viewH + maxScroll)).coerceIn(14f * u, trackH * 0.7f)
            val frac = (scroll / maxScroll).coerceIn(0f, 1f)
            val ty0 = trackTop + (trackH - thumbH) * frac
            val bx = r + 2.5f * u
            line.color = (accent and 0x00FFFFFF) or ((0.46f * barAlpha * 255f).roundToInt().coerceIn(0, 255) shl 24)
            line.strokeWidth = 2.2f * u
            c.drawLine(bx, ty0, bx, ty0 + thumbH, line)
        }
        // Botón «+» fijo encima de la lista.
        fill.color = paper.well; c.drawCircle(plusX, plusY, plusR, fill)
        line.color = accent; line.strokeWidth = 1.8f * u
        c.drawLine(plusX - 4.6f * u, plusY, plusX + 4.6f * u, plusY, line)
        c.drawLine(plusX, plusY - 4.6f * u, plusX, plusY + 4.6f * u, line)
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

    private companion object {
        /** Lo que se puede estar fuera sin perder el día elegido. */
        const val AWAY_MS = 5 * 60_000L
    }
}
