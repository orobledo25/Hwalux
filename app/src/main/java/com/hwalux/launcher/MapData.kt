package com.hwalux.launcher

import android.content.Context
import android.graphics.Path
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import kotlin.math.PI
import kotlin.math.asinh
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.tan

/**
 * El mapa de la zona, en datos: calles, agua y parques, que [MapView] dibuja con los colores de Hwalux.
 *
 * Fuente: OpenFreeMap (tiles.openfreemap.org), gratis y sin clave, con datos de OpenStreetMap en el esquema de OpenMapTiles.
 * Pide atribución y un User-Agent que identifique la app. Cada trozo se guarda y no se vuelve a pedir en dos meses: el servidor
 * solo ve qué trozos del mapa se piden (unos 4 km de lado), nunca las coordenadas.
 */
internal object MapData {
    const val CREDIT = "OpenFreeMap © OpenMapTiles · © OpenStreetMap"
    private const val PLANET = "https://tiles.openfreemap.org/planet"
    private const val KEEP_MS = 60L * 86_400_000L
    private const val KEEP_FILES = 40
    private const val EARTH_KM = 40_075.017
    const val EXTENT = 4096f

    class Name(val text: String, val x: Float, val y: Float, val rank: Int)
    /** Todo en unidades de trozo, con el centro en (0, 0); [km]: cuántas caben en un kilómetro. */
    class Scene(val km: Float) {
        val water = Path(); val streams = Path(); val green = Path()
        val small = Path(); val mid = Path(); val main = Path(); val fast = Path(); val rail = Path()
        val names = ArrayList<Name>()
        /** Faltó algún trozo: se enseña lo que hay y se vuelve a intentar. */
        var partial = false
    }

    /** Un trozo de mapa de [wKm] × [hKm] alrededor de un punto. Lee y descarga: fuera del hilo principal. Null si no hay nada que enseñar. */
    fun load(ctx: Context, lat: Double, lon: Double, wKm: Double, hKm: Double): Scene? {
        val around = EARTH_KM * cos(Math.toRadians(lat))
        val z = floor(ln(around / 3.3) / ln(2.0)).toInt().coerceIn(4, 14)
        val n = 1 shl z; val side = around / n
        val cx = (lon + 180.0) / 360.0 * n; val cy = (1.0 - asinh(tan(Math.toRadians(lat))) / PI) / 2.0 * n
        val s = Scene((EXTENT / side).toFloat())
        val ys = floor(cy - hKm / 2 / side).toInt().coerceAtLeast(0)..floor(cy + hKm / 2 / side).toInt().coerceAtMost(n - 1)
        val xs = floor(cx - wKm / 2 / side).toInt()..floor(cx + wKm / 2 / side).toInt()
        var any = false
        for (y in ys) for (x in xs) {
            val b = try { tile(ctx, z, Math.floorMod(x, n), y) } catch (t: Throwable) { android.util.Log.w("Hwalux", "Mapa: ${t.javaClass.simpleName}"); null }
            if (b == null) { s.partial = true; continue }
            try { read(b, s, ((x - cx) * EXTENT).toFloat(), ((y - cy) * EXTENT).toFloat()); any = true } catch (t: Throwable) { android.util.Log.w("Hwalux", "Mapa", t); s.partial = true }
        }
        return if (any) s else null
    }

    // ---------------- Descarga ----------------

    private fun dir(ctx: Context) = File(ctx.cacheDir, "mapa").apply { mkdirs() }
    @Synchronized private fun tile(ctx: Context, z: Int, x: Int, y: Int): ByteArray? {
        val f = File(dir(ctx), "$z-$x-$y.gz")
        fun kept() = if (f.exists()) try { GZIPInputStream(f.inputStream()).use { it.readBytes() } } catch (_: Throwable) { null } else null
        if (System.currentTimeMillis() - f.lastModified() < KEEP_MS) kept()?.let { return it }
        val got = try { get(ctx, template(ctx).replace("{z}", "$z").replace("{x}", "$x").replace("{y}", "$y")) } catch (t: Throwable) { return kept() ?: throw t }
        val out = ByteArrayOutputStream(); GZIPOutputStream(out).use { it.write(got) }
        // De una vez: un archivo a medias dejaría un hueco en el mapa durante dos meses.
        val tmp = File(dir(ctx), "nuevo.tmp"); tmp.writeBytes(out.toByteArray()); tmp.renameTo(f)
        dir(ctx).listFiles()?.filter { it.name.endsWith(".gz") }?.sortedByDescending { it.lastModified() }?.drop(KEEP_FILES)?.forEach { it.delete() }
        return got
    }
    /** La dirección de los trozos cambia con cada edición del mapa: se pregunta una vez por semana. */
    private fun template(ctx: Context): String {
        val p = ctx.getSharedPreferences("hwalux_map", Context.MODE_PRIVATE); val now = System.currentTimeMillis()
        val old = p.getString("tiles", null)
        if (old != null && now - p.getLong("tiles_at", 0L) in 0L until 7L * 86_400_000L) return old
        val t = try { JSONObject(String(get(ctx, PLANET))).getJSONArray("tiles").getString(0) } catch (e: Throwable) { return old ?: throw e }
        require(t.startsWith("https://tiles.openfreemap.org/"))
        p.edit().putString("tiles", t).putLong("tiles_at", now).apply()
        return t
    }
    private fun get(ctx: Context, url: String): ByteArray {
        val c = URL(url).openConnection() as HttpURLConnection
        try {
            c.setRequestProperty("User-Agent", "HwaluxLauncher/${ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName} (Android; com.hwalux.launcher)")
            c.connectTimeout = 10_000; c.readTimeout = 15_000
            if (c.responseCode != 200) throw java.io.IOException("HTTP ${c.responseCode}")
            return c.inputStream.use { it.readBytes() }
        } finally { c.disconnect() }
    }

    // ---------------- Lectura (Mapbox Vector Tile) ----------------

    /** Lo justo de protobuf: números, trozos y saltarse lo demás. */
    private class Pb(val b: ByteArray, var at: Int, val end: Int) {
        var tag = 0; private var kind = 0
        fun next(): Boolean { if (at >= end) return false; val k = num().toInt(); tag = k ushr 3; kind = k and 7; return true }
        fun num(): Long { var r = 0L; var s = 0; while (true) { val v = b[at++].toInt(); r = r or ((v and 127).toLong() shl s); if (v >= 0) return r; s += 7 } }
        fun part(): Pb { val n = num().toInt(); val p = Pb(b, at, at + n); at += n; return p }
        fun text(): String { val n = num().toInt(); val s = String(b, at, n, Charsets.UTF_8); at += n; return s }
        fun skip() { when (kind) { 0 -> num(); 1 -> at += 8; 2 -> { val n = num().toInt(); at += n }; 5 -> at += 4; else -> at = end } }
    }

    private fun read(b: ByteArray, s: Scene, ox: Float, oy: Float) {
        val t = Pb(b, 0, b.size)
        while (t.next()) if (t.tag == 3) layer(t.part(), s, ox, oy) else t.skip()
    }

    private fun layer(l: Pb, s: Scene, ox: Float, oy: Float) {
        var name = ""; var extent = EXTENT; val keys = ArrayList<String>(); val values = ArrayList<String>(); val features = ArrayList<Pb>()
        while (l.next()) when (l.tag) {
            1 -> { name = l.text(); if (name !in WANTED) return }
            2 -> features.add(l.part())
            3 -> keys.add(l.text())
            4 -> { val v = l.part(); var x = ""; while (v.next()) when (v.tag) { 1 -> x = v.text(); 4, 5, 6, 7 -> x = v.num().toString(); else -> v.skip() }; values.add(x) }
            5 -> extent = l.num().toFloat()
            else -> l.skip()
        }
        val k = EXTENT / extent; val own = if (Lang.es) "name:es" else "name:en"
        for (f in features) {
            var cls = ""; var tunnel = false; var title = ""; var mine = ""; var rank = 99; var shape: Pb? = null
            while (f.next()) when (f.tag) {
                2 -> { val p = f.part(); while (p.at < p.end) { val key = keys[p.num().toInt()]; val v = values[p.num().toInt()]; when (key) { "class" -> cls = v; "brunnel" -> tunnel = v == "tunnel"; "name" -> title = v; own -> mine = v; "rank" -> rank = v.toIntOrNull() ?: 99 } } }
                4 -> shape = f.part()
                else -> f.skip()
            }
            val g = shape ?: continue
            when (name) {
                "place" -> if (cls in PLACES) { point(g) { x, y ->
                    // Los que caen en el margen del trozo salen también en el vecino.
                    if (x in 0f..extent && y in 0f..extent) s.names.add(Name(mine.ifEmpty { title }, x * k + ox, y * k + oy, PLACES.indexOf(cls) * 100 + rank)) } }
                "water" -> trace(g, s.water, ox, oy, k)
                "waterway" -> if (!tunnel) trace(g, s.streams, ox, oy, k)
                // Los cascos históricos también vienen como «park»: solo las zonas naturales.
                "park" -> if (cls in NATURE) trace(g, s.green, ox, oy, k)
                "landcover" -> if (cls == "wood" || cls == "grass") trace(g, s.green, ox, oy, k)
                "landuse" -> if (cls == "cemetery" || cls == "pitch") trace(g, s.green, ox, oy, k)
                "transportation" -> if (!tunnel) when (cls) {
                    "motorway", "trunk" -> s.fast
                    "primary" -> s.main
                    "secondary", "tertiary" -> s.mid
                    "minor", "service", "busway" -> s.small
                    "rail" -> s.rail
                    else -> null
                }?.let { trace(g, it, ox, oy, k) }
            }
        }
    }
    private val WANTED = setOf("place", "water", "waterway", "park", "landcover", "landuse", "transportation")
    private val NATURE = setOf("national_park", "nature_reserve", "protected_area")
    private val PLACES = listOf("city", "town", "village", "suburb", "quarter", "neighbourhood", "hamlet")

    private fun turn(v: Long): Int { val n = v.toInt(); return (n ushr 1) xor -(n and 1) }
    private inline fun point(g: Pb, put: (Float, Float) -> Unit) { if (g.at < g.end && g.num().toInt() and 7 == 1) put(turn(g.num()).toFloat(), turn(g.num()).toFloat()) }
    private fun trace(g: Pb, to: Path, ox: Float, oy: Float, k: Float) {
        var x = 0; var y = 0
        while (g.at < g.end) {
            val c = g.num().toInt(); val n = c ushr 3
            when (c and 7) {
                1 -> repeat(n) { x += turn(g.num()); y += turn(g.num()); to.moveTo(x * k + ox, y * k + oy) }
                2 -> repeat(n) { x += turn(g.num()); y += turn(g.num()); to.lineTo(x * k + ox, y * k + oy) }
                else -> to.close()
            }
        }
    }

    /** Un barrio inventado, para el selector: sin internet y sin enseñar dónde está nadie. */
    fun sample(): Scene {
        val s = Scene(900f)
        s.water.apply { moveTo(-6000f, 900f); cubicTo(-2600f, 500f, -1500f, 1500f, -300f, 1250f); cubicTo(900f, 1000f, 2200f, 1900f, 6000f, 1500f); lineTo(6000f, 2150f); cubicTo(2200f, 2550f, 900f, 1600f, -300f, 1850f); cubicTo(-1500f, 2100f, -2600f, 1100f, -6000f, 1500f); close() }
        s.green.apply { addRoundRect(-1650f, -1350f, -500f, -350f, 160f, 160f, Path.Direction.CW); addRoundRect(1500f, -400f, 2500f, 500f, 160f, 160f, Path.Direction.CW); addRoundRect(-3900f, -200f, -2900f, 500f, 160f, 160f, Path.Direction.CW) }
        for (i in -14..14) { val v = i * 420f; s.small.moveTo(v, -6000f); s.small.lineTo(v + 500f, 6000f); s.small.moveTo(-6000f, v); s.small.lineTo(6000f, v - 350f) }
        s.mid.apply { moveTo(-6000f, -600f); lineTo(6000f, -1000f); moveTo(-900f, -6000f); lineTo(-400f, 6000f); moveTo(2300f, -6000f); lineTo(2700f, 6000f) }
        s.main.apply { moveTo(-6000f, 2700f); cubicTo(-1500f, 2000f, 600f, 300f, 1300f, -6000f) }
        s.fast.apply { moveTo(-6000f, -2300f); cubicTo(-2500f, -1500f, 1500f, -2600f, 6000f, -1500f) }
        return s
    }
}
