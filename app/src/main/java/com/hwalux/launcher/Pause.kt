package com.hwalux.launcher

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.provider.Settings
import android.util.Log

/**
 * Apps en las que Hwalux apaga su servicio de accesibilidad, elegidas por la persona. Algunas apps de bancos no se abren si hay uno
 * encendido. No se les oculta nada: el servicio se apaga de verdad en los ajustes de Android antes de abrirlas y se enciende al volver al
 * escritorio. Encenderlo pide el mismo permiso que ocultar iconos de la barra ([StatusIcons]); sin él no se ofrece, porque habría que ir a
 * Accesibilidad cada vez.
 */
internal object Pause {
    private const val APPS = "pause_apps"
    /** Lo apagó Hwalux y le toca encenderlo. Guardado: vale aunque el escritorio se cierre mientras tanto. */
    private const val RESTING = "pause_resting"
    private const val TAG = "Hwalux"

    private fun sp(ctx: Context) = ctx.getSharedPreferences(HomeSettings.FILE, Context.MODE_PRIVATE)
    fun apps(ctx: Context): Set<String> = sp(ctx).getStringSet(APPS, null) ?: emptySet()
    fun set(ctx: Context, pkg: String, on: Boolean) = sp(ctx).edit().putStringSet(APPS, HashSet(apps(ctx)).apply { if (on) add(pkg) else remove(pkg) }).apply()
    fun ready(ctx: Context) = Edition.huawei && StatusIcons.canWrite(ctx)
    fun wants(ctx: Context, pkg: String) = pkg in apps(ctx) && ready(ctx)
    fun resting(ctx: Context) = sp(ctx).getBoolean(RESTING, false)

    /** Apaga el servicio. False si no estaba encendido: entonces tampoco hay que encenderlo después. */
    fun rest(ctx: Context): Boolean {
        val s = RecentsGesture.live ?: return false
        sp(ctx).edit().putBoolean(RESTING, true).commit()
        s.disableSelf(); Log.i(TAG, "servicio en pausa")
        return true
    }

    /** De vuelta en el escritorio: se añade a los servicios encendidos sin tocar los de otras apps. */
    fun wake(ctx: Context) {
        if (!resting(ctx)) return
        val me = ComponentName(ctx, RecentsGesture::class.java)
        val ok = RecentsGesture.isOn(ctx) || try {
            val r = ctx.contentResolver
            val on = (Settings.Secure.getString(r, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES) ?: "").split(':').filter { it.isNotBlank() }
            if (on.none { ComponentName.unflattenFromString(it) == me }) Settings.Secure.putString(r, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, (on + me.flattenToString()).joinToString(":"))
            Settings.Secure.putInt(r, Settings.Secure.ACCESSIBILITY_ENABLED, 1)
        } catch (_: SecurityException) { false }
        Log.i(TAG, "servicio encendido de nuevo: $ok")
        // Sin el permiso (se retiró entretanto), que lo diga el aviso de siempre.
        sp(ctx).edit().remove(RESTING).putBoolean(RecentsGesture.EXPECTED, true).apply { if (!ok) remove("service_warned") }.apply()
    }

    /** Las que parecen de un banco o de pagos, para no tener que buscarlas. Android no tiene esa categoría: se mira el nombre. */
    private val HINTS = listOf("bank", "banco", "bbva", "santander", "banamex", "citi", "banorte", "hsbc", "scotia", "inbursa", "azteca", "coppel", "nu.production", "paypal", "mercadopago",
        "mercadolibre.wallet", "cashi", "clip", "revolut", "wise", "caixa", "sabadell", "kutxa", "unicaja", "openbank", "bizum", "nequi", "daviplata", "bancolombia", "yape", "plin", "uala", "itau", "bradesco", "sivale", "stori", "klar", "hey", "spin")
    fun looksLikeBank(app: AppInfo): Boolean {
        // «Clip de Petal» es el editor de video de Huawei, no la app de cobros.
        if (app.component.packageName.startsWith("com.huawei.")) return false
        val words = (app.component.packageName + " " + app.label).lowercase()
        // Los cortos solo cuentan como palabra entera: «clip» está en «clipboard» y «hey» en cualquier parte.
        val whole = words.split('.', ' ', '_', '-').toSet()
        return HINTS.any { if (it.length <= 5 && '.' !in it) it in whole || it in SHORT_OK && it in words else it in words }
    }
    private val SHORT_OK = setOf("bank", "banco", "bbva", "cashi")

    /** Las que se pueden elegir: una por paquete, con las de bancos delante. */
    fun choices(ctx: Context): List<Pair<String, String>> {
        val pm = ctx.packageManager
        return pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
            .filter { it.activityInfo.packageName != ctx.packageName }
            .map { it.activityInfo.packageName to it.loadLabel(pm).toString() }.distinctBy { it.first }
            .sortedWith(compareBy(java.text.Collator.getInstance()) { it.second })
    }
    fun looksLikeBank(pkg: String, label: String): Boolean = looksLikeBank(AppInfo(ComponentName(pkg, ""), label, BLANK))
    private val BLANK by lazy { android.graphics.Bitmap.createBitmap(1, 1, android.graphics.Bitmap.Config.ALPHA_8) }
}
