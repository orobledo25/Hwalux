package com.hwalux.launcher

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.PowerManager
import android.provider.Settings
import android.os.SystemClock
import kotlin.math.max
import kotlin.math.min

/**
 * El tiempo de la luz del fondo. Tras un rato sin tocar ni inclinar el teléfono se frena poco a poco hasta pararse, y
 * entonces no hace falta dibujar nada; al volver a moverse arranca igual de suave, desde donde estaba.
 */
class LightClock(private val calmMs: Long = 8000L) {
    var time = 0f
        private set
    private var pace = 1f
    private var last = 0L
    private var busy = SystemClock.uptimeMillis()

    /** Parada del todo. */
    val still: Boolean get() = pace <= 0f
    /** Acaba de pasar algo. */
    val fresh: Boolean get() = SystemClock.uptimeMillis() - busy < 400L
    /** Pasó algo: un toque, una inclinación, un cambio que se ve. */
    fun stir() { busy = SystemClock.uptimeMillis() }
    /** Lo que haya pasado sin dibujar no cuenta. */
    fun skip() { last = 0L }

    /** Un cuadro más. [frozen]: en ahorro de energía no se mueve nunca. */
    fun step(frozen: Boolean): Float {
        val now = SystemClock.uptimeMillis()
        val dt = if (last == 0L) 0f else min((now - last) / 1000f, 0.25f)
        last = now
        pace = if (frozen) 0f else if (now - busy < calmMs) min(1f, pace + max(dt, 0.008f) / 0.8f) else max(0f, pace - dt / 3f)
        time += dt * pace * pace * (3f - 2f * pace)
        return time
    }

    companion object {
        /** Hasta que cambie el minuto, que es lo único que se mueve en reposo. */
        fun toNextMinute() = 60000L - System.currentTimeMillis() % 60000L + 20L
    }
}

/**
 * Apuntarse a los avisos del sistema es esperar su respuesta, y varios widgets lo hacen a la vez justo cuando el escritorio vuelve a verse:
 * hasta 13 ms del hilo que dibuja, con la app aún volando hacia su icono. Aparte y en orden, para que darse de baja nunca se adelante.
 */
object Ears {
    private val worker by lazy { java.util.concurrent.Executors.newSingleThreadExecutor() }
    fun run(what: () -> Unit) = worker.execute { try { what() } catch (_: Throwable) { } }
    fun on(ctx: Context, r: BroadcastReceiver, f: IntentFilter) { val app = ctx.applicationContext; run { app.registerReceiver(r, f, Context.RECEIVER_EXPORTED) } }
    fun off(ctx: Context, r: BroadcastReceiver) { val app = ctx.applicationContext; run { app.unregisterReceiver(r) } }
}

/** El ahorro de energía del teléfono. Se mira al volver a la pantalla y, con ella delante, avisa si cambia. */
object PowerSave {
    var on = false
        private set
    private var receiver: BroadcastReceiver? = null

    fun read(ctx: Context): Boolean {
        val android = try { ctx.getSystemService(PowerManager::class.java).isPowerSaveMode } catch (_: Throwable) { false }
        // EMUI guarda además el suyo; 4 es el modo de ahorro.
        val huawei = try { Settings.System.getInt(ctx.contentResolver, "SmartModeStatus", 1) == 4 } catch (_: Throwable) { false }
        on = android || huawei
        return on
    }

    fun watch(ctx: Context, changed: () -> Unit) {
        unwatch(ctx); read(ctx)
        val r = object : BroadcastReceiver() { override fun onReceive(c: Context, i: Intent) { val was = on; if (read(c) != was) changed() } }
        Ears.on(ctx, r, IntentFilter(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED)); receiver = r
    }
    fun unwatch(ctx: Context) { receiver?.let { receiver = null; Ears.off(ctx, it) } }
}
