package com.hwalux.launcher

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.CalendarContract
import android.util.Log
import java.time.LocalDate
import java.time.ZoneId
import java.util.concurrent.Executors

/** Los eventos del calendario del teléfono. Se leen solo con permiso, se quedan en memoria y no salen de aquí. */
internal object Agenda {
    /** [from] y [to]: días, contados desde 1970. */
    class Event(val id: Long, val title: String, val begin: Long, val end: Long, val allDay: Boolean, val color: Int, val from: Long, val to: Long)
    /** [marks]: los días con algo, y de qué color. [next]: lo que aún no ha acabado, por orden. [month]: todos los eventos del mes cargado. */
    class Data(val allowed: Boolean, val marks: Map<Long, Int>, val next: List<Event>, val hi: Int?, val lo: Int?, val symbol: String?, val month: List<Event> = emptyList())

    /** 1970-01-01 en días julianos, como los cuenta el calendario de Android. */
    private const val EPOCH = 2440588L
    private const val AHEAD_DAYS = 14L
    private val work = Executors.newSingleThreadExecutor()

    fun allowed(ctx: Context) = ctx.checkSelfPermission(Manifest.permission.READ_CALENDAR) == PackageManager.PERMISSION_GRANTED

    /** Lee lo de [first] a [last] (lo que se ve del mes) y lo que viene. [done] corre en este mismo hilo de trabajo. */
    fun load(ctx: Context, first: LocalDate, last: LocalDate, done: (Data) -> Unit) = work.execute {
        val sky = try { if (Weather.enabled(ctx)) Weather.outlook(ctx) else null } catch (_: Throwable) { null }
        val ok = allowed(ctx)
        val marks = HashMap<Long, Int>(); var next: List<Event> = emptyList(); var month: List<Event> = emptyList()
        if (ok) try {
            val today = LocalDate.now()
            month = read(ctx, first, last)
            for (e in month) for (day in maxOf(e.from, first.toEpochDay())..minOf(e.to, last.toEpochDay())) marks.putIfAbsent(day, e.color)
            next = read(ctx, today, today.plusDays(AHEAD_DAYS))
        } catch (t: Throwable) { Log.w("Hwalux", "Eventos del calendario", t) }
        done(Data(ok, marks, next, sky?.hi, sky?.lo, sky?.now?.symbol, month))
    }

    private fun read(ctx: Context, first: LocalDate, last: LocalDate): List<Event> {
        val zone = ZoneId.systemDefault()
        val uri = CalendarContract.Instances.CONTENT_BY_DAY_URI.buildUpon().let { ContentUris.appendId(it, first.toEpochDay() + EPOCH); ContentUris.appendId(it, last.toEpochDay() + EPOCH); it.build() }
        val cols = arrayOf(CalendarContract.Instances.EVENT_ID, CalendarContract.Instances.TITLE, CalendarContract.Instances.BEGIN, CalendarContract.Instances.END,
            CalendarContract.Instances.ALL_DAY, CalendarContract.Instances.DISPLAY_COLOR, CalendarContract.Instances.START_DAY, CalendarContract.Instances.END_DAY)
        val out = ArrayList<Event>()
        // Los calendarios ocultos y lo que se rechazó no cuentan.
        ctx.contentResolver.query(uri, cols, "${CalendarContract.Instances.VISIBLE} = 1 AND (${CalendarContract.Instances.SELF_ATTENDEE_STATUS} IS NULL OR ${CalendarContract.Instances.SELF_ATTENDEE_STATUS} != ${CalendarContract.Attendees.ATTENDEE_STATUS_DECLINED})", null, null)?.use { c ->
            while (c.moveToNext()) {
                val all = c.getInt(4) != 0
                val from = c.getLong(6) - EPOCH; val to = maxOf(c.getLong(7) - EPOCH, from)
                // Los de todo el día vienen en hora universal: aquí empiezan y acaban a la medianoche de verdad.
                val b = if (all) LocalDate.ofEpochDay(from).atStartOfDay(zone).toInstant().toEpochMilli() else c.getLong(2)
                val e = if (all) LocalDate.ofEpochDay(to + 1).atStartOfDay(zone).toInstant().toEpochMilli() else c.getLong(3)
                out.add(Event(c.getLong(0), c.getString(1)?.trim().orEmpty().ifEmpty { L("Sin título", "No title") }, b, e, all, c.getInt(5) or (0xFF shl 24), from, to))
            }
        }
        out.sortWith(compareBy({ it.from }, { !it.allDay }, { it.begin }))
        return out
    }

    // ---------------- Abrir ----------------

    private const val HUAWEI = "com.huawei.calendar"
    fun app(ctx: Context): Intent? = (ctx.packageManager.getLaunchIntentForPackage(HUAWEI)
        ?: Intent.makeMainSelectorActivity(Intent.ACTION_MAIN, Intent.CATEGORY_APP_CALENDAR).takeIf { it.resolveActivity(ctx.packageManager) != null })
        ?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    /** El de Huawei si sabe hacerlo; si no, el que sepa; y si ninguno, el calendario sin más. */
    private fun go(ctx: Context, i: Intent) {
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val own = Intent(i).setPackage(HUAWEI)
        for (t in listOf(if (own.resolveActivity(ctx.packageManager) != null) own else i, app(ctx))) try { ctx.startActivity(t ?: continue); return } catch (_: Throwable) { }
    }
    fun openDay(ctx: Context, day: LocalDate) {
        val ms = day.atTime(9, 0).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
        go(ctx, Intent(Intent.ACTION_VIEW, ContentUris.appendId(CalendarContract.CONTENT_URI.buildUpon().appendPath("time"), ms).build()))
    }
    fun openEvent(ctx: Context, e: Event) = go(ctx, Intent(Intent.ACTION_VIEW, ContentUris.withAppendedId(CalendarContract.Events.CONTENT_URI, e.id))
        .putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, e.begin).putExtra(CalendarContract.EXTRA_EVENT_END_TIME, e.end))
    fun add(ctx: Context, day: LocalDate? = null) {
        val i = Intent(Intent.ACTION_INSERT, CalendarContract.Events.CONTENT_URI)
        // Si el usuario eligió otro día en el widget, el alta ya parte desde esa fecha.
        if (day != null && day != LocalDate.now()) {
            val z = ZoneId.systemDefault()
            i.putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, day.atTime(9, 0).atZone(z).toInstant().toEpochMilli())
            i.putExtra(CalendarContract.EXTRA_EVENT_END_TIME, day.atTime(10, 0).atZone(z).toInstant().toEpochMilli())
        }
        go(ctx, i)
    }
    val uri: Uri get() = CalendarContract.CONTENT_URI

    /** Para el selector, cuando aún no hay permiso. */
    fun sample(): Data {
        val t = LocalDate.now(); val z = ZoneId.systemDefault()
        fun at(h: Int, m: Int) = t.atTime(h, m).atZone(z).toInstant().toEpochMilli()
        val d = t.toEpochDay()
        fun ev(s: String, a: Long, b: Long, c: Long) = Event(-1L, s, a, b, false, c.toInt(), d, d)
        val list = listOf(
            ev(L("Desayuno en familia", "Family breakfast"), at(8, 0), at(9, 30), 0xFF34C38F),
            ev(L("Reunión", "Meeting"), at(9, 30), at(12, 30), 0xFFFFB020),
            ev(L("Llamada con el equipo", "Team call"), at(13, 0), at(15, 30), 0xFF4F8BFF))
        return Data(true, mapOf(d to 0xFF34C38F.toInt(), d + 1 to 0xFFFFB020.toInt(), d + 3 to 0xFF4F8BFF.toInt(), d - 2 to 0xFF8A5CF6.toInt()), list, 24, 13, "partlycloudy_day", list)
    }
}
