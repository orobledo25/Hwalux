package com.hwalux.launcher

import android.content.Context

/** Ajustes de Hwalux Launcher (SharedPreferences "hwalux_home_settings"). */
class HomeSettings(
    val cols: Int,
    val rows: Int,
    val iconDp: Int,
    val labels: Boolean,
    /** Nombre de las carpetas aunque los de las apps estén ocultos. */
    val folderLabels: Boolean,
    val clock: Boolean,
    val blurDp: Int,
    val refractDp: Int,
    val tintPct: Int,
    val saver: Boolean,
    val dockGlass: Boolean,
    /** Cómo es el fondo del dock: 0 cristal, 1 repisa, 2 horizonte. */
    val dockStyle: Int,
    val widgetGlass: Boolean,
    val drawer: Boolean,
    /** Hora, fecha y temperatura con letras de cristal. */
    /** Cuánto hay que mantener presionado el escritorio para que salgan las opciones. */
    val holdMs: Long,
) {
    companion object {
        const val FILE = "hwalux_home_settings"
        /** Hacia dónde se desliza para abrir el cajón: 0 arriba, 1 abajo, 2 los dos. Quien tenía «hacia abajo: Buscar» lo abre ahora solo hacia abajo. */
        fun drawerWay(sp: android.content.SharedPreferences) = sp.getInt("drawer_swipe", if (sp.getInt("swipe_down", 0) == 1) 1 else 0)

        fun load(context: Context): HomeSettings {
            val p = context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
            GlassMaterial.space = p.getInt("glass_style", 0) == 1
            return HomeSettings(
                cols = p.getInt("cols", 4).coerceIn(4, 5),
                rows = p.getInt("rows", 6).coerceIn(5, 7),
                iconDp = p.getInt("icon_dp", 54).coerceIn(44, 64),
                labels = p.getBoolean("labels", true),
                folderLabels = p.getBoolean("labels", true) || p.getBoolean("folder_labels", false),
                clock = p.getBoolean("clock", true),
                blurDp = p.getInt("blur_dp", 16).coerceIn(0, 40),
                refractDp = p.getInt("refract_dp", 14).coerceIn(-30, 40),
                tintPct = p.getInt("tint_pct", 14).coerceIn(0, 60),
                saver = p.getBoolean("saver", false),
                dockGlass = p.getBoolean("dock_glass", true),
                dockStyle = p.getInt("dock_style", 0).coerceIn(0, 2),
                widgetGlass = p.getBoolean("widget_glass", true),
                drawer = p.getBoolean("drawer_mode", false),
                holdMs = when (p.getInt("hold", 1)) { 0 -> 400L; 2 -> 1000L; else -> 700L },
            )
        }

        fun putInt(context: Context, key: String, v: Int) =
            context.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit().putInt(key, v).apply()

        fun putBool(context: Context, key: String, v: Boolean) =
            context.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit().putBoolean(key, v).apply()

        /** El escritorio no cambia: con cajón o sin él se queda como estaba. */
        fun reset(context: Context) { val d = load(context).drawer; context.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit().clear().putBoolean("drawer_mode", d).apply() }

        /** Quien llega nuevo empieza con cajón de apps. A quien ya tenía su escritorio no se le mueve nada al actualizar. */
        fun firstRun(context: Context) {
            val p = context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
            if (!p.contains("drawer_mode")) p.edit().putBoolean("drawer_mode", !HomeModel.saved(context)).apply()
        }
    }
}
