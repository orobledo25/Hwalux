package com.hwalux.launcher

import android.annotation.SuppressLint
import android.app.NotificationManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.Configuration
import android.database.ContentObserver
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.nfc.NfcAdapter
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.text.TextPaint
import android.text.TextUtils
import android.util.Log
import kotlin.math.hypot

/**
 * Lo que se puede encender y apagar desde los controles. Android reserva casi todo al sistema: la linterna, el sonido y el giro los cambia
 * Hwalux por sí solo; lo demás va por Shizuku, si está, con una orden fija de [Shizu.flip]. Sin él, No molestar se pide como lector de
 * avisos, y Wi‑Fi, datos, NFC y Bluetooth sacan la ventana que el teléfono tiene para eso ([window]). Los que quedan abren Ajustes.
 */
internal class Switches(private val ctx: Context, private val changed: () -> Unit) {
    enum class Id { WIFI, BLUE, DATA, DND, TORCH, SOUND, ROTATE, PLACE, PLANE, NFC, DARK, HOTSPOT, CAPTURE, RECORD, LOCK, HWALUX, REMOTE, SETTINGS }
    private val main = Handler(Looper.getMainLooper())
    private val state = HashMap<Id, Boolean>()
    /** Hasta cuándo manda lo que se acaba de pedir: el teléfono tarda en cumplirlo y mientras diría lo de antes. */
    private val asked = HashMap<Id, Long>()
    fun on(k: Id) = state[k] == true
    /** El control remoto de Huawei (infrarrojos), en los teléfonos que lo traen. */
    val remote: Intent? = try { ctx.packageManager.getLaunchIntentForPackage("com.huawei.android.remotecontroller") } catch (_: Throwable) { null }
    var ringer = AudioManager.RINGER_MODE_NORMAL; private set

    private val audio = ctx.getSystemService(AudioManager::class.java)
    private val cams = ctx.getSystemService(CameraManager::class.java)
    private val lamp: String? by lazy { try { cams.cameraIdList.firstOrNull { cams.getCameraCharacteristics(it).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true } } catch (_: Throwable) { null } }
    private val torch = object : CameraManager.TorchCallback() { override fun onTorchModeChanged(id: String, on: Boolean) { if (id == lamp) put(Id.TORCH, on) } }
    private val watch = object : ContentObserver(main) { override fun onChange(self: Boolean) = read() }
    private val news = object : BroadcastReceiver() { override fun onReceive(c: Context, i: Intent) = read() }
    private var live = false

    fun start() {
        if (live) return
        live = true; read()
        val r = ctx.contentResolver
        for (u in listOf(Settings.Global.getUriFor("wifi_on"), Settings.Global.getUriFor("bluetooth_on"), Settings.Global.getUriFor("mobile_data"), Settings.Global.getUriFor("airplane_mode_on"),
            Settings.Global.getUriFor("zen_mode"), Settings.Secure.getUriFor("location_mode"), Settings.System.getUriFor(Settings.System.ACCELEROMETER_ROTATION)))
            try { r.registerContentObserver(u, false, watch) } catch (_: Throwable) { }
        ctx.registerReceiver(news, IntentFilter(NfcAdapter.ACTION_ADAPTER_STATE_CHANGED).apply { addAction(AudioManager.RINGER_MODE_CHANGED_ACTION) }, Context.RECEIVER_EXPORTED)
        try { if (lamp != null) cams.registerTorchCallback(torch, main) } catch (_: Throwable) { }
    }
    fun stop() {
        if (!live) return
        live = false; main.removeCallbacks(late)
        ctx.contentResolver.unregisterContentObserver(watch)
        try { ctx.unregisterReceiver(news) } catch (_: Throwable) { }
        try { cams.unregisterTorchCallback(torch) } catch (_: Throwable) { }
    }
    private val late = Runnable { if (live) read() }

    private fun put(k: Id, v: Boolean) {
        if (SystemClock.uptimeMillis() < (asked[k] ?: 0L) && state[k] != v) return
        if (state[k] != v) { state[k] = v; changed() }
    }
    private fun global(k: String) = try { Settings.Global.getInt(ctx.contentResolver, k, 0) } catch (_: Throwable) { 0 }
    private fun read() {
        // Con el modo avión, Wi‑Fi vale 2 si se dejó encendido y 3 si lo apagó él.
        put(Id.WIFI, global("wifi_on").let { it == 1 || it == 2 }); put(Id.BLUE, global("bluetooth_on").let { it == 1 || it == 2 }); put(Id.DATA, global("mobile_data") == 1)
        put(Id.PLANE, global("airplane_mode_on") == 1); put(Id.DND, global("zen_mode") != 0)
        put(Id.PLACE, try { Settings.Secure.getInt(ctx.contentResolver, "location_mode", 0) != 0 } catch (_: Throwable) { false })
        put(Id.ROTATE, Settings.System.getInt(ctx.contentResolver, Settings.System.ACCELEROMETER_ROTATION, 0) == 1)
        put(Id.NFC, try { NfcAdapter.getDefaultAdapter(ctx)?.isEnabled == true } catch (_: Throwable) { false })
        put(Id.DARK, ctx.applicationContext.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES)
        val m = audio.ringerMode; if (m != ringer) { ringer = m; changed() }
        put(Id.SOUND, m != AudioManager.RINGER_MODE_NORMAL)
    }

    /** Lo cambia. False: no se puede desde aquí, y toca abrir su pantalla. */
    fun flip(k: Id): Boolean {
        val to = !on(k)
        when (k) {
            Id.TORCH -> { val id = lamp ?: return true; try { cams.setTorchMode(id, to) } catch (_: Throwable) { return true }; hold(k, to); return true }
            Id.SOUND -> { try { audio.ringerMode = if (to) AudioManager.RINGER_MODE_VIBRATE else AudioManager.RINGER_MODE_NORMAL } catch (_: Throwable) { return false }; read(); return true }
            Id.ROTATE -> {
                if (!Settings.System.canWrite(ctx)) return false
                hold(k, to); Ears.run { Settings.System.putInt(ctx.contentResolver, Settings.System.ACCELEROMETER_ROTATION, if (to) 1 else 0) }; return true
            }
            Id.HOTSPOT, Id.CAPTURE, Id.RECORD, Id.LOCK, Id.HWALUX, Id.REMOTE, Id.SETTINGS -> return false
            else -> {
                if (!Shizu.usable) return k == Id.DND && hush(to)
                val was = on(k); hold(k, to)
                Shizu.flip(k, to) { ok -> if (!ok) { asked.remove(k); state[k] = was; changed() }; main.postDelayed(late, 2600L) }
                return true
            }
        }
    }
    /** No se dejó apagar desde aquí: toca abrir su pantalla. */
    var stuck: (Id) -> Unit = {}
    /**
     * No molestar, con el acceso a notificaciones que ya tiene el panel. Desde Android 15 esto enciende un modo propio de Hwalux: si lo que
     * está puesto es el del teléfono o un horario, apagarlo no le hace nada, y entonces se abre su pantalla.
     */
    private fun hush(to: Boolean): Boolean {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        try {
            if (!nm.isNotificationPolicyAccessGranted) return false
            nm.setInterruptionFilter(if (to) NotificationManager.INTERRUPTION_FILTER_PRIORITY else NotificationManager.INTERRUPTION_FILTER_ALL)
        } catch (e: Throwable) { Log.w("Hwalux", "No molestar: $e"); return false }
        hold(Id.DND, to)
        main.postDelayed({ if (live && (global("zen_mode") != 0) != to) { asked.remove(Id.DND); read(); stuck(Id.DND) } }, 900L)
        return true
    }

    /** La ventana del propio teléfono para cambiarlo sin salir de donde se está, o null si no la tiene. */
    fun window(k: Id): Intent? = when (k) {
        Id.WIFI -> Intent(Settings.Panel.ACTION_WIFI); Id.DATA -> Intent(Settings.Panel.ACTION_INTERNET_CONNECTIVITY); Id.NFC -> Intent(Settings.Panel.ACTION_NFC)
        Id.BLUE -> Intent(ctx, BlueAsk::class.java)
        else -> null
    }?.takeIf { try { ctx.packageManager.resolveActivity(it, 0) != null } catch (_: Throwable) { false } }?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    /** Mantener pulsado: la ventana si tocar ya lo cambia; si no, la pantalla entera. */
    fun more(k: Id): Intent = (if (Shizu.usable && k != Id.BLUE) window(k) else null) ?: page(k)

    private fun hold(k: Id, v: Boolean) { asked[k] = SystemClock.uptimeMillis() + 2500L; state[k] = v; changed(); main.removeCallbacks(late); main.postDelayed(late, 2600L) }

    /** Su pantalla en los ajustes del teléfono. */
    fun page(k: Id): Intent = when (k) {
        Id.REMOTE -> remote ?: Intent(Settings.ACTION_SETTINGS)
        Id.WIFI -> Intent(Settings.ACTION_WIFI_SETTINGS); Id.BLUE -> Intent(Settings.ACTION_BLUETOOTH_SETTINGS); Id.DATA -> Intent(Settings.ACTION_DATA_ROAMING_SETTINGS)
        Id.DND -> Intent("android.settings.ZEN_MODE_SETTINGS"); Id.SOUND -> Intent(Settings.ACTION_SOUND_SETTINGS); Id.PLACE -> Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS)
        Id.PLANE -> Intent(Settings.ACTION_AIRPLANE_MODE_SETTINGS); Id.NFC -> Intent(Settings.ACTION_NFC_SETTINGS); Id.HOTSPOT -> Intent("android.settings.TETHER_SETTINGS")
        Id.DARK, Id.ROTATE -> Intent(Settings.ACTION_DISPLAY_SETTINGS); Id.HWALUX -> Intent(ctx, HomeSettingsActivity::class.java)
        else -> Intent(Settings.ACTION_SETTINGS)
    }.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
}

/**
 * Los controles, en la otra cara del panel de avisos: música, conexiones, brillo, volumen y accesos, con el mismo cristal. Solo dibuja y
 * dice qué se tocó; quien abre pantallas es [Shade].
 */
@SuppressLint("UseCompatLoadingForDrawables")
internal class ControlDeck(ctx: Context, private val d: Float, private val dark: Boolean, private val icons: SysIcons, private val redraw: () -> Unit) {
    val switches = Switches(ctx) { redraw() }
    /** Lo que se mueve en la tarjeta de música; aquí solo se dibuja su cristal. */
    val face = SongFace(ctx, d, dark)
    private inner class Tile(val id: Switches.Id, var round: Boolean) {
        val box = RectF(); var lit = -1f; var push = 0f
        val glow = Spring { v -> lit = v; redraw() }; val squash = Spring { v -> push = v; redraw() }
        /** Al cambiar tiembla como gelatina: se ensancha mientras se achata y al revés, cada vez menos. */
        var wob = 0f; val jelly = Spring { v -> wob = v; redraw() }
        /** El dibujo, moviéndose a su manera al cambiar; en 1 está quieto. */
        var turn = 1f; val act = Spring { v -> turn = v; redraw() }
        fun step(on: Boolean) {
            val to = if (on) 1f else 0f
            if (lit < 0f) lit = to else if ((if (glow.isRunning) glow.target else lit) != to) {
                // A medio camino sigue desde el mismo punto: moverlo haría saltar el color.
                if (lit < 0.02f || lit > 0.98f) { val mine = SystemClock.uptimeMillis() - tapAt < 1200L; seedX = if (mine) tapX else 0f; seedY = if (mine) tapY else 0f }
                glow.start(lit, to, 0f, 0.46f, 1f, 0.004f); shake(if (on) 1f else -0.8f)
                act.start(0f, 1f, 0f, 0.62f, 1f, 0.004f)
            }
        }
        /** Dónde cayó el dedo, desde el centro de la pieza, y de dónde nace el color: de ahí o, si lo cambió otro, del centro. */
        var tapX = 0f; var tapY = 0f; var tapAt = 0L; var seedX = 0f; var seedY = 0f
        /** El dedo, en el panel: de ahí sale la luz. */
        var downX = 0f; var downY = 0f
        fun shake(k: Float) = jelly.start(wob, 0f, jelly.speed + 19f * k, 0.44f, 0.24f, 0.02f)
    }
    private val wide = listOf(Switches.Id.WIFI, Switches.Id.BLUE, Switches.Id.DATA, Switches.Id.DND).map { Tile(it, false) }
    /** Los que eligió la persona, en su orden. */
    private var picked = DeckTiles.chosen(ctx, switches.remote != null)
    private var small = picked.map { Tile(it, true) }
    private var tiles = wide + small
    /** Se eligieron otros con el panel abierto. Los que siguen conservan su luz. */
    fun pick(list: List<Switches.Id>) {
        val had = small.associateBy { it.id }
        picked = list; small = list.map { had[it] ?: Tile(it, true) }; tiles = wide + small; lying = lie(); redraw()
    }

    private val pane = CardGlass(d, dark, true)
    private val ink = if (dark) Color.WHITE else 0xFF141A2E.toInt()
    private val name = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 14f * d; typeface = Typeface.create(Typeface.DEFAULT, 600, false) }
    private val note = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 12f * d; typeface = Typeface.create(Typeface.DEFAULT, 400, false) }
    private val label = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 11.5f * d; color = Color.WHITE; textAlign = Paint.Align.CENTER; typeface = Typeface.create(Typeface.DEFAULT, 500, false); setShadowLayer(4f * d, 0f, 0.5f * d, 0x55000000) }
    private val flat = Paint(Paint.ANTI_ALIAS_FLAG)
    private val hue = Paint(Paint.ANTI_ALIAS_FLAG); private val hueAt = Matrix()
    private val accent = Palettes.panelColors(ctx)
    /** Encendido: azul EMUI por defecto o los dos tonos de la luz si la persona activó esa opción. */
    private val hueOf: Shader = LinearGradient(0f, 0f, 1f, 1f, accent[0], accent[1], Shader.TileMode.CLAMP)

    private val song = RectF(); private val r = RectF()
    private val keys = FloatArray(6)
    private var keyDown = -1
    /** Dónde van las barras: el centro de su columna y su pie. */
    var barsX = 0f; private set
    var barsFoot = 0f; private set

    fun start() = switches.start()
    fun stop() { switches.stop(); for (t in tiles) { t.glow.cancel(); t.squash.cancel(); t.jelly.cancel(); t.wob = 0f; t.push = 0f; t.act.cancel(); t.turn = 1f }; face.stop() }

    fun place(w: Int, top: Float) {
        val m = SIDE * d; val g = GAP * d; val col = (w - 2 * m - g) / 2f; val high = Levels.HIGH * d; val pill = (high - g) / 2f; val x2 = m + col + g
        song.set(m, top, m + col, top + high)
        fun pills(a: Tile, b: Tile, x: Float, y: Float) { a.box.set(x, y, x + col, y + pill); b.box.set(x, y + pill + g, x + col, y + high) }
        pills(wide[0], wide[1], x2, top)
        val y2 = top + high + g; pills(wide[2], wide[3], m, y2); barsX = x2 + col / 2f; barsFoot = y2 + high
        val y3 = barsFoot + g + 6f * d
        // Tres filas uniformes de cuatro accesos: todas quedan alineadas y del mismo tamaño.
        val cell = (w - 2 * m) / 4f
        val s = minOf(ROUND * d, cell - 7f * d)
        for ((i, t) in small.withIndex()) {
            val x = m + cell * (i % 4 + 0.5f)
            val y = y3 + (i / 4) * ROW * d + (ROUND * d - s) / 2f
            t.box.set(x - s / 2f, y, x + s / 2f, y + s)
        }
        val ky = song.bottom - KEYS * d; for (i in 0..2) { keys[i * 2] = song.centerX() + (i - 1) * 46f * d; keys[i * 2 + 1] = ky }
    }

    /**
     * Con el teléfono de lado, desde [x]: música, conexiones y barras en una fila, y debajo los accesos, grandes. Primero los que se usan viendo
     * algo; los demás asoman por abajo y se llega a ellos deslizando ([top] sube con el dedo): todos a la vez se veían apretados.
     * [face]: el ancho de la tarjeta de música, el mismo que de pie.
     */
    fun placeWide(x: Float, face: Float, top: Float) {
        val g = GAP * d; val high = Levels.HIGH * d; val tall = (high - g) / 2f; val x2 = x + face + g; val w2 = PILL * d
        song.set(x, top, x + face, top + high)
        wide[0].box.set(x2, top, x2 + w2, top + tall); wide[1].box.set(x2, top + tall + g, x2 + w2, top + high)
        barsX = x2 + w2 + g + Levels.PAIR * d / 2f; barsFoot = top + high
        wide[2].round = true; wide[3].round = true; right = x + span(face, d)
        val cell = (right - x) / LYING.size; val s = minOf(ROUND * d, cell - 7f * d); val y = barsFoot + 26f * d
        for ((i, t) in lying.withIndex()) { val cx = x + cell * (i % LYING.size + 0.5f); val at = y + (i / LYING.size) * ROW * d; t.box.set(cx - s / 2f, at, cx + s / 2f, at + s) }
        foot = lying.last().box.bottom + 24f * d
        val ky = song.bottom - KEYS * d; for (i in 0..2) { keys[i * 2] = song.centerX() + (i - 1) * 46f * d; keys[i * 2 + 1] = ky }
    }
    var right = 0f; private set
    /** Dónde acaba el último nombre, de lado. */
    var foot = 0f; private set
    /** De serie, delante los que se usan viendo algo. Si la persona puso su orden, manda el suyo. */
    private var lying = lie()
    private fun lie(): List<Tile> {
        val first = if (picked == DeckTiles.born(switches.remote != null)) LYING else listOf(Switches.Id.DATA, Switches.Id.DND)
        return first.map { k -> tiles.first { it.id == k } } + small.filter { it.id !in first }
    }

    /** Cada pieza entra un poco después que la anterior. [k]: de 0 a 1, cuánto se ve la página. */
    private fun part(k: Float, i: Int): Float { val q = (k * 1.45f - i * 0.028f).coerceIn(0f, 1f); return q * q * (3f - 2f * q) }
    private inline fun entering(c: Canvas, b: RectF, a: Float, grow: Float, sag: Float, wx: Float = 0f, wy: Float = 0f, draw: () -> Unit) {
        val z = (0.90f + 0.10f * a) * (1f + grow)
        c.save(); c.translate(0f, (1f - a) * 22f * d + sag); c.scale(z * (1f + wx), z * (1f - wy), b.centerX(), b.centerY()); draw(); c.restore()
    }
    private fun tint(c: Canvas, b: RectF, q: Float, a: Float) {
        hueAt.setScale(b.width(), b.height()); hueAt.postTranslate(b.left, b.top); hueOf.setLocalMatrix(hueAt)
        hue.shader = hueOf; hue.alpha = (255 * a).toInt(); c.drawRoundRect(b, q, q, hue)
    }
    /**
     * El color que se extiende desde el dedo, como tinta en el cristal: [k] de 0 a 1, con el borde difuminado y sin forma propia. Devuelve
     * cuánto ha llegado al centro, que es lo que aclara el dibujo.
     */
    private fun spread(c: Canvas, t: Tile, b: RectF, a: Float): Float {
        val k = t.lit.coerceIn(0f, 1f); if (k <= 0f) return 0f
        if (k >= 0.999f) { tint(c, b, b.height() / 2f, a); return 1f }
        val q = b.width() / 2f; val far = hypot(t.seedX, t.seedY); val fit = if (far > q * 0.8f) q * 0.8f / far else 1f
        val sx = t.seedX * fit; val sy = t.seedY * fit; val off = far * fit; val soft = q * 0.75f; val reach = k * (off + q * 1.08f + soft)
        flow.setFloatUniform("box", b.left, b.top, b.width(), b.height()); flow.setFloatUniform("seed", b.centerX() + sx, b.centerY() + sy); flow.setFloatUniform("edge", reach, soft)
        flow.setFloatUniform("toneA", Color.red(accent[0]) / 255f, Color.green(accent[0]) / 255f, Color.blue(accent[0]) / 255f)
        flow.setFloatUniform("toneB", Color.red(accent[1]) / 255f, Color.green(accent[1]) / 255f, Color.blue(accent[1]) / 255f)
        wash.shader = flow; wash.alpha = (255 * a).toInt(); c.drawOval(b, wash)
        val m = ((reach - off) / soft).coerceIn(0f, 1f); return m * m * (3f - 2f * m)
    }
    /**
     * La luz bajo el dedo: la pieza tocada se enciende entera y a las de al lado les llega lo que alcanza, sobre todo al canto. Lo que está
     * encendido la devuelve en celeste.
     */
    private var beam = 0f; private var beamX = 0f; private var beamY = 0f
    private val rays = Matrix()
    private fun halo(tone: Int): Shader { val q = tone and 0xFFFFFF; return android.graphics.RadialGradient(0f, 0f, 1f, intArrayOf(q or (0xFF shl 24), q or (0x6B shl 24), q), floatArrayOf(0f, 0.36f, 1f), Shader.TileMode.CLAMP) }
    private val white by lazy { halo(0xFFFFFF) }; private val sky by lazy { halo(Palettes.lighten(accent[1], 0.48f)) }
    private val gloss = Paint(Paint.ANTI_ALIAS_FLAG); private val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 1.3f * d }
    private fun shine(c: Canvas, b: RectF, q: Float, a: Float, lit: Float, mine: Float) {
        if (beam <= 0.01f) return
        val reach = REACH * d; val far = hypot(maxOf(b.left - beamX, 0f, beamX - b.right), maxOf(b.top - beamY, 0f, beamY - b.bottom)); if (far >= reach) return
        rays.setScale(reach, reach); rays.postTranslate(beamX, beamY)
        fun one(s: Shader, k: Float) {
            if (k <= 0.01f) return
            s.setLocalMatrix(rays); gloss.shader = s; edge.shader = s
            gloss.alpha = (255 * k * a * beam * (0.20f + (if (dark) 0.36f else 0.46f) * mine)).toInt(); c.drawRoundRect(b, q, q, gloss)
            edge.alpha = (255 * k * a * beam * 0.85f).toInt(); val m = 0.65f * d; c.drawRoundRect(b.left + m, b.top + m, b.right - m, b.bottom - m, q - m, q - m, edge)
        }
        one(white, 1f - lit); one(sky, lit)
    }
    private val wash = Paint(Paint.ANTI_ALIAS_FLAG)
    private val flow by lazy { android.graphics.RuntimeShader(FLOW) }
    /** La tinta entre la del cristal y el blanco de lo encendido. */
    private fun blend(k: Float): Int {
        fun ch(at: Int): Int { val v = ink shr at and 255; return (v + (255 - v) * k).toInt() }
        return Color.rgb(ch(16), ch(8), ch(0))
    }

    /** [dx], [dy] y [veil]: lo que el panel mueve y apaga el lienzo, para que la música, que va en su propia vista, lo siga. */
    fun draw(c: Canvas, sag: (Float) -> Float, soft: Shader, k: Float, track: LockTrack?, dx: Float, dy: Float, veil: Float, tx: Float = 0f, ty: Float = 0f) {
        beam = 0f; for (t in tiles) if (t.push > beam) { beam = t.push.coerceAtMost(1f); beamX = t.downX; beamY = t.downY }
        val a0 = part(k, 0); val s0 = sag(song.top)
        if (a0 > 0f) entering(c, song, a0, 0f, s0) { pane.draw(c, song, 28f * d, soft, a0, tx, ty); shine(c, song, 28f * d, a0, 0f, 0f) }
        face.take(track); face.put(song.left + dx, song.top + dy + s0 + (1f - a0) * 22f * d, 0.90f + 0.10f * a0, a0 * veil)
        for ((i, t) in tiles.withIndex()) {
            t.step(lit(t.id)); val a = part(k, i + 1); if (a <= 0f) continue
            entering(c, t.box, a, t.push * (if (t.round) 0.10f else 0.035f), sag(t.box.top), t.wob * (if (t.round) 0.11f else 0.035f), t.wob * (if (t.round) 0.10f else 0.075f)) { if (t.round) round(c, t, soft, a, tx, ty) else pill(c, t, soft, a, tx, ty) }
            if (t.round) { c.save(); c.translate(0f, sag(t.box.top)); under(c, t, a); c.restore() }
        }
    }
    /** Los accesos no se quedan encendidos. */
    private fun lit(k: Switches.Id) = when (k) {
        Switches.Id.RECORD -> ScreenFilm.active
        Switches.Id.ROTATE, Switches.Id.HOTSPOT, Switches.Id.CAPTURE, Switches.Id.LOCK, Switches.Id.HWALUX, Switches.Id.REMOTE, Switches.Id.SETTINGS -> k == Switches.Id.ROTATE && !switches.on(k); else -> switches.on(k) }

    private fun pill(c: Canvas, t: Tile, soft: Shader, a: Float, tx: Float, ty: Float) {
        val b = t.box; val q = b.height() / 2f; val mine = t.push.coerceIn(0f, 1f); pane.draw(c, b, q, soft, a, tx, ty); shine(c, b, q, a, 0f, mine)
        val m = 13f * d; r.set(b.left + m, b.top + m, b.left + b.height() - m, b.bottom - m)
        flat.color = ink; flat.alpha = ((if (dark) 34 else 20) * a * (1f - t.lit.coerceIn(0f, 1f))).toInt(); c.drawOval(r, flat)
        // El color nace donde cayó el dedo; el dibujo tiembla al revés que la pieza.
        val cx = r.centerX(); val cy = r.centerY(); val half = r.width() / 2f
        drip.set(cx - half * (1f + 0.07f * t.wob), cy - half * (1f - 0.07f * t.wob), cx + half * (1f + 0.07f * t.wob), cy + half * (1f - 0.07f * t.wob))
        val near = spread(c, t, drip, a); if (near > 0f) shine(c, drip, half, a * near, 1f, mine)
        sway(c, t, cx, cy) { icons.act(c, kind(t.id), cx, cy, 25f * d, blend(near), a * 0.94f, t.turn) }
        val x = r.right + 9f * d; val room = b.right - 9f * d - x; val said = title(t.id)
        // El nombre entero: si no cabe, un poco más pequeño antes que cortado.
        val full = name.textSize; name.textSize = full * (room / name.measureText(said)).coerceIn(0.8f, 1f)
        name.color = ink; name.alpha = (240 * a).toInt(); c.drawText(TextUtils.ellipsize(said, name, room, TextUtils.TruncateAt.END).toString(), x, b.centerY() - 2f * d, name); name.textSize = full
        note.color = ink; note.alpha = (160 * a).toInt(); c.drawText(if (switches.on(t.id)) L("Activado", "On") else L("Apagado", "Off"), x, b.centerY() + 14f * d, note)
    }
    private fun round(c: Canvas, t: Tile, soft: Shader, a: Float, tx: Float, ty: Float) {
        val b = t.box; val q = b.width() / 2f
        pane.draw(c, b, q, soft, a, tx, ty)
        r.set(b); r.inset(0.5f * d, 0.5f * d); val near = spread(c, t, r, a * 0.96f); shine(c, b, q, a, near, t.push.coerceIn(0f, 1f))
        sway(c, t, b.centerX(), b.centerY()) { icons.act(c, kind(t.id), b.centerX(), b.centerY(), 27f * d, blend(near), a * 0.94f, t.turn) }
    }
    private val drip = RectF()
    private inline fun sway(c: Canvas, t: Tile, x: Float, y: Float, draw: () -> Unit) { c.save(); c.scale(1f - 0.13f * t.wob, 1f + 0.13f * t.wob, x, y); draw(); c.restore() }
    /** El nombre, quieto: lo que tiembla es la pieza. */
    private fun under(c: Canvas, t: Tile, a: Float) {
        val text = title(t.id)
        label.textScaleX = ((t.box.width() + 4f * d) / label.measureText(text)).coerceAtMost(1f)
        label.alpha = (235 * a).toInt(); c.drawText(text, t.box.centerX(), t.box.bottom + 16f * d + (1f - a) * 22f * d, label)
        label.textScaleX = 1f
    }

    private fun kind(k: Switches.Id) = when (k) {
        Switches.Id.WIFI -> SysIcons.Kind.WIFI; Switches.Id.BLUE -> SysIcons.Kind.BLUE; Switches.Id.DATA -> SysIcons.Kind.DATA; Switches.Id.DND -> SysIcons.Kind.MOON
        Switches.Id.TORCH -> SysIcons.Kind.TORCH; Switches.Id.PLACE -> SysIcons.Kind.PLACE; Switches.Id.PLANE -> SysIcons.Kind.PLANE; Switches.Id.NFC -> SysIcons.Kind.NFC
        Switches.Id.SOUND -> when (switches.ringer) { AudioManager.RINGER_MODE_NORMAL -> SysIcons.Kind.RING; AudioManager.RINGER_MODE_VIBRATE -> SysIcons.Kind.VIBRATE; else -> SysIcons.Kind.SILENT }
        Switches.Id.ROTATE -> if (switches.on(k)) SysIcons.Kind.ROTATE else SysIcons.Kind.LOCKED
        Switches.Id.DARK -> SysIcons.Kind.DARK; Switches.Id.HOTSPOT -> SysIcons.Kind.HOTSPOT; Switches.Id.CAPTURE -> SysIcons.Kind.CAPTURE; Switches.Id.LOCK -> SysIcons.Kind.POWER
        Switches.Id.RECORD -> if (ScreenFilm.active) SysIcons.Kind.STOP else SysIcons.Kind.RECORD
        Switches.Id.HWALUX -> SysIcons.Kind.SPARK; Switches.Id.REMOTE -> SysIcons.Kind.REMOTE; Switches.Id.SETTINGS -> SysIcons.Kind.GEAR
    }
    private fun title(k: Switches.Id) = when (k) {
        Switches.Id.WIFI -> "Wi‑Fi"; Switches.Id.BLUE -> "Bluetooth"; Switches.Id.DATA -> L("Datos", "Data"); Switches.Id.DND -> L("No molestar", "Focus")
        Switches.Id.TORCH -> L("Linterna", "Torch"); Switches.Id.PLACE -> L("Ubicación", "Location"); Switches.Id.PLANE -> L("Avión", "Airplane"); Switches.Id.NFC -> "NFC"
        Switches.Id.SOUND -> when (switches.ringer) { AudioManager.RINGER_MODE_NORMAL -> L("Sonido", "Sound"); AudioManager.RINGER_MODE_VIBRATE -> L("Vibración", "Vibrate"); else -> L("Silencio", "Silent") }
        Switches.Id.ROTATE -> if (switches.on(k)) L("Giro", "Rotate") else L("Sin giro", "Locked")
        Switches.Id.DARK -> L("Oscuro", "Dark"); Switches.Id.HOTSPOT -> L("Zona Wi‑Fi", "Hotspot"); Switches.Id.CAPTURE -> L("Captura", "Capture"); Switches.Id.LOCK -> L("Bloquear", "Lock")
        Switches.Id.RECORD -> if (ScreenFilm.active) L("Detener", "Stop") else L("Grabar", "Record")
        Switches.Id.HWALUX -> "Hwalux"; Switches.Id.REMOTE -> L("Control", "Remote"); Switches.Id.SETTINGS -> L("Ajustes", "Settings")
    }

    // ---------------- Toque ----------------

    private var held: Tile? = null
    /** El dedo cae en una pieza: crece y se enciende ya. */
    fun press(x: Float, y: Float): Boolean {
        for (i in 0..2) if (hypot(x - keys[i * 2], y - keys[i * 2 + 1]) < 22f * d) { keyDown = i; face.press(i); return true }
        val t = tiles.firstOrNull { it.box.contains(x, y) } ?: return song.contains(x, y)
        // En las anchas lo que se colorea es el círculo del icono, a la izquierda.
        t.tapX = x - (if (t.round) t.box.centerX() else t.box.left + t.box.height() / 2f); t.tapY = y - t.box.centerY(); t.tapAt = SystemClock.uptimeMillis()
        t.downX = x; t.downY = y; held = t; t.squash.start(t.push, 1f, 0f, 0.20f, 0.85f, 0.01f); return true
    }
    /** Se levanta o se arrepiente: vuelve con un poco de rebote. */
    fun lift() {
        held?.let { it.tapAt = SystemClock.uptimeMillis(); it.squash.start(it.push, 0f, 0f, 0.36f, 0.38f, 0.004f) }; held = null
        if (keyDown >= 0) face.lift(keyDown); keyDown = -1
    }
    fun under(): Switches.Id? = held?.id
    /** El sitio de un control, del que nace su ventana. */
    fun spot(k: Switches.Id): RectF = RectF(tiles.first { it.id == k }.box)
    val top: Float get() = song.top
    /** 0 anterior, 1 pausa, 2 siguiente, 3 la tarjeta; -1, ninguno. */
    fun key(x: Float, y: Float): Int { for (i in 0..2) if (hypot(x - keys[i * 2], y - keys[i * 2 + 1]) < 22f * d) return i; return if (song.contains(x, y)) 3 else -1 }

    companion object {
        private const val PILL = 146f
        private val LYING = listOf(Switches.Id.DATA, Switches.Id.DND, Switches.Id.TORCH, Switches.Id.SOUND, Switches.Id.ROTATE, Switches.Id.RECORD)
        /** El ancho de los controles con el teléfono de lado. */
        fun span(face: Float, d: Float) = face + (2 * GAP + PILL + Levels.PAIR) * d
        const val SIDE = 20f; const val GAP = 12f; const val KEYS = 28f; private const val ROUND = 60f; private const val ROW = 88f
        /** Hasta dónde llega la luz del dedo, en dp. */
        private const val REACH = 128f
        /** Los mismos dos tonos que [hueOf], con el frente un poco más claro mientras avanza. */
        private const val FLOW = """
            uniform float4 box; uniform float2 seed; uniform float2 edge;
            uniform float3 toneA; uniform float3 toneB;
            half4 main(float2 p) {
                float2 u = (p - box.xy) / box.zw;
                float m = clamp((edge.x - distance(p, seed)) / edge.y, 0.0, 1.0); m = m * m * (3.0 - 2.0 * m);
                float3 tone = mix(toneA, toneB, clamp((u.x + u.y) * 0.5, 0.0, 1.0));
                tone = mix(tone, float3(1.0), 0.45 * m * (1.0 - m));
                return half4(half3(tone * m), half(m));
            }"""
    }
}
