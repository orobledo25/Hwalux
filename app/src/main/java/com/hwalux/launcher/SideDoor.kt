package com.hwalux.launcher

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle

/**
 * Apps de Huawei cuya entrada solo pueden abrir las apps de Huawei: piden un permiso que no se da a nadie más. Las que además tienen
 * un enlace público se abren por él; de las demás (Celia comprueba quién la llama) solo se puede decir por qué no.
 */
internal object SideDoor {
    private val links = mapOf("com.huawei.meetime" to "meetime://meetime.com")

    /** Abre [main]; si su app no deja, por su enlace. Lanza el fallo original si no hay manera. */
    fun start(ctx: Context, main: Intent, options: Bundle?) {
        try { ctx.startActivity(main, options) }
        catch (e: SecurityException) {
            val pkg = main.component?.packageName
            val link = links[pkg] ?: throw e
            val other = Intent(Intent.ACTION_VIEW, Uri.parse(link)).addCategory(Intent.CATEGORY_BROWSABLE).setPackage(pkg)
                .addFlags(main.flags and Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED.inv())
            other.sourceBounds = main.sourceBounds
            try { ctx.startActivity(other, options) } catch (_: Throwable) { throw e }
        }
    }

    /** Qué decir cuando no se pudo abrir [label]. */
    fun why(t: Throwable, label: String): String =
        if (t is SecurityException) L("Huawei solo deja abrir $label desde su propio launcher", "Huawei only lets its own launcher open $label")
        else L("No se pudo abrir $label", "Couldn’t open $label")
}
