package com.hwalux.launcher

import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * La otra fuente del clima: Open-Meteo (api.open-meteo.com). Elige para cada zona el modelo que mejor la conoce, y en mañanas frías
 * de cielo raso se acerca más que MET Norway, que se queda varios grados por encima. Gratis para apps sin anuncios ni suscripciones,
 * sin cuenta ni clave, con atribución (CC BY 4.0). Solo se usa si la persona la elige: es enviar su zona a otro sitio, y sus límites
 * de uso cuentan también por aplicación.
 */
internal object OpenMeteo {
    fun url(lat: String, lon: String) = "https://api.open-meteo.com/v1/forecast?latitude=$lat&longitude=$lon" +
        "&hourly=temperature_2m,weather_code,is_day&timeformat=unixtime&past_hours=24&forecast_hours=60"

    /** Su respuesta, con la forma de la de MET Norway: así lo demás no distingue una de otra. Null si no trae nada que valga. */
    fun asMet(body: String): String? {
        val h = JSONObject(body).getJSONObject("hourly")
        val at = h.getJSONArray("time"); val temp = h.getJSONArray("temperature_2m"); val code = h.getJSONArray("weather_code"); val day = h.getJSONArray("is_day")
        val fmt = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }
        val series = JSONArray()
        for (i in 0 until at.length()) {
            // Donde un modelo no llega, deja huecos.
            if (temp.isNull(i) || code.isNull(i)) continue
            val data = JSONObject()
                .put("instant", JSONObject().put("details", JSONObject().put("air_temperature", temp.getDouble(i))))
                .put("next_1_hours", JSONObject().put("summary", JSONObject().put("symbol_code", symbol(code.getInt(i), day.optInt(i, 1) == 1))))
            series.put(JSONObject().put("time", fmt.format(Date(at.getLong(i) * 1000L))).put("data", data))
        }
        if (series.length() == 0) return null
        return JSONObject().put("properties", JSONObject().put("timeseries", series)).toString()
    }

    /** Los códigos de la OMM, con los nombres de MET Norway. */
    fun symbol(code: Int, day: Boolean): String {
        val part = if (day) "_day" else "_night"
        return when (code) {
            0 -> "clearsky$part"
            1 -> "fair$part"
            2 -> "partlycloudy$part"
            45, 48 -> "fog"
            51, 53, 61 -> "lightrain"
            55, 63 -> "rain"
            65 -> "heavyrain"
            56, 66 -> "lightsleet"
            57, 67 -> "sleet"
            71, 77 -> "lightsnow"
            73 -> "snow"
            75 -> "heavysnow"
            80 -> "lightrainshowers$part"
            81 -> "rainshowers$part"
            82 -> "heavyrainshowers$part"
            85 -> "lightsnowshowers$part"
            86 -> "heavysnowshowers$part"
            95 -> "rainandthunder"
            96, 97, 99 -> "heavyrainandthunder"
            else -> "cloudy"
        }
    }
}
