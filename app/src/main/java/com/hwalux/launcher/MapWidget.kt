package com.hwalux.launcher

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.RenderNode
import android.graphics.Shader
import android.graphics.Typeface
import android.net.Uri
import android.text.TextPaint
import android.view.MotionEvent
import android.widget.RemoteViews
import java.util.concurrent.Executors
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** El mapa de la zona: solo el mapa en 2 × 2 y, en 4 × 2, con lo que se suele buscar cerca. */
class MapWidget : AppWidgetProvider() {
    override fun onUpdate(ctx: Context, awm: AppWidgetManager, ids: IntArray) {
        // En otros launchers no se descarga nada: solo abre la app de mapas.
        val v = RemoteViews(ctx.packageName, ctx.resources.getIdentifier("map_widget", "layout", "com.hwalux.launcher"))
        v.setOnClickPendingIntent(ctx.resources.getIdentifier("t_root", "id", "com.hwalux.launcher"),
            PendingIntent.getActivity(ctx, 9, Intent(Intent.ACTION_VIEW, Uri.parse("geo:0,0")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE))
        awm.updateAppWidget(ids, v)
    }
}

/**
 * El mapa se pinta una vez, en otro hilo, y queda como imagen: en reposo no cuesta nada. La ubicación es aproximada, así que no hay
 * un punto que diga «estás aquí», sino la zona de un kilómetro alrededor.
 */
class MapView(ctx: Context) : LiveView(ctx) {
    private fun text(weight: Int) = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Typeface.create(Typeface.DEFAULT, weight, false) }
    private val bold = text(600); private val num = text(400)
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
    private val path = Path()
    private val paper = Paper(d)
    private val page = RenderNode("hg-map")

    private class Spot(val box: RectF, val act: () -> Unit)
    private val spots = ArrayList<Spot>()
    private var tx = 0f; private var ty = 0f

    private var scene: MapData.Scene? = null
    private var at: DoubleArray? = null
    private var name = ""
    /** Para qué hueco se cargó [scene], en kilómetros. */
    private var wide = 0.0; private var high = 0.0
    private var pic: Bitmap? = null
    private var picKey = ""
    private var state = WAIT
    private var asked = 0
    private var freshAt = 0L
    private var demo = false

    init {
        paper.dress(resources)
        contentDescription = L("Mapa de tu zona", "Map of your area")
        setOnClickListener { val s = spots.firstOrNull { it.box.contains(tx, ty) }; if (s != null) s.act() else if (state == OFFLINE) load(0L) else open("") }
    }
    @android.annotation.SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean { tx = e.x; ty = e.y; return super.onTouchEvent(e) }
    /** Se vuelve a escribir al dibujar. Hasta entonces se queda la imagen de antes: borrada ya, con el cajón delante el widget desaparecía. */
    private fun redraw() { wroteW = 0; invalidate() }

    // ---------------- Datos ----------------

    private var seen = false
    private val refresh = Runnable { if (seen) fetch() }
    private fun load(wait: Long) { removeCallbacks(refresh); postDelayed(refresh, wait) }
    override fun onVisibilityAggregated(isVisible: Boolean) {
        super.onVisibilityAggregated(isVisible)
        if (isVisible == seen) return
        seen = isVisible
        // Con mapa ya puesto no hay prisa: que la vuelta al escritorio acabe antes.
        if (isVisible) load(if (pic == null) 60L else 1800L) else removeCallbacks(refresh)
    }
    /** Al volver de dar el permiso. */
    override fun onWindowFocusChanged(has: Boolean) { super.onWindowFocusChanged(has); if (has && seen && state == ASK && Weather.hasPermission(context)) load(0L) }
    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) { super.onSizeChanged(w, h, ow, oh); if (demo) draw() else if (seen) load(250L) }
    override fun onConfigurationChanged(c: Configuration) { super.onConfigurationChanged(c); paper.dress(resources); redraw(); draw() }

    /** El sitio del mapa dentro de la tarjeta. */
    private val hole = RectF()
    private fun lay(): Float {
        val w = width.toFloat(); val h = height.toFloat()
        val u = (if (w > h * 1.35f) min(h / 150f, w / 318f) else if (w >= 230f * d && h >= 230f * d) w / 318f else min(w, h) / 150f)
        when { w > h * 1.35f -> hole.set(0f, 0f, w - 126f * u, h); w >= 230f * d && h >= 230f * d -> hole.set(0f, 0f, w, h - 66f * u); else -> hole.set(0f, 0f, w, h) }
        return u
    }

    private fun fetch() {
        if (demo || width == 0 || height == 0) return
        lay()
        val short = min(hole.width(), hole.height()); val w = KM * hole.width() / short; val h = KM * hole.height() / short
        val fits = scene?.partial == false && Math.abs(w - wide) < 0.05 && Math.abs(h - high) < 0.05
        val now = android.os.SystemClock.elapsedRealtime()
        if (fits && now - freshAt < FRESH_MS) { draw(); return }
        val id = ++asked; val app = context.applicationContext; val was = at
        work.execute {
            fun put(p: DoubleArray, s: MapData.Scene?) {
                val n = Weather.spotName(app, p)
                post { if (id == asked) { if (s != null) { scene = s; at = p; name = n; wide = w; high = h; state = READY; draw() } else if (scene == null) { state = OFFLINE; redraw() } } }
            }
            val last = Weather.lastSpot(app)
            // Primero lo que ya se sabe; después, si el teléfono está en otra zona, la nueva.
            if (last != null && !(fits && last.contentEquals(was))) put(last, MapData.load(app, last[0], last[1], w, h))
            val here = Weather.spot(app)
            val shown = last ?: was
            if (here != null && !here.contentEquals(shown)) put(here, MapData.load(app, here[0], here[1], w, h))
            post { if (id == asked) { freshAt = android.os.SystemClock.elapsedRealtime(); if (here == null && last == null) { state = ASK; scene = null; pic = null; redraw() } } }
        }
    }

    /** Pinta el mapa en otro hilo y lo cambia cuando está. */
    private fun draw() {
        val s = scene ?: return
        if (width == 0 || height == 0) return
        val u = lay(); val w = hole.width().roundToInt(); val h = hole.height().roundToInt()
        val key = "${System.identityHashCode(s)} $w $h ${paper.night} ${WidgetTint.rev}"
        if (key == picKey && pic != null) return
        val night = paper.night; val here = name; val ink = paper.sub
        if (demo) { pic = plot(s, w, h, u, night, here, ink); picKey = key; redraw(); return }
        work.execute { val b = try { plot(s, w, h, u, night, here, ink) } catch (_: Throwable) { null }; if (b != null) { b.prepareToDraw(); post { if (s === scene) { pic = b; picKey = key; redraw() } } } }
    }

    private fun plot(s: MapData.Scene, w: Int, h: Int, u: Float, night: Boolean, here: String, ink: Int): Bitmap {
        val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888); val c = Canvas(b)
        c.drawColor(if (night) 0xFF1A1C27.toInt() else 0xFFE5E8F1.toInt())
        val k = min(w, h) / (KM * s.km).toFloat(); val tone = WidgetTint.now
        val f = Paint(Paint.ANTI_ALIAS_FLAG)
        val l = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
        c.save(); c.translate(w / 2f, h / 2f); c.scale(k, k)
        f.color = if (night) 0xFF1F352F.toInt() else 0xFFC6E6CB.toInt(); c.drawPath(s.green, f)
        val water = if (night) 0xFF22386B.toInt() else 0xFFA9CBFF.toInt()
        f.color = water; c.drawPath(s.water, f)
        fun road(p: Path, wide: Float, color: Int) { l.strokeWidth = wide * u / k; l.color = color; c.drawPath(p, l) }
        road(s.streams, 1.4f, water)
        road(s.small, 1.15f, if (night) 0xFF2F3345.toInt() else Color.WHITE)
        road(s.rail, 0.7f, if (night) 0xFF4A4F66.toInt() else 0xFFC3C7D6.toInt())
        // Primero todos los bordes y luego los rellenos: los cruces quedan abiertos.
        val rim = if (night) 0xFF1A1C27.toInt() else 0xFFCDD2E3.toInt()
        road(s.mid, 3.4f, rim); road(s.main, 4.6f, rim); road(s.fast, 4.6f, if (night) 0xFF1A1C27.toInt() else WidgetTint.blend(Color.WHITE, tone.day.ink, 0.52f))
        road(s.mid, 2.3f, if (night) 0xFF43485F.toInt() else Color.WHITE)
        road(s.main, 3.3f, if (night) 0xFF565C7C.toInt() else Color.WHITE)
        road(s.fast, 3.4f, if (night) WidgetTint.blend(0xFF1A1C27.toInt(), tone.night.ink, 0.62f) else WidgetTint.blend(Color.WHITE, tone.day.ink, 0.29f))
        c.restore()
        // Nombres de barrios: los más importantes, sin pisarse ni meterse bajo lo que va encima.
        val t = text(600); t.textAlign = Paint.Align.CENTER; t.textSize = 8.2f * u
        val taken = ArrayList<RectF>(); taken.add(RectF(0f, h - 40f * u, w.toFloat(), h.toFloat())); 
        for (n in s.names.sortedBy { it.rank }) {
            if (taken.size >= 1 + (if (w > h * 1.2f) 5 else 3)) break
            if (n.text.isEmpty() || n.text.equals(here, true) || n.text.length > 24) continue
            val x = w / 2f + n.x * k; val y = h / 2f + n.y * k; val half = t.measureText(n.text) / 2f + 4f * u
            val box = RectF(x - half, y - 8f * u, x + half, y + 8f * u)
            if (box.left < 0f || box.right > w || box.top < 4f * u || taken.any { RectF.intersects(it, box) }) continue
            taken.add(box)
            t.style = Paint.Style.STROKE; t.strokeWidth = 2.4f * u; t.strokeJoin = Paint.Join.ROUND; t.color = if (night) 0xCC1A1C27.toInt() else 0xD9E5E8F1.toInt()
            c.drawText(n.text, x, y + 3f * u, t)
            t.style = Paint.Style.FILL; t.color = ink; c.drawText(n.text, x, y + 3f * u, t)
        }
        return b
    }

    /** Para el selector. */
    internal fun sample() { demo = true; scene = MapData.sample(); name = L("Tu zona", "Your area"); state = READY; draw() }

    // ---------------- Lo que se toca ----------------

    /** Abre la app de mapas en la zona, o buscando [what] cerca. */
    private fun open(what: String) {
        val p = at ?: doubleArrayOf(0.0, 0.0)
        val geo = "geo:${p[0]},${p[1]}" + if (what.isEmpty()) "?z=14" else "?q=" + Uri.encode(what)
        val i = Intent(Intent.ACTION_VIEW, Uri.parse(geo)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        try {
            val pm = context.packageManager
            // La que el usuario haya puesto por defecto; si no hay, una de mapas de verdad: muchas otras apps dicen abrir sitios.
            val set = pm.resolveActivity(i, 0)?.activityInfo?.packageName
            val can = pm.queryIntentActivities(i, 0).map { it.activityInfo.packageName }
            if (set == null || set !in can) MAPS.firstOrNull { it in can }?.let { i.setPackage(it) }
            context.startActivity(i)
        } catch (_: Throwable) { android.widget.Toast.makeText(context, L("No hay una app de mapas", "No maps app found"), android.widget.Toast.LENGTH_SHORT).show() }
    }

    override fun step(dt: Float) = false

    // ---------------- Dibujo ----------------

    private var wroteW = 0; private var wroteH = 0; private var wroteCorner = 0f
    override fun paint(c: Canvas, soft: Shader) {
        val w = width.toFloat(); val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        if (!c.isHardwareAccelerated) { write(c, w, h); return }
        if (wroteW != width || wroteH != height || wroteCorner != corner || !page.hasDisplayList()) {
            wroteW = width; wroteH = height; wroteCorner = corner
            page.setPosition(0, 0, width, height); page.setUseCompositingLayer(true, null)
            val r = page.beginRecording(); try { write(r, w, h) } finally { page.endRecording() }
        }
        page.translationX = atX.roundToInt() - atX; page.translationY = atY.roundToInt() - atY
        c.drawRenderNode(page)
    }

    private fun mid(p: Paint) = -(p.ascent() + p.descent()) / 2f
    private fun put(c: Canvas, p: TextPaint, s: String, x: Float, y: Float, size: Float, color: Int, room: Float, align: Paint.Align = Paint.Align.LEFT) {
        p.textAlign = align; p.textSize = size; p.color = color
        val need = p.measureText(s); if (need > room) p.textSize = size * room / need
        c.drawText(s, x, y + mid(p), p)
    }

    private fun write(c: Canvas, w: Float, h: Float) {
        spots.clear()
        val u = lay()
        paper.sheet(c, w, h)
        val b = pic
        if (b == null) { empty(c, w, h, u); paper.edge(c, w, h, corner); return }
        c.drawBitmap(b, null, hole, null)
        if (demo || !Weather.manual(context)) {
            // La zona, no el punto: con la ubicación aproximada, un punto exacto mentiría.
            val r = min(hole.width(), hole.height()) / KM.toFloat()
            fill.color = paper.accent and 0xFFFFFF or 0x26000000; c.drawCircle(hole.centerX(), hole.centerY(), r, fill)
            line.color = paper.accent and 0xFFFFFF or 0x8C000000.toInt(); line.strokeWidth = 1.3f * u; c.drawCircle(hole.centerX(), hole.centerY(), r, line)
        } else pin(c, hole.centerX(), hole.centerY(), u)

        // El nombre, sobre un velo que sale del color de la tarjeta.
        val low = if (paper.night) 0x161821 else 0xF5F6FC; val from = hole.bottom - 58f * u
        fill.color = -1; fill.shader = LinearGradient(0f, from, 0f, hole.bottom, intArrayOf(low, low or 0xD9000000.toInt(), low or 0xF5000000.toInt()), floatArrayOf(0f, 0.62f, 1f), Shader.TileMode.CLAMP)
        c.drawRect(hole.left, from, hole.right, hole.bottom, fill); fill.shader = null
        val room = hole.width() - 26f * u
        put(c, bold, name.ifEmpty { L("Tu zona", "Your area") }, hole.left + 14f * u, hole.bottom - 25f * u, 15f * u, paper.ink, room)
        put(c, num, MapData.CREDIT, hole.left + 14f * u, hole.bottom - 10.5f * u, 6.6f * u, paper.sub, room)

        if (hole.right < w - 1f) {
            line.color = paper.hair; line.strokeWidth = d; c.drawLine(hole.right, 0f, hole.right, h, line)
            val l = hole.right + 11f * u; val r = w - 11f * u
            put(c, bold, L("Cerca", "Nearby"), l + 4f * u, 24f * u, 14f * u, paper.ink, r - l - 8f * u)
            for (i in 0..3) near(c, i, l + (r - l) * (0.25f + 0.5f * (i % 2)), h - (if (i < 2) 80f else 31f) * u, u, 26f * u, 24.5f * u)
        } else if (hole.bottom < h - 1f) for (i in 0..3) near(c, i, w * (0.125f + 0.25f * i), (hole.bottom + h) / 2f - 1f * u, u, w / 8f, 32f * u)
        paper.edge(c, w, h, corner)
    }
    /** Una cosa que buscar cerca: su dibujo en un círculo y, debajo, el nombre. */
    private fun near(c: Canvas, i: Int, x: Float, y: Float, u: Float, hw: Float, hh: Float) {
        val cy = y - 6f * u
        fill.color = paper.well; c.drawCircle(x, cy, 15f * u, fill)
        line.color = paper.accent; line.strokeWidth = 1.9f * u; fill.color = paper.accent
        path.reset()
        when (i) {
            0 -> { // Cubiertos.
                path.moveTo(x - 6f * u, cy - 7f * u); path.lineTo(x - 6f * u, cy - 3f * u); path.quadTo(x - 6f * u, cy, x - 3.5f * u, cy); path.quadTo(x - 1f * u, cy, x - 1f * u, cy - 3f * u); path.lineTo(x - 1f * u, cy - 7f * u)
                path.moveTo(x - 3.5f * u, cy - 7f * u); path.lineTo(x - 3.5f * u, cy + 7.5f * u)
                path.moveTo(x + 5f * u, cy + 7.5f * u); path.lineTo(x + 5f * u, cy - 7f * u); path.quadTo(x + 1.8f * u, cy - 5f * u, x + 1.8f * u, cy + 1f * u); path.lineTo(x + 5f * u, cy + 1f * u)
            }
            1 -> { // Surtidor.
                path.addRoundRect(x - 6.5f * u, cy - 7f * u, x + 2f * u, cy + 7f * u, 1.8f * u, 1.8f * u, Path.Direction.CW)
                path.moveTo(x - 4f * u, cy - 2.2f * u); path.lineTo(x - 0.5f * u, cy - 2.2f * u)
                path.moveTo(x + 2f * u, cy + 0.5f * u); path.quadTo(x + 4.4f * u, cy + 0.5f * u, x + 4.4f * u, cy + 3f * u); path.quadTo(x + 4.4f * u, cy + 5.4f * u, x + 6f * u, cy + 5.2f * u); path.quadTo(x + 7.2f * u, cy + 5f * u, x + 7.2f * u, cy + 3.4f * u)
                path.lineTo(x + 7.2f * u, cy - 2.6f * u); path.lineTo(x + 4.6f * u, cy - 5.6f * u)
            }
            2 -> { // Taza.
                path.moveTo(x - 6.5f * u, cy - 3f * u); path.lineTo(x + 4f * u, cy - 3f * u); path.lineTo(x + 4f * u, cy + 2.5f * u); path.quadTo(x + 4f * u, cy + 6.5f * u, x, cy + 6.5f * u); path.lineTo(x - 2.5f * u, cy + 6.5f * u); path.quadTo(x - 6.5f * u, cy + 6.5f * u, x - 6.5f * u, cy + 2.5f * u); path.close()
                path.moveTo(x + 4f * u, cy - 1.4f * u); path.cubicTo(x + 9f * u, cy - 2.4f * u, x + 9f * u, cy + 4f * u, x + 3.6f * u, cy + 3.4f * u)
                path.moveTo(x - 3.2f * u, cy - 7.6f * u); path.lineTo(x - 3.2f * u, cy - 6.2f * u); path.moveTo(x + 0.6f * u, cy - 7.6f * u); path.lineTo(x + 0.6f * u, cy - 6.2f * u)
            }
            else -> { // Cruz.
                val a = 2.6f * u; val z = 7f * u
                path.moveTo(x - a, cy - z); path.lineTo(x + a, cy - z); path.lineTo(x + a, cy - a); path.lineTo(x + z, cy - a); path.lineTo(x + z, cy + a); path.lineTo(x + a, cy + a); path.lineTo(x + a, cy + z)
                path.lineTo(x - a, cy + z); path.lineTo(x - a, cy + a); path.lineTo(x - z, cy + a); path.lineTo(x - z, cy - a); path.lineTo(x - a, cy - a); path.close()
            }
        }
        c.drawPath(path, line)
        val s = NEAR[i]
        put(c, num, L(s.first, s.second), x, cy + 22f * u, 9.6f * u, paper.sub, hw * 2f - 3f * u, Paint.Align.CENTER)
        spots.add(Spot(RectF(x - hw, y - hh, x + hw, y + hh)) { open(L(s.first, s.second)) })
    }

    private fun pin(c: Canvas, x: Float, y: Float, u: Float) {
        fill.color = Color.WHITE; c.drawCircle(x, y, 7f * u, fill)
        fill.color = -1; fill.shader = LinearGradient(x, y - 5f * u, x, y + 5f * u, paper.deepA, paper.deepB, Shader.TileMode.CLAMP); c.drawCircle(x, y, 5f * u, fill); fill.shader = null
    }

    /** Aún sin mapa: buscándolo, sin conexión o sin saber qué zona enseñar. */
    private fun empty(c: Canvas, w: Float, h: Float, u: Float) {
        val x = w / 2f; val room = w - 28f * u
        when (state) {
            WAIT -> put(c, num, L("Buscando tu zona…", "Finding your area…"), x, h / 2f, 13f * u, paper.sub, room, Paint.Align.CENTER)
            OFFLINE -> {
                put(c, bold, L("Sin conexión", "No connection"), x, h / 2f - 10f * u, 15f * u, paper.ink, room, Paint.Align.CENTER)
                put(c, num, L("Toca para reintentar", "Tap to try again"), x, h / 2f + 11f * u, 12f * u, paper.sub, room, Paint.Align.CENTER)
            }
            else -> {
                put(c, bold, L("El mapa de tu zona", "A map of your area"), x, h / 2f - 32f * u, 14f * u, paper.ink, room, Paint.Align.CENTER)
                put(c, num, L("Con tu ubicación aproximada", "Uses approximate location"), x, h / 2f - 13f * u, 11f * u, paper.sub, room, Paint.Align.CENTER)
                val s = L("Mostrar mi zona", "Show my area"); bold.textSize = 12.5f * u
                val pw = min(bold.measureText(s) + 28f * u, room); val y = h / 2f + 8f * u
                fill.color = -1; fill.shader = LinearGradient(x - pw / 2f, y, x + pw / 2f, y + 29f * u, paper.deepA, paper.deepB, Shader.TileMode.CLAMP)
                c.drawRoundRect(x - pw / 2f, y, x + pw / 2f, y + 29f * u, 14.5f * u, 14.5f * u, fill); fill.shader = null
                put(c, bold, s, x, y + 14.5f * u, 12.5f * u, Color.WHITE, pw - 16f * u, Paint.Align.CENTER)
                spots.add(Spot(RectF(0f, 0f, w, h)) { HomeActivity.current?.askPlace() })
            }
        }
    }

    private companion object {
        /** Lo que se ve del lado corto, en kilómetros. */
        const val KM = 3.0
        const val WAIT = 0; const val READY = 1; const val OFFLINE = 2; const val ASK = 3
        const val FRESH_MS = 20 * 60 * 1000L
        val NEAR = listOf("Comida" to "Food", "Gasolina" to "Gas", "Café" to "Coffee", "Farmacia" to "Pharmacy")
        val MAPS = listOf("com.google.android.apps.maps", "com.huawei.maps.app", "app.organicmaps", "com.here.app.maps", "com.waze")
        /** Uno solo para todos: dos mapas a la vez pedirían los mismos trozos dos veces. */
        val work = Executors.newSingleThreadExecutor { r -> Thread(r, "hwalux-mapa").apply { isDaemon = true; priority = Thread.MIN_PRIORITY } }
    }
}
