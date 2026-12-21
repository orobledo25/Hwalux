package com.hwalux.launcher

import java.text.SimpleDateFormat
import java.util.Locale

/**
 * Idioma de la app: español si el teléfono (o la app, desde el idioma por app de Android) está
 * en español; inglés en cualquier otro caso. Se lee cada vez (es solo mirar el idioma actual),
 * así que un cambio de idioma se ve en cuanto se vuelve a dibujar.
 */
object Lang {
    val es: Boolean get() = Locale.getDefault().language == "es"

    /** Fecha completa: «jueves 18 de diciembre» / «Thursday, December 18». */
    fun longDate(): SimpleDateFormat =
        if (es) SimpleDateFormat("EEEE d 'de' MMMM", Locale.getDefault()) else SimpleDateFormat("EEEE, MMMM d", Locale.ENGLISH)

    /** La hora como la tenga puesta el teléfono: 24 horas o 12, siempre con dos cifras para que el reloj no cambie de ancho. */
    fun hours(ctx: android.content.Context) = if (android.text.format.DateFormat.is24HourFormat(ctx)) "HH" else "hh"

    /** El día y nada más: «19 sáb» / «Sat 19». */
    fun day(): SimpleDateFormat = if (es) SimpleDateFormat("d EEE", Locale.getDefault()) else SimpleDateFormat("EEE d", Locale.ENGLISH)

    /** Fecha corta: «jue 18 de dic» / «Thu, Dec 18». */
    fun shortDate(): SimpleDateFormat =
        if (es) SimpleDateFormat("EEE d 'de' MMM", Locale.getDefault()) else SimpleDateFormat("EEE, MMM d", Locale.ENGLISH)
}

/** Texto visible en español y en inglés, lado a lado. */
fun L(es: String, en: String): String = if (Lang.es) es else en
