package com.hwalux.launcher

import android.content.Context
import android.content.pm.LauncherActivityInfo
import android.content.pm.LauncherApps
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.os.Bundle
import android.os.Process
import android.os.UserHandle

/**
 * Apps gemelas (dos WhatsApp en el mismo teléfono) y las del perfil de trabajo. Android las guarda en un perfil aparte de la misma persona:
 * preguntando solo por las apps de siempre no aparecen, y abrirlas pide decir de qué perfil son. El Espacio Privado de Huawei es otro
 * usuario, no un perfil: no se ve desde aquí, ni debe verse.
 */
internal object Twins {
    private fun la(c: Context) = c.getSystemService(LauncherApps::class.java)

    fun load(c: Context): List<LauncherActivityInfo> = try {
        val me = Process.myUserHandle()
        la(c).profiles.filter { it != me }.flatMap { u -> try { la(c).getActivityList(null, u) } catch (_: Throwable) { emptyList() } }
            .filter { it.componentName.packageName != c.packageName }
            .groupBy { it.user to it.componentName.packageName }.values.flatMap { all ->
                if (all.size == 1) return@flatMap all
                val own = try { la(c).getActivityList(all[0].componentName.packageName, me).map { it.componentName.className }.toSet() } catch (_: Throwable) { emptySet() }
                TwinChoice.keep(all, own, { it.componentName.className }, { it.activityInfo.enabled })
            }
    } catch (_: Throwable) { emptyList() }

    /** El perfil de una clave guardada sigue en el teléfono: si su app no sale, puede que aún esté arrancando. */
    fun alive(c: Context, key: String): Boolean {
        val id = key.substringAfterLast('@', "").toIntOrNull() ?: return false
        return try { la(c).profiles.any { it.hashCode() == id } } catch (_: Throwable) { false }
    }

    fun start(c: Context, app: AppInfo, bounds: Rect?, opts: Bundle?) {
        try { la(c).startMainActivity(app.component, app.user, bounds, opts) } catch (t: Throwable) {
            // La gemela puede tener encendida otra de sus entradas: se prueban antes de darla por perdida.
            for (li in la(c).getActivityList(app.component.packageName, app.user)) if (li.componentName != app.component)
                try { la(c).startMainActivity(li.componentName, app.user, bounds, opts); return } catch (_: Throwable) { }
            throw t
        }
    }
    fun info(c: Context, app: AppInfo) { try { la(c).startAppDetailsActivity(app.component, app.user, null, null) } catch (_: Throwable) { } }

    /** De quién cuenta un aviso: los de la gemela van a su icono y no al de la original. */
    fun who(pkg: String, u: UserHandle?): String = if (u == null || u == Process.myUserHandle() || u.hashCode() < 0) pkg else "$pkg@${u.hashCode()}"

    /** Dos aros enlazados en la esquina de abajo, para distinguirla de la original. */
    fun mark(icon: Bitmap): Bitmap {
        val b = icon.copy(Bitmap.Config.ARGB_8888, true) ?: return icon
        val s = b.width.toFloat(); val r = s * 0.15f; val x = s * 0.82f; val y = s * 0.82f
        val c = Canvas(b); val p = Paint(Paint.ANTI_ALIAS_FLAG)
        p.color = 0xFFFFFFFF.toInt(); c.drawCircle(x, y, r, p)
        p.color = 0xFF4A6BFF.toInt(); c.drawCircle(x, y, r * 0.88f, p)
        p.color = 0xFFFFFFFF.toInt(); p.style = Paint.Style.STROKE; p.strokeWidth = r * 0.17f
        c.drawCircle(x - r * 0.21f, y, r * 0.36f, p); c.drawCircle(x + r * 0.21f, y, r * 0.36f, p)
        return b
    }
}
