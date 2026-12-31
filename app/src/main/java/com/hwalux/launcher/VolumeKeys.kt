package com.hwalux.launcher

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.annotation.SuppressLint
import android.app.KeyguardManager
import android.content.ComponentName
import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.PixelFormat
import android.graphics.PointF
import android.graphics.Shader
import android.hardware.camera2.CameraManager
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import java.util.concurrent.Executors

/**
 * EXPERIMENTAL, apagado de serie: los botones de volumen enseñan la barra de cristal a su lado, en vez del control del teléfono.
 *
 * Android solo entrega esas teclas, antes que a nadie, a un servicio de accesibilidad que lo pida. Se piden solo con esto encendido, y de
 * todas las que lleguen se miran las dos de volumen: cualquier otra sigue su camino sin leerse. Tampoco se tocan cuando son para otra
 * cosa: el timbre, una alarma, la cámara (ahí disparan), el sonido que suena en otro aparato, WhatsApp con el teléfono en vibración (ahí
 * devuelven el sonido a los estados) o el teléfono bloqueado. En una llamada
 * mueven su volumen y no el de la música.
 */
internal class VolumeKeys(private val svc: AccessibilityService, private val panel: () -> Shade?) {
    private val wm = svc.getSystemService(WindowManager::class.java)
    private val km = svc.getSystemService(KeyguardManager::class.java)
    private val audio = svc.getSystemService(AudioManager::class.java)
    private val main = Handler(Looper.getMainLooper())
    private val d = svc.resources.displayMetrics.density
    private var lane = AudioManager.STREAM_MUSIC
    private var steps = audio.getStreamMaxVolume(lane).coerceAtLeast(1); private var least = 0
    private var calling = false
    /** Qué volumen toca ahora. Hasta Android 15, la voz por unos auriculares Bluetooth iba en un canal propio que no es público. */
    private fun choose() {
        val m = audio.mode; calling = m == AudioManager.MODE_IN_CALL || m == AudioManager.MODE_IN_COMMUNICATION
        val to = when {
            !calling -> AudioManager.STREAM_MUSIC
            android.os.Build.VERSION.SDK_INT < 36 && audio.communicationDevice?.type == android.media.AudioDeviceInfo.TYPE_BLUETOOTH_SCO -> 6
            else -> AudioManager.STREAM_VOICE_CALL
        }
        if (to != lane) { lane = to; steps = audio.getStreamMaxVolume(to).coerceAtLeast(1); least = audio.getStreamMinVolume(to); set = 0L }
        view?.levels?.lane(lane, calling)
    }

    /** Con la cámara en uso las teclas son su disparador, sea la app que sea. */
    private val lenses = HashSet<String>()
    private val fast: Float = try { svc.getSystemService(android.hardware.display.DisplayManager::class.java).getDisplay(0).supportedModes.maxOf { it.refreshRate } } catch (_: Throwable) { 0f }
    private val lens = object : CameraManager.AvailabilityCallback() {
        override fun onCameraUnavailable(id: String) { lenses.add(id) }
        override fun onCameraAvailable(id: String) { lenses.remove(id) }
    }

    fun start() {
        listen(true); AudioOut.begin(svc)
        Log.i(TAG, "botones de volumen pedidos")
        main.postDelayed(prepare, 1500L)
        try { svc.getSystemService(CameraManager::class.java).registerAvailabilityCallback(lens, main) } catch (_: Throwable) { }
    }
    fun stop() {
        listen(false); let(); drop(); main.removeCallbacks(prepare); spare = null
        try { svc.getSystemService(CameraManager::class.java).unregisterAvailabilityCallback(lens) } catch (_: Throwable) { }
    }
    private fun listen(on: Boolean) = try {
        val f = AccessibilityServiceInfo.FLAG_REQUEST_FILTER_KEY_EVENTS
        svc.serviceInfo = svc.serviceInfo.apply { flags = if (on) flags or f else flags and f.inv() }
    } catch (t: Throwable) { Log.w(TAG, "Sin botones de volumen", t); Unit }

    // ---------------- Teclas ----------------

    /** La tecla que se está pulsando y es nuestra; hacia dónde va. */
    private var taken = 0
    private var way = 0
    private var level = 0
    /** Lo que tardó en llegar la pulsación: Android retiene «subir» unos 150 ms, por si es un atajo con el botón de encender. */
    private var late = 0L
    private val again = object : Runnable { override fun run() { if (taken == 0) return; step(); main.postDelayed(this, REPEAT_MS) } }

    /** Devuelve si nos la quedamos. Soltarla va con quien se quedó la pulsación. */
    fun key(e: KeyEvent): Boolean {
        val k = e.keyCode
        if (k != KeyEvent.KEYCODE_VOLUME_UP && k != KeyEvent.KEYCODE_VOLUME_DOWN) return false
        if (e.action == KeyEvent.ACTION_UP) { if (k != taken) return false; let(); return true }
        if (e.action != KeyEvent.ACTION_DOWN) return false
        if (k == taken) return true
        // Las dos a la vez son un atajo del teléfono.
        if (taken != 0) { let(); return false }
        val t0 = SystemClock.uptimeMillis(); val mine = ours(); val t1 = SystemClock.uptimeMillis()
        if (t1 - e.eventTime > 24L) Log.i(TAG, "tecla: llegó a los ${t0 - e.eventTime} ms, comprobada en ${t1 - t0}")
        if (!mine) { drop(); return false }
        late = (t0 - e.eventTime).coerceIn(0L, LATE_MS)
        taken = k; way = if (k == KeyEvent.KEYCODE_VOLUME_UP) 1 else -1
        choose()
        level = audio.getStreamVolume(lane).let { if (SystemClock.uptimeMillis() - set < 300L) level else it }
        step(); main.postDelayed(again, HOLD_MS)
        return true
    }
    private fun let() { taken = 0; main.removeCallbacks(again); idle() }

    private fun ours(): Boolean = try {
        // En una videollamada la cámara también está en uso, pero ahí nadie dispara con las teclas.
        val m = audio.mode; val talk = m == AudioManager.MODE_IN_CALL || m == AudioManager.MODE_IN_COMMUNICATION
        !km.isKeyguardLocked && (talk || !wakes()) && (m == AudioManager.MODE_NORMAL && lenses.isEmpty() || talk && "camera" !in app) &&
            audio.activePlaybackConfigurations.none { it.audioAttributes.usage == AudioAttributes.USAGE_ALARM || it.audioAttributes.usage == AudioAttributes.USAGE_NOTIFICATION_RINGTONE } && (talk || !elsewhere())
    } catch (_: Throwable) { false }
    /**
     * En vibración o silencio, WhatsApp enseña los estados sin sonido hasta que recibe una de estas teclas. Quedárnosla los dejaba mudos,
     * por mucho que subiera el volumen: ahí la tecla es suya, y sale el control del teléfono.
     */
    private fun wakes() = app in SILENT_APPS && audio.ringerMode != AudioManager.RINGER_MODE_NORMAL
    /** Lo que suena está en una tele o un altavoz con su propio volumen. */
    private fun elsewhere(): Boolean = try {
        svc.getSystemService(MediaSessionManager::class.java).getActiveSessions(ComponentName(svc, BadgeService::class.java)).firstOrNull()?.playbackInfo?.playbackType == MediaController.PlaybackInfo.PLAYBACK_TYPE_REMOTE
    } catch (_: Throwable) { false }

    /** Cuándo se cambió por última vez: Android tarda un poco en contar el valor nuevo. */
    private var set = 0L
    private fun step() {
        val to = (level + way).coerceIn(least, steps); val edge = if (to == level) way else 0; val from = level
        level = to; set = SystemClock.uptimeMillis()
        val v = to / steps.toFloat()
        if (!calling && panel()?.loud(v, edge) == true) drop() else show(v, edge, from / steps.toFloat())
        // Después de enseñarla: mientras Android cambia el volumen, unos 45 ms, hace esperar a quien le pregunte algo de sonido.
        if (edge == 0) { val up = way > 0; val s = lane; work.execute { if (s == AudioManager.STREAM_MUSIC) apply(to, up) else talk(s, to, up) } }
    }
    private fun talk(s: Int, to: Int, up: Boolean) {
        try {
            audio.setStreamVolume(s, to, 0); if (audio.getStreamVolume(s) == to) return
            // El teléfono lleva la voz por otro canal: se le pide un paso en lo que esté sonando, y la barra enseña lo que quedó de verdad.
            audio.adjustSuggestedStreamVolume(if (up) AudioManager.ADJUST_RAISE else AudioManager.ADJUST_LOWER, AudioManager.USE_DEFAULT_STREAM_TYPE, 0)
            val real = audio.getStreamVolume(s); Log.i(TAG, "volumen de llamada: pedido $to, quedó $real"); main.post { level = real; view?.levels?.nudge(real / steps.toFloat(), 0) }
        } catch (t: Throwable) { Log.w(TAG, "Sin cambiar el volumen de la llamada", t) }
    }
    private fun apply(to: Int, up: Boolean) {
        try {
            audio.setStreamVolume(AudioManager.STREAM_MUSIC, to, 0)
            // Con auriculares, el teléfono no deja pasar de cierto volumen sin avisar del riesgo: ese aviso es suyo y tiene que salir.
            if (up && audio.getStreamVolume(AudioManager.STREAM_MUSIC) < to) {
                audio.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_RAISE, AudioManager.FLAG_SHOW_UI)
                val real = audio.getStreamVolume(AudioManager.STREAM_MUSIC); main.post { level = real; let(); view?.levels?.nudge(real / steps.toFloat(), 0) }
            }
        } catch (t: Throwable) { Log.w(TAG, "Sin cambiar el volumen", t) }
    }

    // ---------------- La barra ----------------

    private var view: Pill? = null
    private var turn = 0
    /** Hecha de antemano y guardada, con sus sombreadores: así pulsar solo tiene que sacarla. */
    private var spare: Pill? = null
    private fun night() = Prefs.isDark(svc)
    private fun look() = HomeSettings.load(svc).let { listOf(it.blurDp, it.refractDp, it.tintPct, Shade.lightTint(svc), Palettes.index(svc)) }
    /** Se rehace, sin prisa, si cambió el tono o el cristal que eligió la persona. */
    private val prepare = Runnable { val s = spare; if (view == null && (s == null || s.dark != night() || s.look != look())) spare = Pill(night()) }
    private val leave = Runnable { view?.go(false) }
    private fun idle() { main.removeCallbacks(leave); if (taken == 0 && view?.touching != true) main.postDelayed(leave, STAY_MS) }

    /** Qué pantalla hay detrás: cambia con cada app, y con ella deja de valer la imagen que la barra dobla en su cristal. */
    private var scene = 0
    private var movedAt = -10_000L
    /**
     * Detrás hay otra cosa, y la barra seguía con el fondo de la app anterior. Se recoge por donde vino; quedarse y cambiar de cristal parecía
     * que se volvía a crear. Si el dedo sigue en ella o en el botón, se queda, en cristal liso.
     */
    fun moved(pkg: String? = null) {
        if (pkg != null) app = pkg
        scene++; movedAt = SystemClock.uptimeMillis()
        val v = view ?: return; v.stale = true
        if (taken == 0 && !v.touching) { main.removeCallbacks(leave); v.go(false) } else v.plain()
    }
    /**
     * Se tocó la pantalla fuera de la barra: lo de detrás está a punto de moverse (pasar de un video a otro, bajar por una lista) y la app es la
     * misma, así que nadie más avisa. Se recoge y suelta a la vez la imagen, que si no sale arrastrando un trozo de lo anterior. Android solo
     * cuenta que hubo un toque, no dónde ni en qué app.
     */
    private fun touchedOutside() {
        // Si ya se va a recoger, ocultamos de una vez sin lanzar a la vez el resorte de plain() contra el de salida.
        val v = view
        if (v != null && taken == 0 && !v.touching) moved() else { v?.plain(); moved() }
    }

    /** La app de delante, y hasta cuándo se da por hecho que lo suyo se mueve solo. Vive en memoria y no se guarda. */
    private var app = ""
    private val lively = HashMap<String, Long>()
    /** Una muestra diminuta de lo que hay justo al lado de la barra, para saber si detrás se mueve algo sin que nadie toque: un video. */
    private var probe: IntArray? = null
    private var looks = 0
    private val watch = object : Runnable {
        override fun run() {
            val v = view ?: return; val before = probe ?: return; val me = turn; val at = scene
            if (v.stale || !v.standing) return
            val spot = spot()
            shoot({ near(it, spot) }) { now ->
                if (me != turn || at != scene || now == null) return@shoot
                val gap = apart(before, now)
                if (gap > MOVES) { Log.i(TAG, "tras la barra se mueve algo ($gap): cristal liso"); lively[app] = SystemClock.uptimeMillis() + LIVELY_MS; view?.let { it.stale = true; it.plain() } }
                else if (++looks < 2) main.postDelayed(this, 580L)
            }
        }
    }
    /** Pide la pantalla, saca de ella lo que haga falta en otro hilo y lo entrega en el principal. */
    private fun <T> shoot(take: (Bitmap) -> T?, done: (T?) -> Unit) = try {
        svc.takeScreenshot(0, sight, object : AccessibilityService.TakeScreenshotCallback {
            override fun onSuccess(r: AccessibilityService.ScreenshotResult) {
                val got = try { Bitmap.wrapHardwareBuffer(r.hardwareBuffer, r.colorSpace)?.let { b -> try { take(b) } finally { b.recycle() } } } catch (_: Throwable) { null }
                r.hardwareBuffer.close(); main.post { done(got) }
            }
            override fun onFailure(code: Int) { Log.i(TAG, "volumen sin imagen del fondo: $code") }
        })
    } catch (_: Throwable) { }
    /** La franja a la izquierda de la barra, pasada su sombra: la barra misma no puede contar como movimiento. */
    private fun near(b: Bitmap, s: PointF): IntArray? {
        val right = s.x - (WIDE / 2f + EDGE + 4f) * d; val left = maxOf(0f, right - 90f * d); val top = maxOf(0f, s.y - Levels.HIGH / 2f * d); val low = minOf(b.height.toFloat(), s.y + Levels.HIGH / 2f * d)
        val w = 16; val h = 32; val p = android.graphics.Picture()
        p.beginRecording(w, h).let { c -> c.scale(w / (right - left), h / (low - top)); c.translate(-left, -top); c.drawBitmap(b, 0f, 0f, android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG)) }; p.endRecording()
        val part = Bitmap.createBitmap(p, w, h, Bitmap.Config.HARDWARE); val soft = part.copy(Bitmap.Config.ARGB_8888, false); part.recycle()
        return soft?.let { val px = IntArray(w * h); it.getPixels(px, 0, w, 0, 0, w, h); it.recycle(); px }
    }
    private fun apart(a: IntArray, b: IntArray): Int {
        var sum = 0
        for (i in a.indices) for (s in intArrayOf(16, 8, 0)) sum += kotlin.math.abs((a[i] shr s and 255) - (b[i] shr s and 255))
        return sum / a.size
    }

    private fun show(v: Float, edge: Int, from: Float) {
        val old = view
        if (old != null) { main.removeCallbacks(leave); if (old.stale) old.plain(); old.go(true); old.levels.nudge(v, edge); if (taken == 0) idle(); return }
        val me = ++turn; val t0 = SystemClock.uptimeMillis(); val spot = spot(); val at = scene
        val dark = night()
        // Primero se pide la imagen de detrás y enseguida sale la barra, sin esperarla: la imagen se toma antes de que la ventana llegue a
        // pintarse. Esperarla retrasaba la barra unos 100 ms en cada pulsación. El cristal que dobla lo de detrás entra encima al llegar.
        // Recién cambiada la app, lo de detrás aún se mueve y la imagen sería la de antes: sale lisa.
        // Y donde hace nada se vio un video, también: la imagen sería vieja nada más tomarla.
        probe = null; looks = 0; main.removeCallbacks(watch)
        if (t0 - movedAt > SETTLE_MS && (lively[app] ?: 0L) < t0) shoot({ b -> Blurred.around(b, d, dark, HomeSettings.load(svc).blurDp * Levels.FROST, spot.x, spot.y)?.let { it to near(b, spot) } }) { got ->
            if (me == turn && at == scene && got != null) { view?.behind(got.first); probe = got.second; main.postDelayed(watch, LOOK_MS) }
        }
        // Sale con el volumen de antes, para que se la vea subir desde ahí.
        val p = spare?.takeIf { it.dark == dark && it.look == look() } ?: Pill(dark)
        spare = null; p.levels.lane(lane, calling); p.aim(spot, t0, from)
        try { wm.addView(p, p.place()) } catch (t: Throwable) { Log.w(TAG, "Sin barra de volumen", t); p.levels.stop(); return }
        view = p; p.go(true); p.levels.fresh(); p.levels.nudge(v, edge); idle()
    }
    /**
     * El centro de la barra: junto a los botones, a la derecha y a la altura donde los teléfonos Huawei ponen su propio control (el 30 %).
     * Android no dice dónde están los botones. En horizontal quedan arriba o abajo: ahí, a la derecha y centrada.
     */
    private fun spot(): PointF {
        val b = wm.currentWindowMetrics.bounds; val w = b.width().toFloat(); val h = b.height().toFloat()
        return PointF(w - (GAP + WIDE / 2f) * d, if (h > w) maxOf(h * 0.30f, (Levels.HIGH / 2f + 48f) * d) else h / 2f)
    }
    private fun drop() {
        turn++; main.removeCallbacks(leave); main.removeCallbacks(watch)
        val p = view ?: return
        view = null; p.quit()
        try { wm.removeViewImmediate(p); spare = p } catch (_: Throwable) { }
        main.removeCallbacks(prepare); main.postDelayed(prepare, 700L)
    }

    private inner class Pill(val dark: Boolean) : View(svc) {
        val look = look()
        val levels = Levels(svc, d, dark, true, { }) { invalidate() }
        private var since = 0L; private var spot = PointF()
        /** Lista para salir en [s], como recién hecha. */
        fun aim(s: PointF, now: Long, from: Float) {
            spot = s; since = now; key = -24f * way; drawn = false; near = null; clear = 0f; stale = false; shown = 0f; here = false; touching = false
            x0 = (s.x - (WIDE / 2f + EDGE) * d).toInt(); y0 = (s.y - high / 2f).toInt(); levels.start(from)
        }
        private var near: Shader? = null
        private var clear = 0f
        private val clearing = Spring { v -> clear = v; invalidate() }
        fun behind(s: Shader) { near = s; clearing.start(0f, 1f, 0f, 0.16f, 1f, 0.004f) }
        /** Lo de detrás ya no es lo que dobla su cristal. */
        var stale = false
        fun plain() { if (near != null) clearing.start(clear, 0f, 0f, 0.14f, 1f, 0.004f) { near = null; invalidate() } }
        private var drawn = false
        /** Hasta el borde de la pantalla, que es de donde sale. */
        private val wide = ((WIDE + GAP + EDGE) * d).toInt(); private val high = ((Levels.HIGH + 2 * EDGE) * d).toInt()
        private var x0 = 0; private var y0 = 0
        private var shown = 0f
        /** De qué lado del centro nace: subir es el botón de arriba y bajar, el de abajo. */
        private var key = 0f
        private val pop = Spring { v -> shown = v; invalidate() }
        private var here = false
        val standing get() = here
        var touching = false
            private set
        private var downY = 0f

        fun place() = WindowManager.LayoutParams(wide, high, WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH or WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED, PixelFormat.TRANSLUCENT).apply {
            gravity = Gravity.TOP or Gravity.START; x = x0; y = y0; fitInsetsTypes = 0
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            title = "Hwalux volumen"
            // Sin pedirlo, el teléfono puede dejar la pantalla a su ritmo lento y la barra va a tirones.
            preferredRefreshRate = fast
        }
        fun go(on: Boolean) {
            if (on == here) return
            here = on
            // Nace ya asomada, y tanto más salida cuanto más tarde llegó la tecla: desde una astilla parecía que iba por detrás del dedo.
            if (on) { shown = maxOf(shown, 0.20f + 0.26f * late / LATE_MS); pop.start(shown, 1f, maxOf(pop.speed, 4f), 0.21f, 0.8f, 0.003f) }
            else {
                // Al ocultarse frenamos capturas de fondo, el cambio de cristal y el rebote inferior para evitar tirones.
                main.removeCallbacks(watch); clearing.cancel(); levels.calm()
                pop.start(shown, 0f, pop.speed, 0.20f, 1f, 0.004f) { if (view === this) drop() }
            }
        }
        init { if (android.os.Build.VERSION.SDK_INT >= 35) requestedFrameRate = REQUESTED_FRAME_RATE_CATEGORY_HIGH }
        fun quit() { pop.cancel(); clearing.cancel(); levels.stop() }

        override fun onDraw(c: Canvas) {
            if (!drawn) { drawn = true; Log.i(TAG, "volumen a la vista en ${SystemClock.uptimeMillis() - since} ms") }
            // Se mueve la barra y no el lienzo: así lo que se ve a través de ella es siempre lo que tiene detrás.
            c.translate(-x0.toFloat(), -y0.toFloat())
            levels.birth(c, shown, spot.x + (WIDE / 2f + GAP) * d, spot.y + key * d, spot.x, WIDE * d, spot.y + Levels.HIGH / 2f * d, near, clear)
        }
        override fun onConfigurationChanged(n: Configuration) { super.onConfigurationChanged(n); post { if (view === this) drop() } }

        /** Y se puede seguir con el dedo. */
        @SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(e: MotionEvent): Boolean {
            when (e.actionMasked) {
                MotionEvent.ACTION_OUTSIDE -> if (view === this) touchedOutside()
                MotionEvent.ACTION_DOWN -> { touching = levels.grab(e.x + x0, e.y + y0); downY = e.y; if (touching) main.removeCallbacks(leave) }
                MotionEvent.ACTION_MOVE -> if (touching && levels.move(downY - e.y)) performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> if (touching) { levels.release(e.actionMasked == MotionEvent.ACTION_UP); touching = false; idle() }
            }
            return true
        }
    }

    companion object {
        private const val TAG = "HwaluxPanel"
        /** Encendido por la persona en Ajustes → Avisos. */
        const val ON = "volume_keys"
        private val SILENT_APPS = setOf("com.whatsapp", "com.whatsapp.w4b")
        fun wanted(ctx: Context) = ctx.getSharedPreferences(HomeSettings.FILE, Context.MODE_PRIVATE).getBoolean(ON, false)
        /** Alrededor de la barra, para su sombra y para cuando se hincha. */
        private const val EDGE = 24f
        /** Su ancho y lo que se separa del borde. */
        private const val WIDE = 58f; private const val GAP = 14f
        private const val HOLD_MS = 380L; private const val REPEAT_MS = 60L
        private const val STAY_MS = 1500L
        private const val LATE_MS = 160L
        /** Lo que tarda en asentarse una app al entrar. */
        private const val SETTLE_MS = 450L
        /** Cuándo se vuelve a mirar si detrás se mueve algo: Android no da dos imágenes en menos de un tercio de segundo. */
        private const val LOOK_MS = 400L
        /** Desde qué diferencia media (suma de los tres colores) cuenta como movimiento: la luz del escritorio, que apenas varía, no llega. */
        private const val MOVES = 14
        private const val LIVELY_MS = 180_000L
        private val work = Executors.newSingleThreadExecutor()
        /** Aparte, para que el cristal no espere a que Android acabe de cambiar el volumen. */
        private val sight = Executors.newSingleThreadExecutor()
    }
}
