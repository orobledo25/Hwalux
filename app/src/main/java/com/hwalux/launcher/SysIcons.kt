package com.hwalux.launcher

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.wifi.WifiManager
import android.os.BatteryManager
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.telephony.TelephonyManager
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

/**
 * Los iconos de estado de Hwalux: señal, Wi‑Fi, batería y los de los controles. Están dibujados aquí, sin partir de los de Huawei ni de
 * ninguna otra colección. Todos viven en una caja de 24 (la batería, de 34 de ancho) y se escalan a lo que haga falta.
 */
internal class SysIcons {
    enum class Kind { WIFI, BLUE, DATA, MOON, TORCH, RING, VIBRATE, SILENT, ROTATE, LOCKED, PLACE, PLANE, NFC, DARK, HOTSPOT, CAPTURE, RECORD, STOP, POWER, GEAR, SLIDERS, BELL, SPARK, REMOTE }

    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
    private val full = Paint(Paint.ANTI_ALIAS_FLAG)
    private val box = RectF()
    private var tone = 0; private var seen = 1f

    private fun ink(p: Paint, k: Float): Paint { p.color = tone; p.alpha = (255 * seen * k).toInt().coerceIn(0, 255); return p }
    private fun stroke(w: Float, k: Float = 1f): Paint { line.strokeWidth = w; return ink(line, k) }
    private fun Canvas.dot(x: Float, y: Float, r: Float, k: Float = 1f) = drawCircle(x, y, r, ink(full, k))
    private fun Canvas.bow(x: Float, y: Float, r: Float, from: Float, to: Float, w: Float, k: Float = 1f) { box.set(x - r, y - r, x + r, y + r); drawArc(box, from, to - from, false, stroke(w, k)) }
    private fun Canvas.slab(l: Float, t: Float, r: Float, b: Float, q: Float, k: Float = 1f) { box.set(l, t, r, b); drawRoundRect(box, q, q, ink(full, k)) }
    private fun Canvas.way(w: Float, vararg p: Float) { path.rewind(); path.moveTo(p[0], p[1]); for (i in 2 until p.size step 2) path.lineTo(p[i], p[i + 1]); drawPath(path, stroke(w)) }
    private val path = Path()

    private inline fun at(c: Canvas, x: Float, y: Float, size: Float, color: Int, alpha: Float, wide: Float = 24f, draw: (Canvas) -> Unit) {
        if (alpha <= 0.004f) return
        tone = color; seen = alpha.coerceAtMost(1f)
        c.save(); c.translate(x, y); c.scale(size / 24f, size / 24f); c.translate(-wide / 2f, -12f); draw(c); c.restore()
    }

    /** [x], [y]: el centro. [size]: lo que miden los 24 de la caja, en píxeles. */
    fun draw(c: Canvas, k: Kind, x: Float, y: Float, size: Float, color: Int, alpha: Float) = at(c, x, y, size, color, alpha) { paint(it, k) }

    /**
     * El dibujo moviéndose al encender o apagar, cada uno a su manera; [p] de 0 a 1. Todos salen de su postura y acaban en ella, así que
     * se puede empezar en cualquier momento sin que salte.
     */
    fun act(c: Canvas, k: Kind, x: Float, y: Float, size: Float, color: Int, alpha: Float, p: Float) {
        if (p >= 0.999f || p < 0f) { draw(c, k, x, y, size, color, alpha); return }
        at(c, x, y, size, color, alpha) {
            val rest = 1f - p; val turn = PI.toFloat() * p
            when (k) {
                // Se va por donde apunta y entra por el otro lado, sin salirse de su círculo.
                Kind.PLANE -> { rim(it); it.translate(0f, -trip(p)); paint(it, k) }
                Kind.DATA -> { rim(it); it.save(); it.translate(0f, -trip(p)); arrow(it, true); it.restore(); it.translate(0f, trip(p)); arrow(it, false) }
                // Se recoge en el punto y las ondas vuelven a salir de una en una.
                Kind.WIFI -> { it.dot(12f, 18.4f, 1.75f); for (j in 0..2) it.bow(12f, 19.4f, 6.1f + 4f * j, -133f, -47f, 2.15f, wave(p, j)) }
                Kind.NFC -> { it.dot(5f, 12f, 1.8f); for (j in 0..2) it.bow(3f, 12f, 6.6f + 4.4f * j, -40f, 40f, 1.9f, wave(p, j)) }
                Kind.BLUE -> { it.scale(abs(cos(turn)).coerceAtLeast(0.04f), 1f, 12f, 12f); paint(it, k) }
                Kind.RING, Kind.SILENT, Kind.VIBRATE -> { it.rotate(24f * sin(4f * turn) * rest, 12f, if (k == Kind.VIBRATE) 12f else 4f); paint(it, k) }
                Kind.MOON -> { it.rotate(-34f * sin(2f * turn) * rest, 12f, 12f); paint(it, k) }
                Kind.ROTATE -> { it.rotate(-180f * rest, 12f, 12f); paint(it, k) }
                Kind.LOCKED -> { it.save(); it.rotate(-180f * rest, 12f, 12f); paint(it, Kind.ROTATE); it.restore(); it.scale(p, p, 12f, 13f); padlock(it) }
                Kind.DARK -> { it.rotate(-360f * rest, 12f, 12f); paint(it, k) }
                Kind.PLACE -> { it.translate(0f, -9f * abs(sin(2f * turn)) * rest); paint(it, k) }
                Kind.TORCH -> { it.translate(0f, -4.5f * sin(turn)); paint(it, k) }
                // El punto se transforma suavemente en el cuadrado de detener (y al revés) con un pulso sutil del anillo.
                Kind.RECORD, Kind.STOP -> {
                    it.drawCircle(12f, 12f, 9f + 0.65f * sin(turn), stroke(1.8f))
                    val toStop = if (k == Kind.STOP) p else rest
                    val half = 4.75f - 0.75f * toStop
                    val rad = half - (half - 1.5f) * toStop
                    it.slab(12f - half, 12f - half, 12f + half, 12f + half, rad)
                }
                Kind.HOTSPOT -> { it.dot(12f, 13f, 1.8f); it.bow(12f, 13f, 3.9f, -228f, 48f, 1.9f, wave(p, 0)); it.bow(12f, 13f, 8.1f, -228f, 48f, 1.9f, wave(p, 1)) }
                Kind.GEAR -> { it.rotate(-90f * rest, 12f, 12f); paint(it, k) }
                Kind.POWER -> { it.translate(0f, 2.2f * sin(turn)); paint(it, k) }
                Kind.REMOTE -> { it.rotate(14f * sin(2f * turn) * rest, 12f, 16f); paint(it, k) }
                Kind.SPARK -> { it.rotate(90f * rest, 12f, 12f); val s = 1f + 0.14f * sin(turn); it.scale(s, s, 12f, 12f); paint(it, k) }
                else -> paint(it, k)
            }
        }
    }
    /** Cuánto se ha alejado de su sitio: hasta salir del círculo y, desde el lado contrario, de vuelta. */
    private fun trip(p: Float) = if (p < 0.4f) (p / 0.4f).let { it * it } * AWAY else ((1f - p) / 0.6f).let { -it * it } * AWAY
    private fun wave(p: Float, j: Int) = if (p < 0.3f) (1f - p / 0.3f * (1.6f - 0.3f * j)).coerceIn(0f, 1f) else ((p - 0.34f - 0.17f * j) / 0.22f).coerceIn(0f, 1f)
    private val ring = Path().apply { addCircle(12f, 12f, 26f, Path.Direction.CW) }
    private fun rim(c: Canvas) { c.clipPath(ring) }

    /** Las barras de cobertura, de 0 a 4. */
    fun signal(c: Canvas, n: Int, x: Float, y: Float, size: Float, color: Int, alpha: Float) = at(c, x, y, size, color, alpha) {
        for (j in 0..3) { val h = 5.2f + j * 4.1f; val l = 3.6f + j * 4.6f; it.slab(l, 20.4f - h, l + 2.9f, 20.4f, 1.45f, if (j < n) 1f else FAINT) }
    }
    /** El Wi‑Fi, de 0 a 4. */
    fun wifi(c: Canvas, n: Int, x: Float, y: Float, size: Float, color: Int, alpha: Float) = at(c, x, y, size, color, alpha) { waves(it, n) }
    private fun waves(c: Canvas, n: Int) {
        c.dot(12f, 18.4f, 1.75f, if (n > 0) 1f else FAINT)
        for (j in 0..2) c.bow(12f, 19.4f, 6.1f + 4f * j, -133f, -47f, 2.15f, if (n > j + 1) 1f else FAINT)
    }

    // La batería: una píldora llena hasta su nivel, con el número y el rayo calados.
    private var cell = -1
    private val solid = Path(); private val clear = Path()
    private val digits = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 10.6f; typeface = Typeface.create(Typeface.DEFAULT, 700, false) }
    fun battery(c: Canvas, level: Int, charging: Boolean, x: Float, y: Float, size: Float, color: Int, alpha: Float) = at(c, x, y, size, color, alpha, 34f) {
        val key = level * 2 + (if (charging) 1 else 0); if (key != cell) { cell = key; mould(level, charging) }
        it.slab(2f, 5f, 29f, 19f, 4.6f, 0.26f); it.slab(30.2f, 9.6f, 32f, 14.4f, 0.9f, if (level >= 100) 1f else 0.38f)
        it.drawPath(solid, ink(full, 1f)); it.drawPath(clear, ink(full, 1f))
    }
    private fun mould(level: Int, charging: Boolean) {
        val s = level.toString(); val wide = digits.measureText(s); val mid = 15.5f - (if (charging) 2.6f else 0f); val left = mid - wide / 2f
        var lim = 2f + 27f * level / 100f
        // El corte del nivel cae entre dos cifras y nunca por medio de una.
        if (level < 100 && lim > left - 0.5f && lim < left + wide + 0.5f) {
            var best = left - 0.5f
            for (n in 1..s.length) { val e = left + digits.measureText(s, 0, n) + (if (n == s.length) 0.5f else 0f); if (abs(e - lim) < abs(best - lim)) best = e }
            lim = best
        }
        val text = Path(); digits.getTextPath(s, 0, s.length, left, 15.8f, text)
        if (charging) text.addPath(bolt(left + wide + 3.6f, 12f, 0.98f))
        val body = Path().apply { addRoundRect(2f, 5f, 29f, 19f, 4.6f, 4.6f, Path.Direction.CW) }
        val cut = Path().apply { addRect(0f, 0f, lim, 24f, Path.Direction.CW) }
        solid.rewind(); solid.op(body, cut, Path.Op.INTERSECT)
        clear.rewind(); clear.op(text, solid, Path.Op.DIFFERENCE)
        solid.op(text, Path.Op.DIFFERENCE)
    }
    private fun bolt(x: Float, y: Float, z: Float) = Path().apply {
        moveTo(x + 0.9f * z, y - 4.6f * z); lineTo(x - 3.1f * z, y + 0.7f * z); lineTo(x - 0.3f * z, y + 0.7f * z)
        lineTo(x - 0.9f * z, y + 4.6f * z); lineTo(x + 3.1f * z, y - 0.7f * z); lineTo(x + 0.3f * z, y - 0.7f * z); close()
    }

    private fun shape(make: Path.() -> Unit) = lazy(LazyThreadSafetyMode.NONE) { Path().apply(make) }
    private fun Path.less(make: Path.() -> Unit) { op(Path().apply(make), Path.Op.DIFFERENCE) }
    private val moon by shape { addCircle(12f, 12f, 8.6f, Path.Direction.CW); less { addCircle(16.4f, 8.4f, 7.2f, Path.Direction.CW) } }
    private val pin by shape {
        addCircle(12f, 9.8f, 7f, Path.Direction.CW)
        op(Path().apply { moveTo(5.9f, 13.2f); cubicTo(7.4f, 16.4f, 9.6f, 19f, 11.1f, 20.8f); quadTo(12f, 21.7f, 12.9f, 20.8f); cubicTo(14.4f, 19f, 16.6f, 16.4f, 18.1f, 13.2f); close() }, Path.Op.UNION)
        less { addCircle(12f, 9.8f, 2.7f, Path.Direction.CW) }
    }
    private val plane by shape {
        moveTo(12f, 2.6f); cubicTo(13.2f, 2.6f, 13.7f, 3.9f, 13.7f, 5.2f); lineTo(13.7f, 9f); lineTo(21.2f, 13.9f); lineTo(21.2f, 16f); lineTo(13.7f, 13.7f)
        lineTo(13.7f, 18f); lineTo(16f, 19.8f); lineTo(16f, 21.4f); lineTo(12f, 20.3f); lineTo(8f, 21.4f); lineTo(8f, 19.8f); lineTo(10.3f, 18f)
        lineTo(10.3f, 13.7f); lineTo(2.8f, 16f); lineTo(2.8f, 13.9f); lineTo(10.3f, 9f); lineTo(10.3f, 5.2f); cubicTo(10.3f, 3.9f, 10.8f, 2.6f, 12f, 2.6f); close()
    }
    private val phone by shape { addRoundRect(7.4f, 3.6f, 16.6f, 20.4f, 2.6f, 2.6f, Path.Direction.CW); less { addRoundRect(9.1f, 5.3f, 14.9f, 18.7f, 1.2f, 1.2f, Path.Direction.CW) } }
    private val lamp by shape {
        addRoundRect(6.6f, 2.8f, 17.4f, 6.2f, 1.2f, 1.2f, Path.Direction.CW)
        op(Path().apply { moveTo(6.6f, 7.5f); lineTo(17.4f, 7.5f); cubicTo(17.4f, 10f, 15.2f, 10.8f, 15.2f, 12.6f); lineTo(15.2f, 19.6f); quadTo(15.2f, 21.2f, 13.6f, 21.2f); lineTo(10.4f, 21.2f); quadTo(8.8f, 21.2f, 8.8f, 19.6f); lineTo(8.8f, 12.6f); cubicTo(8.8f, 10.8f, 6.6f, 10f, 6.6f, 7.5f); close() }, Path.Op.UNION)
        less { addRoundRect(10.9f, 12f, 13.1f, 16.2f, 1.1f, 1.1f, Path.Direction.CW) }
    }
    private val gear by shape {
        val n = 8
        for (i in 0 until n * 4) {
            val a = (i - 0.5f) * 6.2832f / (n * 4); val r = if (i % 4 < 2) 9.4f else 7.2f
            if (i == 0) moveTo(12f + r * cos(a), 12f + r * sin(a)) else lineTo(12f + r * cos(a), 12f + r * sin(a))
        }
        close(); less { addCircle(12f, 12f, 3.1f, Path.Direction.CW) }
    }
    private val half by shape { addCircle(12f, 12f, 8.8f, Path.Direction.CW); less { addArc(5.1f, 5.1f, 18.9f, 18.9f, -90f, 180f); close() } }
    private val spark by shape {
        moveTo(12f, 2.8f); cubicTo(12.9f, 8.7f, 15.3f, 11.1f, 21.2f, 12f); cubicTo(15.3f, 12.9f, 12.9f, 15.3f, 12f, 21.2f)
        cubicTo(11.1f, 15.3f, 8.7f, 12.9f, 2.8f, 12f); cubicTo(8.7f, 11.1f, 11.1f, 8.7f, 12f, 2.8f); close()
    }
    private val dome by shape { moveTo(4.8f, 16.8f); quadTo(6.4f, 15f, 6.4f, 12.6f); lineTo(6.4f, 10.2f); cubicTo(6.4f, 2.8f, 17.6f, 2.8f, 17.6f, 10.2f); lineTo(17.6f, 12.6f); quadTo(17.6f, 15f, 19.2f, 16.8f); close() }

    private fun arrow(c: Canvas, up: Boolean) = if (up) c.way(2.1f, 5f, 8.2f, 8.4f, 4.4f, 8.4f, 19.4f) else c.way(2.1f, 19f, 15.8f, 15.6f, 19.6f, 15.6f, 4.6f)
    private fun padlock(c: Canvas) { c.slab(8.6f, 11.2f, 15.4f, 16.2f, 1.3f); c.bow(12f, 10.8f, 2.1f, -180f, 0f, 1.5f) }
    private fun paint(c: Canvas, k: Kind) {
        when (k) {
            Kind.WIFI -> waves(c, 4)
            Kind.BLUE -> c.way(1.8f, 6.8f, 8f, 17f, 16f, 12f, 20.4f, 12f, 3.6f, 17f, 8f, 6.8f, 16f)
            Kind.DATA -> { arrow(c, true); arrow(c, false) }
            Kind.MOON -> c.drawPath(moon, ink(full, 1f))
            Kind.TORCH -> c.drawPath(lamp, ink(full, 1f))
            Kind.RING, Kind.BELL -> { c.drawPath(dome, stroke(1.8f)); c.bow(12f, 17.6f, 2.5f, 25f, 155f, 1.8f) }
            Kind.SILENT -> { c.drawPath(dome, stroke(1.8f)); c.bow(12f, 17.6f, 2.5f, 25f, 155f, 1.8f); c.way(1.9f, 4f, 4f, 19.6f, 21.4f) }
            Kind.VIBRATE -> { c.drawPath(phone, ink(full, 1f)); for (s in intArrayOf(-1, 1)) { c.way(1.8f, 12f + 7.4f * s, 8.4f, 12f + 7.4f * s, 15.6f); c.way(1.8f, 12f + 10.1f * s, 10.4f, 12f + 10.1f * s, 13.6f) } }
            Kind.ROTATE, Kind.LOCKED -> {
                c.bow(12f, 12f, 8.8f, 200f, 338f, 1.8f); c.bow(12f, 12f, 8.8f, 20f, 158f, 1.8f)
                c.way(1.8f, 20.9f, 5.2f, 20.4f, 9.2f, 16.6f, 8.2f); c.way(1.8f, 3.1f, 18.8f, 3.6f, 14.8f, 7.4f, 15.8f)
                if (k == Kind.LOCKED) padlock(c)
            }
            Kind.PLACE -> c.drawPath(pin, ink(full, 1f))
            Kind.PLANE -> c.drawPath(plane, ink(full, 1f))
            Kind.NFC -> { c.dot(5f, 12f, 1.8f); for (i in 0..2) c.bow(3f, 12f, 6.6f + 4.4f * i, -40f, 40f, 1.9f) }
            Kind.DARK -> c.drawPath(half, ink(full, 1f))
            Kind.HOTSPOT -> { c.bow(12f, 13f, 3.9f, -228f, 48f, 1.9f); c.bow(12f, 13f, 8.1f, -228f, 48f, 1.9f); c.dot(12f, 13f, 1.8f) }
            Kind.CAPTURE -> {
                for (sx in intArrayOf(-1, 1)) for (sy in intArrayOf(-1, 1)) {
                    path.rewind(); path.moveTo(12f + 8.2f * sx, 12f + 4.2f * sy); path.lineTo(12f + 8.2f * sx, 12f + 5.6f * sy); path.quadTo(12f + 8.2f * sx, 12f + 8.2f * sy, 12f + 5.6f * sx, 12f + 8.2f * sy); path.lineTo(12f + 4.2f * sx, 12f + 8.2f * sy)
                    c.drawPath(path, stroke(1.9f))
                }
                c.dot(12f, 12f, 3.2f)
            }
            Kind.RECORD, Kind.STOP -> {
                c.drawCircle(12f, 12f, 9f, stroke(1.8f))
                if (k == Kind.STOP) c.slab(8f, 8f, 16f, 16f, 1.5f) else c.dot(12f, 12f, 4.75f)
            }
            Kind.POWER -> { c.slab(5.4f, 10.6f, 18.6f, 20.4f, 2.8f); c.bow(12f, 9.8f, 4.1f, -180f, 0f, 1.9f) }
            Kind.GEAR -> c.drawPath(gear, ink(full, 1f))
            Kind.SLIDERS -> { c.way(1.9f, 4f, 8f, 20f, 8f); c.way(1.9f, 4f, 16f, 20f, 16f); c.dot(15f, 8f, 3f); c.dot(9f, 16f, 3f) }
            Kind.SPARK -> c.drawPath(spark, ink(full, 1f))
            Kind.REMOTE -> {
                box.set(7.3f, 2.6f, 16.7f, 21.4f); c.drawRoundRect(box, 3.6f, 3.6f, stroke(1.8f)); c.dot(12f, 7.4f, 1.9f)
                for (x in floatArrayOf(10.2f, 13.8f)) for (y in floatArrayOf(12.9f, 16.7f)) c.dot(x, y, 1.05f)
            }
        }
    }

    private companion object { const val FAINT = 0.31f; const val AWAY = 37f }
}

/**
 * Cobertura, Wi‑Fi y batería, para pintarlas. Solo pregunta mientras se enseñan, y no lee el nombre de la red ni la operadora: para eso
 * Android pide la ubicación y aquí no hace falta.
 */
internal class PhoneState(ctx: Context, private val changed: () -> Unit) {
    private val app = ctx.applicationContext
    var signal = 0; private set
    var wifi = -1; private set
    var plane = false; private set
    var level = 0; private set
    var charging = false; private set
    private val main = Handler(Looper.getMainLooper())
    private var on = false
    private val power = object : BroadcastReceiver() { override fun onReceive(c: Context, i: Intent) { charge(i) } }
    /** La cobertura no avisa sin pedir más permisos: se mira cada poco, y solo con esto a la vista. */
    private val look = object : Runnable { override fun run() { if (on) { Ears.run { read() }; main.postDelayed(this, EVERY) } } }

    fun start() {
        if (on) return
        on = true; Ears.run { val i = app.registerReceiver(power, IntentFilter(Intent.ACTION_BATTERY_CHANGED), Context.RECEIVER_EXPORTED); main.post { if (i != null) charge(i) } }
        look.run()
    }
    fun stop() { if (!on) return; on = false; main.removeCallbacks(look); Ears.off(app, power) }

    private fun charge(i: Intent) {
        val scale = i.getIntExtra(BatteryManager.EXTRA_SCALE, 100).coerceAtLeast(1); val l = (i.getIntExtra(BatteryManager.EXTRA_LEVEL, 0) * 100f / scale + 0.5f).toInt().coerceIn(0, 100)
        val g = i.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0
        if (l != level || g != charging) { level = l; charging = g; changed() }
    }
    private fun read() {
        val s = try { app.getSystemService(TelephonyManager::class.java).signalStrength?.level ?: 0 } catch (_: Throwable) { 0 }
        val w = try {
            val m = app.getSystemService(ConnectivityManager::class.java); val n = m.getNetworkCapabilities(m.activeNetwork)
            if (n?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) != true) -1
            else if (n.signalStrength == NetworkCapabilities.SIGNAL_STRENGTH_UNSPECIFIED) 4
            else { val wm = app.getSystemService(WifiManager::class.java); (wm.calculateSignalLevel(n.signalStrength) * 4f / wm.maxSignalLevel.coerceAtLeast(1) + 0.5f).toInt().coerceIn(1, 4) }
        } catch (_: Throwable) { -1 }
        val p = Settings.Global.getInt(app.contentResolver, Settings.Global.AIRPLANE_MODE_ON, 0) != 0
        main.post { if (s != signal || w != wifi || p != plane) { signal = s; wifi = w; plane = p; changed() } }
    }

    /** Los tres seguidos, acabando en [right]. Devuelve dónde empiezan. */
    fun draw(c: Canvas, icons: SysIcons, right: Float, y: Float, size: Float, color: Int, alpha: Float): Float {
        var x = right - size * 34f / 24f
        icons.battery(c, level, charging, x + size * 17f / 24f, y, size, color, alpha)
        val step = size * 0.96f; x -= size * 0.16f
        if (plane) icons.draw(c, SysIcons.Kind.PLANE, x - step / 2f, y, size * 0.86f, color, alpha) else icons.signal(c, signal, x - step / 2f, y, size * 0.86f, color, alpha)
        x -= step
        if (wifi >= 0) { icons.wifi(c, wifi, x - step / 2f, y, size * 0.94f, color, alpha); x -= step }
        return x
    }
    private companion object { const val EVERY = 6000L }
}
