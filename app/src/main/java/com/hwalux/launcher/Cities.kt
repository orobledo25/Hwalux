package com.hwalux.launcher

import android.content.Context
import java.text.Normalizer
import java.util.Locale
import kotlin.math.cos
import kotlin.math.sqrt

/**
 * Ciudades guardadas en la propia app (assets/ciudades.txt, la genera tools/ciudades.py): buscar una no
 * usa internet y lo que se escribe no sale del teléfono. Datos de GeoNames (CC BY 4.0).
 *
 * El archivo se lee de corrido cada vez (una décima de segundo): guardarlo ocuparía varios megas.
 * Llamar fuera del hilo principal.
 */
object Cities {
    val ATTRIBUTION get() = L("Ciudades: GeoNames (CC BY 4.0)", "Cities: GeoNames (CC BY 4.0)")
    private const val MOST = 8
    private val ES = Locale.forLanguageTag("es-MX")

    private class Place(val name: String, val region: String, val lat: Double, val lon: Double)

    /** Recorre el archivo: la línea y dónde empiezan el otro nombre, la región, la latitud y la longitud (detrás va el tamaño). */
    private inline fun each(ctx: Context, regions: HashMap<String, String>, use: (String, Int, Int, Int, Int) -> Unit) {
        ctx.assets.open("ciudades.txt").bufferedReader().use { r ->
            while (true) {
                val l = r.readLine() ?: return
                if (l.isEmpty()) break
                val t = l.indexOf('\t'); regions[l.substring(0, t)] = l.substring(t + 1)
            }
            while (true) {
                val l = r.readLine() ?: return
                val a = l.indexOf('\t') + 1; val b = l.indexOf('\t', a) + 1; val c = l.indexOf('\t', b) + 1; val e = l.indexOf('\t', c) + 1
                if (a == 0 || b == 0 || c == 0 || e == 0) continue
                use(l, a, b, c, e)
            }
        }
    }

    /** Las regiones van con su nombre en español y, si es otro, detrás el inglés. */
    private fun said(region: String?): String? = when { region == null -> null; Lang.es -> region.substringBefore('\t'); else -> region.substringAfter('\t') }

    private fun place(l: String, a: Int, b: Int, c: Int, e: Int) =
        Place(if (!Lang.es && b - a > 1) l.substring(a, b - 1) else l.substring(0, a - 1), l.substring(b, c - 1), l.substring(c, e - 1).toDouble(), l.substring(e, l.lastIndexOf('\t')).toDouble())

    /** Sin acentos ni mayúsculas, para que «bogota» encuentre «Bogotá». */
    private fun plain(s: String): String {
        val low = s.lowercase(Locale.ROOT).replace('-', ' ')
        for (ch in low) if (ch.code > 127) return Normalizer.normalize(low, Normalizer.Form.NFD).filter { Character.getType(it) != Character.NON_SPACING_MARK.toInt() }
        return low
    }

    private fun country(code: String): String = Locale.Builder().setRegion(code.substring(0, 2)).build().getDisplayCountry(if (Lang.es) ES else Locale.ENGLISH)

    /**
     * Las que se llaman como [query], las que empiezan así y las que lo llevan en otra palabra; en cada
     * grupo, primero las más pobladas. Tras una coma se afina con el estado o el país: «Guadalajara, España».
     */
    fun find(ctx: Context, query: String): List<Weather.City> {
        val q = plain(query.substringBefore(',')).trim().let { if (it == "cdmx") "ciudad de mexico" else it }
        val where = plain(query.substringAfter(',', "")).trim()
        if (q.isEmpty()) return emptyList()
        val regions = HashMap<String, String>(5000)
        val exact = ArrayList<Place>(); val first = ArrayList<Place>(); val rest = ArrayList<Place>()
        val inner = " $q"
        each(ctx, regions) { l, a, b, c, e ->
            val key = plain(l.substring(0, a - 1))
            val other = if (b - a > 1) plain(l.substring(a, b - 1)) else ""
            val into = when {
                key == q || other == q -> exact
                key.startsWith(q) || other.startsWith(q) -> first
                key.contains(inner) -> rest
                else -> null
            }
            if (into != null && into.size < MOST) {
                val p = place(l, a, b, c, e)
                if (where.isEmpty() || plain(regions[p.region] ?: "").contains(where) || plain(country(p.region)).contains(where)) into.add(p)
            }
        }
        return (exact + first + rest).take(MOST).map { p ->
            val region = said(regions[p.region])
            Weather.City(p.name, listOf(region.takeIf { it != p.name }, country(p.region)).filter { !it.isNullOrEmpty() }.joinToString(", "), p.lat, p.lon)
        }
    }

    /**
     * Ciudad en la que se está (a menos de 40 km), con su región en [Weather.City.region]. Cuenta la distancia
     * al centro y el tamaño: en las afueras de una ciudad suele quedar más cerca el centro de un pueblo vecino.
     * En el pueblo mismo sale el pueblo. El kilómetro de más es el margen de una ubicación aproximada.
     */
    fun near(ctx: Context, lat: Double, lon: Double): Weather.City? {
        val regions = HashMap<String, String>(5000)
        val kx = cos(Math.toRadians(lat))
        // Casi todas se descartan por el grado de latitud, sin convertir ningún número.
        val whole = setOf((lat - 0.36).toInt(), (lat + 0.36).toInt())
        var best: Place? = null
        var least = Double.MAX_VALUE
        each(ctx, regions) { l, a, b, c, e ->
            var deg = 0; var i = c; val neg = l[i] == '-'
            if (neg) i++
            while (i < e - 1 && l[i] != '.') deg = deg * 10 + (l[i++] - '0')
            if ((if (neg) -deg else deg) in whole) {
                val p = place(l, a, b, c, e)
                val dx = (p.lon - lon) * kx; val dy = p.lat - lat
                val q = dx * dx + dy * dy
                if (q < 0.36 * 0.36) {
                    val far = (sqrt(q) * 111 + 1) / l.substring(l.lastIndexOf('\t') + 1).toDouble()
                    if (far < least) { least = far; best = p }
                }
            }
        }
        return best?.let { Weather.City(it.name, said(regions[it.region]) ?: country(it.region), it.lat, it.lon) }
    }
}
