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
        try { ctx.applicationContext.registerReceiver(r, IntentFilter(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED), Context.RECEIVER_EXPORTED); receiver = r } catch (_: Throwable) { }
    }
    fun unwatch(ctx: Context) { receiver?.let { receiver = null; try { ctx.applicationContext.unregisterReceiver(it) } catch (_: Throwable) { } } }
}
