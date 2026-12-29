package com.hwalux.launcher

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.provider.Settings
import android.util.Log

/**
 * Apps en las que Hwalux apaga su servicio de accesibilidad, elegidas por la persona. Algunas apps de bancos no se abren si hay uno
 * encendido. No se les oculta nada: el servicio se apaga de verdad en los ajustes de Android antes de abrirlas y se enciende al volver al
 * escritorio. Encenderlo solo pide el mismo permiso que ocultar iconos de la barra ([StatusIcons]). Sin él, el servicio se apaga a sí mismo,
 * que no necesita nada, y lo enciende la persona con el atajo de Android: los dos botones de volumen a la vez ([guide]).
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
    fun ready(ctx: Context) = Edition.huawei && Edition.hasGesture(ctx)
    /** Hwalux puede volver a encenderlo sin ayuda. */
    fun auto(ctx: Context) = StatusIcons.canWrite(ctx)
    /** Ya se recordó cómo encenderlo en esta pausa: una vez basta. */
    private const val TOLD = "pause_told"
    /** El atajo de los botones de volumen ya enciende y apaga Hwalux. Si el teléfono no deja mirarlo, se cuenta como que no. */
    fun shortcut(ctx: Context): Boolean = try {
        val me = ComponentName(ctx, RecentsGesture::class.java)
        // EMUI tiene además un interruptor para el atajo entero.
        Settings.Secure.getString(ctx.contentResolver, "accessibility_shortcut_enabled") != "0" &&
            (Settings.Secure.getString(ctx.contentResolver, "accessibility_shortcut_target_service") ?: "").split(':').any { ComponentName.unflattenFromString(it) == me }
    } catch (_: Throwable) { false }
    /** Cómo elegir el atajo. Android no deja abrir esa pantalla desde una app: se llega hasta Accesibilidad. */
    fun guide(act: android.app.Activity, dark: Boolean) = GlassConfirm.show(act, dark, L("Vuelve a encenderlo con los botones de volumen", "Turn it back on with the volume buttons"),
        L("No necesitas computadora ni Shizuku.\n\nPrepáralo una sola vez:\n1. En Accesibilidad, entra en «Acceso directo a Accesibilidad» y enciéndelo.\n2. En «Seleccionar funciones», elige «Hwalux: gestos».\n\nCada vez que uses el banco:\n1. Ábrelo: Hwalux se apaga solo.\n2. Al salir, mantén los dos botones de volumen 3 segundos y Hwalux vuelve.\n\nLa primera vez, el teléfono te pedirá confirmarlo.",
          "You don’t need a computer or Shizuku.\n\nSet it up once:\n1. In Accessibility, open the Accessibility shortcut and turn it on.\n2. Where it lets you select features, choose “Hwalux: gestures”.\n\nEvery time you use the bank:\n1. Open it: Hwalux turns off by itself.\n2. When you leave, hold both volume buttons for 3 seconds and Hwalux comes back.\n\nThe first time, the phone will ask you to confirm."),
        L("Ir a Accesibilidad", "Go to Accessibility"), false) { try { RecentsGesture.openSettings(act) } catch (_: Throwable) { } }
    /** De vuelta en el escritorio, sin el permiso: se recuerda el atajo o, si falta, se ofrece ir a encenderlo. */
    fun remind(act: android.app.Activity, dark: Boolean) {
        if (RecentsGesture.isOn(act)) { woke(act); return }
        if (sp(act).getBoolean(TOLD, false)) return
        sp(act).edit().putBoolean(TOLD, true).apply()
        if (shortcut(act)) Notice.show(act, L("Hwalux está en pausa. Mantén los dos botones de volumen para encenderlo", "Hwalux is paused. Hold both volume buttons to turn it on"), true)
        else GlassConfirm.show(act, dark, L("Hwalux está en pausa", "Hwalux is paused"),
            L("Se apagó para que abriera tu app. Enciéndelo en Accesibilidad → Servicios instalados.\n\nPara no entrar la próxima vez, elige «Hwalux: gestos» en «Acceso directo a Accesibilidad»: bastará con mantener los dos botones de volumen.",
              "It turned off so your app would open. Turn it on in Accessibility → Installed services.\n\nTo skip this next time, choose “Hwalux: gestures” in the Accessibility shortcut: you’ll only need to hold both volume buttons."),
            L("Ir a Accesibilidad", "Go to Accessibility"), false) { try { RecentsGesture.openSettings(act) } catch (_: Throwable) { } }
    }
    /** El servicio volvió, lo encendiera quien lo encendiera. */
    fun woke(ctx: Context) { if (resting(ctx) && !auto(ctx)) { sp(ctx).edit().remove(RESTING).remove(WHO).remove(TOLD).apply(); Log.i(TAG, "servicio encendido con la pausa sin permiso") } }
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
        if (!auto(ctx)) {
            // Se anota antes: al apagarse, el servicio avisa de que ya no se le espera.
            sp(ctx).edit().putBoolean(RESTING, true).remove(TOLD).commit()
            val off = RecentsGesture.restNow()
            if (!off) sp(ctx).edit().remove(RESTING).apply() else Log.i(TAG, "servicio en pausa, sin permiso para volver solo")
            return off
        }
        sp(ctx).edit().putBoolean(RESTING, true).putStringSet(WHO, mine.toSet()).commit()
        val ok = try { Settings.Secure.putString(ctx.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, (on - mine.toSet()).joinToString(":")) } catch (_: SecurityException) { false }
        if (!ok) { sp(ctx).edit().remove(RESTING).remove(WHO).apply(); return false }
        Log.i(TAG, "servicio en pausa (${mine.size})")
        return true
    }

    /** De vuelta en el escritorio: se añaden los que se apagaron, sin tocar los de otras apps. */
    fun wake(ctx: Context) {
        if (!resting(ctx) || !auto(ctx)) return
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
