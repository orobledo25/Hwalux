package com.hwalux.launcher

import android.app.Activity
import android.content.Context
import android.graphics.Color
import android.view.WindowInsetsController
import android.view.WindowManager

/** Barras de estado y navegación integradas con el fondo de cristal. */
object SystemBars {
    fun style(ctx: Context) = ctx.getSharedPreferences(HomeSettings.FILE, Context.MODE_PRIVATE).getInt("nav_style", 0)

    private val applied = java.util.WeakHashMap<Activity, Int>()

    @Suppress("DEPRECATION")
    fun apply(act: Activity, dark: Boolean, lightIcons: Boolean = dark) {
        val w = act.window ?: return
        val mode = style(act)
        // Solo si cambió: volver a aplicarlo en cada onResume obligaba a recalcular el diseño.
        val key = mode * 4 + (if (dark) 2 else 0) + if (lightIcons) 1 else 0
        if (applied[act] == key) return
        applied[act] = key
        w.setDecorFitsSystemWindows(false)
        w.addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS)
        w.isStatusBarContrastEnforced = false
        w.statusBarColor = Color.TRANSPARENT
        when (mode) {
            0 -> {
                w.clearFlags(WindowManager.LayoutParams.FLAG_TRANSLUCENT_NAVIGATION)
                w.navigationBarColor = Color.TRANSPARENT
                w.navigationBarDividerColor = Color.TRANSPARENT
                w.isNavigationBarContrastEnforced = false
            }
            1 -> {
                // EMUI respeta mejor esta bandera antigua en algunos modos de navegación.
                w.addFlags(WindowManager.LayoutParams.FLAG_TRANSLUCENT_NAVIGATION)
                w.navigationBarColor = Color.TRANSPARENT
                w.isNavigationBarContrastEnforced = false
            }
            else -> {
                w.clearFlags(WindowManager.LayoutParams.FLAG_TRANSLUCENT_NAVIGATION)
                w.navigationBarColor = if (dark) Color.BLACK else Color.WHITE
                w.isNavigationBarContrastEnforced = true
            }
        }
        val c = w.insetsController ?: return
        val mask = WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS or WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
        // APPEARANCE_LIGHT_* = iconos oscuros, para fondos claros.
        val barIcons = if (mode > 1) dark else lightIcons // la barra opaca lleva el color del tema
        var look = 0
        if (!barIcons) look = look or WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
        if (!lightIcons) look = look or WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
        c.setSystemBarsAppearance(look, mask)
    }
}
