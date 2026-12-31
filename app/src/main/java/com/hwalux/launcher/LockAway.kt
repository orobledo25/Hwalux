package com.hwalux.launcher

import android.app.Activity
import android.app.KeyguardManager
import android.graphics.Color
import android.os.PowerManager
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.widget.FrameLayout

/**
 * Bloquear con doble toque sin que la pantalla se apague de golpe: los iconos se disuelven, nace el reloj del bloqueo sobre
 * el mismo fondo y, un momento después, todo se funde a negro. Entonces se bloquea de verdad: Android no deja hacerlo con
 * la pantalla encendida. Hasta ese momento el teléfono sigue desbloqueado y deslizar hacia arriba devuelve el escritorio.
 * Se dibuja dentro del escritorio, sin abrir otra pantalla: así no hay transición del sistema que se cuele.
 */
class LockAway(private val act: Activity, private val root: FrameLayout, private val home: View) {
    var on = false
        private set
    /** Ya se pidió el bloqueo: solo queda esperar a que se apague. */
    private var asked = false
    private var leaving = false
    private var box: FrameLayout? = null
    private var view: LockView? = null
    private var night: View? = null
    private var after: LockAlert? = null
    private val notice = Runnable { view?.noticed() }

    private val fade = Timeline { t, last ->
        val k = (t / SHOW).coerceIn(0f, 1f); val e = k * k * (3f - 2f * k)
        box?.alpha = if (leaving) 1f - e else e.coerceAtLeast(WARM_ALPHA)
        if (last) if (leaving) drop() else home.visibility = View.INVISIBLE // tapado del todo: que no se dibuje debajo
    }
    private var nightFrom = 0f; private var nightTo = 0f; private var nightFor = DUSK
    private val dusk: Timeline = Timeline { t, last ->
        val k = (t / nightFor).coerceIn(0f, 1f)
        night?.alpha = nightFrom + (nightTo - nightFrom) * k * k * (3f - 2f * k)
        if (last && nightTo == 1f) night?.post { lock() }
    }
    private fun night(to: Float, seconds: Float) { nightFrom = night?.alpha ?: 0f; nightTo = to; nightFor = seconds; dusk.start(seconds, 1f) }
    private val sleep = Runnable { night(1f, DUSK) }
    /** No llegó a apagarse. */
    private val stuck = Runnable { leave() }

    fun start() {
        if (on) return
        live = this
        on = true; asked = false; leaving = false; after = null
        // En el propio toque, que es cuando se bloquea para quien lo mira: la pantalla tarda aún unos segundos en apagarse.
        LockSound.ready(act); LockSound.shut()
        val b = object : FrameLayout(act) {
            override fun dispatchTouchEvent(e: MotionEvent): Boolean {
                if (asked || leaving) return true
                when (e.actionMasked) {
                    // Mientras se toca, espera; y si ya oscurecía, vuelve.
                    MotionEvent.ACTION_DOWN -> { removeCallbacks(sleep); if (dusk.isRunning) night(0f, 0.2f) }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> { removeCallbacks(sleep); postDelayed(sleep, if (view?.offered == true) STAY_OFFER else STAY) }
                }
                super.dispatchTouchEvent(e)
                return true
            }
        }
        box = b
        night = View(act).apply { setBackgroundColor(Color.BLACK); alpha = 0f }
        val clock = LockActivity.wanted(act) && act.getSystemService(KeyguardManager::class.java).isDeviceSecure
        if (clock) {
            val fast = FastRoll(act)
            view = LockView(act, fast, false, { leave() }, { customize() }) { n -> after = n; leave() }.apply { barStays = true; help = L("Desliza hacia arriba para volver", "Swipe up to go back"); onCamera = { LockKeys.camera(act); leave() } }
            b.addView(view, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT)); b.addView(fast)
        }
        b.addView(night, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        b.alpha = if (clock) WARM_ALPHA else 1f
        root.addView(b, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        if (!clock) { night(1f, QUICK); return }
        LockMusic.listener = notice; LockMusic.start(act); LockNotices.listener = notice; LockNotices.refresh()
        view?.wake()
        // El primer cuadro, el que más cuesta, se hace antes de que se vea nada.
        b.viewTreeObserver.addOnPreDrawListener(object : android.view.ViewTreeObserver.OnPreDrawListener {
            override fun onPreDraw(): Boolean {
                b.viewTreeObserver.removeOnPreDrawListener(this)
                b.viewTreeObserver.registerFrameCommitCallback { b.post { if (box === b && !leaving) { fade.start(SHOW, 1f); b.postDelayed(sleep, STAY) } } }
                return true
            }
        })
    }

    private fun lock() {
        if (!on || leaving || asked) return
        // Con otra cosa encima (el panel de avisos, un aviso del teléfono) ya no es lo que se pidió.
        // Con el reloj del bloqueo, este se abre en negro encima y bloquea él: el del sistema ya no asoma antes de apagarse.
        if (!act.hasWindowFocus() || !(if (view != null) LockActivity.sleepDark(act) else RecentsGesture.lock())) { leave(); return }
        asked = true
        LockSound.locked()
        box?.postDelayed(stuck, 2500L)
    }

    /** Aquí el teléfono aún está desbloqueado: el editor se abre sin pedir nada, y al pausarse el escritorio esto se quita solo. */
    private fun customize() {
        if (!on || leaving || asked) return
        box?.removeCallbacks(sleep)
        try { act.startActivity(android.content.Intent(act, LockEditor::class.java)); android.util.Log.i("Hwalux", "doble toque: personalizar") } catch (_: Throwable) { leave() }
    }

    /** Vuelve el escritorio. */
    fun leave() {
        if (!on || leaving) return
        box?.removeCallbacks(sleep); box?.removeCallbacks(stuck)
        leaving = true; asked = false; home.visibility = View.VISIBLE; LockSound.back()
        fade.cancel(); if (dusk.isRunning || (night?.alpha ?: 0f) > 0f) night(0f, 0.2f)
        fade.start(SHOW, 1f)
    }

    /** Se quita sin animación: ya no está a la vista, o lo que hay delante es otra cosa. */
    fun drop() {
        if (!on) return
        on = false; if (live === this) live = null
        fade.cancel(); dusk.cancel()
        box?.let { it.removeCallbacks(sleep); it.removeCallbacks(stuck); root.removeView(it) }
        view?.rest()
        home.visibility = View.VISIBLE
        // El reloj del bloqueo puede haber tomado ya el relevo de la música y los avisos.
        if (LockNotices.listener === notice) LockNotices.listener = null
        if (LockMusic.listener === notice) { LockMusic.listener = null; LockMusic.stop() }
        box = null; view = null; night = null
        after?.let { n -> if (!RecentsGesture.openCovered(n.pkg, n.icon) { LockActivity.send(act, n) }) LockActivity.send(act, n) }; after = null
    }

    /** El escritorio deja de ser lo de delante: solo se queda si es porque se está apagando la pantalla. */
    fun paused() { if (on && !asked) LockSound.forget(); if (on && !asked && act.getSystemService(PowerManager::class.java).isInteractive) { after = null; drop() } }

    companion object {
        private var live: LockAway? = null
        /** Una llamada: se quita sin esperar a nada, para que se vea la del teléfono. */
        fun calling() { live?.let { a -> a.box?.post { a.after = null; a.drop() } } }
        private const val SHOW = 0.42f
        private const val DUSK = 0.55f
        private const val QUICK = 0.26f
        private const val STAY = 2500L
        /** Con «Personalizar» a la vista no se apaga antes de poder tocarlo. */
        private const val STAY_OFFER = 4800L
    }
}

/**
 * Los sonidos de bloquear y desbloquear del propio teléfono. Con el botón lateral los pone el sistema; al bloquear con doble toque
 * no suena ninguno de los dos (comprobado en EMUI 16), así que se ponen aquí, solo en ese caso. Obedece al ajuste de sonidos del teléfono, a su volumen y al modo silencio.
 */
internal object LockSound {
    private var pool: android.media.SoundPool? = null
    private var shut = 0; private var open = 0
    private val loaded = HashSet<Int>()
    /** Se pidió antes de estar cargado (unas centésimas): suena en cuanto lo esté. */
    private var due = 0
    /** Se bloqueó con doble toque: el de desbloquear también falta. */
    private var ours = false
    private val drop = Runnable { pool?.release(); pool = null; loaded.clear(); due = 0 }
    private val main = android.os.Handler(android.os.Looper.getMainLooper())

    fun ready(ctx: android.content.Context) {
        main.removeCallbacks(drop)
        val on = try { android.provider.Settings.System.getInt(ctx.contentResolver, "lockscreen_sounds_enabled", 1) == 1 } catch (_: Throwable) { true }
        if (!on) { drop.run(); return }
        if (pool == null) {
            fun path(key: String, other: String) = try { android.provider.Settings.Global.getString(ctx.contentResolver, key) } catch (_: Throwable) { null } ?: "/system/media/audio/ui/$other"
            pool = try {
                android.media.SoundPool.Builder().setMaxStreams(1).setAudioAttributes(android.media.AudioAttributes.Builder()
                    .setUsage(android.media.AudioAttributes.USAGE_ASSISTANCE_SONIFICATION).setContentType(android.media.AudioAttributes.CONTENT_TYPE_SONIFICATION).build()).build()
                    .also { p -> p.setOnLoadCompleteListener { _, id, status -> if (status == 0) { loaded.add(id); if (id == due) sound(id) } }; shut = p.load(path("lock_sound", "Lock.ogg"), 1); open = p.load(path("unlock_sound", "Unlock.ogg"), 1) }
            } catch (_: Throwable) { null }
        }
    }
    private fun sound(id: Int) { due = if (id in loaded) 0 else id; if (id in loaded) try { pool?.play(id, VOLUME, VOLUME, 1, 0, 1f) } catch (_: Throwable) { } }
    /** Los dos quedan cargados hasta desbloquear: en reposo no gastan. */
    fun shut() = sound(shut)
    fun locked() { ours = true }
    /** Se volvió al escritorio sin llegar a bloquear. */
    fun back() { sound(open); forget() }
    fun unlocked() { if (!ours) return; ours = false; sound(open); main.removeCallbacks(drop); main.postDelayed(drop, 3000L) }
    /** No llegó a bloquearse, o lo hizo el botón lateral: entonces los pone el sistema. */
    fun forget() { ours = false; main.removeCallbacks(drop); main.postDelayed(drop, 3000L) }
    /** El mismo volumen relativo que usa Android para este sonido (−6 dB). */
    private const val VOLUME = 0.5f
}
