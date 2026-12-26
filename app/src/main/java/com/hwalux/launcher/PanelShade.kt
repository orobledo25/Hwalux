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
 * El panel del sistema no se puede quitar ni redibujar. Lo que se hace es llegar antes: una franja invisible sobre la mitad izquierda
 * de la barra de estado, por encima de ella, se queda con el gesto de bajar y abre este. La mitad derecha no se toca: ahí siguen los
 * controles de Huawei. Sin la franja (bloqueo, horizontal, pantalla completa) todo es como siempre.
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
     * Con una llamada, el teléfono pone su píldora en la barra de estado y hay que poder tocarla: la franja se aparta mientras dura. Una
     * ventana no puede dejar pasar un toque a la de debajo sin pedir permiso para hacer gestos, y Hwalux no lo pide.
     */
    private val audio by lazy { getSystemService(android.media.AudioManager::class.java) }
    private var talking = false
    private val calls = android.media.AudioManager.OnModeChangedListener { m ->
        val t = m == android.media.AudioManager.MODE_RINGTONE || m == android.media.AudioManager.MODE_IN_CALL || m == android.media.AudioManager.MODE_IN_COMMUNICATION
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

    /** Hasta la cámara: a su derecha empiezan los controles de Huawei. */
    private fun stripParams(): WindowManager.LayoutParams {
        val m = wm.currentWindowMetrics; val d = resources.displayMetrics.density
        val cut = m.windowInsets.displayCutout?.boundingRectTop?.takeIf { !it.isEmpty }
        val mid = m.bounds.width() * 0.45f
        val w = if (cut != null && cut.left > m.bounds.width() * 0.3f) minOf(mid, cut.left - 6f * d) else mid
        val h = m.windowInsets.getInsetsIgnoringVisibility(WindowInsets.Type.statusBars()).top.coerceAtLeast((24f * d).toInt())
        val on = !km.isKeyguardLocked && !full && !talking && !aside && !BarIcons.live && resources.configuration.orientation == Configuration.ORIENTATION_PORTRAIT
        return params(w.toInt(), h, (if (held && on) 0 else WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE) or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
            (if (on) 0 else WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE), "Hwalux avisos franja")
    }
    private fun place() { strip?.let { try { wm.updateViewLayout(it, stripParams()) } catch (_: Throwable) { } } }

    private inner class Strip(ctx: Context) : View(ctx) {
        private val d = resources.displayMetrics.density
        private var downY = 0f
        private var on = false
        private var speed: VelocityTracker? = null

        init {
            setOnApplyWindowInsetsListener { _, i ->
                val f = i.getInsetsIgnoringVisibility(WindowInsets.Type.statusBars()).top > 0 && !i.isVisible(WindowInsets.Type.statusBars())
                if (f != full) { full = f; post { place() } }
                i
            }
        }
        override fun onAttachedToWindow() { super.onAttachedToWindow(); ownsEdge(this) }
        override fun onConfigurationChanged(c: Configuration) { super.onConfigurationChanged(c); drop(); post { place() } }

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(e: MotionEvent): Boolean {
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> { hold(true); downY = e.rawY; on = false; speed?.recycle(); speed = VelocityTracker.obtain(); track(e); if (!km.isKeyguardLocked) LockNotices.open() }
                MotionEvent.ACTION_MOVE -> {
                    track(e)
                    if (!on && e.rawY - downY > 6f * d) { on = true; begin() }
                    if (on) shade?.pull(e.rawY - downY)
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    // Al ver un dedo que baja deprisa desde arriba, Android nos quita el toque y se lo pasa a su barra de estado. No se
                    // puede evitar ni seguir ya al dedo: el panel termina de abrirse solo, con el impulso que llevaba.
                    val taken = e.actionMasked == MotionEvent.ACTION_CANCEL
                    if (!taken) track(e)
                    // Quitado antes del primer movimiento (un tirón muy rápido): solo puede ser alguien bajando el dedo.
                    if (taken && !on && e.eventTime - e.downTime < 500L) { on = true; begin() }
                    speed?.computeCurrentVelocity(1000); val v = speed?.yVelocity ?: 0f
                    if (on) { if (taken && v > -60f * d) shade?.open(v.coerceAtLeast(0f)) else shade?.letGo(v) }
                    if (on) Log.i(TAG, "suelta ${if (taken) "el sistema" else "el dedo"} a los ${e.eventTime - e.downTime} ms, v=${v.toInt()}")
                    speed?.recycle(); speed = null
                    // Si el panel no llegó a salir, el foco se devuelve igual: quedárselo cambia los colores de las barras del sistema.
                    if (!on || shade == null) { hold(false); if (shade == null) LockNotices.shut() }
                    if (!on && !taken && e.eventTime - e.downTime < 600L) stepAside()
                    on = false
                }
            }
            return true
        }
        /** La velocidad, en la pantalla y no en la franja. */
        private fun track(e: MotionEvent) { val c = MotionEvent.obtain(e); c.setLocation(e.rawX, e.rawY); speed?.addMovement(c); c.recycle() }
    }

    private fun begin() {
        // El bloqueo puede haber llegado sin que la franja se enterase: con él delante no se enseña nada.
        if (km.isKeyguardLocked) { place(); return }
        LockNotices.open()
        val old = shade
        if (old != null) { old.grab(); return }
        val me = ++turn; val t0 = SystemClock.uptimeMillis()
        val barHigh = wm.currentWindowMetrics.windowInsets.getInsetsIgnoringVisibility(WindowInsets.Type.statusBars()).top
        val hour = SimpleDateFormat(Lang.hours(this) + ":mm", Locale.getDefault()).format(Date())
        val dark = resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
        val v = ShadeView(this, dark, { LockNotices.shade }, true, { settled(it) }, { n -> open(n) }, { drop(); svc.performGlobalAction(AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS) }, { n -> tune(n) }, { n, s -> reply(n, s, dark) }, { n, i -> act(n, i) })
        // La imagen, antes que la ventana: si no, saldría dentro de sí misma.
        try {
            svc.takeScreenshot(0, work, object : AccessibilityService.TakeScreenshotCallback {
                override fun onSuccess(r: AccessibilityService.ScreenshotResult) {
                    var clock: BarClock? = null; var shot: Bitmap? = null
                    val soft = try {
                        val hard = Bitmap.wrapHardwareBuffer(r.hardwareBuffer, r.colorSpace); val b = hard?.copy(Bitmap.Config.ARGB_8888, false); hard?.recycle(); shot = b
                        if (b != null) clock = BarClock.find(b, barHigh, hour, resources.displayMetrics.density)
                        b?.let { Blurred.of(it, resources.displayMetrics.density, dark) }
                    } catch (_: Throwable) { null }
                    r.hardwareBuffer.close()
                    Log.i(TAG, "fondo listo en ${SystemClock.uptimeMillis() - t0} ms: ${soft != null}, hora de la barra: ${clock?.let { "${it.left.toInt()},${it.base.toInt()} ancho ${it.wide.toInt()}" }}")
                    main.post { if (me == turn) clock?.let { c -> shade?.perch(c) }; if (me == turn && soft != null) shade?.behind(soft) }
                    // Después, sin retrasar lo anterior: solo hace falta si se mueven las barras.
                    val near = try { shot?.let { Blurred.near(it, resources.displayMetrics.density, dark, HomeSettings.load(this@Shade).blurDp * 0.6f) } } catch (_: Throwable) { null }
                    main.post { if (me == turn && near != null) shade?.near = near }
                }
                override fun onFailure(code: Int) { Log.i(TAG, "sin imagen del fondo: $code") }
            })
        } catch (_: Throwable) { }
        v.onBright = {
            drop()
            try { startActivity(Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS, android.net.Uri.fromParts("package", packageName, null)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } catch (t: Throwable) { Log.w(TAG, "Sin pantalla para el brillo", t) }
        }
        try { wm.addView(v, params(MATCH_PARENT, MATCH_PARENT, WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE, "Hwalux avisos").apply { preferredRefreshRate = top }) }
        catch (t: Throwable) { Log.w(TAG, "Sin panel", t); return }
        shade = v
        LockNotices.shadeListener = Runnable { v.changed() }
        LockMusic.shade = Runnable { v.changed() }; LockMusic.start(this)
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
        v.steady = true
        // Con el de Huawei aún debajo, el foco es suyo hasta que se recoja.
        if (!theirs) focus(v, true)
        main.postDelayed({ hold(false) }, 120L)
    }

    private fun drop() {
        shut()
        turn++; opening = null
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
    private var box: ReplyBox? = null
    private fun reply(n: LockAlert, soft: Shader, dark: Boolean) {
        if (box != null) return
        val last = n.more?.lines?.lastOrNull()?.let { (who, t) -> if (who.isEmpty()) t else "$who: $t" } ?: n.text
        val v = ReplyBox(this, dark, soft, n.title, last, n.more?.reply?.remoteInputs?.firstOrNull { it.allowFreeFormInput }?.label,
            { t -> LockNotices.answer(this, n, t).also { if (it) { LockNotices.echo(n.key, t); shade?.changed() } } }, { shut() })
        try {
            wm.addView(v, params(MATCH_PARENT, MATCH_PARENT, 0, "Hwalux responder").apply { softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE or WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE; preferredRefreshRate = top })
            box = v; v.enter()
        } catch (t: Throwable) { Log.w(TAG, "Sin cuadro de respuesta", t) }
    }
    private fun shut() { val v = box ?: return; box = null; try { wm.removeViewImmediate(v) } catch (_: Throwable) { }; shade?.requestFocus() }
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
        fun wanted(ctx: Context) = ctx.getSharedPreferences(HomeSettings.FILE, Context.MODE_PRIVATE).getBoolean(ON, false) && Badges.hasAccess(ctx)
    }
}

/** Lo de detrás, desenfocado una sola vez: EMUI tiene apagado el desenfoque entre ventanas. */
internal object Blurred {
    fun of(b: Bitmap, d: Float, dark: Boolean): Shader = SoftBackdrop().photo(b, RectF(0f, 0f, b.width.toFloat(), b.height.toFloat()), 30f * d, dark)
    /** El centro de la pantalla menos borroso, como tras una carpeta abierta, para el cristal de las barras: con lo de detrás destapado, se ve a través de ellas. */
    fun near(b: Bitmap, d: Float, dark: Boolean, blur: Float): Shader {
        val x = b.width / 2f; val y = b.height / 2f; val r = RectF(maxOf(0f, x - 110f * d), maxOf(0f, y - 140f * d), minOf(b.width.toFloat(), x + 110f * d), minOf(b.height.toFloat(), y + 140f * d))
        return SoftBackdrop().photo(Bitmap.createBitmap(b, r.left.toInt(), r.top.toInt(), r.width().toInt(), r.height().toInt()), r, blur * d, dark)
    }
}

/** El panel: la hora en una fila, la música y las mismas tarjetas del bloqueo, sobre la pantalla desenfocada. Quieto no dibuja nada. */
@SuppressLint("ViewConstructor")
internal class ShadeView(ctx: Context, private val dark: Boolean, private val list: () -> List<LockAlert>, private val songs: Boolean,
                         private val onSettle: (Boolean) -> Unit, private val onOpen: (LockAlert) -> Unit, private val onSystem: () -> Unit, private val onTune: (LockAlert) -> Unit,
                         private val onReply: (LockAlert, Shader) -> Unit, private val onAct: (LockAlert, Int) -> Unit) : View(ctx) {
    private val d = resources.displayMetrics.density
    /** El dedo ya se mueve antes de que la vista tenga tamaño: con altura 0 el primer cuadro saldría abierto de golpe. */
    private val tall: Float get() = if (height > 0) height.toFloat() else context.getSystemService(WindowManager::class.java).maximumWindowMetrics.bounds.height().toFloat()
    private var amt = 0f
    private val go = Spring { v -> amt = v; invalidate() }
    private var from = 0f
    private var closing = false

    private var soft: Shader = SoftBackdrop().light(100, 200, 0f, 0f, 0f, 0f, Palettes.index(ctx), dark, FloatArray(3))
    private var ready = false
    private var clear = 0f
    private val clearing = Spring { v -> clear = v; invalidate() }

    private val cards = NoticeCards(d, dark, { gone -> onDrop(gone) }, true) { invalidate() }.also { it.swept = { close(0f) } }
    private val music = MusicCard(d, dark) { invalidate() }
    private val pane = CardGlass(d, dark)
    /** Android no deja tocar el brillo sin su permiso: el panel se va y se abre la pantalla donde se da. */
    var onBright: () -> Unit = {}
    private val levels = Levels(ctx, d, dark, songs, { onBright() }) { invalidate() }.also { it.start() }
    private var levelled = false; private var levelling = false
    /**
     * Las barras están guardadas tras un botón redondo, en la misma fila que «Panel de Huawei»: así los avisos tienen todo el sitio. Al
     * tocarlo suben hasta el medio, los avisos se apartan, y vuelven a esconderse solas.
     */
    private var bare = 0f
    private var showing = false
    private val baring = Spring { v -> bare = v; invalidate() }
    private val hide = Runnable { bars(false) }
    private val door = RectF()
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

    init { music.reset(song(), false); if (song() != null) music.raise(true) }
    private fun song() = if (songs) LockMusic.track else null
    var dropped: ((List<LockAlert>) -> Unit)? = null
    private fun onDrop(gone: List<LockAlert>) { dropped?.invoke(gone) ?: LockNotices.dismiss(gone); invalidate() }

    // ---------------- Abrir y cerrar ----------------

    var near: Shader? = null
    fun behind(s: Shader) { soft = s; ready = true; clearing.start(clear, 1f, 0f, 0.22f, 1f, 0.004f) }
    fun grab() { go.cancel(); closing = false; from = amt }
    /** El dedo en la franja: el panel baja con él. */
    fun pull(dy: Float) { val p = from + dy / (tall * REACH); amt = if (p < 1f) p.coerceAtLeast(0f) else 1f + (p - 1f) * 0.05f; invalidate() }
    /** Abierto del todo. */
    var steady = false
    fun letGo(v: Float) { if (v > 350f * d || amt > 0.35f && v > -250f * d) open(v) else close(v) }
    fun open(v: Float) { closing = false; go.start(amt, 1f, v / (tall * REACH), 0.40f, 0.86f, 0.0015f) { said("abrir"); onSettle(true) } }
    fun close(v: Float) {
        if (closing || seed != null) return
        closing = true; fling.forceFinished(true); 
        go.start(amt, 0f, v / (tall * REACH), 0.32f, 1f, 0.002f) { said("cerrar"); onSettle(false) }
    }
    fun stop() { go.cancel(); growing.cancel(); fading.cancel(); removeCallbacks(tired); levels.stop(); baring.cancel(); removeCallbacks(hide); peeking.cancel(); removeCallbacks(cover); clearing.cancel(); fling.forceFinished(true); removeCallbacks(wake); cards.reset() }
    fun changed() { if (song() != null && !music.raised) music.raise(true); invalidate() }
    private fun said(what: String) { Log.i(Shade.TAG, "$what: $frames cuadros, $slow lentos"); frames = 0; slow = 0; lastFrame = 0L }

    override fun dispatchKeyEvent(e: KeyEvent): Boolean {
        if (e.keyCode != KeyEvent.KEYCODE_BACK) return super.dispatchKeyEvent(e)
        if (e.action == KeyEvent.ACTION_UP) { if (music.spreading) music.spread(false) else close(0f) }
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
        val x = at + (22f * d - at) * k; val y = spot.base + (36f * d - spot.base) * k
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
        val a = amt.coerceIn(0f, 1f)
        // Primero se desenfoca lo de detrás y luego entran los avisos: a la vez, se leería un texto encima de otro.
        val b = (a / 0.45f).coerceAtMost(1f); val shown = b * b * (3f - 2f * b) * (1f - peek.coerceIn(0f, 1f))
        // Mientras llega la imagen, un velo; luego, la pantalla desenfocada.
        c.drawColor(((if (dark) 150 else 130) * shown * (1f - clear)).toInt() shl 24)
        if (ready) { back.shader = soft; back.alpha = (255 * shown * clear).toInt(); c.drawPaint(back) }
        c.drawColor(((if (dark) 60 else 74) * shown).toInt() shl 24)

        val bar = 40f * d
        val album = music.open
        c.save()
        // Poco recorrido: con más, los avisos se cruzarían por delante de la hora al bajar.
        c.translate(0f, (amt - 1f) * SLIDE * d)
        val layer = if (a < 0.999f || seed != null) c.saveLayerAlpha(0f, 0f, w.toFloat(), h + 200f * d, (255 * ((a - 0.42f) / 0.45f).coerceIn(0f, 1f) * (1f - 2.6f * grown).coerceIn(0f, 1f)).toInt()) else c.save()
        tick(); val left = 22f * d

        if (fling.computeScrollOffset()) scroll = fling.currY.toFloat()
        val start = bar + 8f * d; val low = h - FOOT * d
        val all = list()
        val song = music.room * music.up * (MusicCard.HIGH + 8f) * d
        val edge = if (scroll > 0.5f && album <= 0f) start else -h.toFloat()
        val seen = (1f - 2.2f * album).coerceIn(0f, 1f)
        // Con las barras fuera, los avisos y la música se van: en medio solo quedan ellas.
        val out = bare.coerceIn(0f, 1f); val stay = (1f - 1.8f * out).coerceIn(0f, 1f)
        val rows = if (stay < 1f) c.saveLayerAlpha(0f, 0f, w.toFloat(), h + 200f * d, (255 * stay).toInt()) else c.save()
        if (stay > 0f) {
        cards.top(c, all, w, start + 16f * d - scroll, seen * cards.under(start - scroll, edge, d * 0.6f), soft, 0f, 0f, date, brief)
        if (all.isEmpty() && seen > 0f) { dateInk.alpha = (215 * seen).toInt(); c.drawText(date, left, start + 21f * d, dateInk) }
        c.save(); c.clipRect(0f, 0f, w.toFloat(), low)
        cards.draw(c, all, w, start + 42f * d + song + 40f * d * album - scroll, low, low, seen, soft, 0f, 0f, true, 1f, edge)
        c.restore()
        music.draw(c, w, h, start + 42f * d - scroll, 1f, soft, 0f, 0f, cards.under(start + 42f * d - scroll, edge, d * 1.6f))
        scrollMax = (42f * d + song + cards.tall + 12f * d - (low - start)).coerceAtLeast(0f)
        if (all.isEmpty() && song() == null) c.drawText(L("Sin avisos", "No notifications"), w / 2f, h * 0.45f, empty)
        }
        c.restoreToCount(rows)
        // Una salida al del sistema: lo que aquí aún no se puede hacer.
        val label = if (Edition.huawei) L("Panel de Huawei", "Huawei panel") else L("Panel del sistema", "System panel"); val half = pillInk.measureText(label) / 2f + 16f * d; val cy = h - 52f * d
        // La pareja (texto y botón) va centrada.
        val shift = (17f + 5f) * d
        pill.set(w / 2f - half - shift, cy - 17f * d, w / 2f + half - shift, cy + 17f * d)
        door.set(pill.right + 10f * d, cy - 17f * d, pill.right + 44f * d, cy + 17f * d)
        val rest = seen * stay
        if (rest > 0f) {
            pane.draw(c, pill, 17f * d, soft, rest, 0f, 0f); pillInk.alpha = (235 * rest).toInt(); c.drawText(label, pill.centerX(), cy + 4.5f * d, pillInk)
            pane.draw(c, door, 17f * d, soft, rest, 0f, 0f); knobs(c, rest)
        }
        // Salen de donde está el botón y suben hasta el medio de la pantalla.
        val y = cy + (h * 0.5f - cy) * bare
        c.save(); val z = 0.36f + 0.64f * bare; c.scale(z, z, w / 2f, y)
        levels.draw(c, w, y + Levels.HIGH / 2f * d, soft, seen * ((out - 0.25f) / 0.6f).coerceIn(0f, 1f), peek, near); c.restore()
        c.restoreToCount(layer)
        c.restore()
        // En la muestra la barra de estado sigue a la vista y no hace falta otra hora.
        if (songs) drawTime(c, a, shown)
        drawPlate(c, w, h)
        c.restoreToCount(all0)

        removeCallbacks(wake)
        if (singing || cards.moving || !fling.isFinished) postInvalidateOnAnimation()
        else if (a > 0f) {
            // Quieto: hasta el próximo minuto o, si suena algo, hasta que avance su progreso.
            val turn = 60_000L - System.currentTimeMillis() % 60_000L + 20L; val beat = music.ticks()
            postDelayed(wake, if (beat > 0L) minOf(beat, turn) else turn)
        }
    }

    /** El dibujo del botón: dos deslizadores. */
    private fun knobs(c: Canvas, a: Float) {
        val x = door.centerX(); val y = door.centerY()
        pillInk.alpha = (235 * a).toInt(); pillInk.strokeWidth = 1.7f * d; pillInk.strokeCap = Paint.Cap.ROUND
        c.drawLine(x - 7f * d, y - 3.6f * d, x + 7f * d, y - 3.6f * d, pillInk); c.drawCircle(x + 2.6f * d, y - 3.6f * d, 2.7f * d, pillInk)
        c.drawLine(x - 7f * d, y + 3.6f * d, x + 7f * d, y + 3.6f * d, pillInk); c.drawCircle(x - 2.6f * d, y + 3.6f * d, 2.7f * d, pillInk)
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
                scrollFrom = scroll; from = amt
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
                speed?.addMovement(e)
                val dx = e.x - downX; val dy = e.y - downY
                if (levelling) { if (levels.move(-dy)) performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK); return true }
                if (!sideways && !rolling && !leaving && !scrubbing && (abs(dx) > 10f * d || abs(dy) > 10f * d)) {
                    moving = true
                    val flat = abs(dx) > abs(dy)
                    if (levelled) {
                        // Mueve la barra, sin saltar los primeros píxeles. Para recoger el panel se sube fuera de ellas.
                        levelling = true; uncover(); downY = e.y; return true
                    }
                    scrubbing = part == MusicCard.BAR && flat
                    if (!scrubbing) music.press(part, false)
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
                if (levelled) { if (levels.release(up)) uncover(); bars(true); if (peeks) { removeCallbacks(cover); postDelayed(cover, COVER_MS) }; levelled = false; levelling = false; if (amt < 1f) open(0f); return true }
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

    private var knob = 0; private var hush = false
    private fun tap(x: Float, y: Float, card: LockAlert?) {
        if (veiled) { bars(false); return }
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
            if (what == -1) onReply(n, soft) else if (what >= 0) onAct(n, what)
            return
        }
        if (cards.unfold(x, y)) { performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK); return }
        if (y > door.top - 8f * d && y < door.bottom + 8f * d && x > door.left - 5f * d && x < door.right + 10f * d) { performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK); bars(true); return }
        if (pill.contains(x, y)) { onSystem(); return }
        if (card != null) { performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK); onOpen(card); return }
        close(0f)
    }

    private companion object {
        /** Qué parte de la pantalla recorre el dedo para abrirlo entero. */
        const val REACH = 0.42f
        const val FOOT = 84f
        /** Lo que tardan las barras en guardarse solas. */
        private const val BARS_MS = 4000L
        /** Lo que tarda en volver el panel al soltar una barra. */
        private const val COVER_MS = 700L
        /** La hora con el panel abierto, en dp. */
        private const val BIG = 24f
        private const val SLIDE = 44f
        const val FULL = 0.985f
        const val SLIDE_MS = 340L
    }
}
