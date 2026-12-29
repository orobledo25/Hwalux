package com.hwalux.launcher

import android.app.Activity
import android.app.Application
import android.content.Context
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import android.view.FrameMetrics
import android.view.Window
import java.util.WeakHashMap

/**
 * Cuánto le cuesta Hwalux a este teléfono. Se enciende a mano desde los ajustes, cuenta los cuadros que llegaron tarde a la pantalla
 * y se para sola. Apagada no hay nada escuchando, y encendida no pide cuadros: solo mira los que ya se dibujan.
 * El informe se queda en el teléfono. Sale únicamente si la persona lo copia o lo comparte, y lo ve entero antes.
 */
internal object Fluency : Application.ActivityLifecycleCallbacks {
    private const val FILE = "hwalux_fluency"
    private const val MAX_MS = 180_000L
    /** Desde aquí un cuadro ya no es solo tarde: se ve el tropiezo (unos tres cuadros seguidos a 60 Hz). */
    private const val HITCH_NS = 50_000_000L
    /** Con menos cuadros, el porcentaje no dice nada. */
    private const val ENOUGH = 120

    private class Tally { var frames = 0; var late = 0; var hitches = 0; var worst = 0L }
    /** Cuántos refrescos de pantalla lleva de retraso cada ventana, y cuándo tocaba su último cuadro. */
    private class Lag { var turns = 0; var at = 0L }
    private val places get() = listOf(L("Escritorio", "Home screen"), L("Cajón de apps", "App drawer"), L("Carpetas", "Folders"), L("Panel lateral", "Side panel"), L("Bloqueo", "Lock screen"))

    private val lock = Any()
    private var tallies = Array(5) { Tally() }
    /** Qué pesó más en cada cuadro lento: preparar el dibujo, pasarlo a la gráfica, la gráfica, o esperar turno. */
    private val blame = IntArray(4)
    private var missed = 0
    private var since = 0L
    private var thread: HandlerThread? = null
    private val watched = WeakHashMap<Activity, Window.OnFrameMetricsAvailableListener>()
    private val main = Handler(Looper.getMainLooper())
    private var limit: Runnable? = null
    private var fresh = false

    @Volatile var on = false; private set

    fun start(act: Activity) {
        if (on) return
        synchronized(lock) { tallies = Array(5) { Tally() }; blame.fill(0); missed = 0 }
        since = SystemClock.elapsedRealtime(); fresh = false; on = true
        thread = HandlerThread("fluidez").also { it.start() }
        val app = act.application
        app.registerActivityLifecycleCallbacks(this)
        limit = Runnable { stop(app) }.also { main.postDelayed(it, MAX_MS) }
    }

    fun stop(ctx: Context) {
        if (!on) return
        on = false
        limit?.let { main.removeCallbacks(it) }; limit = null
        (ctx.applicationContext as Application).unregisterActivityLifecycleCallbacks(this)
        for ((a, l) in watched) try { a.window.removeOnFrameMetricsAvailableListener(l) } catch (_: Throwable) { }
        watched.clear()
        thread?.quitSafely(); thread = null
        fresh = true
        val rows = rows(ctx)
        ctx.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit()
            .putString("rows", rows.joinToString("\n") { "${it.first}\t${it.second}" }).putString("report", report(ctx, rows)).apply()
    }

    /** De vuelta en los ajustes: se termina la medida en marcha, y dice si hay un resultado que aún no se ha enseñado. */
    fun back(ctx: Context): Boolean {
        if (on && synchronized(lock) { tallies.any { it.frames > 0 } }) stop(ctx)
        return fresh.also { fresh = false }
    }

    fun last(ctx: Context): List<Pair<String, String>> = (ctx.getSharedPreferences(FILE, Context.MODE_PRIVATE).getString("rows", null) ?: "")
        .split('\n').filter { '\t' in it }.map { it.substringBefore('\t') to it.substringAfter('\t') }
    fun lastReport(ctx: Context): String? = ctx.getSharedPreferences(FILE, Context.MODE_PRIVATE).getString("report", null)

    // ---------------- Cuadros ----------------

    private fun watch(a: Activity) {
        if (!on || a in watched || a !is HomeActivity && a !is LockActivity) return
        val t = thread ?: return
        val lag = Lag()
        val l = Window.OnFrameMetricsAvailableListener { _, m, dropped ->
            // El primero de una ventana incluye crearla: no es fluidez.
            if (m.getMetric(FrameMetrics.FIRST_DRAW_FRAME) != 1L) count(if (a is HomeActivity) a.spot() else 4, m, dropped, lag, try { a.display?.refreshRate } catch (_: Throwable) { null } ?: 60f)
        }
        try { a.window.addOnFrameMetricsAvailableListener(l, Handler(t.looper)); watched[a] = l } catch (_: Throwable) { }
    }

    /**
     * Tarde es que la pantalla tuvo que repetir el cuadro anterior. Comparar cada uno con su plazo contaba de más: cuando la cola va un turno
     * por detrás, todos pasan de su plazo y aun así sale uno nuevo en cada refresco. Con Galería daba 38 % donde el sistema veía 2 %.
     */
    private fun late(m: FrameMetrics, total: Long, lag: Lag, rate: Float): Boolean {
        val turn = (1_000_000_000.0 / rate.coerceIn(30f, 240f)).toLong(); val at = m.getMetric(FrameMetrics.INTENDED_VSYNC_TIMESTAMP)
        val turns = ((total + turn - 1) / turn).toInt()
        // Tras una pausa la cola ya se vació: se empieza de nuevo, con el turno que Android siempre da de margen.
        if (lag.at == 0L || at - lag.at > turn * 5 / 2) lag.turns = 2
        lag.at = at
        if (turns <= lag.turns) return false
        lag.turns = turns
        return true
    }

    private fun count(where: Int, m: FrameMetrics, dropped: Int, lag: Lag, rate: Float) {
        val total = m.getMetric(FrameMetrics.TOTAL_DURATION)
        synchronized(lock) {
            missed += dropped
            val t = tallies[where]; t.frames++
            if (total > t.worst) t.worst = total
            if (!late(m, total, lag, rate)) return
            t.late++
            if (total >= HITCH_NS) t.hitches++
            val parts = longArrayOf(
                m.getMetric(FrameMetrics.INPUT_HANDLING_DURATION) + m.getMetric(FrameMetrics.ANIMATION_DURATION) + m.getMetric(FrameMetrics.LAYOUT_MEASURE_DURATION) + m.getMetric(FrameMetrics.DRAW_DURATION),
                m.getMetric(FrameMetrics.SYNC_DURATION) + m.getMetric(FrameMetrics.COMMAND_ISSUE_DURATION),
                m.getMetric(FrameMetrics.GPU_DURATION),
                m.getMetric(FrameMetrics.UNKNOWN_DELAY_DURATION))
            blame[parts.indices.maxByOrNull { parts[it] } ?: 0]++
        }
    }

    // ---------------- Resultado ----------------

    private fun pct(late: Int, all: Int) = String.format(java.util.Locale.getDefault(), "%.1f %%", late * 100f / all.coerceAtLeast(1))

    private fun rows(ctx: Context): List<Pair<String, String>> = synchronized(lock) {
        val all = tallies.sumOf { it.frames }; val late = tallies.sumOf { it.late }; val hitches = tallies.sumOf { it.hitches }
        val share = late * 100f / all.coerceAtLeast(1)
        val verdict = when {
            all < ENOUGH -> L("Muy pocos cuadros para opinar", "Too few frames to tell")
            // Mandan los tropiezos: un cuadro tarde suelto casi nunca se ve, y más si solo se retrasó la gráfica.
            share < 15f && hitches * 500 <= all -> L("Va fluido", "Running smoothly")
            share < 35f && hitches * 100 <= all -> L("Algún tropiezo", "A few stutters")
            else -> L("Le cuesta", "Struggling")
        }
        val out = ArrayList<Pair<String, String>>()
        out.add(verdict to L("$all cuadros, ${pct(late, all)} tarde. Tropiezos que se notan: $hitches", "$all frames, ${pct(late, all)} late. Noticeable stutters: $hitches"))
        val names = places
        for (i in tallies.indices) tallies[i].let { t ->
            if (t.frames > 0) out.add(names[i] to L("${t.frames} cuadros, ${pct(t.late, t.frames)} tarde. Tropiezos: ${t.hitches}. El peor, ${t.worst / 1_000_000} ms",
                "${t.frames} frames, ${pct(t.late, t.frames)} late. Stutters: ${t.hitches}. Worst, ${t.worst / 1_000_000} ms"))
        }
        // Lo que frena desde fuera de Hwalux: conviene saberlo antes de culpar al launcher.
        val power = ctx.getSystemService(PowerManager::class.java)
        if (power?.isPowerSaveMode == true) out.add(L("Ahorro de energía encendido", "Power saving is on") to L("Baja la fluidez de todo el teléfono. Repite la medida sin él", "It makes the whole phone less smooth. Measure again without it"))
        if ((power?.currentThermalStatus ?: 0) >= PowerManager.THERMAL_STATUS_MODERATE) out.add(L("El teléfono está caliente", "The phone is hot") to L("Va más despacio para enfriarse. Repite la medida cuando se enfríe", "It slows down to cool off. Measure again once it cools"))
        if (scale(ctx) != 1f) out.add(L("Animaciones de Android cambiadas", "Android animations changed") to L("Están en ${scale(ctx)}× en las opciones de desarrollador", "They are at ${scale(ctx)}× in developer options"))
        out
    }

    private fun scale(ctx: Context) = try { Settings.Global.getFloat(ctx.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) } catch (_: Throwable) { 1f }

    /** Solo el modelo, la versión y los números. Nada de apps, avisos, cuentas ni identificadores. */
    private fun report(ctx: Context, rows: List<Pair<String, String>>): String {
        val pi = ctx.packageManager.getPackageInfo(ctx.packageName, 0)
        val dm = ctx.resources.displayMetrics
        val screen = try { ctx.getSystemService(android.hardware.display.DisplayManager::class.java).getDisplay(android.view.Display.DEFAULT_DISPLAY) } catch (_: Throwable) { null }
        val top = screen?.supportedModes?.maxOfOrNull { it.refreshRate }?.let { Math.round(it) }
        val ram = android.app.ActivityManager.MemoryInfo().also { ctx.getSystemService(android.app.ActivityManager::class.java).getMemoryInfo(it) }.totalMem / 1_073_741_824f
        val b = synchronized(lock) { blame.copyOf() }; val lost = synchronized(lock) { missed }
        return buildString {
            appendLine(L("Hwalux ${pi.versionName} (${pi.longVersionCode}): informe de fluidez", "Hwalux ${pi.versionName} (${pi.longVersionCode}): smoothness report"))
            appendLine("${Build.MANUFACTURER} ${Build.MODEL} · Android ${Build.VERSION.RELEASE} · ${Build.DISPLAY.substringBefore('(').trim()}")
            appendLine(L("Pantalla", "Screen") + ": ${dm.widthPixels}×${dm.heightPixels}" + (top?.let { ", ${it} Hz" } ?: "") + L(". Memoria", ". Memory") + ": ${kotlin.math.ceil(ram).toInt()} GB")
            appendLine(L("Duración", "Length") + ": ${(SystemClock.elapsedRealtime() - since) / 1000} s")
            for ((t, s) in rows) appendLine("$t: $s")
            append(L("Lo que más pesó en los cuadros tarde: preparar ${b[0]}, enviar ${b[1]}, gráfica ${b[2]}, espera ${b[3]}", "What weighed most in late frames: preparing ${b[0]}, sending ${b[1]}, graphics ${b[2]}, waiting ${b[3]}"))
            if (lost > 0) append(L(". Sin contar: $lost", ". Not counted: $lost"))
        }
    }

    override fun onActivityResumed(a: Activity) = watch(a)
    override fun onActivityStarted(a: Activity) = watch(a)
    override fun onActivityDestroyed(a: Activity) { watched.remove(a) }
    override fun onActivityCreated(a: Activity, s: Bundle?) { }
    override fun onActivityPaused(a: Activity) { }
    override fun onActivityStopped(a: Activity) { }
    override fun onActivitySaveInstanceState(a: Activity, s: Bundle) { }
}
