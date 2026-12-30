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
import android.text.TextUtils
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
import kotlin.math.pow
import kotlin.math.sin

/**
 * Cápsula de música sobre la cámara, encima de cualquier app. Cerrada ocupa solo la franja de la cámara, que el sistema deja
 * siempre libre (iconos de avisos, su cápsula en vivo, el reloj desplazado): un anillo negro con un halo que respira en el
 * color de la carátula. Al tocarla se abre en una tarjeta de cristal con lo que suena y sus controles; nunca se ensancha sola.
 * Deslizar hacia abajo sobre ella abre el panel de avisos, que es lo que haría ese trozo de la barra.
 *
 * Con un temporizador, una ruta o una descarga en marcha enseña su tiempo, los metros hasta el giro o el porcentaje y, abierta, sus botones.
 * Si hay varias cosas, la siguiente queda en una burbuja al lado: un toque en ella, o deslizar la cápsula de lado, la pone delante ([swap]).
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
    /**
     * Sonando o hablando, en el teléfono o en otra app (WhatsApp, Meet): la cápsula se quita. Ese sitio es de la píldora de la llamada, y la
     * música en pausa se quedaba encima de ella.
     */
    private var calling = false
    private val audio by lazy { svc.getSystemService(android.media.AudioManager::class.java) }
    private val calls = android.media.AudioManager.OnModeChangedListener { m -> heard(m) }
    private fun heard(m: Int) {
        val c = m == android.media.AudioManager.MODE_RINGTONE || m == android.media.AudioManager.MODE_IN_CALL || m == android.media.AudioManager.MODE_IN_COMMUNICATION
        if (c != calling) { calling = c; update() }
    }
    /** Lo que se enseña en lugar de la música: un temporizador, una ruta o una descarga. */
    private var clock: Clock? = null
    /** Hay varias cosas a la vez: la que espera en la burbuja es [spare], o la música si es null. */
    private var two = false
    private var spare: Clock? = null
    /** La que se eligió poner delante (su clase, o [MUSIC]), mientras siga en marcha. */
    private var picked: Int? = null
    /** Con las dos cosas, la burbuja cabe al lado de la cápsula. */
    private var pair = false
    /** Lo que se acaba de poner delante aparece fundiéndose. */
    private var mix = 1f
    private val mixing: Timeline = Timeline { s, last -> mix = if (last) 1f else (s / MIX_S).coerceIn(0f, 1f); ringView?.invalidate(); cardView?.invalidate() }
    private fun swap() {
        if (!two) return
        picked = spare?.kind ?: MUSIC; mixing.cancel(); mix = 0f; mixing.start(MIX_S, 1f); update()
        svc.getSystemService(android.os.Vibrator::class.java)?.let { try { it.vibrate(android.os.VibrationEffect.createPredefined(android.os.VibrationEffect.EFFECT_TICK)) } catch (_: Throwable) { } }
    }
    /** La tarjeta está en pantalla, abierta o cerrándose. */
    val unfolded: Boolean get() = cardView != null
    /** Quita la tarjeta ya, sin esperar a que se cierre. Devuelve si la había. */
    fun tuck(): Boolean {
        if (cardView == null) return false
        spring.cancel(); shut.cancel(); opened = false; open = 0f; main.removeCallbacks(autoClose); removeCard(); update()
        return true
    }
    /** Lo que ocupa en la pantalla, con su halo; nada si no se ve. */
    fun footprint(out: RectF) {
        if (!shown) return
        out.set(pill); if (pair) out.left = bubbleX() - BUBBLE * d
        out.inset(-3f * d, -3f * d)
    }
    /** La cápsula de ahora, en coordenadas de la pantalla, para la ventana que se pone encima de todo al abrir y cerrar apps. */
    fun paint(c: Canvas) { if (shown) drawRing(c) }
    private var lastPlaying = 0L
    private var lastPlayer: String? = null
    private val recheck = Runnable { update() }
    /** Lo último que se dejó en el registro: solo se apunta cuando cambia. */
    private var said = ""

    private var shown = false

    // ---- La gota: nace de la cámara, se estira a los lados y vuelve a ella ----
    /** Cuánto ha salido la cápsula: 0 toda detrás de la cámara, 1 entera; un poco más en el rebote. */
    private var life = 1f
    /** Ya no hay nada que enseñar y se está recogiendo: hasta que acaba sigue pintando lo último. */
    private var waning = false
    private var lifeFrom = 1f
    private val birth = Spring { x -> life = x; flow() }
    private val death: Timeline = Timeline { s, last ->
        // Despacio al principio, para que se vea juntarse, y cada vez más deprisa hacia la cámara.
        val p = (s / WANE_S).coerceIn(0f, 1f); life = lifeFrom * (1f - p * kotlin.math.sqrt(p)); flow()
        if (last) { life = 0f; waning = false; update() }
    }
    /** Lo mismo para la burbuja: sale de la cápsula, y vuelve a ella. */
    private var bud = 1f
    private var soaking = false
    private var budFrom = 1f
    private val sprout = Spring { x -> bud = x; flow() }
    private val soak: Timeline = Timeline { s, last ->
        val p = (s / SOAK_S).coerceIn(0f, 1f); bud = budFrom * (1f - p * kotlin.math.sqrt(p)); flow()
        if (last) { bud = 0f; soaking = false; update() }
    }
    /** Lo que crece a cada lado, de camino a [side]: con un temporizador hace falta más sitio que con la música. */
    private var spanL = 0f; private var spanR = 0f
    private var fromL = 0f; private var fromR = 0f; private var goL = 0f; private var goR = 0f
    private val widening: Timeline = Timeline { s, _ ->
        val p = (s / FIT_S).coerceIn(0f, 1f); val e = p * p * (3f - 2f * p)
        spanL = fromL + (goL - fromL) * e; spanR = fromR + (goR - fromR) * e; flow()
    }
    private val lively get() = android.animation.ValueAnimator.areAnimatorsEnabled()
    private fun flow() { shape(); ringView?.invalidate(); cardView?.invalidate() }
    private fun ease(x: Float): Float { val p = x.coerceIn(0f, 1f); return p * p * (3f - 2f * p) }
    private fun calm() { birth.cancel(); death.cancel(); sprout.cancel(); soak.cancel(); widening.cancel(); waning = false; soaking = false; spanL = goL; spanR = goR }
    /** Lo último que sonó, para poder recogerse cuando la app de música ya lo ha quitado. */
    private var tune: LockTrack? = null
    /** Se podía ver en la última vuelta: si no (pantalla apagada, llamada, vídeo), aparece ya formada. */
    private var wasFree = false

    private var opened = false
    /** La tarjeta ya se dibujó: el anillo de debajo deja de hacerlo. */
    private var cardDrawn = false
    /** 0 cerrada, 1 abierta; un poco más de 1 en el rebote de la gota. */
    private var open = 0f
    private val spring = Spring { x -> open = x; cardView?.invalidate() }
    /**
     * Al cerrarse no hay muelle: frenaría al final y parecería quedarse un momento antes de irse. La tarjeta se junta en una gota que
     * cuelga de la cápsula, y esta se la traga sin frenar: el rebote lo da ella (ver [closed]).
     */
    private var shutFrom = 1f
    private val shut: Timeline = Timeline { s, last ->
        val p = (s / SHUT_S).coerceIn(0f, 1f)
        open = shutFrom * (1f - p.pow(1.25f))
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
        Clocks.listener = Runnable { update() }
        ScreenFilm.island = Runnable { update() }
        measure()
        BarIcons.listener = Runnable { refit() }
        val v = RingView()
        try { wm.addView(v, ringParams(false)); ringView = v } catch (_: Throwable) { LockMusic.island = null; Clocks.listener = null; ScreenFilm.island = null; return }
        try { audio.addOnModeChangedListener(svc.mainExecutor, calls); heard(audio.mode) } catch (_: Throwable) { }
        update()
    }

    fun stop() {
        try { audio.removeOnModeChangedListener(calls) } catch (_: Throwable) { }
        calm(); life = 1f; bud = 1f; tune = null
        main.removeCallbacks(recheck); main.removeCallbacks(autoClose); spring.cancel(); shut.cancel(); fitting.cancel(); mixing.cancel()
        LockMusic.island = null; BarIcons.listener = null; Clocks.listener = null; ScreenFilm.island = null; clock = null; spare = null; two = false; pair = false; mark.setEmpty()
        if (LockMusic.listener == null) LockMusic.stop()
        removeCard()
        ringView?.let { it.removeCallbacks(null); try { wm.removeViewImmediate(it) } catch (_: Throwable) { } }
        ringView = null; shown = false; opened = false; open = 0f; sweep(false)
    }

    /** Si se ve o no, y lo que enseña. */
    fun update() {
        val v = ringView ?: return
        val pkg = LockMusic.songApp
        if (pkg != lastPlayer) { lastPlayer = pkg; lastPlaying = 0L }
        val t = LockMusic.islandSong?.takeIf { pkg != null && LockMusic.deskDefault(svc, pkg) }
        if (t != null) tune = t
        val now = SystemClock.uptimeMillis()
        if (t?.playing == true) lastPlaying = now
        main.removeCallbacks(recheck)
        val kept = t != null && !t.playing && lastPlaying > 0L && now - lastPlaying < KEEP_MS
        if (kept) main.postDelayed(recheck, KEEP_MS - (now - lastPlaying) + 50L)
        val landscape = svc.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        val inter = pm.isInteractive; val locked = km.isKeyguardLocked; val own = front != null && front == pkg
        val free = inter && !locked && !landscape && !full && !calling
        val sp = svc.getSharedPreferences(HomeSettings.FILE, android.content.Context.MODE_PRIVATE)
        fun thing(kind: Int, key: String) = if (sp.getBoolean(key, true)) Clocks.first(kind, front) else null
        val music = t != null && (t.playing || kept) && !own
        // Por orden de prisa. Una descarga va detrás de la música: suele empezar sola, y no debe quitarle el sitio.
        val timer = thing(Clock.TIMER, "island_clock"); val things = ArrayList<Clock?>(5)
        val film = if (ScreenFilm.active && ScreenFilm.startedAt > 0L) {
            val stop = ScreenFilm.stopIntent(svc)
            val act = android.app.Notification.Action.Builder(null, L("Detener y guardar", "Stop and save"), stop).build()
            Clock(Clock.FILM, svc.packageName, L("Grabando pantalla", "Recording screen"),
                Ticking(ScreenFilm.startedAt, false, -1L, false), Palettes.panelColors(svc)[0], null, listOf(act),
                more = L("Sin audio · Películas/Hwalux", "No audio · Movies/Hwalux"))
        } else null
        if (timer?.over == true) things.add(timer)
        if (film != null) things.add(film)
        thing(Clock.ROUTE, "island_route")?.let { things.add(it) }
        if (timer?.over == false) things.add(timer)
        if (music) things.add(null)
        thing(Clock.LOAD, "island_load")?.let { things.add(it) }
        val was = clock; val wasTwo = two; val wasSpare = spare
        // Se paró con la tarjeta abierta: se cierra con lo que enseñaba, y al acabar vuelve lo demás o se va.
        if (free && cardView != null && shown && (things.isEmpty() || was != null && things.none { it?.kind == was.kind })) { close(); return }
        val ready = wasFree; wasFree = free
        // Nada más que enseñar: antes de irse vuelve a la cámara.
        if (free && shown && things.isEmpty() && life > 0f && lively) {
            if (!waning) { waning = true; birth.cancel(); lifeFrom = min(life, 1f); touchable(v, false); death.start(WANE_S, 1f) }
            return
        }
        if (waning) { death.cancel(); waning = false; if (free && things.isNotEmpty()) { touchable(v, true); birth.start(life, 1f, 0f, 0.5f, 0.68f, 0.003f) } }
        // Queda una sola cosa: la burbuja vuelve a la cápsula, y después cambia lo que enseña.
        if (free && shown && pair && things.size == 1 && cardView == null && bud > 0f && lively) {
            if (!soaking) { soaking = true; sprout.cancel(); budFrom = min(bud, 1f); soak.start(SOAK_S, 1f) }
            return
        }
        if (soaking) { soak.cancel(); soaking = false; if (things.size > 1) sprout.start(bud, 1f, 0f, 0.5f, 0.6f, 0.003f) }
        val wasPair = pair; val wasShown = shown
        two = things.size > 1
        var at = if (picked == null) -1 else things.indexOfFirst { (it?.kind ?: MUSIC) == picked }
        // El temporizador que acaba de terminar o una grabación recién iniciada pasan delante para verse al instante.
        val filmJustStarted = film != null && was?.kind != Clock.FILM && wasSpare?.kind != Clock.FILM
        if (at < 0 || timer?.over == true || filmJustStarted) { picked = null; at = 0 }
        val front0 = clock?.kind
        clock = things.getOrNull(at); if (shown && clock?.kind != front0 && !mixing.isRunning && lively) { mix = 0f; mixing.start(MIX_S, 1f) }
        spare = if (two) things[(at + 1) % things.size] else null
        val on = free && things.isNotEmpty()
        val wasClean = clean; sweep(on && crowded())
        val why = "isla visible=$on música=${t != null} suena=${t?.playing} pausa=$kept encendida=$inter bloqueo=$locked horizontal=$landscape completa=$full propia=$own llamada=$calling cosas=${things.map { it?.kind ?: MUSIC }}"
        if (why != said) { said = why; android.util.Log.i("Hwalux", why) }
        // El tiempo necesita más sitio que las barras: cambia el ancho de la pastilla, y el de su ventana.
        if (two != wasTwo || clean != wasClean || !two && (clock == null) != (was == null)) {
            measure()
            if (on && shown) try { wm.updateViewLayout(v, ringParams(true)) } catch (_: Throwable) { }
        }
        if (on && !wasShown) {
            if (ready && lively) { life = 0f; birth.start(0f, 1f, 0f, 0.55f, 0.66f, 0.003f) } else { birth.cancel(); life = 1f }
            shape()
        }
        if (pair && (!wasPair || !wasShown)) { if (ready && lively) { bud = 0f; sprout.start(0f, 1f, 0f, 0.55f, 0.58f, 0.003f) } else { sprout.cancel(); bud = 1f } }
        if (on || shown) {
            spot.set(pill); if (pair) spot.left = bubbleX() - BUBBLE * d
            spot.inset(-4f * d, -4f * d)
            if (now - seenAt < REACH_MS) mark.union(spot) else mark.set(spot)
            seenAt = now
        }
        if (on != shown) {
            shown = on
            if (!on) { calm(); tune = null; spring.cancel(); shut.cancel(); opened = false; open = 0f; main.removeCallbacks(autoClose); removeCard() }
            try { wm.updateViewLayout(v, ringParams(on)) } catch (_: Throwable) { }
        }
        v.invalidate(); cardView?.invalidate()
    }

    private fun touchable(v: View, on: Boolean) { try { wm.updateViewLayout(v, ringParams(on)) } catch (_: Throwable) { } }

    private fun measure() {
        val m = wm.currentWindowMetrics
        screenW = m.bounds.width()
        val sp = svc.getSharedPreferences(HomeSettings.FILE, android.content.Context.MODE_PRIVATE)
        val lens = camera(m, sp, d)
        cx = lens.x; cy = lens.y; ring = lens.radius; flat = lens.flat
        card.set(10f * d, 8f * d, screenW - 10f * d, 8f * d + CARD_H * d)
        wide = sp.getBoolean("island_wide", true)
        pair = two
        if (pair) {
            // La burbuja va a la izquierda, donde se sabe cuántos iconos hay; a la derecha están los del sistema, que nadie cuenta.
            box.set(cx - ring - SIDE * d - flat - (BUBBLE * 2f + BUBBLE_GAP) * d, cy - ring, cx + ring + CLOCK_SIDE * d + flat, cy + ring)
            val centred = cx > screenW * 0.4f && cx < screenW * 0.6f
            if (centred && (pushed || sp.getBoolean("island_fit", true) && icons > roomFor(box.left))) pair = false
        }
        val side = side()
        // Ancha, la ventana mide siempre lo más que puede llegar a necesitar: si no, al pasar a algo más corto recortaría lo que aún se está encogiendo.
        val most = if (wide) max(side, CLOCK_SIDE * d) else side
        if (!pair) box.set(cx - ring - most - flat, cy - ring, cx + ring + most + flat, cy + ring)
        // Los que caben entre el reloj y la pastilla, según la cámara de cada teléfono: con una ancha (Mate) caben menos, quizá ninguno. Con la cámara a un lado no se sabe por dónde van los iconos: no se toca.
        val mid = cx > screenW * 0.4f && cx < screenW * 0.6f
        room = if (side == 0f || !mid || !sp.getBoolean("island_fit", true)) Int.MAX_VALUE
            else roomFor(if (pair) box.left else cx - ring - side - flat)
        middle = mid
        val l = if (pair) SIDE * d else side
        if (!(widening.isRunning && goL == l && goR == side)) {
            widening.cancel(); goL = l; goR = side
            if (shown && life > 0f && lively && (l != spanL || side != spanR)) { fromL = spanL; fromR = spanR; widening.start(FIT_S, 1f) } else { spanL = l; spanR = side }
        }
        fitting.cancel(); fitTo = aim(); fit = fitTo
        shape()
    }
    private fun roomFor(left: Float) = (kotlin.math.floor((left / d - ICONS_GAP - ICONS_FROM - ICON) / ICON_STEP).toInt() + 1).coerceAtLeast(0)
    private fun bubbleX() = pill.left - (BUBBLE_GAP + BUBBLE) * d
    /** Mientras se ve, los iconos se quitan de la barra, si hay quien pueda hacerlo ([hideIcons]): con las dos cosas a la vez o, si se elige, también con una. */
    private fun crowded() = two || svc.getSharedPreferences(HomeSettings.FILE, android.content.Context.MODE_PRIVATE).getBoolean("island_clear_any", false)
    var clean = false
        private set
    private fun sweep(want: Boolean) { clean = hideIcons?.invoke(want) == true && want }
    private val icons get() = if (clean) 0 else BarIcons.count
    /** Al grabar la pantalla el reloj llega hasta la cámara: no queda sitio a los lados, se elija lo que se elija. */
    private val pushed get() = BarIcons.recording != null
    private var middle = true
    private fun aim() = if (icons > room || pushed && middle) 0f else 1f
    /** Cuántos iconos de avisos caben sin quedar debajo de la pastilla. */
    private var room = Int.MAX_VALUE
    /** Lo que crece a cada lado de la cámara. Con «Solo la cámara» el tiempo se enseña igual: sin él no diría nada. */
    private fun side() = if (two || clock != null) CLOCK_SIDE * d else if (wide) SIDE * d else 0f
    private fun shape() {
        val k = fit * ((life - BORN) / (1f - BORN)).coerceAtLeast(0f)
        pill.set(cx - ring - spanL * k - flat, cy - ring, cx + ring + spanR * k + flat, cy + ring)
    }
    /** Cambiaron los iconos de la barra: la pastilla se encoge o se abre, a la vista; si no se ve, ya queda como toca. */
    private fun refit() {
        sweep(shown && crowded())
        // Con dos cosas, puede caber la burbuja o dejar de caber: cambia la ventana entera.
        if (two) {
            val was = pair; measure()
            if (pair && !was) { sprout.cancel(); if (shown && lively) { bud = 0f; sprout.start(0f, 1f, 0f, 0.55f, 0.58f, 0.003f) } else bud = 1f }
            if (pair != was && shown) ringView?.let { try { wm.updateViewLayout(it, ringParams(true)) } catch (_: Throwable) { } }
            ringView?.invalidate(); cardView?.invalidate(); return
        }
        val to = aim()
        if (to == fitTo) return
        android.util.Log.i("Hwalux", "isla iconos=$icons caben=$room grabando=$pushed ancha=${to == 1f}")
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
        return params((box.left - m).toInt(), (box.width() + 2 * m).toInt(), (box.bottom + m).toInt(), touch, "Hwalux música").apply {
            // Sin nada que enseñar no pasa por la pantalla: transparente, se mezclaba igual en cada cuadro de un video.
            alpha = if (shown) 1f else 0f
        }
    }
    /** La tarjeta pide la frecuencia más alta de la pantalla mientras existe; el anillo, no. */
    private fun cardParams() = params(0, screenW, (card.bottom + 26f * d).toInt(), true, "Hwalux música abierta").apply { preferredRefreshRate = topRate }
    private val topRate: Float by lazy {
        try { svc.getSystemService(android.hardware.display.DisplayManager::class.java).getDisplay(android.view.Display.DEFAULT_DISPLAY).supportedModes.maxOf { it.refreshRate } } catch (_: Throwable) { 0f }
    }

    private fun openCard() {
        Banners.hide()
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
        // La cápsula acusa el golpe: se ensancha un poco y vuelve.
        if (lively && !waning && !birth.isRunning && life >= 1f && fit > 0.5f) birth.start(0.995f, 1f, 1.5f, 0.42f, 0.42f, 0.003f)
        val r = ringView
        if (r == null) removeCard() else { r.invalidate(); r.postOnAnimation { if (!opened) { removeCard(); update() } } }
    }

    private fun removeCard() {
        cardView?.let { it.removeCallbacks(null); try { wm.removeViewImmediate(it) } catch (_: Throwable) { } }
        cardView = null; cardDrawn = false
        ringView?.invalidate()
    }

    private fun openApp() {
        val k = clock
        if (k?.kind == Clock.FILM) { close(); return }
        val pi = if (k != null) k.open else LockMusic.deskOpen(tune)
        close()
        if (pi == null) {
            // Un aviso sin nada que abrir: se vuelve a su app.
            val i = k?.let { svc.packageManager.getLaunchIntentForPackage(it.pkg) } ?: return
            val go = { try { svc.startActivity(i.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)) } catch (_: Throwable) { } }
            if (!RecentsGesture.openCovered(k.pkg) { go() }) go()
            return
        }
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

    /** La carátula en un círculo. */
    private fun drawCover(c: Canvas, t: LockTrack, x: Float, y: Float, r: Float, alpha: Int) {
        val cover = t.cover
        if (cover != null) {
            pillDst.set(x - r, y - r, x + r, y + r)
            pillClip.reset(); pillClip.addCircle(x, y, r, Path.Direction.CW)
            c.save(); c.clipPath(pillClip)
            val b = cover.art; val s = min(b.width, b.height)
            pillSrc.set((b.width - s) / 2, (b.height - s) / 2, (b.width + s) / 2, (b.height + s) / 2)
            pillArt.alpha = alpha; c.drawBitmap(b, pillSrc, pillDst, pillArt)
            c.restore()
        } else { pillInk.color = light(BRAND, 0.2f); pillInk.alpha = (alpha * 0.6f).toInt(); c.drawCircle(x, y, r, pillInk) }
    }
    /** Lo que espera detrás: la carátula, el reloj del temporizador, la flecha de la ruta o lo que lleva la descarga. */
    private fun drawSpare(c: Canvas, x: Float, y: Float, r: Float, alpha: Int) {
        val k = spare; val t = tune
        if (k != null) drawDial(c, k, x, y, r, alpha) else if (t != null) drawCover(c, t, x, y, r, alpha)
    }

    private val ringBlack = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.BLACK }
    private val ringHalo = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val skin = Path()
    private val stem = Path()
    /**
     * La forma de la gota, [g] más ancha: de la cámara salen dos mitades unidas por una cintura suave que se va llenando. Entera es la
     * pastilla de siempre. La cintura nunca es más estrecha que el lente, y no aparece hasta que las mitades se han separado: juntas haría picos.
     */
    private fun body(g: Float): Path {
        val r = ring * (0.66f + 0.34f * ease(life / 0.34f)) + g
        val l = min(pill.left + ring, cx - flat); val e = max(pill.right - ring, cx + flat); val a = cx - flat; val b = cx + flat
        val w = r * (1f - 0.2f * sin(PI.toFloat() * ((life - BORN) / (1f - BORN)).coerceIn(0f, 1f)) * ease(min(a - l, e - b) / (1.5f * ring)))
        skin.reset(); skin.moveTo(l, cy - r)
        var m = (l + a) / 2f; skin.cubicTo(m, cy - r, m, cy - w, a, cy - w); skin.lineTo(b, cy - w)
        m = (e + b) / 2f; skin.cubicTo(m, cy - w, m, cy - r, e, cy - r)
        skin.arcTo(e - r, cy - r, e + r, cy + r, -90f, 180f, false)
        skin.cubicTo(m, cy + r, m, cy + w, b, cy + w); skin.lineTo(a, cy + w)
        m = (l + a) / 2f; skin.cubicTo(m, cy + w, m, cy + r, l, cy + r)
        skin.arcTo(l - r, cy - r, l + r, cy + r, 90f, 180f, false); skin.close()
        return skin
    }
    /** El cuello entre la cápsula y la burbuja, cada vez más fino hasta que se rompe. Los dos círculos están a la misma altura. */
    private fun stem(x1: Float, r1: Float, x2: Float, r2: Float, reach: Float): Boolean {
        val gone = abs(x1 - x2); if (gone <= abs(r1 - r2) + 0.5f || gone >= r1 + r2 + reach) return false
        // De dónde a dónde agarra en cada círculo: ancho mientras se tocan, un hilo justo antes de soltarse.
        val hold = 1f - ((gone - (r1 - r2)) / (2f * r2 + reach)).coerceIn(0f, 1f); val h = r2 * (0.18f + 0.82f * hold)
        val s = if (x2 < x1) -1f else 1f
        val h1 = min(h * 1.25f, r1 * 0.95f); val xa = x1 + s * kotlin.math.sqrt(r1 * r1 - h1 * h1); val xb = x2 - s * kotlin.math.sqrt(max(0f, r2 * r2 - h * h))
        val m = (xa + xb) / 2f; val t = h * (0.35f + 0.65f * hold)
        stem.reset(); stem.moveTo(xa, cy - h1); stem.quadTo(m, cy - t, xb, cy - h); stem.lineTo(xb, cy + h); stem.quadTo(m, cy + t, xa, cy + h1); stem.close()
        return true
    }

    /** La cápsula cerrada, en coordenadas de la pantalla. Devuelve en cuántos ms cambia algo de lo que enseña; 0 si nada. */
    private fun drawRing(c: Canvas): Long {
        val t = tune; val timer = clock
        if (life <= 0f) return 0L
        val whole = life >= 1f; val out = ease(life / 0.4f)
        if (whole) c.drawRoundRect(pill, ring, ring, ringBlack) else c.drawPath(body(0f), ringBlack)
        val g = 0.8f * d; ringHalo.strokeWidth = 1.6f * d
        fun aura() {
            if (whole) c.drawRoundRect(pill.left - g, pill.top - g, pill.right + g, pill.bottom + g, ring + g, ring + g, ringHalo)
            else { ringHalo.alpha = (ringHalo.alpha * out).toInt(); c.drawPath(body(g), ringHalo) }
        }
        /** La burbuja va después del borde de la cápsula: mientras están unidas, el cuello lo tapa. */
        fun bubble() {
            if (!pair || bud <= 0f) return
            val x0 = pill.left + ring; val x = x0 + (bubbleX() - x0) * bud; val r = BUBBLE * d * (0.62f + 0.38f * ease(bud))
            ringHalo.color = light(spare?.tone ?: t?.cover?.tone ?: BRAND, 0.15f); ringHalo.alpha = (110 * out * ease((bud - 0.3f) / 0.4f)).toInt(); c.drawCircle(x, cy, r + g, ringHalo)
            c.drawCircle(x, cy, r, ringBlack)
            if (bud < 1f && stem(x0, ring, x, r, 3.4f * d)) c.drawPath(stem, ringBlack)
            drawSpare(c, x, cy, r * 0.74f, (255 * mix * out * ease((bud - 0.45f) / 0.5f)).toInt())
        }
        if (timer != null) {
            if (timer.kind == Clock.FILM) {
                // Pulso suave en azul-morado al ritmo del segundero: sin cuadros extra entre segundos.
                val pulse = ((timer.tick.ms() / 1000L) and 1L) == 0L
                ringHalo.color = light(timer.tone, 0.22f); ringHalo.alpha = if (pulse) 245 else 115
            } else {
                ringHalo.color = light(timer.tone, 0.15f); ringHalo.alpha = if (timer.over) 255 else 150
            }
            aura(); bubble()
            drawClock(c, timer, mix)
            // Una vez por segundo, y ninguna si está encogida o en pausa; grabando sigue latiendo aunque se encoja.
            val next = timer.tick.next()
            return if (next > 0L && (fit > 0f || timer.kind == Clock.FILM)) next + 4L else 0L
        }
        if (t == null) { bubble(); return 0L }
        val live = live(t)
        val k = 0.3f + 0.7f * (if (live) level(1, SystemClock.uptimeMillis() / 1000f) else 0f)
        // Solo el borde fino, sólido y pegado a la forma, que late con la música (sin velos translúcidos que asomen por debajo).
        ringHalo.color = light(t.cover?.tone ?: BRAND, 0.15f); ringHalo.alpha = (60 + 170 * k).toInt().coerceAtMost(255); aura(); bubble()
        drawPill(c, t, mix, live)
        return if (live) 66L else 0L
    }

    private fun drawPill(c: Canvas, t: LockTrack, a: Float, live: Boolean) {
        // Encogida no hay sitio para la carátula ni las barras: se apagan antes de llegar a la cámara.
        val seen = a * ((fit - 0.4f) / 0.6f).coerceIn(0f, 1f) * ease((life - 0.6f) / 0.4f)
        if (!wide && !two || seen <= 0f) return
        val alpha = (seen * 255).toInt()
        // Cada cosa en el centro de su extremo redondo, para que quede a la misma distancia del borde.
        val ar = ring * 0.62f; val ax = pill.left + ring
        drawCover(c, t, ax, cy, ar, alpha)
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

    private val digits = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; typeface = Typeface.create(Typeface.DEFAULT, 600, false); fontFeatureSettings = "tnum" }
    private val hands = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }

    private val arc = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }
    /** Una imagen dentro de un círculo. */
    private fun drawRound(c: Canvas, b: android.graphics.Bitmap, x: Float, y: Float, r: Float, alpha: Int) {
        pillDst.set(x - r, y - r, x + r, y + r); pillSrc.set(0, 0, b.width, b.height)
        pillClip.reset(); pillClip.addCircle(x, y, r, Path.Direction.CW)
        c.save(); c.clipPath(pillClip); pillArt.alpha = alpha; c.drawBitmap(b, pillSrc, pillDst, pillArt); c.restore()
    }
    /** El dibujo de lo que hay en marcha: el reloj del temporizador, o la pausa si está parado; la descarga con lo que lleva; el próximo giro. */
    private fun drawDial(c: Canvas, k: Clock, x: Float, y: Float, r: Float, alpha: Int) {
        if (k.kind == Clock.FILM) {
            val pulse = ((k.tick.ms() / 1000L) and 1L) == 0L
            pillInk.color = light(k.tone, 0.08f); pillInk.alpha = alpha; c.drawCircle(x, y, r, pillInk)
            // Anillo y punto central de grabación en blanco frío, latiendo una vez por segundo.
            arc.strokeWidth = r * 0.16f; arc.color = Color.WHITE; arc.alpha = (alpha * 0.92f).toInt()
            c.drawCircle(x, y, r * 0.58f, arc)
            pillInk.color = Color.WHITE; pillInk.alpha = (alpha * (if (pulse) 1f else 0.62f)).toInt()
            c.drawCircle(x, y, r * (if (pulse) 0.30f else 0.24f), pillInk)
            return
        }
        if (k.kind == Clock.LOAD) {
            val w = r * 0.2f; val o = r - w / 2f; arc.strokeWidth = w
            arc.color = Color.WHITE; arc.alpha = alpha * 0x33 / 255; c.drawCircle(x, y, o, arc)
            if (k.part > 0f) { arc.color = light(k.tone, 0.1f); arc.alpha = alpha; c.drawArc(x - o, y - o, x + o, y + o, -90f, 360f * k.part, false, arc) }
            k.picture(svc)?.let { drawRound(c, it, x, y, r * 0.64f, alpha) }
            return
        }
        if (k.kind == Clock.ROUTE) {
            pillInk.color = light(k.tone, 0.05f); pillInk.alpha = alpha; c.drawCircle(x, y, r, pillInk)
            val b = k.picture(svc)
            if (b != null) drawRound(c, b, x, y, r * 0.86f, alpha)
            else {
                // Sin la flecha de la app: la punta de «vas por aquí».
                pillClip.reset(); pillClip.moveTo(x, y - r * 0.56f); pillClip.lineTo(x + r * 0.44f, y + r * 0.46f); pillClip.lineTo(x, y + r * 0.22f); pillClip.lineTo(x - r * 0.44f, y + r * 0.46f); pillClip.close()
                pillInk.color = Color.WHITE; pillInk.alpha = alpha; c.drawPath(pillClip, pillInk)
            }
            return
        }
        pillInk.color = light(k.tone, 0.05f); pillInk.alpha = alpha; c.drawCircle(x, y, r, pillInk)
        hands.strokeWidth = r * 0.2f; hands.alpha = alpha
        if (k.paused) { c.drawLine(x - r * 0.24f, y - r * 0.34f, x - r * 0.24f, y + r * 0.34f, hands); c.drawLine(x + r * 0.24f, y - r * 0.34f, x + r * 0.24f, y + r * 0.34f, hands) }
        else { c.drawLine(x, y, x, y - r * 0.55f, hands); c.drawLine(x, y, x + r * 0.38f, y + r * 0.2f, hands) }
    }

    /** Con una hora o más, en la pastilla solo caben los minutos. */
    private fun short(k: Clock): String { if (k.kind != Clock.TIMER && k.kind != Clock.FILM) return k.far; val m = k.tick.ms(); return if (m >= 3_600_000L) "${(m + 59_999L) / 60_000L} min" else k.tick.text() }

    private fun drawClock(c: Canvas, k: Clock, a: Float) {
        val alpha = (a * ((fit - 0.4f) / 0.6f).coerceIn(0f, 1f) * ease((life - 0.6f) / 0.4f) * 255).toInt()
        if (alpha <= 0) return
        drawDial(c, k, pill.left + ring, cy, ring * 0.62f, alpha)
        val t = short(k); val from = cx + ring + flat; val room = pill.right - 7f * d - from
        digits.textSize = 13f * d; val w = digits.measureText(t); if (w > room) digits.textSize *= room / w
        digits.alpha = if (k.paused) (alpha * 0.6f).toInt() else alpha
        c.drawText(t, from + (room - min(w, room)) / 2f, cy + digits.textSize * 0.36f, digits)
    }

    // ---------------- Anillo ----------------

    private inner class RingView : View(svc) {
        private val loc = IntArray(2)
        private val tick = Runnable { invalidate() }
        private var downX = 0f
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
            if (!shown || tune == null && clock == null || cardDrawn) return
            getLocationOnScreen(loc)
            c.save(); c.translate(-loc[0].toFloat(), -loc[1].toFloat())
            val next = drawRing(c)
            c.restore()
            if (next > 0L) postDelayed(tick, next)
        }

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(e: MotionEvent): Boolean {
            if (!shown) return false
            // Bajar el dedo desde aquí lleva el panel, como desde el resto de la barra. Se esperaba a que se levantara, y con un tirón
            // rápido Android ya se había quedado el dedo: salía el de Huawei.
            if (RecentsGesture.lendShade(e)) return true
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> { downX = e.rawX; downY = e.rawY }
                MotionEvent.ACTION_UP -> if (e.rawY - downY > 24f * d) { if (!RecentsGesture.openShade()) svc.performGlobalAction(AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS) }
                    else if (two && abs(e.rawX - downX) > 24f * d) swap()
                    else if (pair && downX < pill.left - 1f * d) swap()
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
        // Los botones de cristal: cuerpo, borde con sus dos destellos, luz que rebota dentro y sombra.
        private val body = Array(3) { Paint(Paint.ANTI_ALIAS_FLAG) }
        private val gleam = Array(3) { Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 1.2f * d } }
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
            val t = tune
            val timer = clock
            if (!shown || t == null && timer == null) return
            // Solo tapa el anillo mientras está abierta: el último cuadro al cerrarse no debe volver a esconderlo.
            if (opened && !cardDrawn) { cardDrawn = true; ringView?.invalidate() }
            getLocationOnScreen(loc)
            c.save(); c.translate(-loc[0].toFloat(), -loc[1].toFloat())
            val e = open.coerceAtLeast(0f); val k = min(e, 1f)
            val sec = SystemClock.uptimeMillis() / 1000f
            val live = timer == null && t != null && live(t)
            val color = timer?.tone ?: t?.cover?.tone ?: BRAND

            // La forma: de la cápsula a la tarjeta, pasando por una gota que cuelga de ella. Con un pelo de rebote al abrirse.
            val full = hang(e); val r = lerp(ring, 34f * d, full)
            if (k > 0f) {
                val a = (k * 255).toInt()
                if (color != tinted) {
                    tinted = color
                    tint.shader = RadialGradient(card.left + 48f * d, card.top + 50f * d, card.width() * 0.75f, (color and 0xFFFFFF) or 0x2E000000, color and 0xFFFFFF, Shader.TileMode.CLAMP)
                    inner.shader = LinearGradient(0f, card.top, 0f, card.bottom, color and 0xFFFFFF, (light(color, 0.3f) and 0xFFFFFF) or 0x40000000, Shader.TileMode.CLAMP)
                    tintGlass(color, (if (timer == null) t?.cover?.tone2 else null) ?: Color.WHITE)
                }
                if (full > 0f) for (j in 1..3) {
                    val g = j * 3f * d
                    shade.alpha = (a * full * (0.16f - j * 0.04f)).toInt()
                    c.drawRoundRect(shape.left - g, shape.top - g + 5f * d, shape.right + g, shape.bottom + g + 5f * d, r + g, r + g, shade)
                }
                // Debajo, siempre opaca: fundiendo el negro de la cápsula con el fondo de la tarjeta, a mitad de camino se veía lo de detrás.
                fun coat(p: Paint) { if (full >= 1f) c.drawRoundRect(shape, r, r, p) else c.drawPath(blob, p) }
                coat(black); base.alpha = a; coat(base); tint.alpha = a; coat(tint); shine.alpha = a; coat(shine)
                val i = 2.5f * d
                if (full > 0f) { inner.alpha = (a * full).toInt(); c.drawRoundRect(shape.left + i, shape.top + i, shape.right - i, shape.bottom - i, r - i, r - i, inner) }
                rim.alpha = a; if (full < 1f) c.drawPath(blob, rim) else c.drawRoundRect(shape.left + 0.5f * d, shape.top + 0.5f * d, shape.right - 0.5f * d, shape.bottom - 0.5f * d, r, r, rim)
            }
            else c.drawRoundRect(pill, ring, ring, black)

            // Lo de la pastilla se apaga mientras crece; lo de la tarjeta se enciende al final.
            val pillFade = (1f - e / 0.3f).coerceIn(0f, 1f)
            if (pillFade > 0f) { if (timer != null) drawClock(c, timer, pillFade) else if (t != null) drawPill(c, t, pillFade, live) }
            val inside = ((e - 0.62f) / 0.34f).coerceIn(0f, 1f) * mix
            // Mientras se junta es más estrecha que lo que lleva dentro.
            if (inside > 0f && e < 1f) c.clipPath(blob)
            if (inside > 0f) { if (timer != null) drawTimer(c, timer, inside) else if (t != null) drawInside(c, t, inside, sec, live, color) }
            c.restore()
            if (!moving && live && opened) postDelayed(tick, 33L)
            else if (!moving && timer != null && opened) timer.tick.next().let { if (it > 0L) postDelayed(tick, it + 4L) }
        }

        private val blob = Path()
        /**
         * La silueta con [e] abierta. Arriba, la cápsula; debajo, la gota: sus lados se cierran antes de que suba el pie, así que primero se
         * estrecha y luego queda colgando de la cápsula, con un hombro suave a cada lado, hasta que entra del todo. Devuelve cuánto hay de
         * tarjeta: 1 es el rectángulo redondeado de siempre, 0 la gota.
         */
        private fun hang(e: Float): Float {
            val w = if (e > 1f) e else e.pow(1.8f); val small = 7f * d
            val l = lerp(cx - small, card.left, w); val t = lerp(pill.top, card.top, e); val rr = lerp(cx + small, card.right, w); val foot = lerp(pill.bottom, card.bottom, e)
            shape.set(min(l, pill.left), t, max(rr, pill.right), foot)
            val gl = l - pill.left; val gr = pill.right - rr; val full = (-max(gl, gr) / (30f * d)).coerceIn(0f, 1f)
            if (full >= 1f) { blob.rewind(); blob.addRoundRect(shape, 34f * d, 34f * d, Path.Direction.CW); return 1f }
            val q = lerp(ring, 34f * d, full); val neck = t + 2f * ring; val deep = (foot - neck).coerceAtLeast(0f)
            // Lo que queda por debajo de la cápsula se reparte entre el hombro y la curva del pie; casi dentro, los dos se aplanan.
            fun shoulder(g: Float): Pair<Float, Float> { val out = min(ring, g * 0.45f); return out to min(30f * d, g - out) }
            blob.rewind(); blob.moveTo(shape.left + q, t); blob.lineTo(shape.right - q, t)
            oval.set(shape.right - 2f * q, t, shape.right, t + 2f * q); blob.arcTo(oval, -90f, 90f, false)
            val half = (rr - l) / 2f; val turn = min(34f * d, half)
            if (gr > 0f) {
                val (out, f) = shoulder(gr); val fy = min(f * 0.8f, deep * 0.5f)
                blob.lineTo(shape.right, neck - out); blob.quadTo(shape.right, neck, shape.right - out, neck); blob.lineTo(rr + f, neck); blob.cubicTo(rr + f * 0.42f, neck, rr, neck + fy * 0.30f, rr, neck + fy)
                val by = min(turn, deep - fy); blob.lineTo(rr, foot - by); blob.cubicTo(rr, foot - by * 0.45f, rr - turn * 0.55f, foot, rr - turn, foot)
            } else { blob.lineTo(rr, foot - turn); blob.cubicTo(rr, foot - turn * 0.45f, rr - turn * 0.55f, foot, rr - turn, foot) }
            blob.lineTo(l + turn, foot)
            if (gl > 0f) {
                val (out, f) = shoulder(gl); val fy = min(f * 0.8f, deep * 0.5f); val by = min(turn, deep - fy)
                blob.cubicTo(l + turn * 0.55f, foot, l, foot - by * 0.45f, l, foot - by); blob.lineTo(l, neck + fy); blob.cubicTo(l, neck + fy * 0.30f, l - f * 0.42f, neck, l - f, neck); blob.lineTo(shape.left + out, neck)
                blob.quadTo(shape.left, neck, shape.left, neck - out)
            } else { blob.cubicTo(l + turn * 0.55f, foot, l, foot - turn * 0.45f, l, foot - turn) }
            blob.lineTo(shape.left, t + q); oval.set(shape.left, t, shape.left + 2f * q, t + 2f * q); blob.arcTo(oval, 180f, 90f, false); blob.close()
            return full
        }

        private val word = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; textSize = 15f * d; typeface = Typeface.create(Typeface.DEFAULT, 600, false); textAlign = Paint.Align.CENTER }
        private val key = RectF()
        /** El sitio del botón [i] de los [n] del temporizador. */
        private fun keyAt(i: Int, n: Int): RectF {
            val pad = 18f * d; val gap = 10f * d; val w = (card.width() - 2f * pad - gap * (n - 1)) / n; val y = card.top + ROW_Y * d - 2f * d
            key.set(card.left + pad + i * (w + gap), y - 23f * d, card.left + pad + i * (w + gap) + w, y + 23f * d); return key
        }

        /** Lo otro que hay en marcha, arriba a la derecha: un toque lo pone delante. */
        private fun drawChip(c: Canvas, alpha: Int) {
            val x = card.right - 35f * d; val y = card.top + 50f * d
            ink.color = Color.WHITE; ink.alpha = alpha * 0x26 / 255; c.drawCircle(x, y, 18f * d, ink)
            drawSpare(c, x, y, 13.5f * d, alpha)
        }
        private fun onChip(x: Float, y: Float) = two && abs(x - (card.right - 35f * d)) < 27f * d && abs(y - (card.top + 50f * d)) < 30f * d

        /** Lo que hay en marcha: su dibujo, el tiempo, los metros o el porcentaje en grande, y los botones que trae su aviso. */
        private fun drawTimer(c: Canvas, k: Clock, a: Float) {
            val alpha = (a * 255).toInt(); val ms = SystemClock.uptimeMillis()
            val dt = if (lastMs == 0L) 0f else ((ms - lastMs) / 1000f).coerceAtMost(0.1f); lastMs = ms
            val pad = 18f * d; val x = card.left + pad + 29f * d; val y = card.top + 52f * d
            drawDial(c, k, x, y, 27f * d, alpha)
            val tx = x + 29f * d + 14f * d; val room = card.right - pad - tx - (if (two) 46f * d else 0f)
            if (two) drawChip(c, alpha)
            digits.textSize = 38f * d; val t = k.text(); val w = digits.measureText(t); if (w > room) digits.textSize *= room / w
            digits.alpha = if (k.paused) (alpha * 0.6f).toInt() else alpha
            // Con dos líneas debajo, todo sube un poco para no llegar a los botones.
            val up = if (k.more.isEmpty()) 0f else 7f * d
            c.drawText(t, tx, y + 8f * d - up, digits)
            artist.alpha = ((if (k.kind == Clock.ROUTE) 0xE6 else 0x99) * a).toInt(); c.drawText(fits.get(k.label, artist, room), tx, y + 28f * d - up, artist)
            if (k.more.isNotEmpty()) { artist.alpha = (0x80 * a).toInt(); c.drawText(fits.get(k.more, artist, room), tx, y + 46f * d - up, artist) }
            var busy = false; val follow = 1f - exp(-dt / 0.045f)
            // Sin botones quedaba media tarjeta vacía: la descarga enseña ahí su barra.
            if (k.acts.isEmpty() && k.kind == Clock.LOAD) {
                val b = keyAt(0, 1); val h = 4f * d; val cy = b.centerY(); val l = b.left + 4f * d; val w = b.width() - 8f * d
                ink.color = Color.WHITE; ink.alpha = alpha * 0x26 / 255; c.drawRoundRect(l, cy - h, l + w, cy + h, h, h, ink)
                if (k.part > 0f) { ink.color = light(k.tone, 0.08f); ink.alpha = alpha; c.drawRoundRect(l, cy - h, l + (w * k.part).coerceAtLeast(2f * h), cy + h, h, h, ink) }
            }
            for (i in k.acts.indices) {
                val goal = if (pressed == i) 1f else 0f
                press[i] = if (abs(goal - press[i]) < 0.01f) goal else { busy = true; press[i] + (goal - press[i]) * follow }
                val b = keyAt(i, k.acts.size); b.inset(b.width() * 0.02f * press[i], b.height() * 0.05f * press[i]); val r = b.height() / 2f
                ink.color = if (i == 0) light(k.tone, 0.08f) else Color.WHITE; ink.alpha = (alpha * (if (i == 0) 0.95f - 0.2f * press[i] else 0.14f + 0.1f * press[i])).toInt()
                c.drawRoundRect(b, r, r, ink)
                word.alpha = alpha; c.drawText(TextUtils.ellipsize(k.acts[i].title, word, b.width() - 20f * d, TextUtils.TruncateAt.END).toString(), b.centerX(), b.centerY() + 5.3f * d, word)
            }
            if (busy) postInvalidateOnAnimation() else lastMs = 0L
        }

        private fun rgb(c: Int, a: Int) = (c and 0xFFFFFF) or (a shl 24)

        /** Los degradados que dependen del color de la carátula: se rehacen solo cuando cambia la canción. */
        private fun tintGlass(color: Int, second: Int) {
            val row = card.top + ROW_Y * d
            val glow = light(color, 0.45f)
            for (i in 0..2) {
                val x = card.centerX() + (i - 1) * GAP * d
                val rad = (if (i == 1) 27f else 22f) * d
                // Cristal líquido: el centro limpio, y el color de la carátula recogido en el borde, donde el vidrio es más grueso.
                val k = if (i == 1) 1f else 0.62f; fun n(a: Int) = (a * k).toInt()
                body[i].shader = RadialGradient(x, row, rad, intArrayOf(rgb(glow, n(0x0C)), rgb(glow, n(0x12)), rgb(glow, n(0x46)), rgb(glow, n(0x96))), floatArrayOf(0f, 0.58f, 0.86f, 1f), Shader.TileMode.CLAMP)
                // La luz entra por arriba a la izquierda y sale por el lado contrario, ya teñida.
                val out = light(second, 0.45f)
                gleam[i].shader = android.graphics.SweepGradient(x, row, intArrayOf(rgb(out, 0x70), rgb(out, 0xE6), rgb(glow, 0x38), rgb(glow, 0x30), 0xF2FFFFFF.toInt(), rgb(glow, 0x48), rgb(out, 0x70)), floatArrayOf(0f, 0.125f, 0.28f, 0.47f, 0.625f, 0.79f, 1f))
            }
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

            // Las barras, arriba a la derecha, en el color de la carátula. Con un temporizador esperando, ese sitio es suyo.
            if (two) drawChip(c, alpha)
            val bx = card.right - pad - 22f * d; val by = artBox.centerY()
            ink.color = light(color, 0.35f); ink.alpha = (alpha * 0.9f).toInt()
            if (!two) for (i in 0..2) {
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
                val rad = (if (i == 1) 27f else 22f) * d; val z = 1f - 0.08f * p
                // Sombra corta debajo; al hundirse se acerca.
                drop.alpha = (alpha * (0.16f - 0.08f * p)).toInt(); c.drawCircle(x, row + (2f - 1.2f * p) * d, rad * z + 0.6f * d, drop)
                c.save(); c.scale(z, z, x, row)
                body[i].alpha = alpha; c.drawCircle(x, row, rad, body[i])
                if (p > 0f) { ink.color = light(color, 0.55f); ink.alpha = (alpha * 0.20f * p).toInt(); c.drawCircle(x, row, rad, ink) }
                // Dos hilos de luz por dentro: el de entrada, corto y blanco; el de salida, más largo y del color que acompaña a la carátula.
                val n = 3.6f * d; oval.set(x - rad + n, row - rad + n, x + rad - n, row + rad - n)
                val was = caustic.color; caustic.strokeWidth = 1.3f * d
                caustic.color = Color.WHITE; caustic.alpha = alpha * 0x78 / 255; c.drawArc(oval, 206f, 38f, false, caustic)
                caustic.color = was; caustic.alpha = alpha * 0x6E / 255; c.drawArc(oval, 14f, 62f, false, caustic)
                gleam[i].alpha = alpha; c.drawCircle(x, row, rad - 0.6f * d, gleam[i])
                c.restore()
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
            if (onChip(x, y)) return SWAP
            clock?.let { k ->
                for (i in k.acts.indices) if (keyAt(i, k.acts.size).contains(x, y)) return i
                return if (y < card.top + 96f * d) OPEN else -1
            }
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
                        p == SWAP -> if (hit(x, y) == SWAP) swap()
                        clock != null && p in 0..2 -> if (hit(x, y) == p) clock?.acts?.getOrNull(p)?.actionIntent?.let { try { it.send() } catch (_: Throwable) { } }
                        p in 0..2 && hit(x, y) == p -> LockMusic.deskButton(tune, p)
                        p == OPEN && hit(x, y) == OPEN -> openApp()
                    }
                    if (opened) main.postDelayed(autoClose, STAY_MS)
                    invalidate()
                }
            }
            return true
        }
    }

    companion object {
        // El aviso debe nacer del mismo punto aunque se haya ajustado la posición de la cápsula.
        class Lens(val x: Float, val y: Float, val radius: Float, val flat: Float)
        fun camera(m: android.view.WindowMetrics, sp: android.content.SharedPreferences, d: Float): Lens {
            val cut = m.windowInsets.displayCutout?.boundingRectTop?.takeIf { !it.isEmpty && it.top <= 0 }
                ?: return Lens(m.bounds.width() / 2f, 14f * d, 14f * d, 0f)
            // En Huawei el lente queda en la parte baja del recorte alto. En los Mate también cabe el sensor 3D.
            val tall = cut.height() > cut.width() * 1.3f
            val wide = cut.width() > cut.height() * 1.3f
            val y = cut.exactCenterY() + ((if (tall) DROP else 0f) + sp.getInt("island_y", 0)) * d
            val r = (if (wide) cut.height() else cut.width()) / 2f + ((if (tall) 4f else 3f) + sp.getInt("island_size", 0)) * d
            return Lens(cut.exactCenterX(), y, r, if (wide) (cut.width() - cut.height()) / 2f else 0f)
        }

        /** Quita o devuelve los iconos de avisos de la barra; contesta si puede. Lo pone el ayudante de Shizuku ([NativeOpen]) mientras está encendido. */
        var hideIcons: ((Boolean) -> Boolean)? = null
        /** Dónde se ha visto la cápsula hace poco, con su halo: las imágenes de las apps la llevan. */
        fun trace(): RectF? = if (!mark.isEmpty && SystemClock.uptimeMillis() - seenAt < REACH_MS) mark else null
        private val mark = RectF()
        private val spot = RectF()
        private var seenAt = 0L
        private const val REACH_MS = 900_000L
        /** La burbuja de lo que espera detrás: su radio y su distancia a la cápsula (dp). */
        private const val BUBBLE = 11.5f
        private const val BUBBLE_GAP = 4f
        private const val MIX_S = 0.24f
        /** Hasta aquí la gota solo asoma por detrás de la cámara; después se estira. */
        private const val BORN = 0.16f
        private const val WANE_S = 0.42f
        private const val SOAK_S = 0.3f
        private const val SWAP = 4
        /** La música, entre lo que puede ir delante ([picked]); lo demás es la clase de [Clock]. */
        private const val MUSIC = -1
        /** En pausa se queda este rato, por si se reanuda; luego se va. */
        const val KEEP_MS = 60_000L
        /** Abierta sin tocarla, se cierra sola. */
        const val STAY_MS = 6_000L
        const val SHUT_S = 0.44f
        /** Lo que la pastilla ancha crece a cada lado del anillo de la cámara. */
        const val SIDE = 28f
        /** Con un temporizador, para que quepa «10:00». */
        const val CLOCK_SIDE = 40f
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
