package com.hwalux.launcher

import android.content.Context
import android.content.Intent
import android.net.Uri

/** Dónde se puede aportar. Hwalux no cobra nada: solo abre la página, y el pago ocurre allí. */
internal object Donate {
    const val KOFI = "https://ko-fi.com/rosso25"
    const val GITHUB = "https://github.com/sponsors/orobledo25"

    /** La copia de tienda no lo lleva, que las tiendas ponen sus reglas a los donativos. */
    fun offered(ctx: Context) = ctx.packageName != "com.hwalux.home"

    /** Se pide una sola vez, tras una semana de uso; nunca a quien ya abrió una de las páginas. */
    fun due(ctx: Context): Boolean {
        val p = prefs(ctx)
        if (!offered(ctx) || p.getBoolean(DONE, false)) return false
        val first = p.getLong(FIRST, 0L); val now = System.currentTimeMillis()
        if (first == 0L || first > now) { p.edit().putLong(FIRST, now).apply(); return false }
        // La copia de pruebas no espera una semana.
        return now - first > if (ctx.packageName.endsWith(".test")) 60_000L else 7 * 86_400_000L
    }
    fun done(ctx: Context) = prefs(ctx).edit().putBoolean(DONE, true).apply()
    fun open(ctx: Context, page: String): Boolean {
        done(ctx)
        return try { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(page))); true } catch (_: Throwable) { false }
    }
    private fun prefs(ctx: Context) = ctx.getSharedPreferences("hwalux_donate", Context.MODE_PRIVATE)
    private const val FIRST = "first"
    private const val DONE = "done"
}
