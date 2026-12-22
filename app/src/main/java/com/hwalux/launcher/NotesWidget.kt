package com.hwalux.launcher

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.RenderNode
import android.graphics.Shader
import android.graphics.Typeface
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.text.TextUtils
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.widget.RemoteViews
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** Las notas propias a la vista: la primera en 2 × 2; en 4 × 2 y 4 × 4, además, las siguientes. */
class NotesWidget : AppWidgetProvider() {
    override fun onUpdate(ctx: Context, awm: AppWidgetManager, ids: IntArray) {
        // En otros launchers solo abre Hwalux: las notas se escriben en su escritorio.
        val v = RemoteViews(ctx.packageName, ctx.resources.getIdentifier("notes_widget", "layout", "com.hwalux.launcher"))
        v.setOnClickPendingIntent(ctx.resources.getIdentifier("n_root", "id", "com.hwalux.launcher"),
            PendingIntent.getActivity(ctx, 6, Intent(ctx, HomeActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE))
        awm.updateAppWidget(ids, v)
    }
}

/** Se dibuja solo cuando cambia una nota. Las casillas se marcan aquí mismo; lo demás abre el editor. */
class NotesView(ctx: Context) : LiveView(ctx) {
    private fun text(weight: Int) = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Typeface.create(Typeface.DEFAULT, weight, false) }
    private val title = text(600); private val body = text(400)
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
    private val path = Path()
    private val page = RenderNode("hg-notes")
    private val paper = Paper(d)

    private class Spot(val box: RectF, val act: () -> Unit)
    private val spots = ArrayList<Spot>()
    private var tx = 0f; private var ty = 0f

    private var notes: List<Notes.Note> = emptyList()

    init {
        paper.dress(resources)
        setOnClickListener { spots.firstOrNull { it.box.contains(tx, ty) }?.act?.invoke() ?: edit(notes.firstOrNull()?.id) }
        read()
    }
    private fun edit(id: Long?) { HomeActivity.current?.openNotes(id) }

    @android.annotation.SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean { tx = e.x; ty = e.y; return super.onTouchEvent(e) }

    private fun read() {
        notes = Notes.all(context)
        contentDescription = notes.firstOrNull()?.let { L("Notas: ${it.title}", "Notes: ${it.title}") } ?: L("Notas: toca para escribir", "Notes: tap to write")
        page.discardDisplayList(); invalidate()
    }
    private val changed = Runnable { read() }
    private var listening = false
    override fun onVisibilityAggregated(isVisible: Boolean) {
        super.onVisibilityAggregated(isVisible)
        if (isVisible == listening) return
        listening = isVisible; Notes.watch(changed, isVisible)
        if (isVisible) read()
    }
    override fun onConfigurationChanged(c: Configuration) { super.onConfigurationChanged(c); paper.dress(resources); page.discardDisplayList(); invalidate() }

    /** Para el selector: las suyas o, si aún no hay, unas de ejemplo. */
    internal fun sample() { if (notes.isEmpty()) notes = Notes.sample() }
    internal fun sample(l: List<Notes.Note>) { notes = l }

    override fun step(dt: Float) = false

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

    private fun write(c: Canvas, w: Float, h: Float) {
        spots.clear()
        val first = notes.firstOrNull(); val color = first?.color ?: 0
        val cols = Notes.sheet(color, paper.night)
        paper.sheet(c, w, h, cols[0], cols[1])
        val big = w >= 230f * d && h >= 230f * d; val wide = !big && w > h * 1.35f
        val u = (if (big) w / (318f * d) else if (wide) min(h / (150f * d), w / (318f * d)) else min(w, h) / (150f * d)) * d
        val mark = Notes.mark(color, paper.night)
        val rest = notes.drop(1)
        if (first == null) empty(c, w, h, u, mark)
        else when {
            big -> {
                val n = min(rest.size, 3); val cut = if (n == 0) h else h - (20f + 40f * n) * u
                note(c, first, 20f * u, 18f * u, w - 20f * u, cut - 8f * u, u, 16.5f, 14f, mark, if (n == 0) 46f * u else 0f)
                if (n > 0) { rule(c, 20f * u, cut, w - 20f * u, cut); others(c, rest.take(n), 20f * u, cut + 6f * u, w - 20f * u, u, 40f, 48f * u) }
            }
            wide && rest.isNotEmpty() -> {
                val cut = w * 0.56f
                note(c, first, 18f * u, 16f * u, cut - 12f * u, h - 12f * u, u, 15f, 12.5f, mark, 0f)
                rule(c, cut, 18f * u, cut, h - 18f * u)
                others(c, rest.take(4), cut + 13f * u, 15f * u, w - 14f * u, u, 30f, 42f * u)
            }
            else -> note(c, first, 17f * u, 15f * u, w - 15f * u, h - 11f * u, u, 15f, 12.5f, mark, 42f * u)
        }
        plus(c, w - (if (big) 27f else 25f) * u, h - (if (big) 27f else 25f) * u, 13f * u, mark, u)
        paper.edge(c, w, h, corner)
    }

    private fun rule(c: Canvas, x0: Float, y0: Float, x1: Float, y1: Float) { line.color = paper.hair; line.strokeWidth = d; c.drawLine(x0, y0, x1, y1, line) }

    /** El botón de nota nueva: siempre en la esquina de abajo a la derecha. */
    private fun plus(c: Canvas, x: Float, y: Float, r: Float, mark: Int, u: Float) {
        fill.color = mark; c.drawCircle(x, y, r, fill)
        line.color = if (paper.night) 0xFF1A1B22.toInt() else 0xFFFFFFFF.toInt(); line.strokeWidth = 2f * u
        c.drawLine(x - r * 0.42f, y, x + r * 0.42f, y, line); c.drawLine(x, y - r * 0.42f, x, y + r * 0.42f, line)
        spots.add(0, Spot(RectF(x - 22f * u, y - 22f * u, x + 22f * u, y + 22f * u)) { edit(null) })
    }

    private fun lay(s: CharSequence, p: TextPaint, w: Float, lines: Int): StaticLayout =
        StaticLayout.Builder.obtain(s, 0, s.length, p, max(w, 1f).toInt()).setIncludePad(false).setMaxLines(lines).setEllipsize(TextUtils.TruncateAt.END).setLineSpacing(0f, 1.06f)
            .setBreakStrategy(Layout.BREAK_STRATEGY_SIMPLE).build()

    /** Una nota en el hueco dado: el título y los renglones que quepan. [hole]: lo que ocupa abajo a la derecha el botón. */
    private fun note(c: Canvas, n: Notes.Note, l: Float, t: Float, r: Float, b: Float, u: Float, head: Float, size: Float, mark: Int, hole: Float) {
        spots.add(Spot(RectF(0f, 0f, r + 10f * u, b + 10f * u)) { edit(n.id) })
        var y = t; var titled = false
        val rows = n.text.split('\n')
        title.textSize = head * u; title.color = paper.ink; body.textSize = size * u
        for ((i, raw) in rows.withIndex()) {
            val open = raw.startsWith(Notes.OPEN); val done = raw.startsWith(Notes.DONE); val check = open || done
            val s = (if (check) raw.substring(2) else raw).trim()
            // Un renglón en blanco es solo un respiro.
            if (s.isEmpty() && !check) { if (titled) y += 5f * u; continue }
            val top = !titled && !check
            val p = if (top) title else body
            p.color = if (top) paper.ink else if (done) paper.faint else if (paper.night) 0xE6F3F4FA.toInt() else 0xE6161A2B.toInt()
            p.isStrikeThruText = done
            val box = 6.8f * u; val x = if (check) l + box * 2f + 8f * u else l
            val high = p.fontMetrics.let { it.descent - it.ascent } * 1.06f
            if (y + high > b) break
            val low = y + high > b + 11f * u - hole
            val fits = ((b - y) / high).toInt().coerceIn(1, if (top) 2 else 3)
            val text = lay(s.ifEmpty { " " }, p, r - x - (if (low && hole > 0f) hole - 14f * u else 0f), if (low) 1 else fits)
            c.save(); c.translate(x, y); text.draw(c); c.restore(); p.isStrikeThruText = false
            if (check) {
                val cx = l + box; val cy = y + high * 0.5f
                if (done) {
                    fill.color = mark; c.drawCircle(cx, cy, box, fill)
                    line.color = if (paper.night) 0xFF1A1B22.toInt() else 0xFFFFFFFF.toInt(); line.strokeWidth = 1.7f * u
                    path.reset(); path.moveTo(cx - box * 0.42f, cy + box * 0.04f); path.lineTo(cx - box * 0.1f, cy + box * 0.36f); path.lineTo(cx + box * 0.46f, cy - box * 0.32f); c.drawPath(path, line)
                } else { line.color = mark; line.strokeWidth = 1.5f * u; c.drawCircle(cx, cy, box - 0.8f * u, line) }
                spots.add(0, Spot(RectF(l - 12f * u, y - 3f * u, x + (r - x) * 0.35f, y + text.height + 4f * u)) { performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK); Notes.tick(context, n.id, i) })
            }
            y += text.height + (if (top) 5f else 5.5f) * u; if (top) titled = true else if (!titled) titled = true
        }
    }

    /** Las demás: un punto de su color y el título. */
    private fun others(c: Canvas, l: List<Notes.Note>, x0: Float, y0: Float, x1: Float, u: Float, each: Float, hole: Float) {
        for ((i, n) in l.withIndex()) {
            val y = y0 + (i + 0.5f) * each * u
            // La que coincide con el botón deja sitio.
            val room = x1 - x0 - 15f * u - (if (y + each * 0.5f * u > height - hole) hole - 8f * u else 0f)
            fill.color = Notes.mark(n.color, paper.night); c.drawCircle(x0 + 4f * u, y, 4f * u, fill)
            body.textSize = (if (each > 35f) 14f else 12.5f) * u; body.color = paper.ink; body.isStrikeThruText = false
            c.drawText(TextUtils.ellipsize(n.title, body, room, TextUtils.TruncateAt.END).toString(), x0 + 15f * u, y - (body.ascent() + body.descent()) / 2f, body)
            spots.add(0, Spot(RectF(x0 - 10f * u, y - each * u / 2f, x1 + 10f * u, y + each * u / 2f)) { edit(n.id) })
        }
    }

    private fun empty(c: Canvas, w: Float, h: Float, u: Float, mark: Int) {
        title.textSize = 15f * u; title.color = paper.ink; body.textSize = 12.5f * u; body.color = paper.sub
        c.drawText(L("Notas", "Notes"), 17f * u, 31f * u, title)
        val t = lay(L("Toca para escribir la primera", "Tap to write your first one"), body, w - 34f * u, 3)
        c.save(); c.translate(17f * u, 41f * u); t.draw(c); c.restore()
        // Unos renglones de cuaderno, para que no parezca vacía.
        line.color = mark; line.alpha = 70; line.strokeWidth = 1.4f * u
        var y = 41f * u + t.height + 20f * u; while (y < h - 14f * u) { c.drawLine(17f * u, y, w - (if (y > h - 44f * u) 48f else 17f) * u, y, line); y += 17f * u }
        line.alpha = 255
    }
}
