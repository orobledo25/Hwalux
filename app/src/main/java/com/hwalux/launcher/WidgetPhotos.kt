package com.hwalux.launcher

import android.Manifest
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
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
}
