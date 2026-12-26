package com.hwalux.launcher

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.database.ContentObserver
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Brillo y volumen: dos barras de cristal, de pie en medio del panel. Se arrastra desde cualquier punto, sin saltar hasta el dedo; la que se toca se
 * hincha un poco y, al pasarse del final, se estira como una gota. En la muestra ([live] = false) no cambian nada del teléfono.
 */
internal class Levels(private val ctx: Context, private val d: Float, private val dark: Boolean, private val live: Boolean, private val ask: () -> Unit, private val redraw: () -> Unit) {
    private inner class Bar {
        val box = RectF()
        /** Lo que vale y lo que se enseña: al cambiarlo desde fuera (las teclas) llega deslizándose. */
        var value = 0f
        var shown = 0f
        var swell = 0f
        var over = 0f
        var touched = 0L
        val dust = Stardust(d, dark)
        val slide = Spring { v -> shown = v; redraw() }
        val puff = Spring { v -> swell = v; redraw() }
        val back = Spring { v -> over = v; redraw() }
        fun set(v: Float, glide: Boolean) {
            value = v
            if (glide && abs(v - shown) > 0.002f) slide.start(shown, v, 0f, 0.28f, 1f, 0.001f) else { slide.cancel(); shown = v; redraw() }
        }
        fun stop() { slide.cancel(); puff.cancel(); back.cancel(); dust.clear() }
    }
    private val light = Bar()
    private val sound = Bar()
    private val audio = ctx.getSystemService(AudioManager::class.java)
    private val steps = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
    private val main = Handler(Looper.getMainLooper())

    /** Más transparente que las tarjetas: aquí no hay texto que leer encima. Sin colores en el borde. */
    private val glass = GlassMaterial(GlassMaterial.ONE).apply { tint = if (dark) 0.05f else 0.09f; dim = if (dark) 0.20f else 0f; refractPx = 36f * d; bezelPx = 24f * d; chroma = 0.02f; shadow = 0.55f }
    private val pane = Paint(Paint.ANTI_ALIAS_FLAG)
    /** Lo de detrás casi nítido, y cuánto se ha destapado la pantalla. */
    private var sharp: Shader? = null
    private var bared = 0f
    private fun crystal(c: Canvas, round: Float, back: Shader, alpha: Float) {
        glass.clear(); glass.add(r, round)
        pane.shader = glass.paintShader(back, 0f, 0f); pane.alpha = (255 * alpha).toInt(); val m = CardGlass.ROOM * d
        c.drawRect(r.left - m, r.top - m, r.right + m, r.bottom + m, pane)
    }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val ink = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND; strokeWidth = 1.8f * d }
    private val clip = Path(); private val horn = Path(); private val r = RectF(); private val arc = RectF()

    // ---------------- Valores del teléfono ----------------

    private val watch = object : ContentObserver(main) { override fun onChange(self: Boolean) { val a = autoOn(); if (a != auto) { auto = a; redraw() }; read(light) } }
    private val keys = object : BroadcastReceiver() { override fun onReceive(c: Context, i: Intent) { read(sound) } }
    private var on = false
    /** El brillo automático. EMUI no atiende el valor que se escribe mientras está activo. */
    private var auto = false
    private fun autoOn() = live && Settings.System.getInt(ctx.contentResolver, Settings.System.SCREEN_BRIGHTNESS_MODE, 0) == Settings.System.SCREEN_BRIGHTNESS_MODE_AUTOMATIC
    fun start() {
        auto = autoOn()
        light.set(if (live) bright() else 0.62f, false); sound.set(if (live) loud() else 0.4f, false)
        if (!live || on) return
        on = true
        ctx.contentResolver.registerContentObserver(Settings.System.getUriFor(Settings.System.SCREEN_BRIGHTNESS), false, watch)
        ctx.contentResolver.registerContentObserver(Settings.System.getUriFor(Settings.System.SCREEN_BRIGHTNESS_MODE), false, watch)
        ctx.registerReceiver(keys, IntentFilter("android.media.VOLUME_CHANGED_ACTION"), Context.RECEIVER_NOT_EXPORTED)
    }
    /** Van a salir: lo que cambió mientras estaban guardadas no cuenta como subida. */
    fun fresh() { light.dust.clear(); sound.dust.clear() }
    fun stop() {
        light.stop(); sound.stop(); held = null
        if (!on) return
        on = false
        ctx.contentResolver.unregisterContentObserver(watch)
        try { ctx.unregisterReceiver(keys) } catch (_: Throwable) { }
    }
    private fun read(b: Bar) {
        // Lo que acaba de poner el dedo vuelve como aviso, con algo de retraso y redondeado: movería la barra sola.
        if (b === held || SystemClock.uptimeMillis() - b.touched < 700L) return
        b.set(if (b === light) bright() else loud(), true)
    }
    private fun loud() = audio.getStreamVolume(AudioManager.STREAM_MUSIC) / steps.toFloat()
    private fun bright(): Float = eye((Settings.System.getInt(ctx.contentResolver, Settings.System.SCREEN_BRIGHTNESS, 128) - LEAST) / (255f - LEAST))

    /** El brillo que se ve no crece como el número: la misma curva que usa Android en su deslizador, y su vuelta. */
    private fun eye(x: Float): Float { val n = x.coerceIn(0f, 1f) * 12f; return (if (n <= 1f) sqrt(n) * 0.5f else 0.17883277f * ln(n - 0.28466892f) + 0.55991073f).coerceIn(0f, 1f) }
    private fun lamp(v: Float): Float = ((if (v <= 0.5f) (v / 0.5f) * (v / 0.5f) else exp((v - 0.55991073f) / 0.17883277f) + 0.28466892f) / 12f).coerceIn(0f, 1f)

    /** Escribirlo es una llamada al sistema: fuera del hilo que dibuja, y solo el último valor. */
    private val want = AtomicInteger(-1); private var lastLight = -1; private var lastSound = -1
    private fun apply(b: Bar) {
        if (!live) return
        b.touched = SystemClock.uptimeMillis()
        if (b === light) {
            val v = (LEAST + lamp(b.value) * (255f - LEAST)).roundToInt(); if (v == lastLight) return
            lastLight = v
            if (auto) { auto = false; work.execute { pause(ctx) } }
            if (want.getAndSet(v) < 0) work.execute { val x = want.getAndSet(-1); if (x >= 0) try { Settings.System.putInt(ctx.contentResolver, Settings.System.SCREEN_BRIGHTNESS, x) } catch (_: Throwable) { } }
        } else {
            val v = (b.value * steps).roundToInt(); if (v == lastSound) return
            lastSound = v
            work.execute { try { audio.setStreamVolume(AudioManager.STREAM_MUSIC, v, 0) } catch (_: Throwable) { } }
        }
    }

    // ---------------- Toque ----------------

    private var held: Bar? = null
    private var from = 0f
    private var end = false
    /** Dónde cayó el dedo y si llegó a arrastrar: un toque en la «A» no mueve el brillo. */
    private var at = 0f; private var moved = false
    val holding: Boolean get() = held != null
    /** El dedo cae en una barra: se hincha ya, aunque aún no se sepa si va a arrastrar. */
    fun grab(x: Float, y: Float): Boolean {
        val b = if (light.box.contains(x, y)) light else if (sound.box.contains(x, y)) sound else return false
        if (b === light && live && !Settings.System.canWrite(ctx)) { blocked = true; return true }
        b.slide.cancel(); b.back.cancel(); held = b; chosen = b; from = b.shown; end = false; at = y; moved = false; lastLight = -1; lastSound = -1
        b.puff.start(b.swell, 1f, 0f, 0.26f, 0.7f, 0.004f)
        return true
    }
    /** Android pide su propio permiso para tocar el brillo: se abre su pantalla al soltar. */
    private var blocked = false
    /** Devuelve si toca dar un golpecito: al llegar a un extremo. */
    fun move(up: Float): Boolean {
        val b = held ?: return false
        moved = true
        val long = b.box.height().coerceAtLeast(1f)
        val to = from + up / long
        val past = (if (to > 1f) to - 1f else if (to < 0f) to else 0f) * long
        b.over = past / (1f + abs(past) / (26f * d)) * 0.5f
        b.value = to.coerceIn(0f, 1f); b.shown = b.value
        apply(b); redraw()
        val edge = b.value == 0f || b.value == 1f
        return (edge && !end).also { end = edge }
    }
    /** Devuelve si se cambió el brillo automático. */
    fun release(done: Boolean): Boolean {
        if (blocked) { blocked = false; if (done) ask() }
        val b = held ?: return false
        held = null; b.touched = SystemClock.uptimeMillis()
        val chose = b === light && live && done && !moved && at < b.box.top + 48f * d
        if (chose) { val to = !auto; auto = to; work.execute { choose(ctx, to) } }
        // El volumen va por pasos: al soltar, la barra se posa en el suyo.
        if (b === sound) b.set((b.value * steps).roundToInt() / steps.toFloat(), true)
        b.puff.start(b.swell, 0f, 0f, 0.34f, 0.62f, 0.004f)
        if (b.over != 0f) b.back.start(b.over, 0f, 0f, 0.34f, 0.5f, 0.2f)
        return chose
    }

    // ---------------- Dibujo ----------------

    /** La última que se tocó: al moverla se queda sola. */
    private var chosen = light
    /** [solo], de 0 a 1: la elegida va al centro y se ensancha; la otra se aparta y desaparece. */
    fun draw(c: Canvas, w: Int, bottom: Float, soft: Shader, alpha: Float, solo: Float, near: Shader?) {
        val s = solo.coerceIn(0f, 1f); sharp = if (s > 0f) near else null; bared = s; val other = if (chosen === light) sound else light
        val apart = (WIDE + 18f) / 2f * d * (if (chosen === light) -1f else 1f)
        seat(chosen, w / 2f + apart * (1f - s), (WIDE + (ALONE - WIDE) * s) * d, bottom)
        val left = (1f - 1.7f * s).coerceIn(0f, 1f); val far = w / 2f - apart * (1f + 0.5f * s)
        seat(other, far, WIDE * d * (0.8f + 0.2f * left), bottom)
        if (alpha > 0f) { if (left > 0f) bar(c, other, soft, alpha * left); bar(c, chosen, soft, alpha) }
        // Escondida no se puede tocar.
        if (left < 1f) other.box.setEmpty()
    }
    private fun seat(b: Bar, x: Float, wide: Float, bottom: Float) = b.box.set(x - wide / 2f, bottom - HIGH * d, x + wide / 2f, bottom)
    private fun bar(c: Canvas, b: Bar, soft: Shader, alpha: Float) {
        r.set(b.box); val k = b.swell
        r.inset(-4f * d * k, -5f * d * k)
        // Estirada por un extremo, se adelgaza un poco: es la misma gota.
        if (b.over > 0f) r.top -= b.over else r.bottom -= b.over
        r.inset(abs(b.over) * 0.12f, 0f)
        val round = r.width() / 2f
        val s = sharp
        if (s == null || bared < 0.999f) crystal(c, round, soft, alpha)
        if (s != null) crystal(c, round, s, alpha * bared)
        val y = r.bottom - r.height() * b.shown
        c.save(); clip.rewind(); clip.addRoundRect(r, round, round, Path.Direction.CW); c.clipPath(clip)
        // Lo vacío, apenas más oscuro: así el nivel se distingue también sobre una pantalla blanca.
        fill.color = 0xFF0A1440.toInt(); fill.alpha = ((if (dark) 0.14f else 0.10f) * 255 * alpha).toInt(); c.drawRect(r, fill)
        fill.color = Color.WHITE; fill.alpha = (((if (dark) 0.24f else 0.40f) + 0.08f * k) * 255 * alpha).toInt()
        // El relleno acaba redondo, como la barra; casi vacío, asoma desde abajo.
        if (b.shown > 0.002f) c.drawRoundRect(r.left, y, r.right, maxOf(r.bottom, y + r.width()), round, round, fill)
        // El destello avanza a lo largo de la barra: se dibuja tumbado y se gira.
        c.save(); c.translate(r.left, r.bottom); c.rotate(-90f); lying.set(0f, 0f, r.height(), r.width())
        if (b.dust.draw(c, lying, r.bottom - y, alpha)) redraw()
        c.restore()
        // La raya del frente: por ahí se ve hasta dónde llega, y crece bajo el dedo.
        val wide = (9f + 4f * k) * d; val mid = y + 9f * d
        // Junto a la «A» se esconde: una encima de otra no se entienden.
        val near = if (b === light) ((abs(mid - (r.top + 26f * d)) / d - 13f) / 8f).coerceIn(0f, 1f) else 1f
        fill.alpha = ((0.55f + 0.45f * k) * 255 * alpha * near).toInt()
        if (b.shown > 0.34f) c.drawRoundRect(r.centerX() - wide, mid - 1.5f * d, r.centerX() + wide, mid + 1.5f * d, 1.5f * d, 1.5f * d, fill)
        puffy(c, k, alpha)
        c.restore()
        ink.color = if (dark) Color.WHITE else 0xFF141A2E.toInt(); ink.alpha = (240 * alpha).toInt()
        val x = r.centerX(); val low = r.bottom - 30f * d
        c.save(); c.scale(1.25f, 1.25f, x, low)
        if (b === light) sun(c, x, low, b.shown) else speaker(c, x - 0.6f * d, low, b.shown)
        c.restore()
        if (b === light) letter(c, x, r.top + 26f * d, alpha)
    }
    private val lying = RectF()
    /** El volumen: luz por la izquierda, sombra por la derecha y un brillo en lo alto, como un globo de cristal. Medidas de 0 a 1 que estira el lienzo: no se crea nada por cuadro. */
    private val body = Paint(Paint.ANTI_ALIAS_FLAG or Paint.DITHER_FLAG).apply { shader = LinearGradient(0f, 0f, 1f, 0f, intArrayOf(0x52FFFFFF, 0x0AFFFFFF, 0x00000000, 0x1E000820), floatArrayOf(0f, 0.20f, 0.72f, 1f), Shader.TileMode.CLAMP) }
    private val base = Paint(Paint.ANTI_ALIAS_FLAG or Paint.DITHER_FLAG).apply { shader = LinearGradient(0f, 0f, 0f, 1f, intArrayOf(0x00000000, 0x00000000, 0x1A000820), floatArrayOf(0f, 0.72f, 1f), Shader.TileMode.CLAMP) }
    private val shine = Paint(Paint.ANTI_ALIAS_FLAG or Paint.DITHER_FLAG).apply { shader = LinearGradient(0f, 0f, 0f, 1f, 0x6EFFFFFF, 0x00FFFFFF, Shader.TileMode.CLAMP) }
    private fun puffy(c: Canvas, k: Float, alpha: Float) {
        val a = (255 * alpha * (0.85f + 0.15f * k)).toInt(); body.alpha = a; base.alpha = a; shine.alpha = a
        c.save(); c.translate(r.left, r.top); c.scale(r.width(), r.height()); c.drawRect(0f, 0f, 1f, 1f, body); c.drawRect(0f, 0f, 1f, 1f, base); c.restore()
        // Redondo por arriba, como la barra, y se apaga antes de acabar: sin borde.
        val wide = r.width() - 8f * d; val high = wide * 0.62f
        c.save(); c.translate(r.left + 4f * d, r.top + 3.5f * d); c.scale(high, high); val p = wide / high; c.drawRoundRect(0f, 0f, p, p * 1.4f, p / 2f, p / 2f, shine); c.restore()
    }
    /** La «A» del brillo automático: llena si está activo. */
    private val auto1 = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 11.5f * d; textAlign = Paint.Align.CENTER; typeface = Typeface.create(Typeface.DEFAULT, 700, false) }
    private fun letter(c: Canvas, x: Float, y: Float, alpha: Float) {
        val tone = if (dark) Color.WHITE else 0xFF141A2E.toInt()
        if (auto) { fill.color = tone; fill.alpha = (225 * alpha).toInt(); c.drawCircle(x, y, 9f * d, fill) }
        auto1.color = if (!auto) tone else if (dark) 0xFF1B2350.toInt() else Color.WHITE; auto1.alpha = ((if (auto) 255 else 150) * alpha).toInt()
        c.drawText("A", x, y + 4.1f * d, auto1)
    }
    private fun sun(c: Canvas, x: Float, y: Float, v: Float) {
        ink.style = Paint.Style.FILL; c.drawCircle(x, y, (3.4f + 0.9f * v) * d, ink)
        ink.style = Paint.Style.STROKE
        val a = (6.6f + 0.5f * v) * d; val e = a + (0.6f + 2.2f * v) * d
        for (i in 0 until 8) { val t = i * 0.785398f; val s = kotlin.math.sin(t); val o = kotlin.math.cos(t); c.drawLine(x + a * o, y + a * s, x + e * o, y + e * s, ink) }
    }
    private fun speaker(c: Canvas, x: Float, y: Float, v: Float) {
        ink.style = Paint.Style.FILL_AND_STROKE
        horn.rewind(); horn.moveTo(x - 7f * d, y - 2.4f * d); horn.lineTo(x - 4f * d, y - 2.4f * d); horn.lineTo(x - 0.4f * d, y - 5.6f * d)
        horn.lineTo(x - 0.4f * d, y + 5.6f * d); horn.lineTo(x - 4f * d, y + 2.4f * d); horn.lineTo(x - 7f * d, y + 2.4f * d); horn.close()
        c.drawPath(horn, ink)
        ink.style = Paint.Style.STROKE
        if (v <= 0.001f) { c.drawLine(x + 3.6f * d, y - 2.6f * d, x + 8.8f * d, y + 2.6f * d, ink); c.drawLine(x + 8.8f * d, y - 2.6f * d, x + 3.6f * d, y + 2.6f * d, ink); return }
        // Las ondas salen de una en una según sube.
        val full = ink.alpha
        for (i in 0..1) {
            val q = ((v - 0.45f * i) / 0.2f).coerceIn(0f, 1f); if (q <= 0f) continue
            val e = (4.6f + 4f * i) * d; ink.alpha = (full * q).toInt()
            arc.set(x - e + 0.6f * d, y - e, x + e + 0.6f * d, y + e); c.drawArc(arc, -42f, 84f, false, ink)
        }
        ink.alpha = full
    }

    companion object {
        /** Alto de las barras, en dp. */
        const val HIGH = 176f
        /** Ancho de cada una, en dp. */
        private const val WIDE = 64f
        /** Y de la que se está moviendo, sola en el centro. */
        private const val ALONE = 84f
        private const val PAUSED = "bright_auto_paused"
        private fun prefs(c: Context) = c.getSharedPreferences(HomeSettings.FILE, Context.MODE_PRIVATE)
        private fun mode(c: Context, auto: Boolean) { try { Settings.System.putInt(c.contentResolver, Settings.System.SCREEN_BRIGHTNESS_MODE, if (auto) 1 else 0) } catch (_: Throwable) { } }
        /** Se movió la barra con el automático activo: se pausa, y vuelve solo al apagar la pantalla. */
        private fun pause(c: Context) { prefs(c).edit().putBoolean(PAUSED, true).apply(); mode(c, false) }
        /** La persona tocó la «A»: es su decisión y ya no se cambia sola. */
        private fun choose(c: Context, auto: Boolean) { prefs(c).edit().remove(PAUSED).apply(); mode(c, auto) }
        fun giveBack(c: Context) { if (prefs(c).getBoolean(PAUSED, false)) work.execute { choose(c, true) } }
        private const val LEAST = 2f
        private val work = Executors.newSingleThreadExecutor()
    }
}
