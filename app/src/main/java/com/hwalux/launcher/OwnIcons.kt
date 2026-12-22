package com.hwalux.launcher

import android.content.Context
import android.content.pm.ActivityInfo
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.AdaptiveIconDrawable
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.InsetDrawable
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/**
 * Iconos propios: imágenes cuadradas que quien compila deja en privado/assets, fuera del repositorio. Van por encima del
 * origen elegido en Ajustes y solo en las apps que tienen una; sin esa carpeta, esto no hace nada y su ajuste no aparece.
 * Nombres: propio-paquete.png, propio-paquete~Actividad.png si el paquete tiene varias entradas, y propio-paquete@dia.png si lleva la
 * fecha escrita encima. Sin subcarpetas: aapt2 en Windows las guarda con la barra al revés y Android no las encuentra.
 */
object OwnIcons {
    private const val PRE = "propio-"
    private const val DATED = "@dia"
    @Volatile private var names: Set<String>? = null

    private fun all(ctx: Context): Set<String> = names ?: (try {
        ctx.assets.list("").orEmpty().filter { it.startsWith(PRE) && it.endsWith(".png") }.map { it.removePrefix(PRE).removeSuffix(".png") }.toSet()
    } catch (_: Throwable) { emptySet() }).also { names = it }

    fun any(ctx: Context) = all(ctx).isNotEmpty()
    fun on(ctx: Context) = any(ctx) && ctx.getSharedPreferences(HomeSettings.FILE, Context.MODE_PRIVATE).getBoolean("own_icons", true)

    private fun name(ctx: Context, ai: ActivityInfo): String? {
        if (!on(ctx)) return null
        val n = all(ctx); val p = ai.packageName
        return listOf("$p~${ai.name.substringAfterLast('.')}", p, p + DATED).firstOrNull { it in n }
    }

    private fun today() = Calendar.getInstance().let { it.get(Calendar.YEAR) * 1000 + it.get(Calendar.DAY_OF_YEAR) }

    /** Cambia al encenderlos o apagarlos y, si alguno lleva la fecha, cada día. */
    fun look(ctx: Context): String = if (!on(ctx)) "" else if (all(ctx).any { it.endsWith(DATED) }) "/p${today()}" else "/p"

    /** Lo que añade a la clave de caché de esta app: al cambiar el día solo se vuelve a dibujar el calendario. */
    fun tag(ctx: Context, ai: ActivityInfo): String = name(ctx, ai)?.let { if (it.endsWith(DATED)) "/p${today()}" else "/p" } ?: ""

    fun load(ctx: Context, ai: ActivityInfo): Drawable? {
        val n = name(ctx, ai) ?: return null
        return try {
            var b = ctx.assets.open("$PRE$n.png").use { BitmapFactory.decodeStream(it) } ?: return null
            if (n.endsWith(DATED)) b = dated(b)
            // Como capa de icono adaptativo, con la imagen justo en su parte visible: así la forma la pone Hwalux sin agrandarla.
            AdaptiveIconDrawable(InsetDrawable(BitmapDrawable(ctx.resources, b), 1f / 6f), null)
        } catch (_: Throwable) { null }
    }

    private fun dated(from: Bitmap): Bitmap {
        val b = from.copy(Bitmap.Config.ARGB_8888, true)
        val c = Canvas(b); val s = b.width.toFloat(); val now = Date()
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
        val day = SimpleDateFormat("EEEE", Locale.getDefault()).format(now).replaceFirstChar { it.titlecase(Locale.getDefault()) }
        p.color = Color.WHITE; p.typeface = Typeface.create(Typeface.DEFAULT, 500, false); p.textSize = s * 0.15f
        p.textSize *= (s * 0.7f / p.measureText(day)).coerceAtMost(1f)
        c.drawText(day, s / 2f, s * 0.155f - (p.ascent() + p.descent()) / 2f, p)
        p.typeface = Typeface.create(Typeface.DEFAULT, 700, false); p.textSize = s * 0.53f
        p.shader = LinearGradient(0f, s * 0.44f, 0f, s * 0.83f, 0xFF4A1E12.toInt(), 0xFF101012.toInt(), Shader.TileMode.CLAMP)
        c.drawText(SimpleDateFormat("d", Locale.getDefault()).format(now), s / 2f, s * 0.825f, p)
        return b
    }
}
