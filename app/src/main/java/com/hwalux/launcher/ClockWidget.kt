package com.hwalux.launcher

import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.provider.AlarmClock
import android.widget.RemoteViews
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import kotlin.math.max
import kotlin.math.min

/** El reloj de cristal como widget: se mueve, se apila y cambia de tamaño como los demás. */
class ClockWidget : AppWidgetProvider() {
    override fun onUpdate(ctx: Context, awm: AppWidgetManager, ids: IntArray) {
        val layout = ctx.resources.getIdentifier("clock_widget", "layout", "com.hwalux.launcher")
        awm.updateAppWidget(ids, RemoteViews(ctx.packageName, layout))
    }
}

/** Cómo se ve el reloj del escritorio: forma, cuánto deja ver a través y grosor del trazo. */
object ClockLook {
    const val ROUND = 0; const val TALL = 1; const val DOTS = 2
    /** El de cifras propias se llamó «Alto»; desde la 1.0.61 tiene la forma esbelta. */
    val STYLES get() = listOf(L("Redondo", "Round"), L("Esbelto", "Slim"), L("Gotas", "Drops"))
    /** [solid] y [color], como en el reloj del bloqueo: de cristal a sólido, y el color de [LockLook.COLORS]. */
    data class Look(val style: Int, val clear: Int, val weight: Int, val solid: Int = 0, val color: Int = 0, val size: Int = SIZE)
    /** De pequeño a grande. De partida, las proporciones del reloj de EMUI; al máximo, todo lo que cabe. */
    const val SIZE = 6
    fun scale(size: Int) = 0.60f + 0.02f * size
    /** Sube con cada cambio: los relojes a la vista se ponen al día. */
    @Volatile var rev = 0
    fun load(ctx: Context): Look {
        val p = ctx.getSharedPreferences(HomeSettings.FILE, Context.MODE_PRIVATE)
        return Look(p.getInt("clock_style", ROUND).coerceIn(0, STYLES.size - 1), p.getInt("clock_clear", LockLook.CLEAR).coerceIn(0, LockLook.STEPS),
            p.getInt("clock_weight", LockLook.WEIGHT).coerceIn(0, LockLook.STEPS), p.getInt("clock_solid", 0).coerceIn(0, LockLook.STEPS),
            p.getInt("clock_color", 0).coerceIn(0, LockLook.COLORS.size - 1), p.getInt("clock_size", SIZE).coerceIn(0, LockLook.STEPS))
    }
    /** Las gotas tienen su tamaño: en ellas solo se elige el cristal. */
    fun weighs(style: Int) = style != DOTS
}

/**
 * Dibuja la hora, la fecha y la temperatura dentro de un rectángulo de cualquier tamaño. Si es más
 * alto que ancho, la hora va en dos renglones.
 */
class ClockFace(private val ctx: Context, private val d: Float, onReady: () -> Unit) {
    private val glass = ClockGlass(d, onReady)
    private val clockPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create(Typeface.DEFAULT, 700, false); textSize = 100f * d
        textAlign = Paint.Align.CENTER; letterSpacing = -0.02f
        setShadowLayer(10f * d, 0f, 2f * d, 0x40000000)
    }
    private val datePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create(Typeface.DEFAULT, 400, false)
        textAlign = Paint.Align.LEFT
        setShadowLayer(6f * d, 0f, 1f * d, 0x40000000)
    }
    private val clockFormat = SimpleDateFormat("HH:mm", Locale.getDefault())
    private val dateFormat = Lang.shortDate()
    private var minute = -1L
    private var time = ""
    private var date = ""

    // Tamaños de la hora para el hueco actual.
    private var fitW = 0f
    private var fitH = 0f
    private var glassSize = 0f
    private var baseDate = 0f
    private var lines = 1

    /** La forma y en cuántos renglones va la hora, según el último dibujo. */
    fun shape() = Pair(look.style, lines)

    /** Olvida la hora ya escrita (cambió el reloj o la zona horaria). */
    fun reset() { minute = -1L }

    var look = ClockLook.Look(ClockLook.ROUND, LockLook.CLEAR, LockLook.WEIGHT)
        set(v) { if (field != v) { field = v; fitW = -1f } }
    /** Cifras propias (alto y gotas); null con las redondas. */
    private var cells: Numerals.Cells? = null
    private var stem = STEM

    /** Ancho y bajo (4 × 1): fecha más pequeña y más pegada, para que la hora ocupe casi todo el alto. */
    private var low = false
    /** Cuánto del hueco se usa, y la fecha, que encoge menos que la hora. */
    private var part = 1f
    private var less = 1f
    private fun fit(w: Float, h: Float) {
        if (w == fitW && h == fitH) return
        fitW = w; fitH = h
        size(w, h)
        if (part >= 1f) return
        glassSize *= part
        cells = cells?.let { it.copy(w = it.w * part, h = it.h * part, gapX = it.gapX * part, gapY = it.gapY * part, stem = it.stem * part) }
    }

    private fun size(w: Float, h: Float) {
        low = w > h * 2.6f
        lines = if (w < h * 1.25f) 2 else 1
        // El ancho y alto respira; en los huecos bajos o cuadrados no sobra sitio, y de partida se llenan.
        part = ClockLook.scale(look.size).let { if (low || lines == 2) min(1f, it / ClockLook.scale(ClockLook.SIZE)) else it }
        less = 1f - (1f - part) * 0.6f
        baseDate = less * if (low) min(14f * d, h * 0.15f) else if (lines == 2) min(17f * d, h * 0.10f) else 17f * d
        val sample = if (lines == 2) "00" else "00:00"
        val rows = (lines - 1) * STACK
        val g = if (ClockLook.weighs(look.style)) LockLook.thick(look.weight) else 1f
        stem = STEM * g; cells = null
        val free = h - (if (low) 14f else if (lines == 2) 38f else 24f) * d - baseDate
        if (look.style != ClockLook.ROUND) {
            // Cifras de Hwalux: las más grandes que quepan, sin deformarse.
            val dots = look.style == ClockLook.DOTS
            val slim = look.style == ClockLook.TALL
            val digits = if (lines == 2) 2 else 4
            val stemK = if (dots) 0.88f / 4.88f else if (slim) 0.16f * g else 0.27f * g
            // Las esbeltas, como en el bloqueo: casi pegadas y sin dos puntos.
            val gapK = if (dots) 0.22f else if (slim) 0.08f else 0.12f
            val colon = if (lines == 2 || slim) 0f else stemK + gapK
            var cw = w * 0.88f / (digits + colon + (digits - 1) * gapK)
            val rowH = (free - (lines - 1) * cw * gapK) / lines
            var ch = if (dots) cw * 8.88f / 4.88f else min(cw * (if (slim) 5f else 2.3f), rowH)
            if (ch > rowH) { cw *= rowH / ch; ch = rowH }
            // Las esbeltas no se ensanchan: en un hueco bajo, más estrechas en vez de más gruesas.
            if (slim && ch < cw * 3.2f) cw = ch / 3.2f
            else if (!dots && ch < cw * 1.35f) cw = ch / 1.35f
            if (cw > 0f && ch > 0f) cells = Numerals.Cells(cw, ch, cw * gapK, cw * gapK, cw * stemK, dots)
            glassSize = if (cells != null) ch else 0f
            return
        }
        val p = Paint(clockPaint).apply { textSize = 100f * d }
        // Infladas y lo más grandes posible: todo el alto libre, sin pasar del ancho.
        ClockGlass.rounded(p, 100f * d * stem)
        glassSize = min(100f * d * (w * 0.86f) / max(p.measureText(sample), 1f), free / (0.72f + stem + rows))
    }

    /** [atX], [atY]: dónde está en pantalla el origen del lienzo, para saber qué hay detrás. [now]: no esperar a tener listas las letras. */
    fun draw(c: Canvas, r: RectF, soft: Shader, atX: Float, atY: Float, tiltX: Float, tiltY: Float, dark: Boolean, ink: Boolean, wx: Weather.Now?, now: Boolean = false, sharp: Shader? = null, veil: Float = 0f) {
        val ms = System.currentTimeMillis()
        if (ms / 60000L != minute) {
            minute = ms / 60000L
            val zone = TimeZone.getDefault()
            clockFormat.applyPattern(Lang.hours(ctx) + ":mm"); clockFormat.timeZone = zone; dateFormat.timeZone = zone
            time = clockFormat.format(Date(ms))
            date = dateFormat.format(Date(ms)).replace(".", "").replaceFirstChar { ch -> ch.uppercaseChar() }
        }
        clockPaint.color = if (ink) 0xFF141A2E.toInt() else Color.WHITE
        datePaint.color = if (ink) 0xCC141A2E.toInt() else 0xF2FFFFFF.toInt()
        aim()
        fit(r.width(), r.height())
        val text = if (lines == 2) time.replace(':', '\n') else if (look.style == ClockLook.TALL) time.replace(":", "") else time

        // Fecha | icono del clima y temperatura. Si no caben, primero se encogen y después se quita el clima.
        datePaint.textSize = baseDate
        val sep = "   |   "; val gap = 6f * d
        var sky = wx
        val room = r.width() * 0.94f
        fun wide(s: Weather.Now?) = datePaint.measureText(date) + if (s == null) 0f else datePaint.measureText(sep) + baseDate * 1.45f + gap + datePaint.measureText(Weather.degrees(s.tempC, true))
        if (wide(sky) * 0.8f > room) sky = null
        datePaint.textSize = baseDate * min(1f, room / max(wide(sky), 1f))
        val iconS = datePaint.textSize * 1.45f
        val parts = ArrayList<ClockGlass.Part>(3)
        var iconX = 0f
        val wDate = datePaint.measureText(date)
        if (sky == null) parts.add(ClockGlass.Part(date, -wDate / 2f)) else {
            val temp = Weather.degrees(sky.tempC, true)
            val wSep = datePaint.measureText(sep)
            var x = -(wDate + wSep + iconS + gap + datePaint.measureText(temp)) / 2f
            parts.add(ClockGlass.Part(date, x)); x += wDate
            parts.add(ClockGlass.Part(sep, x)); x += wSep
            iconX = x + iconS / 2f; x += iconS + gap
            parts.add(ClockGlass.Part(temp, x))
        }

        val size = glassSize
        if (size <= 0f) return
        clockPaint.textSize = size
        val own = cells
        val lead = if (lines == 2) STACK else ClockGlass.LEADING
        val capH: Float; val dateGap: Float
        if (own != null) {
            capH = lines * own.h + (lines - 1) * own.gapY
            dateGap = (if (low) 8f else 14f) * d * less + datePaint.textSize
        } else {
            // Media anchura de trazo asoma por arriba y por abajo de las cifras de cristal.
            val over = size * stem / 2f
            capH = size * (0.72f + (lines - 1) * lead) + over
            dateGap = (if (low) 8f else 14f) * d * less + datePaint.textSize + over
        }
        val cx = r.centerX()
        val base = r.top + (r.height() - capH - dateGap) * (if (low || lines == 2) 0.5f else 0.42f) + capH
        // Dónde quedan las cifras: la hora del bloqueo vuela hasta aquí al desbloquear.
        val cw = if (own != null) Numerals.width(text.split('\n')[0], own) else { sidePaint.set(clockPaint); sidePaint.textSize = size; ClockGlass.rounded(sidePaint, size * stem); sidePaint.measureText(text.split('\n')[0]) }
        drawn.set(cx - cw / 2f, base - capH, cx + cw / 2f, base)
        val spec = if (own != null) ClockGlass.Spec(text, own.h, parts, datePaint.textSize, dateGap, iconX, 1f, own.stem, lead, own)
            else ClockGlass.Spec(text, size, parts, datePaint.textSize, dateGap, iconX, 1f, size * stem, lead)
        val clear = look.clear / LockLook.STEPS.toFloat()
        iconX = glass.draw(c, spec, clockPaint, datePaint, cx, base, soft, atX, atY, tiltX, tiltY, dark, ink, now, tint, solidK, sharp, clear, clear, veil)?.iconX ?: return
        if (sky != null && iconX != 0f) WeatherIcon.stamp(c, sky.symbol, cx + iconX, base + dateGap - datePaint.textSize * 0.36f, iconS)
    }

    private val tint = FloatArray(4)
    private var solidK = 0f
    /** Color y cuánto tiñe, como en el bloqueo: con color, hasta el cristal más claro lleva algo de él. */
    private fun aim() {
        val col = LockLook.COLORS[look.color]; solidK = look.solid / LockLook.STEPS.toFloat()
        tint[0] = Color.red(col) / 255f; tint[1] = Color.green(col) / 255f; tint[2] = Color.blue(col) / 255f
        val least = if (look.color == 0) 0f else 0.42f
        tint[3] = least + (1f - least) * solidK
    }

    /** Lo que ocupan las cifras en el último dibujo, en la vista; vacío si aún no se dibujó. */
    val drawn = RectF()
    private val sidePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private companion object {
        /** Grosor del trazo de las cifras de cristal, en tamaños de letra. */
        const val STEM = 0.125f
        /** Distancia entre los dos renglones de la hora. */
        const val STACK = 0.93f
    }
}

/** El widget en Hwalux: las cifras flotan sobre el fondo, sin tarjeta detrás. Tocarlo abre el reloj del teléfono. */
class ClockView(ctx: Context) : LiveView(ctx) {
    private val face = ClockFace(context, d) { invalidate() }
    private val area = RectF()
    private var dark = false
    private var sky: Weather.Now? = null
    /** Para la muestra del selector: se dibuja una sola vez, así que no puede esperar. */
    var still = false
    private var rev = ClockLook.rev

    init { setOnClickListener { openClock() }; face.look = ClockLook.load(ctx) }

    fun look(dark: Boolean, sky: Weather.Now?) {
        val r = ClockLook.rev
        if (this.dark == dark && this.sky === sky && rev == r) return
        this.dark = dark; this.sky = sky
        if (rev != r) { rev = r; face.look = ClockLook.load(context) }
        invalidate()
    }

    private fun openClock() {
        try {
            val pm = context.packageManager
            val pkg = pm.resolveActivity(Intent(AlarmClock.ACTION_SHOW_ALARMS), 0)?.activityInfo?.packageName ?: return
            pm.getLaunchIntentForPackage(pkg)?.let { context.startActivity(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
        } catch (_: Throwable) { }
    }

    // Solo cuenta los minutos mientras se ve.
    private var counting = false
    private val tick = object : Runnable {
        override fun run() {
            invalidate()
            removeCallbacks(this)
            postDelayed(this, 60000L - System.currentTimeMillis() % 60000L + 15L)
        }
    }
    private val changes = object : BroadcastReceiver() { override fun onReceive(c: Context, i: Intent) { face.reset(); tick.run() } }

    override fun onVisibilityAggregated(isVisible: Boolean) {
        super.onVisibilityAggregated(isVisible)
        if (isVisible == counting) return
        counting = isVisible
        val app = context.applicationContext
        try {
            if (isVisible) {
                app.registerReceiver(changes, IntentFilter(Intent.ACTION_TIME_CHANGED).apply { addAction(Intent.ACTION_TIMEZONE_CHANGED) }, Context.RECEIVER_EXPORTED)
                tick.run()
            } else { app.unregisterReceiver(changes); removeCallbacks(tick) }
        } catch (_: Throwable) { }
    }

    // El color del fondo se ve a través de las cifras: siguen el ritmo del escritorio, sin marcarlo. Como [ambient] lo tenían a 60 sin parar.
    override val rides: Boolean get() = true
    override fun step(dt: Float) = false

    fun shape() = face.shape()
    /** Las cifras en pantalla, para que la hora del bloqueo llegue a ellas. False si aún no hay. */
    fun digits(out: RectF): Boolean {
        if (face.drawn.isEmpty || !isAttachedToWindow) return false
        val m = android.graphics.Matrix(); transformMatrixToGlobal(m)
        out.set(face.drawn); m.mapRect(out)
        val at = IntArray(2); rootView.getLocationOnScreen(at); out.offset(at[0].toFloat(), at[1].toFloat())
        return true
    }

    override fun paint(c: Canvas, soft: Shader) {
        area.set(0f, 0f, width.toFloat(), height.toFloat())
        face.draw(c, area, soft, atX, atY, tiltX, tiltY, dark, !whiteText, sky, still, sharp, veil)
    }
}
