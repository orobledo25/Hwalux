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
    /** Los que apagó, para devolver esos y no otros. */
    private const val WHO = "pause_who"
    private const val TAG = "Hwalux"

    private fun sp(ctx: Context) = ctx.getSharedPreferences(HomeSettings.FILE, Context.MODE_PRIVATE)
    fun apps(ctx: Context): Set<String> = sp(ctx).getStringSet(APPS, null) ?: emptySet()
    fun set(ctx: Context, pkg: String, on: Boolean) = sp(ctx).edit().putStringSet(APPS, HashSet(apps(ctx)).apply { if (on) add(pkg) else remove(pkg) }).apply()
    fun ready(ctx: Context) = Edition.huawei && StatusIcons.canWrite(ctx)
    fun wants(ctx: Context, pkg: String) = pkg in apps(ctx) && ready(ctx)
    fun resting(ctx: Context) = sp(ctx).getBoolean(RESTING, false)

    private fun enabled(ctx: Context) = (Settings.Secure.getString(ctx.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES) ?: "").split(':').filter { it.isNotBlank() }
    /** De Hwalux o de una copia de pruebas suya. Los servicios de otras apps no se tocan nunca. */
    private fun ours(s: String) = s.startsWith("com.hwalux.")
    /** Android ya no tiene ninguno de los nuestros en marcha. Es la misma lista que puede mirar la app que se abre. */
    fun quiet(ctx: Context) = ctx.getSystemService(android.view.accessibility.AccessibilityManager::class.java)
        .getEnabledAccessibilityServiceList(android.accessibilityservice.AccessibilityServiceInfo.FEEDBACK_ALL_MASK).none { ours(it.resolveInfo.serviceInfo.packageName + ".") }

    /** Apaga el servicio. False si no había ninguno encendido: entonces tampoco hay que encenderlo después. */
    fun rest(ctx: Context): Boolean {
        val on = enabled(ctx); val mine = on.filter(::ours)
        if (mine.isEmpty()) return false
        sp(ctx).edit().putBoolean(RESTING, true).putStringSet(WHO, mine.toSet()).commit()
        val ok = try { Settings.Secure.putString(ctx.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, (on - mine.toSet()).joinToString(":")) } catch (_: SecurityException) { false }
        if (!ok) { sp(ctx).edit().remove(RESTING).remove(WHO).apply(); return false }
        Log.i(TAG, "servicio en pausa (${mine.size})")
        return true
    }

    /** De vuelta en el escritorio: se añaden los que se apagaron, sin tocar los de otras apps. */
    fun wake(ctx: Context) {
        if (!resting(ctx)) return
        val back = sp(ctx).getStringSet(WHO, null) ?: setOf(ComponentName(ctx, RecentsGesture::class.java).flattenToString())
        val ok = try {
            val r = ctx.contentResolver
            Settings.Secure.putString(r, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, (enabled(ctx) + back).distinct().joinToString(":"))
            Settings.Secure.putInt(r, Settings.Secure.ACCESSIBILITY_ENABLED, 1)
        } catch (_: SecurityException) { false }
        Log.i(TAG, "servicio encendido de nuevo: $ok")
        // Sin el permiso (se retiró entretanto), que lo diga el aviso de siempre.
        sp(ctx).edit().remove(RESTING).remove(WHO).putBoolean(RecentsGesture.EXPECTED, true).apply { if (!ok) remove("service_warned") }.apply()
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
