package com.hwalux.launcher

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationManager
import android.os.CancellationSignal
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.roundToInt

/**
 * Clima para el reloj del escritorio.
 *
 * Fuente, salvo que se elija la otra ([OpenMeteo]): MET Norway Locationforecast 2.0 (api.met.no). Gratis también para uso
 * comercial con atribución (CC BY 4.0, "Datos: MET Norway"). Sus condiciones piden:
 * User-Agent que identifique la app, coordenadas con 4 decimales como máximo, respetar
 * la caché (Expires / If-Modified-Since) y no consultar más de lo necesario.
 *
 * Ubicación: LocationManager del sistema (sin Google Play Services), aproximada y pedida en el
 * momento si la última que tiene el teléfono es vieja, o una ciudad elegida a mano.
 */
object Weather {
    const val FILE = "hwalux_weather"
    fun credit(ctx: Context) = if (open(ctx)) L("Datos del tiempo: Open-Meteo.com (CC BY 4.0), con las temperaturas redondeadas", "Weather data by Open-Meteo.com (CC BY 4.0), temperatures rounded")
        else L("Datos del tiempo: MET Norway (CC BY 4.0)", "Weather data: MET Norway (CC BY 4.0)")

    /** De dónde sale el pronóstico: MET Norway, o [OpenMeteo] si la persona lo elige. */
    fun open(ctx: Context) = prefs(ctx).getString(SOURCE, null) == OPEN
    fun setOpen(ctx: Context, on: Boolean) = prefs(ctx).edit().putString(SOURCE, if (on) OPEN else null).remove("lastmod").putLong("next", 0L).apply()
    const val SOURCE = "source"
    private const val OPEN = "open-meteo"
    private const val MIN_INTERVAL_MS = 30 * 60 * 1000L
    private const val MAX_AGE_MS = 3 * 60 * 60 * 1000L

    class Now(val tempC: Int, val symbol: String)
    class Hour(val at: Long, val tempC: Int, val symbol: String)
    /** [hi] y [lo]: máxima y mínima de hoy, o null si aún no se conoce el día entero. [next]: las horas que vienen. */
    class Outlook(val now: Now, val hi: Int?, val lo: Int?, val next: List<Hour>, /** Hasta mañana por la noche. */ val ahead: List<Hour> = next)

    /** Lo que enseña el widget. Lee bastante texto: fuera del hilo principal. */
    fun outlook(ctx: Context): Outlook? {
        val p = prefs(ctx); val now = System.currentTimeMillis()
        if (now - p.getLong("at", 0L) > FORECAST_AGE_MS) return null
        val body = JSONObject(p.getString("body", null) ?: return null)
        val n = nowIn(body, now) ?: return null
        val series = body.getJSONObject("properties").getJSONArray("timeseries")
        val fmt = utc()
        val hours = ArrayList<Hour>(); val next = ArrayList<Hour>()
        for (i in 0 until series.length()) {
            val e = series.getJSONObject(i)
            val t = fmt.parse(e.getString("time"))?.time ?: continue
            if (t > now + 40 * 3600000L) break
            val h = Hour(t, tempOf(e).roundToInt(), symbolOf(e.getJSONObject("data")))
            hours.add(h)
            if (t > now && next.size < NEXT) next.add(h)
        }
        val day = today(ctx, hours, now)
        return Outlook(n, day?.first?.let { maxOf(it, n.tempC) }, day?.second?.let { minOf(it, n.tempC) }, next, hours)
    }
    private const val NEXT = 6
    private fun utc() = java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US).apply { timeZone = java.util.TimeZone.getTimeZone("UTC") }

    /**
     * Máxima y mínima de hoy. El pronóstico empieza en la hora actual, así que las horas que ya pasaron se guardan de los anteriores
     * (solo la temperatura de hoy y de mañana). Si faltan las primeras del día no se dice nada: a media tarde, la mínima sería falsa.
     */
    @Synchronized private fun today(ctx: Context, hours: List<Hour>, now: Long): Pair<Int, Int>? {
        val p = prefs(ctx)
        val day = java.text.SimpleDateFormat("yyyyMMdd", Locale.US); val hour = java.text.SimpleDateFormat("H", Locale.US)
        val here = p.getString("key", null)
        val kept = HashMap<String, Array<String>>()
        // A otra ciudad no le valen las horas de esta; moverse por la misma no importa.
        if (close(p.getString("days_at", null), here)) p.getString("days", null)?.split(";")?.forEach { d ->
            val (k, v) = d.split(":").takeIf { it.size == 2 } ?: return@forEach
            v.split(",").takeIf { it.size == 24 }?.let { kept[k] = it.toTypedArray() }
        }
        val at = day.format(java.util.Date(now)); val tomorrow = day.format(java.util.Date(now + 24 * 3600000L))
        for (h in hours) {
            val k = day.format(java.util.Date(h.at))
            if (k == at || k == tomorrow) kept.getOrPut(k) { Array(24) { "" } }[hour.format(java.util.Date(h.at)).toInt()] = h.tempC.toString()
        }
        kept.keys.retainAll(setOf(at, tomorrow))
        val text = kept.entries.sortedBy { it.key }.joinToString(";") { it.key + ":" + it.value.joinToString(",") }
        if (text != p.getString("days", null) || here != p.getString("days_at", null)) p.edit().putString("days", text).putString("days_at", here).apply()
        val t = kept[at] ?: return null
        val known = t.mapNotNull { it.toIntOrNull() }
        if (known.size < 16 || (0..5).all { t[it].isEmpty() }) return null
        return Pair(known.max(), known.min())
    }
    private fun close(a: String?, b: String?): Boolean {
        val x = a?.split(",")?.mapNotNull { it.toDoubleOrNull() }; val y = b?.split(",")?.mapNotNull { it.toDoubleOrNull() }
        return x?.size == 2 && y?.size == 2 && Math.abs(x[0] - y[0]) < 0.4 && Math.abs(x[1] - y[1]) < 0.4
    }

    /** Grados del sol sobre el horizonte en la zona del pronóstico (negativo: es de noche), o NaN si no se sabe dónde. Se calcula aquí mismo. */
    fun sunAt(ctx: Context, now: Long): Float {
        val c = prefs(ctx).getString("key", null)?.split(",")?.mapNotNull { it.toDoubleOrNull() }
        if (c?.size != 2) return Float.NaN
        val n = now / 86400000.0 - 10957.5
        val g = Math.toRadians((357.528 + 0.9856003 * n) % 360.0)
        val l = Math.toRadians((280.460 + 0.9856474 * n + 1.915 * Math.sin(g) + 0.020 * Math.sin(2 * g)) % 360.0)
        val tilt = Math.toRadians(23.439)
        val ra = Math.atan2(Math.cos(tilt) * Math.sin(l), Math.cos(l)); val dec = Math.asin(Math.sin(tilt) * Math.sin(l))
        val turn = Math.toRadians((280.46062 + 360.98564737 * n + c[1]) % 360.0) - ra
        val lat = Math.toRadians(c[0])
        return Math.toDegrees(Math.asin(Math.sin(lat) * Math.sin(dec) + Math.cos(lat) * Math.cos(dec) * Math.cos(turn))).toFloat()
    }

    /** Donde se usan grados Fahrenheit, o si lo pide el teléfono (Android 14: Preferencias regionales, que llegan como «-u-mu-…»). */
    private val fahrenheit: Boolean get() {
        val l = Locale.getDefault(Locale.Category.FORMAT)
        return when (l.getUnicodeLocaleType("mu")) { "fahrenhe" -> true; "celsius", "kelvin" -> false; else -> l.country in FAHRENHEIT }
    }
    private val FAHRENHEIT = setOf("US", "PR", "GU", "VI", "AS", "MP", "UM", "BS", "BZ", "KY", "PW", "FM", "MH", "LR")
    /** Los grados como se leen en cada país: «24°» o «75°»; [unit], con su letra. */
    fun degrees(c: Int, unit: Boolean = false): String {
        val f = fahrenheit
        return (if (f) Math.round(c * 1.8f + 32f) else c).toString() + (if (!unit) "°" else if (f) "°F" else "°C")
    }

    /** Ubicación del teléfono que aún se da por buena sin pedir otra. */
    private const val FRESH_MS = 20 * 60 * 1000L
    private const val LOCATE_TIMEOUT_MS = 15 * 1000L

    class City(val name: String, val region: String, val lat: Double, val lon: Double)

    private var running = false
    /** Quien pidió el dato mientras ya se estaba buscando: se le avisa igual. */
    private val waiting = ArrayList<Runnable>()

    fun enabled(ctx: Context) = prefs(ctx).getBoolean("on", true)
    fun setEnabled(ctx: Context, on: Boolean) = prefs(ctx).edit().putBoolean("on", on).apply()
    fun manual(ctx: Context) = prefs(ctx).getBoolean("manual", false)
    fun setManual(ctx: Context, m: Boolean) = prefs(ctx).edit().putBoolean("manual", m).putLong("next", 0L).apply()
    fun cityName(ctx: Context): String? = prefs(ctx).getString("city", null)

    /** Zona del modo automático («Puebla, Puebla»), o null si aún no se sabe. */
    fun zoneName(ctx: Context): String? = prefs(ctx).getString("zone", null)
    /** Cuándo se actualizó el dato que se muestra (0 = nunca). */
    fun updatedAt(ctx: Context): Long = prefs(ctx).getLong("at", 0L)

    /** La próxima actualización pide el dato aunque el actual sea reciente. */
    fun forceNext(ctx: Context) = prefs(ctx).edit().putLong("next", 0L).putBoolean("relocate", true).apply()

    fun hasPermission(ctx: Context) =
        ctx.checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED

    /** Último dato guardado (si no es demasiado viejo). */
    fun current(ctx: Context): Now? {
        if (!enabled(ctx)) return null
        val p = prefs(ctx)
        val at = p.getLong("at", 0L)
        if (at == 0L || System.currentTimeMillis() - at > MAX_AGE_MS) return null
        val sym = p.getString("symbol", null) ?: return null
        return Now(p.getInt("temp", 0), sym)
    }

    /** Actualiza en segundo plano si toca; [done] se llama en ese hilo al terminar, haya o no dato nuevo. */
    fun refreshIfNeeded(ctx: Context, done: Runnable) {
        val app = ctx.applicationContext
        if (!enabled(app) && !WeatherWidget.placed(app)) return
        val p = prefs(app)
        var due = false
        synchronized(waiting) {
            if (running) { waiting.add(done); return }
            if (System.currentTimeMillis() >= p.getLong("next", 0L)) { due = true; running = true; waiting.add(done) }
        }
        if (!due) {
            // Aún no toca pedir otro pronóstico: con el guardado se pone la temperatura de este momento.
            if (System.currentTimeMillis() - p.getLong("calc", 0L) > RECALC_MS) Thread { try { if (recalc(app)) { WeatherWidget.update(app); done.run() } } catch (_: Throwable) {} }.start()
            return
        }
        Thread {
            // Si se cambia de fuente con una consulta a medias, se vuelve a preguntar, ya a la nueva.
            for (go in 0..1) {
                val from = open(app)
                try {
                    if (fetch(app)) WeatherWidget.update(app)
                } catch (_: Throwable) {
                    p.edit().putLong("next", System.currentTimeMillis() + 10 * 60 * 1000L).apply()
                }
                if (open(app) == from) break
                p.edit().remove("lastmod").apply()
            }
            val all = synchronized(waiting) { running = false; ArrayList(waiting).also { waiting.clear() } }
            for (r in all) r.run()
        }.start()
    }

    private const val RECALC_MS = 10 * 60 * 1000L

    private fun recalc(ctx: Context): Boolean {
        val p = prefs(ctx)
        val key = p.getString("key", null)
        if (!manual(ctx) && key != null) key.split(",").let { if (it.size == 2) nameZone(ctx, it[0], it[1]) }
        val n = latest(ctx) ?: return false
        p.edit().putInt("temp", n.tempC).putString("symbol", n.symbol).putLong("calc", System.currentTimeMillis()).apply()
        return true
    }

    /** La última zona conocida, a 1 km más o menos, para el mapa. */
    fun lastSpot(ctx: Context): DoubleArray? = if (manual(ctx)) coords(ctx) else if (!hasPermission(ctx)) null else
        prefs(ctx).getString("key", null)?.split(",")?.mapNotNull { it.toDoubleOrNull() }?.takeIf { it.size == 2 }?.toDoubleArray()
    /** La zona de ahora, redondeada igual que para el clima. Puede esperar a que el teléfono la dé: fuera del hilo principal. */
    fun spot(ctx: Context): DoubleArray? = coords(ctx)?.let { doubleArrayOf(Math.round(it[0] * 100.0) / 100.0, Math.round(it[1] * 100.0) / 100.0) }
    /** Cómo se llama ese sitio, según la lista de ciudades de la app. */
    fun spotName(ctx: Context, at: DoubleArray): String = ((if (manual(ctx)) cityName(ctx) else try { Cities.near(ctx, at[0], at[1])?.name } catch (_: Throwable) { null }) ?: "").substringBefore(',').trim()

    private fun coords(ctx: Context): DoubleArray? {
        val p = prefs(ctx)
        if (manual(ctx)) {
            if (!p.contains("lat")) return null
            return doubleArrayOf(p.getFloat("lat", 0f).toDouble(), p.getFloat("lon", 0f).toDouble())
        }
        if (!hasPermission(ctx)) return null
        val lm = ctx.getSystemService(LocationManager::class.java) ?: return null
        val force = p.getBoolean("relocate", false)
        if (force) p.edit().remove("relocate").apply()
        var best: Location? = null
        for (prov in arrayOf(LocationManager.NETWORK_PROVIDER, LocationManager.PASSIVE_PROVIDER, LocationManager.GPS_PROVIDER, LocationManager.FUSED_PROVIDER)) {
            val l = try { lm.getLastKnownLocation(prov) } catch (_: Throwable) { null } ?: continue
            if (best == null || l.time > best.time) best = l
        }
        val old = best
        if (force || old == null || System.currentTimeMillis() - old.time > FRESH_MS) best = locate(ctx, lm) ?: old
        val l = best
        if (l != null) return doubleArrayOf(l.latitude, l.longitude)
        // Con una app delante el teléfono no da la ubicación: sigue valiendo la última zona (para el widget).
        val last = if (force) null else p.getString("key", null)?.split(",")?.mapNotNull { it.toDoubleOrNull() }
        return if (last?.size == 2) doubleArrayOf(last[0], last[1]) else null
    }

    /** Pide la posición ahora (red o combinada: no enciende el GPS). Espera; fuera del hilo principal. */
    private fun locate(ctx: Context, lm: LocationManager): Location? {
        val prov = arrayOf(LocationManager.NETWORK_PROVIDER, LocationManager.FUSED_PROVIDER)
            .firstOrNull { try { lm.isProviderEnabled(it) } catch (_: Throwable) { false } } ?: return null
        val latch = CountDownLatch(1)
        val got = AtomicReference<Location?>()
        val cancel = CancellationSignal()
        return try {
            lm.getCurrentLocation(prov, cancel, { r -> r.run() }) { l -> got.set(l); latch.countDown() }
            if (!latch.await(LOCATE_TIMEOUT_MS, TimeUnit.MILLISECONDS)) cancel.cancel()
            got.get()
        } catch (_: Throwable) { null }
    }

    /** Cambia cuando cambia la forma de elegir el nombre, para que el guardado se vuelva a buscar. */
    private const val NAMING = 2

    /** Nombre de la zona, según la lista de ciudades de la app. Solo se busca si cambió de sitio. */
    private fun nameZone(ctx: Context, lat: String, lon: String) {
        val p = prefs(ctx)
        val key = "$lat,$lon/$NAMING/" + (if (Lang.es) "es" else "en")
        if (p.getString("zone_key", null) == key && p.contains("zone")) return
        val name = try { Cities.near(ctx, lat.toDouble(), lon.toDouble())?.let { join(it.name, it.region) } } catch (_: Throwable) { null }
        val e = p.edit()
        if (name.isNullOrEmpty()) e.remove("zone").remove("zone_key") else e.putString("zone", name).putString("zone_key", key)
        e.apply()
    }

    private fun join(vararg parts: String?) = parts.filter { !it.isNullOrBlank() }.distinct().joinToString(", ")

    private fun fetch(ctx: Context): Boolean {
        val p = prefs(ctx)
        val c = coords(ctx)
        if (c == null) { p.edit().putLong("next", System.currentTimeMillis() + 15 * 60 * 1000L).apply(); return false }
        // 2 decimales (~1 km): suficiente para el clima y más privado.
        val lat = String.format(Locale.US, "%.2f", c[0])
        val lon = String.format(Locale.US, "%.2f", c[1])
        val key = "$lat,$lon"
        if (!manual(ctx)) nameZone(ctx, lat, lon)
        val other = open(ctx)
        val conn = URL(if (other) OpenMeteo.url(lat, lon) else "https://api.met.no/weatherapi/locationforecast/2.0/compact?lat=$lat&lon=$lon").openConnection() as HttpURLConnection
        conn.setRequestProperty("User-Agent", "HwaluxLauncher/${ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName} (Android; com.hwalux.launcher)")
        conn.connectTimeout = 10000; conn.readTimeout = 10000
        val lastMod = p.getString("lastmod", null)
        if (!other && lastMod != null && p.getString("key", null) == key) conn.setRequestProperty("If-Modified-Since", lastMod)
        val code = conn.responseCode
        val expires = conn.getHeaderFieldDate("Expires", 0L)
        // Open-Meteo no dice cuánto vale lo que da: con una vez por hora sobra.
        val next = if (other) System.currentTimeMillis() + 2 * MIN_INTERVAL_MS else maxOf(System.currentTimeMillis() + MIN_INTERVAL_MS, expires)
        if (code == 304) {
            // Sin cambios: el pronóstico guardado sigue valiendo; se recalcula la hora actual.
            val body = p.getString("body", null)
            p.edit().putLong("next", next).apply()
            conn.disconnect()
            return body != null && parseAndStore(ctx, body, key, lastMod)
        }
        if (code != 200) {
            conn.disconnect()
            p.edit().putLong("next", System.currentTimeMillis() + 20 * 60 * 1000L).apply()
            return false
        }
        val got = conn.inputStream.bufferedReader().use { r -> r.readText() }
        val lm = if (other) null else conn.getHeaderField("Last-Modified")
        conn.disconnect()
        val body = if (other) OpenMeteo.asMet(got) else got
        if (body == null) { p.edit().putLong("next", System.currentTimeMillis() + 20 * 60 * 1000L).apply(); return false }
        p.edit().putLong("next", next).putString("body", body).apply()
        return parseAndStore(ctx, body, key, lm)
    }

    private fun symbolOf(data: JSONObject): String {
        for (k in arrayOf("next_1_hours", "next_6_hours")) data.optJSONObject(k)?.optJSONObject("summary")?.optString("symbol_code")?.let { if (it.isNotEmpty()) return it }
        return "cloudy"
    }

    /** El tiempo de esta hora según el pronóstico guardado, aunque ya tenga un rato. Lee bastante texto: fuera del hilo principal. */
    fun latest(ctx: Context): Now? {
        val p = prefs(ctx)
        val now = System.currentTimeMillis()
        if (now - p.getLong("at", 0L) > FORECAST_AGE_MS) return null
        return nowIn(JSONObject(p.getString("body", null) ?: return null), now)
    }

    private const val FORECAST_AGE_MS = 12 * 3600000L

    /** Nombre en español del estado del cielo (códigos de MET Norway). */
    fun describe(symbol: String): String {
        val s = symbol.substringBefore('_')
        val night = symbol.endsWith("_night")
        fun force(what: String) = when { s.startsWith("light") -> L("$what ligera", "Light ${what.lowercase()}"); s.startsWith("heavy") -> L("$what intensa", "Heavy ${what.lowercase()}"); else -> what }
        return when {
            "thunder" in s -> L("Tormenta", "Thunderstorm")
            "sleet" in s -> L("Aguanieve", "Sleet")
            "snow" in s -> force(L("Nieve", "Snow"))
            "showers" in s -> L("Chubascos", "Showers")
            "rain" in s -> force(L("Lluvia", "Rain"))
            s == "fog" -> L("Niebla", "Fog")
            s == "clearsky" -> if (night) L("Despejado", "Clear") else L("Soleado", "Sunny")
            s == "fair" -> L("Casi despejado", "Mostly clear")
            s == "partlycloudy" -> L("Parcialmente nublado", "Partly cloudy")
            else -> L("Nublado", "Cloudy")
        }
    }

    private fun tempOf(e: JSONObject) = e.getJSONObject("data").getJSONObject("instant").getJSONObject("details").getDouble("air_temperature")

    /** El tiempo en [now]: el cielo de esta hora y la temperatura a medio camino entre esta hora y la siguiente. */
    private fun nowIn(body: JSONObject, now: Long): Now? {
        val series = body.getJSONObject("properties").getJSONArray("timeseries")
        val fmt = java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US).apply { timeZone = java.util.TimeZone.getTimeZone("UTC") }
        var pick: JSONObject? = null; var from = 0L
        var after: JSONObject? = null; var to = 0L
        for (i in 0 until series.length()) {
            val e = series.getJSONObject(i)
            val t = fmt.parse(e.getString("time"))?.time ?: continue
            if (t > now) { after = e; to = t; break }
            pick = e; from = t
        }
        val e = pick ?: after ?: return null
        var temp = tempOf(e)
        if (pick != null && after != null) temp += (tempOf(after) - temp) * (now - from) / (to - from)
        return Now(temp.roundToInt(), symbolOf(e.getJSONObject("data")))
    }

    private fun parseAndStore(ctx: Context, body: String, key: String, lastMod: String?): Boolean {
        val now = System.currentTimeMillis()
        val n = nowIn(JSONObject(body), now) ?: return false
        prefs(ctx).edit()
            .putInt("temp", n.tempC).putString("symbol", n.symbol).putLong("at", now).putLong("calc", now)
            .putString("key", key).putString("lastmod", lastMod)
            .apply()
        return true
    }

    fun setCity(ctx: Context, name: String, lat: Double, lon: Double) {
        prefs(ctx).edit().putString("city", name).putFloat("lat", lat.toFloat()).putFloat("lon", lon.toFloat())
            .putBoolean("manual", true).putLong("next", 0L).putLong("at", 0L).apply()
    }

    private fun prefs(ctx: Context) = ctx.getSharedPreferences(FILE, Context.MODE_PRIVATE)
}
