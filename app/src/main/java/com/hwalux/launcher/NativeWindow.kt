package com.hwalux.launcher

import android.app.ActivityManager
import android.app.ActivityOptions
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Rect
import android.graphics.RectF
import android.os.Binder
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Parcel
import android.os.Parcelable
import android.os.SystemClock
import android.util.Log
import android.view.Choreographer
import android.view.SurfaceControl
import android.view.animation.AnimationUtils
import java.io.FileDescriptor
import java.io.FileOutputStream
import java.io.OutputStream
import java.lang.reflect.Method
import kotlin.system.exitProcess

/**
 * Experimental: abrir una app moviendo su ventana de verdad, y no un dibujo que la imita. Android solo se lo deja a quien tenga los
 * permisos de la depuración, así que lo hace un ayudante aparte ([NativeWindow]) que enciende Shizuku. Aquí está el lado de Hwalux: lo
 * enciende, le pide las aperturas y, si no contesta, la app se abre como siempre. También entra en las recientes de EMUI con la ventana
 * en el dedo, y lleva la app viva mientras se decide si se cierra. El escritorio solo se pide diciendo que es Hwalux quien lo pide: sin eso,
 * EMUI cree que el launcher se cae y ofrece desinstalarlo («Smart recovery»).
 */
object NativeOpen {
    /** Esta edición lleva el ayudante. En la que se publica, este archivo es otro que nunca mueve ventanas. */
    const val offered = true
    const val KEY = "native_open"
    const val RECENTS = "native_recents"
    /** La app sigue viva en el dedo, y se puede uno arrepentir: ver [hold]. */
    const val HOLD = "native_hold"
    const val ICONS = "island_clear"
    const val SYSTEM = "island_clear_system"
    private const val ANSWER_MS = 400L
    /** Lo que tardan en volver los iconos: si la cápsula solo se escondió un momento, no parpadean. */
    private const val ICONS_MS = 500L
    private const val AGAIN_MS = 60_000L

    private val main = Handler(Looper.getMainLooper())
    private var app: Context? = null
    private var helper: Shizu.Helper? = null
    private var starting = false
    private var failedAt = 0L
    private var lastServer: IBinder? = null
    private var count = 0
    private val waiting = HashMap<Int, (Boolean) -> Unit>()
    /** Listo para la próxima apertura. */
    var ready = false
        private set
    /** El teléfono no lo admite: se probó y no tiene lo que hace falta. */
    var refused = false
        private set

    fun on(ctx: Context, key: String) = ctx.getSharedPreferences(HomeSettings.FILE, Context.MODE_PRIVATE).getBoolean(key, false)
    /** El ayudante hace falta para alguna de las dos cosas. */
    fun wanted(ctx: Context) = on(ctx, KEY) || on(ctx, RECENTS) || on(ctx, HOLD) || on(ctx, ICONS) || on(ctx, SYSTEM)

    /** Quitar de la barra los iconos de avisos ([ICONS]) o los del sistema ([SYSTEM]) mientras haya dos cápsulas: puesto, si ya hay ayudante. La hora se queda. */
    fun clears(ctx: Context, key: String) = ctx.getSharedPreferences(HomeSettings.FILE, Context.MODE_PRIVATE).getBoolean(key, true)
    /** Lo que está quitado: 1, los avisos; 2, los del sistema. */
    private var hidden = 0
    private fun put(what: Int) { if (what != hidden && tell("iconos $what")) hidden = what }
    private val giveBack = Runnable { put(0) }
    private val hide: (Boolean) -> Boolean = { want ->
        main.removeCallbacks(giveBack)
        val c = app
        val what = if (!ready || c == null) 0 else (if (clears(c, ICONS)) 1 else 0) or (if (clears(c, SYSTEM)) 2 else 0)
        if (want) put(what) else if (hidden != 0) main.postDelayed(giveBack, ICONS_MS)
        want && hidden and 1 != 0
    }
    /** Al irse el ayudante, el sistema los devuelve solo. */
    private fun offerHide(yes: Boolean) {
        hidden = 0; main.removeCallbacks(giveBack)
        if (!yes && MusicIsland.hideIcons == null) return
        MusicIsland.hideIcons = if (yes) hide else null
        BarIcons.listener?.run()
    }

    /** Enciende o apaga el ayudante según el ajuste. Se llama al arrancar, al cambiarlo y cuando Shizuku aparece o se va. En el hilo principal. */
    fun renew(ctx: Context? = null, now: Boolean = false) {
        if (ctx != null) app = ctx.applicationContext
        // Desde Ajustes se acaba de tocar algo (quizá el permiso, en la propia Shizuku, que no avisa): sin esperar el minuto.
        if (now) failedAt = 0L
        val c = app ?: return
        if (!wanted(c)) { stop(); refused = false; failedAt = 0L; return }
        if (ready) introduce()
        if (helper != null || starting || refused || !Shizu.running) return
        // El minuto de espera solo protege frente a errores del mismo servidor.
        val server = Shizu.connection ?: return
        if (lastServer === server && failedAt != 0L && SystemClock.uptimeMillis() - failedAt < AGAIN_MS) return
        lastServer = server
        starting = true
        Thread({
            val h = try { if (Shizu.allowed()) Shizu.windowHelper(c, "NativeWindow").also { if (it == null) Log.w("Hwalux", "Ventana real: el ayudante no arrancó") } else { Log.i("Hwalux", "Ventana real: sin autorizar en Shizuku"); null } } catch (e: Throwable) { Log.w("Hwalux", "Ventana real: $e"); null }
            main.post {
                starting = false
                if (Shizu.connection !== server) { h?.close(); renew(); return@post }
                if (h == null) { failedAt = SystemClock.uptimeMillis(); return@post }
                if (!wanted(c)) { h.close(); return@post }
                helper = h; listen(h)
            }
        }, "ventana real").start()
    }

    private fun stop() { ready = false; known = false; stranger = false; dropHold(true); helper?.close(); helper = null; offerHide(false) }

    private fun listen(h: Shizu.Helper) = Thread({
        try { h.said.bufferedReader().forEachLine { line -> main.post { if (helper === h) heard(line) } } } catch (_: Throwable) { }
        h.close()
        main.post {
            if (helper !== h) return@post
            helper = null; ready = false; known = false; stranger = false; dropHold(true); failedAt = SystemClock.uptimeMillis(); still("$flying"); offerHide(false)
            for (f in ArrayList(waiting.values)) f(false)
            waiting.clear(); taken(false)
            // Si el servidor volvió antes de que se cerrara la tubería vieja, su aviso llegó con el ayudante anterior vivo.
            if (lastServer !== Shizu.connection) renew()
            Shizu.changed?.run()
        }
    }, "ventana real, respuestas").start()

    private fun heard(line: String) {
        val w = line.split(' ')
        when (w[0]) {
            "listo" -> { ready = true; failedAt = 0L; introduce(); offerHide(true); Shizu.changed?.run() }
            "siniconos" -> offerHide(false)
            "no" -> { refused = true; ready = false; Shizu.changed?.run() }
            "tengo" -> if (w.getOrNull(1) == "$peekId") { floats = w.getOrNull(2) == "flota"; taken(true) }
            "solto" -> if (w.getOrNull(1) == "$peekId") { val f = onLose; onLose = null; f?.invoke() }
            "nada" -> if (w.getOrNull(1) == "$peekId") taken(false)
            "cayo" -> if (w.getOrNull(1) == "$peekId") { val f = onLand; onLand = null; f?.invoke() }
            "ok", "mal" -> { if (w[0] == "mal") still(w.getOrNull(1)); w.getOrNull(1)?.toIntOrNull()?.let { waiting.remove(it) }?.invoke(w[0] == "ok") }
            "sale" -> if (w.getOrNull(1) == "$homeId") sold = true
            "viva" -> if (w.getOrNull(1) == "$homeId") { val f = onAlive; onAlive = null; f?.invoke() }
            // Android la corta a medio camino. Sin decírselo, el escritorio seguía dejándole su hueco y la app desaparecía de golpe.
            "cede" -> if (w.getOrNull(1) == "$homeId" && onBack == null) HomeActivity.current?.coverLive()
            "conozco" -> { known = true; Shizu.changed?.run() }
            "anonimo" -> { stranger = true; Shizu.changed?.run() }
            "devuelta" -> if (w.getOrNull(1) == "$homeId") back(w.getOrNull(2) != "mal")
            "sinviva", "vuelta" -> if (w.getOrNull(1) == "$homeId" && onBack != null) back(!sold) else if (w.getOrNull(1) == "$homeId" && holding) dropHold(sold && w.getOrNull(2) != "olvidada;")
                else if (w.getOrNull(1) == "$homeId" && w[0] == "vuelta") { homeId = -1; onAlive = null; onStay = null; if (HomeActivity.current?.liveNow == true) HomeActivity.current?.coverLive() }
                else if (w.getOrNull(1) == "$homeId") { homeId = -1; onAlive = null; val f = onStay; onStay = null; if (!sold) f?.invoke() }
            "fin", "quieta" -> still(w.getOrNull(1))
        }
        Log.i("Hwalux", "Ventana real: $line")
    }

    /**
     * Lo que Hwalux dibuja en este cuadro va por el segundo [t], y cuándo se verá. Cada uno llevaba su reloj y el dibujo tarda dos o tres
     * cuadros más en salir: la ventana de verdad iba por delante y se veían dos, transparentes y de distinto tamaño.
     */
    fun beat(t: Float) { if (flying >= 0) tell("paso $flying $t ${shownAt()}") }
    private fun shownAt() = AnimationUtils.currentAnimationTimeMillis() * 1_000_000L + ahead
    /** Cuánto pasa desde que empieza un cuadro hasta que se ve: lo dice Android en cada uno. */
    private var ahead = 25_000_000L
    private val clock = object : Choreographer.VsyncCallback {
        override fun onVsync(data: Choreographer.FrameData) {
            ahead = (data.preferredFrameTimeline.expectedPresentationTimeNanos - data.frameTimeNanos).coerceIn(4_000_000L, 60_000_000L)
            if (flying >= 0 || homeId >= 0) Choreographer.getInstance().postVsyncCallback(this)
        }
    }
    private fun watchClock() { Choreographer.getInstance().removeVsyncCallback(clock); Choreographer.getInstance().postVsyncCallback(clock) }

    /** La ventana que el ayudante está moviendo ahora, o -1; y quién espera a que la deje en su sitio. */
    private var flying = -1
    /** La ventana de una app está creciendo ahora mismo. */
    val flies: Boolean get() = flying >= 0
    private var onStill: (() -> Unit)? = null
    private fun still(id: String?) { if (id == "$flying") { flying = -1; onStill?.invoke() } }
    /**
     * Si la ventana de una app aún está creciendo, la pone ya en su sitio y avisa con [then]. Al cerrarla tan pronto, la imagen de la app se
     * tomaba con ella encogida: salía con sus esquinas y un trozo de escritorio dentro, y así viajaba con el dedo. False: no hay nada que esperar.
     */
    fun settle(then: () -> Unit): Boolean {
        if (flying < 0 || !ready || !tell("acaba $flying")) return false
        var told = false
        val once = { if (!told) { told = true; onStill = null; then() } }
        onStill = once; main.postDelayed({ once() }, STILL_MS)
        return true
    }
    private const val STILL_MS = 130L

    /** Pide abrir [door] creciendo desde [from]. False si no está listo; si lo está, [done] dice si la app salió. */
    fun open(door: ComponentName, from: RectF, width: Int, height: Int, corner: Float, speed: Float, done: (Boolean) -> Unit): Boolean {
        val h = helper
        if (!ready || h == null || width <= 0 || height <= 0 || app?.let { on(it, KEY) } != true) return false
        val id = ++count
        try {
            h.orders.write("abre $id ${door.flattenToString()} ${from.left} ${from.top} ${from.right} ${from.bottom} $width $height $corner $speed ${SystemClock.uptimeMillis()}\n".toByteArray())
            h.orders.flush()
        } catch (_: Throwable) { ready = false; return false }
        waiting[id] = done; flying = id
        watchClock()
        main.postDelayed({ waiting.remove(id)?.invoke(false) }, ANSWER_MS)
        return true
    }

    // ---------------- Volver al escritorio con la ventana de la app viva ----------------

    private var homeId = -1
    private var sold = false
    private var onAlive: (() -> Unit)? = null
    private var onStay: (() -> Unit)? = null
    /** El ayudante lleva (o va a llevar) la ventana de una app a su icono. */
    val leaving: Boolean get() = homeId >= 0
    /** Cuál es la que lleva, para no soltar otra más nueva. */
    val turn: Int get() = homeId
    /**
     * Trae el escritorio, la tarea [task], y pide que la ventana de [pkg] siga viva mientras vuelve a su icono. [alive]: ya la tiene, justo debajo
     * del escenario. [stay]: Android no quiso, y hay que ir al escritorio como siempre.
     */
    fun leave(pkg: String, task: Int, width: Int, height: Int, r: RectF, radius: Float, alive: () -> Unit, stay: () -> Unit): Boolean {
        if (!ready || helper == null || width <= 0 || height <= 0 || app?.let { on(it, KEY) } != true) return false
        val id = ++count
        homeId = id; sold = false; onAlive = alive; onStay = stay
        if (!tell("casa $id $pkg $task $width $height ${r.left} ${r.top} ${r.width()} ${r.height()} $radius")) { homeId = -1; onAlive = null; onStay = null; return false }
        watchClock()
        main.postDelayed({ if (homeId == id && !sold) { arrived(); stay() } }, LEAVE_MS)
        return true
    }
    /**
     * Por dónde va, y cuándo se verá lo que Hwalux dibuja a su alrededor. Se colocaba en cuanto llegaba la orden, dos o tres cuadros antes que
     * su marco: lo de dentro iba descolocado y parecía parpadear.
     */
    fun follow(r: RectF, radius: Float, zoom: Float) { if (homeId >= 0) tell("viaja $homeId ${r.left} ${r.top} ${r.width()} ${r.height()} $radius $zoom ${shownAt()}") }
    /** Ya no se ve: Android puede dar la vuelta por acabada. */
    fun arrived() { if (holding) giveBack { } else if (homeId >= 0 && onBack == null) { tell("llego $homeId"); homeId = -1; onAlive = null; onStay = null } }
    private const val LEAVE_MS = 140L

    // ---------------- La app viva en el dedo ----------------

    /**
     * El escritorio se trae «de paso», como lo hace el launcher de EMUI: la app no llega a pararse, su ventana sigue al dedo y, si uno se
     * arrepiente, vuelve a quedar delante tal como estaba. Solo se admite al pedir Inicio.
     */
    var holding = false
        private set
    /** Se está devolviendo la app a la que se volvió. */
    val returning: Boolean get() = onBack != null
    private var onBack: ((Boolean) -> Unit)? = null
    private var onLost: ((Boolean) -> Unit)? = null
    /**
     * El ayudante ya sabe quién le manda. EMUI cuenta los inicios que llegan sin app que los pida, porque así se levanta un launcher que se
     * cae: con varios en un minuto le quita el puesto a Hwalux y ofrece desinstalarlo. El que lo pide es Hwalux y así consta; sin eso, no se pide.
     */
    var known = false
        private set
    /** Se le dijo, y no le sirvió: en este teléfono no se puede. */
    var stranger = false
        private set
    @Volatile private var word = ""
    private fun introduce() {
        val c = app ?: return
        if (known || stranger || !on(c, HOLD)) return
        word = java.util.UUID.randomUUID().toString()
        tell("soy $word ${c.packageName}")
    }
    /** La identidad de esta app para el sistema. Solo para el ayudante, que trae la palabra que se le dio. */
    internal fun identity(said: String?): IBinder? {
        if (word.isEmpty() || said != word || app?.let { on(it, HOLD) } != true) return null
        word = ""
        return try {
            val t = Class.forName("android.app.ActivityThread"); val me = t.getMethod("currentActivityThread").invoke(null)
            t.getMethod("getApplicationThread").invoke(me) as IBinder
        } catch (e: Throwable) { Log.w("Hwalux", "Ventana real: sin identidad: $e"); null }
    }
    /** [alive]: ya la tiene. [lost]: no pudo ser o se la quitaron; con true, el escritorio ha quedado delante. */
    fun hold(pkg: String, width: Int, height: Int, r: RectF, radius: Float, alive: () -> Unit, lost: (Boolean) -> Unit): Boolean {
        if (!ready || !known || leaving || width <= 0 || height <= 0 || app?.let { on(it, HOLD) } != true) return false
        val id = ++count
        homeId = id; sold = false; holding = true; onAlive = alive; onStay = null; onLost = lost
        if (!tell("coge $id $pkg $width $height ${r.left} ${r.top} ${r.width()} ${r.height()} $radius")) { homeId = -1; holding = false; onAlive = null; onLost = null; return false }
        watchClock()
        return true
    }
    /** Se soltó hacia el inicio: el escritorio se queda, y la ventana va a su icono. [stay]: al final no se había pedido. */
    fun release(stay: () -> Unit) {
        if (!holding) { stay(); return }
        val id = homeId
        holding = false; onLost = null; onStay = stay; tell("queda $id")
        main.postDelayed({ if (homeId == id && !sold) { arrived(); stay() } }, LEAVE_MS)
    }
    /** La app vuelve a quedar delante. [done] recibe false si no se pudo y hay que abrirla otra vez. */
    fun giveBack(done: (Boolean) -> Unit) {
        if (!holding) { done(true); return }
        val id = homeId
        holding = false; onLost = null; onAlive = null; onBack = done
        if (!tell("devuelve $id")) { back(false); return }
        main.postDelayed({ if (homeId == id) back(false) }, BACK_MS)
    }
    private fun back(ok: Boolean) { homeId = -1; onAlive = null; onStay = null; val f = onBack; onBack = null; f?.invoke(ok) }
    private fun dropHold(home: Boolean) {
        if (onBack != null) back(false)
        if (!holding) return
        holding = false; homeId = -1; onAlive = null; onStay = null
        val f = onLost; onLost = null; f?.invoke(home)
    }
    private const val BACK_MS = 300L

    // ---------------- Entrar en las recientes con la ventana en el dedo ----------------

    private var peekId = -1
    private var onTake: ((Boolean) -> Unit)? = null
    private var onLand: (() -> Unit)? = null
    private var onLose: (() -> Unit)? = null
    /** Esa app se deja usar en ventana flotante. */
    var floats = false
        private set
    /** La última app que se tuvo en el dedo, a ventana flotante de EMUI. */
    fun float(): Boolean = tell("flota")
    private fun taken(yes: Boolean) { val f = onTake; onTake = null; if (!yes) onLand = null; f?.invoke(yes) }
    private fun tell(s: String) = try { helper!!.orders.write("$s\n".toByteArray()); helper!!.orders.flush(); true } catch (_: Throwable) { false }

    /**
     * Pide la ventana de [pkg] y las recientes de EMUI, que quedan detrás de ella y se mueven a la vez. [card] es el sitio de su tarjeta y
     * [inset], la barra de estado, que la tarjeta no lleva; [foot], la de abajo. [lost]: el sistema se la quitó con el dedo aún puesto. [took] dice si las entregó; [landed], que la ventana ya está en su tarjeta.
     */
    fun peek(pkg: String, width: Int, height: Int, inset: Int, foot: Int, card: RectF, corner: Float, speed: Float, took: (Boolean) -> Unit, landed: () -> Unit, lost: () -> Unit): Boolean {
        if (!ready || helper == null || width <= 0 || height <= 0 || app?.let { on(it, RECENTS) } != true) return false
        peekId = ++count
        if (!tell("toma $peekId $pkg $width $height $inset $foot ${card.left} ${card.top} ${card.width()} $corner $speed")) return false
        onTake = took; onLand = landed; onLose = lost; floats = false
        return true
    }
    /** Al poner el dedo en la barra: que las recientes estén ya hechas, sin enseñarlas, para cuando frene. */
    fun prepare() { if (ready && app?.let { on(it, RECENTS) } == true) tell("prepara") }
    /** Dónde lleva el dedo la ventana. */
    fun carry(r: RectF, radius: Float) { tell("va $peekId ${r.left} ${r.top} ${r.width()} $radius") }
    fun land() { tell("cae $peekId") }
    /** Ya no hace falta: el escenario la tapa. */
    fun letGo() { if (peekId >= 0) { onTake = null; onLand = null; onLose = null; tell("suelta $peekId"); peekId = -1 } }
}

/**
 * El ayudante. No corre dentro de Hwalux: Shizuku lo lanza como un proceso suelto con la identidad de la depuración, lee órdenes por su
 * entrada y se acaba cuando esta se cierra. Las piezas de Android que usa no son públicas: se buscan por su nombre al empezar y, si falta
 * alguna, contesta «no» y Hwalux sigue como siempre.
 */
object NativeWindow {
    private const val REMOTE = "android.window.IRemoteTransition"
    private const val FINISHED = "android.window.IRemoteTransitionFinishedCallback"

    private lateinit var main: Handler
    private val out: OutputStream = FileOutputStream(FileDescriptor.out)
    @Synchronized private fun say(s: String) { try { out.write((s.replace('\n', ' ') + "\n").toByteArray()); out.flush() } catch (_: Throwable) { exitProcess(0) } }

    private lateinit var tasks: Any
    private lateinit var start: Method
    private lateinit var asRemote: Method
    private lateinit var asFinished: Method
    private lateinit var finished: Method
    private lateinit var wrap: java.lang.reflect.Constructor<*>
    private lateinit var option: Method
    private lateinit var info: Parcelable.Creator<*>
    private lateinit var changes: Method
    private lateinit var leashOf: Method
    private lateinit var modeOf: Method
    private lateinit var taskOf: Method
    private lateinit var setCorner: Method
    private var startCode = 0; private var mergeCode = 0
    /** Solo para las recientes; si falta, abrir sigue funcionando. */
    private var fromRecents: Method? = null
    private var listTasks: Method? = null
    private var preload: Method? = null
    /** Solo para llevar la app viva; si falta algo, lo demás sigue funcionando. */
    private var passing: Method? = null
    private var kindOf: Method? = null
    private var tokenOf: Method? = null
    private var changeSet: Class<*>? = null
    private var toFront: Method? = null
    private var putBack: Method? = null
    /** Hwalux, que es quien pide el escritorio. */
    private var boss: Any? = null
    private var bossName = ""

    private fun find() {
        tasks = Class.forName("android.app.ActivityTaskManager").getMethod("getService").invoke(null)!!
        start = tasks.javaClass.methods.first { it.name == "startActivityAsUser" && it.parameterCount == 12 }
        val stub = Class.forName("$REMOTE\$Stub")
        fun code(n: String) = stub.getDeclaredField("TRANSACTION_$n").apply { isAccessible = true }.getInt(null)
        startCode = code("startAnimation"); mergeCode = code("mergeAnimation")
        asRemote = stub.getMethod("asInterface", IBinder::class.java)
        asFinished = Class.forName("$FINISHED\$Stub").getMethod("asInterface", IBinder::class.java)
        finished = Class.forName(FINISHED).methods.first { it.name == "onTransitionFinished" && it.parameterCount == 2 }
        val rt = Class.forName("android.window.RemoteTransition")
        wrap = rt.getConstructor(Class.forName(REMOTE), String::class.java)
        option = ActivityOptions::class.java.getMethod("makeRemoteTransition", rt)
        val ti = Class.forName("android.window.TransitionInfo"); val ch = Class.forName("android.window.TransitionInfo\$Change")
        info = ti.getField("CREATOR").get(null) as Parcelable.Creator<*>
        changes = ti.getMethod("getChanges")
        leashOf = ch.getMethod("getLeash"); modeOf = ch.getMethod("getMode"); taskOf = ch.getMethod("getTaskInfo")
        setCorner = SurfaceControl.Transaction::class.java.getMethod("setCornerRadius", SurfaceControl::class.java, Float::class.javaPrimitiveType)
        fromRecents = tasks.javaClass.methods.firstOrNull { it.name == "startActivityFromRecents" && it.parameterCount == 2 }
        preload = tasks.javaClass.methods.firstOrNull { it.name == "preloadRecentsActivity" && it.parameterCount == 1 }
        listTasks = tasks.javaClass.methods.firstOrNull { it.name == "getTasks" && it.parameterCount == 4 }
        try {
            val set = Class.forName("android.window.WindowContainerTransaction"); val token = Class.forName("android.window.WindowContainerToken")
            kindOf = android.app.TaskInfo::class.java.getMethod("getActivityType"); tokenOf = android.app.TaskInfo::class.java.getMethod("getToken")
            toFront = set.getMethod("reorder", token, Boolean::class.javaPrimitiveType); putBack = set.getMethod("restoreTransientOrder", token)
            changeSet = set
            passing = ActivityOptions::class.java.getMethod("setTransientLaunch")
        } catch (_: Throwable) { passing = null }
    }

    /** Pregunta a Hwalux por su identidad, con la palabra que él acaba de dar. */
    private fun meet(word: String, name: String) {
        val authority = "$name.shizuku"; val mark = Binder()
        val am = Class.forName("android.app.ActivityManager").getMethod("getService").invoke(null)!!
        val box = am.javaClass.getMethod("getContentProviderExternal", String::class.java, Int::class.javaPrimitiveType, IBinder::class.java, String::class.java).invoke(am, authority, 0, mark, "hwalux")!!
        try {
            val door = box.javaClass.getField("provider").get(box)!!
            val me = android.content.AttributionSource.Builder(android.os.Process.myUid()).setPackageName("com.android.shell").build()
            val said = Class.forName("android.content.IContentProvider").getMethod("call", android.content.AttributionSource::class.java, String::class.java, String::class.java, String::class.java, Bundle::class.java)
                .invoke(door, me, authority, "quien", word, null) as? Bundle
            val b = said?.getBinder("quien") ?: throw IllegalStateException("sin respuesta")
            boss = Class.forName("android.app.IApplicationThread\$Stub").getMethod("asInterface", IBinder::class.java).invoke(null, b)
            bossName = name
        } finally { try { am.javaClass.getMethod("removeContentProviderExternalAsUser", String::class.java, IBinder::class.java, Int::class.javaPrimitiveType).invoke(am, authority, mark, 0) } catch (_: Throwable) { } }
    }

    @JvmStatic fun main(args: Array<String>) {
        @Suppress("DEPRECATION") Looper.prepareMainLooper()
        main = Handler(Looper.getMainLooper())
        try { find() } catch (t: Throwable) { say("no $t"); exitProcess(1) }
        Thread {
            try { System.`in`.bufferedReader().forEachLine { l -> main.post { order(l) } } } catch (_: Throwable) { }
            exitProcess(0)
        }.start()
        say("listo")
        Looper.loop()
    }

    private fun order(line: String) {
        val w = line.split(' ')
        when (w[0]) {
            "toma" -> { take(w); return }
            "casa" -> { leave(w); return }
            "soy" -> { try { meet(w[1], w[2]); say(if (passing != null && boss != null) "conozco" else "anonimo") } catch (t: Throwable) { say("anonimo ${t.cause ?: t}") }; return }
            "coge" -> { hold(w); return }
            "queda" -> { away?.takeIf { it.id == w[1] }?.keep(); return }
            "devuelve" -> { val a = away?.takeIf { it.id == w[1] }; if (a != null) a.giveBack() else say("devuelta ${w[1]} mal"); return }
            "viaja" -> { away?.takeIf { it.id == w[1] }?.at(w[2].toFloat(), w[3].toFloat(), w[4].toFloat(), w[5].toFloat(), w[6].toFloat(), w[7].toFloat(), w[8].toLong()); return }
            "llego" -> { away?.takeIf { it.id == w[1] }?.arrived(); return }
            "flota" -> { float(); return }
            "iconos" -> { try { icons(w[1].toInt()) } catch (t: Throwable) { say("siniconos ${t.cause ?: t}") }; return }
            "prepara" -> { try { readyRecents() } catch (_: Throwable) { }; return }
            "va" -> { peek?.takeIf { it.id == w[1] }?.at(w[2].toFloat(), w[3].toFloat(), w[4].toFloat(), w[5].toFloat()); return }
            "cae" -> { peek?.takeIf { it.id == w[1] }?.land(); return }
            "paso" -> { grow?.takeIf { it.id == w[1] }?.beat(w[2].toFloat(), w[3].toLong()); return }
            "acaba" -> { grow?.takeIf { it.id == w[1] }?.hurry(); return }
            "suelta" -> { peek?.takeIf { it.id == w[1] }?.drop("suelta"); return }
        }
        if (w.size != 12 || w[0] != "abre") return
        val id = w[1]
        try {
            val door = ComponentName.unflattenFromString(w[2])!!
            fun f(i: Int) = w[i].toFloat()
            val from = RectF(f(3), f(4), f(5), f(6))
            val grow = Grow(id, door.packageName, from, f(7), f(8), f(9), f(10), w[11].toLong()).also { this.grow = it }
            val opts = option.invoke(null, wrap.newInstance(asRemote.invoke(null, grow), "hwalux")) as ActivityOptions
            val go = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setComponent(door)
                // Sin animación: a veces EMUI no nos entrega la ventana, y entonces ponía la suya encima de la nuestra.
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED or Intent.FLAG_ACTIVITY_NO_ANIMATION)
            go.sourceBounds = Rect(from.left.toInt(), from.top.toInt(), from.right.toInt(), from.bottom.toInt())
            val code = start.invoke(tasks, null, "com.android.shell", null, go, null, null, null, 0, 0, null, opts.toBundle() ?: Bundle(), 0) as Int
            // De 0 a 3 la app sale; lo demás es que Android no quiso.
            say(if (code in 0..3) "ok $id $code" else "mal $id $code")
            main.postDelayed({ if (!grow.came) say("fin $id ignorada: EMUI no entregó la ventana") }, 1200L)
        } catch (t: Throwable) { say("mal $id ${t.cause ?: t}") }
    }

    /** Quien pide que no haya iconos es esto: si el ayudante se acaba, muera como muera, el sistema lo nota y los devuelve. */
    private val holder = Binder()
    private fun icons(what: Int) {
        val door = Class.forName("android.os.ServiceManager").getMethod("getService", String::class.java).invoke(null, "statusbar") as IBinder
        val bar = Class.forName("com.android.internal.statusbar.IStatusBarService\$Stub").getMethod("asInterface", IBinder::class.java).invoke(null, door)!!
        // StatusBarManager.DISABLE_NOTIFICATION_ICONS y DISABLE_SYSTEM_INFO
        val off = (if (what and 1 != 0) 0x00020000 else 0) or (if (what and 2 != 0) 0x00100000 else 0)
        bar.javaClass.methods.first { it.name == "disableForUser" && it.parameterCount == 4 }.invoke(bar, off, holder, "com.android.shell", 0)
        say("iconos $what")
    }

    private var peek: Peek? = null
    private var grow: Grow? = null
    /** La pantalla de recientes no se deja abrir desde fuera, pero una tarea que ya existe sí se puede traer al frente. */
    private fun recentsTask(): Int? {
        val all = listTasks?.invoke(tasks, 60, false, false, 0) as? List<*> ?: return null
        return all.firstNotNullOfOrNull { t -> (t as? ActivityManager.RunningTaskInfo)?.takeIf { (it.baseActivity ?: it.baseIntent?.component)?.className?.endsWith(".RecentsActivity") == true }?.taskId }
    }

    /** «Atrás» en las recientes las destruye: Android las vuelve a crear por detrás en unos 10 ms, sin que se vean. */
    private fun readyRecents(): Int? {
        recentsTask()?.let { return it }
        val go = preload ?: return null
        go.invoke(tasks, Intent().setComponent(ComponentName("com.huawei.android.launcher", "com.huawei.android.launcher.quickstep.RecentsActivity"))); return recentsTask()
    }

    /** La tarea que se tuvo en el dedo. */
    private var held = -1
    private fun float() {
        try {
            val opts = ActivityOptions.makeBasic()
            ActivityOptions::class.java.getMethod("setLaunchWindowingMode", Int::class.javaPrimitiveType).invoke(opts, EMUI_FREEFORM)
            say("flotando ${fromRecents!!.invoke(tasks, held, opts.toBundle())}")
        } catch (t: Throwable) { say("flotando no ${t.cause ?: t}") }
    }

    private fun take(w: List<String>) {
        val id = w[1]
        try {
            peek?.drop("otra")
            val task = readyRecents(); val go = fromRecents
            if (task == null || go == null) { say("nada $id sin recientes abiertas antes"); return }
            fun f(i: Int) = w[i].toFloat()
            val p = Peek(id, w[2], f(3), f(4), f(5), f(6), f(7), f(8), f(9), f(10), f(11)); peek = p
            val opts = option.invoke(null, wrap.newInstance(asRemote.invoke(null, p), "hwalux")) as ActivityOptions
            val code = go.invoke(tasks, task, opts.toBundle() ?: Bundle()) as Int
            if (code !in 0..3) { peek = null; say("nada $id $code") }
        } catch (t: Throwable) { peek = null; say("nada $id ${t.cause ?: t}") }
    }

    /**
     * Las recientes con la ventana en el dedo. Ellas están quietas en su sitio y solo se mueve la ventana. De ellas se enseña lo que queda a
     * la izquierda: el hueco del centro es la tarjeta de esta misma app, y se vería dos veces. Se abre cuando la ventana llega y lo tapa.
     */
    private class Peek(val id: String, val pkg: String, val w: Float, val h: Float, val inset: Float, val foot: Float, val cardL: Float, val cardT: Float, val cardW: Float, val corner: Float, val speed: Float) : Binder(), Choreographer.FrameCallback {
        private var app: SurfaceControl? = null
        private var cards: SurfaceControl? = null
        private var done: IBinder? = null
        private var gone = false
        private val tx = SurfaceControl.Transaction()
        private val asked = SystemClock.uptimeMillis()
        private var cameAt = 0L
        private var left = 0f; private var top = 0f; private var wide = w; private var round = 0f; private var cut = 0f
        private var landAt = 0L; private var wantLand = false
        private var l0 = 0f; private var t0 = 0f; private var w0 = 0f; private var r0 = 0f; private var c0 = 0f
        private var near = 0f
        private var multi = false
        private var last = 0L
        private val gaps = ArrayList<Float>(256)

        override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
            when (code) {
                startCode -> {
                    data.enforceInterface(REMOTE)
                    data.readStrongBinder()
                    val what = data.readTypedObject(info); val t = data.readTypedObject(SurfaceControl.Transaction.CREATOR)
                    val end = data.readStrongBinder()
                    main.post { begin(what, t, end) }
                }
                mergeCode -> main.post { drop("con prisa") }
                in FIRST_CALL_TRANSACTION..LAST_CALL_TRANSACTION -> Unit
                else -> return super.onTransact(code, data, reply, flags)
            }
            return true
        }

        fun at(l: Float, t: Float, wide: Float, r: Float) { if (landAt == 0L) { left = l; top = t; this.wide = wide; round = r } }

        private fun begin(what: Any?, t: SurfaceControl.Transaction?, end: IBinder?) {
            done = end
            try {
                for (c in changes.invoke(what) as List<*>) {
                    val s = leashOf.invoke(c) as? SurfaceControl ?: continue
                    val task = taskOf.invoke(c) as? ActivityManager.RunningTaskInfo
                    val mode = modeOf.invoke(c) as Int
                    when {
                        task != null && (mode == 2 || mode == 4) && app == null -> { app = s; held = task.taskId; multi = try { task.javaClass.getField("supportsMultiWindow").getBoolean(task) } catch (_: Throwable) { true } }
                        task != null && (mode == 1 || mode == 3) && task.baseActivity?.className?.endsWith(".RecentsActivity") == true -> cards = s
                        else -> t?.setAlpha(s, 1f)
                    }
                }
                val a = app; val r = cards
                if (gone || t == null || a == null || r == null) { t?.apply(); val g = gone; finish("sin piezas"); if (!g) say("nada $id sin ventana"); return }
                cameAt = SystemClock.uptimeMillis()
                t.setLayer(r, 900); t.setVisibility(r, true); t.setLayer(a, 1000); t.setVisibility(a, true); t.setAlpha(a, 1f)
                t.setFrameRate(a, 120f, Surface_DEFAULT, Surface_ALWAYS)
                pose(t, 0f); t.apply()
                say("tengo $id ${if (multi) "flota" else "no"} a los ${cameAt - asked} ms")
                // Igual que al abrir: el tope cuenta aunque no lleguen cuadros.
                main.postDelayed({ if (!gone) drop("demasiado") }, HOLD_MS + SPARE_MS)
                if (wantLand) land()
                Choreographer.getInstance().postFrameCallback(this)
            } catch (e: Throwable) { try { t?.apply() } catch (_: Throwable) { }; finish("fallo $e"); say("nada $id") }
        }

        fun land() {
            wantLand = true
            if (cameAt == 0L || landAt != 0L) return
            l0 = left; t0 = top; w0 = wide; r0 = round; c0 = cut; landAt = SystemClock.uptimeMillis()
            main.postDelayed({ if (!gone) drop("sin cuadros") }, ((LAND_S + 0.09f) * speed * 1000f).toLong() + SPARE_MS)
        }

        override fun doFrame(ns: Long) {
            if (gone) return
            val at = ns / 1_000_000L
            if (last != 0L) gaps.add((ns - last) / 1e6f)
            last = ns
            try {
                var fade = 1f
                if (landAt != 0L) {
                    val s = (at - landAt).coerceAtLeast(0L) / 1000f / speed
                    val p = if (s >= LAND_S) 1f else Motion.spring(s, 0.32f, 1f).coerceIn(0f, 1.02f)
                    left = mix(l0, cardL, p); wide = mix(w0, cardW, p); round = mix(r0, corner, p); near = p.coerceAtMost(1f); cut = mix(c0, 1f, near)
                    top = mix(t0, cardT - inset * cardW / w, p)
                    fade = 1f - ((s - LAND_S) / 0.09f).coerceIn(0f, 1f)
                    if (fade <= 0f) { finish("bien"); say("cayo $id"); return }
                } else if (at - cameAt > HOLD_MS) { drop("demasiado"); return }
                val seen = ((at - cameAt) / CARDS_MS).coerceIn(0f, 1f)
                // La tarjeta no lleva la barra de estado: entera, la ventana le tapaba el nombre.
                if (landAt == 0L) cut = seen
                pose(tx, seen); tx.setAlpha(app!!, fade); tx.apply()
                Choreographer.getInstance().postFrameCallback(this)
            } catch (e: Throwable) { drop("fallo $e") }
        }

        private fun mix(a: Float, b: Float, k: Float) = a + (b - a) * k
        private fun pose(t: SurfaceControl.Transaction, seen: Float) {
            val a = app ?: return; val r = cards ?: return
            val s = (wide / w).coerceAtLeast(0.05f)
            t.setPosition(a, left, top); t.setScale(a, s, s)
            t.setCrop(a, Rect(0, (inset * cut).toInt(), Math.ceil(w.toDouble()).toInt(), Math.ceil(h.toDouble()).toInt()))
            setCorner.invoke(t, a, round / s)
            val soft = seen * seen * (3f - 2f * seen)
            t.setPosition(r, -cardW * 0.09f * (1f - soft), 0f)
            val open = ((near - 0.8f) / 0.2f).coerceIn(0f, 1f)
            t.setCrop(r, Rect(0, 0, Math.ceil(mix(cardL - cardW * 0.035f, w, open).toDouble()).toInt(), Math.ceil((if (open >= 1f) h else h - foot).toDouble()).toInt()))
            t.setAlpha(r, soft)
        }

        fun drop(how: String) { if (gone) return; if (cameAt == 0L && done == null) { gone = true; peek = null; return }; val landing = landAt != 0L; finish(how); if (landing) say("cayo $id") else if (how != "suelta") say("solto $id") }

        private fun finish(how: String) {
            gone = true; if (peek === this) peek = null
            Choreographer.getInstance().removeFrameCallback(this)
            try { cards?.let { tx.setPosition(it, 0f, 0f); tx.setCrop(it, null); tx.setAlpha(it, 1f); tx.apply() } } catch (_: Throwable) { }
            val d = done; done = null
            try { if (d != null) finished.invoke(asFinished.invoke(null, d), null, null) } catch (_: Throwable) { }
            gaps.sort()
            say("fin $id recientes $how; ${gaps.size + 1} cuadros" + (if (gaps.isEmpty()) "" else ", mediana ${"%.1f".format(gaps[gaps.size / 2])} ms, peor ${"%.1f".format(gaps.last())}, largos ${gaps.count { it > 12.5f }}"))
        }
    }

    private var away: Away? = null
    /**
     * Al escritorio con la ventana de la app viva. Se trae al frente la pantalla de Hwalux, que ya existe, en vez de pedir Inicio: pedido varias
     * veces seguidas desde aquí, EMUI creía que el escritorio fallaba y ofrecía desinstalarlo.
     */
    private fun leave(w: List<String>) {
        val id = w[1]
        try {
            away?.finish("otra")
            val go = fromRecents
            if (go == null || w.size != 11) { say("sinviva $id"); return }
            fun f(i: Int) = w[i].toFloat()
            val a = Away(id, w[2], f(4), f(5)).also { away = it }
            a.at(f(6), f(7), f(8), f(9), f(10), 1f, 0L)
            val opts = option.invoke(null, wrap.newInstance(asRemote.invoke(null, a), "hwalux")) as ActivityOptions
            val code = go.invoke(tasks, w[3].toInt(), opts.toBundle() ?: Bundle()) as Int
            if (code in 0..3) say("sale $id $code") else { away = null; say("sinviva $id $code") }
        } catch (t: Throwable) { away = null; say("sinviva $id ${t.cause ?: t}") }
    }

    /**
     * Con el dedo aún puesto: el escritorio llega debajo y la app ni se entera, hasta que se suelte. Se pide en nombre de Hwalux, y sin decir
     * qué pantalla: diciéndola, EMUI la tomaría por una cualquiera y abriría un segundo escritorio.
     */
    private fun hold(w: List<String>) {
        val id = w[1]
        try {
            away?.finish("otra")
            val who = boss; val pass = passing
            if (who == null || pass == null || w.size != 10) { say("sinviva $id"); return }
            fun f(i: Int) = w[i].toFloat()
            val a = Away(id, w[2], f(3), f(4), true).also { away = it }
            a.at(f(5), f(6), f(7), f(8), f(9), 1f, 0L)
            val opts = option.invoke(null, wrap.newInstance(asRemote.invoke(null, a), "hwalux")) as ActivityOptions
            pass.invoke(opts)
            val go = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME).setPackage(bossName).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            val code = start.invoke(tasks, who, "com.android.shell", null, go, null, null, null, 0, 0, null, opts.toBundle() ?: Bundle(), 0) as Int
            if (code in 0..3) say("sale $id $code") else { away = null; say("sinviva $id $code") }
        } catch (t: Throwable) { away = null; say("sinviva $id ${t.cause ?: t}") }
    }

    /** La app que se cierra: su ventana va donde diga el escritorio, por debajo de lo que él dibuja, hasta que es un icono. */
    private class Away(val id: String, val pkg: String, val w: Float, val h: Float, private var held: Boolean = false) : Binder() {
        private var appKey: Any? = null; private var homeKey: Any? = null; private var regret = false
        private var app: SurfaceControl? = null
        private var done: IBinder? = null
        private var gone = false; private var over = false
        private val tx = SurfaceControl.Transaction()
        private val asked = SystemClock.uptimeMillis()
        private var left = 0f; private var top = 0f; private var wide = w; private var high = h; private var round = 0f
        private var moves = 0
        /** Empezó con el dedo puesto. */
        private val born = held
        /** Cuánto se acerca lo de dentro, sin que cambie la ventana. */
        private var near = 1f

        override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
            when (code) {
                startCode -> {
                    data.enforceInterface(REMOTE)
                    data.readStrongBinder()
                    val what = data.readTypedObject(info); val t = data.readTypedObject(SurfaceControl.Transaction.CREATOR)
                    val end = data.readStrongBinder()
                    main.post { begin(what, t, end) }
                }
                // Se abre otra cosa mientras aún vuelve: que no espere.
                mergeCode -> {
                    var what: Any? = null; var t: SurfaceControl.Transaction? = null; var end: IBinder? = null
                    try {
                        data.enforceInterface(REMOTE); data.readStrongBinder()
                        what = data.readTypedObject(info); t = data.readTypedObject(SurfaceControl.Transaction.CREATOR)
                        data.readStrongBinder(); end = data.readStrongBinder()
                    } catch (_: Throwable) { end = null }
                    main.post { giveWay(what, t, end) }
                }
                in FIRST_CALL_TRANSACTION..LAST_CALL_TRANSACTION -> Unit
                else -> return super.onTransact(code, data, reply, flags)
            }
            return true
        }

        /**
         * Android quiere seguir con otra cosa. Si el escritorio ya la había dado por acabada, en el acto. Si no, es que la app se destruye mientras
         * vuelve (Firefox, al cambiar de icono): primero que el escritorio ponga su foto encima, y luego se suelta.
         */
        private fun giveWay(what: Any?, t: SurfaceControl.Transaction?, end: IBinder?) {
            if (gone) return
            val rest = if (app == null || t == null || end == null) null else remains(what)
            if (rest != null) pending = { absorb(rest, t!!, end!!) }
            if (app == null || over || regret || held && rest == null) { finish("con prisa"); return }
            say("cede $id"); main.postDelayed({ finish("cortada") }, YIELD_MS)
        }
        /** El segundo cierre, que hay que dar por hecho antes de acabar el nuestro, sea por lo que sea. */
        private var pending: (() -> Unit)? = null
        /** Las ventanas de lo que llega, si no es más que esta misma app acabando de cerrarse; con cualquier otra cosa, null. */
        private fun remains(what: Any?): List<SurfaceControl>? = try {
            val all = changes.invoke(what) as List<*>; val out = ArrayList<SurfaceControl>()
            val mine = all.isNotEmpty() && all.all { c ->
                val task = taskOf.invoke(c) as? ActivityManager.RunningTaskInfo; val mode = modeOf.invoke(c) as Int
                (leashOf.invoke(c) as? SurfaceControl)?.let { out.add(it) }
                task != null && (mode == 2 || mode == 4) && (task.baseActivity?.packageName == pkg || task.topActivity?.packageName == pkg || task.baseIntent.component?.packageName == pkg)
            }
            if (mine) out else { say("aparte $id ${all.joinToString(" ") { c -> "${modeOf.invoke(c)}:${(taskOf.invoke(c) as? ActivityManager.RunningTaskInfo)?.baseIntent?.component?.packageName}" }}"); null }
        } catch (_: Throwable) { null }
        /**
         * Se da por hecho ese segundo cierre, sin que se vea. Suelto, EMUI desvanecía lo que quedaba de la app, un fondo liso, a pantalla
         * completa: asomaba como una franja clara detrás de la barra de estado. Tiene que ir antes de acabar la nuestra.
         */
        private fun absorb(rest: List<SurfaceControl>, t: SurfaceControl.Transaction, end: IBinder) { try {
            for (s in rest) t.setAlpha(s, 0f)
            t.apply(); finished.invoke(asFinished.invoke(null, end), null, null); say("absorbe $id")
        } catch (_: Throwable) { } }

        /** Se soltó hacia el inicio: desde aquí es un cierre como los demás. */
        fun keep() { held = false; if (done != null) main.postDelayed({ finish("demasiado") }, AWAY_MS) }
        fun giveBack() { regret = true; if (done != null) finish("arrepentida", true) }

        fun at(l: Float, t: Float, wide: Float, high: Float, r: Float, zoom: Float, seen: Long) {
            left = l; top = t; this.wide = wide; this.high = high; round = r; near = zoom.coerceAtLeast(1f)
            // En el mismo cuadro en que se verá su marco, no antes.
            if (app != null && !gone) try { pose(tx); if (Build.VERSION.SDK_INT >= 35 && seen > 0L) tx.setDesiredPresentTimeNanos(seen - HALF_NS); tx.apply(); moves++ } catch (_: Throwable) { finish("fallo") }
        }
        /** Ya es un icono, o no hace falta. */
        fun arrived() { over = true; if (done != null) main.postDelayed({ finish("bien") }, LAST_MS) }

        private fun begin(what: Any?, t: SurfaceControl.Transaction?, end: IBinder?) {
            done = end
            try {
                var mine: SurfaceControl? = null; var other: SurfaceControl? = null; val held0 = born
                for (c in changes.invoke(what) as List<*>) {
                    val s = leashOf.invoke(c) as? SurfaceControl ?: continue
                    val task = taskOf.invoke(c) as? ActivityManager.RunningTaskInfo
                    val mode = modeOf.invoke(c) as Int
                    // Los dos escritorios van en una tarea con el nombre del de EMUI: cuenta de qué tipo es, no cómo se llama.
                    val home = held0 && task != null && kindOf?.invoke(task) == 2
                    if (home) homeKey = tokenOf?.invoke(task)
                    if (task != null && !home && (held0 || mode == 2 || mode == 4)) {
                        if (held0 && (appKey == null || task.baseActivity?.packageName == pkg)) appKey = tokenOf?.invoke(task)
                        if (task.baseActivity?.packageName == pkg || task.topActivity?.packageName == pkg) mine = s else if (other == null) other = s
                    } else { t?.setAlpha(s, 1f); if (task != null) t?.setLayer(s, 100) }
                }
                val a = mine ?: other
                if (gone || over || t == null || a == null) { t?.apply(); finish(if (a == null) "sin ventana" else "tarde"); say("sinviva $id"); return }
                app = a
                t.setLayer(a, 1000); t.setVisibility(a, true); t.setAlpha(a, 1f)
                t.setFrameRate(a, 120f, Surface_DEFAULT, Surface_ALWAYS)
                pose(t); t.apply()
                if (regret) { finish("arrepentida", true); return }
                say("viva $id a los ${SystemClock.uptimeMillis() - asked} ms")
                if (!held) main.postDelayed({ finish("demasiado") }, AWAY_MS)
                else main.postDelayed({ if (held) finish("olvidada", true) }, HELD_MS)
            } catch (e: Throwable) { try { t?.apply() } catch (_: Throwable) { }; finish("fallo $e"); say("sinviva $id") }
        }

        private fun pose(t: SurfaceControl.Transaction) {
            val a = app ?: return; val k = (wide / w).coerceAtLeast(0.02f) * near
            val x = wide / 2f * (near - 1f); val y = high / 2f * (near - 1f)
            t.setPosition(a, left - x, top - y); t.setScale(a, k, k)
            t.setCrop(a, Rect((x / k).toInt(), (y / k).toInt(), Math.ceil(((x + wide) / k).toDouble()).toInt(), Math.ceil(((y + high) / k).toDouble()).toInt().coerceIn(1, h.toInt())))
            setCorner.invoke(t, a, round / k)
        }

        /** Con [back], la app se queda delante y el escritorio, detrás como estaba. */
        fun finish(how: String, back: Boolean = false) {
            if (gone) return
            pending?.let { pending = null; it(); main.postDelayed({ finish(how, back) }, FRAME_MS); return }
            gone = true; if (away === this) away = null
            var order: Any? = null
            if (back) try { if (appKey != null && homeKey != null) order = changeSet!!.getConstructor().newInstance().also { toFront!!.invoke(it, appKey, true); putBack!!.invoke(it, homeKey) } } catch (_: Throwable) { order = null }
            // Ya no se ve: que no asome entera al soltarla. Si es la que se queda, entera y en su sitio.
            try { app?.let { if (order == null) tx.setAlpha(it, 0f) else { tx.setPosition(it, 0f, 0f); tx.setScale(it, 1f, 1f); tx.setCrop(it, null); setCorner.invoke(tx, it, 0f) }; tx.apply() } } catch (_: Throwable) { }
            val d = done; done = null
            try { if (d != null) finished.invoke(asFinished.invoke(null, d), order, null) } catch (_: Throwable) { order = null }
            if (regret) say("devuelta $id ${if (order != null) "bien" else "mal"}")
            say("vuelta $id $how; $moves pasos, ${SystemClock.uptimeMillis() - asked} ms")
        }
    }

    /** Una apertura: Android le entrega la ventana de la app y espera a que diga que ha acabado. */
    private class Grow(val id: String, val pkg: String, val from: RectF, val w: Float, val h: Float, val corner: Float, val speed: Float, val since: Long) : Binder(), Choreographer.VsyncCallback {
        private var leash: SurfaceControl? = null
        private var done: IBinder? = null
        private val tx = SurfaceControl.Transaction()
        private var cameAt = 0L
        /** Lo último que dijo Hwalux: por qué segundo iba y a qué hora se vería. */
        private var beatT = 0f
        private var beatAt = 0L
        private var off = 0f
        /** Ya tapa del todo lo de debajo; desde cuándo va sola, y por qué segundo iba. */
        private var full = false
        private var freeAt = 0L
        private var freeT = 0f
        fun beat(t: Float, at: Long) {
            if (beatAt != 0L && leash != null && freeAt == 0L) off = maxOf(off, Math.abs(t - (beatT + (at - beatAt) / 1e9f / speed)))
            beatT = t; beatAt = at
        }
        var came = false
            private set
        private var last = 0L
        private val gaps = ArrayList<Float>(64)

        override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
            when (code) {
                startCode -> {
                    data.enforceInterface(REMOTE)
                    data.readStrongBinder()
                    val what = data.readTypedObject(info); val t = data.readTypedObject(SurfaceControl.Transaction.CREATOR)
                    val end = data.readStrongBinder()
                    main.post { begin(what, t, end) }
                }
                // Llega otra transición encima (el gesto de volver, por ejemplo): se acaba ya, sin hacerla esperar.
                mergeCode -> main.post { if (leash != null) end("con prisa") }
                in FIRST_CALL_TRANSACTION..LAST_CALL_TRANSACTION -> Unit
                else -> return super.onTransact(code, data, reply, flags)
            }
            return true
        }

        /** Hace falta en su sitio ya. Si aún no ha llegado, lo estará cuando llegue. */
        private var quick = false
        fun hurry() { if (leash != null) { if (rushAt < 0L) { rushAt = last; rushP = lastP } } else { quick = true; say("quieta $id") } }
        /** Le han metido prisa: desde cuándo, y por dónde iba. Puesta de golpe en su sitio daba un salto de hasta 200 px. */
        private var rushAt = -1L
        private var rushP = 0f
        private var lastP = 0f

        private fun begin(what: Any?, t: SurfaceControl.Transaction?, end: IBinder?) {
            done = end; came = true
            try {
                var mine: SurfaceControl? = null; var other: SurfaceControl? = null
                for (c in changes.invoke(what) as List<*>) {
                    val s = leashOf.invoke(c) as? SurfaceControl ?: continue
                    val task = taskOf.invoke(c) as? ActivityManager.RunningTaskInfo
                    val mode = modeOf.invoke(c) as Int
                    if (task != null && (mode == 1 || mode == 3)) {
                        if (task.baseActivity?.packageName == pkg || task.topActivity?.packageName == pkg) mine = s else if (other == null) other = s
                    } else t?.setAlpha(s, 1f)
                }
                val s = mine ?: other
                if (s == null || t == null) { t?.apply(); end("sin ventana"); return }
                leash = s
                t.setLayer(s, 1000); t.setVisibility(s, true)
                t.setFrameRate(s, 120f, Surface_DEFAULT, Surface_ALWAYS)
                cameAt = SystemClock.uptimeMillis()
                // El tope no puede depender de que se dibuje: si dejan de llegar cuadros, Android se quedaría esperando esta ventana.
                main.postDelayed({ if (leash === s) end("sin cuadros") }, MAX_MS + SPARE_MS)
                if (quick) { t.setAlpha(s, 1f); t.apply(); end("a tiempo"); return }
                pose(t, s, 0f, 0f)
                t.apply()
                Choreographer.getInstance().postVsyncCallback(this)
            } catch (e: Throwable) { try { t?.apply() } catch (_: Throwable) { }; end("fallo $e") }
        }

        /** El segundo de la apertura que se verá a la hora [at], en nanosegundos. */
        private fun seconds(at: Long) = if (beatAt != 0L) beatT + (at - beatAt) / 1e9f / speed else (at / 1_000_000L - since) / 1000f / speed
        /** La misma curva que [HomeView] dibuja debajo: hasta que la ventana llega, y mientras aparece, coinciden. */
        private fun progress(sec: Float) = (Motion.spring(sec.coerceAtLeast(0f), 0.38f, 1.06f) / Motion.spring(SOFT_S, 0.38f, 1.06f)).coerceIn(0f, 1f)

        override fun onVsync(data: Choreographer.FrameData) {
            val s = leash ?: return
            val ns = data.frameTimeNanos; val at = ns / 1_000_000L; val line = data.preferredFrameTimeline; val seen = line.expectedPresentationTimeNanos
            if (last != 0L) gaps.add((ns - last) / 1e6f)
            last = ns
            try {
                // Mientras aparece va con lo que se dibuja debajo. Ya opaca, sigue ella sola: si Hwalux pierde un cuadro, a ella no se le nota.
                if (freeAt == 0L && full) { freeT = seconds(seen); freeAt = ns }
                val sec = if (freeAt != 0L) freeT + (ns - freeAt) / 1e9f / speed else seconds(seen)
                var p = progress(sec); val shown = ((at - cameAt) / FADE_MS).coerceIn(0f, 1f)
                if (rushAt >= 0L) {
                    val x = ((ns - rushAt) / 1e6f / RUSH_MS).coerceIn(0f, 1f)
                    if (x >= 1f) { end("a tiempo"); return }
                    p = maxOf(p, mix(rushP, 1f, x * (2f - x)))
                }
                lastP = p
                if (sec >= SOFT_S && shown >= 1f || at - cameAt > MAX_MS) { end("bien"); return }
                pose(tx, s, p, shown)
                // Que salga en ese cuadro, y no en cuanto pueda.
                if (Build.VERSION.SDK_INT >= 35) tx.setFrameTimeline(line.vsyncId)
                tx.apply()
                Choreographer.getInstance().postVsyncCallback(this)
            } catch (e: Throwable) { end("fallo $e") }
        }

        private fun mix(a: Float, b: Float, k: Float) = a + (b - a) * k
        private fun pose(t: SurfaceControl.Transaction, s: SurfaceControl, p: Float, shown: Float) {
            val back = 1f - p; val icon = from.width().coerceAtLeast(1f)
            val rw = mix(w, icon, back); val rh = rw * mix(h / w, from.height().coerceAtLeast(1f) / icon, back)
            val cx = mix(w / 2f, from.centerX(), back); val cy = mix(h / 2f, from.centerY(), back)
            val k = rw / w
            t.setPosition(s, cx - rw / 2f, cy - rh / 2f); t.setScale(s, k, k)
            t.setCrop(s, Rect(0, 0, Math.ceil(w.toDouble()).toInt(), Math.ceil((rh / k).toDouble()).toInt().coerceAtMost(h.toInt())))
            setCorner.invoke(t, s, w * mix(corner, 0.24f, back))
            // Aparece sobre el icono que crece debajo, cuando la ventana ya es bastante mayor que él.
            val x = ((k - 0.22f) / 0.2f).coerceIn(0f, 1f)
            val a = minOf(x * x * (3f - 2f * x), shown * shown * (3f - 2f * shown))
            t.setAlpha(s, a); full = a >= 1f
        }

        private fun end(how: String) {
            val s = leash; leash = null
            Choreographer.getInstance().removeVsyncCallback(this)
            try {
                if (s != null) {
                    tx.setPosition(s, 0f, 0f); tx.setScale(s, 1f, 1f); tx.setCrop(s, null); setCorner.invoke(tx, s, 0f); tx.setAlpha(s, 1f); tx.apply()
                }
            } catch (_: Throwable) { }
            // Siempre: si no se dice, Android se queda esperando.
            val d = done; done = null
            try { if (d != null) finished.invoke(asFinished.invoke(null, d), null, null) } catch (_: Throwable) { }
            gaps.sort()
            say("fin $id $how; a 90 Hz o menos ${gaps.count { it > 9.7f }}; desfase ${"%.1f".format(off * 1000f)} ms; llegó a los ${if (cameAt == 0L) -1 else cameAt - since} ms; ${gaps.size + 1} cuadros" +
                (if (gaps.isEmpty()) "" else ", mediana ${"%.1f".format(gaps[gaps.size / 2])} ms, peor ${"%.1f".format(gaps.last())}, largos ${gaps.count { it > 12.5f }}"))
        }
    }

    private const val SOFT_S = 0.42f
    private const val FADE_MS = 90f
    /** Lo que tarda en llegar a su sitio con prisa. */
    private const val RUSH_MS = 58f
    private const val MAX_MS = 1500L
    /** Lo que se deja pasar de más antes de soltar la ventana sin esperar a los cuadros. */
    private const val SPARE_MS = 400L
    private const val LAND_S = 0.36f
    /** El modo de ventana flotante de EMUI, con su barra de botones. */
    private const val EMUI_FREEFORM = 102
    private const val CARDS_MS = 170f
    /** Lo más que puede tardar una app en volver a su icono. */
    private const val AWAY_MS = 1_800L
    /** Con el dedo puesto se puede tardar; si nadie dice nada, la app vuelve. */
    private const val HELD_MS = 8_000L
    /** Lo que aún tarda en verse el último marco: soltarla antes dejaba un hueco. */
    private const val LAST_MS = 26L
    /** Lo que tarda en verse la foto que pone el escritorio: unos cuadros. */
    private const val YIELD_MS = 48L
    private const val FRAME_MS = 16L
    /** Medio cuadro a 120 Hz. */
    private const val HALF_NS = 4_000_000L
    /** Con el dedo quieto, el teléfono entero espera a que esto acabe: no para siempre. */
    private const val HOLD_MS = 15_000L
    private const val Surface_DEFAULT = 0
    private const val Surface_ALWAYS = 1
}
