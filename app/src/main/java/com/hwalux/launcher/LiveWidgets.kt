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
        val now = Battery.read(ctx)
        v.setTextViewText(res(ctx, "id", "b_level"), "${now.level} %")
        v.setTextViewText(res(ctx, "id", "b_state"), now.text)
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
    class Now(val level: Int, val charging: Boolean, val text: String)

    fun settings(): Intent = Intent(Intent.ACTION_POWER_USAGE_SUMMARY).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    fun read(ctx: Context, sticky: Intent? = null): Now {
        val i = sticky ?: ctx.applicationContext.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val full = i?.getIntExtra(BatteryManager.EXTRA_SCALE, 100)?.takeIf { it > 0 } ?: 100
        val level = ((i?.getIntExtra(BatteryManager.EXTRA_LEVEL, 0) ?: 0) * 100f / full).roundToInt().coerceIn(0, 100)
        val plugged = (i?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0) != 0
        val status = i?.getIntExtra(BatteryManager.EXTRA_STATUS, 0) ?: 0
        val temp = (i?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) ?: 0) / 10f
        val left = if (plugged) try { ctx.getSystemService(BatteryManager::class.java).computeChargeTimeRemaining() } catch (_: Throwable) { -1L } else -1L
        val text = when {
            status == BatteryManager.BATTERY_STATUS_FULL || plugged && level >= 100 -> L("Carga completa", "Fully charged")
            plugged && left > 0L -> { val m = ceil(left / 60000f).toInt(); if (m >= 60) L("Lista en ${m / 60} h ${m % 60} min", "Full in ${m / 60} h ${m % 60} min") else L("Lista en $m min", "Full in $m min") }
            plugged -> L("Cargando", "Charging")
            level <= 20 -> L("Batería baja", "Low battery")
            temp > 0f -> "${temp.roundToInt()} °C"
            else -> ""
        }
        return Now(level, plugged, text)
    }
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

    /** El escritorio se ha vuelto a dibujar: qué hay detrás, dónde está el widget y cómo se inclina el teléfono. */
    fun feed(soft: Shader, x: Float, y: Float, tx: Float, ty: Float, radius: Float, sharp: Shader? = null, veil: Float = 0f) {
        this.sharp = sharp; this.veil = veil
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
            else -> null
        }

        /** Los otros tamaños con los que se ofrece, además del suyo. */
        fun alsoIn(provider: String): List<Pair<Int, Int>> = when (provider) {
            ClockWidget::class.java.name -> listOf(Pair(4, 1))
            BatteryWidget::class.java.name -> listOf(Pair(2, 1))
            WeatherWidget::class.java.name, MusicWidget::class.java.name -> listOf(Pair(4, 2))
            CalendarWidget::class.java.name -> listOf(Pair(4, 2), Pair(4, 4))
            else -> emptyList()
        }

        /** Muestra para el selector: el mismo dibujo, sobre una luz de ejemplo. */
        /** [sx] × [sy]: en celdas. */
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
            val pic = Picture(); val c = pic.beginRecording(s, h)
            val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { shader = light }
            c.drawRoundRect(0f, 0f, s.toFloat(), h.toFloat(), 30f * v.d, 30f * v.d, p)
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
 * La carga como líquido dentro del cristal: se balancea al inclinar, y al cargar suben burbujas. En una fila (2 × 1) se llena de
 * izquierda a derecha, como una pila, y las burbujas van hacia lo que falta por cargar.
 */
class BatteryView(ctx: Context) : LiveView(ctx) {
    private val shader = RuntimeShader(LIQUID)
    private val fill = Paint().apply { this.shader = this@BatteryView.shader }
    private val big = text(300); private val small = text(500); private val tiny = text(400)
    private val boltPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val bolt = Path()
    private fun text(weight: Int) = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Typeface.create(Typeface.DEFAULT, weight, false) }

    private var now = Battery.Now(0, false, "")
    private var level = -1f
    private var angle = 0f; private var spin = 0f
    private var slosh = 0f
    private val charging: Boolean get() = now.charging && now.level < 100

    /** Tumbado: el líquido avanza de izquierda a derecha. Todo se calcula en su propio eje: [across] de pared a pared, [along] del fondo a lo alto. */
    private val side: Boolean get() = width > height * 1.35f
    private val across: Float get() = (if (side) height else width).toFloat()
    private val along: Float get() = (if (side) width else height).toFloat()

    private val changes = object : BroadcastReceiver() { override fun onReceive(c: Context, i: Intent) = refresh(i) }

    init { setOnClickListener { try { context.startActivity(Battery.settings()) } catch (_: Throwable) { } } }

    fun refresh(i: Intent?) {
        val n = Battery.read(context, i)
        val was = now; now = n
        if (level < 0f) level = n.level / 100f
        // Enchufar o desenchufar agita el líquido.
        if (was.charging != n.charging && was.level > 0) slosh = 1f
        if (was.level != n.level || was.charging != n.charging) wake() else if (was.text != n.text) invalidate()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        try { context.applicationContext.registerReceiver(changes, IntentFilter(Intent.ACTION_BATTERY_CHANGED), Context.RECEIVER_EXPORTED)?.let { refresh(it) } } catch (_: Throwable) { }
    }
    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        try { context.applicationContext.unregisterReceiver(changes) } catch (_: Throwable) { }
    }

    /** Cargando, las burbujas no paran mientras se vea. */
    override val ambient: Boolean get() = charging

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
        val k = rnd.nextFloat(); b.r = (1.7f + 2.9f * k * k) * d * (if (side) 0.85f else 1f)
        b.base = across * (0.13f + 0.74f * rnd.nextFloat()); b.x = b.base
        b.y = along - 9f * d - b.r; b.sway = rnd.nextFloat() * TAU
    }
    private fun flow(dt: Float) {
        if (!seeded && charging && along > 0f) {
            seeded = true
            // Al empezar ya hay algunas de camino, no una fila que sale del fondo.
            for ((i, b) in bubbles.withIndex()) {
                born(b, 0f)
                if (i < N - 2) { b.y -= (b.y - surface(b.x)).coerceAtLeast(0f) * rnd.nextFloat() * 0.8f; b.age = 1f; b.v = speed(b) } else b.wait = rnd.nextFloat() * 2f
            }
        }
        if (!seeded) return
        for (b in bubbles) {
            if (b.wait > 0f) { if (charging) b.wait -= dt; continue }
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
        val goal = (tiltX * (if (side) 0.36f else 0.55f)).coerceIn(-0.5f, 0.5f)
        spin += (90f * (goal - angle) - 3.4f * spin) * dt; angle += spin * dt
        slosh = max(slosh * exp(-1.1f * dt), min(abs(spin) * 0.35f, 1f))
        level += (now.level / 100f - level) * (1f - exp(-3f * dt))
        // En calma las olas son lentas; agitado, como siempre.
        val go = dt * (0.34f + 0.66f * min(slosh * 2.5f, 1f))
        turn(0, 5.2f * go); turn(1, -7.1f * go); turn(2, -4.16f * go); turn(3, 5.68f * go)
        popT[0] += dt; popT[1] += dt
        flow(dt)
        return slosh > 0.012f || abs(spin) > 0.004f || abs(goal - angle) > 0.002f || abs(now.level / 100f - level) > 0.001f ||
            // Al desenchufar, las que quedan terminan de subir.
            !charging && seeded && bubbles.any { it.wait <= 0f }
    }

    /** Lo que se mueve la superficie donde rompió una burbuja. */
    private fun ring(i: Int): Float { val t = popT[i]; return if (t > 0.9f) 0f else 2.3f * d * exp(-4.6f * t) * cos(13f * t) }

    override fun paint(c: Canvas, soft: Shader) {
        val w = width.toFloat(); val h = height.toFloat()
        if (level < 0f) level = now.level / 100f
        shader.setInputShader("soft", soft)
        shader.setFloatUniform("iSize", w, h)
        shader.setFloatUniform("iSide", if (side) 1f else 0f)
        shader.setFloatUniform("iAt", atX, atY)
        shader.setFloatUniform("iDp", d)
        shader.setFloatUniform("iCorner", max(corner - 5f * d, 4f * d))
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
            now.level <= 20 -> { top = 0xFFFF7A5C.toInt(); deep = 0xFFE0243F.toInt() }
            else -> { top = 0xFF5C95FF.toInt(); deep = 0xFF4138EE.toInt() }
        }
        shader.setFloatUniform("iTop", Color.red(top) / 255f, Color.green(top) / 255f, Color.blue(top) / 255f)
        shader.setFloatUniform("iDeep", Color.red(deep) / 255f, Color.green(deep) / 255f, Color.blue(deep) / 255f)
        light(shader)
        c.drawRect(0f, 0f, w, h, fill)
        if (!c.isHardwareAccelerated || width <= 0) { words(c, w, h); return }
        // Las letras llevan sombra difuminada: se preparan una vez y no en cada cuadro.
        if (wroteW != width || wroteH != height || wroteWhite != whiteText || wrote !== now || !label.hasDisplayList()) {
            wroteW = width; wroteH = height; wroteWhite = whiteText; wrote = now
            label.setPosition(0, 0, width, height); label.setUseCompositingLayer(true, null)
            val r = label.beginRecording(); try { words(r, w, h) } finally { label.endRecording() }
        }
        // A píxeles enteros de la pantalla: si no, la capa se vería algo borrosa.
        label.translationX = atX.roundToInt() - atX; label.translationY = atY.roundToInt() - atY
        c.drawRenderNode(label)
    }
    private val label = RenderNode("hg-battery")
    private var wroteW = 0; private var wroteH = 0; private var wroteWhite = false
    private var wrote: Battery.Now? = null

    private fun words(c: Canvas, w: Float, h: Float) {
        val ink = if (whiteText) Color.WHITE else 0xDE141A2E.toInt()
        for (p in arrayOf(big, small, tiny, boltPaint)) {
            p.color = ink
            if (whiteText) p.setShadowLayer(6f * d, 0f, d, 0x59000000) else p.clearShadowLayer()
        }
        val n = now.level.toString()
        if (side) {
            val k = min(min(h / (74f * d), w / (148f * d)), 1.45f)
            val x = 18f * d * k; val top = (h - 41f * d * k) / 2f
            big.textSize = 35f * d * k; tiny.textSize = 12.5f * d * k
            val base = top + 25f * d * k
            c.drawText(n, x - 1.5f * d * k, base, big)
            val nw = big.measureText(n)
            big.textSize = 18f * d * k
            c.drawText("%", x + nw + 1.5f * d * k, base, big)
            if (charging) bolt(c, x + nw + big.measureText("%") + 8f * d * k, base - 19f * d * k, 18f * d * k)
            c.drawText(now.text.ifEmpty { L("Batería", "Battery") }, x, top + 41f * d * k, tiny)
            return
        }
        val k = min(w, h) / (150f * d)
        val x = 20f * d * k
        small.textSize = 14f * d * k; big.textSize = 50f * d * k; tiny.textSize = 13f * d * k
        c.drawText(L("Batería", "Battery"), x, 32f * d * k, small)
        if (charging) bolt(c, w - x - 10f * d * k, 18.5f * d * k, 16f * d * k)
        val mid = h / 2f + 17f * d * k
        c.drawText(n, x - 2f * d * k, mid, big)
        val nw = big.measureText(n)
        big.textSize = 24f * d * k
        c.drawText("%", x + nw + 2f * d * k, mid, big)
        if (now.text.isNotEmpty()) c.drawText(now.text, x, h - 21f * d * k, tiny)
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
        /** Lo que tarda en deshacerse al llegar arriba, en segundos. */
        const val POP = 0.22f
        const val LIQUID = """
uniform shader soft;
uniform float2 iSize;
uniform float iSide;    // 1: se llena de izquierda a derecha
uniform float2 iAt;
uniform float iDp;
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
    float m = 5.0 * iDp;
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

    // Lente: lo de detrás se ve vuelto hacia el borde contrario, con algo de color en los cantos.
    float2 off = -n * bend * 95.0 * iDp;
    half3 c = half3(soft.eval(p + iAt + off * 1.14).r, soft.eval(p + iAt + off).g, soft.eval(p + iAt + off * 0.86).b);
    half lum = dot(c, half3(0.2126, 0.7152, 0.0722));
    c = mix(half3(lum), c, 1.30) + half3(0.07);

    // Brillo de burbuja: los colores dependen del grosor y de hacia dónde mira la superficie.
    half3 film = half3(0.5 + 0.5 * cos(6.2832 * (edge * 1.1 + dot(n, iLight) * 0.30 + float3(0.02, 0.36, 0.68))));
    c = mix(c, film, half(0.34 * edge * edge));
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
