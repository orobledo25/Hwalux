package com.hwalux.launcher

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.annotation.SuppressLint
import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.Configuration
import android.database.ContentObserver
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.PixelFormat
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.widget.FrameLayout
import android.view.ViewConfiguration
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityManager
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * El gesto de subir desde la barra, dibujado por Hwalux. Con un launcher que no es el suyo, EMUI encoge
 * la app con bordes rectos y sin seguir al dedo, y en la vista de recientes ignora el gesto.
 *
 * Una franja invisible sobre la barra recoge el dedo. Al empezar se toma una imagen de la app, y una
 * ventana a pantalla completa («escenario») dibuja el escritorio con esa imagen encima, siguiendo al
 * dedo. Al soltar se va al inicio o, si el dedo se detuvo, a recientes; el escritorio continúa la misma
 * animación donde iba. Las de las últimas apps se conservan un rato en memoria, para
 * enseñarlas al cambiar de una a otra; nunca se escriben en el teléfono. No se leen textos de la pantalla.
 *
 * Si algo falta (imagen, escritorio sin cargar) se hace lo mismo sin dibujo, y si el servicio se apaga
 * vuelve el gesto de EMUI.
 */
class RecentsGesture : AccessibilityService() {
    private var strip: View? = null
    private var overRecents = false
    /** Este toque empezó con el escritorio delante. */
    private var homeTouch = false
    private var stage: Stage? = null
    /** App que está delante, según el sistema. */
    private var front: String? = null
    private var frontAt = 0L

    private val wm get() = getSystemService(WindowManager::class.java)

    /** Con la pantalla apagada la franja quedaría sobre el bloqueo; al desbloquear vuelve. */
    private val screen = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == Intent.ACTION_SHUTDOWN) { closing = true; Banners.sync(context, leaving = true); return }
            if (intent.action == Intent.ACTION_POWER_DISCONNECTED) { LockCharge.seen = false; return }
            // Enchufado mientras se usa: no hay bloqueo que animar, y al bloquear más tarde ya no viene a cuento.
            if (intent.action == Intent.ACTION_POWER_CONNECTED) {
                if (getSystemService(android.os.PowerManager::class.java).isInteractive && !getSystemService(KeyguardManager::class.java).isKeyguardLocked) LockCharge.seen = true
                return
            }
            if (intent.action == Safety.HOME_CHANGED) { Banners.sync(context); recentsMade = false; if (!Safety.isHome(context)) stepDown(); fit(); main.removeCallbacks(refit); main.postDelayed(refit, 800L) }
            else if (intent.action == Intent.ACTION_SCREEN_OFF) { Banners.hide(); overLock = null; abort(); dropIdle.run(); hide(); island?.update(); turner?.asleep(); LockActivity.dimmed(); LockActivity.open(context) }
            else if (intent.action == Intent.ACTION_SCREEN_ON) LockActivity.lit(context)
        }
    }

    /** La app que enseñó una pantalla desde que se apagó el teléfono: con él bloqueado, solo puede ser una llamada, una alarma o la cámara. */
    private var overLock: ComponentName? = null
    private var overAt = 0L
    /** La última pantalla de otra app, o null si lo último fue Hwalux. A diferencia de [overLock], apagar no la olvida. */
    private var seen: ComponentName? = null

    /** Este aviso lo manda la interfaz del sistema, no el sistema: a un receptor no exportado no le llega nunca. */
    private val unlocked = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            // El aviso puede llegar tarde, con el teléfono ya bloqueado otra vez: entonces no va con esta pantalla.
            if (!getSystemService(KeyguardManager::class.java).isKeyguardLocked) { LockSound.unlocked(); LockActivity.close() }
            fit()
            island?.update(); turner?.awake(); forgetOld()
            show(false)
        }
    }

    /** Al colgar con el teléfono bloqueado vuelve el reloj. Si él ya está debajo de la llamada, se le deja salir solo. */
    private val audio by lazy { getSystemService(android.media.AudioManager::class.java) }
    private val main = Handler(Looper.getMainLooper())
    private var talking = false
    private val hungUp = Runnable { if (!talking) LockActivity.callOver(this) }
    private val calls = android.media.AudioManager.OnModeChangedListener { m ->
        val was = talking
        talking = m == android.media.AudioManager.MODE_IN_CALL || m == android.media.AudioManager.MODE_IN_COMMUNICATION
        main.removeCallbacks(hungUp)
        if (was && !talking) main.postDelayed(hungUp, if (LockActivity.below) 600L else 60L)
    }

    /** El teléfono pasa de gestos a botones, o al revés. */
    private val navigation = object : ContentObserver(Handler(Looper.getMainLooper())) {
        override fun onChange(self: Boolean) {
            if (buttons(this@RecentsGesture)) { abort(); dropIdle.run(); hide() }
            else show(false)
        }
    }

    /** El teléfono se está apagando: el servicio se va sin que nadie lo haya apagado. */
    private var closing = false

    override fun onServiceConnected() {
        instance = this
        Banners.sync(this)
        getSharedPreferences(HomeSettings.FILE, Context.MODE_PRIVATE).edit().putBoolean(EXPECTED, true).apply()
        Pause.woke(this)
        if (LockCharge.seen == null) LockCharge.seen = try { Battery.read(this).charging } catch (_: Throwable) { null }
        try { contentResolver.registerContentObserver(Settings.Secure.getUriFor(NAV_KEY), false, navigation) } catch (_: Throwable) { }
        // Encenderlo en Accesibilidad ya es pedir el gesto, salvo que se encienda para el doble toque.
        if (Edition.huawei && !gestureOn(this) && !others(this)) getSharedPreferences(HomeSettings.FILE, Context.MODE_PRIVATE).edit().putBoolean("recents_gesture", true).apply()
        registerReceiver(screen, IntentFilter(Intent.ACTION_SCREEN_OFF).apply { addAction(Intent.ACTION_SCREEN_ON); addAction(Safety.HOME_CHANGED); addAction(Intent.ACTION_POWER_CONNECTED); addAction(Intent.ACTION_POWER_DISCONNECTED); addAction(Intent.ACTION_SHUTDOWN) }, Context.RECEIVER_NOT_EXPORTED)
        registerReceiver(unlocked, IntentFilter(Intent.ACTION_USER_PRESENT), Context.RECEIVER_EXPORTED)
        try { audio.addOnModeChangedListener(mainExecutor, calls) } catch (_: Throwable) { }
        fit()
        if (HomeActivity.current?.inFront == true) show(false)
        HomeActivity.current?.serviceChanged()
        // Hwalux acaba de arrancar (una actualización, un reinicio, el sistema lo cerró) con el teléfono ya bloqueado: el aviso de que se
        // apagó la pantalla no le llegó, y se quedaba el bloqueo de Huawei hasta la próxima vez.
        try {
            if (LockActivity.active(this) && getSystemService(KeyguardManager::class.java).isKeyguardLocked) {
                if (getSystemService(android.os.PowerManager::class.java).isInteractive) LockActivity.lit(this) else LockActivity.open(this)
            }
        } catch (_: Throwable) { }
    }

    /** Hwalux es el launcher predeterminado. Guardado: al apagarse la pantalla no hay tiempo de preguntarlo. */
    private var serving = false
    /** El sistema avisa del cambio a la vez que lo hace: por si al preguntar aún no estaba apuntado. */
    private val refit = Runnable { fit() }
    /**
     * Pone lo que esté encendido, o lo retira todo si el launcher predeterminado es otro: quedaban los paneles, el bloqueo y la cápsula de
     * un launcher que la persona ya había quitado. Los ajustes no se tocan, así que al volver a elegirlo todo está como lo dejó.
     */
    private fun fit() {
        val on = Safety.serves(this)
        if (on != serving) { serving = on; android.util.Log.i("Hwalux", if (on) "launcher predeterminado: bloqueo y paneles puestos" else "otro launcher es el predeterminado: bloqueo y paneles retirados") }
        shadeSet(on && Shade.wanted(this)); volumeSet(on && VolumeKeys.wanted(this)); islandSet(on && islandOn(this)); turnSet(on && TurnButton.wanted(this))
    }

    /** La cápsula de música sobre la cámara, si está encendida. */
    private var island: MusicIsland? = null
    internal val bannerBusy get() = island?.unfolded == true || stage != null || covering
    /** El panel de avisos de cristal, si está encendido. */
    private var shade: Shade? = null
    private fun shadeSet(on: Boolean) {
        if (on == (shade != null)) return
        if (on) {
            // Guardado antes de empezar: al arrancar revisa el acceso a los avisos, y eso vuelve a pasar por aquí.
            val s = Shade(this); shade = s; s.start()
            // La franja del panel queda debajo de la cápsula: donde se cruzan, el toque es de la cápsula.
            if (island != null) { islandSet(false); islandSet(true) }
        } else { shade?.stop(); shade = null }
    }
    /** Los botones de volumen con la barra de cristal, si están encendidos. */
    private var volume: VolumeKeys? = null
    private fun volumeSet(on: Boolean) {
        if (on == (volume != null)) return
        if (on) volume = VolumeKeys(this) { shade }.also { it.start() } else { volume?.stop(); volume = null }
    }
    /** El botón para girar con el giro bloqueado, si está encendido. */
    private var turner: TurnButton? = null
    private fun turnSet(on: Boolean) {
        if (on == (turner != null)) return
        if (on) turner = TurnButton(this).also { it.start() } else { turner?.stop(); turner = null }
    }
    override fun onKeyEvent(e: android.view.KeyEvent): Boolean = volume?.key(e) ?: false
    private fun islandSet(on: Boolean) {
        if (on && island == null) island = MusicIsland(this).also { it.start() }
        else if (!on) { island?.stop(); island = null }
    }

    override fun onUnbind(intent: Intent?): Boolean {
        Banners.sync(this, leaving = true)
        // Lo apagó la persona (o él mismo, al dejar de hacer falta): no hay que avisar de nada.
        if (!closing) getSharedPreferences(HomeSettings.FILE, Context.MODE_PRIVATE).edit().putBoolean(EXPECTED, false).apply()
        abort(); dropIdle.run(); hide(); lockEdge(null); islandSet(false); volumeSet(false); turnSet(false); shadeSet(false); forgetOld(true)
        if (instance === this) instance = null
        HomeActivity.current?.serviceChanged()
        main.removeCallbacks(hungUp); main.removeCallbacks(refit); try { audio.removeOnModeChangedListener(calls) } catch (_: Throwable) { }
        try { unregisterReceiver(screen); unregisterReceiver(unlocked) } catch (_: Throwable) { }
        contentResolver.unregisterContentObserver(navigation)
        return super.onUnbind(intent)
    }

    override fun onInterrupt() {}

    override fun onConfigurationChanged(c: Configuration) {
        super.onConfigurationChanged(c)
        Banners.hide()
        island?.update(); turner?.turned()
        if (c.orientation == Configuration.ORIENTATION_LANDSCAPE) { abort(); hide() }
        else if (strip == null) show(false)
    }

    override fun onAccessibilityEvent(e: AccessibilityEvent) {
        if (e.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return
        shade?.event(e)
        if (camBar != null && !getSystemService(KeyguardManager::class.java).isKeyguardLocked) camGone()
        val pkg = e.packageName?.toString() ?: return
        val cls = e.className?.toString() ?: return
        // El teclado también avisa al salir. Solo se mira que es él: ni qué app escribe ni qué.
        if (cls.startsWith("android.inputmethodservice.")) { typing = true; return }
        // Avisos flotantes, globos y vistas sueltas no cambian de pantalla: solo cuenta una actividad.
        if (cls.startsWith("android.") || cls.startsWith("androidx.") || !isActivity(pkg, cls)) return
        // Abierta sin pasar por su icono (las recientes, un aviso): el servicio se aparta igual, en cuanto se ve.
        if (pkg != packageName && HomeActivity.current?.inFront != true && Pause.wants(this, pkg)) { Pause.rest(this); return }
        // Solo está pasando por detrás de la app que lleva el dedo: cuenta cuando se suelte hacia él.
        if (pkg == packageName && cls == HomeActivity::class.java.name && (NativeOpen.holding || handing)) { heldSeen = true; return }
        island?.front = pkg; volume?.moved(pkg); turner?.moved(ComponentName(pkg, cls))
        overLock = if (pkg == packageName) null else ComponentName(pkg, cls); overAt = SystemClock.uptimeMillis(); seen = overLock
        overLock?.let { if (!showsLocked(it) && !getSystemService(android.os.PowerManager::class.java).isInteractive && getSystemService(KeyguardManager::class.java).isKeyguardLocked) LockActivity.buried(this) }
        if (pkg != packageName) sheetArrived()
        if (cls != HomeActivity::class.java.name) { landedAt = SystemClock.uptimeMillis(); if (solid) leaveSolid() }
        if (camLaunch && pkg != packageName) { camLaunch = false; val c = camCover; c?.postDelayed({ if (camCover === c && !camLaunch) uncover() }, 90L) }
        if (pkg == EMUI_LAUNCHER) {
            Relay.away()
            // Pedidas por un gesto que ya se cerró: cuentan como abiertas de la forma normal.
            if (early && stage == null) { early = false; behind = false; dropped = false; homeward = false; regret = false }
            if (cls.endsWith("RecentsActivity") && homeLeaving) homeArrived()
            else if (cls.endsWith("RecentsActivity") && early) earlyShown()
            else if (cls.endsWith("RecentsActivity")) { show(true); recentsShown(); recentsMade = true }
            else if (Safety.isHome(this)) hide()
            else { stepDown(); fit(); HomeActivity.current?.leaveIfReplaced() }
            return
        }
        if (pkg == packageName && cls == HomeActivity::class.java.name) { Relay.away(); stayed = null; settleTrail(); if (stage == null && HomeActivity.current?.inFront == true) show(false); return }
        if (front != pkg) { frontAt = SystemClock.uptimeMillis(); stayed = null }
        front = pkg; typing = false; Relay.screen(pkg, cls)
        // La cámara sobre el bloqueo y el propio reloj no son apps de las que se vuelva al escritorio.
        if (cls != LockActivity::class.java.name && !getSystemService(KeyguardManager::class.java).isKeyguardLocked) frontSeen = SystemClock.uptimeMillis()
        visit(pkg, cls); slideArrived(pkg)
        if (!getSystemService(KeyguardManager::class.java).isKeyguardLocked) Unread.opened(pkg)
        HomeActivity.current?.appInFront(pkg)
        if (HomeActivity.current?.inFront != true) show(false)
    }

    /** Su pantalla declara que sale sobre el bloqueo. Ante la duda, sí. */
    private fun showsLocked(c: ComponentName) = try { packageManager.getActivityInfo(c, 0).flags and SHOW_WHEN_LOCKED != 0 } catch (_: Throwable) { true }

    private val known = HashMap<String, Boolean>()
    private fun isActivity(pkg: String, cls: String) = known.getOrPut("$pkg/$cls") {
        try { packageManager.getActivityInfo(ComponentName(pkg, cls), 0); true } catch (_: Throwable) { false }
    }

    /** El launcher predeterminado es otro: el gesto vuelve a ser el suyo. */
    private fun stepDown() { abort(); dropIdle.run(); hide() }

    // ---------------- Franja ----------------

    @SuppressLint("ClickableViewAccessibility")
    private fun show(recents: Boolean) {
        if (!gestureOn(this)) { if (strip != null && stage == null) stepDown(); return }
        if (!Safety.isHome(this)) { stepDown(); return }
        // Con botones no hay gesto que seguir, y la franja taparía los botones.
        if (buttons(this)) { hide(); if (recents) shownAt = SystemClock.uptimeMillis(); return }
        if (strip != null) { if (recents == overRecents) return; hide() }
        if (resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE) return
        if (getSystemService(KeyguardManager::class.java).isKeyguardLocked) return
        overRecents = recents
        val v = View(this)
        v.setOnTouchListener { _, e ->
            // Sobre una app y sobre el escritorio es la misma franja. Se mira al bajar el dedo: esperando al aviso del sistema,
            // recién abierta una app el gesto se perdía.
            if (e.actionMasked == MotionEvent.ACTION_DOWN) homeTouch = HomeActivity.current?.let { it.inFront && !it.goingAway } == true
            if (recents) touchRecents(e) else if (homeTouch) touchHome(v, e) else touchApp(v, e)
            true
        }
        val p = params(((if (recents) RECENTS_DP else APP_DP) * resources.displayMetrics.density).toInt(), 0)
        if (cornerAssist()) p.width = resources.displayMetrics.run { widthPixels - 2 * (CORNER_DP * density).toInt() }
        p.gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
        p.title = "Hwalux barra"
        try { wm.addView(v, p); strip = v; shownAt = if (recents) SystemClock.uptimeMillis() else 0L } catch (_: Throwable) { }
    }

    /**
     * 120 Hz mientras una ventana crece o vuelve. Los pedía el escritorio, pero en cuanto la app pasa delante Android deja de hacerle caso:
     * al abrir Galería bajaba a 90 a medio crecer, la ventana se paraba tres cuadros y saltaba. La franja está siempre encima.
     */
    private fun quicken(on: Boolean) {
        main.removeCallbacks(calmStrip)
        if (on) stripRate(120f) else main.postDelayed(calmStrip, QUICK_MS)
    }
    private val calmStrip = Runnable { stripRate(0f) }
    private fun stripRate(hz: Float) {
        val v = strip ?: return; val p = v.layoutParams as? WindowManager.LayoutParams ?: return
        if (p.preferredRefreshRate == hz) return
        p.preferredRefreshRate = hz
        try { wm.updateViewLayout(v, p) } catch (_: Throwable) { }
    }

    /** EMUI abre el asistente al deslizar desde las esquinas de abajo: esos dos cuadros son suyos. Sin asistente, la franja llega a los bordes. */
    private fun cornerAssist() = try { !Settings.Secure.getString(contentResolver, "assistant").isNullOrEmpty() } catch (_: Throwable) { true }

    private fun params(height: Int, flags: Int) = WindowManager.LayoutParams(
        MATCH_PARENT, height, WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or flags,
        PixelFormat.TRANSLUCENT,
    ).apply {
        fitInsetsTypes = 0
        layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
    }

    private fun hide() {
        shownAt = 0L
        val v = strip ?: return
        strip = null
        try { wm.removeViewImmediate(v) } catch (_: Throwable) { }
    }

    /** Sobre el reloj del bloqueo: el borde de abajo, que si no se queda Huawei para ir a Inicio. */
    private var lockBar: View? = null
    @SuppressLint("ClickableViewAccessibility")
    // ---------------- La cámara abierta desde el reloj del bloqueo ----------------

    /** Cómo se veía el reloj al abrir la cámara. */
    private var camShot: Bitmap? = null
    /** Franja de abajo sobre la cámara: el gesto de inicio vuelve al reloj sin enseñar el bloqueo del teléfono. */
    private var camBar: View? = null
    private var camCover: View? = null
    private var camFrom = 0f

    private fun camOpened(shot: Bitmap?) {
        camGone()
        if (shot == null || buttons(this)) return
        camShot = shot
        val dp = resources.displayMetrics.density
        val v = View(this)
        v.setOnTouchListener { _, e ->
            if (!getSystemService(KeyguardManager::class.java).isKeyguardLocked) { camGone(); return@setOnTouchListener false }
            val up = camFrom - e.rawY
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> camFrom = e.rawY
                MotionEvent.ACTION_MOVE -> if (up > 24f * dp) camCover()
                // El sistema no se quedó el gesto: se vuelve al reloj desde aquí. Si se quedó (cancelación), vuelve él al inicio y de ahí al reloj.
                MotionEvent.ACTION_UP -> if (camCover != null) { if (up > 60f * dp) { if (!LockActivity.backFromCamera(this)) uncover() } else uncover() }
            }
            true
        }
        val p = params((APP_DP * dp).toInt(), 0)
        p.gravity = Gravity.BOTTOM
        p.title = "Hwalux cámara"
        try { wm.addView(v, p); camBar = v } catch (_: Throwable) { }
        // A la ida, el mismo reloj tapa el hueco hasta que la cámara está delante: si no, asoma un instante el bloqueo del teléfono.
        val c = object : View(this) { override fun onDraw(c: Canvas) { c.drawBitmap(shot, 0f, 0f, null) } }
        val cp = params(MATCH_PARENT, WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE)
        cp.title = "Hwalux reloj"
        try { wm.addView(c, cp); camCover = c; camLaunch = true } catch (_: Throwable) { return }
        c.postDelayed({ if (camCover === c && camLaunch) { camLaunch = false; uncover() } }, 1500L)
    }
    /** La cobertura de la ida sigue puesta: se quita en cuanto la cámara está delante. */
    private var camLaunch = false

    private fun camCover() {
        if (camCover != null) return
        val shot = camShot ?: return
        val v = object : View(this) { override fun onDraw(c: Canvas) { c.drawBitmap(shot, 0f, 0f, null) } }
        v.alpha = 0f
        val p = params(MATCH_PARENT, WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE)
        p.title = "Hwalux reloj"
        try { wm.addView(v, p); camCover = v } catch (_: Throwable) { return }
        v.animate().alpha(1f).setDuration(110L).start()
        // Por si no llega a volver: nunca se queda tapando.
        v.postDelayed({ if (camCover === v) uncover() }, 2500L)
    }

    // ---------------- Abrir desde un aviso ----------------

    private var frontSeen = 0L
    private var sheet: View? = null
    private var sheetSent = false
    private val sheetOff = Runnable { dropSheet() }

    /**
     * Al abrir lo que trae un aviso, el sistema anima cada paso a su manera: el reloj que se va, la app que entra y, en muchas, una o
     * dos pantallas de paso. Una lámina del color de la app, con su icono, lo tapa hasta que hay una quieta delante.
     */
    private fun raiseSheet(color: Int, icon: android.graphics.drawable.Drawable?, send: () -> Unit): Boolean {
        dropSheet()
        val dp = resources.displayMetrics.density
        val v = android.widget.FrameLayout(this).apply { setBackgroundColor(color); alpha = 0f }
        if (icon != null) v.addView(android.widget.ImageView(this).apply { setImageDrawable(icon.constantState?.newDrawable(resources)?.mutate() ?: icon) },
            android.widget.FrameLayout.LayoutParams((72 * dp).toInt(), (72 * dp).toInt(), Gravity.CENTER))
        val p = params(MATCH_PARENT, WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE)
        p.title = "Hwalux aviso"
        try { wm.addView(v, p) } catch (_: Throwable) { return false }
        sheet = v; sheetSent = false
        v.animate().alpha(1f).setDuration(SHEET_IN_MS).withEndAction {
            // Un cuadro más, ya entera en la pantalla.
            v.postOnAnimation { sheetSent = true; send(); v.postDelayed(sheetOff, SHEET_MAX_MS) }
        }.start()
        return true
    }
    /** Cada pantalla nueva vuelve a empezar la cuenta: las de paso duran unas centésimas. */
    private fun sheetArrived() { val v = sheet ?: return; if (sheetSent) { v.removeCallbacks(sheetOff); v.postDelayed(sheetOff, SHEET_REST_MS + slideMs(this)) } }
    private fun dropSheet() {
        val v = sheet ?: return
        sheet = null; v.removeCallbacks(sheetOff)
        v.animate().cancel()
        v.animate().alpha(0f).setDuration(SHEET_OUT_MS).withEndAction { try { wm.removeViewImmediate(v) } catch (_: Throwable) { } }.start()
    }

    private fun uncover() {
        val v = camCover ?: return
        camCover = null
        v.animate().cancel()
        v.animate().alpha(0f).setDuration(170L).withEndAction { try { wm.removeViewImmediate(v) } catch (_: Throwable) { } }.start()
    }

    private fun camGone() {
        camLaunch = false
        camBar?.let { camBar = null; try { wm.removeViewImmediate(it) } catch (_: Throwable) { } }
        uncover(); camShot = null
    }

    private fun lockEdge(to: View?) {
        lockBar?.let { lockBar = null; try { wm.removeViewImmediate(it) } catch (_: Throwable) { } }
        if (to == null || buttons(this)) return
        val v = View(this)
        v.setOnTouchListener { _, e -> val m = MotionEvent.obtain(e); m.setLocation(e.rawX, e.rawY); to.dispatchTouchEvent(m); m.recycle(); true }
        val p = params((APP_DP * resources.displayMetrics.density).toInt(), 0)
        p.gravity = Gravity.BOTTOM
        p.title = "Hwalux bloqueo"
        try { wm.addView(v, p); lockBar = v } catch (_: Throwable) { }
    }

    private var downX = 0f
    private var downY = 0f
    private val slop by lazy { ViewConfiguration.get(this).scaledTouchSlop.toFloat() }

    /** En la vista de recientes solo hay que ir al inicio. */
    private var doneRecents = false
    private fun touchRecents(e: MotionEvent) {
        val up = downY - e.rawY; val side = abs(e.rawX - downX)
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> { downX = e.rawX; downY = e.rawY; doneRecents = false }
            MotionEvent.ACTION_MOVE, MotionEvent.ACTION_UP -> if (!doneRecents && up > slop && up > side) { doneRecents = true; goHome() }
            // El sistema se queda el gesto en cuanto lo reconoce: hasta ahí, cuenta si no iba de lado.
            MotionEvent.ACTION_CANCEL -> if (!doneRecents && side <= slop + up.coerceAtLeast(0f)) { doneRecents = true; goHome() }
        }
    }

    // ---------------- Deslizar de lado: cambiar de app ----------------

    /**
     * Las apps por las que se ha pasado, de la más reciente a la más antigua. Solo sus nombres de paquete y en memoria. [at]: en cuál
     * se está: con varios cambios seguidos se va retrocediendo, y al quedarse en una pasa a ser la primera.
     */
    private val trail = ArrayList<String>()
    private var at = 0
    private var movedAt = 0L
    /** Por dónde se abre cada app. El teléfono y los contactos de Huawei, por ejemplo, son la misma app con dos entradas. */
    private val doors = HashMap<String, ComponentName>()
    private val entries = HashMap<String, List<ComponentName>>()

    private fun visit(pkg: String, cls: String) {
        if (pkg == packageName) return
        lasts[pkg]?.asLeft = false
        val all = entries.getOrPut(pkg) {
            try { packageManager.queryIntentActivities(launcher().setPackage(pkg), 0).map { ComponentName(pkg, it.activityInfo.name) } } catch (_: Throwable) { emptyList() }
        }
        if (all.isEmpty()) return
        all.firstOrNull { it.className == cls }?.let { doors[pkg] = it } ?: doors.getOrPut(pkg) { all[0] }
        if (trail.getOrNull(at) == pkg) return
        trail.remove(pkg); trail.add(0, pkg); at = 0
        if (trail.size > 12) trail.removeAt(trail.size - 1)
    }

    /**
     * Cómo estaban las últimas apps al salir de ellas: al cambiar de app se ve la de verdad, y no su icono. Solo en memoria, a dos
     * tercios de su tamaño, unas pocas y un rato.
     */
    private class Last(val image: Bitmap, val at: Long, val dark: Boolean) {
        /** Así se dejó la app al volver al inicio con el gesto, y desde entonces no se ha vuelto a ella. */
        var asLeft = false
        /** El icono del que salió, si no es suyo: Gemini enseña una pantalla de la app de Google. */
        var by: ComponentName? = null
    }
    private val lasts = LinkedHashMap<String, Last>()
    /** Ha salido el teclado desde que se ve esta pantalla. */
    private var typing = false
    private val forget = Runnable { forgetOld() }
    private fun forgetOld(all: Boolean = false) {
        val now = SystemClock.elapsedRealtime()
        lasts.values.removeAll { all || now - it.at >= LAST_MS }
        main.removeCallbacks(forget); if (lasts.isNotEmpty()) main.postDelayed(forget, LAST_MS)
    }
    private fun lastOf(pkg: String?) = lasts[pkg]?.takeIf { SystemClock.elapsedRealtime() - it.at < LAST_MS }?.image

    /**
     * Cómo se dejó la app que se va a abrir, para que crezca ella. Solo si se salió con el gesto hace poco y no se ha pasado por las
     * recientes, donde pudo cerrarse: si no, se vería una pantalla y al llegar otra.
     */
    private fun leftAs(door: ComponentName): Bitmap? {
        // La pantalla puede ser de otra app: buscándola solo por el nombre de la del icono, Gemini no la encontraba nunca. Y al revés: lo que
        // se dejó abierto con el icono de Gemini no es lo que enseñará el de Google.
        val l = lasts.values.lastOrNull { it.by == door } ?: lasts[door.packageName]?.takeIf { it.by == null } ?: return null
        val b = l.image; val m = resources.displayMetrics
        if (!l.asLeft || l.dark != Prefs.isDark(this) || SystemClock.elapsedRealtime() - l.at > GROW_MS) return null
        if (l.by == null && doors[door.packageName].let { it != null && it != door }) return null
        return b.takeIf { !it.isRecycled && it.width < it.height && m.widthPixels < m.heightPixels }
    }
    private val GROW_MS = 10 * 60_000L

    private fun keepLast(pkg: String?, b: Bitmap) {
        // A medio abrirse aún no es ella.
        if (pkg == null || pkg !in trail || SystemClock.uptimeMillis() - frontAt < 450L) return
        val one = Last(b, SystemClock.elapsedRealtime(), Prefs.isDark(this))
        lasts.remove(pkg); lasts[pkg] = one
        while (lasts.size > LASTS) lasts.remove(lasts.keys.first())
        main.removeCallbacks(forget); main.postDelayed(forget, LAST_MS)
        // Encogerla, cuando ya no se mueva nada y fuera del hilo principal.
        main.postDelayed({
            if (lasts[pkg] === one) Thread {
                android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND)
                val small = try { shrink(b) } catch (_: Throwable) { null }
                main.post { if (lasts[pkg] === one) { if (small == null) lasts.remove(pkg) else lasts[pkg] = Last(small, one.at, one.dark).also { it.asLeft = one.asLeft; it.by = one.by } } }
            }.start()
        }, 1200L)
    }

    /** null si la app no se deja fotografiar (sale en negro): entonces, su icono. */
    private fun shrink(b: Bitmap): Bitmap? {
        val soft = b.copy(Bitmap.Config.ARGB_8888, false) ?: return null
        val black = (0 until 12).all { j -> (0 until 8).all { i -> soft.getPixel(soft.width * (2 * i + 1) / 16, (soft.height * (0.1f + 0.8f * j / 11f)).toInt()) and 0xFFFFFF == 0 } }
        if (black) { soft.recycle(); return null }
        val s = Bitmap.createScaledBitmap(soft, soft.width * 2 / 3, soft.height * 2 / 3, true); soft.recycle()
        return s.copy(Bitmap.Config.HARDWARE, false)?.also { s.recycle() } ?: s
    }

    override fun onTrimMemory(level: Int) { super.onTrimMemory(level); if (level == TRIM_MEMORY_RUNNING_CRITICAL || level >= TRIM_MEMORY_MODERATE) forgetOld(true) }

    private fun launcher() = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)

    private fun settleTrail() { if (at in 1 until trail.size) trail.add(0, trail.removeAt(at)); at = 0 }

    /** A quién se va: [back], a la de antes; si no, a la siguiente, que solo hay si ya se retrocedió. -1: a nadie. */
    private fun peer(back: Boolean): Int {
        val here = trail.getOrNull(at) == front
        if (!back) return if (here) at - 1 else -1
        // Las que el sistema cerró del todo (al limpiar las recientes) ya no cuentan.
        for (i in (if (here) at + 1 else 0) until trail.size) if (alive(trail[i])) return i
        return -1
    }
    private fun alive(pkg: String) = try { packageManager.getApplicationInfo(pkg, 0).flags and android.content.pm.ApplicationInfo.FLAG_STOPPED == 0 } catch (_: Throwable) { false }

    private var sliding = false
    private var older = -1
    private var newer = -1
    /** Se soltó antes de tener la imagen: el impulso del dedo. */
    private var slideWait: Float? = null
    /** La app que se espera, y si ya llegó y si la animación terminó. */
    private var slideTo: String? = null
    private var slideHere = false
    private var slideDone = false
    private val slideSpring = Spring { x -> stage?.swipe?.let { it.x = x; stage?.invalidate() } }

    private fun startSlide() {
        sliding = true
        // Lo que costó reconocerlo no cuenta: arranca sin salto.
        downX = lastX; downY = lastY
        older = peer(true); newer = peer(false)
        val s = stage ?: return
        caught?.let { if (!shotReady) { shot = it; shotReady = true }; caught = null; uncover(s); s.source = null }
        val home = HomeActivity.current
        fun icon(i: Int) = trail.getOrNull(i)?.let { home?.iconOf(it, doors[it]) }
        s.swipe = Swipe(resources.displayMetrics.density, Prefs.isDark(this), icon(older), icon(newer), lastOf(trail.getOrNull(older)), lastOf(trail.getOrNull(newer)))
        if (shotReady) slideShot()
    }

    private fun slideShot() {
        val s = stage ?: return; val w = s.swipe ?: return
        shot?.let { w.put(it); s.invalidate() }
        shot = null
        slideWait?.let { slideWait = null; endSlide(it) }
    }

    /** Hacia donde no hay ninguna app, cede poco. */
    private fun slideX(): Float { val x = lastX - downX; return if ((if (x > 0f) older else newer) >= 0) x else x * 0.16f }

    private fun slide() { val s = stage ?: return; s.swipe?.x = slideX(); s.invalidate() }

    /** El sistema se quedó el gesto a medias: con la opción de Huawei de cambiar de app encendida y otro launcher, no hace nada con él. */
    private var slideCut = false

    private fun dropSlide(vx: Float, cut: Boolean) {
        slideCut = cut
        if (stage?.swipe != null && !shotReady) { slideWait = vx; later(SHOT_WAIT_MS) { slideWait?.let { slideWait = null; endSlide(it) } } }
        else endSlide(vx)
    }

    private fun endSlide(vx: Float) {
        val m = resources.displayMetrics
        val x = lastX - downX; val dir = if (x >= 0f) 1f else -1f
        val to = if (x >= 0f) older else newer; val fast = FLING_DP * m.density
        val go = to in trail.indices && (vx * dir > fast || abs(x) > m.widthPixels * 0.22f && vx * dir > -fast || slideCut && vx * dir >= 0f)
        // Sin nombres de apps: solo para saber por qué un gesto no cambió.
        android.util.Log.i("Hwalux", "lado x=${x.toInt()} v=${vx.toInt()} cortado=$slideCut hay=${to in trail.indices} cambia=$go imagen=$shotReady")
        val s = stage; val w = s?.swipe?.takeIf { it.ready }
        sliding = false
        if (!go) {
            if (w == null) { gesture++; closeStage() }
            else { val me = gesture; slideSpring.start(w.x, 0f, vx, 0.32f, 1f, m.density) { if (me == gesture) abort() } }
            return
        }
        val pkg = trail[to]
        try {
            // Sin la animación del sistema cuando la lleva Hwalux; la app de verdad se abre debajo.
            val quiet = if (w != null) android.app.ActivityOptions.makeCustomAnimation(this, 0, 0).toBundle() else null
            SideDoor.start(this, launcher().setComponent(doors[pkg]).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED or if (w != null) Intent.FLAG_ACTIVITY_NO_ANIMATION else 0), quiet)
            at = to; movedAt = SystemClock.uptimeMillis()
        } catch (_: Throwable) { trail.remove(pkg); settleTrail(); abort(); return }
        if (w == null) { gesture++; closeStage(); return }
        slideTo = pkg; slideHere = false; slideDone = false
        val me = gesture
        slideSpring.start(w.x, dir * (s.width + w.gap), vx, 0.30f, 1f, 2f * m.density) { if (me == gesture) { slideDone = true; slideLeave() } }
        // Por si la app tarda mucho o no avisa: nunca se queda tapando.
        later(1400L) { slideHere = true; slideDone = true; slideLeave() }
    }

    private fun slideArrived(pkg: String) { if (slideTo == pkg) later(50L) { slideHere = true; slideLeave() } }

    /** La app ya está debajo y la tarjeta en su sitio: se funde con ella. */
    private fun slideLeave() {
        if (!slideHere || !slideDone || slideTo == null) return
        slideTo = null
        val s = stage ?: return; val me = gesture
        fade?.cancel()
        fade = Timeline { t, end -> if (me == gesture) { s.alpha = 1f - (t / 0.13f).coerceIn(0f, 1f); if (end) abort() } }.also { it.start(0.14f, 1f) }
    }

    /** La app que se va y la que llega, de lado, pegadas al dedo. La que llega, como se dejó; si no hay imagen suya, una tarjeta con su icono. */
    private class Swipe(private val d: Float, dark: Boolean, private val older: Bitmap?, private val newer: Bitmap?, olderPic: Bitmap?, newerPic: Bitmap?) {
        val gap = 14f * d
        /** Cuánto va de lado, en px; hacia la derecha se descubre la de antes. */
        var x = 0f
        private var bornAt = 0L
        private var image: android.graphics.BitmapShader? = null
        val ready get() = image != null
        private val pic = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
        private val sheet = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { color = if (dark) 0xFF151823.toInt() else 0xFFEFF2F9.toInt() }
        private val small = android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG)
        private val box = android.graphics.RectF()
        private class Picture(val b: Bitmap) {
            val shader = android.graphics.BitmapShader(b, android.graphics.Shader.TileMode.CLAMP, android.graphics.Shader.TileMode.CLAMP).apply { filterMode = android.graphics.BitmapShader.FILTER_MODE_LINEAR }
            val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).also { it.shader = shader }
            private val m = android.graphics.Matrix()
            fun fit(w: Float, h: Float): android.graphics.Paint { m.setScale(w / b.width, h / b.height); shader.setLocalMatrix(m); return paint }
        }
        private val olderIs = olderPic?.let { Picture(it) }
        private val newerIs = newerPic?.let { Picture(it) }
        fun put(b: Bitmap) {
            image = android.graphics.BitmapShader(b, android.graphics.Shader.TileMode.CLAMP, android.graphics.Shader.TileMode.CLAMP).also { pic.shader = it }
            bornAt = SystemClock.uptimeMillis()
        }
        /** Devuelve si aún está alcanzando al dedo: la imagen llega unas centésimas después de empezar. */
        fun draw(c: Canvas, w: Float, h: Float): Boolean {
            if (image == null) return false
            val t = ((SystemClock.uptimeMillis() - bornAt) / 90f).coerceIn(0f, 1f)
            val at = x * t * (2f - t)
            c.drawColor(0xFF07080D.toInt())
            val r = 40f * d * (abs(at) / (20f * d)).coerceAtMost(1f)
            fun card(left: Float, p: android.graphics.Paint, icon: Bitmap?) {
                if (left >= w || left <= -w) return
                c.save(); c.translate(left, 0f)
                c.drawRoundRect(0f, 0f, w, h, r, r, p)
                if (icon != null) { val half = 42f * d; box.set(w / 2f - half, h / 2f - half, w / 2f + half, h / 2f + half); c.drawBitmap(icon, null, box, small) }
                c.restore()
            }
            card(at, pic, null)
            val next = if (at > 0f) older else newer
            val seen = if (at > 0f) olderIs else newerIs
            if (at != 0f && (seen != null || next != null)) card(at - (if (at > 0f) 1f else -1f) * (w + gap), seen?.fit(w, h) ?: sheet, if (seen != null) null else next)
            return t < 1f
        }
    }

    // ---------------- Dedo sobre una app ----------------

    private var tracker: VelocityTracker? = null
    /** Ya es el gesto, y no un toque o un roce de lado. */
    private var going = false
    private var refused = false
    /** El escenario ya lleva la ventana. */
    private var leading = false
    private var shot: Bitmap? = null
    private var shotReady = false
    private var lastX = 0f
    private var lastY = 0f
    private var restX = 0f
    private var restY = 0f
    private var resting = false
    /** Se soltó hacia el inicio antes de tener la imagen de la app: el impulso del dedo, para salir en cuanto llegue. */
    private var waiting: FloatArray? = null
    /** Se soltó hacia las recientes antes de tener la imagen de la app. */
    private var waitingCard = false
    private var cardAt = 0L
    /** Cambia con cada gesto: lo que quedó pendiente de uno anterior ya no vale. */
    private var gesture = 0

    /** Ya se notó en el dedo que serán las recientes. */
    private var felt = false
    /** Desde cuándo va despacio; 0, si no. */
    private var slowAt = 0L
    private var lastV = 0f; private var movAt = 0L

    /**
     * El dedo frena: las recientes se piden ya, sin esperar a que se pare, para que aparezcan mientras aún lleva la ventana. Pero frenar
     * un instante al levantar el dedo es ir al inicio: solo cuenta si sigue despacio un momento ([rest]).
     */
    private fun watchSpeed() {
        val t = tracker ?: return
        if (downY - lastY < resources.displayMetrics.heightPixels * SLOW_FROM) return
        t.computeCurrentVelocity(1000)
        val v = hypot(t.xVelocity, t.yVelocity) / resources.displayMetrics.density; val now = SystemClock.uptimeMillis()
        lastV = v
        when {
            v > SLOW_DP * 2f -> slowAt = 0L
            v > SLOW_DP -> Unit
            slowAt == 0L -> { slowAt = now; if (homeTouch) calm() }
            !resting && now - slowAt >= SLOW_MS -> calm()
            // Un solo dato lento no basta: con un gesto rápido hacia el inicio se abrían las recientes por detrás.
            !homeTouch && now - slowAt >= SLOW_SURE_MS -> askEarly()
        }
    }

    /**
     * El dedo no se mueve desde hace un momento. Si este hilo se atascó, puede tener movimientos en la cola sin leer: se les da un cuadro
     * antes de creerlo.
     */
    private val rest = Runnable {
        val me = gesture; val x = restX; val y = restY
        strip?.postDelayed({ if (me == gesture && going && tracker != null && restX == x && restY == y) calm() }, 20L)
    }

    private fun calm() {
        // Detenido a medio camino: se verán las recientes. Se nota en el dedo antes de soltar.
        if (going && downY - lastY > resources.displayMetrics.heightPixels * REST_MIN) {
            // Una sola vez por gesto: desde aquí, al soltar serán las recientes.
            if (!felt) { felt = true; strip?.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK) }
            resting = true
            if (homeTouch) askHome() else askEarly()
        }
    }

    // ---------------- Recientes por adelantado ----------------

    /**
     * En cuanto el dedo se para se piden las recientes, sin esperar a que suelte: se abren debajo del escenario, que las tapa con
     * el escritorio. Al soltar ya están ahí: el escritorio se desvanece mientras la ventana va a su tarjeta. Antes se pedían al
     * soltar y se tardaba 0,57 s en llegar (medido).
     */
    private var early = false
    /** Ya están delante, debajo del escenario. */
    private var behind = false
    /** Se soltó, o se fue al inicio, antes de que llegaran. */
    private var dropped = false
    private var homeward = false
    /** El dedo se arrepintió antes de que llegaran: en cuanto lleguen, se vuelve a la app. */
    private var regret = false
    private var earlyCentered = false
    /** La app a la que se volvió arrepintiéndose, con las recientes ya pedidas: la próxima vez EMUI la deja en el centro, no a la derecha. */
    private var stayed: String? = null
    private fun centered() = !recentsMade || stayed != null && stayed == front
    private var revealAt = 0L

    private fun askEarly() {
        if (early || handing || !leading || HomeActivity.current == null) return
        // Las recientes se abren desde la app: primero se devuelve.
        if (NativeOpen.holding) { handBack { askEarly() }; return }
        early = true; behind = false; dropped = false; homeward = false; regret = false
        android.util.Log.i("Hwalux", "recientes por adelantado: quieto=$resting lento=${if (slowAt == 0L) -1 else SystemClock.uptimeMillis() - slowAt} v=$lastV sube=${(downY - lastY).toInt()} dedo=${tracker != null} desdeMov=${SystemClock.uptimeMillis() - movAt}")
        earlyCentered = centered()
        if (askReal()) return
        // Una sola vez por gesto: pedirlas otra vez las cierra.
        performGlobalAction(GLOBAL_ACTION_RECENTS)
    }

    // ---------------- Las recientes de EMUI con la ventana real (experimental) ----------------

    /** Las lleva el ayudante de Shizuku ([NativeOpen.peek]): ya se le pidieron, o ya las tiene. */
    private var real = false
    /** Ya las tiene: el escenario se aparta y lo que se ve es lo de verdad. */
    private var realHeld = false
    private val shape = android.graphics.RectF()
    private var veil: Timeline? = null
    /** El dedo está arriba, donde soltar deja la app en ventana flotante. */
    private var inZone = false
    private fun watchZone() {
        val s = stage ?: return; val h = resources.displayMetrics.heightPixels
        val can = realHeld && NativeOpen.floats
        val zone = can && lastY < h * (if (inZone) FLOAT_AT + 0.03f else FLOAT_AT)
        if (zone != inZone) { inZone = zone; if (zone) strip?.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK) }
        s.hintOn = zone; s.hint = if (can) ((FLOAT_AT + 0.2f - lastY / h) / 0.14f).coerceIn(0f, 1f) else 0f
    }

    /** Se suelta ahí: detrás vuelve el escritorio, la ventana va a su sitio y, con él delante, EMUI la abre flotando encima. */
    private fun toFloat(home: HomeActivity) {
        homeward = true; stayed = null; inZone = false
        leaveReal(); unreveal(); home.floatApp(); goHomeSurely()
        val since = SystemClock.uptimeMillis()
        main.postDelayed(object : Runnable {
            private var asked = 0L
            override fun run() {
                if (!home.floating) return
                val now = SystemClock.uptimeMillis()
                when {
                    asked == 0L && home.inFront && stage == null && now - since > FLOAT_FLY_MS -> { asked = now; NativeOpen.float(); main.postDelayed(this, FLOAT_IN_MS) }
                    asked != 0L -> home.endFloat()
                    now - since > FLOAT_MAX_MS -> { home.endFloat(); abort() }
                    else -> main.postDelayed(this, 30L)
                }
            }
        }, FLOAT_FLY_MS)
    }

    /** El sistema acabó la entrada con el dedo aún puesto: las recientes están ya debajo y la ventana sigue, dibujada, encima. */
    private fun lostReal() {
        real = false; realHeld = false; inZone = false
        if (dropped) { abort(); return }
        behind = true; HomeActivity.current?.setApart(true); stage?.rest = 0f; blendStage(1f, 0.05f)
    }

    private fun askReal(): Boolean {
        val home = HomeActivity.current ?: return false; val pkg = front ?: return false
        val me = gesture
        real = home.peekRecents(pkg, { yes -> if (me == gesture && real) realTaken(yes) }, { if (me == gesture && real) { real = false; realHeld = false; abort() } }, { if (me == gesture && real) lostReal() })
        realHeld = false
        if (real) carryReal()
        return real
    }

    private fun carryReal() { val home = HomeActivity.current ?: return; if (home.windowShape(shape)) NativeOpen.carry(shape, home.windowRadius) }

    private fun realTaken(yes: Boolean) {
        if (!yes) {
            // No pudo ser: las recientes, como siempre, y si ya se soltó, la ventana de Hwalux va a su tarjeta.
            real = false; realHeld = false
            if (homeward || regret) return
            performGlobalAction(GLOBAL_ACTION_RECENTS)
            if (dropped) { dropped = false; dropEarly() }
            return
        }
        realHeld = true
        if (homeward || regret) { leaveReal(); return }
        carryReal(); blendStage(0f, 0.12f)
        if (dropped) NativeOpen.land()
    }

    /** El escenario, con la misma ventana en el mismo sitio, deja ver la de verdad o la vuelve a tapar. */
    private fun blendStage(to: Float, time: Float) {
        val s = stage ?: return; val me = gesture; val from = s.alpha
        s.blank = false
        veil?.cancel()
        // Apartado del todo no: sigue ahí, sin nada, para que la pantalla no baje de ritmo con la ventana en el dedo.
        veil = Timeline { t, end -> if (me == gesture) s.alpha = if (end) { if (to <= 0f) s.blank = true; 1f } else from + (to - from) * (t / time).coerceIn(0f, 1f) }.also { it.start(time, 1f) }
    }

    /** Al final no son las recientes: vuelve el escenario y, cuando ya tapa, se sueltan. */
    private fun leaveReal() {
        if (!real) return
        val held = realHeld
        if (held) { if (stage?.blank == true) stage?.alpha = 0f; blendStage(1f, 0.06f) }
        realHeld = false; real = false
        if (held) main.postDelayed({ if (!real) NativeOpen.letGo() }, 80L) else NativeOpen.letGo()
    }

    private fun earlyShown() {
        recentsMade = true
        if (behind) return
        behind = true
        when {
            regret -> performGlobalAction(GLOBAL_ACTION_BACK)
            // Llegan con el inicio ya pedido: se vuelve a pedir, o se quedarían delante de él.
            homeward -> goHomeSurely()
            dropped && real -> main.post { show(true) }
            // Con la ventana aún en el dedo no se enseñan: traen su propia tarjeta de la misma app y se veía dos veces.
            dropped -> { reveal(); landEarly() }
        }
    }

    /** El escritorio se va y deja ver las recientes; la ventana sigue entera. */
    private fun reveal() {
        val s = stage ?: return
        val me = gesture; val from = s.rest
        revealAt = SystemClock.uptimeMillis()
        HomeActivity.current?.setApart(true)
        fade?.cancel()
        fade = Timeline { t, end ->
            if (me != gesture) return@Timeline
            val k = (t / REVEAL_S).coerceIn(0f, 1f)
            s.rest = if (end) 0f else from * (1f - k * k * (3f - 2f * k))
        }.also { it.start(REVEAL_S, 1f) }
    }

    /** Al final se va al inicio: el escritorio vuelve detrás de la ventana, que sale hacia su icono. */
    private fun unreveal() {
        val s = stage ?: return
        val me = gesture; val from = s.rest
        fade?.cancel()
        if (from >= 1f) { HomeActivity.current?.setApart(false); return }
        fade = Timeline { t, end ->
            if (me != gesture) return@Timeline
            s.rest = if (end) 1f else from + (1f - from) * (t / UNREVEAL_S).coerceIn(0f, 1f)
            if (end) HomeActivity.current?.setApart(false)
        }.also { it.start(UNREVEAL_S, 1f) }
    }

    /** Suelta con las recientes ya pedidas: la ventana cae en su tarjeta y se funde con ella. */
    private fun dropEarly() {
        dropped = true
        cardAt = SystemClock.uptimeMillis()
        if (real) {
            stayed = null
            if (realHeld) NativeOpen.land()
            // La franja de la app deja paso a la de recientes; fuera de este toque, que aún es suyo.
            if (behind) main.post { if (behind && !homeward) show(true) }
            later(REAL_MAX_MS) { if (real) { real = false; realHeld = false; NativeOpen.letGo(); abort() } }
            return
        }
        HomeActivity.current?.cardApp(earlyCentered, 0.30f); stayed = null
        if (behind) { reveal(); landEarly() } else later(RECENTS_WAIT_MS) { if (!behind) { early = false; leaveForRecents() } }
    }

    private fun landEarly() {
        // La franja de la app deja paso a la de recientes; fuera de este toque, que aún es suyo.
        main.post { if (behind && !homeward) show(true) }
        val now = SystemClock.uptimeMillis()
        later(maxOf(CARD_EARLY_MS - (now - cardAt), (REVEAL_S * 1000f).toLong() - (now - revealAt), 0L)) {
            val s = stage ?: return@later
            val me = gesture
            fade?.cancel(); s.rest = 0f
            fade = Timeline { t, end ->
                if (me != gesture) return@Timeline
                s.alpha = 1f - (t / 0.09f).coerceIn(0f, 1f)
                if (end) abort()
            }.also { it.start(0.1f, 1f) }
        }
    }

    private fun touchApp(v: View, e: MotionEvent) {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                // La app aún se estaba abriendo (o cerrando) en el escenario: hay que esperar a que deje de verse para fotografiarla.
                val busy = stage?.source != null
                // Si lo que crece es ya su última imagen, el dedo coge esa misma ventana donde vaya. Pedir otra no servía: el sistema no da dos
                // imágenes en un tercio de segundo, y mientras tanto el dedo subía con la cámara quieta.
                val live = HomeActivity.current?.takeIf { busy && covering && !solid && (!it.inFront || it.goingAway) }?.growPicture
                // Con Shizuku no hay escenario puesto, crece la de verdad: el dedo coge su imagen donde vaya y ella acaba debajo, sin verse.
                val air = if (busy || live != null) null else HomeActivity.current?.takeIf { !it.inFront || it.goingAway }?.flownPicture
                flew = air != null
                if (live == null) { abort(); barHidden = false } else { shot = null; shotReady = false; barHidden = false }
                caught = live ?: air
                if (SystemClock.uptimeMillis() - movedAt > TRAIL_MS) settleTrail()
                orphan = false
                downX = e.rawX; downY = e.rawY; lastX = downX; lastY = downY; restX = downX; restY = downY
                going = false; resting = false; felt = false; slowAt = 0L
                refused = HomeActivity.current?.let { it.inFront && !it.goingAway } == true
                // Recién abierta desde aquí, el sistema aún no ha avisado de cuál es.
                HomeActivity.current?.opening(frontAt)?.let { front = it }
                tracker = VelocityTracker.obtain().also { track(it, e) }
                if (!refused) { if (live == null) { openStage(); stage?.roll(true); if (air == null) capture(busy) }; NativeOpen.prepare() }
            }
            MotionEvent.ACTION_MOVE -> {
                tracker?.let { track(it, e) }
                if (refused) return
                lastX = e.rawX; lastY = e.rawY
                val up = downY - lastY; val side = abs(lastX - downX)
                if (sliding) { slide(); return }
                if (!going) {
                    if (side > slop && side > up) { startSlide(); return }
                    if (up <= slop) return
                    going = true; goneAt = SystemClock.uptimeMillis()
                    // Lo que costó reconocer el gesto no cuenta: la ventana arranca sin salto.
                    downX = lastX; downY = lastY; restX = lastX; restY = lastY
                    v.postDelayed(rest, REST_MS)
                }
                if (abs(lastY - restY) + abs(lastX - restX) > slop * 0.6f) {
                    restX = lastX; restY = lastY; resting = false
                    v.removeCallbacks(rest); v.postDelayed(rest, REST_MS)
                }
                movAt = e.eventTime
                lead()
                watchSpeed()
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                v.removeCallbacks(rest)
                val t = tracker; tracker = null
                t?.let { track(it, e); it.computeCurrentVelocity(1000) }
                val vx = t?.xVelocity ?: 0f; val vy = t?.yVelocity ?: 0f
                t?.recycle()
                if (orphan) { orphan = false; return }
                val cut = e.actionMasked == MotionEvent.ACTION_CANCEL
                if (cut && !sliding && !going && !refused) {
                    // Cortado antes de que aquí se reconociera: si ya iba de lado, cuenta.
                    val x = e.rawX - downX; val most = maxOf(abs(x), abs(lastX - downX))
                    android.util.Log.i("Hwalux", "lado cortado pronto x=${x.toInt()} y=${(downY - e.rawY).toInt()}")
                    if (most > slop * 0.4f && most > abs(downY - lastY)) { val dir = if (lastX != downX) lastX - downX else x; startSlide(); downX = lastX - (if (dir > 0f) 1f else -1f) }
                }
                if (sliding) dropSlide(vx, cut)
                // Un toque mientras se abría: que acabe de abrirse.
                else if ((!going || refused) && caught != null && covering) caught = null
                else if (!going || refused) { gesture++; closeStage() }
                else finish(vx, vy, e.actionMasked == MotionEvent.ACTION_CANCEL)
            }
        }
    }

    // ---------------- Dedo sobre el escritorio ----------------

    /**
     * Con el escritorio delante, el gesto lo hacía EMUI: su entrada a las recientes iba a trompicones y, la primera vez tras apagar la
     * pantalla, a veces se quedaba en negro. Ahora el escritorio se aleja con el dedo; en cuanto este frena se piden las recientes, y al
     * llegar el escritorio se desvanece y las deja ver con el dedo aún puesto. Soltando con mucho impulso hacia arriba es Inicio.
     */
    private var homeLifting = false
    /** Ya se pidieron las recientes. */
    private var homeLeaving = false
    /** Están delante y el dedo sigue puesto. */
    private var homeBehind = false
    /** Se soltó hacia atrás antes de que llegaran: en cuanto lleguen, se vuelve. */
    private var homeRegret = false

    private fun lifted(up: Float) = 1f - exp(-max(up, 0f) / (resources.displayMetrics.heightPixels * 0.22f))

    private fun touchHome(v: View, e: MotionEvent) {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                abort()
                downX = e.rawX; downY = e.rawY; lastX = downX; lastY = downY; restX = downX; restY = downY
                going = false; resting = false; felt = false; slowAt = 0L
                refused = HomeActivity.current?.inFront != true
                tracker = VelocityTracker.obtain().also { track(it, e) }
                if (!refused) { openStage(); stage?.roll(true) }
            }
            MotionEvent.ACTION_MOVE -> {
                tracker?.let { track(it, e) }
                if (refused) return
                lastX = e.rawX; lastY = e.rawY
                val up = downY - lastY; val side = abs(lastX - downX)
                if (!going) {
                    // De lado no hay a dónde ir desde aquí.
                    if (side > slop && side > up) { refused = true; return }
                    if (up <= slop) return
                    going = true; homeLifting = true
                    downX = lastX; downY = lastY; restX = lastX; restY = lastY
                    v.postDelayed(rest, REST_MS)
                }
                if (abs(lastY - restY) + abs(lastX - restX) > slop * 0.6f) {
                    restX = lastX; restY = lastY; resting = false
                    v.removeCallbacks(rest); v.postDelayed(rest, REST_MS)
                }
                if (homeBehind) return
                HomeActivity.current?.liftHome(lifted(downY - lastY)); if (homeLeaving) stage?.invalidate() else watchSpeed()
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                v.removeCallbacks(rest)
                val t = tracker; tracker = null
                t?.let { track(it, e); it.computeCurrentVelocity(1000) }
                val vy = t?.yVelocity ?: 0f
                t?.recycle()
                val h = resources.displayMetrics.heightPixels
                val fast = FLING_DP * resources.displayMetrics.density; val flung = HOME_FLING_DP * resources.displayMetrics.density
                val up = downY - lastY
                val home = HomeActivity.current
                // Hacia abajo, casi sin recorrido o con mucho impulso hacia arriba: no son las recientes.
                val back = vy > fast || up < h * STAY || vy < -flung
                when {
                    // Las recientes ya están (o llegan) debajo.
                    homeBehind -> { homeBehind = false; if (back) goHome() else main.post { show(true) } }
                    homeLeaving -> homeRegret = back
                    !going || refused || home == null || !home.inFront -> settleHome()
                    // Con el cajón o el panel abiertos, cualquier gesto hacia arriba los cierra: pedía el mismo impulso que ir al inicio y, si no
                    // llegaba, no hacía nada o abría las recientes. A ellas se sigue yendo parando el dedo.
                    home.layerOpen && !resting && vy < fast -> { settleHome(); home.closeLayer() }
                    !back && (resting || up > h * 0.2f) -> askHome()
                    else -> { settleHome(); if (vy < -flung) goHome() }
                }
            }
        }
    }

    /** El gesto se acaba con el escritorio delante: vuelve a su tamaño. */
    private fun settleHome() { homeLifting = false; homeLeaving = false; homeRegret = false; HomeActivity.current?.dropLift(); gesture++; closeStage() }

    /** Pide las recientes, casi siempre con el dedo aún puesto: se abren debajo del escenario, que sigue enseñando el escritorio. */
    private fun askHome() {
        val home = HomeActivity.current; val s = stage
        if (homeLeaving || homeBehind || home == null || !home.inFront || s == null) return
        homeLeaving = true; homeRegret = false
        s.rest = 1f; s.source = home.homeRoot
        // Con el primer cuadro del escenario ya entregado: antes, el escritorio se quedaría quieto a la vista.
        s.viewTreeObserver.registerFrameCommitCallback { main.post { if (homeAway) home.waitForRecents() } }
        performGlobalAction(GLOBAL_ACTION_RECENTS)
        later(RECENTS_WAIT_MS) { if (homeLeaving) settleHome() }
    }

    /** Ya están: el escritorio sigue alejándose y se desvanece, sin esperar a que el dedo suelte. */
    private fun homeArrived() {
        homeLeaving = false; recentsMade = true
        lasts.values.forEach { it.asLeft = false }
        if (homeRegret) { homeRegret = false; goHome(); abort(); return }
        val held = tracker != null
        homeBehind = held
        // La franja que lleva el dedo no se puede cambiar por la de recientes hasta que suelte.
        if (!held) show(true)
        val s = stage ?: return
        val me = gesture; val from = HomeActivity.current?.lifted ?: 1f
        fade?.cancel()
        fade = Timeline { t, end ->
            if (me != gesture) return@Timeline
            val k = (t / HOME_FADE_S).coerceIn(0f, 1f)
            HomeActivity.current?.liftHome(from + (1f - from) * k * (2f - k))
            s.alpha = 1f - k * k * (3f - 2f * k); s.invalidate()
            if (end) { homeLifting = false; gesture++; closeStage(); HomeActivity.current?.liftHome(0f) }
        }.also { it.start(HOME_FADE_S + 0.01f, 1f) }
    }

    private fun track(t: VelocityTracker, e: MotionEvent) {
        val c = MotionEvent.obtain(e); c.setLocation(e.rawX, e.rawY); t.addMovement(c); c.recycle()
    }

    /** [busy]: el escenario enseñaba algo hasta ahora mismo. Sin esperar, la imagen de la app salía con el escritorio y su ventana a medio crecer dentro. */
    private fun capture(busy: Boolean = false) {
        shot = null; shotReady = false; hasty = busy
        val me = ++gesture; val s = stage
        // Un video o un juego a pantalla completa no tiene barra que quitar de su imagen. Se pregunta fuera del hilo que dibuja; la imagen tarda más.
        val m = wm
        barHidden = false
        homeAsk.execute { try { if (!m.currentWindowMetrics.windowInsets.isVisible(android.view.WindowInsets.Type.statusBars()) && me == gesture) barHidden = true } catch (_: Throwable) { } }
        // Con la ventana de verdad aún creciendo, primero que llegue a su sitio.
        if (NativeOpen.settle { if (me == gesture) { if (busy && s != null) clearShoot(me, s) else main.postDelayed({ if (me == gesture) shoot(me, 2) }, CLEAR_MS) } }) return
        val go = Runnable { if (me == gesture) { if (!busy || s == null) shoot(me, 2) else clearShoot(me, s) } }
        // La tarjeta de la cápsula no es de la app: se quita antes de la imagen, o se iría con la ventana hasta el icono.
        if (island?.tuck() == true) main.postDelayed(go, CLEAR_MS) else go.run()
    }
    private fun clearShoot(me: Int, s: Stage) {
        var asked = false
        val go = Runnable { if (!asked && me == gesture) { asked = true; shoot(me, 2) } }
        s.viewTreeObserver.registerFrameCommitCallback { main.postDelayed(go, CLEAR_MS) }
        s.invalidate()
        main.postDelayed(go, CLEAR_MAX_MS)
    }
    @Volatile private var barHidden = false
    private val CLEAR_MS = 32L
    private val CLEAR_MAX_MS = 80L
    /** La imagen se pide nada más quitar la apertura: puede llevar aún un borde de escritorio. Vale para este gesto, pero no se guarda. */
    private var hasty = false
    /** Lo último que se vio de la app, si acaba de abrirse desde aquí: cuando el sistema no da otra imagen. */
    private fun freshLast(pkg: String?): Bitmap? =
        if (pkg != null && lasts[pkg]?.asLeft == true && HomeActivity.current?.opening(SystemClock.uptimeMillis() - 800L) == pkg) lastOf(pkg)?.takeIf { !it.isRecycled } else null

    private fun shoot(me: Int, more: Int) {
        val who = front; val keep = !hasty
        fun got(b: Bitmap?) {
            shot = b; shotReady = true
            if (stage?.swipe != null) slideShot() else if (waitingCard) cardNow() else if (waiting != null) leaveNow() else if (going && !refused) lead()
        }
        try {
            takeScreenshot(0, mainExecutor, object : TakeScreenshotCallback {
                override fun onSuccess(r: ScreenshotResult) {
                    val b = try { Bitmap.wrapHardwareBuffer(r.hardwareBuffer, r.colorSpace) } catch (_: Throwable) { null }
                    r.hardwareBuffer.close()
                    if (leading && me == gesture) return
                    if (b != null && keep) keepLast(who, b)
                    if (b != null && me == gesture && stage?.swipe == null) { if (barKept == null || barLook != lookNow(HomeActivity.current)) { pillAt.setEmpty(); island?.footprint(pillAt) }; liftIcons(b, me) }
                    if (me != gesture || stage == null) return
                    got(b)
                }
                override fun onFailure(code: Int) {
                    if (me != gesture || leading) return
                    if (code == ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT) freshLast(who)?.let { if (stage != null) { got(it); return } }
                    // Dos gestos muy seguidos: el sistema no da otra imagen hasta que pasa un rato.
                    if (code == ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT && more > 0) later(SHOT_AGAIN_MS) { shoot(me, more - 1) }
                    else if (waitingCard) cardNow() else if (waiting != null) leaveNow()
                }
            })
        } catch (_: Throwable) { }
    }

    /** El toque fue tan rápido que la imagen llega después de soltar: la ventana sale desde la pantalla entera. */
    private fun leaveNow() {
        val v = waiting ?: return
        waiting = null
        // Ya se soltó hacia el inicio: pedir ahora las recientes por adelantado hacía que a veces llegaran después y se quedaran delante.
        resting = false; slowAt = 0L
        lastX = downX; lastY = downY
        lead()
        val home = HomeActivity.current
        home?.setApart(false)
        if (leading && home != null) { home.releaseApp(v[0], v[1]); later(HOME_WAIT_MS) { abort() } } else closeStage()
        goHomeSurely()
    }

    /** Detenido y soltado tan rápido que la imagen llega después: la ventana sale desde la pantalla entera hacia su tarjeta. */
    private fun cardNow() {
        if (!waitingCard) return
        waitingCard = false
        lastX = downX; lastY = downY
        lead()
        toRecents()
    }

    private fun toRecents() {
        if (NativeOpen.holding) { handBack { toRecents() }; return }
        val home = HomeActivity.current
        if (leading && home != null) {
            home.cardApp(centered()); stayed = null; waitingRecents = true; cardAt = SystemClock.uptimeMillis()
            later(RECENTS_WAIT_MS) { if (waitingRecents) { waitingRecents = false; leaveForRecents() } }
        } else closeStage()
        performGlobalAction(GLOBAL_ACTION_RECENTS)
    }

    /** La ventana que crecía cuando el dedo se posó: su imagen, para llevársela sin pedir otra. */
    private var caught: Bitmap? = null
    private var goneAt = 0L
    /** El escenario deja de enseñar la apertura: desde ahora es del dedo. */
    private fun uncover(s: Stage) { if (!covering) return; covering = false; s.cover = null; s.first = null; s.bar = null; s.over = false; s.alpha = 1f }
    /** La app ya llena la pantalla. Con el dedo posado y sin moverse aún, el escenario se queda, vacío, para él. */
    private fun opened() {
        val s = stage
        if (caught == null || tracker == null || s == null) { gesture++; closeStage(); return }
        barHidden = s.barAway != 0L
        uncover(s); s.source = null
        // Mejor una de ahora, si da tiempo.
        hasty = true; clearShoot(gesture, s)
    }

    // ---------------- La app viva en el dedo (experimental) ----------------

    /** Se está devolviendo la app: hasta que esté delante no se pide nada más. */
    private var handing = false
    /** Se soltó mientras tanto: cómo. */
    private var parked: Runnable? = null
    /** Lo que avisó el escritorio al pasar por detrás, para cuando se quede. */
    private var heldSeen = false; private var heldShown = false; private var heldDrawn = false
    /** La app sigue delante aunque el escritorio aún no se haya apartado. */
    private var kept = false

    private fun askHold() {
        val home = HomeActivity.current ?: return; val pkg = front ?: return
        // A pantalla completa, con el teclado o en llamada, lo de siempre: el escritorio trae su barra, cierra el teclado o corta la imagen.
        if (tracker == null || early || homeTouch || barHidden || typing || pkg == packageName || resources.configuration.orientation != Configuration.ORIENTATION_PORTRAIT) return
        if (getSystemService(android.app.KeyguardManager::class.java).isKeyguardLocked || talking) return
        val me = gesture
        heldSeen = false; heldShown = false; heldDrawn = false
        home.holdLive(pkg) { atHome ->
            if (me != gesture) return@holdLive
            HomeActivity.current?.coverLive()
            // Se abrió otra cosa encima, o el ayudante se fue: el dedo ya no lleva nada.
            if (atHome) { if (!flyOrphan()) { settleHeld(); if (tracker != null) { refused = true; abort() } } } else HomeActivity.current?.heldBack()
        }
    }
    /** La app se destruyó con el dedo puesto: su ventana ya se fue sola, y lo que haga el dedo hasta levantarse no cuenta. */
    private var orphan = false
    /**
     * Android destruyó la app que llevaba el dedo (Firefox, al cambiar de icono) y el escritorio ya está delante. Su imagen sigue desde
     * donde va hasta su icono, como si se hubiera soltado: abortar repetía el cierre desde la pantalla entera, con un color liso.
     */
    private fun flyOrphan(): Boolean {
        val home = HomeActivity.current ?: return false; val t = tracker ?: return false
        if (!leading || kept || early || sliding || stage == null || !home.inFront) return false
        tracker = null; t.computeCurrentVelocity(1000); val vx = t.xVelocity; val vy = t.yVelocity; t.recycle()
        refused = true; orphan = true; strip?.removeCallbacks(rest); stayed = null
        android.util.Log.i("Hwalux", "la app se fue del dedo")
        home.setApart(false); home.releaseApp(vx, vy); later(HOME_WAIT_MS) { abort() }
        settleHeld()
        return true
    }

    /** El escritorio se queda: lo que avisó mientras pasaba por detrás vale desde ahora. */
    private fun settleHeld() {
        if (heldSeen) { heldSeen = false; island?.front = packageName; volume?.moved(packageName); turner?.moved(ComponentName(packageName, HomeActivity::class.java.name)); overLock = null; overAt = SystemClock.uptimeMillis(); seen = null; Relay.away(); settleTrail() }
        if (heldShown) { heldShown = false; homeShown(true) }
        if (heldDrawn) { heldDrawn = false; homeDrawn() }
    }

    /** Devuelve la app y sigue cuando vuelva a estar delante. [seenLive]: se la sigue viendo de verdad mientras tanto. */
    private fun handBack(seenLive: Boolean = false, then: () -> Unit) {
        val me = gesture; val pkg = front
        handing = true
        val since = SystemClock.uptimeMillis(); val turn = NativeOpen.turn
        val go = go@{ if (NativeOpen.turn != turn) return@go
        NativeOpen.giveBack { ok ->
            HomeActivity.current?.heldBack()
            heldSeen = false; heldShown = false; heldDrawn = false
            if (!ok && pkg != null) try { packageManager.getLaunchIntentForPackage(pkg)?.let { startActivity(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION)) } } catch (_: Throwable) { }
            main.post(object : Runnable {
                override fun run() {
                    if (me != gesture) return
                    val now = SystemClock.uptimeMillis()
                    if (HomeActivity.current?.inFront == true && now - since < HAND_BACK_MS) { main.postDelayed(this, 8L); return }
                    android.util.Log.i("Hwalux", "app devuelta: bien=$ok, ${now - since} ms")
                    handing = false
                    then()
                    val p = parked; parked = null; p?.run()
                }
            })
        } }
        if (seenLive) go() else covered(go)
    }

    /**
     * Pone la foto sobre la ventana de verdad y sigue cuando ya se ve. Soltarla a la vez dejaba un cuadro sin ninguna de las dos: por el
     * hueco asomaba el escritorio y la app parpadeaba al entrar en las recientes.
     */
    private fun covered(then: () -> Unit) {
        val home = HomeActivity.current; val s = stage; val live = home?.liveNow == true
        home?.coverLive()
        if (!live || s == null || !s.isAttachedToWindow) { then(); return }
        var ran = false
        val go = Runnable { if (!ran) { ran = true; then() } }
        s.viewTreeObserver.registerFrameCommitCallback { main.postDelayed(go, PHOTO_MS) }
        s.invalidate()
        main.postDelayed(go, PHOTO_MAX_MS)
    }
    /** De que el cuadro sale de Hwalux a que está en la pantalla. */
    private val PHOTO_MS = 32L
    private val PHOTO_MAX_MS = 100L

    /** Pone la ventana donde va el dedo; la primera vez, toma el mando. Sin imagen no dibuja nada. */
    private fun lead() {
        val s = stage ?: return
        val home = HomeActivity.current ?: return
        if (!leading) {
            val b = shot?.takeIf { shotReady } ?: caught ?: return
            if (covering) barHidden = s.barAway != 0L
            val still = !covering && !flew
            val under = home.holdApp(front, b, barHidden) ?: return
            android.util.Log.i("Hwalux", "ventana en el dedo: ${if (covering || flew) "al vuelo" else if (caught === b) "la suya" else "foto"}, espera ${SystemClock.uptimeMillis() - goneAt} ms")
            shot = null; caught = null
            uncover(s); s.source = under
            leading = true
            steadyBar(s)
            if (resting) askEarly() else if (still) askHold()
        }
        home.dragApp(lastX - downX, downY - lastY)
        if (real) { carryReal(); watchZone() }
    }

    /** Con qué velocidad se soltó, y si la app se cogió mientras aún crecía su ventana de verdad. */
    private var thrown = 0f
    private var flew = false
    private fun finish(vx: Float, vy: Float, cut: Boolean) {
        if (handing) { parked = Runnable { finish(vx, vy, cut) }; return }
        thrown = kotlin.math.hypot(vx, vy)
        val h = resources.displayMetrics.heightPixels
        val fast = FLING_DP * resources.displayMetrics.density
        val up = downY - lastY
        val home = HomeActivity.current
        when {
            // Hacia abajo, o casi sin recorrido ni impulso: la app se queda.
            vy > fast || (up < h * STAY || cut && up < h * 0.2f) && vy > -FLICK_DP * resources.displayMetrics.density -> {
                if (early && home != null) {
                    // Las recientes ya están (o llegan) debajo: se vuelve a la app mientras su ventana crece y la tapa.
                    val wait = if (behind) 90L else 420L
                    stayed = front
                    leaveReal()
                    if (behind) performGlobalAction(GLOBAL_ACTION_BACK) else regret = true
                    val me = gesture; home.cancelApp { if (me == gesture) later(wait) { abort() } }
                }
                else if (leading && home != null) {
                    val me = gesture
                    home.cancelApp { if (me == gesture) { if (NativeOpen.holding) handBack(true) { kept = true; abort() } else abort() } }
                } else closeStage()
            }
            inZone && realHeld && home != null && !cut && vy > -fast -> toFloat(home)
            // Solo si se detuvo de verdad: un frenazo al levantar el dedo sigue siendo ir al inicio.
            early && (resting || felt) && vy > -fast -> dropEarly()
            (resting || felt) && vy > -fast -> {
                if (!leading && !shotReady && stage != null && home != null) {
                    waitingCard = true
                    later(SHOT_WAIT_MS) { cardNow() }
                } else toRecents()
            }
            else -> {
                if (!leading && !shotReady && stage != null && home != null) {
                    waiting = floatArrayOf(vx, vy)
                    later(SHOT_WAIT_MS) { if (waiting != null) leaveNow() }
                    return
                }
                // Desde aquí el escritorio crece hasta su sitio: vuelve a dibujarse en vivo, con la ventana dentro.
                stayed = null
                if (early) { homeward = true; leaveReal(); unreveal() } else home?.setApart(false)
                val ours = NativeOpen.holding
                if (leading && home != null) { home.releaseApp(vx, vy); later(HOME_WAIT_MS) { abort() } } else closeStage()
                if (ours && NativeOpen.holding && home != null) stayHome(home) else goHomeSurely()
            }
        }
    }
    /** El escritorio ya está detrás: solo hay que decir que se quede. */
    private fun stayHome(home: HomeActivity) {
        lasts[front]?.let { it.asLeft = !typing; it.by = Relay.of(front) }
        NativeOpen.release { if (!goHomeStill()) goHome() }
        // Con impulso, y sin haber llegado aún a verse, basta su imagen.
        if (!home.liveNow && thrown > GENTLE_DP * resources.displayMetrics.density) home.endLive()
        settleHeld()
        checkHome()
    }

    private fun later(ms: Long, run: () -> Unit) { val me = gesture; stage?.postDelayed({ if (me == gesture) run() }, ms) }

    // ---------------- Escenario ----------------

    /** Dibuja el escritorio (aunque su actividad esté parada) con la ventana de la app encima. */
    private class Stage(ctx: Context) : FrameLayout(ctx) {
        /** Acompaña al gesto para que la ventana no vaya a medio ritmo. */
        private val roller = FastRoll(ctx)
        fun roll(on: Boolean) = roller.roll(on)
        var source: View? = null
            set(v) { field = v; invalidate() }
        init {
            setWillNotDraw(false)
            addView(roller, MATCH_PARENT, MATCH_PARENT)
            if (Build.VERSION.SDK_INT >= 35) requestedFrameRate = REQUESTED_FRAME_RATE_CATEGORY_HIGH
        }
        /** Se está cambiando de app: en lugar del escritorio, las dos de lado. */
        var swipe: Swipe? = null
        /** Cuánto se ve el escritorio de debajo; la ventana de la app sigue entera. */
        var rest = 1f
            set(v) { field = v; invalidate() }
        /** Cuánto se ve el sitio donde soltar para la ventana flotante, y si el dedo ya está en él. */
        var hint = 0f
            set(v) { if (field != v) { field = v; invalidate() } }
        var hintOn = false
            set(v) { if (field != v) { field = v; invalidate() } }
        private var lit = 0f
        private val hintText by lazy { android.text.TextPaint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { color = -1; textAlign = android.graphics.Paint.Align.CENTER; textSize = 15f * resources.displayMetrics.scaledDensity; typeface = android.graphics.Typeface.create("sans-serif-medium", 0) } }
        private val hintFill by lazy { android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG) }
        private fun drawHint(c: Canvas) {
            val d = resources.displayMetrics.density
            val aim = if (hintOn) 1f else 0f
            if (lit != aim) { lit = if (aim > lit) min(lit + 0.1f, 1f) else max(lit - 0.1f, 0f); postInvalidateOnAnimation() }
            val say = L("Ventana flotante", "Floating window")
            val half = hintText.measureText(say) / 2f + 22f * d; val tall = (21f + 2f * lit) * d
            val cx = width / 2f; val cy = (HomeActivity.current?.barHeight ?: 0) + 38f * d - 10f * d * (1f - hint)
            fun mix(a: Int, b: Int) = (a + (b - a) * lit).toInt()
            hintFill.color = android.graphics.Color.argb((mix(56, 235) * hint).toInt(), mix(255, 96), mix(255, 92), 255)
            c.drawRoundRect(cx - half, cy - tall, cx + half, cy + tall, tall, tall, hintFill)
            hintText.alpha = (255 * hint).toInt()
            c.drawText(say, cx, cy - (hintText.ascent() + hintText.descent()) / 2f, hintText)
        }
        /** No dibuja nada: lo de verdad está debajo. */
        var blank = false
            set(v) { if (field != v) { field = v; invalidate() } }
        override fun onDraw(c: Canvas) {
            if (blank) { if (hint > 0f) drawHint(c); return }
            swipe?.let { if (it.draw(c, width.toFloat(), height.toFloat())) postInvalidateOnAnimation(); return }
            val s = source ?: return
            val still = HomeActivity.current?.deskStill == true && c.isHardwareAccelerated
            if (rest >= 1f && !still) {
                forgetDesk()
                s.draw(c)
                HomeActivity.current?.let { h ->
                    // La app de verdad va justo debajo, en el mismo sitio: se la deja ver tanto como se vería su imagen.
                    val a = h.liveAlpha
                    if (a > 0f && h.windowShape(hole)) { erase.alpha = (255 * a).toInt(); c.drawRoundRect(hole, h.windowRadius, h.windowRadius, erase) }
                    h.drawLiveHaze(c)
                }
                HomeActivity.current?.drawApart(c)
                val over = cover
                if (over != null) uncoverApp(c, over) else HomeActivity.current?.let { drawBars(c, it) }
                if (dry) drawDry(c)
                first?.let { first = null; it() }
                return
            }
            if (rest > 0f) {
                if (still) {
                    // Con la ventana en el dedo no cambia: se guarda una vez como imagen y encima solo se mueve ella; al irse, solo cambia
                    // su transparencia. Antes la GPU lo dibujaba entero en cada cuadro, y en una capa nueva mientras se desvanecía.
                    if (!desk.hasDisplayList() || desk.width != width || desk.height != height) {
                        desk.setPosition(0, 0, width, height)
                        val r = desk.beginRecording(width, height)
                        try { s.draw(r) } finally { desk.endRecording() }
                    }
                    desk.alpha = rest.coerceAtMost(1f)
                    c.drawRenderNode(desk)
                } else {
                    forgetDesk()
                    c.saveLayerAlpha(0f, 0f, width.toFloat(), height.toFloat(), (255 * rest).toInt())
                    s.draw(c)
                    c.restore()
                }
            }
            HomeActivity.current?.drawApart(c)
            // La app de verdad va debajo, viva, justo donde está su ventana.
            if (still) HomeActivity.current?.let { h ->
                val a = h.liveAlpha
                if (a > 0f && h.windowShape(hole)) { erase.alpha = (255 * a).toInt(); c.drawRoundRect(hole, h.windowRadius, h.windowRadius, erase) }
            }
            HomeActivity.current?.let { drawBars(c, it) }
        }

        /** La barra de estado del escritorio, y desde cuándo está él debajo y basta con dejar ver la de verdad (0, aún no). */
        var homeBar: Bitmap? = null
        /** Desde cuándo aparece, si llegó con la ventana ya en el dedo. */
        var barAt = 0L
        var trueBar = 0L
        private val shape = android.graphics.RectF()
        /**
         * Volviendo de una app, la barra de estado no se mueve: fuera de la ventana es la del escritorio y dentro, la de la app, las dos
         * en su sitio. Esta ventana va por encima de la de verdad, que desaparecía hasta el final.
         */
        private fun drawBars(c: Canvas, home: HomeActivity) {
            val h = home.barHeight
            if (h <= 0 || dry) return
            val over = home.windowShape(shape) && shape.top < h && !shape.isEmpty
            c.save()
            if (over) { edge.rewind(); edge.addRoundRect(shape, home.windowRadius, home.windowRadius, android.graphics.Path.Direction.CW); c.clipOutPath(edge) }
            onto.set(0f, 0f, width.toFloat(), h.toFloat())
            // La cápsula sale en las copias tal como estaba al hacerlas: se deja fuera de ellas y se pinta la de ahora ([MusicIsland.paint]).
            val pill = instance?.pillAt
            if (pill != null && !pill.isEmpty) c.clipOutRect(pill)
            val b = homeBar
            if (b != null) {
                strip.set(0, 0, b.width, min(h * b.width / max(width, 1), b.height))
                val came = if (barAt == 0L) 1f else ((SystemClock.uptimeMillis() - barAt) / ICONS_MS).coerceIn(0f, 1f)
                barPaint.alpha = (255 * rest * came).toInt(); c.drawBitmap(b, strip, onto, barPaint)
                if (came < 1f) postInvalidateOnAnimation()
            }
            if (trueBar != 0L) {
                val k = ((SystemClock.uptimeMillis() - trueBar) / HAND_MS).coerceIn(0f, 1f)
                erase.alpha = (255 * rest * k * k * (3f - 2f * k)).toInt(); c.drawRect(onto, erase)
                if (k < 1f) postInvalidateOnAnimation()
            }
            c.restore()
            val p = home.heldPicture
            // Al soltar deprisa la ventana aún tapa la barra cuando su imagen ya se deshace, y la hora y los iconos se deshacían con ella:
            // dentro de la ventana los de la app dan paso a los del escritorio, que están en el mismo sitio. Estos entran enteros enseguida,
            // debajo: a medias las dos copias, entre ambas solo cubrían tres cuartos y los iconos se apagaban un instante.
            val sharp = home.picSharp
            if (over && p != null && b != null && sharp < 1f) {
                val came = if (barAt == 0L) 1f else ((SystemClock.uptimeMillis() - barAt) / ICONS_MS).coerceIn(0f, 1f)
                c.save(); c.clipPath(edge); if (pill != null && !pill.isEmpty) c.clipOutRect(pill)
                barPaint.alpha = (255 * rest * came * min(1f, 5f * (1f - sharp))).toInt(); c.drawBitmap(b, strip, onto, barPaint); c.restore()
            }
            if (over && p != null && !home.bare && home.picAlpha > 0f) {
                // Solo su hora y sus iconos, quietos: el fondo va en la ventana y se mueve con ella. Con la franja entera quedaba una banda
                // de otro color cortada a media ventana, y un hueco alrededor de la cápsula.
                if (inkOf !== p) {
                    inkOf = p
                    ink.setInputShader("pic", android.graphics.BitmapShader(p, android.graphics.Shader.TileMode.CLAMP, android.graphics.Shader.TileMode.CLAMP).apply { filterMode = android.graphics.BitmapShader.FILTER_MODE_LINEAR })
                }
                val k = p.width / max(width, 1).toFloat(); val at = MusicIsland.trace()
                ink.setFloatUniform("k", k); ink.setFloatUniform("bar", h * k)
                if (at == null) ink.setFloatUniform("pill", -1f, -1f, -1f, -1f) else ink.setFloatUniform("pill", at.left * k, at.top * k, at.right * k, at.bottom * k)
                inkPaint.shader = ink; inkPaint.alpha = (255 * sharp).toInt()
                c.save(); c.clipPath(edge); c.drawRect(onto, inkPaint); c.restore()
            }
            instance?.island?.paint(c)
        }

        private val ink by lazy { android.graphics.RuntimeShader(INK) }
        private val inkPaint = android.graphics.Paint()
        private var inkOf: Bitmap? = null
        /** El sombreador retiene la imagen de la app aunque ya no se dibuje: se le cambia por un punto. */
        fun forgetInk() {
            if (inkOf == null) return
            inkOf = null
            ink.setInputShader("pic", android.graphics.BitmapShader(Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888), android.graphics.Shader.TileMode.CLAMP, android.graphics.Shader.TileMode.CLAMP))
        }

        /** El escritorio, quieto, detrás de la ventana que lleva el dedo. */
        private val desk = android.graphics.RenderNode("hg-desk-still").apply { setUseCompositingLayer(true, null) }
        /** Ocupa lo que una pantalla: no se guarda más de lo que dura. */
        fun forgetDesk() { if (desk.hasDisplayList()) desk.discardDisplayList() }

        /** Abriendo una app desde este escritorio; [born], desde cuándo; [first], al dibujarse por primera vez. */
        var cover: HomeActivity? = null
        var born = 0L
        var first: (() -> Unit)? = null
        var bar: Bitmap? = null
        var over = false
        /** La app llega de lado por debajo: no se deja ver hasta que está en su sitio. */
        var solid = false
        /** Desde cuándo esconde la app la barra de estado (la cámara), o 0. */
        var barAway = 0L
        private val barPaint = android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG)
        /** Cuánto se enseña la imagen de la barra: el sistema quita la suya deslizándola, y con la imagen quieta encima se veían las dos. */
        private fun barShown(): Float = if (barAway == 0L) 1f else (1f - (SystemClock.uptimeMillis() - barAway) / ICONS_MS).coerceIn(0f, 1f)
        private val hole = android.graphics.RectF()
        private val onto = android.graphics.RectF()
        private val strip = android.graphics.Rect()
        private val edge = android.graphics.Path()
        private val erase = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { blendMode = android.graphics.BlendMode.DST_OUT }
        /** Nadie la ve: solo prepara lo que se usa al abrir una app. */
        var dry = false
        private fun drawDry(c: Canvas) {
            val w = width.toFloat(); val p = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
            hole.set(w * 0.2f, w * 0.2f, w * 0.7f, w * 0.9f)
            p.shader = android.graphics.LinearGradient(0f, hole.top, 0f, hole.bottom, -1, 0xFFCCCCCC.toInt(), android.graphics.Shader.TileMode.CLAMP)
            for (a in intArrayOf(255, 128)) { p.alpha = a; c.drawRoundRect(hole, 60f, 60f, p) }
            p.shader = null; p.color = 0xFF888888.toInt()
            for (a in intArrayOf(255, 128)) { p.alpha = a; c.drawRoundRect(hole, 60f, 60f, p) }
            try {
                val b = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888).copy(Bitmap.Config.HARDWARE, false)
                c.save(); edge.rewind(); edge.addRoundRect(hole, 60f, 60f, android.graphics.Path.Direction.CW); c.clipOutPath(edge)
                strip.set(0, 0, 16, 16); onto.set(0f, 0f, w, w); c.drawBitmap(b, strip, onto, barPaint); c.restore()
            } catch (_: Throwable) { }
            erase.alpha = 128; c.drawRoundRect(hole, 60f, 60f, erase); c.drawPaint(erase)
        }
        private fun uncoverApp(c: Canvas, home: HomeActivity) {
            val a = home.windowHole(hole).let { if (solid) 0f else it }
            // Esta ventana va por encima de la barra de estado. Mientras llega su imagen se dejan ver sus iconos de verdad; después, la imagen,
            // hasta que la ventana de la app pasa por delante. Sin imagen se funden y vuelven con la app.
            val b = bar
            val shown = barShown()
            if (b != null) {
                val h = min(home.barHeight, b.height)
                c.save()
                if (hole.top < h && !hole.isEmpty) { edge.rewind(); edge.addRoundRect(hole, home.windowRadius, home.windowRadius, android.graphics.Path.Direction.CW); c.clipOutPath(edge) }
                instance?.pillAt?.let { if (!it.isEmpty) c.clipOutRect(it) }
                strip.set(0, 0, b.width, h); onto.set(0f, 0f, width.toFloat(), h.toFloat())
                barPaint.alpha = (255 * shown).toInt()
                if (shown > 0f) c.drawBitmap(b, strip, onto, barPaint)
                c.restore()
            } else {
                val icons = 1f - (SystemClock.uptimeMillis() - born - BAR_WAIT_MS) / ICONS_MS
                if (icons > 0f) { erase.alpha = (255 * min(icons, 1f)).toInt(); c.drawRect(0f, 0f, width.toFloat(), home.barHeight.toFloat(), erase) }
            }
            // Por la ventana que crece se ve la app de verdad.
            if (a > 0f) {
                erase.alpha = (255 * a).toInt()
                // Si crece la última imagen de la app, de la de verdad solo se deja ver su barra de estado hasta que se funden.
                if (home.growing) { c.save(); c.clipRect(0f, 0f, width.toFloat(), home.barHeight.toFloat()) }
                c.drawRoundRect(hole, home.windowRadius, home.windowRadius, erase)
                if (home.growing) c.restore()
            }
            // Lo de alrededor se funde con la app antes de que el borde llegue arriba; sin nada que enseñar, el escenario sobra.
            val gone = if (solid) 0f else home.windowGone()
            if (gone > 0f) { erase.alpha = (255 * gone).toInt(); c.drawPaint(erase) }
            if (!dry) instance?.island?.paint(c)
            if (gone >= 1f && !over) { over = true; post { coverDone() } }
        }
    }

    // ---------------- Abrir una app ----------------

    /** El escenario enseña el crecimiento de una app que ya está cargando debajo. */
    @Volatile private var covering = false

    /**
     * Tapa la pantalla con el escritorio tal como está y, en cuanto se ha dibujado, [ready] pide la app. Antes se pedía casi al final
     * del crecimiento (a los 297 ms del toque, y el launcher de EMUI a los 40), porque al llegar tapaba la animación a medias.
     */
    private fun coverOpen(home: HomeActivity, ready: Runnable, slides: Boolean): Boolean {
        if (stage != null && !passing || tracker != null || resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE) return false
        openStage()
        val s = stage ?: return false
        gesture++; handOver()
        covering = true
        solid = slides && moves(this) > 0f; grown = false; landedAt = 0L; s.solid = solid
        var asked = false
        val go = Runnable { if (!asked) { asked = true; ready.run() } }
        s.first = { main.post(go) }
        main.postDelayed(go, COVER_WAIT_MS)
        s.over = false; s.barAway = 0L; s.cover = home; s.born = SystemClock.uptimeMillis()
        s.source = home.homeRoot
        s.roll(true)
        later(COVER_MAX_MS) { if (covering) closeStage() }
        s.bar = barKept?.takeIf { barLook == lookNow(home) }
        // La del toque es mejor: pedida aquí, el sistema ya está apagando los iconos para la app y salían a medio brillo.
        if (!sighting && !(barPure && s.bar != null)) peekBar(gesture)
        watchBar(s, gesture)
        return true
    }

    /** Abriendo lo de un widget ajeno: el sistema lo mete de lado diga lo que se diga, y el escenario lo tapa hasta que llega. */
    private var solid = false
    /** La ventana ya llena la pantalla. */
    private var grown = false
    /** Cuándo salió la última pantalla nueva. */
    private var landedAt = 0L
    private fun leaveSolid() {
        val s = stage ?: return
        if (!covering || !solid || !grown || landedAt == 0L) return
        val me = gesture; val now = SystemClock.uptimeMillis(); val at = landedAt
        // Cada pantalla de paso vuelve a empezar la cuenta.
        val wait = at + SHEET_REST_MS + slideMs(this) - now
        if (wait > 0L) { later(wait) { if (at == landedAt) leaveSolid() }; return }
        solid = false
        fade?.cancel()
        fade = Timeline { t, end -> if (me == gesture) { s.alpha = 1f - (t * 1000f / SHEET_OUT_MS).coerceIn(0f, 1f); if (end) { gesture++; closeStage() } } }.also { it.start(SHEET_OUT_MS / 1000f, 1f) }
    }

    /** El escenario solo espera a quitarse, con el escritorio ya debajo: se puede aprovechar para lo siguiente. */
    private var passing = false
    private fun handOver() { passing = false; leaveAt = 0L; leading = false; early = false; behind = false; dropped = false; homeward = false; regret = false }

    /** Tapa la pantalla con el escritorio y la ventana de la app encima, como al acabar el gesto; lo quita [homeDrawn]. */
    private fun coverReturn(home: HomeActivity): Boolean {
        // Si aún se estaba abriendo, el escenario sigue puesto con esa misma ventana creciendo: pasa a enseñar la vuelta.
        if (stage != null && !covering && !passing || tracker != null || resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE) return false
        openStage()
        val s = stage ?: return false
        gesture++; handOver()
        // Si se vio que la app la escondía al abrirse, también habrá que esperarla.
        barHidden = s.barAway != 0L
        covering = false; passing = true; solid = false; fade?.cancel(); s.alpha = 1f
        s.cover = null; s.first = null; s.bar = null; s.source = home.homeRoot
        steadyBar(s)
        s.roll(true)
        // Por si el escritorio no llegara a salir.
        later(COVER_MAX_MS) { closeStage() }
        return true
    }

    /**
     * ¿Esconde la app la barra de estado? A esta ventana no le llega el aviso (solo a la que está delante), así que se le pregunta al
     * sistema, fuera del hilo principal y solo mientras se abre. La cámara la quita unos 80 ms después del toque.
     */
    private fun watchBar(s: Stage, me: Int) {
        val m = wm
        Thread {
            try {
                Thread.sleep(BAR_ASK_FROM_MS)
                val end = SystemClock.uptimeMillis() + BAR_ASK_MS
                while (SystemClock.uptimeMillis() < end && me == gesture && covering) {
                    if (!m.currentWindowMetrics.windowInsets.isVisible(android.view.WindowInsets.Type.statusBars())) {
                        main.post { if (me == gesture && covering && s.barAway == 0L) { s.barAway = SystemClock.uptimeMillis(); s.invalidate() } }
                        break
                    }
                    Thread.sleep(8L)
                }
            } catch (_: Throwable) { }
        }.start()
    }

    /** La última barra buena, unos segundos: abriendo y cerrando deprisa no da tiempo a pedir otra. Vale con el mismo minuto y el mismo fondo. */
    private var barKept: Bitmap? = null
    private var barLook = ""
    private val barDrop = Runnable { barKept = null; barPure = false }
    /** Los iconos de la última, sin fondo, y su ancho: pasado el minuto la hora ya no vale, pero los de los avisos sí ([BarTiles]). Solo en memoria. */
    @Volatile private var barTiles: Pair<IntArray, Int>? = null
    /** Se guardó al tocar, con el escritorio quieto y la barra entera. */
    private var barPure = false
    /** Dónde estaba la cápsula de la cámara en la última copia de la barra; vacío si no se veía. */
    private val pillAt = android.graphics.RectF()
    private var barTaken = 0L
    /** La del toque está pedida y aún no ha llegado. */
    private var sighting = false
    /**
     * Al tocar el escritorio, antes de abrir nada, se guarda su barra de estado. Pedida ya con la app en marcha salía con los iconos a medio
     * brillo, y esa era la que se veía al volver: al acabar el cierre saltaban al blanco de golpe.
     */
    private fun sightBar(home: HomeActivity) {
        val now = SystemClock.uptimeMillis(); val look = lookNow(home)
        if (island?.unfolded == true || sighting || stage != null || tracker != null || covering || barTouched() || barPure && barKept != null && barLook == look && now - barTaken < SIGHT_MS) return
        try {
            sighting = true
            takeScreenshot(0, mainExecutor, object : TakeScreenshotCallback {
                override fun onSuccess(r: ScreenshotResult) {
                    sighting = false
                    val b = try { Bitmap.wrapHardwareBuffer(r.hardwareBuffer, r.colorSpace) } catch (_: Throwable) { null }
                    r.hardwareBuffer.close()
                    if (b == null || look != lookNow(home)) return
                    // Se abrió su tarjeta mientras tanto: la copia la lleva a medias.
                    if (island?.unfolded == true) return
                    pillAt.setEmpty(); island?.footprint(pillAt)
                    barKept = b; barLook = look; barPure = true; barTaken = now
                    main.removeCallbacks(barDrop); main.postDelayed(barDrop, BAR_KEEP_MS)
                    main.postDelayed({ if (barKept === b) trimBar(b) }, CUT_MS)
                    val s = stage
                    if (covering && s != null && s.cover === home && s.bar == null) { s.bar = b; s.invalidate() }
                }
                override fun onFailure(code: Int) { sighting = false }
            })
        } catch (_: Throwable) { sighting = false }
    }
    private val BAR_KEEP_MS = 60_000L
    /** De la pantalla entera solo hace falta la franja de arriba: guardarla toda ocupaba 15 MB. */
    // Una copia ARGB de un bitmap de GPU espera en RenderThread aunque se pida desde otro hilo.
    // Con una superficie legible la espera por los píxeles ocurre en el trabajador que prepara los iconos.
    private fun readStrip(b: Bitmap, h: Int): Bitmap? {
        val w = b.width
        val usage = android.hardware.HardwareBuffer.USAGE_GPU_COLOR_OUTPUT or android.hardware.HardwareBuffer.USAGE_CPU_READ_OFTEN
        android.media.ImageReader.newInstance(w, h, android.graphics.PixelFormat.RGBA_8888, 1, usage).use { reader ->
            val node = android.graphics.RenderNode("Barra")
            node.setPosition(0, 0, w, h)
            node.beginRecording().drawBitmap(b, 0f, 0f, null)
            node.endRecording()
            val renderer = android.graphics.HardwareRenderer()
            try {
                renderer.setSurface(reader.surface)
                renderer.setContentRoot(node)
                renderer.setOpaque(false)
                val result = renderer.createRenderRequest().setWaitForPresent(true).syncAndDraw()
                if (result != android.graphics.HardwareRenderer.SYNC_OK) return null
                val image = reader.acquireNextImage() ?: return null
                image.use {
                    val plane = image.planes[0]
                    if (plane.pixelStride != 4) return null
                    val data = plane.buffer
                    val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                    if (plane.rowStride == out.rowBytes) out.copyPixelsFromBuffer(data)
                    else {
                        val packed = java.nio.ByteBuffer.allocate(w * 4 * h)
                        for (y in 0 until h) {
                            val start = y * plane.rowStride
                            data.limit(start + w * 4).position(start)
                            packed.put(data)
                        }
                        packed.flip()
                        out.copyPixelsFromBuffer(packed)
                    }
                    return out
                }
            } finally { renderer.destroy() }
        }
    }

    private fun barStrip(b: Bitmap, h: Int): Bitmap {
        val w = b.width
        // Recortar en la GPU antes de leer los píxeles evita traer toda la pantalla. Mantener la escala para conservar los bordes.
        if (b.config == Bitmap.Config.HARDWARE && h < b.height) {
            try {
                if (b.colorSpace?.isSrgb == true) readStrip(b, h)?.let { return it }
            } catch (_: RuntimeException) { /* Conservar el recorte anterior si el controlador rechaza la superficie. */ }
            try {
                val picture = android.graphics.Picture()
                picture.beginRecording(w, h).drawBitmap(b, 0f, 0f, null)
                picture.endRecording()
                val strip = Bitmap.createBitmap(picture, w, h, Bitmap.Config.HARDWARE)
                try {
                    strip.copy(Bitmap.Config.ARGB_8888, false)?.let { return it }
                } finally { strip.recycle() }
            } catch (_: RuntimeException) { /* Algunos controladores solo permiten leer la fuente completa. */ }
        }
        val soft = b.copy(Bitmap.Config.ARGB_8888, false)
        val cut = Bitmap.createBitmap(soft, 0, 0, w, h)
        if (cut !== soft) soft.recycle()
        return cut
    }

    private fun trimBar(b: Bitmap) {
        val home = HomeActivity.current ?: return
        val h = min(home.barHeight + 8, b.height); val ink = if (home.lightIcons) 255 else 0; val at = android.graphics.RectF(pillAt)
        Thread {
            android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND)
            val small = try {
                val cut = barStrip(b, h)
                // Solo los iconos: el fondo lo pone el escritorio, con la luz de ahora. Sobre una foto no se separan, y va la franja entera.
                val w = cut.width; val px = IntArray(w * cut.height); cut.getPixels(px, 0, w, 0, 0, w, cut.height); patch(px, w, cut.height, at)
                val clean = BarInk.cut(px, w, cut.height, ink)
                val tiles = if (clean) px to w else null
                val only = if (clean) Bitmap.createBitmap(px, w, cut.height, Bitmap.Config.ARGB_8888) else cut
                (only.copy(Bitmap.Config.HARDWARE, false) ?: only) to tiles
            } catch (_: Throwable) { null }
            if (small != null) main.post {
                if (barKept === b) { barTiles = small.second; barKept = small.first }
            }
        }.start()
    }
    /** De vuelta al escritorio, su barra de estado se ve quieta desde el principio, y no al irse el escenario. */
    private fun steadyBar(s: Stage) {
        s.trueBar = 0L; s.barAt = 0L
        s.homeBar = barKept?.takeIf { barLook == lookNow(HomeActivity.current) } ?: lifted?.takeIf { liftedIn == gesture }
    }

    /** La hora y la batería de la app, sin su fondo, y de qué gesto son. */
    private var lifted: Bitmap? = null
    private var liftedIn = -1
    /**
     * Tras más de un minuto en una app ya no sirve la barra guardada del escritorio, y con la ventana en el dedo no había hora ni batería. Se
     * sacan de la propia imagen de la app, que las tiene en el mismo sitio, con el color que llevan en el escritorio. Solo si detrás hay un
     * color liso: sobre una foto saldrían manchas.
     */
    private fun liftIcons(b: Bitmap, me: Int) {
        lifted = null
        val home = HomeActivity.current ?: return
        val h = min(home.barHeight, b.height); val ink = if (home.lightIcons) 255 else 0
        if (h < 8 || barKept != null && barLook == lookNow(home)) return
        val at = android.graphics.RectF(pillAt)
        homeAsk.execute {
            val out = try { if (barHidden) null else inkOnly(b, h, ink, at) } catch (_: Throwable) { null } ?: return@execute
            main.post {
                if (me != gesture) return@post
                lifted = out; liftedIn = me
                val s = stage ?: return@post
                if (leading && s.homeBar == null) { s.homeBar = out; s.barAt = SystemClock.uptimeMillis(); s.invalidate() }
            }
        }
    }

    /** Tapa la cápsula con lo que hay a sus lados: contaba como icono, y con ella no se podían separar los de verdad. */
    private fun patch(px: IntArray, w: Int, h: Int, at: android.graphics.RectF) {
        val l = at.left.toInt() - 1; val r = at.right.toInt() + 1
        if (at.isEmpty || l < 0 || r >= w) return
        for (y in 0 until min(h, at.bottom.toInt() + 1)) {
            val a = px[y * w + l]; val b = px[y * w + r]
            for (x in l + 1 until r) {
                val t = (x - l) * 256 / (r - l)
                fun mix(s: Int) = ((a shr s and 255) * (256 - t) + (b shr s and 255) * t) / 256 shl s
                px[y * w + x] = 0xFF000000.toInt() or mix(16) or mix(8) or mix(0)
            }
        }
    }
    private fun inkOnly(b: Bitmap, h: Int, ink: Int, at: android.graphics.RectF): Bitmap? {
        val soft = barStrip(b, h)
        val w = soft.width; val px = IntArray(w * h)
        soft.getPixels(px, 0, w, 0, 0, w, h); soft.recycle(); patch(px, w, h, at); val raw = px.clone()
        fun far(a: Int, r: Int, g: Int, bl: Int) = maxOf(abs((a shr 16 and 255) - r), abs((a shr 8 and 255) - g), abs((a and 255) - bl))
        // El fondo de cada fila, visto en los bordes, donde no hay iconos.
        val back = IntArray(h) { px[it * w + 3] }
        var odd = 0; var seen = 0
        for (y in intArrayOf(2, h - 3)) { val k = back[y]; var x = 0; while (x < w) { seen++; if (far(px[y * w + x], k shr 16 and 255, k shr 8 and 255, k and 255) > 14) odd++; x += 7 } }
        if (odd * 50 > seen) return null
        // Lo más que se aparta del fondo la tinta de la hora, sin contar los iconos de colores: medida con ellos, la hora salía a tres cuartos.
        var most = 0
        for (y in 0 until h) {
            val k = back[y]; val r = k shr 16 and 255; val g = k shr 8 and 255; val u = k and 255
            for (x in 0 until w) { val p = px[y * w + x]; if (!BarTiles.vivid(p)) most = max(most, far(p, r, g, u)) }
        }
        if (most < 60) return null
        for (y in 0 until h) {
            val k = back[y]; val r = k shr 16 and 255; val g = k shr 8 and 255; val u = k and 255
            for (x in 0 until w) {
                val p = px[y * w + x]; val d = far(p, r, g, u)
                if (d < 10) { px[y * w + x] = 0; continue }
                val vivid = BarTiles.vivid(p)
                val a = if (vivid) min(255, d * 2) else min(255, d * 255 / most)
                px[y * w + x] = if (vivid) a shl 24 or (p and 0xFFFFFF) else a shl 24 or (ink shl 16) or (ink shl 8) or ink
            }
        }
        val old = barTiles?.takeIf { it.second == w }?.first
        BarTiles.fill(px, raw, w, h, old, (old?.size ?: 0) / w)
        return Bitmap.createBitmap(px, w, h, Bitmap.Config.ARGB_8888)
    }
    private fun lookNow(home: HomeActivity?) = "${System.currentTimeMillis() / 60000L} ${home?.barLook()} ${island?.clean}"

    private val touching = android.graphics.RectF()
    /** La ventana que crece o vuelve pisa la franja de la barra de estado, o está a punto. */
    private fun barTouched(): Boolean {
        val home = HomeActivity.current ?: return false
        return home.windowShape(touching) && !touching.isEmpty && touching.top < home.barHeight + 8f * resources.displayMetrics.density
    }

    /** La barra de estado tal como se ve ahora, para seguir enseñándola: el escenario va por encima de ella. Solo en memoria y mientras dura. */
    private fun peekBar(me: Int) {
        val clean = !barTouched()
        // Con la tarjeta de la cápsula abierta o cerrándose, la copia se la llevaría entera: mejor sin copia, y que se funda la barra de verdad.
        if (island?.tuck() == true) { stage?.let { it.born = SystemClock.uptimeMillis() - BAR_WAIT_MS; it.invalidate() }; return }
        try {
            takeScreenshot(0, mainExecutor, object : TakeScreenshotCallback {
                override fun onSuccess(r: ScreenshotResult) {
                    val b = try { Bitmap.wrapHardwareBuffer(r.hardwareBuffer, r.colorSpace) } catch (_: Throwable) { null }
                    r.hardwareBuffer.close()
                    val s = stage
                    // Si tarda, la app ya puede estar debajo: su franja de arriba no vale.
                    if (me == gesture && covering && s != null && SystemClock.uptimeMillis() - s.born < BAR_WAIT_MS) {
                        pillAt.setEmpty(); island?.footprint(pillAt)
                        s.bar = b; s.invalidate()
                        // Desde un icono de arriba, la ventana puede haber entrado ya en la franja: guardada así, al volver salía una mancha
                        // con su forma. Para esta apertura vale (la ventana ya la tapa); para después, sigue la que hubiera.
                        if (!clean || barTouched()) return
                        barKept = b; barLook = lookNow(HomeActivity.current); barPure = false
                        main.removeCallbacks(barDrop); main.postDelayed(barDrop, BAR_KEEP_MS)
                        if (b != null) main.postDelayed({ if (barKept === b) trimBar(b) }, CUT_MS)
                    }
                }
                override fun onFailure(code: Int) {
                    // Dos imágenes muy seguidas: el sistema no da otra. Sin ella, por el hueco de la barra se veía la app que ya está debajo.
                    val s = stage
                    if (me == gesture && covering && s != null && s.bar == null) { s.born = SystemClock.uptimeMillis() - BAR_WAIT_MS; s.invalidate() }
                }
            })
        } catch (_: Throwable) { }
    }

    /**
     * La primera app que se abría tras arrancar el launcher esperaba a que la GPU preparase el dibujo de esta ventana (medido: 98 ms con
     * todo parado) y luego crecía de golpe. Se hace antes, con el escritorio quieto y en una ventana del todo transparente.
     */
    private fun warmStage(home: HomeActivity): Boolean {
        if (stage != null || idle != null || tracker != null || covering) return false
        val v = Stage(this)
        v.dry = true; v.source = home.homeRoot
        val p = params(MATCH_PARENT, WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED)
        p.title = "Hwalux escenario"; p.alpha = 0f
        try { wm.addView(v, p) } catch (_: Throwable) { return false }
        main.postDelayed({ v.source = null; try { wm.removeViewImmediate(v) } catch (_: Throwable) { } }, 300L)
        return true
    }

    /** Ya al bajar el dedo, vacío: crear una ventana cuesta más de un cuadro. */
    private fun openStage() {
        volume?.moved(); quicken(true)
        if (stage != null || HomeActivity.current == null) return
        idle?.let { idle = null; it.removeCallbacks(dropIdle); it.alpha = 1f; stage = it; return }
        val v = Stage(this)
        val p = params(MATCH_PARENT, WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED)
        p.title = "Hwalux escenario"
        try { wm.addView(v, p); stage = v } catch (_: Throwable) { }
    }

    /** Cuándo pintó el escritorio por primera vez, y desde cuándo espera el escenario a que el sistema acabe de meterlo (0, no espera). */
    private var drawnAt = 0L
    private var leaveAt = 0L
    /** El escritorio ya está pintado debajo: quitar el escenario, pero no mientras el sistema aún lo está deslizando. */
    private fun leaveHome(me: Int) {
        val home = HomeActivity.current; val s = stage
        val now = SystemClock.uptimeMillis()
        if (home != null && s != null && home.inFront && !home.entered && now - drawnAt < home.ENTER_MAX_MS) {
            if (leaveAt == 0L) { leaveAt = now; s.postDelayed({ if (me == gesture && leaveAt != 0L) leaveHome(me) }, home.ENTER_MAX_MS - (now - drawnAt)) }
            return
        }
        // La barra de estado de verdad aún está volviendo: quitar ahora la copia era verla apagarse y encenderse.
        if (home != null && s != null && barWait(home)) {
            if (leaveAt == 0L) { leaveAt = now; s.postDelayed({ if (me == gesture && leaveAt != 0L) leaveHome(me) }, max(16L, BAR_BACK_MS + 10L - (now - drawnAt))) }
            return
        }
        // La de verdad puede traer otros iconos (uno de cámara en uso, un aviso nuevo): se deja acabar el fundido de una a otra.
        val hand = if (s == null || s.trueBar == 0L) 0L else s.trueBar + HAND_MS.toLong() - now
        if (hand > 0L) { s?.postDelayed({ if (me == gesture) leaveHome(me) }, hand); return }
        // Lo que tarda la ventana de debajo en ponerse al día antes de verse.
        if (leaveAt != 0L && s != null) { leaveAt = 0L; s.postDelayed({ if (me == gesture) leaveHome(me) }, CATCH_UP_MS); return }
        android.util.Log.i("Hwalux", "relevo: ${now - drawnAt} ms, entró=${home?.entered}")
        gesture++; leading = false; early = false; behind = false; dropped = false; homeward = false; regret = false
        closeStage()
    }

    /**
     * Si la app escondía la barra de estado (la cámara, un juego), el sistema la devuelve fundiéndola durante unas tres décimas, y empieza
     * cuando el escritorio ya está delante.
     */
    private fun barWait(home: HomeActivity): Boolean =
        home.inFront && SystemClock.uptimeMillis() - drawnAt < BAR_BACK_MS && (home.barComing || barHidden && !home.barCame)

    private fun closeStage() {
        leaveAt = 0L
        // Sin escenario que la tape, la ventana de la app quedaría por encima del escritorio.
        HomeActivity.current?.endLive() ?: NativeOpen.arrived()
        shot = null; caught = null; waitingRecents = false; covering = false; passing = false; solid = false
        quicken(false)
        val s = stage ?: return
        stage = null
        fade?.cancel()
        s.forgetDesk()
        s.forgetInk(); s.source = null; s.swipe = null; s.rest = 1f; s.blank = false; s.hint = 0f; s.hintOn = false; s.solid = false; s.cover = null; s.first = null; s.bar = null; s.homeBar = null; s.trueBar = 0L; lifted = null; s.roll(false)
        dropIdle.run()
        idle = s; s.postDelayed(dropIdle, IDLE_MS)
    }

    /**
     * El escenario que acaba de servir: vacío y transparente. Quitar una ventana de accesibilidad
     * mientras otra app se cierra deja el hilo parado hasta 50 ms (la cámara), justo a mitad de la
     * animación: se quita cuando ya no se mueve nada, o sirve para el gesto siguiente.
     */
    private var idle: Stage? = null
    private val dropIdle = Runnable { dropIdleStage() }
    private fun dropIdleStage() {
        val s = idle ?: return
        idle = null
        s.removeCallbacks(dropIdle)
        try { wm.removeViewImmediate(s) } catch (_: Throwable) { }
    }

    /** Deja todo como si no hubiera gesto. */
    private fun abort() {
        gesture++
        if (real) { real = false; realHeld = false; NativeOpen.letGo() }
        veil?.cancel(); veil = null; inZone = false
        sliding = false; slideWait = null; slideTo = null; slideSpring.cancel()
        early = false; behind = false; dropped = false; homeward = false; regret = false
        if (homeLifting || homeLeaving) { homeLifting = false; homeLeaving = false; HomeActivity.current?.liftHome(0f) }
        homeBehind = false; homeRegret = false
        if (waiting != null) { waiting = null; goHomeSurely() }
        if (waitingCard) { waitingCard = false; performGlobalAction(GLOBAL_ACTION_RECENTS) }
        // También con el escritorio ya delante: si el sistema fue al inicio por su cuenta, la imagen de la app se quedaba puesta.
        if (leading) { leading = false; HomeActivity.current?.let { if (it.inFront && !kept && !NativeOpen.holding) it.dropToHome() else it.dropApp() } }
        kept = false; handing = false; parked = null
        closeStage()
    }

    /** La vista de recientes ya se ha abierto antes: la primera vez centra la app de la que se viene; después, la anterior. */
    private var recentsMade = false
    private var waitingRecents = false
    private fun recentsShown() {
        if (!waitingRecents) return
        waitingRecents = false
        // Con un gesto rápido las recientes están listas antes que la ventana en su tarjeta: sin esperarla, aparecían de golpe.
        val since = SystemClock.uptimeMillis() - cardAt
        later(maxOf(RECENTS_SETTLE_MS, CARD_MS - since)) { leaveForRecents() }
    }

    private var fade: Timeline? = null
    private fun leaveForRecents() {
        val s = stage ?: return
        val me = gesture
        lasts.values.forEach { it.asLeft = false }
        // Primero se va el escritorio y queda la ventana, ya encima de su tarjeta; después, ella.
        HomeActivity.current?.setApart(true)
        fade?.cancel()
        fade = Timeline { t, end ->
            if (me != gesture) return@Timeline
            s.rest = (1f - t / 0.16f).coerceIn(0f, 1f)
            s.alpha = 1f - ((t - 0.15f) / 0.09f).coerceIn(0f, 1f)
            if (end) abort()
        }.also { it.start(0.25f, 1f) }
    }

    private fun goHome() {
        android.util.Log.i("Hwalux", "inicio con la animación del teléfono: delante=${HomeActivity.current?.inFront} yéndose=${HomeActivity.current?.goingAway} casa=${HomeActivity.current?.isHome} app=$front")
        performGlobalAction(GLOBAL_ACTION_HOME)
    }

    private val homeAsk by lazy { java.util.concurrent.Executors.newSingleThreadExecutor() }

    /**
     * Al escritorio sin que el sistema lo meta deslizándolo, cosa que la orden general de ir a Inicio no permite pedir: con el gesto
     * ya se ve a la app volver a su icono, y ese deslizamiento asomaba al quitar el escenario.
     */
    private fun goHomeStill(): Boolean {
        val home = HomeActivity.current ?: return false
        if (!home.isHome || getSystemService(android.app.KeyguardManager::class.java).isKeyguardLocked) return false
        // Fuera del hilo que dibuja: el sistema tarda en contestar, y la ventana ya está volviendo a su icono.
        homeAsk.execute {
            try {
                startActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME).setPackage(packageName)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION))
            } catch (_: Throwable) { goHome() }
        }
        return true
    }

    /** Con Shizuku: la ventana de la app sigue viva, por debajo del escenario, hasta que es su icono. */
    private fun goHomeLive(): Boolean {
        val home = HomeActivity.current ?: return false; val pkg = front ?: return false
        // Con impulso se mueve cien píxeles por cuadro, y la de verdad solo llegaba a verse unos pocos: ponerla y quitarla era un destello.
        val brisk = flew || thrown > GENTLE_DP * resources.displayMetrics.density
        android.util.Log.i("Hwalux", "soltada a ${thrown.toInt()} px/s${if (flew) ", al vuelo" else ""}${if (brisk) ", con su imagen" else ""}")
        if (brisk) return false
        if (!leading || early || real || pkg == packageName || resources.configuration.orientation != Configuration.ORIENTATION_PORTRAIT) return false
        if (getSystemService(android.app.KeyguardManager::class.java).isKeyguardLocked) return false
        return home.leaveLive(pkg) { if (!goHomeStill()) goHome() }
    }

    /** Al inicio desde una app, y si el sistema no llega a llevarnos (la cámara a medio cerrar), otra vez. */
    private fun goHomeSurely() {
        // Con el teclado fuera, la imagen lo lleva dentro y la app vuelve sin él: al fundirse se veían las dos cosas a la vez.
        lasts[front]?.let { it.asLeft = !typing; it.by = Relay.of(front) }
        if (!goHomeLive() && !goHomeStill()) goHome()
        checkHome()
    }
    private fun checkHome() {
        val from = front; val since = SystemClock.uptimeMillis()
        strip?.postDelayed({
            val home = HomeActivity.current ?: return@postDelayed
            // Si desde entonces se abrió otra cosa, sí llegó: cerrando deprisa, el escritorio ya estaba delante al soltar y no cuenta como recién mostrado.
            if (home.inFront || home.shownSince(since) || home.openedSince(since) || front != from || waiting != null || tracker != null) return@postDelayed
            home.note("no llegó")
            // La orden general de ir a Inicio entra de lado, con la animación del teléfono: solo si no queda otra.
            if (!goHomeStill()) goHome()
        }, HOME_AGAIN_MS)
    }

    companion object {
        internal const val EMUI_LAUNCHER = "com.huawei.android.launcher"
        /** Estaba encendido y nadie lo apagó: si el teléfono lo apaga, el escritorio avisa. */
        const val EXPECTED = "service_expected"
        /** El gesto de abajo lo recoge Hwalux ahora mismo: la barra no hace falta para nada en el escritorio. */
        fun leads(ctx: Context) = instance != null && gestureOn(ctx) && !buttons(ctx)

        /** La pantalla de EMUI donde se deja a una app seguir en marcha («Inicio de aplicaciones»); si no está, la información de la app. */
        fun openLaunchManager(ctx: Context) {
            for (c in LAUNCH_MANAGER) try { ctx.startActivity(Intent().setComponent(ComponentName("com.huawei.systemmanager", c)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); return } catch (_: Throwable) { }
            try { ctx.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, android.net.Uri.fromParts("package", ctx.packageName, null)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } catch (_: Throwable) { }
        }
        private val LAUNCH_MANAGER = arrayOf("com.huawei.systemmanager.startupmgr.ui.StartupNormalAppListActivity", "com.huawei.systemmanager.appcontrol.activity.StartupAppControlActivity")
        /** En recientes: la barra y un poco más, sin llegar a las tarjetas ni a la papelera. */
        private const val RECENTS_DP = 40f
        /** Sobre una app: la misma zona en la que EMUI reconoce el gesto. */
        private const val APP_DP = 22f
        /** Lo que EMUI reserva en cada esquina de abajo para el asistente (medido: 140 px a 3,5). */
        private const val CORNER_DP = 40f
        /** Ir al inicio con un gesto normal también pasa un instante por esa vista. */
        private const val BROWSING_MS = 500L
        /** Tiempo con el dedo quieto para ir a recientes, y recorrido mínimo (parte de la pantalla). */
        private const val REST_MS = 90L
        /** Al abrir una app: lo más que se espera al escenario para pedirla, lo más que puede durar y lo que tardan en irse los iconos de arriba. */
        private const val COVER_WAIT_MS = 60L
        private const val SHEET_IN_MS = 120L
        private const val SHEET_OUT_MS = 170L
        private const val SHEET_REST_MS = 40L
        private const val SHEET_MAX_MS = 1500L

        /** Cuánto anima el sistema el cambio entre pantallas; 0 si está apagado. */
        fun moves(ctx: Context): Float = try { Settings.Global.getFloat(ctx.contentResolver, Settings.Global.TRANSITION_ANIMATION_SCALE, 1f) } catch (_: Throwable) { 1f }
        /**
         * Lo que tarda una pantalla que el sistema mete de lado en estar casi en su sitio. En EMUI 16 dura 0,51 s, y a los 0,38 le quedan
         * unos 50 px, que ya no se notan bajo lo que se desvanece encima. No hace caso de que se le pida abrirla sin animación.
         */
        fun slideMs(ctx: Context): Long = (380f * moves(ctx).coerceIn(0f, 2f)).toLong()

        /** La app que ha estado delante después de [t], con el teléfono desbloqueado; null si ninguna. */
        fun appSince(t: Long): String? = instance?.let { if (it.frontSeen > t) it.front else null }

        /** Abre con [send] lo de [pkg] sin que se vean los pasos del sistema. False si no hace falta o no se puede: entonces, sin más. */
        fun openCovered(pkg: String?, icon: android.graphics.drawable.Drawable? = null, send: () -> Unit): Boolean {
            val s = instance ?: return false
            if (moves(s) <= 0f || pkg == null) return false
            val home = HomeActivity.current
            return s.raiseSheet(home?.windowColor(pkg) ?: if (Prefs.isDark(s)) 0xFF121316.toInt() else android.graphics.Color.WHITE, when (val own: Any? = home?.iconOf(pkg, null)) {
                is Bitmap -> android.graphics.drawable.BitmapDrawable(s.resources, own)
                is android.graphics.drawable.Drawable -> own
                else -> icon
            }, send)
        }

        private const val COVER_MAX_MS = 1500L
        private const val BAR_ASK_FROM_MS = 50L
        private const val BAR_ASK_MS = 250L
        private const val ICONS_MS = 60f
        /** Lo que se espera a la imagen de la barra de estado: antes de esto la app nunca ha llegado a verse. */
        private const val BAR_WAIT_MS = 80L
        /** Lo más que se espera a que vuelva la barra de estado. */
        private const val BAR_BACK_MS = 600L
        /** Cuánto vale la barra guardada antes de volver a mirarla: pueden llegar avisos. */
        private const val SIGHT_MS = 12_000L
        /** Cuándo se recortan sus iconos: pasada ya la apertura. */
        private const val CUT_MS = 480L
        /** El fundido de la copia a la barra de verdad. */
        private const val HAND_MS = 170f
        fun sightBar(home: HomeActivity) { instance?.sightBar(home) }
        private const val REST_MIN = 0.08f
        /** Con menos recorrido que esto y sin impulso, la app se queda. */
        private const val STAY = 0.045f
        private const val FLING_DP = 260f
        /** Por debajo de esta velocidad, y a partir de este recorrido, el dedo está frenando para ver las recientes. */
        private const val SLOW_DP = 340f
        private const val SLOW_FROM = 0.12f
        private const val SLOW_MS = 120L
        private const val SLOW_SURE_MS = 32L
        /** Sobre una app, el impulso hacia arriba que basta para salir aunque el recorrido sea corto. */
        private const val FLICK_DP = 150f
        /** Por debajo de esto se suelta con calma: ver [goHomeLive]. */
        private const val GENTLE_DP = 500f
        /** Desde el escritorio, el impulso hacia arriba que no va a las recientes; y lo que tarda el escritorio en irse. */
        private const val HOME_FLING_DP = 900f
        private const val HOME_FADE_S = 0.18f
        /** Al quedarse este rato en una app, pasa a ser la más reciente. */
        private const val TRAIL_MS = 4000L
        /** Cuántas imágenes de apps se conservan, y cuánto rato. */
        private const val LASTS = 4
        private const val LAST_MS = 30L * 60000L
        private const val RECENTS_WAIT_MS = 700L
        private const val REAL_MAX_MS = 1400L
        private const val FLOAT_AT = 0.2f
        private const val FLOAT_FLY_MS = 320L
        private const val FLOAT_IN_MS = 380L
        private const val FLOAT_MAX_MS = 1600L
        private const val RECENTS_SETTLE_MS = 180L
        /** Lo que tarda la ventana en llegar a su tarjeta. */
        private const val CARD_MS = 320L
        /** Lo mismo con las recientes ya puestas, y lo que tarda el escritorio en descubrirlas o en volver. */
        private const val CARD_EARLY_MS = 250L
        private const val REVEAL_S = 0.2f
        private const val UNREVEAL_S = 0.12f
        private const val SHOT_AGAIN_MS = 120L
        /**
         * El escenario sigue un poco más con el escritorio ya pintado: el sistema puede tardar varios cuadros en
         * enseñarlo, y en ese hueco se veía la app que se va, que la cámara deja en negro.
         */
        private const val OVERLAP_MS = 220L
        private const val CATCH_UP_MS = 50L
        private const val HOME_AGAIN_MS = 700L
        /** Lo más que se espera a que el escritorio se aparte al devolver la app. */
        private const val HAND_BACK_MS = 260L
        private const val SHOT_WAIT_MS = 160L
        private const val HOME_WAIT_MS = 1200L
        /** Lo que dura la vuelta al inicio, y un poco más. */
        private const val IDLE_MS = 1000L

        private var instance: RecentsGesture? = null
        internal val bannerHost get() = instance
        private var shownAt = 0L

        /** Se estaba mirando la vista de recientes, no solo de paso hacia el inicio. */
        val browsing: Boolean get() = shownAt != 0L && SystemClock.uptimeMillis() - shownAt > BROWSING_MS

        /** El escritorio ya está delante. Si viene del gesto ([moving]), la franja se quita al terminar la animación. */
        fun homeShown(moving: Boolean) {
            val s = instance ?: return
            if (NativeOpen.holding || NativeOpen.returning || s.handing) { s.heldShown = true; return }
            val v = s.strip
            // Desde el escritorio el gesto también es de Hwalux: la franja pasa a ser la suya.
            if (!moving || v == null) s.show(false)
            else v.postDelayed({ if (s.strip === v && HomeActivity.current?.inFront == true) s.show(false) }, IDLE_MS)
        }

        /** Las últimas apps por las que se pasó, de la más reciente a la más antigua, por la entrada que se usó. Vacía sin el servicio. */
        fun recent(): List<ComponentName> = instance?.let { s -> s.trail.filter { it != s.packageName && s.alive(it) }.mapNotNull { s.doors[it] } } ?: emptyList()

        /** Abre las recientes, si el servicio está encendido. */
        fun openRecents(): Boolean = instance?.let { (it.stage == null || it.homeLeaving) && it.performGlobalAction(GLOBAL_ACTION_RECENTS) } ?: false

        /** Prepara el escenario antes de que haga falta; false si ahora no se puede. */
        fun warm(home: HomeActivity): Boolean = instance?.warmStage(home) ?: false

        /** Cómo se dejó esta app hace un momento, o null. */
        fun leftAs(door: ComponentName): Bitmap? = instance?.leftAs(door)

        /** Abre una app con el escenario por encima; false si no se puede (sin el servicio, o con un gesto en marcha). */
        fun cover(home: HomeActivity, ready: Runnable, slides: Boolean = false): Boolean = instance?.coverOpen(home, ready, slides) ?: false
        /** De vuelta de una app sin gesto: lo mismo, con la ventana volviendo a su icono. */
        /** Con [soft], sin ventana que recoger (una llamada, unos ajustes): el escritorio aparece fundiéndose en vez de entrar de lado. */
        fun coverBack(home: HomeActivity, soft: Boolean = false): Boolean {
            val s = instance ?: return false
            if (!s.coverReturn(home)) return false
            val v = s.stage; val me = s.gesture
            if (soft && v != null) {
                v.alpha = 0f
                s.fade?.cancel()
                s.fade = Timeline { t, _ -> if (me == s.gesture) v.alpha = (t / 0.12f).coerceIn(0f, 1f) }.also { it.start(0.13f, 1f) }
            }
            return true
        }
        /** Se está abriendo lo de un aviso, con la lámina puesta. */
        val openingNotice: Boolean get() = instance?.sheet != null
        /** La ventana ya llena la pantalla, o se canceló. */
        fun coverDone() { instance?.let { if (it.covering && it.stage?.solid == true) { it.grown = true; it.leaveSolid() } else if (it.covering) it.opened() } }

        /** Se abre una app (o ya está): ver [quicken]. */
        fun quick(on: Boolean) { instance?.quicken(on) }
        /** Hay franja que lo pida. */
        val quickens: Boolean get() = instance?.strip != null
        /** Lo que se tarda en dejar de pedir 120 Hz: hacerlo recoloca la franja, y no debe caer con algo aún volando. */
        private const val QUICK_MS = 900L

        /** El escritorio se ha movido: el escenario, si está, lo refleja. */
        fun frame() { instance?.stage?.let { if (it.source != null) it.invalidate() } }

        /** Lo último que se abrió es de esta app: con el teléfono bloqueado, no hay una alarma ni una cámara delante. */
        val ownInFront: Boolean get() = instance?.let { it.front == null || it.front == it.packageName } ?: false

        /**
         * Qué hay de otra app a la vista encima del bloqueo, o null si nada. [lit]: cuándo se encendió la pantalla. Lo que se abrió
         * mucho antes no la encendió, así que no es una alarma ni una llamada: está debajo. Lo demás se le pregunta al sistema:
         * si su pantalla no declara que sale sobre el bloqueo, tampoco se ve. Ante la duda, se da por hecho que sí.
         */
        fun over(ctx: Context, lit: Long): String? {
            val s = instance ?: return "?"
            val c = s.overLock ?: return null
            val before = lit - s.overAt
            val shows = s.showsLocked(c)
            val cam = try { c.packageName == ctx.packageManager.resolveActivity(Intent(android.provider.MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA_SECURE), 0)?.activityInfo?.packageName } catch (_: Throwable) { true }
            android.util.Log.i("Hwalux", "encima del bloqueo: ${c.flattenToShortString()} antes=$before declara=$shows cámara=$cam")
            return if (cam || shows) c.packageName else if (before > 1500L || Badges.connected) null else c.packageName
        }
        /** Se fue a Inicio: el aviso de ventana llega después. */
        fun wentHome() { instance?.seen = null }
        /** Lo último que se vio era de [pkg], que ya ha terminado, o de Hwalux: no queda nada encima. */
        fun leftBy(pkg: String): Boolean {
            val s = instance ?: return false
            if (s.seen != null && s.seen?.packageName != pkg) return false
            s.seen = null
            return true
        }

        /**
         * La llamada en curso no es lo que hay delante: lo último que se vio es Hwalux, u otra app que no lleva la llamada. Si no se
         * sabe quién la lleva, se da por hecho que es la de delante, que podría estar a la vista sobre el bloqueo.
         */
        val callBehind: Boolean get() {
            val s = instance ?: return false
            val c = s.seen ?: return true
            val who = LockNotices.callers()
            return who.isNotEmpty() && c.packageName !in who
        }
        /** ActivityInfo.FLAG_SHOW_WHEN_LOCKED, que no es pública. */
        private const val SHOW_WHEN_LOCKED = 0x800000

        /** Se va a las recientes desde el escritorio, o ya están debajo del escenario. */
        val homeAway: Boolean get() = instance?.let { it.homeLeaving || it.homeBehind } ?: false

        /** El escenario tapa la pantalla con el escritorio entero. */
        val onTop: Boolean get() = instance?.stage?.let { it.source != null && it.rest >= 1f && it.isAttachedToWindow } ?: false

        /** El escritorio ya se dibuja en su sitio: el escenario sobra. */
        fun homeDrawn() {
            val s = instance ?: return
            if (NativeOpen.holding || NativeOpen.returning || s.handing) { s.heldDrawn = true; return }
            val me = s.gesture
            if (s.homeward) HomeActivity.current?.setApart(false)
            s.drawnAt = SystemClock.uptimeMillis(); s.leaveAt = 0L
            // Dentro de la app han podido cambiar los iconos: en el próximo toque se miran otra vez.
            s.barTaken = 0L
            if (s.stage != null && s.tracker == null) s.passing = true
            showBar()
            s.stage?.postDelayed({ if (me == s.gesture) s.leaveHome(me) }, OVERLAP_MS)
        }
        /** El sistema ya no mueve el escritorio. */
        /** El escritorio, debajo, se ha vuelto a dibujar tras su espera. */
        fun homeFresh() = showBar()
        /** Deja ver la barra de estado de verdad: con el escritorio en su sitio y su franja al día. Antes asomaba la app que volvía, a medio camino. */
        private fun showBar() {
            val h = HomeActivity.current ?: return
            if (h.entered && h.barCurrent && instance?.barWait(h) != true) instance?.stage?.let { if (it.trueBar == 0L) { it.trueBar = SystemClock.uptimeMillis(); it.invalidate() } }
        }
        /** La barra de estado ya está entera. */
        fun barArrived() { showBar(); instance?.let { if (it.leaveAt != 0L) it.leaveHome(it.gesture) } }
        fun homeEntered() { showBar(); instance?.let { if (it.leaveAt != 0L) it.leaveHome(it.gesture) } }

        /** Huawei: 1 con gestos, 0 con los tres botones. Si no se puede saber, se supone que hay gestos. */
        private const val NAV_KEY = "secure_gesture_navigation"
        fun buttons(ctx: Context): Boolean = try { Settings.Secure.getInt(ctx.contentResolver, NAV_KEY, 1) == 0 } catch (_: Throwable) { false }

        fun gestureOn(ctx: Context) = Edition.huawei && ctx.getSharedPreferences(HomeSettings.FILE, Context.MODE_PRIVATE).getBoolean("recents_gesture", true)

        fun isOn(ctx: Context): Boolean = ctx.getSystemService(AccessibilityManager::class.java)
            .getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK)
            .any { it.resolveInfo.serviceInfo.let { s -> s.packageName == ctx.packageName && s.name == RecentsGesture::class.java.name } }

        /** El doble toque en un hueco del escritorio bloquea la pantalla. */
        fun tapLock(ctx: Context) = ctx.getSharedPreferences(HomeSettings.FILE, Context.MODE_PRIVATE).getBoolean("tap_lock", false)

        /** Algo más que el gesto necesita el servicio. */
        private fun others(ctx: Context) = tapLock(ctx) || LockActivity.wanted(ctx) || islandOn(ctx) || Shade.wanted(ctx) || VolumeKeys.wanted(ctx) || TurnButton.wanted(ctx) || Banners.wanted(ctx)

        /** La cápsula de música está pedida. */
        fun islandOn(ctx: Context) = ctx.getSharedPreferences(HomeSettings.FILE, Context.MODE_PRIVATE).getBoolean("music_island", false)
        /** Se encendió o apagó en los ajustes: con el servicio en marcha, se pone o se quita ya. */
        /** Abre el panel de avisos de Hwalux; false si está apagado o ahora no puede salir. */
        fun openShade(): Boolean = instance?.shade?.summon() ?: false
        /** Un dedo sobre la cápsula de música; true si está bajando el panel. */
        fun lendShade(e: MotionEvent): Boolean = instance?.shade?.lend(e) ?: false
        fun shadeChanged(ctx: Context) { instance?.let { it.shadeSet(it.serving && Shade.wanted(ctx)); it.shade?.renew() } }
        fun volumeChanged(ctx: Context) { instance?.let { it.volumeSet(it.serving && VolumeKeys.wanted(ctx)) } }
        /** El escritorio asoma: ya no se pide la pantalla de lado. */
        fun turnDone() { instance?.turner?.giveBack() }
        fun turnChanged(ctx: Context) { instance?.let { it.turnSet(it.serving && TurnButton.wanted(ctx)) } }
        fun islandChanged(ctx: Context) { instance?.let { it.islandSet(it.serving && islandOn(ctx)) } }
        /** Lo pregunta el bloqueo antes de salir. */
        val serves: Boolean get() = instance?.serving == true
        /** El escritorio está delante: puede que acaben de elegirlo. */
        fun homeShown() { instance?.let { if (!it.serving) it.fit() } }
        /** Cambió su forma: se quita y se vuelve a poner con la nueva. */
        fun islandRestyle(ctx: Context) { instance?.let { it.islandSet(false); it.islandSet(it.serving && islandOn(ctx)) } }
        /** Cambió su posición o su tamaño: se recoloca en su sitio. */
        fun islandPlace() { instance?.island?.restyle() }

        /** [to]: quién recibe lo que pase en el borde de abajo; null lo devuelve al sistema. */
        fun edge(to: View?) { instance?.lockEdge(to) }
        /** Se abre la cámara desde el reloj del bloqueo, que se veía así. */
        fun cameraOpened(shot: Bitmap?) { instance?.camOpened(shot) }
        /** El reloj vuelve a estar a la vista (o ya no hace falta). */
        fun cameraClosed() { instance?.camGone() }

        /** El servicio se apaga a sí mismo: es lo único que Android le deja sin permisos. Encenderlo le toca a la persona. */
        fun restNow(): Boolean = instance?.let { it.disableSelf(); true } ?: false

        /** Se puede bloquear: el servicio está en marcha. */
        val canLock: Boolean get() = instance != null
        fun lock(): Boolean = instance?.performGlobalAction(GLOBAL_ACTION_LOCK_SCREEN) ?: false
        val available: Boolean get() = instance != null

        /**
         * Una de las dos funciones se apagó. Si la otra sigue en uso el servicio se queda; si no, se apaga solo
         * (encenderlo solo puede hacerlo la persona, en Accesibilidad).
         */
        fun turnOff(ctx: Context) {
            val s = instance
            when {
                s == null -> openSettings(ctx)
                gestureOn(ctx) -> Unit
                others(ctx) -> s.stepDown()
                else -> s.disableSelf()
            }
        }

        fun openSettings(ctx: Context) {
            val me = ComponentName(ctx, RecentsGesture::class.java).flattenToString()
            val args = android.os.Bundle().apply { putString(":settings:fragment_args_key", me) }
            ctx.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
                .putExtra(":settings:fragment_args_key", me).putExtra(":settings:show_fragment_args", args))
        }
    }
}

/**
 * La hora y los iconos de la barra de estado de una app, separados de su fondo: este se estima en cada columna con la primera y la última
 * fila, donde nunca hay iconos. Lo hace la tarjeta gráfica al dibujar, sin copiar la imagen ni esperar.
 */
private const val INK = """
    uniform shader pic; uniform float k; uniform float bar; uniform float4 pill;
    half most(half3 v) { return max(v.r, max(v.g, v.b)); }
    half4 main(float2 p) {
        float2 q = p * k;
        if (q.x > pill.x && q.x < pill.z && q.y < pill.w) return half4(0.0);
        float v = clamp(q.y / bar, 0.0, 1.0);
        half3 c = pic.eval(q).rgb;
        half3 b = mix(pic.eval(float2(q.x, 2.0)).rgb, pic.eval(float2(q.x, bar - 2.0)).rgb, half(v * v * (3.0 - 2.0 * v)));
        half far = most(abs(c - b));
        if (far < 0.03) return half4(0.0);
        half tone = dot(b, half3(0.299, 0.587, 0.114)) < 0.55 ? 1.0 : 0.0;
        half3 w = half3(tone) - b;
        half a = clamp(dot(c - b, w) / max(dot(w, w), 0.05), 0.0, 1.0);
        half s = smoothstep(0.03, 0.2, far);
        // Los de color no van del fondo al blanco o al negro: se quedan con el suyo.
        return mix(half4(half3(tone * a), a), half4(c * s, s), smoothstep(0.05, 0.18, most(abs(b + w * a - c))));
    }"""
