package com.hwalux.launcher

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.drawable.AdaptiveIconDrawable
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.util.TypedValue
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import kotlin.math.max

/**
 * De dónde salen los iconos: del tema del teléfono, de los que se guardaron de un tema anterior
 * o de cada app tal como la hizo su autor. Lo guardado vive en la carpeta privada de Hwalux y no
 * sale del teléfono.
 */
object IconVault {
    const val THEME = 0; const val SAVED = 1; const val ORIGINAL = 2
    private const val LAYER = 432

    private fun dir(ctx: Context) = File(ctx.filesDir, "saved_icons")
    private fun info(ctx: Context) = File(dir(ctx), "info")

    class Info(val count: Int, val at: Long)
    /** Lo que hay guardado; null si nada. */
    fun saved(ctx: Context): Info? = try { info(ctx).readText().split(' ').let { Info(it[0].toInt(), it[1].toLong()) } } catch (_: Throwable) { null }

    fun source(ctx: Context): Int {
        val s = ctx.getSharedPreferences(HomeSettings.FILE, Context.MODE_PRIVATE).getInt("icon_source", THEME)
        return if (s == SAVED && saved(ctx) == null) THEME else s
    }

    /** Cambia cuando los iconos dejan de valer. Vacío con los del tema. */
    fun look(ctx: Context): String = when (source(ctx)) { SAVED -> "/s${saved(ctx)?.at}"; ORIGINAL -> "/o"; else -> "" }

    private fun name(cn: ComponentName) = cn.flattenToString().replace(Regex("[^A-Za-z0-9._]"), "_")

    /** El guardado de [ai]; si la app es nueva, el que traía aquel tema; si no, el de la propia app. */
    fun load(ctx: Context, ai: ActivityInfo): Drawable? {
        val d = dir(ctx); val n = name(ComponentName(ai.packageName, ai.name))
        fun image(f: File): Drawable? = if (f.exists()) BitmapFactory.decodeFile(f.path)?.let { BitmapDrawable(ctx.resources, it) } else null
        val back = image(File(d, "$n.b.png")); val front = image(File(d, "$n.f.png"))
        if (back != null && front != null) return AdaptiveIconDrawable(back, front)
        return image(File(d, "$n.png"))
            ?: ThemeIcons.load(ctx, listOf(ai.name, ai.packageName), File(d, "theme"))
            ?: original(ctx, ai)
    }

    /**
     * El icono que lleva la app dentro. EMUI cambia por el del tema el que se le pide con
     * loadIcon: aquí se lee el recurso directamente.
     */
    fun original(ctx: Context, ai: ActivityInfo): Drawable? = try {
        val res = ctx.packageManager.getResourcesForApplication(ai.applicationInfo)
        val id = ai.iconResource
        val v = TypedValue()
        res.getValueForDensity(id, 640, v, true)
        if (id == 0) null
        else if (v.string?.endsWith(".xml") == true) res.getXml(id).use { Drawable.createFromXml(res, it) }
        else res.openRawResource(id, v).use { s -> BitmapFactory.decodeStream(s) }?.let { BitmapDrawable(res, it) }
    } catch (_: Throwable) { null }

    /**
     * Guarda los iconos que pone ahora el tema. Se escribe aparte y se cambia al final: si algo
     * falla, lo guardado antes sigue ahí. Fuera del hilo principal; devuelve cuántos, o 0.
     */
    fun save(ctx: Context): Int {
        val tmp = File(ctx.filesDir, "saved_icons.tmp"); val old = File(ctx.filesDir, "saved_icons.old")
        tmp.deleteRecursively(); old.deleteRecursively()
        if (!tmp.mkdirs()) return 0
        try {
            val pm = ctx.packageManager
            val all = pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), PackageManager.ResolveInfoFlags.of(0))
            val reader = IconReader(ctx, all)
            val pool = Executors.newFixedThreadPool(4)
            val count = try {
                all.map { ri -> pool.submit(Callable { try { write(tmp, ri, reader); true } catch (_: Throwable) { false } }) }.count { it.get() }
            } finally { pool.shutdown() }
            if (count == 0) { tmp.deleteRecursively(); return 0 }
            try { ThemeIcons.file().let { if (it.canRead()) it.copyTo(File(tmp, "theme")) } } catch (_: Throwable) { File(tmp, "theme").delete() }
            File(tmp, "info").writeText("$count ${System.currentTimeMillis()}")
            val now = dir(ctx)
            if (now.exists() && !now.renameTo(old)) { tmp.deleteRecursively(); return 0 }
            if (!tmp.renameTo(now)) { old.renameTo(now); tmp.deleteRecursively(); return 0 }
            old.deleteRecursively()
            return count
        } catch (_: Throwable) { tmp.deleteRecursively(); return 0 }
    }

    private fun write(to: File, ri: ResolveInfo, reader: IconReader) {
        val ai = ri.activityInfo
        val n = name(ComponentName(ai.packageName, ai.name))
        val d = reader.themed(ri)
        fun png(x: Drawable, size: Int, f: File) {
            val b = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
            x.setBounds(0, 0, size, size); x.draw(Canvas(b))
            FileOutputStream(f).use { if (!b.compress(Bitmap.CompressFormat.PNG, 100, it)) throw java.io.IOException() }
            b.recycle()
        }
        val back = (d as? AdaptiveIconDrawable)?.background; val front = (d as? AdaptiveIconDrawable)?.foreground
        // Por capas, para que siga valiendo con cualquier tamaño y forma.
        if (back != null && front != null) { png(back, LAYER, File(to, "$n.b.png")); png(front, LAYER, File(to, "$n.f.png")) }
        else png(d, max(d.intrinsicWidth, 256).coerceAtMost(LAYER), File(to, "$n.png"))
    }
}

/** El icono que pone el tema a cada app, con el caso aparte de Teléfono. */
class IconReader(private val ctx: Context, infos: List<ResolveInfo>) {
    private val pm = ctx.packageManager
    private val shape = IconShaper.mode(ctx)
    private val dialPkg = pm.resolveActivity(Intent(Intent.ACTION_DIAL), PackageManager.ResolveInfoFlags.of(PackageManager.MATCH_DEFAULT_ONLY.toLong()))?.activityInfo?.packageName
    private val perPkg = HashMap<String, Int>().apply { for (ri in infos) { val pk = ri.activityInfo?.packageName ?: continue; this[pk] = (this[pk] ?: 0) + 1 } }

    private fun isDialer(ri: ResolveInfo): Boolean {
        val ai = ri.activityInfo
        return HomeModel.isDialerSharingIcon(ComponentName(ai.packageName, ai.name), ri.loadLabel(pm)?.toString() ?: ai.packageName, dialPkg, perPkg)
    }

    // Icono por actividad. En EMUI, Teléfono y Contactos son dos actividades del
    // mismo paquete y el marcador no tiene icono propio fuera de HwLauncher.
    fun themed(ri: ResolveInfo): Drawable = if (isDialer(ri)) {
        ThemeIcons.load(ctx, listOf(ri.activityInfo.name, "com.android.contacts.activities.DialtactsActivity", "com.android.phone"))
            // Con la forma original, la misma silueta que el tema da a su vecino Contactos.
            ?.let { if (shape == IconShaper.UNIFORM) it else ThemeIcons.shapedLike(ctx, it, ri.loadIcon(pm), 432) }
            ?: ctx.getDrawable(HomeModel.phoneIconRes(ctx)) ?: ri.loadIcon(pm)
    } else ri.loadIcon(pm)

    fun read(ri: ResolveInfo, source: Int): Drawable = OwnIcons.load(ctx, ri.activityInfo) ?: IconPacks.load(ctx, ri.activityInfo) { plain(ri, source) } ?: plain(ri, source)

    private fun plain(ri: ResolveInfo, source: Int): Drawable = when (source) {
        IconVault.SAVED -> IconVault.load(ctx, ri.activityInfo) ?: themed(ri)
        IconVault.ORIGINAL -> if (isDialer(ri)) ctx.getDrawable(HomeModel.phoneIconRes(ctx)) ?: ri.loadIcon(pm) else IconVault.original(ctx, ri.activityInfo) ?: ri.loadIcon(pm)
        else -> themed(ri)
    }
}
