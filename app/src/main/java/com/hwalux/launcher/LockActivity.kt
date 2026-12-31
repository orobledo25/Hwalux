package com.hwalux.launcher

import android.app.Activity
import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.graphics.Canvas
import android.graphics.RectF
import android.graphics.Matrix
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.graphics.RuntimeShader
import android.graphics.Typeface
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.os.SystemClock
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.widget.FrameLayout
import android.window.OnBackInvokedDispatcher
import kotlin.math.abs
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import kotlin.math.max
import kotlin.math.min

/**
 * Experimental. El reloj de cristal a toda la pantalla, delante del bloqueo de Huawei. No sustituye nada: el PIN, la huella
 * y la cara siguen siendo los del sistema, que está justo detrás. Deslizar hacia arriba pide desbloquear. Mantener pulsado
 * enseña «Personalizar»; no hace nada más, porque al coger el teléfono se pulsa sin querer. Si fallara, al cerrarse queda el bloqueo normal.
 */
class LockActivity : Activity() {
    private lateinit var view: LockView
    private lateinit var sheet: FrameLayout
    private val keyguard by lazy { getSystemService(KeyguardManager::class.java) }

    private val power by lazy { getSystemService(PowerManager::class.java) }

    /** Con la huella el aviso de desbloqueo puede tardar: también se mira directamente. */
    private val check = object : Runnable {
        override fun run() {
            if (isFinishing || parting || dark) return
            if (power.isInteractive && !keyguard.isKeyguardLocked) leave() else view.postDelayed(this, 250L)
        }
    }

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        setShowWhenLocked(true)
        window.setDecorFitsSystemWindows(false)
        @Suppress("DEPRECATION")
        window.statusBarColor = Color.TRANSPARENT
        @Suppress("DEPRECATION")
        window.navigationBarColor = Color.TRANSPARENT
        window.isNavigationBarContrastEnforced = false
        window.attributes = window.attributes.apply { layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS }
        // Al irse se transparenta sobre lo que hay detrás; mientras tanto lo tapa todo, como cualquier pantalla.
        window.setFormat(android.graphics.PixelFormat.TRANSLUCENT)
        window.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(Color.TRANSPARENT))
        val fast = FastRoll(this)
        view = LockView(this, fast, false, ::ask, ::customize) { n -> after = n; ask() }
        // Al salir de la cámara se vuelve aquí, no al bloqueo del teléfono: esta pantalla se queda debajo.
        view.onCamera = { camera() }
        sheet = FrameLayout(this).apply { addView(view); addView(fast); addView(night) }
        setContentView(sheet)
        onBackInvokedDispatcher.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT) { }
        showing = this
        hideBar()
        takeDark(intent)
    }

    /**
     * Bloquear con doble toque: el escritorio ya se fundió a negro y esta pantalla se abre encima, también en negro, antes de
     * bloquear. Así el bloqueo del sistema nace tapado y la pantalla se apaga como con el botón; si no, asomaba un momento.
     */
    private var dark = false
    private fun takeDark(i: Intent?) {
        if (i?.getBooleanExtra(DARK, false) != true) return
        i.removeExtra(DARK)
        disarm(); dark = true; dusk.cancel(); night.alpha = 1f
        view.viewTreeObserver.addOnPreDrawListener(object : android.view.ViewTreeObserver.OnPreDrawListener {
            override fun onPreDraw(): Boolean {
                view.viewTreeObserver.removeOnPreDrawListener(this)
                view.viewTreeObserver.registerFrameCommitCallback { night.postDelayed(darkLock, 48L) }
                return true
            }
        })
        view.invalidate()
        night.postDelayed(darkStuck, 2200L)
    }
    private val darkLock = Runnable { if (dark && !isFinishing && !RecentsGesture.lock()) darkStuck.run() }
    /** No llegó a apagarse: se quita y vuelve el escritorio. */
    private val darkStuck = Runnable { if (dark && power.isInteractive) { dark = false; night.alpha = 0f; end() } }
    override fun onNewIntent(i: Intent) { super.onNewIntent(i); takeDark(i) }

    /** Sin la barra de gestos: subir desde el borde pide desbloquear en vez de ir a Inicio. */
    private fun hideBar() = window.insetsController?.let {
        it.systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        // Con los iconos de Hwalux, la barra de estado del teléfono se guarda mientras se está aquí.
        it.hide(if (view.marks && !parting) WindowInsets.Type.systemBars() else WindowInsets.Type.navigationBars())
    }

    override fun onWindowFocusChanged(has: Boolean) { super.onWindowFocusChanged(has); if (has) hideBar(); edge(has); if (has) arm() else disarm() }

    /**
     * El tiempo de pantalla lo lleva esta pantalla. Si lo agotara el sistema, la escondería antes de apagar y durante un
     * momento, ya atenuada, se vería su bloqueo debajo; con el botón apaga primero y luego esconde. Así que atenúa ella al
     * mismo ritmo y apaga como el botón. Si no puede apagar, devuelve la cuenta al sistema.
     */
    private val night by lazy { View(this).apply { setBackgroundColor(Color.BLACK); alpha = 0f } }
    private var nightFrom = 0f; private var nightTo = 0f; private var nightFor = DIM_IN
    private val dusk: Timeline = Timeline { t, last ->
        val k = (t / nightFor).coerceIn(0f, 1f)
        night.alpha = nightFrom + (nightTo - nightFrom) * k * k * (3f - 2f * k)
        if (last && nightTo == 1f) night.post { sleepNow() }
    }
    private fun night(to: Float, s: Float) { nightFrom = night.alpha; nightTo = to; nightFor = s; dusk.start(s, 1f) }
    private var armed = false
    private var dimFor = 0L
    /** Se tocó desde que se encendió: se está usando. Si no, basta un vistazo. */
    private var touched = false
    private val dim = Runnable { if (armed) { night(DIM, DIM_IN); night.postDelayed(off, dimFor) } }
    private val off = Runnable { if (armed) night(1f, OFF_IN) }
    /** Se pidió apagar y no se apagó. */
    private val stuck = Runnable { disarm() }
    private fun arm() {
        if (isFinishing || parting || dark || !hasWindowFocus()) return
        val t = try { android.provider.Settings.System.getInt(contentResolver, android.provider.Settings.System.SCREEN_OFF_TIMEOUT, 30_000) } catch (_: Throwable) { -1 }
        if (t !in 5_000..30 * 60_000 || !RecentsGesture.available) { disarm(); return }
        // Encendida por un aviso o al levantar el teléfono, y sin tocarla: se apaga antes, como el bloqueo de siempre.
        val stay = if (touched) t.toLong() else min(t.toLong(), GLANCE)
        dimFor = min(7_000L, stay / 5L)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        armed = true
        night.removeCallbacks(dim); night.removeCallbacks(off); night.removeCallbacks(stuck)
        if (dusk.isRunning || night.alpha > 0f) night(0f, 0.2f)
        night.postDelayed(dim, stay - dimFor)
    }
    private fun disarm() {
        armed = false
        night.removeCallbacks(dim); night.removeCallbacks(off); night.removeCallbacks(stuck)
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        dusk.cancel(); if (!dark) night.alpha = 0f
    }
    private fun sleepNow() {
        if (!armed || !hasWindowFocus() || !RecentsGesture.lock()) { disarm(); return }
        night.postDelayed(stuck, 2500L)
    }
    /** Tocar es seguir usándolo: vuelve el brillo y la cuenta empieza otra vez. */
    override fun onUserInteraction() { super.onUserInteraction(); touched = true; if (armed) arm() }
    /** Con el PIN delante, el borde vuelve a ser del sistema. */
    private fun edge(on: Boolean) = RecentsGesture.edge(if (on) view else null)

    /** Desde cuándo está a la vista; 0 si la pantalla se apagó y aún no ha vuelto. */
    private var seenAt = 0L
    /** Suena el teléfono o hay una llamada: el reloj se aparta al momento. */
    private val audio by lazy { getSystemService(AudioManager::class.java) }
    private val modeWatch = AudioManager.OnModeChangedListener { m -> if (m != AudioManager.MODE_NORMAL && inCall()) aside(null) }
    /**
     * Una llamada: la pantalla del teléfono se abre encima y esta se queda debajo, sin cerrarse. Así, al colgar, lo que aparece es
     * el reloj y no el bloqueo de Huawei. Si nadie la tapa en un momento (llamada contestada en un auricular), se quita como antes.
     */
    private var callAway = false
    /** Es la pantalla de delante. */
    private var fore = false
    private val uncalled = Runnable {
        if (callAway && fore) { if (inCall()) hangUp(null) else { callAway = false; arm() } }
    }
    private fun inCall() = ringing || calls(this)
    private fun aside(full: android.app.PendingIntent?) {
        if (isFinishing) return
        if (parting || due || dark) { hangUp(full); return }
        callAway = true; after = null; opening = null; disarm()
        show(full)
        view.removeCallbacks(uncalled); view.postDelayed(uncalled, 1200L)
    }
    private fun show(full: android.app.PendingIntent?) {
        if (full != null) try {
            val o = android.app.ActivityOptions.makeCustomAnimation(this, 0, 0)
            if (Build.VERSION.SDK_INT >= 34) o.setPendingIntentBackgroundActivityStartMode(android.app.ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED)
            full.send(this, 0, null, null, null, null, o.toBundle())
        } catch (_: Throwable) { }
    }
    private fun hangUp(full: android.app.PendingIntent?) {
        if (isFinishing) return
        // Primero la pantalla de la llamada, mientras esta aún es la de delante; luego se va sin animación.
        show(full)
        after = null; opening = null; fade.cancel()
        ended = true
        finish()
        @Suppress("DEPRECATION")
        overridePendingTransition(0, 0)
    }

    override fun onResume() { super.onResume(); if (bringing) { bringing = false; return }; fore = true; touched = false; asking = false; val hid = covered; covered = false; view.hand = flyWanted(); val back = camAway; camAway = false; seenAt = SystemClock.uptimeMillis(); slept = false; watchDrawn(); hideBar(); LockMusic.listener = Runnable { view.noticed() }; LockMusic.start(this); view.wake(); view.removeCallbacks(check); check.run()
        Badges.ensureConnected(this); LockNotices.listener = Runnable { view.noticed() }; LockNotices.refresh()
        try { audio.addOnModeChangedListener(mainExecutor, modeWatch) } catch (_: Throwable) { }
        // Al colgar, la pantalla de la llamada puede irse un instante antes de que el teléfono la dé por terminada.
        val called = callAway; view.removeCallbacks(uncalled)
        if (inCall()) { callAway = true; view.postDelayed(uncalled, if (called) 900L else 300L) } else callAway = false
        if ((called || hid) && !back) view.instant()
        // De vuelta de la cámara: ya estaba a la vista, sin volver a nacer; la imagen de encima se va cuando esto ya se ve.
        if (back) { view.instant(); view.viewTreeObserver.registerFrameCommitCallback { view.post { RecentsGesture.cameraClosed() } } } else RecentsGesture.cameraClosed() }
    override fun onPause() { if (bringing && !isFinishing) { super.onPause(); return }; fore = false; disarm(); try { audio.removeOnModeChangedListener(modeWatch) } catch (_: Throwable) { }; edge(false); LockNotices.listener = null; LockMusic.listener = null; LockMusic.stop(); view.rest(); view.removeCallbacks(check); super.onPause() }
    /** Otra pantalla delante con el teléfono encendido (Inicio, una llamada): no se queda escondida debajo. */
    override fun onStop() { super.onStop()
        // Ya se apagó: a la vuelta se ve el reloj, sin el negro.
        if (dark && !power.isInteractive) { dark = false; night.removeCallbacks(darkLock); night.removeCallbacks(darkStuck); night.alpha = 0f }
        seenAt = 0L; drawn = false; slept = !power.isInteractive; if (slept) { opening = null; asking = false }; if (parting || due) end() else if (isFinishing) { if (!ended && !slept && !camAway && !callAway && keyguard.isKeyguardLocked) hidden() } else if (!slept && !camAway && !callAway) { if (keyguard.isKeyguardLocked) hidden() else leave() } }
    /** Otra pantalla la tapa con el teléfono aún bloqueado. */
    private var covered = false
    /** Se pidió desbloquear: lo que hay delante es el PIN. */
    private var asking = false
    /** Se cerró por su cuenta, no porque la quitara el sistema. */
    private var ended = false
    /**
     * Antes se cerraba, y el bloqueo de Huawei se quedaba a la vista hasta desbloquear. Ahora espera debajo: si es una alarma o la cámara,
     * reaparece sola al cerrarse; si no hay ninguna app delante, vuelve ella (ver [comeBack]).
     */
    private fun hidden() { covered = true; if (!asking) comeBackSoon(applicationContext) }
    /** Se abrió la cámara desde aquí. */
    private var camAway = false
    /**
     * Antes de abrir la cámara se guarda cómo se ve esta pantalla. Al volver con el gesto de inicio, el sistema pasa un
     * instante por su bloqueo: esa imagen lo tapa hasta que esta pantalla vuelve a estar dibujada debajo.
     */
    private fun camera() {
        camAway = true
        val v = window.decorView
        val shot = try { android.graphics.Bitmap.createBitmap(v.width, v.height, android.graphics.Bitmap.Config.ARGB_8888) } catch (_: Throwable) { null }
        if (shot == null) { RecentsGesture.cameraOpened(null); LockKeys.camera(this); return }
        try {
            android.view.PixelCopy.request(window, shot, { r ->
                RecentsGesture.cameraOpened(if (r == android.view.PixelCopy.SUCCESS) shot else null)
                LockKeys.camera(this)
            }, android.os.Handler(mainLooper))
        } catch (_: Throwable) { RecentsGesture.cameraOpened(null); LockKeys.camera(this) }
    }
    /** Desde la cámara se desbloqueó (para ver la galería): ya no hace falta, y no se enseña ni un momento. */
    override fun onStart() { super.onStart(); if ((camAway || callAway || covered) && !keyguard.isKeyguardLocked) { sheet.alpha = 0f; RecentsGesture.cameraClosed(); end() } }

    /** Se detuvo al apagarse la pantalla, no porque otra la tapara. */
    private var slept = false
    /** Ya hay algo suyo en la pantalla desde que volvió; antes no puede tapar nada. */
    private var drawn = false
    /** Se desbloqueó antes de estar dibujada, como con la huella sin encender antes la pantalla. */
    private var due = false
    private val giveUp = Runnable { if (!parting) end() }
    private fun watchDrawn() {
        if (drawn) return
        val tree = view.viewTreeObserver
        tree.addOnPreDrawListener(object : android.view.ViewTreeObserver.OnPreDrawListener {
            override fun onPreDraw(): Boolean {
                view.viewTreeObserver.removeOnPreDrawListener(this)
                view.viewTreeObserver.registerFrameCommitCallback { view.postDelayed({ if (seenAt != 0L) { drawn = true; if (due && !part()) end() } }, 16L) }
                return true
            }
        })
        view.invalidate()
    }
    override fun onDestroy() {
        if (showing === this) { showing = null; parting = false }
        fade.cancel(); view.removeCallbacks(begin); view.removeCallbacks(giveUp); view.removeCallbacks(uncalled)
        super.onDestroy()
    }

    /** El aviso que se tocó: se abre al terminar de desbloquear. */
    private var after: LockAlert? = null
    /** Se pidió desbloquear deslizando o tocando un aviso, y no con el dedo en el lector. */
    private var slid = false
    private fun still() { slid = false; after = null; view.settle(); asking = false; if (covered) hidden() }

    /** El editor cambia el bloqueo y abre la galería: antes hay que desbloquear. Se cancela igual que un aviso tocado. */
    private fun customize() {
        android.util.Log.i("Hwalux", "bloqueo: personalizar, al desbloquear")
        val go = android.app.PendingIntent.getActivity(this, 0, Intent(this, LockEditor::class.java), android.app.PendingIntent.FLAG_IMMUTABLE)
        after = LockAlert("", "", "", null, "", "", 0L, 1, go, null, emptyList()); ask()
    }

    private fun ask() {
        slid = true
        if (!keyguard.isKeyguardLocked) { leave(); return }
        asking = true
        keyguard.requestDismissKeyguard(this, object : KeyguardManager.KeyguardDismissCallback() {
            override fun onDismissSucceeded() = leave()
            override fun onDismissCancelled() = still()
            override fun onDismissError() = still()
        })
    }

    private fun leave() {
        if (isFinishing || parting || due) return
        edge(false)
        byTouch = !slid; slid = false
        val n = after; after = null
        if (!keyguard.isKeyguardLocked) {
            LockSound.unlocked()
            // Bloqueado con doble toque y desbloqueado antes de apagarse del todo: el negro seguía puesto y tapaba el escritorio naciendo.
            val black = dark
            if (black) { dark = false; night.removeCallbacks(darkLock); night.removeCallbacks(darkStuck) }
            opening = n?.takeIf { it.open != null }
            quick = black || seenAt == 0L || SystemClock.uptimeMillis() - seenAt < 350L
            if (quick) view.hush()
            if (black) night.alpha = 0f
            // Con un aviso, lo siguiente es su app: una lámina de su color lo tapa todo hasta que está delante.
            val open = opening
            if (open != null && RecentsGesture.openCovered(open.pkg, open.icon) { end() }) { parting = true; disarm(); return }
            if (drawn) { if (part()) return }
            // Sin dibujar, o volviendo aún de la pantalla apagada: en cuanto lo esté.
            else if (seenAt != 0L || slept) { due = true; view.postDelayed(giveUp, 400L); return }
        }
        end()
    }

    /** El aviso tocado, hasta que esta pantalla se haya desvanecido: abrirlo antes la cerraría a la vista. */
    private var opening: LockAlert? = null
    private fun openNotice() {
        val n = opening ?: return; opening = null
        send(this, n)
    }

    /**
     * Estaba a la vista. Si se cerrara ahora, el sistema la animaría a su manera, sin hacer caso de que se le pida lo contrario:
     * un cuadro encogida sobre un fondo casi blanco, con el escritorio aún sin salir. En vez de eso deja ver lo que hay detrás,
     * se desvanece encima cuando ya está dibujado y se cierra cuando no queda nada de ella que animar.
     */
    private fun part(): Boolean {
        if (!setTranslucent(true)) return false
        parting = true; due = false; view.removeCallbacks(giveUp); disarm()
        // La barra de verdad vuelve a la vez que los iconos de aquí se van.
        if (view.marks) window.insetsController?.show(WindowInsets.Type.statusBars())
        window.addFlags(WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE)
        // El escritorio avisa en cuanto está dibujado; una app no puede, así que se le da un margen. Con la huella directa tarda más:
        // vuelve mientras se enciende la pantalla (la Galería, 0,3 s), y si el reloj se fuera antes se vería el fondo del teléfono.
        // Y con la animación del sistema encendida, la app entra de lado: hasta que casi ha llegado, se queda el reloj.
        val app = HomeActivity.current?.underLock != true
        view.postDelayed(begin, max(if (quick) 380L else 260L, if (app) RecentsGesture.slideMs(this) + 60L else 0L))
        bringHome()
        return true
    }
    /** Se está trayendo el escritorio: la pausa y la vuelta de esta pantalla son solo de paso. */
    private var bringing = false
    /**
     * Al transparentarse, el sistema trae el escritorio con su animación: entra de lado durante medio segundo, a la vista a través
     * del reloj, y se corta cuando este se cierra. Pidiéndolo aquí sin animación, y esta pantalla otra vez encima, sale ya en su
     * sitio. Solo si es lo que hay detrás: con una app, la quitaría de delante.
     */
    private fun bringHome() {
        if (HomeActivity.current?.underLock != true) return
        val quiet = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION or Intent.FLAG_ACTIVITY_NO_USER_ACTION
        try {
            bringing = true
            startActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME).setPackage(packageName).putExtra(QUIET, true).addFlags(quiet))
            startActivity(Intent(this, LockActivity::class.java).addFlags(quiet or Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS))
        } catch (t: Throwable) { bringing = false; android.util.Log.w("Hwalux", "Escritorio tras el bloqueo", t) }
    }
    private val begin = Runnable { fading() }
    private fun fading() {
        view.removeCallbacks(begin)
        if (isFinishing || fade.isRunning) return
        // Con reloj en el escritorio, la hora vuela hasta él mientras lo demás se desvanece.
        val home = HomeActivity.current
        flying = !quick && opening == null && view.hand && home != null && flyWanted()
        if (flying) { home?.holdClock(0f); view.flyTo(target); span = getSharedPreferences(HomeSettings.FILE, MODE_PRIVATE).getInt("lock_fly_ms", FLY_MS) / 1000f }
        else span = if (quick || view.bare || opening != null) 0.18f else 0.34f
        fade.start(span, 1f)
    }
    private var span = 0.34f
    private var flying = false
    /** El vuelo de la hora al escritorio: encendido en Ajustes y con un reloj de la misma forma en la página que se abrirá. */
    private fun flyWanted(): Boolean {
        if (!getSharedPreferences(HomeSettings.FILE, MODE_PRIVATE).getBoolean("lock_fly", true)) return false
        val style = LockLook.load(this).style
        return HomeActivity.current?.clockDigits(target) { s, rows -> LockLook.matches(style, s, rows) } == true
    }
    private val target = android.graphics.RectF()
    private val fade: Timeline = Timeline { t, last ->
        val k = (t / span).coerceIn(0f, 1f)
        if (flying) {
            view.fly = k
            // El reloj del escritorio aparece donde llega la hora, a la vez que ella se va.
            val a = ((k - 0.7f) / 0.3f).coerceIn(0f, 1f)
            HomeActivity.current?.holdClock(if (last) 1f else a * a * (3f - 2f * a))
        } else sheet.alpha = 1f - k * k * (3f - 2f * k)
        // Un cuadro más, ya sin nada a la vista, antes de cerrarse.
        if (last) sheet.post { end() }
    }
    private fun end() {
        if (isFinishing) return
        openNotice()
        ended = true
        finish()
        @Suppress("DEPRECATION")
        overridePendingTransition(0, 0)
    }

    companion object {
        /** Iconos de estado propios en esta pantalla, encendidos de serie. */
        const val MARKS = "lock_marks"
        fun marksWanted(ctx: Context) = ctx.getSharedPreferences(HomeSettings.FILE, Context.MODE_PRIVATE).getBoolean(MARKS, true)
        private var showing: LockActivity? = null
        val present get() = showing?.isFinishing == false
        /** Marca del escritorio traído al desbloquear. */
        const val QUIET = "hwalux.quiet"
        /** Se está yendo: lo de detrás ya se ve a través, aunque aún no sea lo de delante. */
        var parting = false
            private set
        /** Espera debajo de una llamada. */
        val below get() = showing?.callAway == true
        /** Lo último fue un desbloqueo con la huella: nadie deslizó. */
        var byTouch = false
            private set
        /** Se desbloqueó sin llegar a mirar el reloj. */
        var quick = false
            private set
        /** Cuánto oscurece el velo al atenuarse, y lo que tarda en llegar a él o al negro. */
        private const val DIM = 0.55f
        private const val DIM_IN = 0.5f
        private const val OFF_IN = 0.35f
        /** Lo que dura encendido el reloj si nadie lo toca, en ms (o el tiempo de pantalla del teléfono, si es menor). */
        private const val GLANCE = 12_000L
        private const val DARK = "hwalux.dark"
        /** Lo que dura de partida el vuelo de la hora hasta el reloj del escritorio, en milisegundos (se cambia en Ajustes). */
        const val FLY_MS = 520

        /** Para el doble toque: se abre ya en negro y bloquea ella en cuanto tapa la pantalla. */
        fun sleepDark(ctx: Context): Boolean = try {
            ctx.startActivity(Intent(ctx, LockActivity::class.java).putExtra(DARK, true)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION or Intent.FLAG_ACTIVITY_NO_USER_ACTION or Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS))
            true
        } catch (_: Throwable) { false }
        /** Lo de detrás es el escritorio: avisará él. El tope es por si no lo hiciera. */
        fun homeComing() { showing?.let { it.view.removeCallbacks(it.begin); it.view.postDelayed(it.begin, 700L) } }
        /** El escritorio ya está dibujado debajo. */
        fun homeDrawn() { if (parting) showing?.fading() }

        fun wanted(ctx: Context) = ctx.getSharedPreferences(HomeSettings.FILE, Context.MODE_PRIVATE).getBoolean("lock_clock", false)
        /** Encendido y con Hwalux de launcher predeterminado: con otro, el bloqueo vuelve a ser el del teléfono. */
        fun active(ctx: Context) = wanted(ctx) && RecentsGesture.serves

        fun close() { showing?.let { if (it.callAway && !it.fore) it.end() else it.leave() } }

        /**
         * Desde la cámara abierta en el bloqueo se fue a Inicio. Con el bloqueo puesto el sistema enseñaría el suyo:
         * el reloj vuelve delante, como al salir con el gesto de atrás.
         */
        fun backFromCamera(ctx: Context): Boolean {
            val a = showing ?: return false
            if (!a.camAway && !a.covered || a.isFinishing || !a.keyguard.isKeyguardLocked) return false
            return try {
                ctx.startActivity(Intent(ctx, LockActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION or Intent.FLAG_ACTIVITY_NO_USER_ACTION))
                true
            } catch (_: Throwable) { false }
        }

        /**
         * Se volvió al escritorio con el teléfono aún bloqueado, desde algo que se veía encima: una videollamada, por ejemplo. El sistema
         * enseña entonces su bloqueo, y ahí se quedaba hasta apagar la pantalla. Una llamada que suena o la del teléfono no se tocan.
         */
        fun homeLocked(ctx: Context): Boolean {
            if (backFromCamera(ctx)) return true
            // El que espera debajo sabe volver solo; el de una llamada, no: cree que ella sigue delante.
            val a = showing
            if (a != null && (!a.callAway || a.fore || a.isFinishing)) return false
            RecentsGesture.wentHome()
            return restore(ctx, "al ir a Inicio")
        }

        /** Entra una llamada (aviso de categoría llamada): fuera el reloj, y delante la pantalla del teléfono para contestar. */
        fun calling(key: String, full: android.app.PendingIntent?) {
            // El aviso se reescribe varias veces mientras suena: la pantalla de la llamada se trae una sola vez.
            if (ringing && key == ringKey) return
            ringKey = key; rangAt = SystemClock.uptimeMillis()
            showing?.let { a -> a.view.post { a.aside(full) } }
            LockAway.calling()
        }
        /** El aviso de la llamada que suena. Con tope, por si el sistema no dijera que se quitó. */
        private var ringKey: String? = null
        private var rangAt = 0L
        private val ringing get() = ringKey != null && SystemClock.uptimeMillis() - rangAt < 120_000L
        fun silent(key: String?) { if (key == null || key == ringKey) ringKey = null }

        /**
         * Se colgó. Normalmente el reloj ya está debajo y aparece solo; si no lo estaba (se bloqueó durante la llamada), se abre,
         * para que no quede a la vista el bloqueo del teléfono.
         */
        fun callOver(ctx: Context) {
            val a = showing
            if (a != null && (a.fore || a.camAway)) return
            if (ctx.getSystemService(KeyguardManager::class.java).isKeyguardLocked) open(ctx)
        }

        /** Abre lo que traiga el aviso. */
        internal fun send(ctx: Context, n: LockAlert) = try {
            val o = android.app.ActivityOptions.makeCustomAnimation(ctx, 0, 0)
            if (Build.VERSION.SDK_INT >= 34) o.setPendingIntentBackgroundActivityStartMode(android.app.ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED)
            n.open?.send(ctx, 0, null, null, null, null, o.toBundle()); LockNotices.opened(n)
        } catch (_: Throwable) { }

        private val main = android.os.Handler(android.os.Looper.getMainLooper())
        /**
         * LA REGLA: con el teléfono bloqueado, si no hay nada a la vista que deba estar encima (una llamada, una alarma, la cámara o el
         * PIN), lo que se ve es el reloj. Todos los caminos por los que el sistema lo quita de en medio acaban aquí; antes cada uno
         * tenía su arreglo, y siempre quedaba otro que dejaba el bloqueo de Huawei a la vista. [why] es para el registro.
         */
        private fun restore(ctx: Context, why: String, lit: Long = 0L): Boolean {
            val a = showing
            if (!active(ctx) || a != null && (a.fore || a.asking || parting)) return false
            if (!ctx.getSystemService(KeyguardManager::class.java).isKeyguardLocked) return false
            val over = if (lit > 0L) RecentsGesture.over(ctx, lit) else null
            val busy = if (ringing) "suena" else if (over != null) over else if (calls(ctx)) "llamada" else if (LockNotices.urgent()) "aviso urgente" else null
            android.util.Log.i("Hwalux", "bloqueo sin reloj $why: ${busy ?: "vuelve"}")
            if (busy != null) return false
            open(ctx)
            return true
        }
        private fun awake(ctx: Context) = ctx.getSystemService(PowerManager::class.java).isInteractive

        /** Las veces que el reloj ha vuelto por su cuenta desde que se encendió: con tope, para no pelearse con el sistema. */
        private var returns = 0
        private var redone = false
        /** Se apagó la pantalla: se empieza de cero. */
        fun dimmed() { returns = 0; redone = false; main.removeCallbacksAndMessages(null) }

        /** Desde fuera de la pantalla: al ir a Inicio con el teléfono bloqueado, el sistema no la tapa, la elimina. */
        private fun comeBackSoon(ctx: Context) { main.removeCallbacksAndMessages(null); main.postDelayed({ if (returns < 1 && awake(ctx) && RecentsGesture.ownInFront && restore(ctx, "al quitarlo el sistema")) returns++ }, 250L) }

        /**
         * Se encendió la pantalla. El reloj ya debería estar delante; si otra app abrió una ventana justo al bloquear, el sistema lo
         * quitó de en medio y enseña su propio bloqueo, y ahí se quedaba hasta desbloquear.
         */
        fun lit(ctx: Context) {
            returns = 0
            val at = SystemClock.uptimeMillis()
            if (active(ctx)) main.postDelayed({ if (returns < 1 && awake(ctx) && restore(ctx, "al encender", at)) returns++ }, LIT_MS)
        }

        /** Se quitó el aviso de una llamada o de una alarma: lo que hubiera encima se va, y debajo tiene que estar el reloj. */
        fun over(ctx: Context, pkg: String) {
            // Al contestar, el aviso de la llamada se cambia por otro: si aún tiene uno, sigue en marcha.
            main.postDelayed({ if (returns < 3 && awake(ctx) && pkg !in LockNotices.callers() && RecentsGesture.leftBy(pkg) && restore(ctx, "al acabar un aviso")) returns++ }, 900L)
        }

        /** Lo que se le da al reloj, o a una alarma, para salir por su cuenta al encenderse la pantalla. */
        private const val LIT_MS = 300L

        /**
         * Hay una llamada que necesita la pantalla. Una de internet que va de fondo (Meet en miniatura, con el escritorio delante) no
         * enseña nada sobre el bloqueo: sin el reloj, lo que se veía durante toda la llamada era el bloqueo de Huawei.
         */
        private fun calls(ctx: Context): Boolean {
            val mode = ctx.getSystemService(AudioManager::class.java).mode
            return mode != AudioManager.MODE_NORMAL && !(mode == AudioManager.MODE_IN_COMMUNICATION && RecentsGesture.callBehind)
        }

        /**
         * Otra app abrió una pantalla con el teléfono bloqueado y a oscuras. Se repone ya, antes de que nadie mire: esperando a
         * encender, el bloqueo de Huawei se veía cerca de un segundo. Una vez por apagado.
         */
        fun buried(ctx: Context) {
            if (redone) return
            main.postDelayed({ if (!redone && !awake(ctx) && showing?.camAway != true && restore(ctx, "a oscuras")) redone = true }, 500L)
        }

        /** Al apagarse la pantalla, para que ya esté cuando se encienda. Solo con un bloqueo de verdad y sin una llamada. */
        fun open(service: Context) {
            if (!active(service)) return
            val lock = service.getSystemService(KeyguardManager::class.java)
            if (!lock.isDeviceSecure) return
            // Se apagó y se desbloqueó con la huella antes de llegar aquí: asomaría encima del escritorio.
            if (service.getSystemService(PowerManager::class.java).isInteractive && !lock.isKeyguardLocked) return
            if (calls(service)) return
            // Suena una llamada y el reloj ya espera debajo: no se pone encima de ella.
            if (ringing && showing?.callAway == true) return
            try {
                service.startActivity(Intent(service, LockActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION or Intent.FLAG_ACTIVITY_NO_USER_ACTION or Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS))
            } catch (t: Throwable) { android.util.Log.w("Hwalux", "Bloqueo", t) }
        }
    }
}

/** La luz de Hwalux con la hora grande. [editing]: es la muestra del editor, que no se desliza ni enseña la ayuda. */
internal class LockView(ctx: Context, private val fast: FastRoll, private val editing: Boolean, private val onUp: () -> Unit, private val onHold: (() -> Unit)?, /** En el editor: el fondo que se está probando. */ private val wall: Wallpaper.LockWall? = null, private val onNotice: (LockAlert) -> Unit = {}) : android.widget.FrameLayout(ctx) {
    private val d = resources.displayMetrics.density
    private val dark = Prefs.isDark(ctx)
    private val palette = wall?.palette ?: Palettes.index(ctx)
    private val light = RuntimeShader(Shaders.LIGHT)
    private val lightPaint = Paint().apply { shader = light }
    private val backdrop = SoftBackdrop()
    private val still = FloatArray(3)
    /** El fondo del bloqueo cuando no es la luz: uno de cristal o una foto. */
    private var scene: android.graphics.Bitmap? = null
    private val sceneRect = android.graphics.RectF()
    private val scenePaint = Paint(Paint.FILTER_BITMAP_FLAG)
    /** Una foto se queda quieta y con su encuadre. */
    private var framed = false
    /** Cuánto se oscurece una foto, de 0 a 1: la hora y los avisos son claros y tienen que leerse también sobre la nieve. */
    private var veil = 0f
    /** Profundidad: la persona de la foto, que Hwalux recorta en el teléfono, delante de la hora. */
    private var front: android.graphics.Bitmap? = null
    private val frontPaint = Paint(Paint.FILTER_BITMAP_FLAG)

    /** Encuadrando una foto: se ve este mismo reloj sobre ella. La foto y el velo los dibuja quien encuadra, debajo. */
    class Guest(val photo: android.graphics.Bitmap, /** La misma, pequeña y en memoria, para el desenfoque. */ val small: android.graphics.Bitmap) {
        val rect = android.graphics.RectF()
        var veil = 0f
        /** La persona (solo transparencia) y cuánto se ve delante de la hora. */
        var person: android.graphics.Bitmap? = null
        var front = 0f
        var moving = false
    }
    var guest: Guest? = null
        set(v) { field = v; if (v != null) { scene = v.photo; framed = true }; invalidate() }
    private val keep = Paint(Paint.FILTER_BITMAP_FLAG).apply { xfermode = android.graphics.PorterDuffXfermode(android.graphics.PorterDuff.Mode.DST_IN) }
    /** Cuánto se oscurece en el bloqueo una foto así de clara. */
    fun veilFor(lightness: Float) = max(if (dark) 0.2f else 0f, (lightness - 0.42f) * 0.7f)

    /** Solo enseña la foto de [guest]: ni carga la del bloqueo ni su recorte, que llegarían tarde y la pisarían. */
    var hosted = false
    /** Solo vale el último recorte pedido. */
    private var asks = 0
    private val again = Runnable { loadScene() }
    private fun loadScene() {
        if (hosted) return
        val m = wall?.shows(context) ?: Wallpaper.lockMode(context)
        if (m == Wallpaper.MODE_LIGHT) { scene = null; front = null; backed = true; return }
        val app0 = context.applicationContext
        // El recorte es el de la foto puesta: con otra a prueba, no vale.
        if (m == Wallpaper.MODE_PHOTO && (wall == null || wall.mode == Wallpaper.lockWall(context).mode)) { val t = trial; val n = ++asks; Thread { val f = Depth.front(app0, t); post { if (n == asks) { front = f; invalidate() } } }.start() } else front = null
        val photo = m == Wallpaper.MODE_PHOTO
        fun put(b: android.graphics.Bitmap?) {
            if (b !== scene) veil = if (!photo || b == null) 0f else max(if (dark) 0.2f else 0f, (Wallpaper.lightness(b) - 0.42f) * 0.7f)
            pale = if (photo || b == null) 0f else Wallpaper.lightness(b)
            framed = photo; scene = b; backed = true; invalidate()
        }
        if (wall != null) { Thread { val b = Wallpaper.trial(app0, wall); post { put(b) } }.start(); return }
        Wallpaper.lockReady(context)?.let { put(it); return }
        val app = context.applicationContext
        Thread { val b = Wallpaper.lockPicture(app); post { put(b) } }.start()
    }
    /** Ya tiene su fondo. */
    private var backed = false
    /** Se llama una vez, cuando ya se ven su fondo y su hora: el editor funde ahí el anterior. */
    var onShown: (() -> Unit)? = null
    private val tilt = TiltSensor(ctx)
    private val glass = ClockGlass(d) { invalidate() }
    /** Linterna y cámara, abajo a los lados. */
    private val keys = LockKeys(ctx, d, dark) { quick(700L); invalidate() }
    private var keysShown = false
    /** El botón que se está pulsando, y si ya hizo lo suyo. */
    private var keyOn = LockKeys.NONE
    private var keyDone = false
    private val keyHold = Runnable { fireKey() }
    /** Qué hacer con la cámara; por defecto, abrirla. */
    var onCamera: () -> Unit = { LockKeys.camera(context) }
    /** Un aviso corto abajo, como «Mantén pulsado». */
    private var nudgeText = ""
    private var nudgeAt = 0L
    private fun nudge(t: String) { nudgeText = t; nudgeAt = SystemClock.uptimeMillis(); quick(2200L); invalidate() }
    private fun fireKey() {
        val k = keyOn; if (k == LockKeys.NONE) return
        keyDone = true
        performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
        keys.fire(k)
        if (k == LockKeys.TORCH) { if (!keys.toggleTorch()) nudge(L("La linterna no está disponible ahora", "The flashlight isn’t available right now")) }
        else { keys.fire(k); keys.press(k, false); onCamera() }
    }
    private val digits = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeJoin = Paint.Join.ROUND; strokeCap = Paint.Cap.ROUND }
    private fun small(size: Float) = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE; textSize = size * d
        typeface = Typeface.create(Typeface.DEFAULT, 400, false); setShadowLayer(4f * d, 0f, 0.5f * d, 0x2E000000)
    }
    private val line = small(14f)
    /** La fecha y el clima de «Bloque»: una línea grande encima de la hora. */
    private val head = small(19f)
    private val hint = small(12f).apply { textAlign = Paint.Align.CENTER }
    /** El icono del clima, sin color: acompaña a la fecha en vez de destacar. */
    private val plain = Paint().apply { colorFilter = ColorMatrixColorFilter(ColorMatrix(floatArrayOf(0f, 0f, 0f, 0f, 255f, 0f, 0f, 0f, 0f, 255f, 0f, 0f, 0f, 0f, 255f, 0f, 0f, 0f, 0.62f, 0f))) }
    private val bright = Paint().apply { colorFilter = ColorMatrixColorFilter(ColorMatrix(floatArrayOf(0f, 0f, 0f, 0f, 255f, 0f, 0f, 0f, 0f, 255f, 0f, 0f, 0f, 0f, 255f, 0f, 0f, 0f, 0.92f, 0f))) }
    private val plainInk = tinted(0.70f)
    private val brightInk = tinted(0.92f)
    private fun tinted(a: Float) = Paint().apply { colorFilter = ColorMatrixColorFilter(ColorMatrix(floatArrayOf(0f, 0f, 0f, 0f, 27f, 0f, 0f, 0f, 0f, 31f, 0f, 0f, 0f, 0f, 46f, 0f, 0f, 0f, a, 0f))) }
    /** Lo claro que es el fondo de cristal; 0 con una foto, que ya lleva su velo. */
    private var pale = 0f
    /** Lo que se escribe sobre el fondo, en tinta oscura: en blanco se perdía sobre los fondos claros. Con el álbum abierto, blanco. */
    var inked = false
        private set
    private fun ink() {
        val on = !dark && guest == null && !music.spreading && (if (scene == null) Palettes.lightness(palette) > 0.76f else pale > 0.68f)
        if (on == inked) return
        inked = on
        for (p in arrayOf(line, head, hint)) {
            p.color = if (on) 0xFF1B1F2E.toInt() else Color.WHITE
            if (on) p.setShadowLayer(3f * d, 0f, 0f, 0x73FFFFFF) else p.setShadowLayer(4f * d, 0f, 0.5f * d, 0x2E000000)
        }
        keys.inked = on; cards.inked = on
    }
    private val clockFormat = SimpleDateFormat(Lang.hours(ctx) + " mm", Locale.getDefault())
    private val dateFormat = Lang.longDate()
    private val dayFormat = Lang.day()
    /** En el editor: el reloj que se está probando, aún sin guardar. */
    var trial: LockLook? = null
        set(v) { field = v; if (awake) look() }
    private fun picked() = trial ?: LockLook.load(context)
    private var look = LockLook.load(ctx)
    private val cards = NoticeCards(d, dark, { gone -> if (editing) examples = LockNotices.without(examples, gone) else LockNotices.dismiss(gone); settleList() }) { invalidate() }

    /** 0: el reloj a sus anchas; 1: recogido arriba, con los avisos debajo. */
    private var crowd = 0f
    /** El reloj se encoge con avisos o con la tarjeta de música arriba; la píldora de abajo no le quita sitio. */
    private val crowded get() = if (alerts().isNotEmpty() || song() != null && music.raised) 1f else 0f
    private val music = MusicCard(d, dark) { invalidate() }
    private var demo: LockTrack? = null
    private fun song() = if (editing) { if (showing) demo else null } else if (LockMusic.wanted(context)) LockMusic.lockTrack(context) else null
    /** En el editor, los de ejemplo; se quedan puestos al irse para que se despidan con su animación. */
    private var examples: List<LockAlert> = emptyList()
    /** La lista completa: deslizar hacia abajo la abre. [full]: cuánto se ha abierto; [scroll]: cuánto se ha recorrido, en px. */
    private var listing = false
    private var full = 0f
    private val unroll = Spring { v -> full = v; invalidate() }
    private var scroll = 0f
    private val fling = android.widget.OverScroller(ctx)
    private var pulling = false
    private var rolling = false
    private var scrollFrom = 0f
    /** Dónde empieza y cuánto mide lo que se recorre. */
    private var listTop = 0f
    private var listTall = 0f
    private val scrollMax get() = max(0f, listTall - (height * 0.93f - listTop))
    private fun list(on: Boolean, v: Float = 0f) {
        if (on && !listing) performHapticFeedback(android.view.HapticFeedbackConstants.GESTURE_START)
        listing = on; quick(1200L)
        if (!on) { cards.fold(); fling.forceFinished(true); if (scroll != 0f) { fling.startScroll(0, scroll.toInt(), 0, -scroll.toInt(), 260) } }
        unroll.start(full, if (on) 1f else 0f, v, 0.46f, 0.86f, 0.001f)
    }
    /** Al quitar avisos: si no queda ninguno se cierra y, si la lista encoge, no se queda a medio recorrer. */
    private fun settleList() { quick(900L); if (alerts().isEmpty()) { if (listing) list(false) } else post { if (listing && scroll > scrollMax) { fling.forceFinished(true); fling.startScroll(0, scroll.toInt(), 0, (scrollMax - scroll).toInt(), 320); invalidate() } } }
    var help = L("Desliza hacia arriba para desbloquear", "Swipe up to unlock")
    private var showing = false
    private fun alerts() = if (editing) { if (showing) examples else emptyList() } else LockNotices.list
    fun examples(on: Boolean, few: Boolean = false) { if (!on && listing) list(false); if (on && !showing) { examples = LockNotices.sample(context).let { if (few) it.take(3) else it }; demo = LockMusic.sample(context) }; showing = on; quick(900L); invalidate() }
    fun noticed() { if (awake) { quick(900L); invalidate() } }
    /** Color y cuánto tiñe, material y tamaño que se ven ahora: van hacia los elegidos sin saltos. */
    private val tint = FloatArray(4)
    private val tintTo = FloatArray(4)
    private var solid = 0f
    private var size = 0f
    private var clear = 0f
    /** La foto del fondo sin desenfocar, para verla a través del cristal claro. */
    private var sharpOf: android.graphics.Bitmap? = null
    private var sharp: android.graphics.BitmapShader? = null
    private val sharpAt = android.graphics.Matrix()

    private fun aim() {
        val c = LockLook.COLORS[look.color]; val s = look.solid / LockLook.STEPS.toFloat()
        tintTo[0] = Color.red(c) / 255f; tintTo[1] = Color.green(c) / 255f; tintTo[2] = Color.blue(c) / 255f
        // Con color, hasta el cristal más claro lleva algo de él.
        val least = if (look.color == 0) 0f else 0.42f
        tintTo[3] = least + (1f - least) * s
    }

    /** Cambió algo en el editor. Otra forma nace de nuevo; lo demás se transforma. */
    fun look() {
        val old = look; look = picked(); aim(); quick(700L)
        if (old.style != look.style) { size = look.size.toFloat(); minute = -1L; birth?.cancel(); born = 0f; waiting = true; loadScene() }
        // Otro cristal: la hora nace de nuevo con él, porque también cambia el grosor.
        else if (old.flat != look.flat) { minute = -1L; birth?.cancel(); born = 0f; waiting = true }
        // Con otro tamaño, la persona puede tapar de más o dejar de hacerlo: se mide al soltar el control.
        else if (old.size != look.size) { removeCallbacks(again); postDelayed(again, 250L) }
        spec = null; invalidate()
    }

    /** Un paso hacia lo elegido; devuelve si aún queda camino. */
    private fun ease(): Boolean {
        var left = false
        fun go(a: Float, b: Float, near: Float): Float { if (abs(b - a) < near) return b; left = true; return a + (b - a) * 0.16f }
        for (i in 0..3) tint[i] = go(tint[i], tintTo[i], 0.004f)
        solid = go(solid, look.solid / LockLook.STEPS.toFloat(), 0.004f)
        clear = go(clear, look.clear / LockLook.STEPS.toFloat(), 0.004f)
        size = go(size, look.size.toFloat(), 0.02f)
        crowd = go(crowd, crowded, 0.002f)
        return left
    }
    private var minute = -1L
    private var time = ""
    private var date = ""
    private var day = ""
    private var spec: ClockGlass.Spec? = null
    /** Cifras preparadas para verse pequeñas, con más separación. */
    private var tight = false
    /** El relieve pedido; puede ir por detrás de [spec] mientras se arrastra el tamaño. */
    private var asking: ClockGlass.Spec? = null
    private var waiting = false
    private var awakeAt = 0L
    private val sky = Weather.current(ctx)
    /** Aquí se calma antes: la pantalla se apaga pronto. */
    private val lightClock = LightClock(6000L)
    private var saver = false
    private val tick = Runnable { invalidate() }
    private var frameMs = 0L
    /** Solo se inclina o pasa el brillo de la música: a 60, como el escritorio. Es despacio y la mitad de trabajo. */
    private val half = object : Runnable {
        override fun run() { if (!awake) return; if (android.view.animation.AnimationUtils.currentAnimationTimeMillis() - frameMs < 11L) postOnAnimation(this) else invalidate() }
    }
    private var awake = false
    /** 0: aún sin nacer; 1: en su sitio. */
    private var born = 0f
    private var birth: Timeline? = null
    /** Cuánto se ha subido con el dedo, en px. */
    private var lift = 0f
    private val back = Spring { v -> lift = v; invalidate() }
    private var downX = 0f; private var downY = 0f
    private var moving = false
    private var sideways = false
    private var asked = false
    private var speed: VelocityTracker? = null
    /** Mantener pulsado un sitio vacío ofrece «Personalizar» un momento. El resto de ese toque ya no cuenta. */
    private val hold = Runnable { performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS); swallowed = true; music.press(part, false); quick(1200L); offerTo(true); android.util.Log.i("Hwalux", "bloqueo: se ofrece personalizar") }
    private var swallowed = false
    /** «Personalizar» está a la vista. */
    val offered: Boolean get() = offering
    private var offer = 0f; private var offering = false; private var offerDown = false
    private val offerBox = RectF()
    private val offerGlass by lazy { CardGlass(d, dark, true) }
    private val offerSheet by lazy { FlatGlass(d) }
    private val offerInk by lazy { Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 15f * d; textAlign = Paint.Align.CENTER; color = if (dark) Color.WHITE else 0xFF141A2E.toInt(); typeface = Typeface.create(Typeface.DEFAULT, 600, false) } }
    private val offerMove = Spring { v -> offer = v; invalidate() }
    private val offerGone = Runnable { offerTo(false) }
    private fun offerTo(on: Boolean) {
        removeCallbacks(offerGone); if (on) postDelayed(offerGone, 4500L)
        if (offering != on) { offering = on; quick(900L); offerMove.start(offer, if (on) 1f else 0f, 0f, if (on) 0.38f else 0.26f, if (on) 0.78f else 1f, 0.004f) }
    }
    /** Entre la linterna y la cámara. Más arriba está la fecha; la música y la ayuda, que viven ahí, le dejan el sitio mientras tanto. */
    private fun drawOffer(c: Canvas, w: Int, h: Int, soft: android.graphics.Shader) {
        if (offer <= 0.004f) return
        val t = L("Personalizar", "Customize"); val half = offerInk.measureText(t) / 2f + 26f * d; val y = h - 58f * d; val k = offer.coerceIn(0f, 1f)
        offerBox.set(w / 2f - half, y - 24f * d, w / 2f + half, y + 24f * d)
        val z = 0.86f + 0.14f * offer - (if (offerDown) 0.03f else 0f)
        c.save(); c.scale(z, z, w / 2f, y); if (look.flat) offerSheet.draw(c, offerBox, 24f * d, soft, k, tilt.x, tilt.y, inked) else offerGlass.draw(c, offerBox, 24f * d, soft, k, tilt.x, tilt.y)
        offerInk.color = if (look.flat) (if (inked) 0xFF1B1F2E.toInt() else Color.WHITE) else if (dark) Color.WHITE else 0xFF141A2E.toInt()
        offerInk.alpha = (240 * k).toInt(); c.drawText(t, w / 2f, y + 5.3f * d, offerInk); c.restore()
    }

    private val calm = object : Runnable {
        // Con la animación de carga a la vista, los 120 Hz siguen aunque lo que los pidió (un aviso, el reloj al salir) ya haya acabado.
        override fun run() { if (charge.live) { fast.roll(true); postDelayed(this, 800L) } else if (!pinned) fast.roll(false) }
    }
    /** En la presentación, los 120 Hz los lleva ella: al calmarse, el bloqueo los quitaba a mitad de la escena y la píldora iba a tirones. */
    var pinned = false
    /** Pantalla a 120 Hz mientras algo se mueve: [ms] a partir de ahora. */
    private fun quick(ms: Long) { lightClock.stir(); removeCallbacks(calm); fast.roll(true); postDelayed(calm, ms) }

    /** La carátula que gira y las barras que bailan en la píldora: vista hija, para no repintar todo el reloj con ellas. */
    private val beat = DockBeat(ctx, d)
    /** Las barritas del álbum abierto. */
    private val pulse = DockBeat(ctx, d, true)
    private val charge = LockCharge(ctx, d)
    /** Cobertura, Wi‑Fi y batería con el dibujo de Hwalux, en el sitio de los del teléfono. */
    var marks = !editing && LockActivity.marksWanted(ctx)
        private set
    /** Dentro del escritorio, antes de apagarse, la barra del teléfono sigue a la vista: con los dos dibujos se encimaban. */
    var barStays = false
    private val icons by lazy { SysIcons() }
    private val phone by lazy { PhoneState(ctx) { if (awake) invalidate() } }
    private fun drawMarks(c: Canvas, w: Int) {
        if (!marks) return
        val gone = (lift / (height * 0.2f)).coerceIn(0f, 1f); val a = born.coerceIn(0f, 1f) * (1f - gone) * (if (fly >= 0f) 1f - smooth(fly / 0.5f) else 1f)
        if (a <= 0f) return
        val bar = rootWindowInsets?.getInsetsIgnoringVisibility(android.view.WindowInsets.Type.statusBars())?.top?.takeIf { it > 0 }?.toFloat() ?: (44f * d)
        phone.draw(c, icons, w - 24f * d, bar / 2f + 1f * d, 20f * d, line.color or (255 shl 24), 0.92f * a)
    }
    init {
        tilt.onWake = { if (awake) { lightClock.stir(); invalidate() } }
        setWillNotDraw(false)
        addView(beat, LayoutParams(LayoutParams.MATCH_PARENT, beat.tall))
        music.beat = beat
        addView(pulse, LayoutParams(LayoutParams.MATCH_PARENT, pulse.tall)); music.pulse = pulse
        addView(charge, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        charge.bare = { if (awake) invalidate() }
    }

    /** «73 % · Lista en 35 min», abajo, mientras carga. */
    private var power = ""
    private val bolt = android.graphics.Path()
    private val plugs = object : android.content.BroadcastReceiver() { override fun onReceive(c: Context, i: Intent) = plug(i) }
    private var plugging = false
    private fun plug(i: Intent?) {
        val n = Battery.read(context, i)
        val s = if (!n.charging) "" else if (n.level >= 100) n.text else "${n.level} % · ${n.text}"
        if (s != power) { power = s; invalidate() }
        if (n.charging && LockCharge.seen == false && awake && !saver && LockCharge.wanted(context)) {
            charge.play(n)
            removeCallbacks(calm); fast.roll(true); postDelayed(calm, 800L)
        } else if (charge.live) { if (n.charging) charge.now(n) else charge.stop() }
        LockCharge.seen = n.charging
    }
    private fun plugWatch(on: Boolean) {
        if (editing || on == plugging) return
        plugging = on
        val app = context.applicationContext
        // Fuera del hilo que dibuja: apuntarse y borrarse esperaban al sistema hasta 26 ms, al encender la pantalla y al llegar al escritorio.
        if (on) Ears.run { val i = app.registerReceiver(plugs, android.content.IntentFilter(Intent.ACTION_BATTERY_CHANGED), Context.RECEIVER_EXPORTED); post { if (plugging) plug(i) } }
        else { Ears.off(app, plugs); charge.stop() }
    }

    fun wake() {
        trial?.let { look = it }
        loadScene()
        awake = true; asked = false; lift = 0f; saver = PowerSave.read(context) || HomeSettings.load(context).saver
        if (!saver) tilt.start()
        lightClock.skip(); lightClock.stir()
        birth?.cancel(); born = 0f; waiting = true; awakeAt = SystemClock.uptimeMillis()
        minute = -1L; spec = null; look = picked(); aim()
        keysShown = LockKeys.wanted(context); music.tight = keysShown; if (keysShown && !editing) keys.start(); nudgeAt = 0L
        tintTo.copyInto(tint); solid = look.solid / LockLook.STEPS.toFloat(); clear = look.clear / LockLook.STEPS.toFloat(); size = look.size.toFloat(); crowd = crowded
        music.reset(song(), LockMusic.wide && !editing); crowd = crowded
        cards.reset(); listing = false; unroll.cancel(); full = 0f; scroll = 0f; fling.forceFinished(true)
        plugWatch(true)
        marks = !editing && !barStays && LockActivity.marksWanted(context); if (marks) phone.start()
        invalidate()
    }
    /** Vuelve de la cámara: ya estaba a la vista, sin volver a nacer ni enseñar la ayuda. */
    fun instant() { birth?.cancel(); born = 1f; waiting = false; awakeAt = SystemClock.uptimeMillis() - 6000L; invalidate() }
    fun rest() { removeCallbacks(hold); removeCallbacks(offerGone); offerMove.cancel(); offer = 0f; offering = false; offerDown = false; swallowed = false; if (marks) phone.stop(); plugWatch(false); removeCallbacks(again); beat.live = false; pulse.live = false; keys.stop(); removeCallbacks(keyHold); keyOn = LockKeys.NONE; awake = false; tilt.stop(); removeCallbacks(tick); removeCallbacks(half); birth?.cancel(); born = 0f; removeCallbacks(hold); removeCallbacks(calm); calm.run() }
    /** Sigue subiendo hasta desvanecerse. Desde el borde, el sistema corta el gesto a medias: sin esto se quedaba a la vista, parado, al salir el PIN. */
    private fun rise(v: Float) { quick(900L); back.start(lift, height * 0.36f, max(0f, -v), 0.34f, 1f, 0.5f) }
    /** No se desbloqueó: todo vuelve a su sitio. */
    fun settle() { asked = false; back.start(lift, 0f, 0f, 0.4f, 0.85f, 0.5f) }

    /** Se va antes de enseñar el reloj: que no empiece a salir ahora. */
    fun hush() { if (born < 0.01f) { waiting = false; birth?.cancel(); born = 0f } }
    /** Solo queda la luz: el reloj ya se fue al pedir el PIN. */
    val bare: Boolean get() = lift > height * 0.34f

    /** El escritorio tiene un reloj a la vista: al deslizar, la hora no se desvanece con lo demás (va a volar hasta él). */
    var hand = false
    /** La hora vuela hasta el reloj del escritorio: -1 sin vuelo; de 0 a 1 mientras va. Lo demás se desvanece. */
    var fly = -1f
        set(v) { field = v; invalidate() }
    private val flyFrom = RectF(); private val flyTo = RectF(); private val flyAt = RectF(); private val flyM = Matrix()
    /** Dónde se dibujaría ahora la hora (en la vista) y lo que ocupan sus cifras en ese sistema y en pantalla. */
    private val clockM = Matrix(); private val local = RectF(); private val digitsNow = RectF()
    /** Empieza el vuelo hacia [to], las cifras del reloj del escritorio en pantalla. */
    fun flyTo(to: RectF) { flyTo.set(to); flyFrom.setEmpty(); fly = 0f }

    private fun smooth(x: Float): Float { val k = x.coerceIn(0f, 1f); return k * k * (3f - 2f * k) }

    /** La hora fuera de las capas de lo demás: entera al deslizar y, al desbloquear, encogiéndose hasta el reloj del escritorio. */
    private inline fun drawHanded(c: Canvas, draw: () -> ClockGlass.Spec?): ClockGlass.Spec? {
        var a = born.coerceIn(0f, 1f)
        c.save()
        if (fly >= 0f && !digitsNow.isEmpty) {
            if (flyFrom.isEmpty) flyFrom.set(digitsNow)
            val x = fly.coerceIn(0f, 1f); val e = 1f - (1f - x) * (1f - x) * (1f - x)
            flyAt.set(flyFrom.left + (flyTo.left - flyFrom.left) * e, flyFrom.top + (flyTo.top - flyFrom.top) * e,
                flyFrom.right + (flyTo.right - flyFrom.right) * e, flyFrom.bottom + (flyTo.bottom - flyFrom.bottom) * e)
            // Sale con sus proporciones y llega con las del destino, alto y ancho: al fundirse no se ven dos relojes.
            val k = flyAt.height() / max(digitsNow.height(), 1f)
            val kx = k + (flyAt.width() / max(digitsNow.width(), 1f) - k) * e
            flyM.setTranslate(-digitsNow.centerX(), -digitsNow.centerY()); flyM.postScale(kx, k); flyM.postTranslate(flyAt.centerX(), flyAt.centerY())
            c.concat(flyM)
            a *= 1f - smooth((fly - 0.7f) / 0.3f)
        }
        c.concat(clockM)
        // Se dibuja aunque aún no se vea: es lo que prepara las cifras, y sin ellas no empieza a nacer.
        if (a < 0.999f) c.saveLayerAlpha(null, (255 * a).toInt())
        val shown = draw()
        if (a < 0.999f) c.restore()
        c.restore()
        return shown
    }

    /** La hora de antes no se enseña al encender: nacen cuando ya están las cifras de este minuto. */
    private fun bornIf(shown: ClockGlass.Spec?, goal: ClockGlass.Spec) {
        if (waiting && awake && shown != null && shown == goal) {
            waiting = false
            quick(1000L)
            birth = Timeline { t, end -> born = if (end) 1f else Motion.spring(t, 0.55f, 0.88f); invalidate() }.also { it.start(0.9f, 1f) }
        }
    }

    /** Como en el escritorio: la píldora de música se dibuja a continuación, en este mismo cuadro, y no tiene que pedir otro. */
    private var painting = false
    override fun onDescendantInvalidated(child: View, target: View) { if (!painting) super.onDescendantInvalidated(child, target) }
    override fun dispatchDraw(c: Canvas) { painting = false; super.dispatchDraw(c) }

    override fun onDraw(c: Canvas) {
        val w = width; val h = height
        if (w == 0 || h == 0) return
        // El velo de la carga lo tapa todo: se vuelve a dibujar cuando empiece a irse.
        if (charge.covers && lift == 0f && fly < 0f && born >= 1f && !waiting) return
        painting = true
        // En el vuelo, todo menos la hora se desvanece junto.
        val flying = fly >= 0f
        if (flying) c.saveLayerAlpha(0f, 0f, w.toFloat(), h.toFloat(), (255 * (1f - smooth(fly / 0.75f))).toInt())
        tilt.advance()
        if (tilt.gliding) lightClock.stir()
        music.take(song())
        val singing = music.step()
        // Con el álbum a toda la pantalla la luz queda tapada: ni se mueve ni se dibuja.
        val hidden = music.covers
        val t = lightClock.step(saver || hidden || scene != null)
        light.setFloatUniform("iResolution", w.toFloat(), h.toFloat())
        light.setFloatUniform("iTime", t)
        light.setFloatUniform("iTilt", tilt.x, tilt.y)
        light.setFloatUniform("iWave", 0f, 0f, 0f)
        light.setFloatUniform("iPage", 0f)
        light.setFloatUniform("iDark", if (dark) 1f else 0f)
        Palettes.apply(light, palette, dark)
        val made = scene
        val g = guest
        val calmLight = if (g != null) {
            sceneRect.set(g.rect); veil = g.veil
            backdrop.photo(g.small, sceneRect, 16f * d, veil > 0.1f, g.moving)
        } else if (made != null) {
            val centered = !framed && made.width * h <= made.height * w * 1.05f
            val sc = max(w / made.width.toFloat(), h / made.height.toFloat()) * (if (framed) 1f else if (centered) 1.04f else 1.08f); val dw = made.width * sc; val dh = made.height * sc
            // Horizonte va centrado en bloqueo y escritorio; los demás fondos de cristal arrancan como en la primera página.
            val left = when {
                framed -> (w - dw) / 2f
                centered -> (-(dw - w) / 2f + tilt.x * 6f * d).coerceIn(min(0f, w - dw), 0f)
                else -> min(0f, tilt.x * 6f * d)
            }
            val up = (-(dh - h) / 2f + if (framed) 0f else tilt.y * 6f * d).coerceIn(min(0f, h - dh), 0f)
            sceneRect.set(left, up, left + dw, up + dh)
            if (!hidden) { c.drawBitmap(made, null, sceneRect, scenePaint); if (veil > 0f) c.drawColor((veil * 255f).toInt() shl 24) }
            backdrop.photo(made, sceneRect, 16f * d, veil > 0.1f)
        } else backdrop.light(w, h, t, tilt.x, tilt.y, 0f, palette, dark, still)
        if (made == null && !hidden) c.drawPaint(lightPaint)
        ink()
        music.backdrop(c)
        val soft = music.behind(calmLight)

        val gone = (lift / (h * 0.35f)).coerceIn(0f, 1f)
        val seen = (born.coerceIn(0f, 1f) * (1f - gone)).coerceIn(0f, 1f)
        val layered = seen < 0.999f
        if (layered) c.saveLayerAlpha(0f, 0f, w.toFloat(), h.toFloat(), (255 * seen).toInt())
        c.save()
        c.translate(0f, -lift * 0.6f)
        val s = (0.84f + 0.16f * born) * (1f - 0.10f * gone)
        c.scale(s, s, w / 2f, h * 0.45f)
        val easing = ease()
        val tall = LockLook.tall(look.style); val block = look.style == LockLook.BLOCK
        val goal = clock(w, h)
        // El tamaño que toca ahora. El relieve tarda una décima: mientras llega, se estira el que hay.
        val now = cells(w, h, size)
        val high = if (tall) now.h else 2f * now.h + now.gapY
        // El de una línea va arriba y deja libre el resto; los demás, centrados en la pantalla.
        // Con avisos se encoge hacia arriba para hacerles sitio.
        // Con el álbum abierto, más pequeño todavía.
        val album = music.open
        if (fling.computeScrollOffset()) scroll = fling.currY.toFloat()
        // La lista deja el reloj igual de pequeño que el álbum.
        val away = max(album, full)
        val near = 1f + (kotlin.math.min(1f, h * (if (tall) 0.23f else if (block) 0.28f else 0.30f) / high) - 1f) * crowd
        val fit = near + (kotlin.math.min(near, h * (if (tall) (if (keysShown) 0.085f else 0.10f) else (if (keysShown) 0.12f else 0.145f)) / high) - near) * away
        val place = if (tall) h * 0.165f else if (block) { val t = h * LockLook.BLOCK_AT - high / 2f; t + (h * 0.135f - t) * crowd } else { val t = h * 0.4525f - high / 2f; t + (h * 0.10f - t) * crowd }
        val top = place + (h * (if (tall) 0.13f else if (block) 0.115f else 0.072f) - place) * away
        val base = top + high * fit
        glass.flat = look.flat; keys.flat = look.flat; music.plain = look.flat; music.plainInk = inked
        // De uno en uno: al arrastrar, el siguiente se pide cuando llega el anterior.
        if (asking == null || !glass.busy || asking?.clock != goal.clock) asking = goal
        val ask = asking ?: goal
        if (!glass.busy && ask != goal) asking = goal
        val ready = (if (glass.shown == ask || glass.shown?.clock == ask.clock) glass.shown else null)?.cells ?: ask.cells ?: now
        val was = if (tall) ready.h else 2f * ready.h + ready.gapY
        clockM.reset()
        clockM.preTranslate(0f, -lift * 0.6f); clockM.preScale(s, s, w / 2f, h * 0.45f)
        clockM.preTranslate(w / 2f, base); clockM.preScale(now.w / ready.w * fit, high / was * fit)
        val rowW = Numerals.width(ask.clock.split('\n')[0], ready)
        local.set(-rowW / 2f, -was, rowW / 2f, 0f); clockM.mapRect(digitsNow, local)
        val handing = hand || flying
        c.save()
        c.translate(w / 2f, base)
        c.scale(now.w / ready.w * fit, high / was * fit)
        val clean = if (made != null && clear > 0f) {
            if (sharpOf !== made) { sharpOf = made; sharp = android.graphics.BitmapShader(made, android.graphics.Shader.TileMode.CLAMP, android.graphics.Shader.TileMode.CLAMP).apply { filterMode = android.graphics.BitmapShader.FILTER_MODE_LINEAR } }
            sharpAt.setScale(sceneRect.width() / made.width, sceneRect.height() / made.height); sharpAt.postTranslate(sceneRect.left, sceneRect.top)
            sharp?.apply { setLocalMatrix(sharpAt) }
        } else null
        fun clockNow(part: Int = 0) = glass.draw(c, ask, digits, line, 0f, 0f, soft, w / 2f, base, tilt.x, tilt.y, dark, false, false, tint, solid,
            clean, clear * (1f - album.coerceIn(0f, 1f)), clear, veil, part)
        // Con reloj en el escritorio, la hora se dibuja al final, fuera de lo que se desvanece.
        glass.deep = if (g != null) g.front > 0.5f else front != null && framed
        // En «Bloque» la persona queda entre los dos renglones: delante de las horas y detrás de los minutos.
        val woven = block && !handing && !hidden && (front != null && made != null && framed || g?.person != null && g.front > 0.01f)
        if (!handing) bornIf(clockNow(if (woven) 1 else 0), goal)
        c.restore()
        // Profundidad: la persona de la foto, justo encima de la hora (los avisos y la música van encima de ella).
        // Se dibuja donde la foto, sin la entrada que encoge lo demás, y con el mismo velo que la foto.
        val fr = front
        if (fr != null && made != null && framed && !hidden) {
            val fa = (1f - album * 2f).coerceIn(0f, 1f)
            if (fa > 0f) {
                c.save(); c.scale(1f / s, 1f / s, w / 2f, h * 0.45f); c.translate(0f, lift * 0.6f)
                val keep = (255 * (1f - veil)).toInt().coerceIn(0, 255)
                frontPaint.colorFilter = if (veil > 0f) android.graphics.LightingColorFilter(android.graphics.Color.rgb(keep, keep, keep), 0) else null
                frontPaint.alpha = (255 * fa).toInt()
                c.drawBitmap(fr, null, sceneRect, frontPaint)
                c.restore()
            }
        }
        // Encuadrando: la persona es la foto otra vez, recortada con su máscara.
        val mask = g?.person
        if (g != null && mask != null && g.front > 0.01f) {
            c.save(); c.scale(1f / s, 1f / s, w / 2f, h * 0.45f); c.translate(0f, lift * 0.6f)
            c.saveLayerAlpha(0f, 0f, w.toFloat(), h.toFloat(), (255 * g.front).toInt())
            c.drawBitmap(g.photo, null, sceneRect, scenePaint); if (veil > 0f) c.drawColor((veil * 255f).toInt() shl 24)
            c.drawBitmap(mask, null, sceneRect, keep)
            c.restore(); c.restore()
        }
        if (woven) {
            c.save(); c.translate(w / 2f, base); c.scale(now.w / ready.w * fit, high / was * fit)
            clockNow(2)
            c.restore()
        }
        if (block) above(c, w, top - (18f - 4f * max(crowd, away)) * d, 1f - 0.24f * max(crowd, away))
        else below(c, w, if (tall) top - 22f * d else base + (46f - 12f * crowd - 4f * away) * d)
        // La música primero y los avisos debajo; con el álbum abierto, los avisos esperan.
        val from = place + high * near + (if (tall || block) 26f else 58f) * d
        val shows = crowd * born.coerceIn(0f, 1f)
        val all = if (editing) examples else LockNotices.list
        val listSeen = shows * (1f - 2.2f * album).coerceIn(0f, 1f)
        listTop = h * (if (tall) 0.23f else if (block) 0.235f else 0.217f) + (if (tall || block) 22f else 54f) * d
        val start = from + (listTop - from) * full * (1f - album)
        val above = 42f * d * full; val song = music.room * music.up * (MusicCard.HIGH + 8f) * d
        // Al recorrerla, se pierde bajo el reloj en vez de cruzarlo.
        val edge = if (scroll > 0.5f && full > 0f && album <= 0f) start else -h.toFloat()
        cards.top(c, all, w, start + 16f * d - scroll, listSeen * full * cards.under(start - scroll, edge, d * 0.6f), soft, tilt.x, tilt.y)
        cards.draw(c, all, w, start + above + song + 40f * d * album - scroll, h * (if (keysShown) 0.87f else 0.915f), h.toFloat(), listSeen, soft, tilt.x, tilt.y, listing || pulling, full, edge)
        // La vista de la píldora y la de las barritas no están dentro de este lienzo: se les dice dónde quedan.
        music.frame.setScale(s, s, w / 2f, h * 0.45f); music.frame.postTranslate(0f, -lift * 0.6f)
        music.outer = seen; beat.live = awake && !saver; pulse.live = awake && !saver
        music.draw(c, w, h, start + above - scroll, shows, soft, tilt.x, tilt.y, cards.under(start + above - scroll, edge, d * 1.6f), base + (if (tall || block) 6f else 44f) * d)
        listTall = above + song + cards.tall + 8f * d
        val keying = keysShown && keys.step()
        if (keysShown) { keys.place(w, h); keys.draw(c, soft, tilt.x, tilt.y, born.coerceIn(0f, 1f)) }
        music.tight = keysShown; music.calm = saver
        val side = if (keysShown) 97f * d else 40f * d
        val spare = 1f - offer.coerceIn(0f, 1f)
        music.dock(c, side, w - side, h - 58f * d, born.coerceIn(0f, 1f) * spare, soft, tilt.x, tilt.y)
        // La ayuda se enseña un momento y se va. Con los botones, debajo de ellos.
        val hintY = if (keysShown) h - 16f * d else h * 0.945f
        val since = (SystemClock.uptimeMillis() - awakeAt) / 1000f
        val ns = (SystemClock.uptimeMillis() - nudgeAt) / 1000f
        val nudge = if (nudgeAt == 0L) 0f else (ns * 6f).coerceIn(0f, 1f) * (2.2f - ns).coerceIn(0f, 1f)
        val help = (since - 0.9f).coerceIn(0f, 1f) * (5f - since).coerceIn(0f, 1f) * (1f - nudge)
        if (help > 0f && !editing) { hint.alpha = (150 * help * spare).toInt(); c.drawText(this.help, w / 2f, hintY, hint) }
        // Cargando: cuánto lleva y cuánto falta, donde estaba la ayuda.
        val told = if (power.isEmpty() || editing) 0f else ((since - 5f) / 0.4f).coerceIn(0f, 1f) * (1f - nudge)
        if (told > 0f) {
            hint.alpha = (165 * told * spare).toInt()
            val s = 11f * d; val half = hint.measureText(power) / 2f; val gap = 3.5f * d; val mid = w / 2f + (s * 0.6f + gap) / 2f
            c.drawPath(LockCharge.bolt(bolt, mid - half - gap - s * 0.6f, hintY - s * 0.9f, s), hint); c.drawText(power, mid, hintY, hint)
        }
        if (charge.live) charge.alpha = 1f - gone
        if (nudge > 0f && !editing) { hint.alpha = (170 * nudge * spare).toInt(); c.drawText(nudgeText, w / 2f, hintY, hint) }
        drawOffer(c, w, h, soft)
        c.restore()
        if (layered) c.restore()
        if (flying) c.restore()
        drawMarks(c, w)
        if (handing) bornIf(drawHanded(c) { clockNow() }, goal)

        if (backed && glass.shown != null) onShown?.let { onShown = null; post(it) }
        if (!awake) return
        // Como el escritorio: despacio en reposo y fluido al inclinar el teléfono.
        removeCallbacks(tick); removeCallbacks(half)
        frameMs = android.view.animation.AnimationUtils.currentAnimationTimeMillis()
        if (easing || singing || keying || cards.moving || !fling.isFinished || help > 0f && help < 1f || told > 0f && told < 1f || nudge > 0f) postInvalidateOnAnimation()
        else if (tilt.gliding || music.busy) postOnAnimation(half)
        // En calma no se dibuja nada hasta el próximo minuto.
        else postDelayed(tick, if (since > 5f && lightClock.still) rhythm() else 80L)
        tilt.rest(!tilt.gliding && lightClock.still)
    }

    /** En calma solo avanzan el minuto y, si suena algo, su progreso. */
    private fun rhythm(): Long {
        val next = LightClock.toNextMinute(); val song = music.ticks()
        return if (song == 0L) next else kotlin.math.min(next, if (saver) song + 4000L else song)
    }

    /** Cifras de casi toda la pantalla, con los mismos márgenes a los dos lados. */
    private fun clock(w: Int, h: Int): ClockGlass.Spec {
        if (tight != crowded > 0.5f) { tight = !tight; spec = null }
        val ms = System.currentTimeMillis()
        if (ms / 60000L != minute) {
            minute = ms / 60000L
            clockFormat.applyPattern(Lang.hours(context) + " mm"); clockFormat.timeZone = TimeZone.getDefault(); dateFormat.timeZone = TimeZone.getDefault()
            time = clockFormat.format(Date(ms)).replace(" ", if (LockLook.tall(look.style)) ":" else "\n")
            date = dateFormat.format(Date(ms)).replaceFirstChar { it.uppercaseChar() }
            dayFormat.timeZone = TimeZone.getDefault()
            day = dayFormat.format(Date(ms)).replace(".", "").split(' ').joinToString(" ") { p -> p.replaceFirstChar { it.uppercaseChar() } }
        }
        spec?.let { if (it.clock == time) return it }
        val cells = cells(w, h, look.size.toFloat())
        return ClockGlass.Spec(time, cells.h, emptyList(), 0f, if (cells.block) 12f * d else max(12f * d, cells.stem), 0f, stem = cells.stem, cells = cells).also { spec = it }
    }

    /** Medidas de las cifras para un tamaño de 0 a [LockLook.STEPS]. Crecen a lo alto; las gotas, en las dos direcciones. */
    private fun cells(w: Int, h: Int, size: Float): Numerals.Cells {
        val k = size / LockLook.STEPS
        val g = LockLook.thick(look.weight) + (if (look.flat) LockLook.BODY else 0f) // el grosor elegido
        val full = h * (0.45f + 0.225f * k)
        return when (look.style) {
            LockLook.TALL -> {
                // Esbeltas: altas, estrechas y con dos puntos. La hora más ancha llega de lado a lado de la pantalla.
                val near = LockLook.SLIM_GAP; val stem = LockLook.SLIM * g
                val cw = (w - 2f * 24f * d) / (4f + 4f * near + Numerals.DOT * stem)
                Numerals.Cells(cw, h * LockLook.high(k), cw * near, 0f, cw * stem, slim = true, sleek = true)
            }
            LockLook.BLOCK -> {
                // Las medidas de [LockLook.blockArea]: macizas, juntas y con aire a los lados.
                val f = LockLook.part(k); val cw = w * f
                Numerals.Cells(cw, h * f, LockLook.BLOCK_X * d, LockLook.BLOCK_Y * d, cw * (1f - LockLook.slot(look.weight)) / 2f, block = true)
            }
            LockLook.THICK -> {
                // Recogido, los huecos encogen con él: se abren para que en pantalla sigan siendo unos 8 dp.
                val gap = if (tight) max(5f * d, 8f * d * full / (h * 0.30f)).coerceAtMost(22f * d) else 5f * d; val cw = (w - 2f * 20f * d - gap) / 2f
                Numerals.Cells(cw, (full - gap) / 2f, gap, gap, cw * 0.33f * g)
            }
            LockLook.DROPS -> {
                // Separación igual a lo ancho y a lo alto.
                val gap = 30f * d * (0.6f + 0.4f * k); val cw = (w - 2f * 30f * d - 30f * d) / 2f * (0.6f + 0.4f * k)
                val step = cw / 4.88f
                Numerals.Cells(cw, step * 8.88f, gap, gap, step * 0.88f * (0.75f + 0.25f * g), dots = true)
            }
            else -> {
                val gx = 22f * d; val gy = 20f * d; val cw = (w - 2f * 28f * d - gx) / 2f
                Numerals.Cells(cw, (full - gy) / 2f, gx, gy, cw * 0.25f * g)
            }
        }
    }

    /** «19 Sáb, nube, 31° Nublado» en una línea, con [k] de su tamaño; si no cabe, se encoge. */
    private fun above(c: Canvas, w: Int, y: Float, k: Float) {
        head.alpha = 235
        val text = if (sky == null) "" else "${Weather.degrees(sky.tempC)} ${Weather.describe(sky.symbol)}"
        val icon = 22f * d; val gap = 7f * d; val first = head.measureText(day)
        val all = first + if (sky == null) 0f else 2f * gap + icon + head.measureText(text)
        val s = min(k, (w - 40f * d) / all)
        c.save(); c.translate(w / 2f, y); c.scale(s, s)
        var x = -all / 2f
        c.drawText(day, x, 0f, head); x += first + gap
        if (sky != null) {
            c.saveLayer(x - icon, -2f * icon, x + 2f * icon, icon, if (inked) brightInk else bright)
            WeatherIcon.stamp(c, sky.symbol, x + icon / 2f, -head.textSize * 0.36f, icon)
            c.restore(); x += icon + gap
            c.drawText(text, x, 0f, head)
        }
        c.restore()
    }

    /** Fecha y temperatura, pequeñas y a media luz. */
    private fun below(c: Canvas, w: Int, y: Float) {
        line.alpha = if (inked) 190 else 165
        val wDate = line.measureText(date)
        if (sky == null) { c.drawText(date, (w - wDate) / 2f, y, line); return }
        val temp = Weather.degrees(sky.tempC); val icon = 17f * d; val gap = 14f * d; val near = 5f * d
        var x = (w - wDate - gap - icon - near - line.measureText(temp)) / 2f
        c.drawText(date, x, y, line); x += wDate + gap
        c.saveLayer(x - icon, y - 2f * icon, x + 2f * icon, y + icon, if (inked) plainInk else plain)
        WeatherIcon.stamp(c, sky.symbol, x + icon / 2f, y - line.textSize * 0.36f, icon)
        c.restore(); x += icon + near
        c.drawText(temp, x, y, line)
    }

    /** Lo que se tocó de la música, si se tocó algo. */
    private var part = MusicCard.NONE
    private var scrubbing = false

    private fun touched(part: Int, x: Float) {
        performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK); quick(1200L)
        when (part) {
            MusicCard.PLAY -> LockMusic.toggle()
            MusicCard.NEXT -> LockMusic.next()
            MusicCard.PREVIOUS -> LockMusic.previous()
            MusicCard.BAR -> { music.scrub(x); LockMusic.seek(music.drop()) }
            MusicCard.COVER -> { LockMusic.wide = !music.spreading; if (LockMusic.wide && listing) list(false); music.spread(LockMusic.wide) }
            MusicCard.DOCK -> { if (listing) list(false); music.raise(true) }
            // El título abre la app de música, como un aviso.
            MusicCard.TITLE -> music.song?.open?.let { p -> asked = true; rise(0f); onNotice(LockAlert("", "", "", null, "", "", 0L, 1, p, null, emptyList())) }
        }
    }

    /** En la presentación: 1, llegan los avisos y la píldora; 2, sube a tarjeta; 3, se abre el álbum; 4, todo recogido. */
    private var act = 0
    fun tour(step: Int) {
        if (step == act) return
        act = step
        when (step) { 1 -> examples(true, few = true); 2 -> { quick(1500L); music.raise(true) }; 3 -> { quick(1500L); music.spread(true) }; else -> { music.reset(null, false); showing = false } }
    }

    /** En la muestra a pantalla completa, la tarjeta de ejemplo también se abre y se pausa. */
    fun sampled(): Boolean {
        if (!showing) return false
        quick(1200L)
        when (music.at(downX, downY)) {
            MusicCard.COVER -> { if (listing) list(false); music.spread(!music.spreading) }
            MusicCard.DOCK -> music.raise(true)
            MusicCard.PLAY -> demo = demo?.let { it.with(playing = !it.playing) }
            MusicCard.NONE -> return false
        }
        invalidate(); return true
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        // En el editor solo responde la muestra a pantalla completa.
        if (editing && !showing) { if (e.actionMasked == MotionEvent.ACTION_DOWN) { downX = e.x; downY = e.y }; return super.onTouchEvent(e) }
        // Linterna y cámara: hay que mantenerlos pulsados; un toque solo lo recuerda.
        if (keysShown && !editing && e.actionMasked == MotionEvent.ACTION_DOWN && !asked) {
            val k = keys.at(e.x, e.y)
            if (k != LockKeys.NONE) { keyOn = k; keyDone = false; keys.press(k, true, e.x, e.y); postDelayed(keyHold, LockKeys.HOLD); quick(1500L); return true }
        }
        if (keyOn != LockKeys.NONE) {
            val k = keyOn
            when (e.actionMasked) {
                MotionEvent.ACTION_MOVE -> if (!keyDone && !keys.near(k, e.x, e.y)) { keyDone = true; removeCallbacks(keyHold); keys.press(k, false) }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    removeCallbacks(keyHold); keys.press(k, false); keyOn = LockKeys.NONE
                    if (!keyDone && e.actionMasked == MotionEvent.ACTION_UP) nudge(if (k == LockKeys.TORCH) L("Mantén pulsado para la linterna", "Press and hold for the flashlight") else L("Mantén pulsado para la cámara", "Press and hold for the camera"))
                }
            }
            return true
        }
        if (e.actionMasked == MotionEvent.ACTION_DOWN) {
            swallowed = false; offerDown = offering && !asked && offerBox.contains(e.x, e.y)
            if (offerDown) { removeCallbacks(offerGone); invalidate(); return true }
            if (offering) offerTo(false)
        }
        if (offerDown) {
            if (e.actionMasked == MotionEvent.ACTION_UP || e.actionMasked == MotionEvent.ACTION_CANCEL) {
                offerDown = false; val go = e.actionMasked == MotionEvent.ACTION_UP && offerBox.contains(e.x, e.y); offerTo(false)
                if (go) { performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK); asked = true; rise(0f); onHold?.invoke() }
            }
            return true
        }
        if (swallowed) {
            if (e.actionMasked == MotionEvent.ACTION_UP || e.actionMasked == MotionEvent.ACTION_CANCEL) { swallowed = false; speed?.recycle(); speed = null }
            return true
        }
        when (e.actionMasked) {
            // Otro dedo: se está agarrando el teléfono, no pidiendo nada.
            MotionEvent.ACTION_POINTER_DOWN -> removeCallbacks(hold)
            MotionEvent.ACTION_DOWN -> {
                if (!asked) back.cancel()
                downX = e.x; downY = e.y; moving = false; sideways = false; pulling = false; rolling = false
                if (!fling.isFinished) { fling.forceFinished(true); moving = listing }
                scrollFrom = scroll
                // Lo que queda bajo el reloj al recorrer la lista no se toca.
                val under = listing && e.y < listTop - 8f * d
                part = if (asked || under) MusicCard.NONE else music.at(e.x, e.y); scrubbing = false
                if (part != MusicCard.NONE) music.press(part, true)
                else if (cards.held == null && !under) cards.held = cards.at(e.x, e.y)
                speed?.recycle(); speed = VelocityTracker.obtain().also { it.addMovement(e) }
                // Los bordes no cuentan: ahí se apoya la mano al cogerlo.
                if (!editing && onHold != null && !asked && !listing && cards.held == null && e.x > 24f * d && e.x < width - 24f * d && (part == MusicCard.NONE || part == MusicCard.COVER || part == MusicCard.TITLE)) postDelayed(hold, 650L)
                quick(4000L)
            }
            MotionEvent.ACTION_MOVE -> {
                speed?.addMovement(e)
                if ((!moving || listing && !rolling && !sideways) && (abs(e.y - downY) > 10f * d || abs(e.x - downX) > 10f * d)) {
                    moving = true; removeCallbacks(hold)
                    val flat = abs(e.x - downX) > abs(e.y - downY)
                    // La lista se recorre; desde abajo del todo se sigue desbloqueando y desde el reloj se recoge.
                    if (listing) rolling = !flat && downY > listTop - 8f * d && downY < height * 0.94f
                    else pulling = !flat && e.y > downY && alerts().isNotEmpty() && music.open <= 0.01f && !asked
                    if (pulling) unroll.cancel()
                    scrubbing = part == MusicCard.BAR && abs(e.x - downX) > abs(e.y - downY)
                    if (!scrubbing) music.press(part, false)
                    sideways = cards.held != null && abs(e.x - downX) > abs(e.y - downY)
                }
                if (scrubbing) music.scrub(e.x)
                else if (sideways) cards.drag(e.x - downX)
                else if (pulling) { val p = ((e.y - downY) / (height * 0.26f)).coerceAtLeast(0f); full = if (p < 1f) p else 1f + (p - 1f) * 0.06f; invalidate() }
                else if (rolling) { val to = scrollFrom + downY - e.y; val top = scrollMax; scroll = if (to < 0f) to * 0.35f else if (to > top) top + (to - top) * 0.35f else to; invalidate() }
                else if (moving && !asked && !(listing && downY < height * 0.94f)) { lift = max(0f, downY - e.y); invalidate() }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                removeCallbacks(hold); quick(800L)
                speed?.let { it.addMovement(e); it.computeCurrentVelocity(1000) }
                val v = speed?.yVelocity ?: 0f; val vx = speed?.xVelocity ?: 0f
                speed?.recycle(); speed = null
                music.press(part, false)
                val up = e.actionMasked == MotionEvent.ACTION_UP
                if (scrubbing) { scrubbing = false; val ms = music.drop(); if (up && ms >= 0L) LockMusic.seek(ms); return true }
                if (sideways) { cards.release(width, vx); return true }
                if (up && !moving && !asked && part != MusicCard.NONE && !editing) { touched(part, e.x); return true }
                val card = cards.held; cards.held = null
                if (pulling) { pulling = false; list(up && (full > 0.4f && v > -300f * d || v > 500f * d), v / (height * 0.26f)); return true }
                if (rolling) {
                    rolling = false
                    val top = scrollMax.toInt(); val at = scroll.toInt()
                    if (at < 0 || at > top) fling.springBack(0, at, 0, 0, 0, top) else if (abs(v) > 80f * d) fling.fling(0, at, 0, -v.toInt(), 0, 0, 0, top, 0, (36f * d).toInt())
                    quick(2200L); invalidate(); return true
                }
                if (listing && moving && !asked && downY < height * 0.94f) { if (downY < listTop && downY - e.y > 30f * d) list(false); return true }
                if (listing && !moving && up) {
                    if (cards.wipes(e.x, e.y)) { quick(2600L); performHapticFeedback(android.view.HapticFeedbackConstants.CONFIRM); cards.wipeAll(if (editing) examples else LockNotices.list); return true }
                    if (cards.unfold(e.x, e.y)) { performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK); quick(900L); post { if (scroll > scrollMax) { fling.startScroll(0, scroll.toInt(), 0, (scrollMax - scroll).toInt(), 320); invalidate() } }; return true }
                    if (downY < listTop - 8f * d) { performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK); list(false); return true }
                }
                // En la muestra no hay nada que desbloquear.
                if (editing) { if (!moving && up) callOnClick() else settle(); return true }
                if (asked) return true
                // Tocar un aviso: desbloquear y abrirlo.
                if (!moving && card != null && e.actionMasked == MotionEvent.ACTION_UP) { performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK); asked = true; rise(0f); onNotice(card); return true }
                // Un toque fuera de todo devuelve la música a su píldora.
                if (!moving && up && part == MusicCard.NONE && music.raised && music.open <= 0.01f && song() != null) { performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK); quick(900L); music.raise(false); return true }
                // Desde el borde de abajo el sistema se queda con el gesto y avisa con una cancelación: también cuenta.
                val taken = e.actionMasked == MotionEvent.ACTION_CANCEL && lift > 8f * d
                if (taken || moving && (lift > height * 0.14f || v < -500f * d && lift > 20f * d)) { asked = true; rise(v); onUp() }
                else settle()
            }
        }
        return true
    }
}
