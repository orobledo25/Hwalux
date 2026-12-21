package com.hwalux.launcher

import android.content.Context
import android.content.res.Configuration

/** Preferencias compartidas entre el laboratorio y el fondo animado. */
object Prefs {
    private const val FILE = "hwalux"
    private const val KEY_DARK = "dark_mode" // -1 sistema, 0 claro, 1 oscuro

    fun darkMode(context: Context): Int =
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE).getInt(KEY_DARK, -1)

    fun setDarkMode(context: Context, value: Int) {
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit().putInt(KEY_DARK, value).apply()
    }

    fun isDark(context: Context): Boolean = when (darkMode(context)) {
        0 -> false
        1 -> true
        else -> (context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES
    }
}
