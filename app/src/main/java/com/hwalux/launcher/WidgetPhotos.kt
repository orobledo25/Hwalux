package com.hwalux.launcher

import android.Manifest
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.ContentProvider
import android.content.ContentResolver
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ProviderInfo
import android.database.Cursor
import android.net.Uri
import android.os.Build

/**
 * El widget de la Galería de Huawei no recibe las fotos hechas: su código se ejecuta dentro del
 * launcher y las busca él mismo, con los permisos de Hwalux. Sin el de fotos no encuentra ninguna
 * y se queda vacío. Solo se pide a quien pone ese widget; Hwalux no mira las fotos.
 */
internal object WidgetPhotos {
    private const val PROVIDER = "com.android.gallery3d.gadget.PhotoAppWidgetProvider"
    /** Lo que ese widget quería abrir cuando, al no tener permiso, intenta pedírselo al launcher. */
    private const val WANTED = "target_intent"

    /** Desde Android 14 se puede dar solo algunas fotos: sin pedir las dos, esa respuesta caduca al cerrar la app. */
    val ASK: Array<String> = if (Build.VERSION.SDK_INT >= 34) arrayOf(Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED)
        else arrayOf(Manifest.permission.READ_MEDIA_IMAGES)

    fun allowed(ctx: Context) = ASK.any { ctx.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }
    fun isGallery(p: ComponentName?) = p?.className == PROVIDER
    fun missing(ctx: Context, p: ComponentName?) = isGallery(p) && !allowed(ctx)
    fun installed(ctx: Context) = try { AppWidgetManager.getInstance(ctx).installedProviders.any { isGallery(it.provider) } } catch (_: Throwable) { false }

    /**
     * El widget abre una pantalla para pedir el permiso «al launcher», que solo tiene el de Huawei:
     * aquí no lleva a nada, o cierra Hwalux. Devuelve lo que quería abrir después; null si no es eso.
     */
    fun wanted(i: Intent): Intent? = try {
        if (i.component?.packageName?.endsWith(".photos") != true && i.component?.packageName != "com.hwalux.launcher") null
        else i.getParcelableExtra(WANTED, Intent::class.java)
    } catch (_: Throwable) { null }

    // ---------------- Su consulta ----------------

    /** Hay uno puesto: hasta entonces no se mira quién pide el ContentResolver. */
    @Volatile var hosting = false

    /** El método del widget que busca las fotos de un álbum, o la elegida. */
    fun isQuery(cls: String, method: String) = method == "queryPhotoInfo" && cls == "com.android.gallery3d.gadget.WidgetPhotoManager"

    @Volatile private var through: ContentResolver? = null
    /**
     * Busca con condiciones que llevan otra consulta dentro (ráfagas y álbumes ocultos). Android solo se las admite a apps
     * antiguas, como el launcher de Huawei; a Hwalux le rechaza la consulta entera y el widget se queda sin fotos.
     * Este pasa la misma consulta sin esas condiciones. Solo se usa para esa búsqueda.
     */
    fun resolver(ctx: Context, real: ContentResolver): ContentResolver = through ?: synchronized(this) {
        through ?: ContentResolver.wrap(Plain(real).apply { attachInfo(ctx, ProviderInfo()) }).also { through = it }
    }

    private class Plain(private val real: ContentResolver) : ContentProvider() {
        override fun onCreate() = true
        override fun query(uri: Uri, projection: Array<out String>?, selection: String?, args: Array<out String>?, sort: String?): Cursor? {
            val (sel, a) = plain(selection, args) { !SELECT.containsMatchIn(unquoted(it)) }
            return try { real.query(uri, projection, sel, a, sort) } catch (e: IllegalArgumentException) {
                // Alguna otra condición propia de Huawei: queda lo que identifica el álbum y la foto.
                android.util.Log.w("Hwalux", "La búsqueda de Galería, simplificada", e)
                val (s2, a2) = plain(selection, args) { BASIC.matches(it.trim()) }
                real.query(uri, projection, s2, a2, sort)
            }
        }
        override fun getType(uri: Uri): String? = real.getType(uri)
        override fun insert(uri: Uri, values: ContentValues?): Uri? = null
        override fun delete(uri: Uri, selection: String?, args: Array<out String>?) = 0
        override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<out String>?) = 0
    }

    private val SELECT = Regex("\\bselect\\b", RegexOption.IGNORE_CASE)
    private val BASIC = Regex("(bucket_id|_display_name|_id)\\s*=\\s*(\\?|'[^']*'|-?\\d+)", RegexOption.IGNORE_CASE)
    private val QUOTED = Regex("'[^']*'")
    /** Lo que va entre comillas, borrado sin cambiar las posiciones. */
    private fun unquoted(s: String) = QUOTED.replace(s) { "_".repeat(it.value.length) }

    /** Las condiciones unidas por AND que pasan [keep], con los valores que les tocan. */
    internal fun plain(selection: String?, args: Array<out String>?, keep: (String) -> Boolean): Pair<String?, Array<String>?> {
        if (selection == null) return null to args?.let { arrayOf(*it) }
        val bare = unquoted(selection); val parts = ArrayList<IntRange>(); var depth = 0; var from = 0; var i = 0
        while (i < bare.length) {
            when (bare[i]) { '(' -> depth++; ')' -> depth-- }
            if (depth == 0 && bare.startsWith("and", i, true) && (i == 0 || !bare[i - 1].isLetterOrDigit() && bare[i - 1] != '_') && (i + 3 == bare.length || !bare[i + 3].isLetterOrDigit() && bare[i + 3] != '_')) {
                parts.add(from until i); i += 3; from = i
            } else i++
        }
        parts.add(from until bare.length)
        var n = 0; val out = ArrayList<String>(); val vals = ArrayList<String>()
        for (p in parts) {
            val marks = bare.substring(p).count { it == '?' }; val text = selection.substring(p).trim()
            if (text.isNotEmpty() && keep(text)) { out.add(text); for (k in n until n + marks) args?.getOrNull(k)?.let { vals.add(it) } }
            n += marks
        }
        return (if (out.isEmpty()) null else out.joinToString(" AND ")) to (if (args == null) null else vals.toTypedArray())
    }
}
