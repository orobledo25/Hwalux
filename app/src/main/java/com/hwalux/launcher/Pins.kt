package com.hwalux.launcher

import android.app.Activity
import android.content.ComponentName
import android.content.Context
import android.content.pm.LauncherApps
import android.content.pm.ShortcutInfo
import android.graphics.drawable.Drawable
import android.os.Bundle
import android.os.Process

/**
 * Accesos directos fijados en el escritorio. Así ponen sus apps las que clonan o envuelven otras (GBox, por ejemplo): no son
 * apps instaladas, sino un acceso directo de la app que las aloja. Solo los ve el launcher predeterminado.
 */
object Pins {
    private const val FILE = "hwalux_pins"
    private const val ASKED = "asked"
    /** Así se distinguen de una actividad en la clave del escritorio: paquete/#id. */
    private const val MARK = "#"

    private fun la(c: Context) = c.getSystemService(LauncherApps::class.java)

    fun load(c: Context): List<ShortcutInfo> = try {
        val la = la(c)
        if (!la.hasShortcutHostPermission()) emptyList()
        else la.getShortcuts(LauncherApps.ShortcutQuery().setQueryFlags(LauncherApps.ShortcutQuery.FLAG_MATCH_PINNED), Process.myUserHandle())
            ?.filter { it.isEnabled && it.`package` != c.packageName } ?: emptyList()
    } catch (_: Throwable) { emptyList() }

    fun component(si: ShortcutInfo) = ComponentName(si.`package`, MARK + si.id)
    fun isPin(cn: ComponentName) = cn.className.startsWith(MARK)

    fun icon(c: Context, si: ShortcutInfo): Drawable =
        (try { la(c).getShortcutIconDrawable(si, c.resources.displayMetrics.densityDpi) } catch (_: Throwable) { null })
            ?: try { c.packageManager.getApplicationIcon(si.`package`) } catch (_: Throwable) { c.packageManager.defaultActivityIcon }

    fun start(c: Context, app: AppInfo, bounds: android.graphics.Rect?, opts: Bundle?): Boolean {
        val id = app.shortcut ?: return false
        return try { la(c).startShortcut(app.component.packageName, id, bounds, opts, Process.myUserHandle()); true } catch (_: Throwable) { false }
    }

    /** Deja de estar fijado: desaparece del escritorio y del cajón. La app que lo creó no se toca. */
    fun unpin(c: Context, app: AppInfo) {
        val id = app.shortcut ?: return
        val pkg = app.component.packageName
        try {
            val la = la(c)
            val q = LauncherApps.ShortcutQuery().setPackage(pkg).setQueryFlags(LauncherApps.ShortcutQuery.FLAG_MATCH_PINNED)
            val keep = la.getShortcuts(q, Process.myUserHandle())?.map { it.id }?.filter { it != id } ?: emptyList()
            la.pinShortcuts(pkg, keep, Process.myUserHandle())
        } catch (_: Throwable) { }
    }

    /** Recién fijados, a la espera de su sitio en el escritorio. */
    fun asked(c: Context): Set<String> = c.getSharedPreferences(FILE, Context.MODE_PRIVATE).getStringSet(ASKED, null)?.toHashSet() ?: emptySet()
    private fun ask(c: Context, key: String) {
        val sp = c.getSharedPreferences(FILE, Context.MODE_PRIVATE)
        sp.edit().putStringSet(ASKED, (sp.getStringSet(ASKED, null) ?: emptySet()) + key).apply()
    }
    fun placed(c: Context, keys: Set<String>) {
        val sp = c.getSharedPreferences(FILE, Context.MODE_PRIVATE)
        sp.edit().putStringSet(ASKED, (sp.getStringSet(ASKED, null) ?: emptySet()) - keys).apply()
    }

    /** Lo abre el sistema cuando una app pide poner un acceso directo en el escritorio. Se acepta sin más: ya lo pidió la persona. */
    class Confirm : Activity() {
        override fun onCreate(savedInstanceState: Bundle?) {
            super.onCreate(savedInstanceState)
            val req = try { la(this).getPinItemRequest(intent) } catch (_: Throwable) { null }
            val si = req?.shortcutInfo
            if (req != null && req.isValid && req.requestType == LauncherApps.PinItemRequest.REQUEST_TYPE_SHORTCUT && si != null) {
                ask(this, component(si).flattenToString())
                val ok = try { req.accept() } catch (_: Throwable) { false }
                if (ok) android.widget.Toast.makeText(applicationContext, L("Añadido al escritorio: ${si.shortLabel ?: ""}", "Added to the home screen: ${si.shortLabel ?: ""}"), android.widget.Toast.LENGTH_SHORT).show()
            }
            finish()
        }
    }
}
