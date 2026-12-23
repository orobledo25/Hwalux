package com.hwalux.launcher

import android.accessibilityservice.AccessibilityService
import android.annotation.SuppressLint
import android.app.KeyguardManager
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.text.TextPaint
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * Cápsula de música sobre la cámara, encima de cualquier app. Cerrada ocupa solo la franja de la cámara, que el sistema deja
 * siempre libre (iconos de avisos, su cápsula en vivo, el reloj desplazado): un anillo negro con un halo que respira en el
 * color de la carátula. Al tocarla se abre en una tarjeta de cristal con lo que suena y sus controles; nunca se ensancha sola.
 * Deslizar hacia abajo sobre ella abre el panel de avisos, que es lo que haría ese trozo de la barra.
 *
 * Son dos ventanas: la del anillo, pequeña y quieta sobre la cámara, y la de la tarjeta, del ancho de la pantalla, que solo
 * existe mientras está abierta. Así ninguna se mueve: si una ventana cambiara de sitio, el sistema la dibujaría un instante
 * donde estaba y la tarjeta parecería salir de un lado. Quieta no dibuja nada; sonando, solo el halo, a pocos cuadros.
 */
internal class MusicIsland(private val svc: AccessibilityService) {
    private val wm = svc.getSystemService(WindowManager::class.java)
    private val km = svc.getSystemService(KeyguardManager::class.java)
    private val pm = svc.getSystemService(PowerManager::class.java)
    private val main = Handler(Looper.getMainLooper())
    private val d = svc.resources.displayMetrics.density
    private var ringView: RingView? = null
    private var cardView: CardView? = null

    /** La app que está delante: dentro de la propia app de música no hace falta. */
    var front: String? = null
        set(v) { field = v; update() }
    /** Pantalla completa (vídeo, juego, cámara): la barra de arriba no se ve. */
    private var full = false
    private var lastPlaying = 0L
    private val recheck = Runnable { update() }
    /** Lo último que se dejó en el registro: solo se apunta cuando cambia. */
    private var said = ""

    private var shown = false
    private var opened = false
    /** La tarjeta ya se dibujó: el anillo de debajo deja de hacerlo. */
    private var cardDrawn = false
    /** 0 cerrada, 1 abierta; un poco más de 1 en el rebote de la gota. */
    private var open = 0f
    private val spring = Spring { x -> open = x; cardView?.invalidate() }
    /**
     * Al cerrarse no hay muelle: frenaría al final y parecería quedarse un momento antes de irse. Empieza suave y acelera
     * hacia la cámara, como si se la tragara, y acaba a la hora justa.
     */
    private var shutFrom = 1f
    private val shut: Timeline = Timeline { s, last ->
        val p = (s / SHUT_S).coerceIn(0f, 1f)
        open = shutFrom * (1f - p * kotlin.math.sqrt(p))
        cardView?.invalidate()
        if (last) closed()
    }
    private val moving: Boolean get() = spring.isRunning || shut.isRunning
    private val autoClose = Runnable { close() }

    // Geometría, en coordenadas de la pantalla.
    private var screenW = 0
    private var cx = 0f; private var cy = 0f; private var ring = 0f
    private val card = RectF()
    /**
     * Cerrada: el anillo de la cámara o, ancha, una pastilla que crece igual a los dos lados, con la carátula a la izquierda
     * y las barras (o la pausa) a la derecha, para que se sepa qué hay aunque no suene. Centrada y corta, deja libres el reloj
     * y los iconos del sistema.
     */
    private val pill = RectF()
    /** La pastilla a todo su ancho: la ventana mide siempre esto, para no moverse cuando la pastilla se encoge. */
    private val box = RectF()
    private var wide = true
    /**
     * Cuánto se abre la pastilla ancha: 1 entera, 0 solo el halo de la cámara. El sistema pone los iconos de avisos desde el reloj
     * hasta la cámara sin saber de la cápsula: cuando ya no caben a su lado, se encoge, y vuelve a abrirse al irse los avisos.
     */
    private var fit = 1f
    private var fitTo = 1f
    private var fitFrom = 1f
    private val fitting: Timeline = Timeline { s, _ ->
        val p = (s / FIT_S).coerceIn(0f, 1f)
        fit = fitFrom + (fitTo - fitFrom) * (p * p * (3f - 2f * p))
        shape(); ringView?.invalidate(); cardView?.invalidate()
    }
    private val pillArt = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val pillInk = Paint(Paint.ANTI_ALIAS_FLAG)
    private val pillClip = Path()
    private val pillSrc = Rect()
    private val pillDst = RectF()

    fun start() {
        if (ringView != null) return
        LockMusic.island = Runnable { update() }
        LockMusic.start(svc)
        measure()
        BarIcons.listener = Runnable { refit() }
        val v = RingView()
        try { wm.addView(v, ringParams(false)); ringView = v } catch (_: Throwable) { LockMusic.island = null; return }
        update()
    }

    fun stop() {
        main.removeCallbacks(recheck); main.removeCallbacks(autoClose); spring.cancel(); shut.cancel(); fitting.cancel()
        LockMusic.island = null; BarIcons.listener = null
        if (LockMusic.listener == null) LockMusic.stop()
        removeCard()
        ringView?.let { it.removeCallbacks(null); try { wm.removeViewImmediate(it) } catch (_: Throwable) { } }
        ringView = null; shown = false; opened = false; open = 0f
    }

    /** Si se ve o no, y lo que enseña. */
    fun update() {
        val v = ringView ?: return
        val t = LockMusic.track
        val now = SystemClock.uptimeMillis()
        if (t?.playing == true) lastPlaying = now
        main.removeCallbacks(recheck)
        val kept = t != null && !t.playing && lastPlaying > 0L && now - lastPlaying < KEEP_MS
        if (kept) main.postDelayed(recheck, KEEP_MS - (now - lastPlaying) + 50L)
        val landscape = svc.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        val inter = pm.isInteractive; val locked = km.isKeyguardLocked; val own = front != null && front == LockMusic.playingApp
        val on = t != null && (t.playing || kept) && inter && !locked && !landscape && !full && !own
        val why = "isla visible=$on música=${t != null} suena=${t?.playing} pausa=$kept encendida=$inter bloqueo=$locked horizontal=$landscape completa=$full propia=$own"
        if (why != said) { said = why; android.util.Log.i("Hwalux", why) }
        if (on != shown) {
            shown = on
            if (!on) { spring.cancel(); shut.cancel(); opened = false; open = 0f; main.removeCallbacks(autoClose); removeCard() }
            try { wm.updateViewLayout(v, ringParams(on)) } catch (_: Throwable) { }
        }
        v.invalidate(); cardView?.invalidate()
    }

    private fun measure() {
        val m = wm.currentWindowMetrics
        screenW = m.bounds.width()
        val cut = m.windowInsets.displayCutout?.boundingRectTop?.takeIf { !it.isEmpty && it.top <= 0 }
        val sp = svc.getSharedPreferences(HomeSettings.FILE, android.content.Context.MODE_PRIVATE)
        val down = sp.getInt("island_y", 0).toFloat(); val grow = sp.getInt("island_size", 0).toFloat()
        // Huawei y Honor declaran un rectángulo más alto que el lente, que queda en su parte baja: ahí la cápsula baja un poco
        // y crece un poco para que el borde real de la cámara no asome. Si el sistema declara el círculo del lente, se usa tal cual.
        // Lo demás lo afina cada quien en Ajustes → Música.
        // Ancha (cámara y sensor 3D juntos, como en los Mate): la cápsula toma su alto y se estira a lo ancho para taparla entera.
        flat = 0f
        if (cut != null) {
            val tall = cut.height() > cut.width() * 1.3f
            val wideCut = cut.width() > cut.height() * 1.3f
            cx = cut.exactCenterX(); cy = cut.exactCenterY() + ((if (tall) DROP else 0f) + down) * d
            ring = (if (wideCut) cut.height() else cut.width()) / 2f + ((if (tall) 4f else 3f) + grow) * d
            if (wideCut) flat = (cut.width() - cut.height()) / 2f
        }
        else { cx = screenW / 2f; cy = 14f * d; ring = 14f * d }
        card.set(10f * d, 8f * d, screenW - 10f * d, 8f * d + CARD_H * d)
        wide = sp.getBoolean("island_wide", true)
        val side = if (wide) SIDE * d else 0f
        box.set(cx - ring - side - flat, cy - ring, cx + ring + side + flat, cy + ring)
        // Los que caben entre el reloj y la pastilla, según la cámara de cada teléfono: con una ancha (Mate) caben menos, quizá ninguno. Con la cámara a un lado no se sabe por dónde van los iconos: no se toca.
        val mid = cx > screenW * 0.4f && cx < screenW * 0.6f
        room = if (!wide || !mid || !sp.getBoolean("island_fit", true)) Int.MAX_VALUE
            else (kotlin.math.floor((box.left / d - ICONS_GAP - ICONS_FROM - ICON) / ICON_STEP).toInt() + 1).coerceAtLeast(0)
        fitting.cancel(); fitTo = if (BarIcons.count > room) 0f else 1f; fit = fitTo
        shape()
    }
    /** Cuántos iconos de avisos caben sin quedar debajo de la pastilla. */
    private var room = Int.MAX_VALUE
    private fun shape() {
        val side = if (wide) SIDE * d * fit else 0f
        pill.set(cx - ring - side - flat, cy - ring, cx + ring + side + flat, cy + ring)
    }
    /** Cambiaron los iconos de la barra: la pastilla se encoge o se abre, a la vista; si no se ve, ya queda como toca. */
    private fun refit() {
        val to = if (BarIcons.count > room) 0f else 1f
        if (to == fitTo) return
        android.util.Log.i("Hwalux", "isla iconos=${BarIcons.count} caben=$room ancha=${to == 1f}")
        fitFrom = fit; fitTo = to; fitting.cancel()
        if (shown) fitting.start(FIT_S, 1f) else { fit = to; shape() }
    }
    /** Lo que la cámara se alarga a cada lado de un círculo, si es ancha; 0 si es redonda. */
    private var flat = 0f

    private fun params(x: Int, w: Int, h: Int, touch: Boolean, name: String): WindowManager.LayoutParams {
        var flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
            WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH or WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED
        if (!touch) flags = flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        return WindowManager.LayoutParams(w, h, WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY, flags, PixelFormat.TRANSLUCENT).apply {
            gravity = Gravity.TOP or Gravity.START
            this.x = x; y = 0
            fitInsetsTypes = 0
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            setTitle(name)
        }
    }
    private fun ringParams(touch: Boolean): WindowManager.LayoutParams {
        val m = 12f * d
        return params((box.left - m).toInt(), (box.width() + 2 * m).toInt(), (box.bottom + m).toInt(), touch, "Hwalux música")
    }
    /** La tarjeta pide la frecuencia más alta de la pantalla mientras existe; el anillo, no. */
    private fun cardParams() = params(0, screenW, (card.bottom + 26f * d).toInt(), true, "Hwalux música abierta").apply { preferredRefreshRate = topRate }
    private val topRate: Float by lazy {
        try { svc.getSystemService(android.hardware.display.DisplayManager::class.java).getDisplay(android.view.Display.DEFAULT_DISPLAY).supportedModes.maxOf { it.refreshRate } } catch (_: Throwable) { 0f }
    }

    private fun openCard() {
        if (opened || !shown) return
        // Aún se estaba cerrando: la misma tarjeta vuelve a abrirse desde donde iba. Otra nueva dejaría la vieja olvidada
        // encima, y el anillo, creyéndose tapado, dejaría de latir.
        shut.cancel()
        if (cardView == null) {
            val v = CardView()
            try { wm.addView(v, cardParams()); cardView = v } catch (_: Throwable) { return }
        }
        opened = true
        spring.start(open, 1f, 0f, 0.46f, 0.74f, 0.002f)
        main.removeCallbacks(autoClose); main.postDelayed(autoClose, STAY_MS)
    }

    private fun close() {
        if (!opened) return
        opened = false; main.removeCallbacks(autoClose)
        spring.cancel(); shutFrom = open.coerceAtMost(1.05f); shut.start(SHUT_S, 1f)
    }

    private fun closed() {
        if (opened) return
        // Primero vuelve a dibujarse el anillo; luego se quita la tarjeta, que ya tiene su misma forma.
        cardDrawn = false
        val r = ringView
        if (r == null) removeCard() else { r.invalidate(); r.postOnAnimation { if (!opened) removeCard() } }
    }

    private fun removeCard() {
        cardView?.let { it.removeCallbacks(null); try { wm.removeViewImmediate(it) } catch (_: Throwable) { } }
        cardView = null; cardDrawn = false
        ringView?.invalidate()
    }

    private fun openApp() {
        val pi = LockMusic.track?.open
        close()
        if (pi == null) return
        if (!RecentsGesture.openCovered(pi.creatorPackage) { send(pi) }) send(pi)
    }

    private fun send(pi: android.app.PendingIntent) {
        try {
            val o = android.app.ActivityOptions.makeCustomAnimation(svc, 0, 0)
            if (Build.VERSION.SDK_INT >= 34) o.setPendingIntentBackgroundActivityStartMode(android.app.ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED)
            pi.send(svc, 0, null, null, null, null, o.toBundle())
        } catch (_: Throwable) { }
    }

    /** El halo y las barras laten con dos ondas cada uno: la app no da el sonido, así que es un ritmo, no el de la canción. */
    private fun level(i: Int, s: Float) = 0.5f + 0.25f * sin(F1[i] * 2f * PI.toFloat() * s) + 0.25f * sin(F2[i] * 2f * PI.toFloat() * s + i)
    private fun live(t: LockTrack): Boolean {
        if (!t.playing) return false
        val now = SystemClock.uptimeMillis()
        if (now - savedAt > 5000L) { savedAt = now; saving = PowerSave.read(svc) }
        return !saving
    }
    /** El ahorro de energía, mirado cada 5 s como mucho: preguntarlo en cada cuadro eran 30 consultas por segundo al sistema. */
    private var saving = false
    private var savedAt = -10_000L
    /** El color de la carátula, aclarado para que se lea sobre el cristal oscuro. */
    private fun light(c: Int, k: Float): Int {
        fun ch(v: Int) = (v + (255 - v) * k).toInt()
        return Color.rgb(ch(Color.red(c)), ch(Color.green(c)), ch(Color.blue(c)))
    }

    /** Dentro de la pastilla ancha: la carátula en círculo junto a la cámara y, al final, las barras o la pausa. */
    fun restyle() { if (cardView == null) ringView?.restyle() }

    private fun drawPill(c: Canvas, t: LockTrack, a: Float, live: Boolean) {
        // Encogida no hay sitio para la carátula ni las barras: se apagan antes de llegar a la cámara.
        val seen = a * ((fit - 0.4f) / 0.6f).coerceIn(0f, 1f)
        if (!wide || seen <= 0f) return
        val alpha = (seen * 255).toInt()
        // Cada cosa en el centro de su extremo redondo, para que quede a la misma distancia del borde.
        val ar = ring * 0.62f; val ax = pill.left + ring
        val cover = t.cover
        if (cover != null) {
            pillDst.set(ax - ar, cy - ar, ax + ar, cy + ar)
            pillClip.reset(); pillClip.addCircle(ax, cy, ar, Path.Direction.CW)
            c.save(); c.clipPath(pillClip)
            val b = cover.art; val s = min(b.width, b.height)
            pillSrc.set((b.width - s) / 2, (b.height - s) / 2, (b.width + s) / 2, (b.height + s) / 2)
            pillArt.alpha = alpha; c.drawBitmap(b, pillSrc, pillDst, pillArt)
            c.restore()
        } else { pillInk.color = light(BRAND, 0.2f); pillInk.alpha = (alpha * 0.6f).toInt(); c.drawCircle(ax, cy, ar, pillInk) }
        val bx = pill.right - ring - 7.6f * d
        if (t.playing) {
            pillInk.color = light(t.cover?.tone ?: BRAND, 0.2f); pillInk.alpha = alpha
            val sec = SystemClock.uptimeMillis() / 1000f
            for (i in 0..2) {
                val h = (if (live) 0.35f + 0.65f * level(i, sec) else 0.5f) * ring * 0.95f
                val x = bx + i * 6f * d
                c.drawRoundRect(x, cy - h / 2f, x + 3.2f * d, cy + h / 2f, 1.6f * d, 1.6f * d, pillInk)
            }
        } else {
            // En pausa: el símbolo de pausa, para saber que se puede reanudar.
            pillInk.color = Color.WHITE; pillInk.alpha = (alpha * 0.8f).toInt()
            val h = ring * 0.7f; val x = bx + 2.8f * d
            c.drawRoundRect(x, cy - h / 2f, x + 3.2f * d, cy + h / 2f, 1.6f * d, 1.6f * d, pillInk)
            c.drawRoundRect(x + 6.4f * d, cy - h / 2f, x + 9.6f * d, cy + h / 2f, 1.6f * d, 1.6f * d, pillInk)
        }
    }

    // ---------------- Anillo ----------------

    private inner class RingView : View(svc) {
        private val loc = IntArray(2)
        private val black = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.BLACK }
        private val halo = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
        private val tick = Runnable { invalidate() }
        private var downY = 0f

        init {
            setOnApplyWindowInsetsListener { _, i ->
                // Solo vale si la barra de arriba cuenta para esta ventana: a una flotante el sistema puede no dársela nunca.
                val f = i.getInsetsIgnoringVisibility(WindowInsets.Type.statusBars()).top > 0 && !i.isVisible(WindowInsets.Type.statusBars())
                if (f != full) { full = f; post { update() } }
                i
            }
        }

        /** Se movió o cambió de tamaño desde Ajustes: se vuelve a medir y se coloca sin quitarla. */
        fun restyle() {
            measure()
            if (shown) try { wm.updateViewLayout(this, ringParams(true)) } catch (_: Throwable) { }
            invalidate()
        }

        override fun onConfigurationChanged(c: Configuration) {
            super.onConfigurationChanged(c)
            measure()
            if (shown) try { wm.updateViewLayout(this, ringParams(true)) } catch (_: Throwable) { }
            update()
        }

        override fun onDraw(c: Canvas) {
            removeCallbacks(tick)
            val t = LockMusic.track
            if (!shown || t == null || cardDrawn) return
            getLocationOnScreen(loc)
            c.save(); c.translate(-loc[0].toFloat(), -loc[1].toFloat())
            val live = live(t)
            c.drawRoundRect(pill, ring, ring, black)
            val k = 0.3f + 0.7f * (if (live) level(1, SystemClock.uptimeMillis() / 1000f) else 0f)
            val color = light(t.cover?.tone ?: BRAND, 0.15f)
            // Solo el borde fino, sólido y pegado a la forma, que late con la música (sin velos translúcidos que asomen por debajo).
            halo.color = color; halo.strokeWidth = 1.6f * d; halo.alpha = (60 + 170 * k).toInt().coerceAtMost(255); aura(c, 0.8f * d)
            drawPill(c, t, 1f, live)
            c.restore()
            if (live) postDelayed(tick, 66L)
        }

        private fun aura(c: Canvas, g: Float) = c.drawRoundRect(pill.left - g, pill.top - g, pill.right + g, pill.bottom + g, ring + g, ring + g, halo)

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(e: MotionEvent): Boolean {
            if (!shown) return false
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> downY = e.rawY
                MotionEvent.ACTION_UP -> if (e.rawY - downY > 24f * d) svc.performGlobalAction(AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS)
                    // La ventana es más ancha que el halo cuando está encogida: a los lados no hay nada que abrir.
                    else if (e.rawX > pill.left - 12f * d && e.rawX < pill.right + 12f * d) openCard()
            }
            return true
        }
    }

    // ---------------- Tarjeta ----------------

    private inner class CardView : View(svc) {
        private val loc = IntArray(2)
        private val shape = RectF()
        private val black = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.BLACK }
        /** Sombra de capas: un desenfoque de verdad se recalcularía en cada cuadro, porque la forma cambia de tamaño. */
        private val shade = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.BLACK }
        private val base = Paint(Paint.ANTI_ALIAS_FLAG)
        private val shine = Paint(Paint.ANTI_ALIAS_FLAG)
        private val tint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val rim = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 1f * d }
        private val inner = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 1f * d }
        private val art = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        private val ink = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
        private val knob = Paint(Paint.ANTI_ALIAS_FLAG)
        private val knobRim = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 1f * d }
        private val title = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; textSize = 15.5f * d; typeface = Typeface.create(Typeface.DEFAULT, 600, false) }
        private val artist = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; textSize = 13f * d }
        private val fits = TextFit(2)
        private val clip = Path()
        private val glyph = Path()
        private val artBox = RectF()
        private val src = Rect()
        private var tinted = 0
        private val tick = Runnable { invalidate() }
        private var downY = 0f
        private var pressed = -1
        /** Cuánto está hundido cada botón (0 suelto, 1 apretado): se mueve con el dedo, no de golpe. */
        private val press = FloatArray(3)
        private var lastMs = 0L
        // Los botones de cristal: cuerpo, borde, reflejo arriba, luz que rebota abajo y sombra.
        private val body = Array(3) { Paint(Paint.ANTI_ALIAS_FLAG) }
        private val gleam = Array(3) { Paint(Paint.ANTI_ALIAS_FLAG) }
        private val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 1.1f * d }
        private val caustic = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 1.6f * d; strokeCap = Paint.Cap.ROUND }
        private val drop = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.BLACK }
        private val oval = RectF()
        // El avance: relleno en el color de la carátula, un brillo que lo recorre y la perla del final.
        private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
        private val sheen = Paint(Paint.ANTI_ALIAS_FLAG)
        private val sheenM = Matrix()
        private val halo = Paint(Paint.ANTI_ALIAS_FLAG)
        private var shownF = -1f
        private var shownKey = 0

        init {
            if (Build.VERSION.SDK_INT >= 35) requestedFrameRate = View.REQUESTED_FRAME_RATE_CATEGORY_HIGH
            // El cristal: oscuro pero no del todo, un brillo arriba y un borde que se enciende arriba y se apaga abajo.
            // Opaca: lo de detrás no se trasluce; el cristal queda en el brillo, el borde y el tono de la carátula.
            base.shader = LinearGradient(0f, card.top, 0f, card.bottom, 0xFF1A1C26.toInt(), 0xFF0B0C12.toInt(), Shader.TileMode.CLAMP)
            shine.shader = LinearGradient(0f, card.top, 0f, card.top + card.height() * 0.45f, 0x1CFFFFFF, 0x00FFFFFF, Shader.TileMode.CLAMP)
            rim.shader = LinearGradient(0f, card.top, 0f, card.bottom, 0x66FFFFFF, 0x14FFFFFF, Shader.TileMode.CLAMP)
            knob.shader = LinearGradient(0f, card.top + (ROW_Y - 27f) * d, 0f, card.top + (ROW_Y + 27f) * d, 0x26FFFFFF, 0x0DFFFFFF, Shader.TileMode.CLAMP)
            knobRim.shader = LinearGradient(0f, card.top + (ROW_Y - 27f) * d, 0f, card.top + (ROW_Y + 27f) * d, 0x59FFFFFF, 0x14FFFFFF, Shader.TileMode.CLAMP)
        }

        private fun lerp(a: Float, b: Float, k: Float) = a + (b - a) * k

        override fun onDraw(c: Canvas) {
            removeCallbacks(tick)
            val t = LockMusic.track
            if (!shown || t == null) return
            // Solo tapa el anillo mientras está abierta: el último cuadro al cerrarse no debe volver a esconderlo.
            if (opened && !cardDrawn) { cardDrawn = true; ringView?.invalidate() }
            getLocationOnScreen(loc)
            c.save(); c.translate(-loc[0].toFloat(), -loc[1].toFloat())
            val e = open.coerceAtLeast(0f); val k = min(e, 1f)
            val sec = SystemClock.uptimeMillis() / 1000f
            val live = live(t)
            val color = t.cover?.tone ?: BRAND

            // La forma: del anillo de la cámara a la tarjeta, con un pelo de rebote al abrirse.
            shape.set(lerp(pill.left, card.left, e), lerp(pill.top, card.top, e), lerp(pill.right, card.right, e), lerp(pill.bottom, card.bottom, e))
            val r = lerp(ring, 34f * d, k)
            if (k > 0f) {
                val a = (k * 255).toInt()
                if (color != tinted) {
                    tinted = color
                    tint.shader = RadialGradient(card.left + 48f * d, card.top + 50f * d, card.width() * 0.75f, (color and 0xFFFFFF) or 0x2E000000, color and 0xFFFFFF, Shader.TileMode.CLAMP)
                    inner.shader = LinearGradient(0f, card.top, 0f, card.bottom, color and 0xFFFFFF, (light(color, 0.3f) and 0xFFFFFF) or 0x40000000, Shader.TileMode.CLAMP)
                    tintGlass(color, t.cover?.tone2 ?: Color.WHITE)
                }
                for (j in 1..3) {
                    val g = j * 3f * d
                    shade.alpha = (a * (0.16f - j * 0.04f)).toInt()
                    c.drawRoundRect(shape.left - g, shape.top - g + 5f * d, shape.right + g, shape.bottom + g + 5f * d, r + g, r + g, shade)
                }
                base.alpha = a; c.drawRoundRect(shape, r, r, base)
                tint.alpha = a; c.drawRoundRect(shape, r, r, tint)
                shine.alpha = a; c.drawRoundRect(shape, r, r, shine)
                val i = 2.5f * d
                inner.alpha = a; c.drawRoundRect(shape.left + i, shape.top + i, shape.right - i, shape.bottom - i, r - i, r - i, inner)
                rim.alpha = a; c.drawRoundRect(shape.left + 0.5f * d, shape.top + 0.5f * d, shape.right - 0.5f * d, shape.bottom - 0.5f * d, r, r, rim)
            }
            black.alpha = ((1f - min(e * 1.6f, 1f)) * 255).toInt()
            if (black.alpha > 0) c.drawRoundRect(shape, r, r, black)

            // Lo de la pastilla se apaga mientras crece; lo de la tarjeta se enciende al final.
            val pillFade = (1f - e / 0.3f).coerceIn(0f, 1f)
            if (pillFade > 0f) drawPill(c, t, pillFade, live)
            val inside = ((e - 0.55f) / 0.4f).coerceIn(0f, 1f)
            if (inside > 0f) drawInside(c, t, inside, sec, live, color)
            c.restore()
            if (!moving && live && opened) postDelayed(tick, 33L)
        }

        private fun rgb(c: Int, a: Int) = (c and 0xFFFFFF) or (a shl 24)

        /** Los degradados que dependen del color de la carátula: se rehacen solo cuando cambia la canción. */
        private fun tintGlass(color: Int, second: Int) {
            val row = card.top + ROW_Y * d
            val glow = light(color, 0.45f)
            for (i in 0..2) {
                val x = card.centerX() + (i - 1) * GAP * d
                val rad = (if (i == 1) 27f else 22f) * d
                // El de en medio lleva el color de la carátula; los de los lados, cristal claro con un pelo de tono.
                val cols = if (i == 1) intArrayOf(rgb(glow, 0x70), rgb(color, 0x46), rgb(color, 0x1E))
                           else intArrayOf(rgb(light(color, 0.75f), 0x30), 0x16FFFFFF, 0x0AFFFFFF)
                body[i].shader = RadialGradient(x, row - rad * 0.55f, rad * 1.7f, cols, floatArrayOf(0f, 0.55f, 1f), Shader.TileMode.CLAMP)
                gleam[i].shader = LinearGradient(0f, row - rad * 0.88f, 0f, row - rad * 0.25f, if (i == 1) 0x5CFFFFFF else 0x42FFFFFF, 0x00FFFFFF, Shader.TileMode.CLAMP)
            }
            edge.shader = LinearGradient(0f, row - 27f * d, 0f, row + 27f * d, intArrayOf(0x8CFFFFFF.toInt(), 0x22FFFFFF, rgb(light(color, 0.5f), 0x55)), floatArrayOf(0f, 0.6f, 1f), Shader.TileMode.CLAMP)
            caustic.color = rgb(light(second, 0.25f), 0x66)
            val pad = 18f * d
            // Del color de la carátula al que lo acompaña.
            fill.shader = LinearGradient(card.left + pad, 0f, card.right - pad, 0f, light(color, 0.1f), light(second, 0.3f), Shader.TileMode.CLAMP)
            sheen.shader = LinearGradient(0f, 0f, SHEEN * d, 0f, intArrayOf(0x00FFFFFF, 0x8CFFFFFF.toInt(), 0x00FFFFFF), null, Shader.TileMode.CLAMP)
            halo.color = light(color, 0.15f)
        }

        private fun drawInside(c: Canvas, t: LockTrack, a: Float, sec: Float, live: Boolean, color: Int) {
            val alpha = (a * 255).toInt()
            val ms = SystemClock.uptimeMillis()
            val dt = if (lastMs == 0L) 0f else ((ms - lastMs) / 1000f).coerceAtMost(0.1f)
            lastMs = ms
            var moving = false
            val pad = 18f * d
            artBox.set(card.left + pad, card.top + 20f * d, card.left + pad + 60f * d, card.top + 80f * d)
            val cover = t.cover
            if (cover != null) {
                clip.reset(); clip.addRoundRect(artBox, 14f * d, 14f * d, Path.Direction.CW)
                c.save(); c.clipPath(clip)
                val b = cover.art; val s = min(b.width, b.height)
                src.set((b.width - s) / 2, (b.height - s) / 2, (b.width + s) / 2, (b.height + s) / 2)
                art.alpha = alpha; c.drawBitmap(b, src, artBox, art)
                c.restore()
            } else { knob.alpha = alpha; c.drawRoundRect(artBox, 14f * d, 14f * d, knob) }

            val tx = artBox.right + 14f * d; val room = card.right - pad - 40f * d - tx
            title.alpha = alpha; artist.alpha = (0x99 * a).toInt()
            if (t.artist.isEmpty()) c.drawText(fits.get(t.title, title, room), tx, artBox.centerY() + 5f * d, title)
            else {
                c.drawText(fits.get(t.title, title, room), tx, artBox.centerY() - 3f * d, title)
                c.drawText(fits.get(t.artist, artist, room), tx, artBox.centerY() + 17f * d, artist)
            }

            // Las barras, arriba a la derecha, en el color de la carátula.
            val bx = card.right - pad - 22f * d; val by = artBox.centerY()
            ink.color = light(color, 0.35f); ink.alpha = (alpha * 0.9f).toInt()
            for (i in 0..2) {
                val hgt = (if (live) 0.35f + 0.65f * level(i, sec) else 0.3f) * 18f * d
                val x = bx + i * 8f * d
                c.drawRoundRect(x, by - hgt / 2f, x + 4.5f * d, by + hgt / 2f, 2.25f * d, 2.25f * d, ink)
            }

            // Progreso, si la app dice cuánto dura. Lo que se ve persigue a lo real: al saltar de punto se desliza.
            if (t.length > 0L) {
                val py = card.top + 98f * d; val l = card.left + pad; val rr = card.right - pad
                val f = (t.now().toFloat() / t.length).coerceIn(0f, 1f)
                val key = t.title.hashCode() * 31 + t.length.hashCode()
                if (shownF < 0f || key != shownKey) { shownF = f; shownKey = key }
                else if (abs(f - shownF) > 0.0015f) { shownF += (f - shownF) * (1f - exp(-dt / 0.09f)); moving = true }
                else shownF = f
                val h = 4f * d; val end = l + (rr - l) * shownF
                ink.color = Color.WHITE; ink.alpha = (0x22 * a).toInt(); c.drawRoundRect(l, py, rr, py + h, h / 2f, h / 2f, ink)
                if (end > l + h) {
                    fill.alpha = (0xE6 * a).toInt(); c.drawRoundRect(l, py, end, py + h, h / 2f, h / 2f, fill)
                    // Un brillo recorre lo ya escuchado mientras suena; en pausa se queda quieto y no pide cuadros.
                    if (live) {
                        val run = (end - l) + SHEEN * d
                        val sx = l - SHEEN * d + run * ((sec / SHEEN_S) % 1f)
                        sheenM.setTranslate(sx, 0f); sheen.shader?.setLocalMatrix(sheenM)
                        sheen.alpha = (0xFF * a).toInt()
                        c.save(); c.clipRect(l, py - 1f * d, end, py + h + 1f * d)
                        c.drawRoundRect(l, py, end, py + h, h / 2f, h / 2f, sheen); c.restore()
                    }
                }
                // La perla del final: un halo en el color de la carátula que respira al ritmo, quieto en pausa.
                val breath = if (live) 0.5f + 0.5f * sin(sec * 2f * PI.toFloat() / 1.6f) else 0.3f
                halo.alpha = ((0x30 + 0x30 * breath) * a).toInt()
                c.drawCircle(max(end, l + 3f * d), py + h / 2f, (7f + 2f * breath) * d, halo)
                ink.alpha = alpha; c.drawCircle(max(end, l + 3f * d), py + h / 2f, 4.5f * d, ink)
            }

            // Anterior, reproducir o pausar, siguiente: botones de cristal que se hunden bajo el dedo.
            val row = card.top + ROW_Y * d
            val follow = 1f - exp(-dt / 0.045f)
            for (i in 0..2) {
                val goal = if (pressed == i) 1f else 0f
                press[i] = if (abs(goal - press[i]) < 0.01f) goal else { moving = true; press[i] + (goal - press[i]) * follow }
                val p = press[i]
                val x = card.centerX() + (i - 1) * GAP * d
                val rad = (if (i == 1) 27f else 22f) * d * (1f - 0.08f * p)
                // Sombra corta debajo; al hundirse se acerca.
                drop.alpha = (alpha * (0.22f - 0.1f * p)).toInt(); c.drawCircle(x, row + (2.5f - 1.5f * p) * d, rad + 1f * d, drop)
                body[i].alpha = alpha; c.drawCircle(x, row, rad, body[i])
                if (p > 0f) { ink.color = Color.WHITE; ink.alpha = (alpha * 0.10f * p).toInt(); c.drawCircle(x, row, rad, ink) }
                // El reflejo de arriba, como una media luna.
                oval.set(x - rad * 0.62f, row - rad * 0.9f, x + rad * 0.62f, row - rad * 0.2f)
                gleam[i].alpha = (alpha * (1f - 0.4f * p)).toInt(); c.drawOval(oval, gleam[i])
                // La luz que entra por arriba sale por abajo, teñida por la carátula.
                oval.set(x - rad + 3f * d, row - rad + 3f * d, x + rad - 3f * d, row + rad - 3f * d)
                caustic.alpha = 0x5A * alpha / 255; c.drawArc(oval, 40f, 100f, false, caustic)
                edge.alpha = alpha; c.drawCircle(x, row, rad - 0.55f * d, edge)
                val s = rad * 0.9f
                glyph.reset()
                when (i) {
                    0 -> { triangle(x + s * 0.22f, row, s * 0.44f, s * 0.56f, -1f); triangle(x - s * 0.22f, row, s * 0.44f, s * 0.56f, -1f) }
                    2 -> { triangle(x - s * 0.22f, row, s * 0.44f, s * 0.56f, 1f); triangle(x + s * 0.22f, row, s * 0.44f, s * 0.56f, 1f) }
                    else -> if (t.playing) {
                        val b = s * 0.2f; val rr = s * 0.06f
                        glyph.addRoundRect(x - s * 0.27f, row - s * 0.34f, x - s * 0.27f + b, row + s * 0.34f, rr, rr, Path.Direction.CW)
                        glyph.addRoundRect(x + s * 0.27f - b, row - s * 0.34f, x + s * 0.27f, row + s * 0.34f, rr, rr, Path.Direction.CW)
                    } else triangle(x + s * 0.06f, row, s * 0.62f, s * 0.72f, 1f)
                }
                ink.color = Color.WHITE; ink.alpha = (alpha * 0.95f).toInt(); c.drawPath(glyph, ink)
            }
            // Solo mientras algo se desliza o se hunde: después, a esperar el siguiente toque.
            if (moving) postInvalidateOnAnimation() else if (!live) lastMs = 0L
        }

        private fun triangle(x: Float, y: Float, w: Float, h: Float, to: Float) {
            glyph.moveTo(x - to * w / 2f, y - h / 2f); glyph.lineTo(x + to * w / 2f, y); glyph.lineTo(x - to * w / 2f, y + h / 2f); glyph.close()
        }

        private fun hit(x: Float, y: Float): Int {
            val row = card.top + ROW_Y * d
            for (i in 0..2) {
                val bx = card.centerX() + (i - 1) * GAP * d
                if (abs(x - bx) < 34f * d && abs(y - row) < 34f * d) return i
            }
            return if (y < card.top + 96f * d && x < card.right - 50f * d) OPEN else -1
        }

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(e: MotionEvent): Boolean {
            val x = e.rawX; val y = e.rawY
            when (e.actionMasked) {
                MotionEvent.ACTION_OUTSIDE -> { close(); return false }
                MotionEvent.ACTION_DOWN -> {
                    downY = y; main.removeCallbacks(autoClose)
                    if (!opened || !card.contains(x, y)) { close(); return false }
                    pressed = hit(x, y); invalidate()
                }
                MotionEvent.ACTION_CANCEL -> { pressed = -1; invalidate() }
                MotionEvent.ACTION_UP -> {
                    val p = pressed; pressed = -1
                    when {
                        y - downY < -36f * d -> close()
                        p == 0 && hit(x, y) == 0 -> LockMusic.previous()
                        p == 1 && hit(x, y) == 1 -> LockMusic.toggle()
                        p == 2 && hit(x, y) == 2 -> LockMusic.next()
                        p == OPEN && hit(x, y) == OPEN -> openApp()
                    }
                    if (opened) main.postDelayed(autoClose, STAY_MS)
                    invalidate()
                }
            }
            return true
        }
    }

    private companion object {
        /** En pausa se queda este rato, por si se reanuda; luego se va. */
        const val KEEP_MS = 60_000L
        /** Abierta sin tocarla, se cierra sola. */
        const val STAY_MS = 6_000L
        const val SHUT_S = 0.26f
        /** Lo que la pastilla ancha crece a cada lado del anillo de la cámara. */
        const val SIDE = 28f
        const val FIT_S = 0.3f
        /** Dónde empiezan los iconos de avisos (tras el reloj), lo que mide cada uno, de uno al siguiente y el aire que dejan (dp). */
        const val ICONS_FROM = 87.5f
        const val ICON = 12.6f
        const val ICON_STEP = 17.7f
        const val ICONS_GAP = 2f
        /** Lo que la cápsula baja del centro del recorte declarado cuando es un rectángulo alto (Huawei, Honor). */
        const val DROP = 3f
        const val CARD_H = 172f
        const val ROW_Y = 136f
        const val GAP = 74f
        const val OPEN = 3
        /** Ancho del brillo que recorre el avance (dp) y cuánto tarda en cruzarlo (s). */
        const val SHEEN = 56f
        const val SHEEN_S = 2.6f
        val BRAND = 0xFF6E6BFF.toInt()
        val F1 = floatArrayOf(1.9f, 2.6f, 2.2f)
        val F2 = floatArrayOf(3.7f, 4.4f, 5.1f)
    }
}
