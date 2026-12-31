package com.hwalux.launcher

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Picture
import android.graphics.RenderNode
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.os.BatteryManager
import android.os.Build
import android.util.Log
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.animation.AnimationUtils
import android.widget.RemoteViews
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.tan

/**
 * Widgets propios que en Hwalux se dibujan en vivo sobre el cristal del escritorio. En otro launcher
 * son un widget de Android normal, con lo que allí se puede: texto sobre una tarjeta.
 */
class BatteryWidget : AppWidgetProvider() {
    override fun onUpdate(ctx: Context, awm: AppWidgetManager, ids: IntArray) {
        val v = RemoteViews(ctx.packageName, res(ctx, "layout", "battery_widget"))
        // En otros launchers no se despierta el teléfono para repasar la carga: sin número, que se quedaría viejo. En Hwalux se dibuja al momento.
        v.setTextViewText(res(ctx, "id", "b_level"), L("Batería", "Battery"))
        v.setTextViewText(res(ctx, "id", "b_state"), L("Toca para verla", "Tap to see it"))
        v.setOnClickPendingIntent(res(ctx, "id", "b_root"), PendingIntent.getActivity(ctx, 3, Battery.settings(), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE))
        awm.updateAppWidget(ids, v)
    }
}

class GlassWidget : AppWidgetProvider() {
    override fun onUpdate(ctx: Context, awm: AppWidgetManager, ids: IntArray) {
        awm.updateAppWidget(ids, RemoteViews(ctx.packageName, res(ctx, "layout", "glass_widget")))
    }
}

// Se compila sin clase R: los recursos se buscan por nombre.
private fun res(ctx: Context, type: String, name: String) = ctx.resources.getIdentifier(name, type, "com.hwalux.launcher")

object Battery {
    /** [left]: milisegundos que quedan, para llenarse o para agotarse, o -1. [drain]: puntos por hora, o 0. [watts]: a cuánto carga, o 0. */
    class Now(val level: Int, val charging: Boolean, val full: Boolean, val temp: Int, val left: Long, val drain: Float, val watts: Float, val text: String)

    fun settings(): Intent = Intent(Intent.ACTION_POWER_USAGE_SUMMARY).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    fun read(ctx: Context, sticky: Intent? = null): Now {
        val i = sticky ?: ctx.applicationContext.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val scale = i?.getIntExtra(BatteryManager.EXTRA_SCALE, 100)?.takeIf { it > 0 } ?: 100
        val level = ((i?.getIntExtra(BatteryManager.EXTRA_LEVEL, 0) ?: 0) * 100f / scale).roundToInt().coerceIn(0, 100)
        val plugged = (i?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0) != 0
        val full = i?.getIntExtra(BatteryManager.EXTRA_STATUS, 0) == BatteryManager.BATTERY_STATUS_FULL || plugged && level >= 100
        val temp = ((i?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) ?: 0) / 10f).roundToInt()
        val bm = ctx.getSystemService(BatteryManager::class.java)
        val drain = if (i == null) 0f else pace(ctx, level, plugged)
        val left = when {
            full -> -1L
            plugged -> try { bm.computeChargeTimeRemaining().takeIf { it > 0L } ?: -1L } catch (_: Throwable) { -1L }
            drain > 0f -> (level / drain * 3_600_000f).toLong()
            else -> -1L
        }
        val watts = if (plugged && !full) try {
            val raw = abs(bm.getLongProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW)); val mv = i?.getIntExtra(BatteryManager.EXTRA_VOLTAGE, 0) ?: 0
            // Android pide microamperios, pero hay teléfonos que dan miliamperios.
            (if (raw < 20_000L) raw.toFloat() else raw / 1000f) * mv / 1_000_000f
        } catch (_: Throwable) { 0f }.takeIf { it in 0.5f..150f } ?: 0f else 0f
        val text = when {
            full -> L("Carga completa", "Fully charged")
            plugged && left > 0L -> L("Lista en ${span(left)}", "Full in ${span(left)}")
            plugged -> L("Cargando", "Charging")
            left > 0L -> L("Quedan unas ${about(left)}", "About ${about(left)} left")
            level <= 20 -> L("Batería baja", "Low battery")
            temp > 0 -> "$temp °C"
            else -> ""
        }
        return Now(level, plugged, full, temp, left, drain, watts, text)
    }

    fun span(ms: Long): String { val m = ceil(ms / 60000f).toInt(); return if (m >= 60) "${m / 60} h ${m % 60} min" else "$m min" }
    /** Sin fingir exactitud: horas enteras, o minutos de diez en diez si queda poco. */
    fun about(ms: Long): String { val h = ms / 3_600_000f; return if (h >= 1.5f) "${h.roundToInt()} h" else "${((ms / 600_000f).roundToInt() * 10).coerceAtLeast(10)} min" }

    /**
     * A qué ritmo se gasta, medido por nosotros desde que se desenchufó (EMUI no da su cálculo): hace falta que hayan bajado
     * [DROP] puntos y pasado un rato. Solo se apunta el punto de partida.
     */
    private fun pace(ctx: Context, level: Int, plugged: Boolean): Float {
        val sp = ctx.getSharedPreferences("hwalux_battery", Context.MODE_PRIVATE)
        val since = sp.getLong("since", 0L); val from = sp.getInt("from", 0); val now = System.currentTimeMillis()
        if (plugged) { if (since != 0L) sp.edit().clear().apply(); return 0f }
        // Subió sin que lo viéramos enchufado, o cambió el reloj del teléfono: se empieza de nuevo.
        if (since == 0L || level > from || now < since) { sp.edit().putLong("since", now).putInt("from", level).apply(); return 0f }
        val hours = (now - since) / 3_600_000f
        return if (from - level >= DROP && hours > 0.33f) (from - level) / hours else 0f
    }
    private const val DROP = 3
}

/** Lo común de los widgets en vivo: conocen el fondo que hay detrás y la inclinación, y en reposo no gastan nada. */
abstract class LiveView(ctx: Context) : View(ctx) {
    protected val d = resources.displayMetrics.density
    protected var soft: Shader? = null
    /** El fondo sin desenfocar (null con la luz) y el velo que lleva encima. */
    protected var sharp: Shader? = null
    protected var veil = 0f
    protected var atX = 0f
    protected var atY = 0f
    protected var tiltX = 0f
    protected var tiltY = 0f
    var whiteText = true
        set(v) { if (field != v) { field = v; invalidate() } }
    /** El dedo está jugando con lo de dentro: el gesto no es del escritorio. */
    var holding = false
        protected set
    protected var corner = 22f * d
    private var last = 0L
    private var tinted = WidgetTint.rev

    /** El escritorio se ha vuelto a dibujar: qué hay detrás, dónde está el widget y cómo se inclina el teléfono. */
    fun feed(soft: Shader, x: Float, y: Float, tx: Float, ty: Float, radius: Float, sharp: Shader? = null, veil: Float = 0f) {
        this.sharp = sharp; this.veil = veil
        // Otra paleta: se rehace como al cambiar entre día y noche.
        if (tinted != WidgetTint.rev) { tinted = WidgetTint.rev; onConfigurationChanged(resources.configuration) }
        val moved = abs(x - atX) + abs(y - atY) > 0.5f
        val tilted = abs(tx - tiltX) + abs(ty - tiltY) > 0.004f
        val first = this.soft == null
        this.soft = soft; atX = x; atY = y; corner = radius
        if (moved || first) moved()
        if (tilted) { tiltX = tx; tiltY = ty; wake(true) } else if (first || moved || ambient || rides) invalidate()
    }

    /** Ha cambiado de sitio en la pantalla: al pasar de página, por ejemplo. */
    protected open fun moved() {}

    /** Deja ver el fondo: se repite cada vez que se dibuja el escritorio, pero nunca pide cuadros por su cuenta. */
    protected open val rides: Boolean get() = false

    /** Se mueve solo, sin tocarlo. Lleva su propio ritmo, a 60: el escritorio en reposo dibuja 12 veces por segundo, o ninguna. */
    protected open val ambient: Boolean get() = false
    /** En ahorro, o con el escritorio tapado: lo que se mueve solo se queda quieto. */
    var quiet = false
        set(v) { if (field != v) { field = v; if (!v && ambient) invalidate() } }
    private val seen = android.graphics.Rect()
    private val flowing: Boolean get() = ambient && !quiet && android.animation.ValueAnimator.areAnimatorsEnabled()
    /** El panel de avisos o una ventana encima le quitan el foco: se para, y sigue al volver. */
    override fun onWindowFocusChanged(has: Boolean) { super.onWindowFocusChanged(has); if (has && ambient) invalidate() }
    protected var awake = false
    /** Solo se mece con la inclinación: a 60 cuadros, como la luz del escritorio. Con el dedo, al ritmo de la pantalla. */
    private var sway = false
    private val half = object : Runnable {
        override fun run() { if (AnimationUtils.currentAnimationTimeMillis() - last < 11L) postOnAnimation(this) else invalidate() }
    }
    protected fun wake(tilted: Boolean = false) {
        if (!awake) { awake = true; last = 0L; sway = tilted } else if (!tilted) sway = false
        if (Build.VERSION.SDK_INT >= 35 && !follow) requestedFrameRate = if (sway) REQUESTED_FRAME_RATE_CATEGORY_NORMAL else REQUESTED_FRAME_RATE_CATEGORY_HIGH
        invalidate()
    }

    /** Con algo abierto encima va al paso del escritorio: por su cuenta obligaba a repetir todo el desenfoque y descompasaba la luz. */
    var follow = false
        set(v) {
            if (field == v) return
            field = v
            if (Build.VERSION.SDK_INT >= 35 && v) requestedFrameRate = REQUESTED_FRAME_RATE_CATEGORY_DEFAULT
            if (!v && awake) { last = 0L; invalidate() }
        }

    /** Avanza [dt] segundos; false cuando ya está quieto. */
    protected abstract fun step(dt: Float): Boolean
    protected abstract fun paint(c: Canvas, soft: Shader)

    override fun onDraw(c: Canvas) {
        val s = soft ?: return
        val flow = flowing
        if (awake || flow) {
            val now = AnimationUtils.currentAnimationTimeMillis()
            val dt = if (last == 0L) 0.008f else ((now - last) / 1000f).coerceIn(0f, 0.05f)
            last = now
            // En pasos cortos: da igual la frecuencia de la pantalla.
            val n = ceil(dt / 0.006f).toInt().coerceAtLeast(1)
            var go = false
            repeat(n) { go = step(dt / n) }
            if (go) { if (!follow) { if (sway && !holding) { removeCallbacks(half); postOnAnimation(half) } else postInvalidateOnAnimation() } }
            else {
                awake = false
                // Nada más que lo que va solo: a 60, y solo si se ve.
                val on = flow && !follow && hasWindowFocus() && getLocalVisibleRect(seen)
                if (Build.VERSION.SDK_INT >= 35) (if (on) REQUESTED_FRAME_RATE_CATEGORY_NORMAL else REQUESTED_FRAME_RATE_CATEGORY_DEFAULT).let { if (requestedFrameRate != it.toFloat()) requestedFrameRate = it.toFloat() }
                if (on) { removeCallbacks(half); postOnAnimation(half) }
            }
        }
        if (c.isHardwareAccelerated) try { paint(c, s) } catch (t: Throwable) { Log.e("Hwalux", "Widget en vivo", t) }
    }

    protected fun light(sh: RuntimeShader) {
        val lx = -0.55f + tiltX * 1.3f; val ly = -0.85f - tiltY * 0.9f
        val l = max(hypot(lx, ly), 0.001f)
        sh.setFloatUniform("iLight", lx / l, ly / l)
    }

    companion object {
        fun of(ctx: Context, provider: String): LiveView? = when (provider) {
            ClockWidget::class.java.name -> ClockView(ctx)
            BatteryWidget::class.java.name -> BatteryView(ctx)
            GlassWidget::class.java.name -> GlassView(ctx)
            WeatherWidget::class.java.name -> WeatherView(ctx)
            CalendarWidget::class.java.name -> CalendarView(ctx)
            MusicWidget::class.java.name -> MusicView(ctx)
            NotesWidget::class.java.name -> NotesView(ctx)
            PhotoWidget::class.java.name -> PhotoView(ctx)
            DialWidget::class.java.name -> DialView(ctx)
            DigitsWidget::class.java.name -> DigitsView(ctx)
            MapWidget::class.java.name -> MapView(ctx)
            DayWidget::class.java.name -> DayView(ctx)
            else -> null
        }

        /** Los otros tamaños con los que se ofrece, además del suyo. */
        fun alsoIn(provider: String): List<Pair<Int, Int>> = when (provider) {
            ClockWidget::class.java.name -> listOf(Pair(4, 1))
            BatteryWidget::class.java.name -> listOf(Pair(2, 1), Pair(4, 2))
            WeatherWidget::class.java.name, MusicWidget::class.java.name, MapWidget::class.java.name -> listOf(Pair(4, 2))
            CalendarWidget::class.java.name, NotesWidget::class.java.name -> listOf(Pair(4, 2), Pair(4, 4))
            DayWidget::class.java.name -> listOf(Pair(4, 4))
            PhotoWidget::class.java.name -> listOf(Pair(2, 2), Pair(4, 2))
            else -> emptyList()
        }

        /** Un widget con datos de ejemplo ya puestos, como imagen de [w] × [h] encogida [k] veces. Puede hacerse fuera del hilo principal. */
        internal fun shot(v: LiveView, w: Int, h: Int, k: Float, corner: Float): Bitmap? = try {
            v.measure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(h, MeasureSpec.EXACTLY)); v.layout(0, 0, w, h)
            val light = LinearGradient(0f, 0f, w.toFloat(), h.toFloat(), intArrayOf(0xFF7C9BFF.toInt(), 0xFFA9A2FF.toInt(), 0xFF7FCBE6.toInt()), null, Shader.TileMode.CLAMP)
            v.feed(light, 0f, 0f, 0f, 0f, corner)
            val pw = max(1, (w * k).toInt()); val ph = max(1, (h * k).toInt())
            val pic = Picture(); val c = pic.beginRecording(pw, ph)
            c.scale(pw / w.toFloat(), ph / h.toFloat())
            c.clipPath(Path().apply { addRoundRect(0f, 0f, w.toFloat(), h.toFloat(), corner, corner, Path.Direction.CW) })
            v.paint(c, light)
            pic.endRecording()
            Bitmap.createBitmap(pic, pw, ph, Bitmap.Config.HARDWARE)
        } catch (t: Throwable) { Log.e("Hwalux", "Imagen de widget", t); null }

        /** Muestra para el selector: el mismo dibujo, sobre una luz de ejemplo. [sx] × [sy]: en celdas. */
        fun preview(ctx: Context, provider: String, sx: Int, sy: Int): Drawable? = try {
            val v = of(ctx, provider)!!
            val h = (74 * sy.coerceIn(1, 4) * ctx.resources.displayMetrics.density).toInt()
            val s = h * sx / sy
            v.measure(MeasureSpec.makeMeasureSpec(s, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(h, MeasureSpec.EXACTLY))
            v.layout(0, 0, s, h)
            val light = LinearGradient(0f, 0f, s.toFloat(), h.toFloat(), intArrayOf(0xFF7C9BFF.toInt(), 0xFFA9A2FF.toInt(), 0xFF7FCBE6.toInt()), null, Shader.TileMode.CLAMP)
            v.feed(light, 0f, 0f, 0f, 0f, 30f * v.d)
            (v as? BatteryView)?.refresh(null)
            (v as? ClockView)?.still = true
            (v as? WeatherView)?.let { WeatherWidget.sample(ctx, it) }
            (v as? CalendarView)?.sample()
            (v as? MusicView)?.sample()
            (v as? NotesView)?.sample()
            (v as? TimeCard)?.fixed = java.time.ZonedDateTime.now().withHour(10).withMinute(9)
            (v as? MapView)?.sample()
            (v as? DayView)?.sample()
            val pic = Picture(); val c = pic.beginRecording(s, h)
            val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { shader = light }
            // La foto va suelta, sin tarjeta detrás.
            if (v !is PhotoView) c.drawRoundRect(0f, 0f, s.toFloat(), h.toFloat(), 30f * v.d, 30f * v.d, p)
            // En el escritorio las esquinas las recorta quien lo aloja.
            c.save(); c.clipPath(Path().apply { addRoundRect(0f, 0f, s.toFloat(), h.toFloat(), 30f * v.d, 30f * v.d, Path.Direction.CW) })
            v.paint(c, light)
            c.restore()
            pic.endRecording()
            BitmapDrawable(ctx.resources, Bitmap.createBitmap(pic, s, h, Bitmap.Config.HARDWARE).copy(Bitmap.Config.ARGB_8888, false))
        } catch (t: Throwable) { Log.e("Hwalux", "Muestra del widget", t); null }
    }
}

/**
 * La carga, en una tarjeta sólida: el número en grande, cuánto queda y una pila de cristal con líquido, que se balancea al inclinar y
 * burbujea unos segundos al enchufar o al llegar a ella. En 4 × 2, además, el gasto, la temperatura y la potencia de carga.
 */
class BatteryView(ctx: Context) : LiveView(ctx) {
    private val shader = RuntimeShader(LIQUID)
    private val fill = Paint().apply { this.shader = this@BatteryView.shader }
    private val big = text(400); private val small = text(600); private val tiny = text(400)
    private val paper = Paper(d).also { it.dress(resources) }
    private val cell = android.graphics.RectF()
    private val flat = Paint(Paint.ANTI_ALIAS_FLAG)
    private val boltPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val bolt = Path(); private val cap = Path()
    private fun text(weight: Int) = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Typeface.create(Typeface.DEFAULT, weight, false) }

    private var now = Battery.Now(0, false, false, 0, -1L, 0f, 0f, "")
    private var level = -1f
    private var angle = 0f; private var spin = 0f
    private var slosh = 0f
    private val charging: Boolean get() = now.charging && now.level < 100

    /** La pila va tumbada: el líquido avanza de izquierda a derecha. Todo se calcula en su propio eje: [across] de pared a pared, [along] del fondo al borne. */
    private val across: Float get() = cell.height()
    private val along: Float get() = cell.width()

    private val changes = object : BroadcastReceiver() { override fun onReceive(c: Context, i: Intent) = refresh(i) }

    init { setOnClickListener { try { context.startActivity(Battery.settings()) } catch (_: Throwable) { } } }

    /** Para la bienvenida. */
    internal fun sample(n: Battery.Now) { now = n; level = n.level / 100f }

    fun refresh(i: Intent?) {
        val n = Battery.read(context, i)
        val was = now; now = n
        if (level < 0f) level = n.level / 100f
        // Enchufar o desenchufar agita el líquido.
        if (was.charging != n.charging && was.level > 0) { slosh = 1f; greet() }
        if (was.level != n.level || was.charging != n.charging) wake() else if (was.text != n.text || was.temp != n.temp || abs(was.watts - n.watts) > 0.5f) invalidate()
        else now = was
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        try { context.applicationContext.registerReceiver(changes, IntentFilter(Intent.ACTION_BATTERY_CHANGED), Context.RECEIVER_EXPORTED)?.let { refresh(it) } } catch (_: Throwable) { }
    }
    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        try { context.applicationContext.unregisterReceiver(changes) } catch (_: Throwable) { }
    }

    override fun onConfigurationChanged(c: android.content.res.Configuration) { super.onConfigurationChanged(c); paper.dress(resources); wrote = null; invalidate() }

    /** Cargando, burbujea unos segundos al llegar y luego queda quieta: a 60 cuadros sin parar, el escritorio nunca descansaba. */
    private var stir = 0f
    private var partly = false
    private fun greet() { if (charging) { stir = STIR_S; invalidate() } }
    override val ambient: Boolean get() = charging && stir > 0f
    override fun onWindowFocusChanged(has: Boolean) { super.onWindowFocusChanged(has); if (has) greet() }
    override fun moved() {
        val edge = atX < -1f || atX + width > resources.displayMetrics.widthPixels + 1f
        if (partly && !edge) greet()
        partly = edge
    }

    // Olas: dos por cara del líquido. Se lleva la fase y no el tiempo, para poder frenarlas sin saltos.
    private val phase = FloatArray(4)
    private fun turn(i: Int, by: Float) { phase[i] = (phase[i] + by) % TAU }
    private fun surface(x: Float): Float {
        val u = x / max(across, 1f) - 0.5f
        val w = sin(u * 8f + phase[0]) * 0.6f + sin(u * 14f + phase[1]) * 0.4f
        return along * (1f - (0.05f + 0.915f * level)) + u * across * tan(angle) + w * wave * 5.5f * d
    }
    private val wave: Float get() = if (charging) max(slosh, 0.18f) else slosh

    /** Una burbuja: sitio, tamaño y en qué momento está. [wait]: aún no sale; [gone]: tiempo desde que tocó la superficie, o -1. */
    private class Bubble { var x = 0f; var base = 0f; var y = 0f; var v = 0f; var r = 0f; var age = 0f; var sway = 0f; var wait = 0f; var gone = -1f }
    private val bubbles = Array(N) { Bubble() }
    private var seeded = false
    private val rnd = java.util.Random(7L)
    private val spots = FloatArray(N * 4)
    /** Las dos últimas que rompieron la superficie: dónde y hace cuánto. */
    private val popX = FloatArray(2); private val popT = floatArrayOf(9f, 9f); private var popAt = 0

    private fun born(b: Bubble, wait: Float) {
        b.wait = wait; b.gone = -1f; b.age = 0f; b.v = 0f
        // Muchas pequeñas y pocas grandes.
        val k = rnd.nextFloat(); b.r = (1.7f + 2.9f * k * k) * d * 0.7f
        b.base = across * (0.13f + 0.74f * rnd.nextFloat()); b.x = b.base
        b.y = along - 9f * d - b.r; b.sway = rnd.nextFloat() * TAU
    }
    private fun flow(dt: Float) {
        if (!seeded && charging && stir > 0f && along > 0f) {
            seeded = true
            // Al empezar ya hay algunas de camino, no una fila que sale del fondo.
            for ((i, b) in bubbles.withIndex()) {
                born(b, 0f)
                if (i < N - 2) { b.y -= (b.y - surface(b.x)).coerceAtLeast(0f) * rnd.nextFloat() * 0.8f; b.age = 1f; b.v = speed(b) } else b.wait = rnd.nextFloat() * 2f
            }
        }
        if (!seeded) return
        for (b in bubbles) {
            if (b.wait > 0f) { if (charging && stir > 0f) b.wait -= dt; continue }
            if (b.gone >= 0f) { b.gone += dt; if (b.gone > POP) born(b, 0.15f + rnd.nextFloat() * 1.6f); continue }
            b.age += dt
            // Despega despacio y coge su velocidad; las grandes suben antes y se mecen menos.
            b.v += (speed(b) - b.v) * (1f - exp(-2.2f * dt)); b.y -= b.v * dt
            b.sway = (b.sway + (2.6f - 0.22f * b.r / d) * dt) % TAU
            val lean = sin(angle) * (along - b.y) * 0.12f
            b.x = (b.base + sin(b.sway) * (3.6f - 0.35f * b.r / d) * d * min(b.age, 1f) - lean).coerceIn(across * 0.07f, across * 0.93f)
            if (b.y - b.r * 0.55f <= surface(b.x)) { b.gone = 0f; popX[popAt] = b.x; popT[popAt] = 0f; popAt = 1 - popAt }
        }
    }
    private fun speed(b: Bubble) = (9f + 4.2f * b.r / d) * d

    override fun step(dt: Float): Boolean {
        // El líquido sigue horizontal aunque el teléfono se ladee, con inercia. Tumbado solo se inclina un poco.
        val goal = (tiltX * 0.36f).coerceIn(-0.5f, 0.5f)
        spin += (90f * (goal - angle) - 3.4f * spin) * dt; angle += spin * dt
        slosh = max(slosh * exp(-1.1f * dt), min(abs(spin) * 0.35f, 1f))
        level += (now.level / 100f - level) * (1f - exp(-3f * dt))
        // En calma las olas son lentas; agitado, como siempre.
        val go = dt * (0.34f + 0.66f * min(slosh * 2.5f, 1f))
        turn(0, 5.2f * go); turn(1, -7.1f * go); turn(2, -4.16f * go); turn(3, 5.68f * go)
        popT[0] += dt; popT[1] += dt
        if (stir > 0f) stir -= dt
        flow(dt)
        return slosh > 0.012f || abs(spin) > 0.004f || abs(goal - angle) > 0.002f || abs(now.level / 100f - level) > 0.001f ||
            // Al acabar, las que quedan terminan de subir.
            stir <= 0f && seeded && bubbles.any { it.wait <= 0f }
    }

    /** Lo que se mueve la superficie donde rompió una burbuja. */
    private fun ring(i: Int): Float { val t = popT[i]; return if (t > 0.9f) 0f else 2.3f * d * exp(-4.6f * t) * cos(13f * t) }

    // Tres formas: la fila (2 × 1), la cuadrada y la ancha (4 × 2).
    private var row = false; private var wide = false; private var u = 1f
    /** Esquinas de pila, no de cápsula. */
    private val round: Float get() = cell.height() * 0.32f
    private fun size(w: Float, h: Float) {
        row = h < 105f * d; wide = !row && w > h * 1.35f
        u = (when { row -> min(h / (74f * d), w / (148f * d)); wide -> min(h / (150f * d), w / (318f * d)); else -> min(w, h) / (150f * d) }) * d
        when {
            row -> cell.set(w * 0.56f, h / 2f - 15f * u, w - 20f * u, h / 2f + 15f * u)
            // Con proporción de pila, dos o tres veces más larga que alta: antes, tan fina y con las puntas redondas, parecía una botella.
            wide -> cell.set(18f * u, h - 68f * u, w * 0.46f, h - 18f * u)
            else -> cell.set(17f * u, h - 71f * u, w - 24f * u, h - 30f * u)
        }
    }

    override fun paint(c: Canvas, soft: Shader) {
        val w = width.toFloat(); val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        if (level < 0f) level = now.level / 100f
        size(w, h)
        // Lo quieto (la tarjeta, las letras y el hueco de la pila) se prepara una vez.
        if (!c.isHardwareAccelerated) words(c, w, h)
        else {
            if (wroteW != width || wroteH != height || wrote !== now || !label.hasDisplayList()) {
                wroteW = width; wroteH = height; wrote = now
                label.setPosition(0, 0, width, height); label.setUseCompositingLayer(true, null)
                val r = label.beginRecording(); try { words(r, w, h) } finally { label.endRecording() }
            }
            // A píxeles enteros de la pantalla: si no, la capa se vería algo borrosa.
            label.translationX = atX.roundToInt() - atX; label.translationY = atY.roundToInt() - atY
            c.drawRenderNode(label)
        }
        liquid(c)
    }

    private var wellFor = 0; private var well: Shader? = null
    private fun liquid(c: Canvas) {
        // Detrás del líquido está el hueco de la pila, no el fondo de pantalla.
        if (well == null || wellFor != paper.well) { wellFor = paper.well; well = LinearGradient(0f, 0f, 0f, 1f, paper.well, paper.well, Shader.TileMode.CLAMP) }
        shader.setInputShader("soft", well!!)
        shader.setFloatUniform("iSize", cell.width(), cell.height())
        shader.setFloatUniform("iSide", 1f)
        shader.setFloatUniform("iAt", 0f, 0f)
        // En la pila pequeña, los brillos también lo son: si no, con poca carga solo se vería el brillo.
        shader.setFloatUniform("iDp", d * (cell.height() / (44f * d)).coerceIn(0.45f, 1f))
        shader.setFloatUniform("iInset", 3f * d)
        shader.setFloatUniform("iCorner", max(round - 3f * d, 2f * d))
        shader.setFloatUniform("iLevel", level)
        shader.setFloatUniform("iAngle", angle)
        shader.setFloatUniform("iWave", wave)
        shader.setFloatUniform("iPhase", phase)
        shader.setFloatUniform("iPop", popX[0], ring(0), popX[1], ring(1))
        for ((i, b) in bubbles.withIndex()) {
            val j = i * 4
            if (b.wait > 0f || !seeded) { spots[j + 3] = 0f; continue }
            // Nace pequeña, crece al subir y al romper se abre y se apaga.
            val out = if (b.gone < 0f) 0f else min(b.gone / POP, 1f)
            val grown = 0.72f + 0.28f * (1f - b.y / max(along, 1f)).coerceIn(0f, 1f)
            spots[j] = b.x; spots[j + 1] = b.y
            spots[j + 2] = b.r * grown * min(0.3f + b.age * 1.6f, 1f) * (1f + 0.45f * out)
            spots[j + 3] = min(b.age * 2.2f, 1f) * (1f - out) * (1f - out)
        }
        shader.setFloatUniform("iB", spots)
        val top: Int; val deep: Int
        when {
            now.charging -> { top = 0xFF4BE36A.toInt(); deep = 0xFF06A836.toInt() }
            now.level <= 20 -> { top = 0xFFF5432F.toInt(); deep = 0xFFD81E3C.toInt() }
            else -> { val t = WidgetTint.liquid; top = t.a; deep = WidgetTint.blend(t.b, 0xFF000000.toInt(), 0.06f) }
        }
        shader.setFloatUniform("iTop", Color.red(top) / 255f, Color.green(top) / 255f, Color.blue(top) / 255f)
        shader.setFloatUniform("iDeep", Color.red(deep) / 255f, Color.green(deep) / 255f, Color.blue(deep) / 255f)
        light(shader)
        c.save(); c.translate(cell.left, cell.top); c.drawRect(0f, 0f, cell.width(), cell.height(), fill); c.restore()
    }
    private val label = RenderNode("hg-battery")
    private var wroteW = 0; private var wroteH = 0
    private var wrote: Battery.Now? = null

    private fun put(c: Canvas, p: Paint, s: String, x: Float, y: Float, size: Float, color: Int, room: Float = 0f, align: Paint.Align = Paint.Align.LEFT) {
        p.textSize = size; p.color = color; p.textAlign = align
        if (room > 0f) { val need = p.measureText(s); if (need > room) p.textSize = size * room / need }
        c.drawText(s, x, y, p)
    }

    private fun words(c: Canvas, w: Float, h: Float) {
        paper.sheet(c, w, h)
        // La pila: el hueco y, a la derecha, el borne.
        flat.color = paper.well
        c.drawRoundRect(cell, round, round, flat)
        // Plano por dentro y redondo por fuera.
        val nub = cell.height() * 0.19f; val nr = 3f * u
        cap.rewind(); cap.addRoundRect(cell.right + 2f * u, cell.centerY() - nub, cell.right + 6f * u, cell.centerY() + nub, floatArrayOf(u, u, nr, nr, nr, nr, u, u), Path.Direction.CW)
        c.drawPath(cap, flat)
        val n = now.level.toString(); val x = (if (wide) 20f else 18f) * u
        boltPaint.color = if (paper.night) 0xFF4BE36A.toInt() else 0xFF0DA63C.toInt()
        val name = L("Batería", "Battery")
        /** El número, con su «%» pequeño y el rayo si carga. */
        fun number(y: Float, size: Float) {
            put(c, big, n, x - 0.04f * size, y, size, paper.ink)
            val nw = big.measureText(n)
            put(c, big, "%", x + nw + 0.02f * size, y, size * 0.5f, paper.sub)
            if (charging) bolt(c, x + nw + big.measureText("%") + 0.14f * size, y - 0.53f * size, 0.5f * size)
        }
        when {
            row -> { number(h / 2f + 6f * u, 33f * u); put(c, tiny, brief().ifEmpty { name }, x, h / 2f + 23f * u, 11.5f * u, paper.sub, cell.left - x - 8f * u) }
            wide -> {
                put(c, small, name, x, 29f * u, 14f * u, paper.sub)
                number(72f * u, 46f * u)
                facts(c, w * 0.55f, w - 20f * u, h)
            }
            else -> {
                put(c, small, name, x, 28f * u, 13.5f * u, paper.sub)
                number(69f * u, 42f * u)
                put(c, tiny, now.text, x, h - 14f * u, 12.5f * u, paper.sub, w - 2f * x)
            }
        }
        paper.edge(c, w, h, corner)
    }

    /** En la fila no cabe la frase entera sin encogerla. */
    private fun brief(): String = when {
        now.full -> L("Completa", "Full")
        now.charging && now.left > 0L -> Battery.span(now.left)
        !now.charging && now.left > 0L -> "≈ ${Battery.about(now.left)}"
        else -> now.text
    }

    /** Hasta tres datos, cada uno con su nombre a la izquierda y su valor a la derecha. */
    private fun facts(c: Canvas, l: Float, r: Float, h: Float) {
        val list = ArrayList<Pair<String, String>>()
        when {
            now.full -> list.add(L("Estado", "Status") to L("Completa", "Full"))
            now.charging -> {
                list.add(L("Lista en", "Full in") to if (now.left > 0L) Battery.span(now.left) else L("Calculando", "Working it out"))
                if (now.watts > 0f) list.add(L("Potencia", "Power") to "${now.watts.roundToInt().coerceAtLeast(1)} W")
            }
            else -> {
                list.add(L("Quedan", "Time left") to if (now.left > 0L) "≈ ${Battery.about(now.left)}" else L("Calculando", "Working it out"))
                if (now.drain > 0f) list.add(L("Gasto", "Use") to L("${max(1, now.drain.roundToInt())} % por hora", "${max(1, now.drain.roundToInt())}% an hour"))
            }
        }
        if (now.temp > 0) list.add(L("Temperatura", "Temperature") to "${now.temp} °C")
        flat.color = paper.hair
        for ((i, f) in list.withIndex()) {
            // Repartidos a media altura de la tarjeta, tengan una, dos o tres filas.
            val y = h / 2f + (4.5f + (i - (list.size - 1) / 2f) * 34f) * u
            put(c, tiny, f.first, l, y, 12.5f * u, paper.sub)
            val used = tiny.measureText(f.first)
            put(c, small, f.second, r, y, 12.5f * u, paper.ink, r - l - used - 8f * u, Paint.Align.RIGHT)
            if (i < list.size - 1) c.drawRect(l, y + 12.5f * u, r, y + 12.5f * u + max(1f, 0.5f * d), flat)
        }
    }
    /** El rayo de «cargando», de [s] de alto. */
    private fun bolt(c: Canvas, x: Float, y: Float, s: Float) {
        bolt.rewind()
        bolt.moveTo(x + 0.38f * s, y); bolt.lineTo(x, y + 0.56f * s); bolt.lineTo(x + 0.27f * s, y + 0.56f * s)
        bolt.lineTo(x + 0.19f * s, y + s); bolt.lineTo(x + 0.60f * s, y + 0.40f * s); bolt.lineTo(x + 0.32f * s, y + 0.40f * s); bolt.close()
        boltPaint.pathEffect = android.graphics.CornerPathEffect(0.07f * s)
        c.drawPath(bolt, boltPaint)
    }

    private companion object {
        const val N = 8
        const val TAU = 6.2831855f
        /** Lo que burbujea antes de quedarse quieta. */
        const val STIR_S = 7f
        /** Lo que tarda en deshacerse al llegar arriba, en segundos. */
        const val POP = 0.22f
        const val LIQUID = """
uniform shader soft;
uniform float2 iSize;
uniform float iSide;    // 1: se llena de izquierda a derecha
uniform float2 iAt;
uniform float iDp;
uniform float iInset;
uniform float iCorner;
uniform float iLevel;
uniform float iAngle;
uniform float iWave;
uniform float4 iPhase;
uniform float4 iPop;    // dónde rompieron las dos últimas burbujas y cuánto mueven la superficie
uniform float4 iB[8];   // burbujas: sitio, radio y opacidad
uniform float3 iTop;
uniform float3 iDeep;
uniform float2 iLight;

float rr(float2 p, float2 c, float2 b, float r) {
    float2 q = abs(p - c) - b + r;
    return min(max(q.x, q.y), 0.0) + length(max(q, float2(0.0))) - r;
}
float top(float x, float2 s, float2 ph, float k) {
    float u = (x / s.x - 0.5);
    float w = sin(u * 8.0 * k + ph.x) * 0.6 + sin(u * 14.0 * k + ph.y) * 0.4;
    // Ni vacío del todo ni rebosando: la superficie siempre se ve.
    float l = mix(0.05, 0.965, iLevel);
    return s.y * (1.0 - l) + u * s.x * tan(iAngle) + w * iWave * 5.5 * iDp;
}
half4 main(float2 p) {
    float2 c = iSize * 0.5;
    float m = iInset;
    float sd = rr(p, c, c - m, iCorner);
    float tank = 1.0 - smoothstep(-0.7, 0.7, sd);
    if (tank <= 0.0) return half4(0.0);
    // El eje del líquido: hacia arriba o, tumbado, hacia la derecha.
    float2 q = mix(p, float2(p.y, iSize.x - p.x), iSide);
    float2 s = mix(iSize, iSize.yx, iSide);
    float2 up = mix(float2(0.0, -1.0), float2(1.0, 0.0), iSide);
    float2 e = (q.x - iPop.xz) / (8.0 * iDp);
    float a = q.y - top(q.x, s, iPhase.xy, 1.0) + dot(iPop.yw, exp(-e * e));
    float b = q.y - (top(q.x, s, iPhase.zw, 0.8) - 2.5 * iDp);
    float front = smoothstep(-0.8, 0.8, a);
    float behind = smoothstep(-0.8, 0.8, b) * 0.40;
    if (front + behind <= 0.0) return half4(0.0);

    float deep = clamp(a / s.y, 0.0, 1.0);
    float skin = exp(-max(a, 0.0) / (9.0 * iDp));
    float wall = 1.0 - smoothstep(0.0, 13.0 * iDp, -sd);
    half3 bg = soft.eval(p + iAt + up * 26.0 * iDp * skin + (p - c) * 0.35 * wall).rgb;
    half3 liquid = half3(mix(iTop, iDeep, smoothstep(0.0, 0.75, deep + 0.12 * wall)));
    // Poco fondo: con más, el azul de detrás vuelve turquesa el verde.
    half3 col = mix(bg, liquid, 0.86);
    // La luz entra por la superficie y vuelve a juntarse en las paredes.
    col += half3(0.16 * skin);
    col += half3(wall * wall * (0.10 + 0.16 * max(dot(normalize(p - c + 0.01), -iLight), 0.0)));
    col += half3(0.55 * exp(-a * a / (1.7 * iDp * iDp)));

    for (int i = 0; i < 8; i++) {
        float2 v = q - iB[i].xy;
        float r = iB[i].z;
        float l = length(v);
        if (iB[i].w > 0.0 && l < r + 1.0) {
            // Aire dentro del líquido: el centro casi no se nota, el canto brilla y la luz deja un punto.
            float2 o = mix(v, float2(-v.y, v.x), iSide) / r;
            float t = min(l / r, 1.0);
            float body = (1.0 - smoothstep(r - 1.0, r + 1.0, l)) * iB[i].w * front;
            float far = max(dot(o, -iLight), 0.0);
            float spot = 1.0 - smoothstep(0.14, 0.36, length(o - iLight * 0.44));
            col += half3(body * (0.07 + 0.26 * t * t * t * t + 0.22 * far * far * t + 0.55 * spot));
        }
    }
    half3 under = mix(bg, half3(iTop), 0.72) + half3(0.35 * exp(-b * b / (1.5 * iDp * iDp)));
    half3 o = mix(under, col, half(front));
    half al = half(max(front * 0.94, behind) * tank);
    return half4(clamp(o, half3(0.0), half3(1.0)) * al, al);
}
"""
    }
}

/** Solo para jugar: gotas de cristal que se agarran, se estiran, se funden y siguen la inclinación. */
class GlassView(ctx: Context) : LiveView(ctx) {
    private val shader = RuntimeShader(DROPS)
    private val fill = Paint().apply { this.shader = this@GlassView.shader }
    private val N = 6
    // Sitio de reposo (parte del ancho y del alto) y tamaño (parte del lado menor).
    private val restX = floatArrayOf(0.34f, 0.67f, 0.55f, 0.22f, 0.80f, 0.43f)
    private val restY = floatArrayOf(0.38f, 0.33f, 0.69f, 0.74f, 0.66f, 0.17f)
    private val size = floatArrayOf(0.185f, 0.125f, 0.155f, 0.085f, 0.070f, 0.055f)
    private val x = FloatArray(N); private val y = FloatArray(N)
    private val vx = FloatArray(N); private val vy = FloatArray(N)
    private val b = FloatArray(N * 4)
    private var ready = 0L
    private var held = -1
    private var fx = 0f; private var fy = 0f
    private var downX = 0f; private var downY = 0f; private var downAt = 0L
    private var waveX = 0f; private var waveY = 0f; private var waveT = 9f

    private val side get() = min(width, height).toFloat()

    private fun place() {
        val key = width.toLong() * 100000L + height
        if (key == ready || width == 0) return
        ready = key
        for (i in 0 until N) { x[i] = restX[i] * width; y[i] = restY[i] * height; vx[i] = 0f; vy[i] = 0f }
    }

    override fun step(dt: Float): Boolean {
        place()
        val w = width.toFloat(); val h = height.toFloat()
        var busy = held >= 0
        for (i in 0 until N) {
            val r = size[i] * side
            // Las ligeras se van más lejos al inclinar.
            val give = side * 0.30f * (1.25f - size[i] * 3f)
            var gx = restX[i] * w + tiltX * give; var gy = restY[i] * h - tiltY * give
            var om = 7.5f + (i % 3) * 0.9f; var z = 0.20f
            if (held == i) { gx = fx; gy = fy; om = 24f; z = 0.62f }
            else if (held >= 0) { gx += (fx - gx) * 0.22f; gy += (fy - gy) * 0.22f }
            gx = gx.coerceIn(r + 6f * d, max(w - r - 6f * d, r + 6f * d)); gy = gy.coerceIn(r + 6f * d, max(h - r - 6f * d, r + 6f * d))
            vx[i] += (om * om * (gx - x[i]) - 2f * z * om * vx[i]) * dt; x[i] += vx[i] * dt
            vy[i] += (om * om * (gy - y[i]) - 2f * z * om * vy[i]) * dt; y[i] += vy[i] * dt
            // Las paredes las devuelven.
            val e = r * 0.8f
            if (x[i] < e) { x[i] = e; vx[i] = abs(vx[i]) * 0.5f } else if (x[i] > w - e) { x[i] = w - e; vx[i] = -abs(vx[i]) * 0.5f }
            if (y[i] < e) { y[i] = e; vy[i] = abs(vy[i]) * 0.5f } else if (y[i] > h - e) { y[i] = h - e; vy[i] = -abs(vy[i]) * 0.5f }
            if (abs(vx[i]) + abs(vy[i]) > 3f * d || abs(gx - x[i]) + abs(gy - y[i]) > 0.8f * d) busy = true
        }
        if (waveT < WAVE_S) { waveT += dt; busy = true }
        return busy
    }

    private fun near(px: Float, py: Float): Int {
        var best = -1; var bd = 16f * d
        for (i in 0 until N) { val k = hypot(px - x[i], py - y[i]) - size[i] * side; if (k < bd) { bd = k; best = i } }
        return best
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        place()
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                fx = e.x; fy = e.y; downX = fx; downY = fy; downAt = e.eventTime
                held = near(fx, fy); holding = held >= 0
                if (holding) { performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK); wake() }
            }
            MotionEvent.ACTION_MOVE -> { fx = e.x; fy = e.y; if (holding) wake() }
            MotionEvent.ACTION_UP -> {
                if (hypot(e.x - downX, e.y - downY) < 8f * d && e.eventTime - downAt < 300L) poke(e.x, e.y)
                held = -1; holding = false; wake()
            }
            MotionEvent.ACTION_CANCEL -> { held = -1; holding = false; wake() }
        }
        return true
    }

    /** Un toque: onda en el cristal, y las gotas salen despedidas. */
    private fun poke(px: Float, py: Float) {
        waveX = px; waveY = py; waveT = 0f
        performHapticFeedback(HapticFeedbackConstants.GESTURE_END)
        for (i in 0 until N) {
            val dx = x[i] - px; val dy = y[i] - py; val l = max(hypot(dx, dy), d)
            val f = 900f * d * exp(-l / (70f * d)) * (1.3f - size[i] * 3f)
            // Justo encima no hay hacia dónde: un bote hacia arriba.
            if (l < 10f * d) vy[i] -= f * 0.7f else { vx[i] += dx / l * f; vy[i] += dy / l * f }
        }
    }

    override fun paint(c: Canvas, soft: Shader) {
        place()
        for (i in 0 until N) {
            b[i * 4] = x[i]; b[i * 4 + 1] = y[i]; b[i * 4 + 2] = size[i] * side * (if (held == i) 1.10f else 1f); b[i * 4 + 3] = i.toFloat()
        }
        shader.setInputShader("soft", soft)
        shader.setFloatUniform("iB", b)
        shader.setFloatUniform("iAt", atX, atY)
        shader.setFloatUniform("iDp", d)
        shader.setFloatUniform("iMelt", side * 0.13f)
        shader.setFloatUniform("iThick", side * 0.15f)
        val s = waveT
        shader.setFloatUniform("iWave", waveX, waveY, s * 190f * d, if (s < WAVE_S) min(s / 0.04f, 1f) * exp(-3.4f * s) * min((WAVE_S - s) / 0.15f, 1f) else 0f)
        light(shader)
        c.drawRect(0f, 0f, width.toFloat(), height.toFloat(), fill)
    }

    private companion object {
        const val WAVE_S = 1.1f
        const val DROPS = """
uniform shader soft;
uniform float4 iB[6];
uniform float2 iAt;
uniform float iDp;
uniform float iMelt;   // cuánto se buscan dos gotas al acercarse
uniform float iThick;  // del borde a la parte plana
uniform float4 iWave;
uniform float2 iLight;

float field(float2 p) {
    float m = 1e5;
    for (int i = 0; i < 6; i++) {
        float e = length(p - iB[i].xy) - iB[i].z;
        float h = max(iMelt - abs(m - e), 0.0) / iMelt;
        m = min(m, e) - h * h * iMelt * 0.25;
    }
    return m;
}
half4 main(float2 p) {
    // Onda del toque.
    float2 dv = p - iWave.xy; float r = length(dv); float2 dir = dv / max(r, 1.0);
    float q = (r - iWave.z) / (9.0 * iDp); float q2 = q + 2.1;
    float e1 = exp(-q * q) * iWave.w; float e2 = 0.45 * exp(-q2 * q2) * iWave.w;
    float slope = 2.33 * (q * e1 + q2 * e2) * dot(dir, iLight);
    float crest = clamp(0.16 * (e1 + e2) + 0.50 * slope, 0.0, 0.8);

    p += dir * (e1 - e2) * 7.0 * iDp;
    float f = field(p);
    float sh = 0.0;
    if (f > -1.0 && f < 26.0 * iDp) {
        float g = field(p - float2(0.0, 5.0 * iDp));
        sh = 0.20 * exp(-max(g, 0.0) / (7.0 * iDp));
    }
    float inside = 1.0 - smoothstep(-0.8, 0.8, f);
    half4 pane = half4(half3(crest), half(max(crest, sh)));
    if (inside <= 0.0) return pane;

    float2 n = float2(field(p + float2(1.0, 0.0)) - field(p - float2(1.0, 0.0)), field(p + float2(0.0, 1.0)) - field(p - float2(0.0, 1.0)));
    n /= max(length(n), 0.0001);
    float edge = clamp(1.0 + f / iThick, 0.0, 1.0);
    float bend = 1.0 - sqrt(max(1.0 - edge * edge, 0.0));
    float3 N = normalize(float3(n * edge, 0.12 + sqrt(1.0 - edge * edge)));

    // Lente: lo de detrás se ve vuelto hacia el borde contrario. Sin separar los colores: hacía de prisma.
    float2 off = -n * bend * 95.0 * iDp;
    half3 c = soft.eval(p + iAt + off).rgb;
    half lum = dot(c, half3(0.2126, 0.7152, 0.0722));
    c = mix(half3(lum), c, 1.12) + half3(0.07);

    // Reflejo del entorno en el costado: luz casi blanca, más clara hacia la luz, con un resto del fondo.
    half3 film = mix(half3(0.62 + 0.30 * dot(n, iLight)), c, 0.25);
    c = mix(c, film, half(0.22 * edge * edge));
    c *= half(1.0 - 0.22 * smoothstep(0.2, 0.95, dot(N.xy, -iLight)));
    float far = dot(N.xy, -iLight);
    c += half3(0.30 * smoothstep(0.45, 0.85, far) * (1.0 - smoothstep(0.85, 1.0, far)));
    float line = 1.0 - smoothstep(0.0, 2.0 * iDp, -f);
    float face = dot(n, iLight);
    c += half3(line * (0.18 + 0.62 * pow(max(face, 0.0), 2.0) + 0.30 * pow(max(-face, 0.0), 2.0)));
    float3 H = normalize(float3(iLight * 0.80, 1.0));
    float nh = max(dot(N, H), 0.0);
    c += half3(0.85 * smoothstep(0.975, 0.992, nh) + 0.20 * pow(nh, 12.0));
    c += half3(crest);

    half a = half(inside);
    return half4(clamp(c, half3(0.0), half3(1.0)) * a, a) + pane * (1.0 - a);
}
"""
    }
}
