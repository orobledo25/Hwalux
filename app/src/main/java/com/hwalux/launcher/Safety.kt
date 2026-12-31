package com.hwalux.launcher

import android.content.Context
import android.content.Intent
import android.provider.Settings

/**
 * Red de seguridad del launcher. Si Hwalux Launcher se cierra por error dos
 * veces en 2 minutos, queda en modo seguro: al pulsar Inicio reenvía al
 * launcher de Huawei. El modo seguro se quita al probarlo desde el Lab.
 */
object Safety {
    private const val FILE = "hwalux_safety"
    const val STOCK_LAUNCHER = "com.huawei.android.launcher"

    /** Aviso del sistema: cambió una app predeterminada. */
    const val HOME_CHANGED = "android.intent.action.ACTION_PREFERRED_ACTIVITY_CHANGED"

    /** Hwalux es el launcher predeterminado. */
    fun isHome(context: Context): Boolean = try {
        context.getSystemService(android.app.role.RoleManager::class.java).isRoleHeld(android.app.role.RoleManager.ROLE_HOME)
    } catch (_: Throwable) { true }

    /**
     * Le toca a Hwalux poner lo suyo sobre todo el teléfono (bloqueo, paneles, cápsula…): solo siendo el launcher predeterminado. Quien lo
     * quita espera su teléfono como antes. Si el sistema dice que no lo es, se mira también a dónde lleva Inicio: en algún teléfono el
     * papel podría no estar bien apuntado, y se quedaría sin bloqueo quien sí lo usa.
     */
    fun serves(context: Context): Boolean = isHome(context) || try {
        context.packageManager.resolveActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), android.content.pm.PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo?.packageName == context.packageName
    } catch (_: Throwable) { false }

    fun isSafeMode(context: Context): Boolean =
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE).getBoolean("safe_mode", false)

    fun clearSafeMode(context: Context) {
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit()
            .putBoolean("safe_mode", false).putInt("count", 0).commit()
    }

    fun install(context: Context) {
        val app = context.applicationContext
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        if (previous is Guard) return
        Thread.setDefaultUncaughtExceptionHandler(Guard(app, previous))
    }

    private class Guard(
        private val app: Context,
        private val previous: Thread.UncaughtExceptionHandler?,
    ) : Thread.UncaughtExceptionHandler {
        override fun uncaughtException(t: Thread, e: Throwable) {
            // El código de un widget falló en un hilo suyo: el launcher puede seguir.
            try { if (WidgetGuard.handleUncaught(t, e)) return } catch (_: Throwable) { }
            try {
                val p = app.getSharedPreferences(FILE, Context.MODE_PRIVATE)
                val now = System.currentTimeMillis()
                val last = p.getLong("last", 0L)
                val count = if (now - last < 120_000L) p.getInt("count", 0) + 1 else 1
                p.edit().putLong("last", now).putInt("count", count)
                    .putBoolean("safe_mode", count >= 2)
                    .putString("last_error", e.toString().take(300))
                    .commit()
                openStockLauncher(app)
            } catch (_: Throwable) { }
            previous?.uncaughtException(t, e)
        }
    }

    fun lastError(context: Context): String? =
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE).getString("last_error", null)

    fun openStockLauncher(context: Context) {
        val home = Intent(Intent.ACTION_MAIN)
            .addCategory(Intent.CATEGORY_HOME)
            .setPackage(STOCK_LAUNCHER)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        try {
            context.startActivity(home)
        } catch (_: Throwable) {
            try {
                context.startActivity(Intent(Settings.ACTION_HOME_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            } catch (_: Throwable) { }
        }
    }
}
