package com.hwalux.launcher

import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import java.util.concurrent.ConcurrentHashMap

/**
 * Color con el que arranca cada app: su splash, o su windowBackground, o su colorBackground.
 * Averiguarlo abre los recursos de la app, así que se hace en segundo plano y se guarda;
 * al tocar un icono solo se consulta.
 */
object LaunchColors {
    private const val FILE = "hwalux_colors"
    /** 0 = la app no declara un color útil. */
    private val mem = ConcurrentHashMap<String, Int>()

    private fun key(app: AppInfo, night: Boolean) = app.key + (if (night) "#n" else "#d")

    /** Color ya conocido, o null si no hay (nunca bloquea). */
    fun known(app: AppInfo, night: Boolean): Int? = mem[key(app, night)]?.let { c -> if (c == 0) null else c }

    /** Calcula los que falten. Llamar en segundo plano. */
    fun prepare(ctx: Context, apps: List<AppInfo>, night: Boolean) {
        val sp = ctx.getSharedPreferences(FILE, Context.MODE_PRIVATE)
        val ed = sp.edit()
        var dirty = false
        for (a in apps) {
            val k = key(a, night)
            val saved = sp.getLong(k, 0L)
            // Parte alta: versión instalada de la app. Parte baja: color.
            if (saved != 0L && (saved shr 32).toInt() == a.stamp) { mem[k] = saved.toInt(); continue }
            val c = read(ctx, a)
            mem[k] = c
            ed.putLong(k, (a.stamp.toLong() shl 32) or (c.toLong() and 0xFFFFFFFFL)); dirty = true
        }
        if (dirty) ed.apply()
    }

    private fun read(context: Context, app: AppInfo): Int {
        var result = 0
        try {
            val ai = context.packageManager.getActivityInfo(app.component, PackageManager.ComponentInfoFlags.of(0))
            val theme = ai.themeResource
            if (theme != 0) {
                val ctx = context.createPackageContext(app.component.packageName, 0)
                ctx.setTheme(theme)
                val attrs = intArrayOf(android.R.attr.windowSplashScreenBackground, android.R.attr.windowBackground, android.R.attr.colorBackground)
                val a = ctx.obtainStyledAttributes(attrs)
                try {
                    val splash = a.getColor(0, 0)
                    if (Color.alpha(splash) > 200) result = splash
                    if (result == 0) {
                        val dr = try { a.getDrawable(1) } catch (_: Throwable) { null }
                        if (dr is ColorDrawable && Color.alpha(dr.color) > 200) result = dr.color
                    }
                    if (result == 0) {
                        val bg = a.getColor(2, 0)
                        if (Color.alpha(bg) > 200) result = bg
                    }
                } finally { a.recycle() }
            }
        } catch (_: Throwable) { }
        return result
    }
}
