package com.hwalux.launcher

import android.appwidget.AppWidgetHost
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.net.Uri
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/**
 * Copia de seguridad del escritorio en un archivo que elige la persona: orden, carpetas, widgets,
 * dock, ajustes, colores y foto de fondo.
 *
 * El archivo puede venir de cualquier sitio, así que al leerlo solo se aceptan las claves de
 * [KEYS], con su tipo, y los tamaños están acotados. La ubicación automática no se guarda; la
 * ciudad, solo si se escribió a mano.
 */
object Backup {
    private const val FORMAT = 1
    private const val JSON_ENTRY = "hwalux.json"
    private const val PHOTO_ENTRY = "fondo.jpg"
    private const val LOCK_ENTRY = "bloqueo.jpg"
    private const val MAX_JSON = 2 * 1024 * 1024
    private const val MAX_PHOTO = 24 * 1024 * 1024

    private const val HOME = "hwalux_home"
    private const val WALL = "hwalux_wallpaper"
    private const val LOOK = "hwalux"

    private const val INT = 0
    private const val BOOL = 1
    private const val TEXT = 2
    private const val REAL = 3

    /** Lo único que entra y sale de una copia, con su tipo. */
    private val KEYS: Map<String, Map<String, Int>> = mapOf(
        Notes.FILE to mapOf(Notes.KEY to TEXT),
        SidePanel.FILE to mapOf(SidePanel.KEY to TEXT),
        HOME to mapOf("layout" to TEXT, "dock" to TEXT),
        LOOK to mapOf("dark_mode" to INT),
        WALL to mapOf("palette" to INT, "light_level" to INT, "mode" to INT, "scene" to INT, "roam" to BOOL, "frame_zoom" to INT, "frame_x" to INT, "frame_y" to INT,
            "lock_mode" to INT, "lock_scene" to INT, "lock_frame_zoom" to INT, "lock_frame_x" to INT, "lock_frame_y" to INT),
        Weather.FILE to mapOf("on" to BOOL, Weather.SOURCE to TEXT, "manual" to BOOL, "city" to TEXT, "lat" to REAL, "lon" to REAL),
        HomeSettings.FILE to mapOf(
            "cols" to INT, "lock_style" to INT, "lock_solid" to INT, "lock_clear" to INT, "lock_weight" to INT, "lock_relief" to INT, "clock_flat" to INT, "clock_style" to INT, "clock_clear" to INT, "clock_weight" to INT, "clock_solid" to INT, "clock_color" to INT, "clock_size" to INT, "lock_color" to INT, "lock_size_0" to INT, "lock_size_1" to INT, "lock_size_2" to INT, "lock_size_3" to INT, "lock_size_4" to INT, "rows" to INT, "icon_dp" to INT, "icon_shape" to INT, "icon_source" to INT, "blur_dp" to INT, "refract_dp" to INT, "tint_pct" to INT,
            "anim_speed" to INT, "unlock_touch" to INT, Updates.KEY to BOOL, "open_anim" to INT, "page_fx" to INT, "glass_style" to INT, "hold" to INT, "nav_style" to INT, "swipe_down" to INT, "drawer_swipe" to INT, "drawer_search" to INT, "drawer_keyboard" to INT, "drawer_suggest" to BOOL, "drawer_new" to BOOL, "drawer_recent" to BOOL, "nav_hide_home" to BOOL, "open_early" to BOOL,
            "icon_pack" to TEXT, DeckTiles.KEY to TEXT, "widget_tint" to INT, "labels" to BOOL, "folder_labels" to BOOL, "clock" to BOOL, "lock_fly" to BOOL, "lock_fly_ms" to INT, "saver" to BOOL, "dock_glass" to BOOL, "dock_style" to INT,
            SidePanel.ON to BOOL, "widget_glass" to BOOL, "drawer_mode" to BOOL, HomeActivity.FRESH to BOOL, "badges" to BOOL, "badges_keep" to BOOL, Shade.ON to BOOL, Shade.RIGHT to BOOL, Shade.SIDEWAYS to BOOL, LockActivity.MARKS to BOOL, VolumeKeys.ON to BOOL, TurnButton.ON to BOOL, "unlock_wave" to BOOL, "recents_gesture" to BOOL, "tap_lock" to BOOL, "lock_notices" to BOOL, "lock_music" to BOOL, "lock_keys" to BOOL, "lock_charge" to BOOL,
        ),
    )

    fun fileName(): String = "Hwalux-" + java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.ROOT).format(java.util.Date()) + ".hwalux"

    // ---------------- Guardar ----------------

    /** Escribe la copia en [uri]. Fuera del hilo principal. */
    fun write(ctx: Context, uri: Uri): Boolean = try {
        val root = JSONObject().put("format", FORMAT).put("at", System.currentTimeMillis())
            .put("version", ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName)
        val files = JSONObject()
        for ((file, keys) in KEYS) {
            val all = ctx.getSharedPreferences(file, Context.MODE_PRIVATE).all
            val o = JSONObject()
            val auto = file == Weather.FILE && all["manual"] != true
            for ((k, type) in keys) {
                if (auto && (k == "city" || k == "lat" || k == "lon")) continue
                val v = all[k] ?: continue
                val ok = when (type) { INT -> v is Int; BOOL -> v is Boolean; TEXT -> v is String; else -> v is Float }
                if (ok) o.put(k, if (v is Float) v.toDouble() else v)
            }
            files.put(file, o)
        }
        root.put("prefs", files)
        val out = ctx.contentResolver.openOutputStream(uri, "wt") ?: throw java.io.IOException(L("sin destino", "no destination"))
        ZipOutputStream(out.buffered()).use { z ->
            z.putNextEntry(ZipEntry(JSON_ENTRY)); z.write(root.toString().toByteArray()); z.closeEntry()
            val photo = File(ctx.filesDir, "wallpaper.jpg")
            if (Wallpaper.mode(ctx) == Wallpaper.MODE_PHOTO && photo.length() in 1..MAX_PHOTO) {
                z.putNextEntry(ZipEntry(PHOTO_ENTRY)); photo.inputStream().use { it.copyTo(z) }; z.closeEntry()
            }
            Wallpaper.lockPhoto(ctx)?.takeIf { it.length() in 1..MAX_PHOTO }?.let { f -> z.putNextEntry(ZipEntry(LOCK_ENTRY)); f.inputStream().use { it.copyTo(z) }; z.closeEntry() }
        }
        // Releer lo escrito: una copia que no se puede abrir es peor que ninguna.
        read(ctx, uri).layout != null
    } catch (_: Throwable) { false }

    // ---------------- Leer ----------------

    /** Copia leída y comprobada, todavía sin aplicar. */
    class Plan(val at: Long, internal val prefs: Map<String, Map<String, Any>>, internal val photo: File?, internal val lock: File?) {
        val layout: String? get() = prefs[HOME]?.get("layout") as? String
        /** Widgets de la copia: id de entonces y quién lo ofrece. */
        val widgets: List<Pair<Int, ComponentName>> by lazy {
            val out = ArrayList<Pair<Int, ComponentName>>()
            for (line in (layout ?: "").split('\n')) {
                val p = line.split('\t'); if (p[0] != "W" || p.size < 8) continue
                add(out, p[1], p[2])
                p.getOrNull(8)?.split(',')?.forEach { s -> if ('|' in s) add(out, s.substringBefore('|'), s.substringAfter('|')) }
            }
            for (e in SidePanel.parse(prefs[SidePanel.FILE]?.get(SidePanel.KEY) as? String)) out.add(Pair(e.id, e.provider))
            out
        }
        private fun add(out: MutableList<Pair<Int, ComponentName>>, id: String, cn: String) {
            out.add(Pair(id.toIntOrNull() ?: return, ComponentName.unflattenFromString(cn) ?: return))
        }
    }

    /** Lee y comprueba la copia de [uri]; lanza una excepción si no es válida. Fuera del hilo principal. */
    fun read(ctx: Context, uri: Uri): Plan {
        var json: ByteArray? = null
        var photo: File? = null; var lock: File? = null
        ZipInputStream((ctx.contentResolver.openInputStream(uri) ?: throw java.io.IOException(L("sin archivo", "no file"))).buffered()).use { z ->
            var n = 0
            while (n++ < 8) {
                val e = z.nextEntry ?: break
                when (e.name) {
                    JSON_ENTRY -> json = limited(z, MAX_JSON)
                    PHOTO_ENTRY -> photo = File(ctx.cacheDir, "copia-fondo.jpg").also { f -> f.writeBytes(limited(z, MAX_PHOTO)) }
                    LOCK_ENTRY -> lock = File(ctx.cacheDir, "copia-bloqueo.jpg").also { f -> f.writeBytes(limited(z, MAX_PHOTO)) }
                }
            }
        }
        val root = JSONObject(String(json ?: throw java.io.IOException(L("no es una copia de Hwalux", "not a Hwalux backup"))))
        if (root.getInt("format") !in 1..FORMAT) throw java.io.IOException(L("copia de una versión más nueva", "backup from a newer version"))
        val src = root.getJSONObject("prefs")
        val out = HashMap<String, Map<String, Any>>()
        for ((file, keys) in KEYS) {
            val o = src.optJSONObject(file) ?: continue
            val m = HashMap<String, Any>()
            for ((k, type) in keys) {
                val v = o.opt(k) ?: continue
                when (type) {
                    INT -> if (v is Int) m[k] = v
                    BOOL -> if (v is Boolean) m[k] = v
                    TEXT -> if (v is String) m[k] = v
                    else -> if (v is Number && v.toDouble().isFinite()) m[k] = v.toFloat()
                }
            }
            out[file] = m
        }
        if (out[HOME]?.get("layout") == null) throw java.io.IOException(L("copia sin escritorio", "backup without a home screen"))
        return Plan(root.optLong("at"), out, photo, lock)
    }

    private fun limited(s: InputStream, max: Int): ByteArray {
        val out = ByteArrayOutputStream(); val buf = ByteArray(16 * 1024)
        while (true) {
            val n = s.read(buf); if (n < 0) break
            if (out.size() + n > max) throw java.io.IOException(L("demasiado grande", "too large"))
            out.write(buf, 0, n)
        }
        return out.toByteArray()
    }

    // ---------------- Aplicar ----------------

    /**
     * Deja la copia preparada; el escritorio la aplica al volver ([HomeModel.takeRestored]).
     * [ids] traduce cada widget de la copia al suyo de ahora; los que falten se quitan.
     */
    fun apply(ctx: Context, plan: Plan, ids: Map<Int, Int>): Boolean = try {
        val photoOk = plan.photo != null && Wallpaper.importPhoto(ctx, Uri.fromFile(plan.photo))
        val lockOk = plan.lock != null && Wallpaper.importLock(ctx, Uri.fromFile(plan.lock))
        var ok = true
        for ((file, values) in plan.prefs) {
            // Las notas se suman: restaurar una copia vieja no borra las de después.
            if (file == Notes.FILE) { ok = Notes.merge(ctx, values[Notes.KEY] as? String) && ok; continue }
            // Una copia de antes del panel no lo vacía.
            if (file == SidePanel.FILE) {
                val saved = values[SidePanel.KEY] as? String ?: continue
                ok = ctx.getSharedPreferences(file, Context.MODE_PRIVATE).edit().putString(SidePanel.KEY, SidePanel.remap(saved, ids)).commit() && ok; continue
            }
            val e = ctx.getSharedPreferences(file, Context.MODE_PRIVATE).edit()
            when (file) {
                HOME -> {
                    e.putString(HomeModel.KEY_NEW_LAYOUT, remap(plan.layout ?: "", ids)).putString(HomeModel.KEY_NEW_DOCK, values["dock"] as? String ?: "")
                    ok = e.commit() && ok; continue
                }
                // Lo que no está en la copia vuelve a su valor de serie.
                HomeSettings.FILE -> { for (k in KEYS.getValue(file).keys) e.remove(k); e.remove("reset_layout").remove("suggest_layout").remove("ask_organize") }
                Weather.FILE -> e.putLong("next", 0L).putLong("at", 0L)
            }
            for ((k, v) in values) {
                // Sin la foto, el modo foto dejaría el fondo vacío o con otra distinta.
                if (file == WALL && k == "mode" && v == Wallpaper.MODE_PHOTO && !photoOk) { e.putInt(k, Wallpaper.MODE_LIGHT); continue }
                if (file == WALL && k == "lock_mode" && v == Wallpaper.MODE_PHOTO && !lockOk) { e.remove(k); continue }
                when (v) { is Int -> e.putInt(k, v); is Boolean -> e.putBoolean(k, v); is String -> e.putString(k, v); is Float -> e.putFloat(k, v) }
            }
            ok = e.commit() && ok
        }
        ok
    } catch (_: Throwable) { false } finally { plan.photo?.delete(); plan.lock?.delete() }

    private fun remap(layout: String, ids: Map<Int, Int>): String {
        val out = ArrayList<String>()
        for (line in layout.split('\n')) {
            val p = line.split('\t').toMutableList()
            if (p[0] != "W") { out.add(line); continue }
            if (p.size < 8) continue
            // El visible primero y luego la pila; si falta el visible, ocupa su sitio el siguiente.
            val all = ArrayList<Pair<Int, String>>()
            ids[p[1].toIntOrNull() ?: -1]?.let { all.add(Pair(it, p[2])) }
            p.getOrNull(8)?.split(',')?.forEach { s -> if ('|' in s) ids[s.substringBefore('|').toIntOrNull() ?: -1]?.let { all.add(Pair(it, s.substringAfter('|'))) } }
            if (all.isEmpty()) continue
            p[1] = all[0].first.toString(); p[2] = all[0].second
            val rest = all.drop(1).joinToString(",") { "${it.first}|${it.second}" }
            if (p.size > 8) p[8] = rest
            out.add(p.joinToString("\t"))
        }
        return out.joinToString("\n")
    }

    /** Borra los widgets que ya no usa nadie tras restaurar. */
    fun dropUnused(host: AppWidgetHost, used: Set<Int>) {
        try { for (id in host.appWidgetIds) if (id !in used) host.deleteAppWidgetId(id) } catch (_: Throwable) { }
    }

    /** ¿El widget [id] de la copia sigue siendo el mismo en este teléfono? */
    fun alive(awm: AppWidgetManager, host: AppWidgetHost, id: Int, cn: ComponentName): Boolean =
        try { id in host.appWidgetIds && awm.getAppWidgetInfo(id)?.provider == cn } catch (_: Throwable) { false }
}
