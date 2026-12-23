package com.hwalux.launcher

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.content.res.Resources
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.drawable.AdaptiveIconDrawable
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.DrawableWrapper
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserFactory
import java.lang.ref.SoftReference
import java.util.Calendar

/** Dibujo de un paquete de iconos: ya trae su propia forma, así que no se recorta ni se pone sobre una placa. */
class PackIcon(d: Drawable) : DrawableWrapper(d)

/**
 * Paquetes de iconos de otros autores, los mismos que usan los demás launchers: una app con sus dibujos y un appfilter.xml que
 * dice cuál va en cada app. El elegido va por encima del origen de Ajustes; las apps que no trae siguen con ese, vestido con la
 * base del paquete si tiene una. Aquí solo se lee: no se copia nada ni se ejecuta código suyo.
 */
object IconPacks {
    private const val KEY = "icon_pack"
    private const val DAYS = "icon_pack_days"
    private const val PX = 288

    /** Con cualquiera de estas acciones se anuncia un paquete. También van en <queries>. */
    private val SIGNS = listOf("org.adw.launcher.THEMES", "com.novalauncher.THEME", "com.gau.go.launcherex.theme", "com.anddoes.launcher.THEME", "com.teslacoilsw.launcher.THEME")

    class Pack(val pkg: String, val label: String)

    private fun prefs(ctx: Context) = ctx.getSharedPreferences(HomeSettings.FILE, Context.MODE_PRIVATE)

    /** Los instalados, por nombre. Fuera de los ajustes no hace falta. */
    fun installed(ctx: Context): List<Pack> {
        val pm = ctx.packageManager
        val out = LinkedHashMap<String, Pack>()
        for (a in SIGNS) try {
            for (r in pm.queryIntentActivities(Intent(a), PackageManager.ResolveInfoFlags.of(0))) {
                val ai = r.activityInfo ?: continue
                if (ai.packageName != ctx.packageName) out.getOrPut(ai.packageName) { Pack(ai.packageName, ai.applicationInfo.loadLabel(pm).toString()) }
            }
        } catch (_: Throwable) { }
        return out.values.sortedWith(compareBy(java.text.Collator.getInstance()) { it.label })
    }

    /** Cuándo se instaló o actualizó [pkg]; 0 si ya no está. */
    private fun stamp(ctx: Context, pkg: String): Long = try { ctx.packageManager.getPackageInfo(pkg, PackageManager.PackageInfoFlags.of(0)).lastUpdateTime } catch (_: Throwable) { 0L }

    /** El elegido, si sigue instalado. */
    fun chosen(ctx: Context): String? = prefs(ctx).getString(KEY, null)?.takeIf { stamp(ctx, it) != 0L }

    fun choose(ctx: Context, pkg: String?) = prefs(ctx).edit().putString(KEY, pkg).remove(DAYS).apply()

    /** Lee el elegido antes de que haga falta. Fuera del hilo principal. */
    fun warm(ctx: Context) { filter(ctx) }

    private fun today() = Calendar.getInstance().get(Calendar.DAY_OF_MONTH)
    private fun dated(ctx: Context): Set<String> = prefs(ctx).getStringSet(DAYS, null).orEmpty()

    /** Lo que añade a la clave de los iconos: cambia al elegir otro paquete y al actualizarse el que hay. */
    fun look(ctx: Context): String = chosen(ctx)?.let { "/k$it@${stamp(ctx, it)}" } ?: ""

    /** Lo mismo para el escritorio entero, que además se vuelve a cargar si algún calendario del paquete cambia de día. */
    fun lookToday(ctx: Context): String = look(ctx).let { if (it.isNotEmpty() && dated(ctx).isNotEmpty()) "$it/${today()}" else it }

    /** El día, solo en las apps cuyo dibujo lo lleva: así cada mañana se rehace ese y no todos. */
    fun tag(ctx: Context, ai: ActivityInfo): String = if (ComponentName(ai.packageName, ai.name).flattenToString() in dated(ctx) && chosen(ctx) != null) "/k${today()}" else ""

    // ---------------- Lectura del paquete ----------------

    private class Filter(val pkg: String, val stamp: Long, val res: Resources) {
        val icons = HashMap<String, String>()
        val calendars = HashMap<String, String>()
        val backs = ArrayList<String>()
        var mask: String? = null
        var upon: String? = null
        var scale = 1f

        fun drawable(name: String): Drawable? {
            val id = res.getIdentifier(name, "drawable", pkg).takeIf { it != 0 } ?: res.getIdentifier(name, "mipmap", pkg)
            return if (id == 0) null else try { res.getDrawableForDensity(id, 640, null) } catch (_: Throwable) { null }
        }
    }

    // Puede tener miles de entradas: se lee una vez por carga y se suelta si falta memoria.
    private var kept = SoftReference<Filter>(null)

    @Synchronized private fun filter(ctx: Context): Filter? {
        val pkg = chosen(ctx) ?: return null
        val at = stamp(ctx, pkg)
        kept.get()?.let { if (it.pkg == pkg && it.stamp == at) return it }
        val f = try { Filter(pkg, at, ctx.packageManager.getResourcesForApplication(pkg)) } catch (_: Throwable) { return null }
        // Uno mal escrito a la mitad vale hasta donde se pudo leer.
        try {
            val id = f.res.getIdentifier("appfilter", "xml", pkg)
            if (id != 0) f.res.getXml(id).use { read(it, f) }
            else f.res.assets.open("appfilter.xml").use { s -> read(XmlPullParserFactory.newInstance().newPullParser().apply { setInput(s, null) }, f) }
        } catch (t: Throwable) { android.util.Log.w("Hwalux", "Paquete de iconos $pkg", t) }
        kept = SoftReference(f)
        if (f.calendars.keys != dated(ctx)) prefs(ctx).edit().putStringSet(DAYS, HashSet(f.calendars.keys)).apply()
        return f
    }

    private fun read(x: XmlPullParser, f: Filter) {
        fun at(n: String): String? = x.getAttributeValue(null, n)?.takeIf { it.isNotBlank() }
        while (true) {
            val e = x.next()
            if (e == XmlPullParser.END_DOCUMENT) return
            if (e != XmlPullParser.START_TAG) continue
            when (x.name) {
                "item" -> { val c = component(at("component")); val d = at("drawable"); if (c != null && d != null) f.icons.putIfAbsent(c, d) }
                "calendar" -> { val c = component(at("component")); val p = at("prefix"); if (c != null && p != null) f.calendars.putIfAbsent(c, p) }
                "iconback" -> for (i in 0 until x.attributeCount) x.getAttributeValue(i)?.takeIf { it.isNotBlank() }?.let { f.backs.add(it) }
                "iconmask" -> if (x.attributeCount > 0) f.mask = x.getAttributeValue(0)
                "iconupon" -> if (x.attributeCount > 0) f.upon = x.getAttributeValue(0)
                "scale" -> f.scale = at("factor")?.toFloatOrNull()?.coerceIn(0.3f, 1.2f) ?: 1f
            }
        }
    }

    /** «ComponentInfo{paquete/clase}» → el nombre completo de la actividad. */
    private fun component(s: String?): String? {
        val a = s?.indexOf('{') ?: return null; val b = s.lastIndexOf('}')
        if (a < 0 || b <= a) return null
        return ComponentName.unflattenFromString(s.substring(a + 1, b).trim())?.flattenToString()
    }

    /** El dibujo del paquete para [ai]; si no lo trae, [plain] vestido con su base; null si no hay paquete o no cambia nada. */
    fun load(ctx: Context, ai: ActivityInfo, plain: () -> Drawable): Drawable? = try {
        filter(ctx)?.let { f ->
            val c = ComponentName(ai.packageName, ai.name).flattenToString()
            val own = f.calendars[c]?.let { f.drawable(it + today()) } ?: f.icons[c]?.let { f.drawable(it) }
            // Los adaptativos no traen forma: esa la pone Hwalux, como a los demás.
            own?.let { if (it is AdaptiveIconDrawable) it else PackIcon(it) } ?: dress(ctx, f, c, plain)
        }
    } catch (_: Throwable) { null }

    /** La app que falta, como la dejaría el autor del paquete: su icono más pequeño, recortado, entre la base y el brillo. */
    private fun dress(ctx: Context, f: Filter, c: String, plain: () -> Drawable): Drawable? {
        if (f.backs.isEmpty()) return null
        val back = f.drawable(f.backs[Math.floorMod(c.hashCode(), f.backs.size)]) ?: return null
        val out = Bitmap.createBitmap(PX, PX, Bitmap.Config.ARGB_8888)
        val layer = Bitmap.createBitmap(PX, PX, Bitmap.Config.ARGB_8888)
        val s = (PX * f.scale).toInt(); val m = (PX - s) / 2
        val lc = Canvas(layer)
        lc.drawBitmap(IconShaper.render(plain(), s.coerceAtLeast(1), IconShaper.UNIFORM), m.toFloat(), m.toFloat(), null)
        f.mask?.let { f.drawable(it) }?.let { d ->
            // La máscara es opaca donde hay que borrar.
            val cut = Bitmap.createBitmap(PX, PX, Bitmap.Config.ARGB_8888)
            d.setBounds(0, 0, PX, PX); d.draw(Canvas(cut))
            lc.drawBitmap(cut, 0f, 0f, Paint().apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_OUT) })
        }
        val oc = Canvas(out)
        back.setBounds(0, 0, PX, PX); back.draw(oc)
        oc.drawBitmap(layer, 0f, 0f, null)
        f.upon?.let { f.drawable(it) }?.let { it.setBounds(0, 0, PX, PX); it.draw(oc) }
        return PackIcon(BitmapDrawable(ctx.resources, out))
    }
}
