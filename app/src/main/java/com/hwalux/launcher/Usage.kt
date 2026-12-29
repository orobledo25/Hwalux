package com.hwalux.launcher

import android.content.Context

/**
 * Cuántas veces se abre cada app desde el launcher. Pierde la mitad del peso cada 14 días, para
 * que cuente lo que se usa ahora. Se guarda solo en el teléfono.
 */
object Usage {
    private const val FILE = "hwalux_usage"
    private const val HALF_LIFE_MS = 14.0 * 24 * 3600 * 1000

    fun record(ctx: Context, key: String) {
        val sp = ctx.getSharedPreferences(FILE, Context.MODE_PRIVATE)
        val now = System.currentTimeMillis()
        sp.edit().putString(key, "${decayed(sp.getString(key, null), now) + 1f}|$now").apply()
    }

    /** La app cambió de icono y su entrada se llama ahora [key]: lo que se usó con la de antes sigue contando. */
    fun moved(ctx: Context, old: String, key: String) {
        val sp = ctx.getSharedPreferences(FILE, Context.MODE_PRIVATE)
        val was = sp.getString(old, null) ?: return
        sp.edit().putString(key, was).remove(old).apply()
    }

    fun scores(ctx: Context): Map<String, Float> {
        val now = System.currentTimeMillis()
        val out = HashMap<String, Float>()
        for ((k, v) in ctx.getSharedPreferences(FILE, Context.MODE_PRIVATE).all) out[k] = decayed(v as? String, now)
        return out
    }

    private fun decayed(v: String?, now: Long): Float {
        val bar = v?.indexOf('|') ?: -1
        if (v == null || bar <= 0) return 0f
        val score = v.substring(0, bar).toFloatOrNull() ?: return 0f
        val at = v.substring(bar + 1).toLongOrNull() ?: return 0f
        return (score * Math.pow(0.5, (now - at).coerceAtLeast(0L) / HALF_LIFE_MS)).toFloat()
    }
}
