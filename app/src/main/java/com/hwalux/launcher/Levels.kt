package com.hwalux.launcher

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.database.ContentObserver
import android.graphics.Canvas
import android.graphics.Color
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
        val dust = Stardust(d, dark, Palettes.panelColors(ctx))
        val slide = Spring { v -> shown = v; redraw() }
        val puff = Spring { v -> swell = v; redraw() }
        val back = Spring { v -> over = v; redraw() }
        fun set(v: Float, glide: Boolean) {
            value = v
            if (glide && abs(v - shown) > 0.002f) slide.start(shown, v, slide.speed, 0.22f, 1f, 0.001f) else { slide.cancel(); shown = v; redraw() }
        }
        fun stop() { slide.cancel(); puff.cancel(); back.cancel(); dust.clear() }
    }
    private val light = Bar()
    private val sound = Bar()
    private val audio = ctx.getSystemService(AudioManager::class.java)
    /** Qué volumen mueve la barra: el de la música o, durante una llamada, el de la llamada. */
    private var lane = AudioManager.STREAM_MUSIC
    private var steps = audio.getStreamMaxVolume(lane).coerceAtLeast(1); private var least = 0
    private var call = false
    fun lane(stream: Int, calling: Boolean) {
        call = calling; if (stream == lane) return
        lane = stream; steps = audio.getStreamMaxVolume(stream).coerceAtLeast(1); least = audio.getStreamMinVolume(stream)
    }
    private val main = Handler(Looper.getMainLooper())

    /** El mismo cristal que las carpetas y el dock, con los ajustes de la persona: liso, con el borde que coge la luz. */
    private val mine = HomeSettings.load(ctx)
    private val glass = crystalOf(GlassMaterial.ONE)
    /** El de nacer: la barra y el borde de la pantalla, fundidos como dos gotas. Solo mientras sale o se va. */
    private val drop by lazy { crystalOf(GlassMaterial.TWO) }
    private fun crystalOf(kind: Int) = GlassMaterial(kind).also { it.dark = dark; it.tint = mine.tintPct / 100f * 0.8f; it.refractPx = (mine.refractDp + 6f) * d; it.bezelPx = 16f * d; it.chroma = 0.05f; it.shadow = 0.7f; it.glowRadius = 46f * d }
    private val pane = Paint(Paint.ANTI_ALIAS_FLAG)
    /** Lo de detrás casi nítido, y cuánto se ha destapado la pantalla. */
    private var sharp: Shader? = null
    private var bared = 0f
    private fun crystal(c: Canvas, round: Float, back: Shader, alpha: Float, k: Float, at: Float) {
        // La luz bajo el dedo, como al tocar el escritorio.
        val glass = if (born < 1f) drop else glass
        glass.glowX = r.centerX(); glass.glowY = at; glass.glowStrength = (0.75f * k.coerceIn(0f, 1f)).coerceAtLeast(if (born < 1f) 0.22f * (1f - born) else 0f)
        glass.clear(); glass.add(r, round)
        if (born < 1f) { glass.mergePx = MELT * d * (1f - born).coerceIn(0f, 1f); glass.add(wall, 10f * d) }
        pane.shader = glass.paintShader(back, 0f, 0f); pane.alpha = (255 * alpha).toInt(); val m = CardGlass.ROOM * d
        c.drawRect(r.left - m, r.top - m, maxOf(r.right + m, if (born < 1f) wall.left + m else 0f), r.bottom + m, pane)
    }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val ink = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND; strokeWidth = 1.8f * d }
    private val clip = Path(); private val fillClip = Path(); private val horn = Path(); private val r = RectF(); private val arc = RectF()

    // ---------------- Valores del teléfono ----------------

    private val watch = object : ContentObserver(main) { override fun onChange(self: Boolean) { val a = autoOn(); if (a != auto) { auto = a; redraw() }; read(light) } }
    private val keys = object : BroadcastReceiver() { override fun onReceive(c: Context, i: Intent) { read(sound) } }
    private var on = false
    /** El brillo automático. EMUI no atiende el valor que se escribe mientras está activo. */
    private var auto = false
    private fun autoOn() = live && Settings.System.getInt(ctx.contentResolver, Settings.System.SCREEN_BRIGHTNESS_MODE, 0) == Settings.System.SCREEN_BRIGHTNESS_MODE_AUTOMATIC
    /** [from]: el volumen, si ya se sabe. Leerlo mientras se está cambiando deja esperando a quien pregunta. */
    fun start(from: Float? = null) {
        auto = autoOn()
        light.set(if (live) bright() else 0.62f, false); sound.set(from ?: if (live) loud() else 0.4f, false)
        if (!live) return
        out = AudioOut.kind; was = out; turn = 1f; swap.cancel()
        AudioOut.watch(ctx, onOut)
        if (on) return
        on = true
        ctx.contentResolver.registerContentObserver(Settings.System.getUriFor(Settings.System.SCREEN_BRIGHTNESS), false, watch)
        ctx.contentResolver.registerContentObserver(Settings.System.getUriFor(Settings.System.SCREEN_BRIGHTNESS_MODE), false, watch)
        ctx.registerReceiver(keys, IntentFilter("android.media.VOLUME_CHANGED_ACTION"), Context.RECEIVER_NOT_EXPORTED)
    }
    /** Van a salir: lo que cambió mientras estaban guardadas no cuenta como subida. */
    fun fresh() { light.dust.clear(); sound.dust.clear() }
    /** Al ocultarse la barra lateral: suelta cualquier estiramiento pendiente del tope inferior para no frenar ni recortar la salida. */
    fun calm() { sound.back.cancel(); sound.over = 0f; sound.puff.cancel() }
    fun stop() {
        light.stop(); sound.stop(); swap.cancel(); held = null
        AudioOut.leave(onOut)
        if (!on) return
        on = false
        ctx.contentResolver.unregisterContentObserver(watch)
        try { ctx.unregisterReceiver(keys) } catch (_: Throwable) { }
    }
    /** Por dónde suena, y el cambio de un dibujo al otro. */
    private var out = AudioOut.Kind.PHONE; private var was = out; private var turn = 1f
    private val swap = Spring { v -> turn = v; redraw() }
    private val onOut: () -> Unit = {
        was = out; out = AudioOut.kind; swap.start(0f, 1f, 0f, 0.30f, 0.86f, 0.004f)
        // Cada aparato guarda su propio volumen, y al cambiar de uno a otro Android no avisa.
        read(sound)
    }
    private fun read(b: Bar) {
        // Lo que acaba de poner el dedo vuelve como aviso, con algo de retraso y redondeado: movería la barra sola.
        if (b === held || SystemClock.uptimeMillis() - b.touched < 700L) return
        b.set(if (b === light) bright() else loud(), true)
    }
    private fun loud() = audio.getStreamVolume(lane) / steps.toFloat()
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
            val v = (b.value * steps).roundToInt().coerceAtLeast(least); if (v == lastSound) return
            lastSound = v; val way = lane
            work.execute { try { audio.setStreamVolume(way, v, 0) } catch (_: Throwable) { } }
        }
    }

    // ---------------- Toque ----------------

    private var held: Bar? = null
    private var from = 0f
    private var end = false
    /** Dónde cayó el dedo y si llegó a arrastrar: un toque en la «A» no mueve el brillo. */
    private var at = 0f; private var moved = false
    val holding: Boolean get() = held != null
    /** Solo el brillo necesita destapar la pantalla de debajo para apreciar el cambio. */
    val holdingBright: Boolean get() = held === light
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
    /**
     * Con los botones del lado. El valor llega con la propia pulsación: esperar a que Android avise del cambio tardaba, y al volver a
     * empezar desde parada en cada paso la barra iba siempre por detrás. [edge]: ya estaba al tope (1) o a cero (-1).
     */
    fun nudge(v: Float, edge: Int) {
        val b = sound; chosen = b; b.touched = SystemClock.uptimeMillis(); if (b === held) return
        b.value = v
        if (abs(v - b.shown) > 0.002f) b.slide.start(b.shown, v, b.slide.speed, 0.13f, 1f, 0.001f)
        if (edge != 0) b.back.start(b.over, 0f, edge * 260f * d, 0.30f, 0.5f, 0.2f)
        b.puff.start(b.swell, 0f, 5.5f, 0.34f, 0.62f, 0.004f)
    }
    /** En la presentación nadie las toca: se les dice lo que marcan y cuál se está moviendo. */
    fun play(bright: Float, loud: Float, first: Boolean) {
        light.value = bright; light.shown = bright; sound.value = loud; sound.shown = loud; chosen = if (first) light else sound
        for (b in arrayOf(light, sound)) b.swell += ((if (b === chosen) 0.8f else 0f) - b.swell) * 0.14f
    }
    /** Devuelve si se cambió el brillo automático. */
    fun release(done: Boolean): Boolean {
        if (blocked) { blocked = false; if (done) ask() }
        val b = held ?: return false
        held = null; b.touched = SystemClock.uptimeMillis()
        val chose = b === light && live && done && !moved && at < b.box.top + 48f * d
        if (chose) { val to = !auto; auto = to; work.execute { choose(ctx, to) } }
        // El volumen va por pasos: al soltar, la barra se posa en el suyo.
        if (b === sound) b.set((b.value * steps).roundToInt().coerceAtLeast(least) / steps.toFloat(), true)
        b.puff.start(b.swell, 0f, 0f, 0.34f, 0.62f, 0.004f)
        if (b.over != 0f) b.back.start(b.over, 0f, 0f, 0.34f, 0.5f, 0.2f)
        return chose
    }

    // ---------------- Dibujo ----------------

    /** La última que se tocó: al moverla se queda sola. */
    private var chosen = light
    /**
     * Solo el volumen, de pie en [x], para los botones del lado. [clear]: cuánto se ve ya de [near]; mientras no llega, el cristal es una
     * lámina que deja ver lo de detrás tal cual.
     */
    fun alone(c: Canvas, x: Float, wide: Float, bottom: Float, alpha: Float, near: Shader?, clear: Float) {
        chosen = sound; light.box.setEmpty(); bared = clear.coerceIn(0f, 1f); sharp = if (bared > 0f) near else null; born = 1f
        seat(sound, x, wide, bottom); if (alpha > 0f) bar(c, sound, null, alpha)
    }
    /**
     * Sale del borde derecho ([edge]) a la altura del botón ([key]): el borde se hincha, la gota crece hacia su sitio y se suelta. [p] de 0 a 1;
     * al irse, el mismo camino al revés.
     */
    fun birth(c: Canvas, p: Float, edge: Float, key: Float, x: Float, wide: Float, bottom: Float, near: Shader?, clear: Float) {
        if (p >= 0.995f) { alone(c, x, wide * p.coerceAtMost(1.04f), bottom, 1f, near, clear); return }
        chosen = sound; light.box.setEmpty(); bared = clear.coerceIn(0f, 1f); sharp = if (bared > 0f) near else null
        val q = p.coerceIn(0f, 1f); born = q
        // Primero asoma, luego se alarga: a la vez parecía una puerta que se abre.
        val out = 1f - (1f - q) * (1f - q); val tall = q * q * (3f - 2f * q)
        val w = wide * (0.34f + 0.66f * out); val h = HIGH * d * (0.30f + 0.70f * tall)
        val cx = edge + w * 0.62f + (x - edge - w * 0.62f) * out; val cy = key + (bottom - HIGH * d / 2f - key) * tall
        sound.box.set(cx - w / 2f, cy - h / 2f, cx + w / 2f, cy + h / 2f)
        // La base empieza ancha, como un borde que se hincha, se estrecha hasta un hilo y al final se queda atrás y se corta.
        val thin = ((q - 0.12f) / 0.56f).coerceIn(0f, 1f).let { it * it * (3f - 2f * it) }; val back = ((q - 0.66f) / 0.30f).coerceIn(0f, 1f)
        val room = h * (0.78f - 0.66f * thin)
        wall.set(edge + (2f - 3f * thin) * d + back * back * (MELT + 8f) * d, cy - room, edge + 60f * d, cy + room)
        bar(c, sound, null, (q * 9f).coerceAtMost(1f)); sound.box.setEmpty()
    }
    private var born = 1f
    private val wall = RectF()
    private val body = Path(); private val neck = Path()
    /** Más finas y juntas, para el panel de lado. */
    var slim = false
    /** [solo], de 0 a 1: la elegida va al centro y se ensancha; la otra se aparta y desaparece. */
    /** [home]: el centro de la pareja en reposo; al quedarse sola una, va al de la pantalla. [clear]: cuánto se ha destapado lo de detrás. */
    fun draw(c: Canvas, w: Int, bottom: Float, soft: Shader, alpha: Float, solo: Float, near: Shader?, home: Float = w / 2f, clear: Float = solo) {
        val s = solo.coerceIn(0f, 1f); bared = clear.coerceIn(0f, 1f); sharp = if (bared > 0f) near else null; val other = if (chosen === light) sound else light
        val one = if (slim) SLIM else WIDE; val apart = (if (slim) PAIR - SLIM else WIDE + 18f) / 2f * d * (if (chosen === light) -1f else 1f)
        seat(chosen, w / 2f * s + (home + apart) * (1f - s), (one + (ALONE - one) * s) * d, bottom)
        val left = (1f - 1.7f * s).coerceIn(0f, 1f); val far = home - apart * (1f + 0.5f * s)
        seat(other, far, one * d * (0.8f + 0.2f * left), bottom)
        if (alpha > 0f) { if (left > 0f) bar(c, other, soft, alpha * left); bar(c, chosen, soft, alpha) }
        // Escondida no se puede tocar.
        if (left < 1f) other.box.setEmpty()
    }
    private fun seat(b: Bar, x: Float, wide: Float, bottom: Float) = b.box.set(x - wide / 2f, bottom - HIGH * d, x + wide / 2f, bottom)
    /** Sin imagen de detrás no hay nada que doblar: la luz que baja por el cristal es lo que lo hace parecer cristal. */
    private val gleam by lazy {
        android.graphics.LinearGradient(0f, 0f, 0f, HIGH * d, intArrayOf(0x3DFFFFFF, 0x12FFFFFF, 0x0AFFFFFF, 0x24FFFFFF), floatArrayOf(0f, 0.3f, 0.7f, 1f), Shader.TileMode.CLAMP)
    }
    private val lift = android.graphics.Matrix()
    private val shine = Paint(Paint.ANTI_ALIAS_FLAG)
    private fun sheet(c: Canvas, round: Float, alpha: Float) {
        // Cristal esmerilado limpio sin cuello superpuesto: dibujar el cuello aparte hacía un parpadeo blanco tipo pellizco al salir.
        fill.color = if (dark) 0xFF323C74.toInt() else Color.WHITE; fill.alpha = ((if (dark) 0.26f else 0.32f) * 255 * alpha).toInt()
        if (dark) { lift.setTranslate(0f, r.top); gleam.setLocalMatrix(lift); shine.shader = gleam; shine.alpha = (255 * alpha).toInt() }
        c.drawRoundRect(r, round, round, fill); if (dark) c.drawRoundRect(r, round, round, shine)
        brim.alpha = (150 * alpha).toInt(); c.drawRoundRect(r, round, round, brim)
    }
    private fun bar(c: Canvas, b: Bar, soft: Shader?, alpha: Float) {
        r.set(b.box); val k = b.swell
        r.inset(-4f * d * k, -5f * d * k)
        // Estirada por un extremo, se adelgaza un poco: es la misma gota.
        if (b.over > 0f) r.top -= b.over else r.bottom -= b.over
        r.inset(abs(b.over) * 0.12f, 0f)
        val round = r.width() / 2f
        val y = r.bottom - r.height() * b.shown
        val s = sharp
        if (s == null || bared < 0.96f) { if (soft != null) crystal(c, round, soft, alpha, k, y) else sheet(c, round, alpha * (1f - bared)) }
        if (s != null && bared > 0.02f) crystal(c, round, s, alpha * bared, k, y)
        c.save(); clip.rewind(); clip.addRoundRect(r, round, round, Path.Direction.CW); c.clipPath(clip)
        // Velo esmerilado consistente sobre apps oscuras, claras o vídeo: el cristal se nota sin saltos bruscos de luminosidad.
        fill.color = if (dark) 0xFF323C74.toInt() else Color.WHITE; fill.alpha = ((if (dark) 0.18f else 0.22f) * 255 * alpha).toInt(); c.drawRect(r, fill)
        if (dark && soft == null && s != null && bared > 0.05f) {
            lift.setTranslate(0f, r.top); gleam.setLocalMatrix(lift); shine.shader = gleam
            shine.alpha = (0.48f * 255 * alpha * bared).toInt(); c.drawRect(r, shine)
        }
        fill.color = 0xFF0A1440.toInt(); fill.alpha = ((if (dark) 0.05f else 0.07f) * 255 * alpha).toInt(); c.drawRect(r, fill)
        fill.color = Color.WHITE; fill.alpha = (((if (dark) 0.26f else 0.46f) + 0.08f * k) * 255 * alpha).toInt()
        // El relleno acaba redondo, como la barra; casi vacío, asoma desde abajo.
        val hasFill = b.shown > 0.002f
        val foot = maxOf(r.bottom, y + r.width())
        if (hasFill) {
            c.drawRoundRect(r.left, y, r.right, foot, round, round, fill)
            // Y su borde coge la luz como el del cristal.
            brim.alpha = ((if (dark) 90 else 120) * alpha).toInt(); c.drawRoundRect(r.left + 0.25f * d, y + 0.25f * d, r.right - 0.25f * d, foot, round, round, brim)
        }
        // Bajo el dedo el relleno se enciende desde el frente, y el dibujo que queda encima pasa a oscuro para seguir leyéndose.
        val hot = k.coerceIn(0f, 1f)
        if (hot > 0.01f && hasFill) {
            lift.setTranslate(0f, y); blaze.setLocalMatrix(lift); shine.shader = blaze; shine.alpha = ((if (dark) 0.80f else 0.62f) * 255 * alpha * hot).toInt()
            c.drawRoundRect(r.left, y, r.right, foot, round, round, shine)
        }
        // Partículas recortadas al área rellena: suben llenando el control por dentro sin invadir la zona vacía.
        val frontPx = if (hasFill) (r.bottom - y).coerceAtLeast(0f) else 0f
        c.save()
        if (hasFill) {
            fillClip.rewind(); fillClip.addRoundRect(r.left, y, r.right, foot, round, round, Path.Direction.CW)
            c.clipPath(fillClip)
        }
        c.translate(r.left, r.bottom); c.rotate(-90f); lying.set(0f, 0f, r.height(), r.width())
        if (b.dust.draw(c, lying, frontPx, if (hasFill) alpha else 0f)) redraw()
        c.restore()
        // La raya del frente: por ahí se ve hasta dónde llega, y crece bajo el dedo.
        val wide = (9f + 4f * k) * d; val mid = y + 9f * d
        // Junto a la «A» se esconde: una encima de otra no se entienden.
        val near = if (b === light) ((abs(mid - (r.top + 26f * d)) / d - 13f) / 8f).coerceIn(0f, 1f) else 1f
        fill.alpha = ((0.55f + 0.45f * k) * 255 * alpha * near).toInt()
        if (b.shown > 0.34f) c.drawRoundRect(r.centerX() - wide, mid - 1.5f * d, r.centerX() + wide, mid + 1.5f * d, 1.5f * d, 1.5f * d, fill)
        c.restore()
        // Naciendo, el dibujo espera a que haya sitio.
        val seen = if (born < 1f) ((born - 0.45f) / 0.35f).coerceIn(0f, 1f) else 1f; if (seen <= 0f) return
        val x = r.centerX(); val low = r.bottom - 30f * d
        ink.color = over(hot * ((low - y) / (14f * d)).coerceIn(0f, 1f)); ink.alpha = (240 * alpha * seen).toInt()
        c.save(); c.scale(1.25f, 1.25f, x, low)
        if (b === light) sun(c, x, low, b.shown) else device(c, x, low, b.shown)
        c.restore()
        if (b === light) letter(c, x, r.top + 26f * d, alpha, over(hot * ((r.top + 26f * d - y) / (14f * d)).coerceIn(0f, 1f)))
    }
    private val lying = RectF()
    private val blaze by lazy { android.graphics.LinearGradient(0f, 0f, 0f, 120f * d, intArrayOf(0xFFFFFFFF.toInt(), 0x9EFFFFFF.toInt(), 0x80FFFFFF.toInt()), floatArrayOf(0f, 0.55f, 1f), Shader.TileMode.CLAMP) }
    /** La tinta del dibujo; [k]: cuánto lo tapa el relleno encendido. */
    private fun over(k: Float): Int {
        if (!dark) return 0xFF141A2E.toInt()
        fun ch(to: Int): Int = (255 + (to - 255) * k).toInt()
        return Color.rgb(ch(0x14), ch(0x1A), ch(0x2E))
    }
    private val brim = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 0.5f * d; color = Color.WHITE }
    /** La «A» del brillo automático: llena si está activo. */
    private val auto1 = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 11.5f * d; textAlign = Paint.Align.CENTER; typeface = Typeface.create(Typeface.DEFAULT, 700, false) }
    private fun letter(c: Canvas, x: Float, y: Float, alpha: Float, tone: Int) {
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
    /** Al cambiar de aparato, un dibujo encoge y el otro crece en su sitio. */
    private fun device(c: Canvas, x: Float, y: Float, v: Float) {
        val full = ink.alpha; val t = turn.coerceIn(0f, 1f)
        for (i in 0..1) {
            val a = if (i == 0) 1f - 2f * t else 2f * t - 1f; if (a <= 0f) continue
            ink.alpha = (full * a.coerceAtMost(1f)).toInt(); val k = 0.7f + 0.3f * (if (i == 0) 1f - t else turn)
            c.save(); c.scale(k, k, x, y); symbol(c, if (i == 0) was else out, x, y, v); c.restore()
        }
        ink.alpha = full
    }
    private fun symbol(c: Canvas, k: AudioOut.Kind, x: Float, y: Float, v: Float) {
        if (call) { handset(c, x, y); return }
        if (k == AudioOut.Kind.PHONE) { speaker(c, x - 0.6f * d, y, v); return }
        fun box(l: Float, t: Float, r: Float, b: Float, q: Float) { arc.set(x + l * d, y + t * d, x + r * d, y + b * d); c.drawRoundRect(arc, q * d, q * d, ink) }
        when (k) {
            AudioOut.Kind.BUDS -> for (m in intArrayOf(-1, 1)) {
                ink.style = Paint.Style.FILL
                c.drawCircle(x + m * 4.9f * d, y - 3.4f * d, 3.5f * d, ink)
                val a = m * 1.5f; val e = m * 4.1f; box(minOf(a, e), -4.6f, maxOf(a, e), 7f, 1.3f)
            }
            AudioOut.Kind.HEADSET -> {
                ink.style = Paint.Style.STROKE
                arc.set(x - 6.4f * d, y - 6.8f * d, x + 6.4f * d, y + 6f * d); c.drawArc(arc, 180f, 180f, false, ink)
                ink.style = Paint.Style.FILL; box(-8f, -0.8f, -4.2f, 6.4f, 1.8f); box(4.2f, -0.8f, 8f, 6.4f, 1.8f)
            }
            AudioOut.Kind.SPEAKER -> {
                ink.style = Paint.Style.STROKE; box(-4.9f, -7.4f, 4.9f, 7.4f, 2.6f); c.drawCircle(x, y + 2.4f * d, 2.5f * d, ink)
                ink.style = Paint.Style.FILL; c.drawCircle(x, y - 3.9f * d, 1.3f * d, ink)
            }
            else -> { ink.style = Paint.Style.STROKE; box(-7.6f, -5.8f, 7.6f, 3.8f, 1.8f); c.drawLine(x - 3f * d, y + 6.8f * d, x + 3f * d, y + 6.8f * d, ink) }
        }
        // Sin sonido, tachado.
        if (v <= 0.001f) { ink.style = Paint.Style.STROKE; c.drawLine(x - 8.4f * d, y + 7.6f * d, x + 8.4f * d, y - 7.6f * d, ink) }
    }
    /** Un auricular de teléfono: lo que se mueve es la voz de la llamada. */
    private fun handset(c: Canvas, x: Float, y: Float) {
        c.save(); c.translate(x, y); c.rotate(-45f)
        ink.style = Paint.Style.FILL_AND_STROKE; val w = ink.strokeWidth; ink.strokeWidth = 1f * d
        horn.rewind(); horn.moveTo(-8f * d, 3.6f * d); horn.lineTo(-8f * d, 0.4f * d); horn.cubicTo(-8f * d, -5.4f * d, 8f * d, -5.4f * d, 8f * d, 0.4f * d); horn.lineTo(8f * d, 3.6f * d)
        horn.lineTo(3.9f * d, 3.6f * d); horn.lineTo(3.5f * d, 0.5f * d); horn.cubicTo(2.2f * d, -0.5f * d, -2.2f * d, -0.5f * d, -3.5f * d, 0.5f * d); horn.lineTo(-3.9f * d, 3.6f * d); horn.close()
        c.drawPath(horn, ink); ink.strokeWidth = w; c.restore()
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
        private const val SLIM = 50f
        /** Lo que ocupan las dos finas, en dp. */
        const val PAIR = 112f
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
        /** Hasta dónde se atraen la barra y el borde de la pantalla, en dp. */
        private const val MELT = 34f
        /** Cuánto se emborrona lo de detrás, sobre lo que eligió la persona para el cristal. */
        const val FROST = 0.95f
        private val work = Executors.newSingleThreadExecutor()
    }
}
