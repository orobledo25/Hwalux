package com.hwalux.launcher

import android.accessibilityservice.AccessibilityService
import android.animation.ValueAnimator
import android.app.KeyguardManager
import android.content.ComponentName
import android.content.Context
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.database.ContentObserver
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RadialGradient
import android.graphics.Shader
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.hardware.display.DisplayManager
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import android.view.Display
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.Surface
import android.view.View
import android.view.WindowManager
import android.view.animation.PathInterpolator
import kotlin.math.atan2
import kotlin.math.roundToInt

/**
 * Con el giro bloqueado, un botón que sale unos segundos al girar el teléfono. Tocarlo gira la pantalla solo esa vez: el bloqueo no se quita,
 * y al salir de la app o apagar la pantalla todo vuelve a como estaba. EMUI solo tiene algo así cuando se navega con botones.
 *
 * No toca el ajuste de giro del teléfono: una app puede no hacerle caso (YouTube pide vertical mientras está bloqueado, y no giraba). Lo
 * pide una ventana invisible por encima de ella, que además desaparece sola si Hwalux se cierra.
 *
 * El sensor se escucha solo con la pantalla encendida, el giro bloqueado y delante una app que puede girar; en el escritorio, nunca.
 */
internal class TurnButton(private val svc: AccessibilityService) : SensorEventListener {
    private val wm = svc.getSystemService(WindowManager::class.java)
    private val pm = svc.getSystemService(PowerManager::class.java)
    private val km = svc.getSystemService(KeyguardManager::class.java)
    private val sensors = svc.getSystemService(SensorManager::class.java)
    private val accel: Sensor? = sensors?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
    private val screen: Display? = svc.getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY)
    private val main = Handler(Looper.getMainLooper())
    private val d = svc.resources.displayMetrics.density
    private val memo = svc.getSharedPreferences("turn", Context.MODE_PRIVATE)

    private var locked = false
    /** El giro fijado ahora en el teléfono. */
    private var fixed = 0
    /** La postura que se pidió con el botón; -1: ninguna. */
    private var asked = -1
    /** La ventana invisible que la pide. */
    private var pin: View? = null

    private var front: ComponentName? = null
    /** La app de delante deja girar su pantalla. */
    private var able = false
    /** Pantallas que no giraron al pedirlo. */
    private val stiff = HashSet<ComponentName>()
    /** Las que vuelven a tumbarse solas al soltarlas. */
    private val clings = HashSet<ComponentName>()

    private var listening = false
    /** La postura que asoma, desde cuándo, y la que ya se da por buena. */
    private var maybe = -1
    private var since = 0L
    private var held = -1
    /** La postura para la que ya salió el botón: una vez por giro. */
    private var offered = -1

    private var disc: Disc? = null
    private val leave = Runnable { hide() }
    private val again = Runnable { settled() }

    private val changes = object : ContentObserver(main) {
        override fun onChange(self: Boolean) {
            val was = fixed; read()
            // Se quitó el bloqueo o se eligió otro giro: manda eso.
            if (asked >= 0 && (!locked || fixed != was)) giveBack()
            if (!locked) hide()
            refresh()
        }
    }

    private fun get(k: String, or: Int) = try { Settings.System.getInt(svc.contentResolver, k, or) } catch (_: Throwable) { or }
    private fun read() { locked = get(Settings.System.ACCELEROMETER_ROTATION, 1) == 0; fixed = get(Settings.System.USER_ROTATION, 0) }

    fun start() {
        read()
        for (k in arrayOf(Settings.System.ACCELEROMETER_ROTATION, Settings.System.USER_ROTATION)) try { svc.contentResolver.registerContentObserver(Settings.System.getUriFor(k), false, changes) } catch (_: Throwable) { }
        // La r290 cambiaba el ajuste del teléfono: si se quedó a medias, se devuelve.
        val old = memo.getInt(BASE, -1)
        if (old >= 0) { memo.edit().remove(BASE).apply(); if (Settings.System.canWrite(svc)) try { Settings.System.putInt(svc.contentResolver, Settings.System.USER_ROTATION, old) } catch (_: Throwable) { } }
        refresh()
    }

    fun stop() {
        main.removeCallbacks(again)
        try { svc.contentResolver.unregisterContentObserver(changes) } catch (_: Throwable) { }
        drop(); giveBack(); able = false; listen(false)
    }

    /** Hay otra pantalla delante. */
    fun moved(c: ComponentName) {
        if (c == front) { refresh(); return }
        val other = c.packageName != front?.packageName
        front = c; offered = -1; hide(); main.removeCallbacks(again)
        val home = c.packageName == svc.packageName && c.className == HomeActivity::class.java.name
        able = !home && c.packageName != RecentsGesture.EMUI_LAUNCHER && turns(c)
        // Era solo para la app anterior: otra puede ser solo vertical, y así se vería tumbada.
        if (home || other) giveBack()
        refresh()
        // Abierta con el teléfono ya girado: cuando termine de entrar.
        if (listening && held >= 0) main.postDelayed(again, LAND_MS)
    }

    /** Se apagó la pantalla. */
    fun asleep() { main.removeCallbacks(again); drop(); giveBack(); held = -1; offered = -1; refresh() }
    /** Se desbloqueó. */
    fun awake() = refresh()
    /** La pantalla cambió de postura, por el botón o por la propia app. */
    fun turned() { drop(); if (held == turn()) offered = -1 }

    private fun turn() = screen?.rotation ?: Surface.ROTATION_0

    /** Solo las que no piden nada en especial: las demás o están fijas, o ya giran por su cuenta aunque esté bloqueado. */
    private fun turns(c: ComponentName) = try {
        when (svc.packageManager.getActivityInfo(c, 0).screenOrientation) {
            ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED, ActivityInfo.SCREEN_ORIENTATION_USER, ActivityInfo.SCREEN_ORIENTATION_FULL_USER, ActivityInfo.SCREEN_ORIENTATION_BEHIND -> true
            else -> false
        }
    } catch (_: Throwable) { false }

    private fun refresh() = listen(locked && (able || asked >= 0) && pm.isInteractive && !km.isKeyguardLocked)

    private fun listen(on: Boolean) {
        if (on == listening || accel == null) return
        listening = on; maybe = -1
        if (!on) held = -1
        // Fuera del hilo principal: apuntarse es esperar al sistema, y pasa justo al abrir una app.
        val me = this
        Ears.run { if (on) sensors?.registerListener(me, accel, RATE_US, main) else sensors?.unregisterListener(me) }
    }

    override fun onAccuracyChanged(s: Sensor?, a: Int) {}
    override fun onSensorChanged(e: SensorEvent) {
        if (!listening) return
        val x = e.values[0]; val y = e.values[1]; val z = e.values[2]
        // Casi tumbado no se sabe hacia dónde mira.
        if ((x * x + y * y) * 4f < z * z) { maybe = -1; return }
        val a = Math.toDegrees(atan2(x, y).toDouble()).toFloat()
        val now = when { a > -30f && a < 30f -> Surface.ROTATION_0; a > 60f && a < 120f -> Surface.ROTATION_90; a > -120f && a < -60f -> Surface.ROTATION_270; else -> -1 }
        if (now < 0) { maybe = -1; return }
        val t = SystemClock.uptimeMillis()
        if (now != maybe) { maybe = now; since = t; return }
        if (now != held && t - since >= HOLD_MS) { held = now; settled() }
    }

    /** El teléfono lleva un momento en una postura. */
    private fun settled() {
        val now = turn()
        if (held < 0 || !listening) return
        if (held == now) { hide(); offered = -1; return }
        if (held == offered) return
        // La app se puso de lado por su cuenta (un video a pantalla completa): solo se ofrece volver, porque con el giro bloqueado se
        // quedaba así aunque el teléfono ya estuviera derecho.
        if (now != (if (asked >= 0) asked else fixed) && held != fixed) return
        if (asked < 0 && (!able || now == fixed && front in stiff)) return
        offered = held; Log.i("Hwalux", "giro: sale el botón, de $now a $held"); show(held, now)
    }

    private fun tap(to: Int) {
        val who = front
        hide()
        if (to == fixed) {
            giveBack()
            // Si sigue de lado, es la app quien lo pide.
            main.postDelayed({ if (front == who && asked < 0 && turn() != to) upright(to, who) }, LET_MS)
            return
        }
        ask(to)
        main.postDelayed({
            // No giró: esta pantalla no puede, aunque no lo diga. Se deja como estaba y no se vuelve a ofrecer.
            if (asked == to && front == who && turn() != to) { Log.i("Hwalux", "giro: esta pantalla no gira"); who?.let { stiff.add(it) }; giveBack(); refresh() }
        }, CHECK_MS)
    }

    /**
     * Una app que se queda de lado aunque ya no se le pida. Se la pone derecha un momento, para que salga de la pantalla completa, y se la
     * suelta: si no, su propio botón de ampliar dejaría de girar. La que vuelva a tumbarse sola se queda sujeta hasta salir de ella.
     */
    private fun upright(to: Int, who: ComponentName?) {
        ask(to); Log.i("Hwalux", "giro: la app seguía de lado")
        if (who in clings) return
        main.postDelayed({
            if (asked == to && front == who) {
                giveBack()
                main.postDelayed({ if (asked < 0 && front == who && turn() != to && held == to) { who?.let { clings.add(it) }; ask(to); Log.i("Hwalux", "giro: vuelve a tumbarse, se sujeta") } }, LET_MS)
            }
        }, FREE_MS)
    }

    private fun ask(to: Int) {
        val o = when (to) { Surface.ROTATION_90 -> ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE; Surface.ROTATION_270 -> ActivityInfo.SCREEN_ORIENTATION_REVERSE_LANDSCAPE; else -> ActivityInfo.SCREEN_ORIENTATION_PORTRAIT }
        val p = WindowManager.LayoutParams(1, 1, WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS, PixelFormat.TRANSLUCENT).apply {
            gravity = Gravity.TOP or Gravity.LEFT; fitInsetsTypes = 0; screenOrientation = o; title = "Hwalux giro fijo"
        }
        val old = pin
        try { if (old != null) wm.updateViewLayout(old, p) else { val v = View(svc); wm.addView(v, p); pin = v } } catch (t: Throwable) { Log.w("Hwalux", "giro: ${t.message}"); return }
        asked = to; Log.i("Hwalux", "giro: se pide $to")
    }

    /** La pantalla vuelve a quedar como la tenga la app de delante. */
    fun giveBack() { asked = -1; pin?.let { v -> pin = null; gone(v) } }

    // ---------------- El botón ----------------

    private fun show(to: Int, now: Int) {
        drop()
        val side = (to - now + 4) % 4
        val v = Disc(side * 90f) { tap(to) }
        val wide = svc.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        val size = (BOX * d).roundToInt()
        val p = WindowManager.LayoutParams(size, size, WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED, PixelFormat.TRANSLUCENT).apply {
            // Con el teléfono ya girado en la mano, queda abajo, cerca del pulgar, y lejos del borde donde se hacen los gestos.
            gravity = Gravity.BOTTOM or if (side == 1) Gravity.LEFT else Gravity.RIGHT
            x = (18f * d).roundToInt(); y = ((if (wide) 34f else 78f) * d).roundToInt()
            fitInsetsTypes = 0; layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            title = "Hwalux giro"
        }
        try { wm.addView(v, p) } catch (_: Throwable) { return }
        disc = v; v.go(1f)
        // Para volver se queda algo más: sin él no habría otra forma a mano.
        main.postDelayed(leave, if (asked >= 0 || now != fixed) BACK_MS else STAY_MS)
    }

    private fun hide() { main.removeCallbacks(leave); disc?.let { v -> disc = null; v.go(0f) { gone(v) } } }
    private fun drop() { main.removeCallbacks(leave); disc?.let { v -> disc = null; gone(v) } }
    private fun gone(v: View) { try { wm.removeViewImmediate(v) } catch (_: Throwable) { } }

    /** Un disco de cristal oscuro: se lee igual sobre un video negro que sobre una página blanca. [tilt]: cómo está girado quien lo mira. */
    internal class Disc(ctx: Context, private val icons: SysIcons, private val tilt: Float, private val act: () -> Unit) : View(ctx) {
        private val d = resources.displayMetrics.density
        private val r = 23f * d; private val c = BOX * d / 2f
        private val body = Paint(Paint.ANTI_ALIAS_FLAG).apply { shader = LinearGradient(0f, c - r, 0f, c + r, 0xE0303A66.toInt(), 0xE0161B36.toInt(), Shader.TileMode.CLAMP) }
        private val rim = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 1.1f * d; shader = LinearGradient(0f, c - r, 0f, c + r, 0x80C9D2FF.toInt(), 0x1FC9D2FF, Shader.TileMode.CLAMP) }
        private val shade = Paint(Paint.ANTI_ALIAS_FLAG).apply { shader = RadialGradient(c, c + 1.5f * d, r + 7f * d, intArrayOf(0x2E000000, 0x2E000000, 0), floatArrayOf(0f, 0.7f, 1f), Shader.TileMode.CLAMP) }
        internal var p = 0f
        private var run: ValueAnimator? = null

        init {
            isClickable = true; contentDescription = L("Girar la pantalla", "Rotate the screen")
            setOnClickListener { if (run?.isRunning != true || p > 0.5f) { setOnClickListener(null); performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK); act() } }
        }

        fun go(to: Float, end: (() -> Unit)? = null) {
            run?.cancel()
            run = ValueAnimator.ofFloat(p, to).apply {
                duration = if (to > 0f) 280L else 170L; interpolator = PathInterpolator(0.2f, 0f, 0f, 1f)
                addUpdateListener { p = it.animatedValue as Float; invalidate() }
                if (end != null) addListener(object : android.animation.AnimatorListenerAdapter() { override fun onAnimationEnd(a: android.animation.Animator) = end() })
                start()
            }
        }

        override fun drawableStateChanged() { super.drawableStateChanged(); invalidate() }

        public override fun onDraw(g: Canvas) {
            val a = (p * 255f).roundToInt().coerceIn(0, 255); if (a == 0) return
            val k = (0.82f + 0.18f * p) * if (isPressed) 0.94f else 1f
            g.save(); g.scale(k, k, c, c)
            shade.alpha = a; body.alpha = a; rim.alpha = a
            g.drawCircle(c, c + 1.5f * d, r + 7f * d, shade); g.drawCircle(c, c, r, body); g.drawCircle(c, c, r - 0.55f * d, rim)
            // El dibujo acompaña: llega girando hasta quedar derecho para quien tiene el teléfono de lado.
            g.rotate(tilt - 80f * (1f - p), c, c)
            icons.draw(g, SysIcons.Kind.ROTATE, c, c, 23f * d, 0xFFFFFFFF.toInt(), p)
            g.restore()
        }
    }
    private val icons by lazy { SysIcons() }
    private fun Disc(tilt: Float, act: () -> Unit) = Disc(svc, icons, tilt, act)

    companion object {
        const val ON = "turn_button"
        fun wanted(ctx: Context) = ctx.getSharedPreferences(HomeSettings.FILE, Context.MODE_PRIVATE).getBoolean(ON, false)
        private const val BASE = "base"
        private const val BOX = 66f
        /** Cinco lecturas por segundo: lo mínimo que da el sensor, y de sobra para saber cómo se sujeta. */
        private const val RATE_US = 200_000
        private const val HOLD_MS = 420L
        private const val LAND_MS = 650L
        private const val STAY_MS = 4500L
        private const val BACK_MS = 8000L
        private const val CHECK_MS = 1100L
        /** Lo que tarda una app en girar cuando se la suelta, y lo que se la sujeta derecha para que salga de la pantalla completa. */
        private const val LET_MS = 700L
        private const val FREE_MS = 1500L
    }
}
