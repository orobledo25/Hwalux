package com.hwalux.launcher

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.drawable.AdaptiveIconDrawable
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.os.Process
import java.io.File
import java.util.zip.ZipFile

/**
 * Iconos del tema de Huawei aplicado que el sistema no entrega a otros launchers. Para casi todas
 * las apps basta con pedirle el icono a Android, pero Teléfono comparte paquete con Contactos y
 * su icono propio va en el tema con el nombre de la actividad.
 */
object ThemeIcons {
    fun file() = File("/data/themes/${Process.myUid() / 100_000}/icons")

    /** El primero de [names] que traiga el tema (dos capas o una imagen suelta); null si ninguno. */
    fun load(ctx: Context, names: List<String>, from: File = file()): Drawable? = try {
        ZipFile(from).use { zip ->
            fun image(path: String): Drawable? = zip.getEntry(path)?.let { e ->
                BitmapFactory.decodeStream(zip.getInputStream(e))?.let { BitmapDrawable(ctx.resources, it) }
            }
            names.firstNotNullOfOrNull { n ->
                val back = image("$n/background.png"); val front = image("$n/foreground.png")
                if (back != null && front != null) AdaptiveIconDrawable(back, front) else image("$n.png")
            }
        }
    } catch (_: Throwable) { null }

    /** [icon] recortado con la silueta de [model], en un cuadro de [size] px. */
    fun shapedLike(ctx: Context, icon: Drawable, model: Drawable, size: Int): Drawable {
        val mask = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        model.setBounds(0, 0, size, size); model.draw(Canvas(mask))
        val px = IntArray(size * size)
        mask.getPixels(px, 0, size, 0, 0, size, size)
        var l = size; var t = size; var r = -1; var b = -1
        for (i in px.indices) if (px[i] ushr 24 > 200) {
            val x = i % size; val y = i / size
            if (x < l) l = x; if (x > r) r = x; if (y < t) t = y; if (y > b) b = y
        }
        if (r - l < size / 2 || b - t < size / 2) return icon
        val out = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val c = Canvas(out)
        icon.setBounds(l - 1, t - 1, r + 2, b + 2); icon.draw(c)
        c.drawBitmap(mask, 0f, 0f, Paint().apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN) })
        return BitmapDrawable(ctx.resources, out)
    }
}
