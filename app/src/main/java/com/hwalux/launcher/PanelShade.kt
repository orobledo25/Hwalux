package com.hwalux.launcher

import android.accessibilityservice.AccessibilityService
import android.annotation.SuppressLint
import android.app.Activity
import android.app.ActivityOptions
import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowInsets
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.OverScroller
import android.widget.TextView
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.max

/**
 * EXPERIMENTAL, apagado de serie: panel de avisos con el cristal del bloqueo. Vive dentro del servicio de accesibilidad de Hwalux.
 *
 * El panel del sistema no se puede quitar ni redibujar. Lo que se hace es llegar antes: una franja invisible sobre la parte izquierda
 * de la barra de estado, por encima de ella, se queda con el gesto de bajar y abre este. La derecha abre los controles de Hwalux o, si se
 * prefiere ([RIGHT] apagado), queda libre para los de Huawei. Sin la franja (bloqueo, horizontal, pantalla completa) todo es como siempre.
 */
class Shade(private val svc: AccessibilityService) : ContextWrapper(svc) {
    private val wm by lazy { getSystemService(WindowManager::class.java) }
    private val km by lazy { getSystemService(KeyguardManager::class.java) }
    private val main = Handler(Looper.getMainLooper())
    private var strip: Strip? = null
    private var shade: ShadeView? = null
    private var full = false
    private var turn = 0

    private val watch = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            // Con el bloqueo delante los avisos los enseña el reloj, con sus reglas de privacidad.
            if (i.action == Intent.ACTION_SCREEN_OFF) Levels.giveBack(this@Shade)
            if (i.action != Intent.ACTION_USER_PRESENT && i.action != Intent.ACTION_SCREEN_ON) drop()
            place()
        }
    }

    fun start() {
        Badges.ensureConnected(this)
        val v = Strip(this); strip = v
        try { wm.addView(v, stripParams()) } catch (t: Throwable) { Log.w(TAG, "Sin franja", t); strip = null; return }
        val f = IntentFilter().apply { addAction(Intent.ACTION_SCREEN_OFF); addAction(Intent.ACTION_SCREEN_ON); addAction(Intent.ACTION_USER_PRESENT); addAction(Intent.ACTION_CLOSE_SYSTEM_DIALOGS) }
        registerReceiver(watch, f, Context.RECEIVER_EXPORTED)
        BarIcons.liveListener = Runnable { place() }
        try { audio.addOnModeChangedListener(mainExecutor, calls) } catch (_: Throwable) { }
        calls.onModeChanged(audio.mode)
        Log.i(TAG, "franja puesta, desenfoque entre ventanas=${wm.isCrossWindowBlurEnabled}, sdk=${Build.VERSION.SDK_INT}")
    }

    /**
     * Con una llamada del teléfono, él pone su píldora en la barra de estado y hay que poder tocarla: la franja se aparta mientras dura. Una
     * ventana no puede dejar pasar un toque a la de debajo sin pedir permiso para hacer gestos, y Hwalux no lo pide.
     * Las de internet (Meet, WhatsApp) duran una hora y no llevan esa píldora: apartarse dejaba sin panel toda la reunión. Ahí la franja sigue
     * entera, y un toque sin bajar el dedo vuelve a la llamada ([back]).
     */
    private val audio by lazy { getSystemService(android.media.AudioManager::class.java) }
    private var talking = false
    /** Se habla por una app de internet. */
    private var chat = false
    /** Un toque en la mitad izquierda, donde Android pone la marca de esas llamadas: lo mismo que haría ella. False si no hay ninguna que volver a ver. */
    private fun back(x: Float): Boolean {
        if (!chat || x > wm.currentWindowMetrics.bounds.width() * SPLIT) return false
        val go = LockNotices.callBack() ?: return false
        return try {
            val o = ActivityOptions.makeBasic()
            if (Build.VERSION.SDK_INT >= 34) o.setPendingIntentBackgroundActivityStartMode(ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED)
            go.send(this, 0, null, null, null, null, o.toBundle()); Log.i(TAG, "de vuelta a la llamada"); true
        } catch (t: Throwable) { Log.w(TAG, "No se pudo volver a la llamada", t); false }
    }
    private val calls = android.media.AudioManager.OnModeChangedListener { m ->
        val t = m == android.media.AudioManager.MODE_RINGTONE || m == android.media.AudioManager.MODE_IN_CALL
        chat = m == android.media.AudioManager.MODE_IN_COMMUNICATION
        if (t != talking) { talking = t; place() }
    }
    /** Un toque sin bajar el dedo no era para el panel: la franja se aparta un momento, por si debajo hay algo que tocar. */
    private var aside = false
    private val again = Runnable { aside = false; place() }
    private fun stepAside() { aside = true; place(); main.removeCallbacks(again); main.postDelayed(again, ASIDE_MS) }

    fun stop() {
        drop(); main.removeCallbacks(again); BarIcons.liveListener = null; Levels.giveBack(this)
        try { audio.removeOnModeChangedListener(calls) } catch (_: Throwable) { }
        strip?.let { try { wm.removeViewImmediate(it) } catch (_: Throwable) { } }; strip = null
        try { unregisterReceiver(watch) } catch (_: Throwable) { }
    }
    /** Solo el nombre de la ventana que se abre: así se sabe cuándo la pantalla del aviso ya está debajo. */
    fun event(e: AccessibilityEvent) {
        val pkg = e.packageName?.toString() ?: return
        if (pkg == "com.android.systemui") {
            val what = e.contentChangeTypes
            if (what and AccessibilityEvent.CONTENT_CHANGE_TYPE_PANE_APPEARED != 0) { theirs = true; sent = false; if (shade != null) tuck() }
            else if (what and AccessibilityEvent.CONTENT_CHANGE_TYPE_PANE_DISAPPEARED != 0) { theirs = false; shade?.let { if (it.steady) focus(it, true) } }
        }
        if (pkg == packageName || pkg == "com.android.systemui") return
        val n = opening
        if (n == null) { front = pkg; return }
        if (pkg != n.pkg && pkg == front) return
        val cls = e.className?.toString().orEmpty()
        Log.i(TAG, "abierta ${cls.substringAfterLast('.')} a los ${SystemClock.uptimeMillis() - openedAt} ms")
        front = pkg; opening = null; shade?.arrived(floats(pkg, cls))
    }
    private var front = ""
    private var opening: LockAlert? = null
    private var openedAt = 0L
    /** Una pantalla que no ocupa todo (un cuadro de diálogo): la tarjeta no debe hacerse pantalla completa. */
    private fun floats(pkg: String, cls: String): Boolean = try {
        val res = packageManager.getActivityInfo(android.content.ComponentName(pkg, cls), 0).themeResource
        val t = createPackageContext(pkg, 0).resources.newTheme().apply { applyStyle(res, true) }
        val a = t.obtainStyledAttributes(intArrayOf(android.R.attr.windowIsTranslucent, android.R.attr.windowIsFloating))
        (a.getBoolean(0, false) || a.getBoolean(1, false)).also { a.recycle() }
    } catch (_: Throwable) { false }

    private fun params(w: Int, h: Int, flags: Int, name: String) = WindowManager.LayoutParams(w, h, WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
        flags or WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED, PixelFormat.TRANSLUCENT).apply {
        gravity = Gravity.TOP or Gravity.START; fitInsetsTypes = 0
        layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
        setTitle(name)
    }

    /**
     * Android da a su barra de estado cualquier dedo que baje deprisa desde arriba, y con él se abre el panel de Huawei debajo del nuestro.
     * No lo hace si la ventana con el foco declara que ese gesto enseña las barras: por eso la franja coge el foco mientras se la toca.
     */
    private fun ownsEdge(v: View) { v.windowInsetsController?.systemBarsBehavior = android.view.WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE }
    private var held = false
    private fun hold(on: Boolean) { if (held != on) { held = on; place() } }

    /**
     * Hasta donde Huawei deja de abrir avisos y empieza con sus controles: el 55 % del ancho, medido, pasada la cámara. Acababa antes de
     * ella, y quien bajaba el dedo por el centro se encontraba con el panel de Huawei.
     */
    private fun stripParams(): WindowManager.LayoutParams {
        val m = wm.currentWindowMetrics; val d = resources.displayMetrics.density
        // Con una llamada o una píldora del teléfono en la barra, la izquierda es suya; la derecha sigue siendo de los controles.
        val pill = talking || BarIcons.live; val right = rights(this)
        val from = if (pill) m.bounds.width() * FREE else 0f
        val w = m.bounds.width() * (if (right) 1f else SPLIT) - from
        val h = m.windowInsets.getInsetsIgnoringVisibility(WindowInsets.Type.statusBars()).top.coerceAtLeast((24f * d).toInt())
        val on = !km.isKeyguardLocked && !full && !aside && (!pill || right) && resources.configuration.orientation == Configuration.ORIENTATION_PORTRAIT
        return params(w.toInt().coerceAtLeast(1), h, (if (held && on) 0 else WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE) or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
            (if (on) 0 else WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE), "Hwalux avisos franja").apply {
                x = from.toInt()
                // Aun transparente, la pantalla la mezcla en cada cuadro. Con un video apaisado sobraba, y empujaba a la tarjeta gráfica trabajo
                // que hace gratis la pantalla. Oculta del todo sigue enterándose de cuándo vuelve la barra.
                alpha = if (on) 1f else 0f
            }
    }
    /**
     * Grabando la pantalla, a la izquierda está el contador rojo de Huawei. Se le cedía toda la esquina, y quien bajaba el dedo desde ahí se
     * encontraba con el panel de Huawei. Ahora la franja es entera y un toque en el cuadro pulsa «Detener» en el aviso del grabador. Solo si
     * ese botón no viene se le deja a Huawei el cuadro, nada más.
     */
    private fun hole() {
        val v = strip ?: return; val root = v.rootSurfaceControl ?: return; val d = resources.displayMetrics.density
        val rec = BarIcons.recording != null && BarIcons.stopRecording == null && !talking && !BarIcons.live
        if (rec == holed) return
        holed = rec
        try {
            root.setTouchableRegion(if (!rec) null else android.graphics.Region(0, 0, wm.currentWindowMetrics.bounds.width(), (80f * d).toInt()).apply { op(android.graphics.Rect((STOP * d).toInt(), 0, (STOP_END * d).toInt(), (80f * d).toInt()), android.graphics.Region.Op.DIFFERENCE) })
            Log.i(TAG, if (rec) "grabando: solo se cede el cuadro de detener" else "ya no se graba: la franja, entera")
        } catch (t: Throwable) { Log.w(TAG, "No se pudo recortar la franja", t) }
    }
    private var holed = false
    /** Un toque en el cuadro de detener. */
    private fun halt(x: Float): Boolean {
        val go = BarIcons.stopRecording ?: return false; val d = resources.displayMetrics.density
        if (BarIcons.recording == null || x < STOP * d || x > STOP_END * d) return false
        return try { go.send(); Log.i(TAG, "se detiene la grabación"); true } catch (t: Throwable) { Log.w(TAG, "No se pudo detener la grabación", t); false }
    }
    /** Dónde está ese cuadro, en dp, medido con el contador ya quieto. */
    private val STOP = 72f
    private val STOP_END = 108f
    /** Cambió una opción. */
    fun renew() = place()
    private fun place() { strip?.let { try { wm.updateViewLayout(it, stripParams()) } catch (_: Throwable) { } }; hole() }

    /** Botones de volumen con el panel abierto: se ven en su propia barra. */
    fun loud(v: Float, edge: Int): Boolean { val s = shade ?: return false; if (!s.steady) return false; s.loud(v, edge); return true }

    private inner class Strip(ctx: Context) : View(ctx) {
        private val d = resources.displayMetrics.density
        private var downY = 0f
        private var on = false
        /** Bajó por la derecha: se abre por los controles. */
        private var right = false
        /** El panel está puesto desde que se tocó, a la espera de que el dedo baje. */
        private var ahead = false
        private var speed: VelocityTracker? = null

        init {
            setOnApplyWindowInsetsListener { _, i ->
                val f = i.getInsetsIgnoringVisibility(WindowInsets.Type.statusBars()).top > 0 && !i.isVisible(WindowInsets.Type.statusBars())
                if (f != full) { full = f; post { place() } }
                i
            }
        }
        override fun onAttachedToWindow() { super.onAttachedToWindow(); ownsEdge(this) }
        private val was = Configuration(resources.configuration)
        override fun onConfigurationChanged(c: Configuration) {
            super.onConfigurationChanged(c)
            val what = c.diff(was); was.setTo(c)
            // Al pasar de claro a oscuro el panel se queda: se cerraba de golpe, justo al tocar «Oscuro» en sus controles.
            if (what and (ActivityInfo.CONFIG_ORIENTATION or ActivityInfo.CONFIG_SCREEN_SIZE or ActivityInfo.CONFIG_DENSITY or ActivityInfo.CONFIG_LOCALE or ActivityInfo.CONFIG_FONT_SCALE) != 0) drop() else redress()
            post { place() }
        }

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(e: MotionEvent): Boolean {
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> { hold(true); downY = e.rawY; on = false; right = e.rawX > wm.currentWindowMetrics.bounds.width() * SPLIT; speed?.recycle(); speed = VelocityTracker.obtain(); track(e)
                    // Construirlo y que Android le prepare la ventana son unos 60 ms: empezando ya, sin dibujar nada, está listo cuando el dedo se mueve.
                    ahead = shade == null; begin(right) }
                MotionEvent.ACTION_MOVE -> {
                    track(e)
                    if (!on && e.rawY - downY > 6f * d) { on = true; begin(right); shade?.asked = SystemClock.uptimeMillis() }
                    if (on) shade?.pull(e.rawY - downY)
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    // Al ver un dedo que baja deprisa desde arriba, Android nos quita el toque y se lo pasa a su barra de estado. No se
                    // puede evitar ni seguir ya al dedo: el panel termina de abrirse solo, con el impulso que llevaba.
                    val taken = e.actionMasked == MotionEvent.ACTION_CANCEL
                    if (!taken) track(e)
                    // Quitado antes del primer movimiento (un tirón muy rápido): solo puede ser alguien bajando el dedo.
                    if (taken && !on && e.eventTime - e.downTime < 500L) { on = true; begin(right) }
                    speed?.computeCurrentVelocity(1000); val v = speed?.yVelocity ?: 0f
                    if (on) { if (taken && v > -60f * d) shade?.open(v.coerceAtLeast(0f)) else shade?.letGo(v) }
                    if (on) Log.i(TAG, "suelta ${if (taken) "el sistema" else "el dedo"} a los ${e.eventTime - e.downTime} ms, v=${v.toInt()}")
                    speed?.recycle(); speed = null
                    // Si el panel no llegó a salir, el foco se devuelve igual: quedárselo cambia los colores de las barras del sistema.
                    // Solo fue un toque: se retira lo preparado, que no llegó a verse.
                    if (!on && ahead) drop()
                    ahead = false
                    if (!on || shade == null) { hold(false); if (shade == null) LockNotices.shut() }
                    if (!on && !taken && e.eventTime - e.downTime < 600L && !halt(e.rawX) && !back(e.rawX)) stepAside()
                    on = false
                }
            }
            return true
        }
        private var lentX = 0f
        private var able = false
        private var lent = false
        /**
         * Un dedo que empezó en la cápsula de música, que está encima de esta franja. True desde que baja: ya es del panel. Hasta entonces no se
         * prepara nada ni se toca el foco, porque casi siempre es un toque para abrir la música.
         */
        fun lend(e: MotionEvent): Boolean {
            if (e.actionMasked == MotionEvent.ACTION_DOWN) {
                able = !km.isKeyguardLocked && resources.configuration.orientation == Configuration.ORIENTATION_PORTRAIT
                lent = false; on = false; ahead = false; right = rights(this@Shade) && e.rawX > wm.currentWindowMetrics.bounds.width() * SPLIT; lentX = e.rawX; downY = e.rawY
                speed?.recycle(); speed = null
                if (able) { speed = VelocityTracker.obtain(); track(e) }
                return false
            }
            if (!able) return false
            if (!lent) {
                val dy = e.rawY - downY
                when (e.actionMasked) {
                    MotionEvent.ACTION_MOVE -> {
                        // El foco, con el primer paso hacia abajo: Android decide si se queda el dedo a los 50 ms.
                        if (dy > 2f * d && dy > kotlin.math.abs(e.rawX - lentX)) { hold(true); lent = dy > 6f * d }
                        if (!lent) { track(e); return false }
                    }
                    // Quitado por Android: bajaba deprisa.
                    MotionEvent.ACTION_CANCEL -> lent = true
                    else -> { hold(false); speed?.recycle(); speed = null; return false }
                }
            }
            onTouchEvent(e)
            if (e.actionMasked != MotionEvent.ACTION_MOVE) lent = false
            return true
        }

        /** La velocidad, en la pantalla y no en la franja. */
        private fun track(e: MotionEvent) { val c = MotionEvent.obtain(e); c.setLocation(e.rawX, e.rawY); speed?.addMovement(c); c.recycle() }
    }

    /**
     * Abrirlo sin pasar por la franja: al deslizar hacia abajo en el escritorio o sobre la cápsula de música. Esos dos gestos pedían
     * siempre el de Huawei, aun con este encendido. False: aquí no toca (bloqueo, horizontal), y que salga el de siempre.
     */
    fun summon(): Boolean {
        if (strip == null || km.isKeyguardLocked || resources.configuration.orientation != Configuration.ORIENTATION_PORTRAIT) return false
        begin()
        val v = shade ?: return false
        Log.i(TAG, "abierto sin la franja")
        v.asked = SystemClock.uptimeMillis(); v.open(0f)
        return true
    }

    /** El dedo de la cápsula de música: ver [Strip.lend]. */
    fun lend(e: MotionEvent): Boolean = strip?.lend(e) ?: false

    private fun begin(controls: Boolean = false) {
        // El bloqueo puede haber llegado sin que la franja se enterase: con él delante no se enseña nada.
        if (km.isKeyguardLocked) { place(); return }
        LockNotices.open()
        val old = shade
        if (old != null) { old.grab(); return }
        val me = ++turn; val t0 = SystemClock.uptimeMillis()
        val barHigh = wm.currentWindowMetrics.windowInsets.getInsetsIgnoringVisibility(WindowInsets.Type.statusBars()).top
        val hour = SimpleDateFormat(Lang.hours(this) + ":mm", Locale.getDefault()).format(Date())
        val dark = Prefs.isDark(this)
        val v = make(dark)
        shown = dark
        // La imagen, antes que la ventana: si no, saldría dentro de sí misma.
        try {
            svc.takeScreenshot(0, work, object : AccessibilityService.TakeScreenshotCallback {
                override fun onSuccess(r: AccessibilityService.ScreenshotResult) {
                    var clock: BarClock? = null; var shot: Bitmap? = null
                    val soft = try {
                        val hard = Bitmap.wrapHardwareBuffer(r.hardwareBuffer, r.colorSpace); val b = hard?.copy(Bitmap.Config.ARGB_8888, false); hard?.recycle(); shot = b
                        if (b != null) clock = BarClock.find(b, barHigh, hour, resources.displayMetrics.density)
                        // Dentro del cristal, lo de detrás menos borroso que alrededor: así se ve que es cristal y no una lámina.
                        b?.let { main.post { if (me == turn && shade != null) behind = it }; Pair(Blurred.of(it, resources.displayMetrics.density, dark), Blurred.of(it, resources.displayMetrics.density, dark, 17f, true)) }
                    } catch (_: Throwable) { null }
                    r.hardwareBuffer.close()
                    Log.i(TAG, "fondo listo en ${SystemClock.uptimeMillis() - t0} ms: ${soft != null}, hora de la barra: ${clock?.let { "${it.left.toInt()},${it.base.toInt()} ancho ${it.wide.toInt()}" }}")
                    main.post { if (me == turn) clock?.let { c -> shade?.perch(c) }; if (me == turn && soft != null) shade?.behind(soft.first, soft.second) }
                    // Después, sin retrasar lo anterior: solo hace falta si se mueven las barras.
                    val near = try { shot?.let { Blurred.near(it, resources.displayMetrics.density, dark, HomeSettings.load(this@Shade).blurDp * Levels.FROST) } } catch (_: Throwable) { null }
                    main.post { if (me == turn && near != null) shade?.near = near }
                }
                override fun onFailure(code: Int) { Log.i(TAG, "sin imagen del fondo: $code"); main.post { if (me == turn) shade?.unseen() } }
            })
        } catch (_: Throwable) { }
        if (controls) v.startAt()
        try { wm.addView(v, params(MATCH_PARENT, MATCH_PARENT, WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE, "Hwalux avisos").apply { preferredRefreshRate = top }) }
        catch (t: Throwable) { Log.w(TAG, "Sin panel", t); return }
        listen(v); LockMusic.start(this)
    }
    private fun listen(v: ShadeView) { shade = v; LockNotices.shadeListener = Runnable { v.changed() }; LockMusic.shade = Runnable { v.changed() } }
    private fun make(dark: Boolean): ShadeView {
        val v = ShadeView(this, dark, { LockNotices.shade }, true, { settled(it) }, { n -> open(n) }, { drop(); svc.performGlobalAction(AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS) }, { n -> tune(n) }, { n, s, at -> reply(n, s, at, dark) }, { n, i -> act(n, i) })
        v.onControls = { drop(); svc.performGlobalAction(AccessibilityService.GLOBAL_ACTION_QUICK_SETTINGS) }
        v.onPage = { i -> page(i) }
        v.onNets = { s, at, up -> nets(s, at, up) }
        v.onDo = action@{ k ->
            if (k == Switches.Id.RECORD) {
                drop()
                ScreenFilm.toggle(this)
                return@action
            }
            // El panel se va antes: la captura es de lo que hay debajo.
            v.close(0f)
            main.postDelayed({ svc.performGlobalAction(if (k == Switches.Id.CAPTURE) AccessibilityService.GLOBAL_ACTION_TAKE_SCREENSHOT else AccessibilityService.GLOBAL_ACTION_LOCK_SCREEN) }, 420L)
        }
        v.onBright = {
            drop()
            try { startActivity(Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS, android.net.Uri.fromParts("package", packageName, null)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } catch (t: Throwable) { Log.w(TAG, "Sin pantalla para el brillo", t) }
        }
        return v
    }

    /** Lo que había detrás al abrirlo, mientras siga abierto: con ello se vuelve a vestir si cambia el tema. */
    private var behind: Bitmap? = null
    private var shown = false
    /** El de los colores de antes, debajo hasta que el nuevo se ve entero. */
    private var old: ShadeView? = null
    private fun undress() { old?.let { try { wm.removeViewImmediate(it) } catch (_: Throwable) { } }; old = null }
    /** Cambió el tema con el panel abierto: otro igual, con los colores nuevos y en la misma cara, aparece encima del que estaba. */
    private fun redress() {
        val v = shade ?: return; val b = behind; val dark = Prefs.isDark(this)
        if (dark == shown) return
        if (!v.steady || b == null || opening != null || box != null || web != null) { drop(); return }
        val me = turn; val d = resources.displayMetrics.density
        work.execute {
            val soft = try { Pair(Blurred.of(b, d, dark), Blurred.of(b, d, dark, 17f, true)) } catch (_: Throwable) { null }
            val near = try { Blurred.near(b, d, dark, HomeSettings.load(this).blurDp * Levels.FROST) } catch (_: Throwable) { null }
            main.post {
                if (me != turn || shade !== v || !v.steady) return@post
                if (soft == null) { drop(); return@post }
                val n = make(dark); n.follow(v, soft.first, soft.second); n.near = near; n.alpha = 0f
                try { wm.addView(n, params(MATCH_PARENT, MATCH_PARENT, WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE, "Hwalux avisos").apply { preferredRefreshRate = top }) }
                catch (t: Throwable) { Log.w(TAG, "Sin panel", t); drop(); return@post }
                undress(); v.stop(); old = v; shown = dark; listen(n); n.steady = true; focus(n, true)
                n.animate().alpha(1f).setDuration(240L).withEndAction { undress() }.start()
                Log.i(TAG, "el panel cambia de tema")
            }
        }
    }
    private val top: Float by lazy { try { getSystemService(android.hardware.display.DisplayManager::class.java).getDisplay(0).supportedModes.maxOf { it.refreshRate } } catch (_: Throwable) { 0f } }

    /**
     * Cuando el gesto se lo queda el sistema, el panel de Huawei también se abre, tapado por el nuestro, y al cerrar este quedaría a la
     * vista. EMUI no atiende la orden de recogerlo, pero avisa al abrirlo y al cerrarlo: se le deja el foco un momento y se le manda un
     * «atrás», que solo le llega a él. Uno solo: si se repitiera con el panel ya yéndose, lo recibiría la app de debajo.
     */
    private var theirs = false
    private var sent = false
    private fun tuck() {
        val v = shade
        if (v != null) { hold(false); focus(v, false) }
        main.postDelayed({
            if (theirs && !sent) { sent = true; Log.i(TAG, "se recoge el de Huawei: ${svc.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK)}") }
        }, 70L)
        // Si no avisara de que se cerró, el nuestro recupera el foco igual.
        main.postDelayed({ shade?.let { if (it === v && it.steady) focus(it, true) } }, 700L)
    }
    private fun focus(v: ShadeView, on: Boolean) {
        try { wm.updateViewLayout(v, params(MATCH_PARENT, MATCH_PARENT, if (on) 0 else WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE, "Hwalux avisos").apply { preferredRefreshRate = top }) } catch (_: Throwable) { }
        if (on) { v.isFocusableInTouchMode = true; v.requestFocus(); ownsEdge(v) }
    }

    /** Abierto del todo coge el foco, para que «atrás» lo cierre; cerrado, se va. */
    private fun settled(open: Boolean) {
        val v = shade ?: return
        if (!open) { drop(); return }
        v.steady = true; v.wakeTilt()
        // Con el de Huawei aún debajo, el foco es suyo hasta que se recoja.
        if (!theirs) focus(v, true)
        main.postDelayed({ hold(false) }, 120L)
    }

    private fun drop() {
        shut(); shutNets()
        turn++; opening = null; undress(); behind = null
        val v = shade ?: return
        shade = null; v.stop()
        hold(false)
        LockNotices.shut(); LockMusic.shade = null; if (LockMusic.listener == null) LockMusic.stop()
        try { wm.removeViewImmediate(v) } catch (_: Throwable) { }
    }

    private fun open(n: LockAlert) = launch(n, n.open?.isActivity == true) { o ->
        if (Build.VERSION.SDK_INT >= 34) o.setPendingIntentBackgroundActivityStartMode(ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED)
        n.open?.send(this, 0, null, null, null, null, o.toBundle())
        LockNotices.opened(n)
    }
    /** Un botón del aviso: si abre una pantalla, el panel se va; si no, se queda. */
    private fun act(n: LockAlert, i: Int) {
        val go = n.more?.acts?.getOrNull(i)?.actionIntent ?: return
        if (go.isActivity) launch(n, true) { o ->
            if (Build.VERSION.SDK_INT >= 34) o.setPendingIntentBackgroundActivityStartMode(ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED)
            go.send(this, 0, null, null, null, null, o.toBundle())
        } else try { go.send() } catch (t: Throwable) { Log.w(TAG, "El botón no respondió", t) }
    }
    /** Una pantalla de Ajustes desde los controles. */
    private fun page(i: Intent) {
        try { startActivity(i) } catch (_: Throwable) { try { startActivity(Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } catch (t: Throwable) { Log.w(TAG, "Sin pantalla de ajustes", t) } }
        web?.leave(); shade?.close(0f)
    }
    private var web: WifiBox? = null
    /** Las redes, en cristal, si Shizuku está encendido y autorizado. False: que salga la ventana del teléfono. */
    private fun nets(soft: Shader, at: RectF, up: Float): Boolean {
        val s = shade?.switches ?: return false
        if (web != null || box != null || !Shizu.running || !Shizu.allowed()) return false
        val v = WifiBox(this, shown, soft, at, up, s.on(Switches.Id.WIFI), { on -> if (s.on(Switches.Id.WIFI) != on) s.flip(Switches.Id.WIFI) },
            { page(s.window(Switches.Id.WIFI) ?: s.page(Switches.Id.WIFI)) }, { page(s.page(Switches.Id.WIFI)) }, { shade?.aside(false) }, { shutNets() })
        return try {
            wm.addView(v, params(MATCH_PARENT, MATCH_PARENT, 0, "Hwalux redes").apply { preferredRefreshRate = top })
            web = v; shade?.aside(true); v.enter(); true
        } catch (t: Throwable) { Log.w(TAG, "Sin ventana de redes", t); false }
    }
    private fun shutNets() { val v = web ?: return; web = null; try { wm.removeViewImmediate(v) } catch (_: Throwable) { }; shade?.let { it.aside(false); it.requestFocus() } }
    private var box: ReplyBox? = null
    private fun reply(n: LockAlert, soft: Shader, at: RectF, dark: Boolean) {
        if (box != null) return
        val v = ReplyBox(this, dark, soft, n, at, n.more?.reply?.remoteInputs?.firstOrNull { it.allowFreeFormInput }?.label,
            { t -> LockNotices.answer(this, n, t).also { if (it) { LockNotices.echo(n.key, t); shade?.changed() } } }, { shade?.aside(false) }, { shut() })
        try {
            wm.addView(v, params(MATCH_PARENT, MATCH_PARENT, 0, "Hwalux responder").apply { softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE or WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE; preferredRefreshRate = top })
            box = v; shade?.aside(true); v.enter()
        } catch (t: Throwable) { Log.w(TAG, "Sin cuadro de respuesta", t) }
    }
    private fun shut() { val v = box ?: return; box = null; try { wm.removeViewImmediate(v) } catch (_: Throwable) { }; shade?.let { it.aside(false); it.requestFocus() } }
    /** Los ajustes de avisos de esa app. */
    private fun tune(n: LockAlert) = launch(n, true) { o ->
        startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, n.pkg).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), o.toBundle())
    }
    private fun launch(n: LockAlert, screen: Boolean, go: (ActivityOptions) -> Unit) {
        val v = shade ?: return
        val grows = screen && v.grow(n)
        try {
            // Sin la animación de EMUI: la hace la tarjeta.
            val o = if (grows) ActivityOptions.makeCustomAnimation(this, 0, 0) else ActivityOptions.makeBasic()
            if (grows) {
                opening = n; openedAt = SystemClock.uptimeMillis()
                wm.updateViewLayout(v, params(MATCH_PARENT, MATCH_PARENT, WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE, "Hwalux avisos").apply { preferredRefreshRate = top })
            }
            go(o)
            if (!grows) v.close(0f)
        } catch (t: Throwable) { Log.w(TAG, "El aviso no se abrió", t); opening = null; if (grows) v.arrived(true) else v.close(0f) }
    }

    companion object {
        const val TAG = "HwaluxPanel"
        private const val ASIDE_MS = 3000L
        private val work = Executors.newSingleThreadExecutor()
        /** Encendido por la persona en Ajustes → Avisos. */
        const val ON = "own_shade"
        /** Bajar por la derecha abre los controles de Hwalux. Apagado de serie: ahí siguen los del teléfono. */
        const val RIGHT = "own_controls"
        fun rights(ctx: Context) = ctx.getSharedPreferences(HomeSettings.FILE, Context.MODE_PRIVATE).getBoolean(RIGHT, false)
        /** Teñir controles activos, partículas y grabación con la paleta de luz elegida en vez del azul EMUI. */
        const val LIGHT_TINT = "panel_light_color"
        fun lightTint(ctx: Context) = ctx.getSharedPreferences(HomeSettings.FILE, Context.MODE_PRIVATE).getBoolean(LIGHT_TINT, false)
        private const val SPLIT = 0.545f
        /** Desde dónde no llega ninguna píldora del teléfono. */
        private const val FREE = 0.68f
        fun wanted(ctx: Context) = ctx.getSharedPreferences(HomeSettings.FILE, Context.MODE_PRIVATE).getBoolean(ON, false) && Badges.hasAccess(ctx)
    }
}

/** Lo de detrás, desenfocado una sola vez: EMUI tiene apagado el desenfoque entre ventanas. */
internal object Blurred {
    fun of(b: Bitmap, d: Float, dark: Boolean, blur: Float = 24f, calm: Boolean = false): Shader = SoftBackdrop(calm, panel = true).photo(b, RectF(0f, 0f, b.width.toFloat(), b.height.toFloat()), blur * d, dark)
    /** El centro de la pantalla, o alrededor de ([x], [y]), menos borroso, como tras una carpeta abierta, para el cristal de las barras: con lo de detrás destapado, se ve a través de ellas. */
    fun near(b: Bitmap, d: Float, dark: Boolean, blur: Float, x: Float = b.width / 2f, y: Float = b.height / 2f): Shader {
        val r = RectF(maxOf(0f, x - 110f * d), maxOf(0f, y - 140f * d), minOf(b.width.toFloat(), x + 110f * d), minOf(b.height.toFloat(), y + 140f * d))
        // calm + panel: levanta sombras de apps oscuras y modera blancos puros para que el cristal de las barras sea consistente.
        return SoftBackdrop(calm = true, panel = true).photo(Bitmap.createBitmap(b, r.left.toInt(), r.top.toInt(), r.width().toInt(), r.height().toInt()), r, blur * d, dark)
    }
    /**
     * Lo mismo desde la captura sin copiar, que vive en la gráfica: de ahí solo se trae ese trozo y a la mitad, que va a ir borroso. Traer la
     * pantalla entera tenía ocupado unos 30 ms al hilo que pinta, justo cuando la barra lo necesitaba para salir.
     */
    fun around(hard: Bitmap, d: Float, dark: Boolean, blur: Float, x: Float, y: Float): Shader? {
        val r = RectF(maxOf(0f, x - 110f * d), maxOf(0f, y - 140f * d), minOf(hard.width.toFloat(), x + 110f * d), minOf(hard.height.toFloat(), y + 140f * d))
        val w = (r.width() / 2f).toInt(); val h = (r.height() / 2f).toInt(); val p = android.graphics.Picture()
        p.beginRecording(w, h).let { c -> c.scale(w / r.width(), h / r.height()); c.translate(-r.left, -r.top); c.drawBitmap(hard, 0f, 0f, Paint(Paint.FILTER_BITMAP_FLAG)) }; p.endRecording()
        val part = Bitmap.createBitmap(p, w, h, Bitmap.Config.HARDWARE); val soft = part.copy(Bitmap.Config.ARGB_8888, false); part.recycle()
        return soft?.let { SoftBackdrop(calm = true, panel = true).photo(it, r, blur * d, dark) }
    }
}

/** El panel: la hora en una fila, la música y las mismas tarjetas del bloqueo, sobre la pantalla desenfocada. Quieto no dibuja nada. */
@SuppressLint("ViewConstructor")
internal class ShadeView(ctx: Context, private val dark: Boolean, private val list: () -> List<LockAlert>, private val songs: Boolean,
                         private val onSettle: (Boolean) -> Unit, private val onOpen: (LockAlert) -> Unit, private val onSystem: () -> Unit, private val onTune: (LockAlert) -> Unit,
                         private val onReply: (LockAlert, Shader, RectF) -> Unit, private val onAct: (LockAlert, Int) -> Unit) : android.widget.FrameLayout(ctx) {
    private val d = resources.displayMetrics.density
    /** El dedo ya se mueve antes de que la vista tenga tamaño: con altura 0 el primer cuadro saldría abierto de golpe. */
    private val tall: Float get() = if (height > 0) height.toFloat() else context.getSystemService(WindowManager::class.java).maximumWindowMetrics.bounds.height().toFloat()
    private var amt = 0f
    private val go = Spring { v -> amt = v; invalidate() }
    private var from = 0f
    private var closing = false
    /** Los avisos y los controles cuelgan del dedo, cada uno según lo abajo que esté. */
    private val hang = Hang(d)
    private var hung = 0f
    private fun sag(y: Float) = hang.off((y - hung) / (tall - hung))

    private val screenBounds = ctx.getSystemService(WindowManager::class.java).maximumWindowMetrics.bounds
    /** Respaldo a tamaño real de pantalla si Android rechaza o retrasa la captura (p. ej. app segura o intervalo corto). */
    private var soft: Shader = SoftBackdrop(calm = true, panel = true).light(screenBounds.width().coerceAtLeast(100), screenBounds.height().coerceAtLeast(200), 0f, 0f, 0f, 0f, Palettes.index(ctx), dark, FloatArray(3))
    /** Lo que se ve a través del cristal. */
    private var lens: Shader = soft
    private var ready = false
    private var clear = 0f
    private val clearing = Spring { v -> clear = v; invalidate() }
    /**
     * La imagen de detrás llega unos 80 ms después que el dedo. Hasta entonces no se pinta nada encima de la pantalla: un velo oscuro mientras
     * tanto se veía como un parpadeo negro. Solo si no llega entra ese velo, poco a poco, para que se pueda leer.
     */
    private var blind = 0f
    private val blinding = Spring { v -> blind = v; invalidate() }
    private val late = Runnable { if (!ready) blinding.start(blind, 1f, 0f, 0.30f, 1f, 0.004f) }
    fun unseen() { removeCallbacks(late); late.run() }
    private val filmChanged = Runnable { if (deckUp) invalidate() }
    override fun onAttachedToWindow() { super.onAttachedToWindow(); ScreenFilm.changed = filmChanged; if (!ready) postDelayed(late, LATE_MS) }

    private val cards = NoticeCards(d, dark, { gone -> onDrop(gone) }, true) { invalidate() }.also { it.swept = { close(0f) } }
    private val music = MusicCard(d, dark, true) { invalidate() }
    private val pane = CardGlass(d, dark, true)
    /** Reflejo sutil por inclinación en el bisel de las tarjetas y controles; 0 cuadros en reposo. */
    private val tilt by lazy { TiltSensor(ctx).apply { onWake = { if (steady && !closing) invalidate() } } }
    private var tilted = false
    fun wakeTilt() {
        if (!songs || tilted || closing || PowerSave.read(context)) return
        if (tilt.available) { tilted = true; tilt.start() }
    }
    private fun stopTilt() { if (tilted) { tilted = false; tilt.stop() } }
    /** Android no deja tocar el brillo sin su permiso: el panel se va y se abre la pantalla donde se da. */
    var onBright: () -> Unit = {}
    private val levels = Levels(ctx, d, dark, songs, { onBright() }) { invalidate() }.also { it.start() }
    private var levelled = false; private var levelling = false
    /**
     * Con los botones de volumen sobre los avisos, sale su barra en el medio, sola; los avisos se apartan y vuelven en cuanto se esconde. El
     * brillo está en los controles.
     */
    private var bare = 0f
    private var showing = false
    private val baring = Spring { v -> bare = v; invalidate() }
    private val hide = Runnable { bars(false) }
    /** Mientras se responde a uno, los demás avisos se apartan: su tarjeta es ya la de escribir. */
    private var veil = 0f
    private var veiling = false
    private val hushing = Spring { v -> veil = v; invalidate() }
    fun aside(on: Boolean) { if (veiling != on) { veiling = on; hushing.start(veil, if (on) 1f else 0f, 0f, 0.28f, 1f, 0.005f) } }
    /** Abajo, al alcance del pulgar: a la izquierda los avisos y a la derecha los controles, con una gota que va de uno a otro. */
    private val seg = RectF()
    private val blob = RectF()
    /** Con los controles delante las barras ya están a la vista. */
    fun loud(v: Float, edge: Int) { if (!onDeck) { if (!showing) levels.fresh(); bars(true) }; levels.nudge(v, edge) }

    // La otra cara: los controles. Se pasa con el selector de abajo o deslizando de lado, y los avisos se apartan.
    private val icons = SysIcons()
    private val deck by lazy { ControlDeck(ctx, d, dark, icons) { invalidate() }.also { deckUp = true; it.switches.stuck = { k -> onPage(it.switches.page(k)) }; if (songs) it.start(); addView(it.face, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT)) } }
    private var deckUp = false
    private val phone = PhoneState(ctx) { invalidate() }
    private val snap = Snap(ctx, d) { invalidate() }
    private var turned = 0f
    private var onDeck = false
    private val turning = Spring { v -> turned = v; invalidate() }
    var onControls: () -> Unit = {}
    var onPage: (android.content.Intent) -> Unit = {}
    var onNets: (Shader, RectF, Float) -> Boolean = { _, _, _ -> false }
    val switches: Switches get() = deck.switches
    var onDo: (Switches.Id) -> Unit = {}
    /** Sale ya por los controles, sin pasar por los avisos. */
    fun startAt() { deck.switches; onDeck = true; turned = 1f; direct = true }
    /** Se abrió por los controles: «atrás» cierra, en vez de pasar por los avisos. */
    private var direct = false
    /** Sigue donde estaba [o], ya abierto: solo cambian los colores. */
    fun follow(o: ShadeView, s: Shader, l: Shader) {
        amt = 1f; hang.rest(1f); soft = s; lens = l; ready = true; clear = 1f; scroll = o.scroll; onDeck = o.onDeck; direct = o.direct; turned = if (onDeck) 1f else 0f
        if (onDeck) { deck.switches; levels.fresh() }
        wakeTilt()
    }
    private fun face(controls: Boolean, v: Float = 0f) {
        if (controls && !onDeck) { deck.switches; levels.fresh(); if (showing) bars(false) }
        if (!controls && peeks) { removeCallbacks(cover); cover.run() }
        onDeck = controls; turning.start(turned, if (controls) 1f else 0f, v, 0.40f, 0.92f, 0.002f)
    }
    private fun bars(on: Boolean) {
        removeCallbacks(hide); if (on) postDelayed(hide, BARS_MS)
        if (showing == on) return
        showing = on; if (on) levels.fresh() else { removeCallbacks(cover); cover.run() }
        baring.start(bare, if (on) 1f else 0f, 0f, if (on) 0.34f else 0.26f, if (on) 0.80f else 1f, 0.003f)
    }
    /** Al mover una barra se destapa la pantalla de verdad: el brillo se elige viendo cómo queda. Al soltar tarda un poco en volver. */
    private var peek = 0f
    private var peeks = false
    private val peeking = Spring { v -> peek = v; invalidate() }
    private val cover = Runnable { if (peeks) { peeks = false; peeking.start(peek, 0f, 0f, 0.36f, 1f, 0.004f) } }
    private fun uncover() { removeCallbacks(cover); if (!peeks) { peeks = true; peeking.start(peek, 1f, 0f, 0.26f, 1f, 0.004f) } }
    /** El dedo bajó con las barras fuera: los avisos no se ven y no reciben nada. */
    private var veiled = false
    private val accent = Palettes.panelColors(ctx)[0]
    private val back = Paint(Paint.FILTER_BITMAP_FLAG or Paint.DITHER_FLAG)
    private fun text(size: Float, weight: Int, a: Int) = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = size * d; color = Color.WHITE; alpha = a; typeface = Typeface.create(Typeface.DEFAULT, weight, false); setShadowLayer(4f * d, 0f, 0.5f * d, 0x2E000000) }
    private val timeInk = text(BIG, 400, 245).apply { isLinearText = true; isSubpixelText = true }
    private val dateInk = text(14f, 400, 215)
    private val empty = text(15f, 400, 200).apply { textAlign = Paint.Align.CENTER }
    private val pillInk = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 13f * d; color = if (dark) Color.WHITE else 0xFF141A2E.toInt(); alpha = 235; typeface = Typeface.create(Typeface.DEFAULT, 600, false); textAlign = Paint.Align.CENTER }
    private val pill = RectF()

    private var minute = -1L
    private var time = ""
    private var date = ""; private var brief = ""
    private var scroll = 0f; private var scrollMax = 0f; private var scrollFrom = 0f
    private val fling = OverScroller(ctx)
    private val wake = Runnable { invalidate() }

    private var downX = 0f; private var downY = 0f
    private var moving = false; private var sideways = false; private var rolling = false; private var leaving = false; private var scrubbing = false
    private var part = MusicCard.NONE
    private var speed: VelocityTracker? = null

    /** Para medir la fluidez desde el registro: lo que tardó cada cuadro del último movimiento. */
    private var lastFrame = 0L; private var frames = 0; private var slow = 0
    /** Cuándo empezó a bajar el dedo, hasta que se ve el primer cuadro. */
    var asked = 0L

    // Un contenedor no se dibuja a sí mismo si no se le pide.
    init { setWillNotDraw(false); music.reset(song(), false); if (song() != null) music.raise(true); if (songs) { phone.start(); snap.start() } }
    private fun song() = if (songs) LockMusic.track else null
    var dropped: ((List<LockAlert>) -> Unit)? = null
    private fun onDrop(gone: List<LockAlert>) { dropped?.invoke(gone) ?: LockNotices.dismiss(gone); invalidate() }

    // ---------------- Abrir y cerrar ----------------

    var near: Shader? = null
    fun behind(s: Shader, l: Shader) { soft = s; lens = l; ready = true; removeCallbacks(late); clearing.start(clear, 1f, 0f, 0.26f, 1f, 0.004f) }
    fun grab() { go.cancel(); closing = false; from = amt }
    /** El dedo en la franja: el panel baja con él. */
    fun pull(dy: Float) { val p = from + dy / (tall * REACH); amt = if (p < 1f) p.coerceAtLeast(0f) else 1f + 0.12f * (1f - 1f / (1f + (p - 1f) * 1.6f)); invalidate() }
    /** Abierto del todo. */
    var steady = false
    fun letGo(v: Float) { if (v > 350f * d || amt > 0.35f && v > -250f * d) open(v) else close(v) }
    fun open(v: Float) { closing = false; go.start(amt, 1f, v / (tall * REACH), 0.40f, 0.86f, 0.0015f) { said("abrir"); onSettle(true) } }
    fun close(v: Float) {
        if (closing || seed != null) return
        closing = true; stopTilt(); fling.forceFinished(true); 
        go.start(amt, 0f, v / (tall * REACH), 0.32f, 1f, 0.002f) { said("cerrar"); onSettle(false) }
    }
    fun stop() {
        stopTilt()
        if (ScreenFilm.changed === filmChanged) ScreenFilm.changed = null
        removeCallbacks(late); blinding.cancel(); hushing.cancel(); phone.stop(); snap.stop(); turning.cancel(); if (deckUp) deck.stop(); removeCallbacks(longer); go.cancel(); growing.cancel(); fading.cancel(); removeCallbacks(tired); levels.stop(); baring.cancel(); removeCallbacks(hide); peeking.cancel(); removeCallbacks(cover); clearing.cancel(); fling.forceFinished(true); removeCallbacks(wake); cards.reset() }
    fun changed() { if (song() != null && !music.raised) music.raise(true); invalidate() }
    private fun said(what: String) { Log.i(Shade.TAG, "$what: $frames cuadros, $slow lentos, tarjetas encimadas ${(cards.clash / d).toInt()} dp"); cards.clash = 0f; frames = 0; slow = 0; lastFrame = 0L }

    override fun dispatchKeyEvent(e: KeyEvent): Boolean {
        if (e.keyCode != KeyEvent.KEYCODE_BACK) return super.dispatchKeyEvent(e)
        if (e.action == KeyEvent.ACTION_UP) { if (onDeck && !direct) face(false) else if (music.spreading && !onDeck) music.spread(false) else close(0f) }
        return true
    }

    // ---------------- Del aviso a su pantalla ----------------

    private var grown = 0f; private var fade = 0f
    private var seed: RectF? = null; private var seedIcon: android.graphics.drawable.Drawable? = null
    private var there = false; private var leaves = false
    private val growing = Spring { v -> grown = v; if (v > FULL) finish(); invalidate() }
    private val fading = Spring { v -> fade = v; invalidate() }
    private val plate = Paint(Paint.ANTI_ALIAS_FLAG)
    private val path = android.graphics.Path()
    private val tired = Runnable { arrived(false) }

    /** La tarjeta crece hasta llenar la pantalla mientras debajo se abre la suya. */
    fun grow(n: LockAlert): Boolean {
        val r = cards.rectOf(n) ?: return false
        if (seed != null) return true
        seed = r; seedIcon = n.icon; fling.forceFinished(true)
        growing.start(0f, 1f, 0f, 0.36f, 1f, 0.002f) { grown = 1f; finish() }
        postDelayed(tired, 900L); return true
    }
    /**
     * Su pantalla ya está debajo, pero EMUI la entra deslizándola de lado aunque se le pida que no (ignora la animación pedida desde un
     * aviso): se deja ver por dentro de la tarjeta cuando ese deslizamiento ya ha terminado.
     * [small]: es un cuadro de diálogo; no se llena la pantalla, se va todo el panel a la vez.
     */
    fun arrived(small: Boolean) {
        if (seed == null || there) return
        removeCallbacks(tired); there = true; whole = small
        postDelayed({ fading.start(0f, 1f, 0f, 0.22f, 1f, 0.004f) { fade = 1f; finish() } }, if (small) 40L else SLIDE_MS)
    }
    private var whole = false
    private fun finish() {
        if (leaves || fade < 1f || !whole && grown < FULL) return
        leaves = true; said("aviso"); post { onSettle(false) }
    }
    private val hole = Paint(Paint.ANTI_ALIAS_FLAG).apply { blendMode = android.graphics.BlendMode.CLEAR }
    private fun drawPlate(c: Canvas, w: Int, h: Int) {
        val r = seed ?: return
        val g = grown.coerceIn(0f, 1f)
        fun mix(a: Float, b: Float) = a + (b - a) * g
        box.set(mix(r.left, 0f), mix(r.top, 0f), mix(r.right, w.toFloat()), mix(r.bottom, h.toFloat()))
        val round = if (g > FULL) 0f else mix(22f * d, 38f * d)
        val left = if (whole) 1f else 1f - fade.coerceIn(0f, 1f); val a = (g * 7f).coerceAtMost(1f)
        if (left < 1f) c.drawRoundRect(box, round, round, hole)
        // El mismo cristal de la tarjeta, que se va cubriendo del tono de los menús.
        plate.shader = soft; plate.alpha = (255 * a * left).toInt(); c.drawRoundRect(box, round, round, plate); plate.shader = null
        plate.color = if (dark) 0xFF0C0D11.toInt() else 0xFFF1F3F5.toInt(); plate.alpha = ((if (dark) 0.45f + 0.35f * g else 0.6f + 0.3f * g) * 255 * a * left).toInt()
        c.drawRoundRect(box, round, round, plate)
        if (left <= 0f) return
        val i = seedIcon ?: return
        val size = mix(38f * d, 76f * d); val x = mix(r.left + 32f * d, w / 2f) - size / 2f; val y = mix(r.centerY(), h / 2f) - size / 2f
        i.alpha = (255 * left).toInt()
        i.setBounds(x.toInt(), y.toInt(), (x + size).toInt(), (y + size).toInt())
        path.reset(); path.addRoundRect(x, y, x + size, y + size, size * 0.263f, size * 0.263f, android.graphics.Path.Direction.CW)
        c.save(); c.clipPath(path); i.draw(c); c.restore(); i.alpha = 255
    }
    private val box = RectF()

    // ---------------- Dibujo ----------------

    private fun tick() {
        val now = System.currentTimeMillis()
        if (now / 60000L == minute) return
        minute = now / 60000L
        time = SimpleDateFormat(Lang.hours(context) + ":mm", Locale.getDefault()).format(Date(now))
        date = Lang.longDate().format(Date(now)).replaceFirstChar { it.uppercaseChar() }
        brief = SimpleDateFormat(if (Lang.es) "EEE d MMM" else "EEE, MMM d", if (Lang.es) Locale.getDefault() else Locale.ENGLISH).format(Date(now)).replaceFirstChar { it.uppercaseChar() }
    }

    private var spot = BarClock.guess(d)
    private val ink = android.graphics.Rect()
    fun perch(at: BarClock) { spot = at; invalidate() }
    /**
     * El panel tapa la barra de estado, así que su hora sale de allí al abrir, crece en la misma fila y al cerrar vuelve a posarse encima
     * de la de verdad: llega a su sitio antes de que esa se destape, y se va a la vez que ella aparece.
     */
    private fun drawTime(c: Canvas, a: Float, shown: Float) {
        val left = (1f - 2.6f * grown).coerceIn(0f, 1f); if (shown <= 0f || left <= 0f) return
        val q = ((a - 0.36f) / 0.64f).coerceIn(0f, 1f); val k = q * q * (3f - 2f * q)
        // Por el ancho de la tinta y no por el tamaño de letra: así cae justo encima, sea cual sea la letra de la barra.
        timeInk.getTextBounds(time, 0, time.length, ink); if (ink.isEmpty) return
        val s = spot.wide / ink.width(); val z = s + (1f - s) * k; val at = spot.left - ink.left * s
        val x = at + (22f * d - at) * k; val y = spot.base + ((36f + LOWER) * d - spot.base) * k
        // Sobre una app clara la hora de la barra es oscura: cambia de tinta al llegar, cuando el velo ya se va.
        val tone = if (spot.darkInk) (255 * shown).toInt() else 255
        timeInk.color = Color.rgb(tone, tone, tone); timeInk.alpha = (245 * shown * left).toInt()
        c.save(); c.translate(x, y); c.scale(z, z); c.drawText(time, 0f, 0f, timeInk); c.restore()
    }

    override fun onDraw(c: Canvas) {
        val w = width; val h = height
        if (w == 0 || h == 0) return
        val all0 = if (whole && fade > 0f) c.saveLayerAlpha(0f, 0f, w.toFloat(), h.toFloat(), (255 * (1f - fade.coerceIn(0f, 1f))).toInt()) else c.save()
        if (go.isRunning || amt < 1f || seed != null) { val t = System.nanoTime(); if (lastFrame != 0L) { frames++; if (t - lastFrame > 13_000_000L) slow++ }; lastFrame = t } else lastFrame = 0L
        music.take(song()); val singing = music.step()
        if (tilted && steady && !closing && !go.isRunning) tilt.advance()
        val tx = if (tilted) tilt.x * 0.65f else 0f; val ty = if (tilted) tilt.y * 0.65f else 0f
        val a = amt.coerceIn(0f, 1f); hang.step(amt)
        if (asked != 0L && a > 0f) { val t0 = asked; asked = 0L; viewTreeObserver.registerFrameCommitCallback { Log.i(Shade.TAG, "panel a la vista en ${SystemClock.uptimeMillis() - t0} ms") } }
        // Primero se desenfoca lo de detrás y luego entran los avisos: a la vez, se leería un texto encima de otro.
        val b = (a / 0.52f).coerceAtMost(1f); val shown = b * b * (3f - 2f * b) * (1f - peek.coerceIn(0f, 1f))
        val here = maxOf(clear, blind).coerceIn(0f, 1f)
        if (blind > 0f && clear < 1f) {
            // Sin captura disponible, enseñamos un fondo desenfocado suave a pantalla completa en vez de dejar nítido lo de atrás.
            back.shader = soft; back.alpha = (232 * shown * blind * (1f - clear)).toInt().coerceIn(0, 255); c.drawPaint(back)
            c.drawColor(((if (dark) 92 else 74) * shown * blind * (1f - clear)).toInt().coerceIn(0, 255) shl 24)
        }
        if (ready) { back.shader = soft; back.alpha = (255 * shown * clear).toInt(); c.drawPaint(back) }
        // Se ven pronto: si no, al jalar solo se vería aparecer el fondo.
        // Sin la imagen no hay cristal que enseñar: entran con ella.
        val come = ((a - 0.16f) / 0.40f).coerceIn(0f, 1f) * (here * 1.5f).coerceAtMost(1f)
        // La sombra que hace legibles las piezas va con ellas: antes o después que ellas, la pantalla se oscurecía un instante.
        c.drawColor(((if (dark) 44 else 70) * shown * come).toInt() shl 24)

        val bar = 40f * d
        val album = music.open
        c.save()
        // Poco recorrido: con más, los avisos se cruzarían por delante de la hora al bajar.
        c.translate(0f, (amt - 1f) * Hang.SLIDE * d)
        val layer = if (a < 0.999f || here < 0.667f || seed != null) c.saveLayerAlpha(0f, 0f, w.toFloat(), h + 200f * d, (255 * come * (1f - 2.6f * grown).coerceIn(0f, 1f)).toInt()) else c.save()
        tick(); val left = 22f * d

        if (fling.computeScrollOffset()) scroll = fling.currY.toFloat()
        val start = bar + (8f + LOWER) * d; val low = h - FOOT * d; hung = start
        val all = list()
        val song = music.room * music.up * (MusicCard.HIGH + 8f) * d
        val edge = if (scroll > 0.5f && album <= 0f) start else -h.toFloat()
        val seen = (1f - 2.2f * album).coerceIn(0f, 1f)
        // Con las barras fuera, los avisos y la música se van: en medio solo quedan ellas.
        val out = bare.coerceIn(0f, 1f); val flip = turned.coerceIn(0f, 1f); val stay = (1f - 1.8f * out).coerceIn(0f, 1f) * (1f - 2f * flip).coerceIn(0f, 1f) * (1f - veil).coerceIn(0f, 1f)
        c.save(); c.translate(-turned * 46f * d, 0f)
        val rows = if (stay < 1f) c.saveLayerAlpha(0f, 0f, w.toFloat(), h + 200f * d, (255 * stay).toInt()) else c.save()
        if (stay > 0f) {
        cards.top(c, all, w, start + 16f * d - scroll, seen * cards.under(start - scroll, edge, d * 0.6f), lens, tx, ty, date, brief)
        if (all.isEmpty() && seen > 0f) { dateInk.alpha = (215 * seen).toInt(); c.drawText(date, left, start + 21f * d, dateInk) }
        c.save(); c.clipRect(0f, 0f, w.toFloat(), low)
        cards.hang = if (hang.moving || a < 1f) ::sag else null
        cards.draw(c, all, w, start + 42f * d + song + 40f * d * album - scroll, low, low, seen, lens, tx, ty, true, 1f, edge)
        c.restore()
        music.draw(c, w, h, start + 42f * d - scroll + sag(start + 42f * d - scroll), 1f, lens, tx, ty, cards.under(start + 42f * d - scroll, edge, d * 1.6f))
        scrollMax = (42f * d + song + cards.tall + 12f * d - (low - start)).coerceAtLeast(0f)
        if (all.isEmpty() && song() == null) c.drawText(L("Sin avisos", "No notifications"), w / 2f, h * 0.45f + sag(h * 0.45f), empty)
        }
        c.restoreToCount(rows); c.restore()
        // Una salida al del sistema: lo que aquí aún no se puede hacer.
        val label = if (Edition.huawei) "Huawei" else L("Sistema", "System"); val cy = h - 54f * d
        val one = L("Avisos", "Alerts"); val two = L("Controles", "Controls"); val tab = maxOf(pillInk.measureText(one), pillInk.measureText(two)) + 30f * d
        val own = pillInk.measureText(label) + 28f * d; val gap = 10f * d; val left0 = (w - 2f * tab - 6f * d - gap - own) / 2f; val tallBar = 21f * d
        seg.set(left0, cy - tallBar, left0 + 2f * tab + 6f * d, cy + tallBar); pill.set(seg.right + gap, cy - tallBar, seg.right + gap + own, cy + tallBar)
        val rest = seen * (1f - 1.8f * out).coerceIn(0f, 1f) * (1f - 1.8f * peek).coerceIn(0f, 1f) * (1f - veil).coerceIn(0f, 1f)
        if (rest > 0f) {
            pane.draw(c, seg, tallBar, lens, rest, tx, ty); pane.draw(c, pill, tallBar, lens, rest, tx, ty)
            // La gota se estira a mitad de camino, como la de los Ajustes.
            val t = turned.coerceIn(-0.05f, 1.05f); val pull = 9f * d * (1f - kotlin.math.abs(2f * t.coerceIn(0f, 1f) - 1f)); val x0 = seg.left + 3f * d + tab * t
            blob.set(x0 - pull, seg.top + 3f * d + pull * 0.18f, x0 + tab + pull, seg.bottom - 3f * d - pull * 0.18f)
            blobInk.color = if (dark) Color.WHITE else accent; blobInk.alpha = ((if (dark) 0.26f else 0.92f) * 255 * rest).toInt(); c.drawRoundRect(blob, blob.height() / 2f, blob.height() / 2f, blobInk)
            val tone = pillInk.color
            for (i in 0..1) {
                val near = if (i == 0) 1f - flip else flip
                pillInk.color = if (dark) Color.WHITE else mix(tone, near); pillInk.alpha = ((if (dark) 165 + 80 * near else 235f) * rest).toInt()
                c.drawText(if (i == 0) one else two, seg.left + 3f * d + tab * (i + 0.5f), cy + 4.5f * d, pillInk)
            }
            pillInk.color = tone; pillInk.alpha = (235 * rest).toInt(); c.drawText(label, pill.centerX(), cy + 4.5f * d, pillInk)
        }
        if (flip > 0f) {
            // Los controles entran por el lado contrario al que se van los avisos.
            deck.place(w, start + 14f * d)
            c.save(); c.translate((1f - turned) * 46f * d, 0f)
            // Con una ventana suya abierta, los controles se apartan.
            val away = veil.coerceIn(0f, 1f); val hushed = if (away > 0f) c.saveLayerAlpha(0f, 0f, w.toFloat(), h + 200f * d, (255 * (1f - away)).toInt()) else -1
            // Al mover una barra se queda ella sola, y se ve la pantalla de verdad.
            // Al bajar el panel con el dedo, cada pieza llega también a su tiempo.
            deck.draw(c, ::sag, lens, turned * ((a - 0.08f) / 0.72f).coerceIn(0f, 1f) * (1f - peek.coerceIn(0f, 1f)), if (songs) LockMusic.track else song(),
                (1f - turned) * 46f * d, (amt - 1f) * Hang.SLIDE * d, (if (a < 0.999f || here < 0.667f || seed != null) come * (1f - 2.6f * grown).coerceIn(0f, 1f) else 1f) * (if (whole) 1f - fade.coerceIn(0f, 1f) else 1f) * (1f - away), tx, ty)
            val s = peek.coerceIn(0f, 1f); val home = deck.barsFoot + sag(deck.barsFoot - Levels.HIGH * d); val foot = home + (h * 0.5f + Levels.HIGH / 2f * d - home) * s
            levels.draw(c, w, foot, lens, ((flip - 0.2f) / 0.6f).coerceIn(0f, 1f), peek, near, deck.barsX); if (hushed >= 0) c.restoreToCount(hushed); c.restore()
        } else {
            if (deckUp) deck.face.put(0f, 0f, 1f, 0f)
            // Con los botones del volumen salen solas en medio de la pantalla.
            c.save(); val z = 0.6f + 0.4f * bare; c.scale(z, z, w / 2f, h * 0.5f)
            levels.draw(c, w, h * 0.5f + Levels.HIGH / 2f * d, lens, seen * ((out - 0.25f) / 0.6f).coerceIn(0f, 1f), 1f, near, clear = peek); c.restore()
        }
        c.restoreToCount(layer)
        c.restore()
        // En la muestra la barra de estado sigue a la vista y no hace falta otra hora.
        if (songs) drawTime(c, a, shown)
        // El estado del teléfono, que el panel tapa, en su sitio de siempre.
        if (songs) phone.draw(c, icons, w - 24f * d, (28f + LOWER) * d, 20f * d, Color.WHITE, 0.95f * shown * ((a - 0.42f) / 0.45f).coerceIn(0f, 1f) * (1f - 2.6f * grown).coerceIn(0f, 1f) * seen)
        drawPlate(c, w, h)
        c.restoreToCount(all0)
        snap.draw(c, w, h)

        removeCallbacks(wake)
        val liveFrame = singing || hang.moving || cards.moving || !fling.isFinished || (tilted && tilt.gliding)
        if (tilted) tilt.rest(!liveFrame && steady)
        if (liveFrame) postInvalidateOnAnimation()
        else if (a > 0f) {
            // Quieto: hasta el próximo minuto o, si suena algo o corre un temporizador, hasta que avance.
            val turn = 60_000L - System.currentTimeMillis() % 60_000L + 20L; val beat = if (flip >= 1f) 0L else music.ticks(); val tick = cards.ticks()
            postDelayed(wake, minOf(turn, if (beat > 0L) beat else turn, if (tick > 0L) tick + 4L else turn))
        }
    }

    // ---------------- Toques ----------------

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (seed != null) return true
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = e.x; downY = e.y; moving = false; sideways = false; rolling = false; leaving = false; scrubbing = false
                if (go.isRunning) { go.cancel(); closing = false }
                if (!fling.isFinished) { fling.forceFinished(true); moving = true }
                scrollFrom = scroll; from = amt; turnFrom = turned; flipping = false; pressing = false
                if (snap.hit(e.x, e.y)) { shot = true; return true }
                if (onDeck) {
                    speed?.recycle(); speed = VelocityTracker.obtain().also { it.addMovement(e) }
                    levelled = levels.grab(e.x, e.y); levelling = false; veiled = false; part = MusicCard.NONE; knob = 0; hush = false
                    pressing = !levelled && deck.press(e.x, e.y); long = false
                    if (pressing && deck.under() != null) postDelayed(longer, android.view.ViewConfiguration.getLongPressTimeout().toLong())
                    return true
                }
                levelled = showing && music.open <= 0f && levels.grab(e.x, e.y); levelling = false
                if (levelled) removeCallbacks(hide)
                veiled = showing
                part = if (levelled || veiled) MusicCard.NONE else music.at(e.x, e.y); knob = if (veiled) 0 else cards.button(e.x, e.y); hush = false
                // Con unos botones a la vista, tocar en otro sitio solo los guarda.
                val open = cards.bared
                if (open != null && knob == 0 && cards.at(e.x, e.y)?.key != open.key) { cards.shut(); hush = true }
                if (part != MusicCard.NONE) music.press(part, true) else if (!levelled && !veiled && cards.held == null && knob == 0) cards.held = cards.at(e.x, e.y)
                speed?.recycle(); speed = VelocityTracker.obtain().also { it.addMovement(e) }
            }
            MotionEvent.ACTION_MOVE -> {
                if (shot) return true
                speed?.addMovement(e)
                val dx = e.x - downX; val dy = e.y - downY
                if (long && pressing) return true
                if (flipping) { turned = (turnFrom - dx / width).let { if (it < 0f) it * 0.2f else if (it > 1f) 1f + (it - 1f) * 0.2f else it }; invalidate(); return true }
                if (onDeck && !levelled && !leaving) {
                    if (!moving && (abs(dx) > 10f * d || abs(dy) > 10f * d)) {
                        moving = true; removeCallbacks(longer); if (pressing) { pressing = false; deck.lift() }
                        if (abs(dx) > abs(dy)) { turning.cancel(); flipping = true; downX = e.x } else if (dy < 0f) leaving = true
                    }
                    if (!leaving) return true
                }
                if (levelling) { if (levels.move(-dy)) performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK); return true }
                if (!sideways && !rolling && !leaving && !scrubbing && (abs(dx) > 10f * d || abs(dy) > 10f * d)) {
                    moving = true
                    val flat = abs(dx) > abs(dy)
                    if (levelled) {
                        // Mueve la barra, sin saltar los primeros píxeles. Solo el brillo destapa la pantalla; el volumen se ajusta en su sitio.
                        levelling = true; if (levels.holdingBright) uncover(); downY = e.y; return true
                    }
                    scrubbing = part == MusicCard.BAR && flat
                    if (!scrubbing) music.press(part, false)
                    if (flat && cards.held == null && !scrubbing && part == MusicCard.NONE && !veiled && dx < 0f) { turning.cancel(); flipping = true; downX = e.x; return true }
                    if (flat) sideways = cards.held != null
                    // Subir cuando ya no queda lista, o desde abajo, recoge el panel.
                    else if (veiled) leaving = dy < 0f
                    else if (dy < 0f && (scroll >= scrollMax - 1f || downY > height - FOOT * d)) leaving = true
                    else rolling = true
                }
                if (scrubbing) music.scrub(e.x)
                else if (sideways) cards.drag(dx)
                else if (leaving) { amt = (from + dy / (height * REACH)).coerceIn(0f, 1f); invalidate() }
                else if (rolling) { val to = scrollFrom - dy; scroll = if (to < 0f) to * 0.35f else if (to > scrollMax) scrollMax + (to - scrollMax) * 0.35f else to; invalidate() }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                speed?.let { it.addMovement(e); it.computeCurrentVelocity(1000) }
                val vx = speed?.xVelocity ?: 0f; val vy = speed?.yVelocity ?: 0f
                speed?.recycle(); speed = null
                music.press(part, false)
                val up = e.actionMasked == MotionEvent.ACTION_UP
                if (shot) { shot = false; if (up && snap.hit(e.x, e.y)) snap.uri?.let { onPage(android.content.Intent(android.content.Intent.ACTION_VIEW, it).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK or android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)) }; return true }
                if (flipping) { flipping = false; val s = -vx / width; face(if (abs(vx) > 300f * d) s > 0f else turned > 0.5f, s); return true }
                if (onDeck && !levelled && !leaving) { deckTap(e.x, e.y, up && !moving); return true }
                if (levelled) { if (levels.release(up)) uncover(); if (!onDeck) bars(true); if (peeks) { removeCallbacks(cover); postDelayed(cover, COVER_MS) }; levelled = false; levelling = false; if (amt < 1f) open(0f); return true }
                if (scrubbing) { val ms = music.drop(); if (up && ms >= 0L) LockMusic.seek(ms); return true }
                if (sideways) { cards.release(width, vx); return true }
                val card = cards.held; cards.held = null
                if (leaving) { if (vy < -300f * d || amt < 0.75f) close(vy) else open(vy); return true }
                if (rolling) {
                    val at = scroll.toInt(); val top = scrollMax.toInt()
                    if (at < 0 || at > top) fling.springBack(0, at, 0, 0, 0, top) else if (abs(vy) > 80f * d) fling.fling(0, at, 0, -vy.toInt(), 0, 0, 0, top, 0, (36f * d).toInt())
                    invalidate(); return true
                }
                if (!up || moving) { if (amt < 1f) open(0f); return true }
                tap(e.x, e.y, card)
            }
        }
        return true
    }

    private var turnFrom = 0f; private var flipping = false; private var pressing = false; private var long = false; private var shot = false
    /** Mantener pulsado un control abre su pantalla de Ajustes. */
    private val longer = Runnable { deck.under()?.let { if (it == Switches.Id.RECORD) return@let; long = true; performHapticFeedback(HapticFeedbackConstants.LONG_PRESS); deck.lift(); if (it != Switches.Id.WIFI || !onNets(lens, deck.spot(it), deck.top)) onPage(deck.switches.more(it)) } }
    private fun deckTap(x: Float, y: Float, tapped: Boolean) {
        removeCallbacks(longer)
        val k = deck.under(); if (pressing) { pressing = false; deck.lift() }
        if (!tapped || long) { if (amt < 1f && !closing) open(0f); return }
        if (near(seg, x, y)) { if (x < seg.centerX()) { performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK); face(false) }; return }
        if (pill.contains(x, y)) { onControls(); return }
        if (k != null) {
            performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            if (k == Switches.Id.RECORD || k == Switches.Id.CAPTURE || k == Switches.Id.LOCK) onDo(k) else if (!deck.switches.flip(k)) onPage(deck.switches.window(k) ?: deck.switches.page(k))
            return
        }
        when (deck.key(x, y)) {
            0 -> { deck.face.heading(-1f); LockMusic.previous() }; 1 -> LockMusic.toggle(); 2 -> { deck.face.heading(1f); LockMusic.next() }
            3 -> LockMusic.track?.open?.let { onOpen(LockAlert("", "", "", null, "", "", 0L, 1, it, null, emptyList())) }
            else -> close(0f)
        }
        invalidate()
    }
    private fun near(b: RectF, x: Float, y: Float) = x > b.left - 8f * d && x < b.right + 4f * d && y > b.top - 8f * d && y < b.bottom + 10f * d
    private val blobInk = Paint(Paint.ANTI_ALIAS_FLAG)
    private fun mix(from: Int, k: Float): Int { val q = k.coerceIn(0f, 1f); fun ch(at: Int): Int { val v = from shr at and 255; return (v + (255 - v) * q).toInt() }
        return Color.rgb(ch(16), ch(8), ch(0)) }
    private var knob = 0; private var hush = false
    private fun tap(x: Float, y: Float, card: LockAlert?) {
        if (veiled) { bars(false); return }
        if (near(seg, x, y)) { if (x > seg.centerX()) { performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK); cards.shut(); face(true) }; return }
        val shown = cards.bared
        if (knob != 0 && shown != null) {
            performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            if (knob == 1) onTune(shown) else cards.toss(width)
            return
        }
        if (hush) return
        if (shown != null) { cards.shut(); return }
        if (part != MusicCard.NONE) {
            when (part) {
                MusicCard.PLAY -> LockMusic.toggle(); MusicCard.NEXT -> LockMusic.next(); MusicCard.PREVIOUS -> LockMusic.previous()
                MusicCard.BAR -> { music.scrub(x); LockMusic.seek(music.drop()) }
                MusicCard.COVER -> music.spread(!music.spreading)
                MusicCard.TITLE -> music.song?.open?.let { onOpen(LockAlert("", "", "", null, "", "", 0L, 1, it, null, emptyList())) }
            }
            invalidate(); return
        }
        if (cards.wipes(x, y)) { performHapticFeedback(HapticFeedbackConstants.CONFIRM); cards.wipeAll(list()); return }
        // Responder o uno de sus botones; la flecha solo lo despliega.
        cards.press(x, y)?.let { (n, what) ->
            performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            if (what == -1) cards.rectOf(n)?.let { onReply(n, lens, it) } else if (what >= 0) onAct(n, what)
            return
        }
        if (cards.unfold(x, y)) { performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK); return }
        if (pill.contains(x, y)) { onSystem(); return }
        if (card != null) { performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK); onOpen(card); return }
        close(0f)
    }

    private companion object {
        /** Qué parte de la pantalla recorre el dedo para abrirlo entero. */
        const val REACH = 0.42f
        const val FOOT = 90f
        /** Cuánto se espera a la imagen de detrás antes de entrar con el fondo de respaldo. */
        private const val LATE_MS = 340L
        /** Lo que baja todo respecto a la barra de estado: pegado arriba del todo, quedaba lejos del dedo y apretado contra el borde. */
        private const val LOWER = 28f
        /** Lo que tardan las barras en guardarse solas. */
        private const val BARS_MS = 4000L
        /** Lo que tarda en volver el panel al soltar una barra. */
        private const val COVER_MS = 700L
        /** La hora con el panel abierto, en dp. */
        private const val BIG = 24f
        const val FULL = 0.985f
        const val SLIDE_MS = 340L
    }
}
