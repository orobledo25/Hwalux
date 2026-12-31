package com.hwalux.launcher

import android.app.Notification
import android.app.PendingIntent
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.Drawable
import android.graphics.drawable.Icon
import android.service.notification.StatusBarNotification

/**
 * El tiempo que corre en un aviso: un temporizador, una llamada. La app lo publica una sola vez y quien lo enseña lo cuenta.
 * [at]: la hora a la que acaba ([down]) o empezó. [still]: parado en ese tiempo, o -1. [over]: el temporizador ya terminó y está avisando.
 */
class Ticking(val at: Long, val down: Boolean, val still: Long, val over: Boolean) {
    fun ms(): Long = if (still >= 0L) still else (if (down) at - System.currentTimeMillis() else System.currentTimeMillis() - at).coerceAtLeast(0L)
    /** Lo que falta para que cambie el segundo; 0 si ya no va a cambiar. */
    fun next(): Long { if (still >= 0L) return 0L; val m = ms(); return if (!down) 1000L - m % 1000L else if (m <= 0L) 0L else m % 1000L + 1L }
    private var said = -1L
    private var words = ""
    fun text(): String {
        val s = ms() / 1000L
        if (s != said) { said = s; words = if (s >= 3600L) "%d:%02d:%02d".format(s / 3600L, s / 60L % 60L, s % 60L) else "%d:%02d".format(s / 60L, s % 60L) }
        return words
    }
    /** Lo que se ve de él, para saber si un aviso nuevo dice otra cosa. */
    val mark: Any get() = listOf(at, down, still, over)

    companion object {
        /** Por debajo de esto no es una hora, sino un rato: el reloj de Huawei pone en «when» los milisegundos que quedaban al publicarlo. */
        private const val HOUR_FROM = 100_000_000_000L
        private const val CAP = "notification.live.capsule"
        /** Lo que Huawei suma al tiempo de su píldora. */
        private const val CAP_MORE = 100L

        /** En pausa, el reloj de Huawei escribe el tiempo en el título: ya se enseña aparte, y saldría dos veces. */
        fun name(title: String) = if (TIME.matches(title)) "" else title
        private val TIME = Regex("[0-9]{1,2}(:[0-9]{2}){1,2}")

        fun of(n: StatusBarNotification): Ticking? = try { read(n) } catch (_: Throwable) { null }

        @Suppress("DEPRECATION")
        private fun read(n: StatusBarNotification): Ticking? {
            val x = n.notification ?: return null; val e = x.extras ?: return null
            val down = e.getBoolean(Notification.EXTRA_CHRONOMETER_COUNT_DOWN); val w = x.`when`
            // Los datos de la píldora de Huawei llegan aunque la «info actualizada» esté apagada, y son los únicos que dicen si está en pausa.
            val cap = e.getBundle(CAP)
            if (cap != null && (cap.get(CAP + "Type") as? Number)?.toInt() == 2) {
                val left = (cap.get(CAP + "Time") as? Number)?.toLong() ?: -1L
                if (left == 0L && !down) return Ticking(0L, true, 0L, true)
                if (left > 0L && cap.getBoolean(CAP + "Pause")) return Ticking(0L, down || cap.getBoolean(CAP + "Countdown"), (left - CAP_MORE).coerceAtLeast(0L), false)
            }
            if (!e.getBoolean(Notification.EXTRA_SHOW_CHRONOMETER) || w <= 0L) return null
            return Ticking(if (w >= HOUR_FROM) w else if (down) n.postTime + w else n.postTime - w, down, -1L, false)
        }
    }
}

/**
 * Algo en marcha, para la cápsula de la cámara: un temporizador, una descarga o una ruta. [far]: lo que se lee junto a la cámara si no es un
 * tiempo (el porcentaje, los metros hasta el giro). [part]: lo que lleva hecho, de 0 a 1. [more]: la segunda línea de la tarjeta.
 */
internal class Clock(val kind: Int, val pkg: String, val label: String, val tick: Ticking, val tone: Int, var open: PendingIntent?, var acts: List<Notification.Action>,
                     val far: String = "", val more: String = "", val part: Float = 0f, var face: Icon? = null) {
    val paused: Boolean get() = kind == TIMER && tick.still >= 0L && !tick.over
    val over: Boolean get() = kind == TIMER && tick.over
    fun text(): String = if (kind == TIMER || kind == FILM) tick.text() else far
    /** Lo que se ve de él: una descarga se vuelve a publicar muchas veces sin que cambie nada. */
    val mark: Any = listOf(kind, label, tick.mark, far, more, acts.map { it.title.toString() })

    private var drawn: Bitmap? = null
    private var tried = false
    /** La flecha del próximo giro, o el icono de la app que descarga. */
    fun picture(ctx: Context): Bitmap? {
        if (!tried) { tried = true; drawn = try { if (kind == LOAD) icons.getOrPut(pkg) { flat(ctx.packageManager.getApplicationIcon(pkg)) } else face?.loadDrawable(ctx)?.let { flat(it) } } catch (_: Throwable) { null } }
        return drawn
    }
    private fun flat(p: Drawable): Bitmap = Bitmap.createBitmap(PIC, PIC, Bitmap.Config.ARGB_8888).also { p.setBounds(0, 0, PIC, PIC); p.draw(Canvas(it)) }
    /** El mismo aviso, publicado otra vez sin cambios a la vista: solo se renuevan sus órdenes. */
    fun renew(c: Clock) { open = c.open; acts = c.acts }

    companion object {
        const val TIMER = 0; const val LOAD = 1; const val ROUTE = 2; const val FILM = 3
        private const val PIC = 144
        private val icons = HashMap<String, Bitmap>()
    }
}

/** Lo que hay en marcha ahora, según los avisos. Solo en memoria, y solo en el hilo principal. */
internal object Clocks {
    private val all = LinkedHashMap<String, Clock>()
    var listener: Runnable? = null
    /**
     * Uno de cada clase, sin contar los de la app que está delante ([front]). De los temporizadores, el que ya terminó; si no, el que antes
     * acaba, y los que están en pausa al final. De las descargas, la que empezó primero.
     */
    fun first(kind: Int, front: String?): Clock? {
        var best: Clock? = null; var least = Long.MAX_VALUE
        for (c in all.values) {
            if (c.kind != kind || c.pkg == front) continue
            val w = if (kind != Clock.TIMER) 0L else if (c.over) -1L else if (c.paused) Long.MAX_VALUE else c.tick.at
            if (best == null || w < least) { best = c; least = w }
        }
        return best
    }

    fun put(n: StatusBarNotification) {
        // Petal Maps no marca su ruta como «en curso»: solo como servicio en primer plano.
        val c = if (n.isOngoing || (n.notification?.flags ?: 0) and Notification.FLAG_FOREGROUND_SERVICE != 0) try { of(n) } catch (_: Throwable) { null } else null
        if (c == null) { drop(n.key); return }
        val was = all[n.key]
        if (was != null && was.mark == c.mark) { was.renew(c); return }
        all[n.key] = c; listener?.run()
    }
    fun drop(key: String) { if (all.remove(key) != null) listener?.run() }
    fun clear() { if (all.isNotEmpty()) { all.clear(); listener?.run() } }

    private fun of(n: StatusBarNotification): Clock? {
        val x = n.notification ?: return null; val e = x.extras ?: return null
        if (LockNotices.isOngoingCall(x)) return null
        fun said(k: String) = e.getCharSequence(k)?.toString()?.trim().orEmpty()
        val title = said(Notification.EXTRA_TITLE); val text = said(Notification.EXTRA_TEXT); val sub = said(Notification.EXTRA_SUB_TEXT)
        val acts = x.actions.orEmpty().filter { it.actionIntent != null && !it.title.isNullOrBlank() && it.remoteInputs.isNullOrEmpty() }.take(3)
        val whole = x.flags and Notification.FLAG_GROUP_SUMMARY == 0
        if (whole && (x.category == Notification.CATEGORY_NAVIGATION || n.packageName == PETAL && x.channelId == PETAL_ROUTE)) {
            // Cada app lo escribe a su manera: la distancia al giro suele abrir el título, y lo que queda de viaje va aparte.
            val inTitle = FAR.find(title); val inText = if (inTitle == null) FAR.find(text) else null
            val trip = listOf(sub, text, title).firstNotNullOfOrNull { TRIP.find(it)?.value }.orEmpty()
            val far = said(SHORT).ifEmpty { (inTitle ?: inText)?.groupValues?.get(1) ?: trip }.ifEmpty { L("En ruta", "On route") }
            val rest = if (inTitle != null) title.substring(inTitle.range.last + 1).trim() else title
            val mute = n.packageName == PETAL && title.isEmpty() && sub.isEmpty()
            val label = if (mute) "Petal Maps" else rest.ifEmpty { text }.ifEmpty { L("Navegando", "Navigating") }
            // Primero lo corto (minutos y kilómetros): es lo que tiene que caber.
            val more = if (mute) L("No comparte la calle ni la llegada", "It doesn’t share the street or arrival") else listOf(sub, text).filter { it.isNotEmpty() && it != label }.distinct().joinToString(" · ")
            return Clock(Clock.ROUTE, n.packageName, label, STILL, ROUTE_TONE, x.contentIntent, acts, far, more, 0f, x.getLargeIcon())
        }
        val t = Ticking.of(n)
        if (t != null && t.down) {
            val label = if (t.over) text.ifEmpty { title } else Ticking.name(title).ifEmpty { text }
            return Clock(Clock.TIMER, n.packageName, label.ifEmpty { L("Temporizador", "Timer") }, t, TONE, x.contentIntent, acts)
        }
        val max = e.getInt(Notification.EXTRA_PROGRESS_MAX); val done = e.getInt(Notification.EXTRA_PROGRESS)
        // Sin saber cuánto falta no hay nada que enseñar, y muchas apps ponen una barra así solo por estar despiertas.
        if (counts(n.packageName, x.category, e)) return null
        if (!whole || max <= 0 || done >= max || done < 0 || e.getBoolean(Notification.EXTRA_PROGRESS_INDETERMINATE)) return null
        val pct = (done * 100L / max).toInt()
        val label = title.ifEmpty { text }.ifEmpty { L("Descarga", "Download") }
        return Clock(Clock.LOAD, n.packageName, label, STILL, LOAD_TONE, x.contentIntent, acts, "$pct%", listOf(text, sub).firstOrNull { it.isNotEmpty() && it != label && it != "$pct%" && it != "$pct %" }.orEmpty(), pct / 100f)
    }
    /** Petal Maps solo dice «Navegando…», sin categoría, distancia ni calle: se enseña que hay una ruta y se vuelve a ella con un toque. */
    private const val PETAL = "com.huawei.maps.app"
    private const val PETAL_ROUTE = "10000"
    private val STILL = Ticking(0L, false, 0L, false)
    private val TONE = 0xFF6E6BFF.toInt()
    /**
     * Una barra que avanza no siempre es una descarga: Salud enseña así los pasos del día, y salía en la cápsula como si bajara algo hasta
     * que se cumplía la meta.
     */
    private fun counts(pkg: String, kind: String?, e: android.os.Bundle): Boolean =
        kind == Notification.CATEGORY_WORKOUT || kind == Notification.CATEGORY_STOPWATCH || kind == Notification.CATEGORY_TRANSPORT || BODY.containsMatchIn(pkg) ||
            listOf(Notification.EXTRA_TITLE, Notification.EXTRA_TEXT, Notification.EXTRA_SUB_TEXT).any { k -> e.getCharSequence(k)?.let { STEPS.containsMatchIn(it) } == true }
    private val BODY = Regex("health|fitness|pedomet|step_?(count|track)|strava|runkeeper|runtastic", RegexOption.IGNORE_CASE)
    private val STEPS = Regex("\\b(pasos|steps|passos|schritte|kcal)\\b|步", RegexOption.IGNORE_CASE)
    private val LOAD_TONE = 0xFF4A9BFF.toInt()
    private val ROUTE_TONE = 0xFF2AA9B8.toInt()
    /** Notification.EXTRA_SHORT_CRITICAL_TEXT, de Android 16: lo que la app quiere que se lea en una píldora. */
    private const val SHORT = "android.shortCriticalText"
    private val FAR = Regex("^\\s*(?:en|in|a)?\\s*(\\d+(?:[.,]\\d+)?\\s?(?:km|m|mi|ft|yd|pies|metros?|millas?))\\b\\s*[·•:,–—-]*\\s*", RegexOption.IGNORE_CASE)
    private val TRIP = Regex("\\d+\\s?h(?:\\s?\\d+\\s?min)?\\b|\\d+\\s?min\\b")
}
