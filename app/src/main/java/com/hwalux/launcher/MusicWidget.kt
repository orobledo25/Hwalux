package com.hwalux.launcher

import android.app.ActivityOptions
import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ComposeShader
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.RenderNode
import android.graphics.Shader
import android.graphics.Typeface
import android.os.Build
import android.os.SystemClock
import android.text.TextPaint
import android.text.TextUtils
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.widget.RemoteViews
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/** Lo que suena en cualquier app, con su carátula y sus botones: la hermana mayor de la cápsula de música. */
class MusicWidget : AppWidgetProvider() {
    override fun onUpdate(ctx: Context, awm: AppWidgetManager, ids: IntArray) {
        // En otros launchers solo abre la música: saber qué suena es cosa de Hwalux.
        val v = RemoteViews(ctx.packageName, ctx.resources.getIdentifier("music_widget", "layout", "com.hwalux.launcher"))
        val open = app(ctx)
        if (open != null) v.setOnClickPendingIntent(ctx.resources.getIdentifier("m_root", "id", "com.hwalux.launcher"),
            PendingIntent.getActivity(ctx, 5, open, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE))
        awm.updateAppWidget(ids, v)
    }

    companion object {
        /** La app que sonó por última vez o, si no se sabe, la de música del teléfono. */
        fun app(ctx: Context): Intent? = (LockMusic.lastApp(ctx)?.let { ctx.packageManager.getLaunchIntentForPackage(it) }
            ?: Intent.makeMainSelectorActivity(Intent.ACTION_MAIN, Intent.CATEGORY_APP_MUSIC).takeIf { it.resolveActivity(ctx.packageManager) != null })
            ?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
}

/**
 * En 2 × 2 la carátula llena la tarjeta y se va desenfocando hacia abajo, donde están el título y los botones; en 4 × 2 va a un lado,
 * sobre ella misma desenfocada. Las barras se mueven unos segundos al llegar o al cambiar de canción; luego solo avanza el tiempo,
 * un cuadro por segundo, y en pausa nada.
 */
class MusicView(ctx: Context) : LiveView(ctx) {
    private fun text(weight: Int) = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Typeface.create(Typeface.DEFAULT, weight, false) }
    private val title = text(600); private val body = text(400)
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val art = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val ink = Paint(Paint.ANTI_ALIAS_FLAG)
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }
    private val clip = Path(); private val glyph = Path(); private val box = RectF(); private val src = Rect(); private val m = Matrix()

    /** Lo quieto (carátula, fondo y textos), y lo anterior mientras una canción se funde con la siguiente. */
    private var face = RenderNode("hg-music")
    private var gone = RenderNode("hg-music-before")
    private var fade = 1f

    private var track: LockTrack? = null
    private var access = true
    private var tone = BRAND; private var tone2 = BRAND2

    // ---------------- Qué suena ----------------

    private val heard = Runnable { look() }
    private var listening = false
    override fun onVisibilityAggregated(isVisible: Boolean) {
        super.onVisibilityAggregated(isVisible)
        if (isVisible == listening) return
        listening = isVisible
        LockMusic.desk(context, heard, isVisible)
        if (isVisible) { look(); greet() } else { removeCallbacks(tick); left = 0f }
    }

    /** Lo de ahora o, si ya no suena nada, lo último que sonó, en pausa. */
    private fun look() {
        val t = LockMusic.track ?: LockMusic.last?.let { if (it.playing) it.with(playing = false) else it }
        val can = Badges.hasAccess(context)
        val old = track
        val new = can != access || t?.title != old?.title || t?.artist != old?.artist || t?.cover !== old?.cover || (t == null) != (old == null)
        val turned = t?.playing != old?.playing
        track = t; access = can
        tone = t?.cover?.tone ?: BRAND; tone2 = t?.cover?.tone2 ?: BRAND2
        contentDescription = when { t == null -> L("Música: nada sonando", "Music: nothing playing"); t.artist.isEmpty() -> t.title; else -> "${t.title}, ${t.artist}" }
        if (new) {
            if (face.hasDisplayList() && isAttachedToWindow) { val g = gone; gone = face; face = g; fade = 0f }
            face.discardDisplayList(); wake()
        }
        if (new || turned) greet()
        invalidate()
        beat()
    }

    /** Para el selector. */
    internal fun sample(t: LockTrack = LockMusic.track ?: LockMusic.last ?: LockMusic.sample(context)) { track = t; tone = t.cover?.tone ?: BRAND; tone2 = t.cover?.tone2 ?: BRAND2 }

    // ---------------- Cuándo se mueve ----------------

    private var left = 0f; private var age = 0f; private var time = 0f
    private fun greet() { if (track?.playing != true) return; if (left <= 0f) age = 0f; left = MOVE_S; invalidate() }
    override val ambient: Boolean get() = left > 0f && track?.playing == true
    override fun onWindowFocusChanged(has: Boolean) { super.onWindowFocusChanged(has); if (has) { greet(); beat() } else removeCallbacks(tick) }

    /** El tiempo que pasa: un cuadro por segundo, o menos si la canción es larga, y solo a la vista. */
    private val seen = Rect()
    private val tick = object : Runnable { override fun run() { if (getLocalVisibleRect(seen) && !quiet) invalidate(); beat() } }
    private fun beat() {
        removeCallbacks(tick)
        val t = track ?: return
        if (t.playing && t.length > 0L && listening && hasWindowFocus()) postDelayed(tick, (t.length / 400L).coerceIn(1000L, 5000L))
    }

    private var pressed = NONE
    private val press = FloatArray(3)

    override fun step(dt: Float): Boolean {
        var on = false
        if (fade < 1f) { fade = min(1f, fade + dt / FADE_S); on = fade < 1f; if (!on) gone.discardDisplayList() }
        for (i in 0..2) {
            val goal = if (pressed == i) 1f else 0f
            press[i] = if (abs(goal - press[i]) < 0.01f) goal else { on = true; press[i] + (goal - press[i]) * (1f - exp(-dt / 0.045f)) }
        }
        if (left > 0f) { left -= dt; age += dt; time += dt }
        return on
    }

    // ---------------- Toques ----------------

    private var tx = 0f; private var ty = 0f
    init { setOnClickListener { act(hit(tx, ty)) } }

    @android.annotation.SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        tx = e.x; ty = e.y
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> { pressed = hit(tx, ty); if (pressed != NONE) wake() }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> if (pressed != NONE) { pressed = NONE; wake() }
        }
        return super.onTouchEvent(e)
    }

    private fun hit(x: Float, y: Float): Int {
        if (track == null) return NONE
        for (i in 0..2) if (hypot(x - bx(i), y - by) < gap * 0.5f) return i
        return NONE
    }

    private fun act(what: Int) {
        if (what != NONE) performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
        // Sin nada en marcha, la tecla de reproducir despierta a la última app.
        when (what) {
            0 -> LockMusic.previous()
            1 -> if (LockMusic.track != null) LockMusic.toggle() else LockMusic.resume()
            2 -> LockMusic.next()
            else -> open()
        }
    }

    private fun open() {
        try {
            if (!access) {
                context.startActivity(Intent(android.provider.Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS)
                    .putExtra(android.provider.Settings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME, ComponentName(context, BadgeService::class.java).flattenToString()).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                return
            }
            val pi = LockMusic.track?.open
            if (pi != null) try {
                val o = ActivityOptions.makeBasic()
                if (Build.VERSION.SDK_INT >= 34) o.setPendingIntentBackgroundActivityStartMode(ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED)
                context.startIntentSender(pi.intentSender, null, 0, 0, 0, o.toBundle()); return
            } catch (_: Throwable) { }
            MusicWidget.app(context)?.let { context.startActivity(it) }
        } catch (_: Throwable) { }
    }

    // ---------------- Medidas ----------------

    private var u = 1f; private var wide = false; private var gap = 0f; private var by = 0f; private var mid = 0f
    private fun bx(i: Int) = mid + (i - 1) * gap
    private fun rad(i: Int) = (if (wide) (if (i == 1) 22f else 17.5f) else (if (i == 1) 18f else 15f)) * u
    private fun size(w: Float, h: Float) {
        wide = w > h * 1.35f
        u = if (wide) min(h / 150f, w / 318f) else min(w, h) / 150f
        if (wide) { mid = (textX(h) + w - 16f * u) / 2f; gap = 50f * u; by = h - 34f * u } else { mid = w / 2f; gap = 43f * u; by = h - 28f * u }
    }
    /** Donde acaba la carátula y empiezan los textos. */
    private fun textX(h: Float) = h

    // ---------------- Dibujo ----------------

    private var wroteW = 0; private var wroteH = 0; private var wroteTone = 0; private var wroteTone2 = 0

    override fun paint(c: Canvas, soft: Shader) {
        val w = width.toFloat(); val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        size(w, h)
        if (wroteW != width || wroteH != height) { wroteW = width; wroteH = height; wroteTone = 0; face.discardDisplayList(); gone.discardDisplayList(); fade = 1f }
        if (wroteTone != tone || wroteTone2 != tone2) { wroteTone = tone; wroteTone2 = tone2; dye(w) }
        if (!c.isHardwareAccelerated) write(c, w, h)
        else {
            if (!face.hasDisplayList()) {
                face.setPosition(0, 0, width, height); face.setUseCompositingLayer(true, null)
                val r = face.beginRecording(); try { write(r, w, h) } finally { face.endRecording() }
            }
            val dx = atX.roundToInt() - atX; val dy = atY.roundToInt() - atY
            if (fade < 1f && gone.hasDisplayList()) { gone.alpha = 1f; gone.translationX = dx; gone.translationY = dy; c.drawRenderNode(gone) }
            val k = fade * fade * (3f - 2f * fade)
            face.alpha = if (gone.hasDisplayList()) k else 1f; face.translationX = dx; face.translationY = dy; c.drawRenderNode(face)
        }
        val t = track ?: return
        time(c, t, w, h)
        buttons(c, t)
        if (wide) bars(c, w - 18f * u, 30f * u, t)
    }

    private fun light(c: Int, k: Float): Int {
        fun ch(v: Int) = (v + (255 - v) * k).toInt()
        return Color.rgb(ch(Color.red(c)), ch(Color.green(c)), ch(Color.blue(c)))
    }
    private fun rgb(c: Int, a: Int) = (c and 0xFFFFFF) or (a shl 24)

    /** Un desenfoque de la carátula, estirado a la tarjeta. */
    private fun haze(b: Bitmap, w: Float, h: Float): Shader {
        val s = BitmapShader(b, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply { filterMode = BitmapShader.FILTER_MODE_LINEAR }
        val k = max(w / b.width, h / b.height)
        m.setScale(k, k); m.postTranslate((w - b.width * k) / 2f, (h - b.height * k) * 0.35f); s.setLocalMatrix(m)
        return s
    }

    private fun square(c: Canvas, b: Bitmap, l: Float, t: Float, r: Float, bt: Float) {
        // Recortada al centro para que no se deforme.
        val k = min(b.width / (r - l), b.height / (bt - t)); val sw = ((r - l) * k).toInt(); val sh = ((bt - t) * k).toInt()
        src.set((b.width - sw) / 2, (b.height - sh) / 2, (b.width + sw) / 2, (b.height + sh) / 2)
        box.set(l, t, r, bt); c.drawBitmap(b, src, box, art)
    }

    private fun write(c: Canvas, w: Float, h: Float) {
        val cover = track?.cover
        if (cover == null) {
            // Sin carátula: el azul-morado de Hwalux, con una nota.
            fill.shader = LinearGradient(0f, 0f, w, h, intArrayOf(0xFF3556D8.toInt(), 0xFF5A3FCB.toInt(), 0xFF2A1F63.toInt()), null, Shader.TileMode.CLAMP); c.drawPaint(fill)
            fill.shader = RadialGradient(w * 0.2f, 0f, h * 1.1f, 0x40FFFFFF, 0x00FFFFFF, Shader.TileMode.CLAMP); c.drawPaint(fill); fill.shader = null
        } else if (wide) {
            fill.shader = haze(cover.back, w, h); c.drawPaint(fill)
            // Algo más oscuro hacia los textos, y un velo del color que la domina.
            fill.shader = LinearGradient(0f, 0f, w, h, intArrayOf(0x14000000, 0x5C000000), null, Shader.TileMode.CLAMP); c.drawPaint(fill)
            fill.shader = RadialGradient(w, h, w * 0.7f, rgb(tone, 0x3D), rgb(tone, 0), Shader.TileMode.CLAMP); c.drawPaint(fill); fill.shader = null
        } else {
            square(c, cover.art, 0f, 0f, w, h)
            // El desenfoque entra poco a poco: arriba la carátula nítida, abajo un cristal donde leer.
            val mask = LinearGradient(0f, h * 0.20f, 0f, h * 0.48f, 0x00FFFFFF, 0xFFFFFFFF.toInt(), Shader.TileMode.CLAMP)
            fill.shader = ComposeShader(haze(cover.back, w, h), mask, PorterDuff.Mode.DST_IN); c.drawPaint(fill)
            fill.shader = LinearGradient(0f, h * 0.24f, 0f, h, intArrayOf(0x00000000, 0x4D000000, 0x85000000.toInt()), floatArrayOf(0f, 0.36f, 1f), Shader.TileMode.CLAMP); c.drawPaint(fill); fill.shader = null
        }
        if (wide) {
            val p = 16f * u; val s = h - 2f * p; val r = 15f * u
            fill.color = Color.BLACK
            for (j in 1..4) { fill.alpha = 26 - j * 5; val g = j * 2f * u; c.drawRoundRect(p - g, p - g + 4f * u, p + s + g, p + s + g + 4f * u, r + g, r + g, fill) }
            fill.alpha = 255
            box.set(p, p, p + s, p + s); clip.reset(); clip.addRoundRect(box, r, r, Path.Direction.CW)
            c.save(); c.clipPath(clip)
            if (cover != null) square(c, cover.art, p, p, p + s, p + s)
            else { fill.shader = LinearGradient(p, p, p + s, p + s, 0xFF6EA0FF.toInt(), 0xFF7A4DF5.toInt(), Shader.TileMode.CLAMP); c.drawPaint(fill); fill.shader = null; note(c, p + s / 2f, p + s / 2f, s * 0.46f) }
            c.restore()
            line.shader = null; line.color = 0x2EFFFFFF; line.strokeWidth = d * 0.8f; c.drawRoundRect(p, p, p + s, p + s, r, r, line)
        } else if (cover == null) note(c, w / 2f, h * 0.24f, 38f * u)

        // Los textos.
        val t = track
        val a = when { !access -> L("Tu música, aquí", "Your music, here"); t == null -> L("Nada sonando", "Nothing playing"); else -> t.title }
        val b = when { !access -> L("Toca para permitirlo", "Tap to allow it"); t == null -> L("Toca para abrir tu música", "Tap to open your music"); else -> t.artist }
        val x = if (wide) textX(h) else 14f * u
        val room = if (wide) w - 16f * u - x - (if (t != null) 28f * u else 0f) else w - 28f * u
        title.color = Color.WHITE; body.color = 0xD1FFFFFF.toInt()
        title.setShadowLayer(3f * u, 0f, 0.5f * u, 0x40000000); body.setShadowLayer(3f * u, 0f, 0.5f * u, 0x40000000)
        title.textSize = (if (wide) 16f else 14.5f) * u; body.textSize = (if (wide) 13f else 12f) * u
        title.textAlign = Paint.Align.LEFT; body.textAlign = Paint.Align.LEFT
        fun fit(s: String, p: TextPaint) = TextUtils.ellipsize(s.replace('\n', ' '), p, room, TextUtils.TruncateAt.END).toString()
        val y = when { t == null && wide -> h / 2f - 2f * u; t == null -> h - 40f * u; wide -> 35f * u; b.isEmpty() -> h - 66f * u; else -> h - 73f * u }
        c.drawText(fit(a, title), x, y, title)
        if (b.isNotEmpty()) c.drawText(fit(b, body), x, y + (if (wide) 19f else 16.5f) * u, body)
        title.clearShadowLayer(); body.clearShadowLayer()

        // El canto del cristal.
        line.shader = LinearGradient(0f, 0f, 0f, h, 0x59FFFFFF, 0x14FFFFFF, Shader.TileMode.CLAMP); line.strokeWidth = d
        c.drawRoundRect(0.5f * d, 0.5f * d, w - 0.5f * d, h - 0.5f * d, corner, corner, line); line.shader = null
    }

    private fun note(c: Canvas, x: Float, y: Float, s: Float) {
        ink.color = Color.WHITE; ink.alpha = 235; line.shader = null; line.color = Color.WHITE; line.alpha = 235; line.strokeWidth = s * 0.085f
        val l = x - s * 0.20f; val r = x + s * 0.30f; val b = y + s * 0.30f
        c.drawOval(l - s * 0.22f, b - s * 0.11f, l + s * 0.04f, b + s * 0.11f, ink); c.drawOval(r - s * 0.22f, b - s * 0.19f, r + s * 0.04f, b + s * 0.03f, ink)
        c.drawLine(l, b, l, y - s * 0.30f, line); c.drawLine(r, b - s * 0.08f, r, y - s * 0.40f, line)
        glyph.reset(); glyph.moveTo(l - s * 0.04f, y - s * 0.32f); glyph.lineTo(r + s * 0.04f, y - s * 0.44f); glyph.lineTo(r + s * 0.04f, y - s * 0.26f); glyph.lineTo(l - s * 0.04f, y - s * 0.14f); glyph.close()
        c.drawPath(glyph, ink); ink.alpha = 255; line.alpha = 255
    }

    // ---- Botones de cristal, como los de la cápsula. ----
    private val glass = Array(3) { Paint(Paint.ANTI_ALIAS_FLAG) }
    private val gleam = Array(3) { Paint(Paint.ANTI_ALIAS_FLAG) }
    private val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val run = Paint(Paint.ANTI_ALIAS_FLAG)
    /** Lo que depende del color de la carátula: solo se rehace al cambiar de canción o de tamaño. */
    private fun dye(w: Float) {
        for (i in 0..2) {
            val x = bx(i); val r = rad(i)
            val cols = if (i == 1) intArrayOf(rgb(light(tone, 0.6f), 0xA6), rgb(light(tone, 0.25f), 0x80), rgb(tone, 0x59)) else intArrayOf(0x45FFFFFF, 0x26FFFFFF, 0x17FFFFFF)
            glass[i].shader = RadialGradient(x, by - r * 0.55f, r * 1.7f, cols, floatArrayOf(0f, 0.55f, 1f), Shader.TileMode.CLAMP)
            gleam[i].shader = LinearGradient(0f, by - r * 0.88f, 0f, by - r * 0.25f, if (i == 1) 0x5CFFFFFF else 0x38FFFFFF, 0x00FFFFFF, Shader.TileMode.CLAMP)
        }
        edge.shader = LinearGradient(0f, by - 22f * u, 0f, by + 22f * u, intArrayOf(0x8CFFFFFF.toInt(), 0x24FFFFFF, 0x4DFFFFFF), floatArrayOf(0f, 0.6f, 1f), Shader.TileMode.CLAMP)
        edge.strokeWidth = d
        val l = textX(height.toFloat())
        run.shader = LinearGradient(l, 0f, w - 16f * u, 0f, light(tone, 0.35f), light(tone2, 0.45f), Shader.TileMode.CLAMP)
    }

    private fun buttons(c: Canvas, t: LockTrack) {
        for (i in 0..2) {
            val p = press[i]; val x = bx(i); val r = rad(i) * (1f - 0.08f * p)
            c.drawCircle(x, by, r, glass[i])
            if (p > 0f) { ink.color = Color.WHITE; ink.alpha = (40 * p).toInt(); c.drawCircle(x, by, r, ink) }
            box.set(x - r * 0.62f, by - r * 0.9f, x + r * 0.62f, by - r * 0.2f); c.drawOval(box, gleam[i])
            c.drawCircle(x, by, r - d * 0.5f, edge)
            val s = r * 0.9f; glyph.reset()
            when (i) {
                0 -> { triangle(x + s * 0.22f, s * 0.44f, s * 0.56f, -1f); triangle(x - s * 0.22f, s * 0.44f, s * 0.56f, -1f) }
                2 -> { triangle(x - s * 0.22f, s * 0.44f, s * 0.56f, 1f); triangle(x + s * 0.22f, s * 0.44f, s * 0.56f, 1f) }
                else -> if (t.playing) {
                    val b = s * 0.22f; val q = s * 0.06f
                    glyph.addRoundRect(x - s * 0.29f, by - s * 0.36f, x - s * 0.29f + b, by + s * 0.36f, q, q, Path.Direction.CW)
                    glyph.addRoundRect(x + s * 0.29f - b, by - s * 0.36f, x + s * 0.29f, by + s * 0.36f, q, q, Path.Direction.CW)
                } else triangle(x + s * 0.07f, s * 0.64f, s * 0.74f, 1f)
            }
            ink.color = Color.WHITE; ink.alpha = 245; c.drawPath(glyph, ink)
        }
    }
    private fun triangle(x: Float, w: Float, h: Float, to: Float) { glyph.moveTo(x - to * w / 2f, by - h / 2f); glyph.lineTo(x + to * w / 2f, by); glyph.lineTo(x - to * w / 2f, by + h / 2f); glyph.close() }

    /** El avance: una línea en 4 × 2 y un aro alrededor del botón en 2 × 2. */
    private fun time(c: Canvas, t: LockTrack, w: Float, h: Float) {
        if (t.length <= 0L) return
        val at = t.now(); val f = (at.toFloat() / t.length).coerceIn(0f, 1f)
        if (!wide) {
            val r = rad(1) + 3f * u; box.set(mid - r, by - r, mid + r, by + r)
            line.shader = null; line.strokeWidth = 2.2f * u; line.color = 0x38FFFFFF; c.drawArc(box, -90f, 360f, false, line)
            line.color = light(tone, 0.6f); if (f > 0.004f) c.drawArc(box, -90f, 360f * f, false, line)
            return
        }
        val l = textX(h); val r = w - 16f * u; val y = 72f * u; val th = 3.6f * u; val x = l + (r - l) * f
        ink.color = 0x33FFFFFF; c.drawRoundRect(l, y, r, y + th, th / 2f, th / 2f, ink)
        if (x > l + th) c.drawRoundRect(l, y, x, y + th, th / 2f, th / 2f, run)
        ink.color = Color.WHITE; c.drawCircle(max(x, l + 2f * u), y + th / 2f, 4f * u, ink)
        body.textSize = 10f * u; body.color = 0xB3FFFFFF.toInt()
        body.textAlign = Paint.Align.LEFT; c.drawText(clock(at), l, y + 16.5f * u, body)
        body.textAlign = Paint.Align.RIGHT; c.drawText(clock(t.length), r, y + 16.5f * u, body); body.textAlign = Paint.Align.LEFT
    }
    private fun clock(ms: Long): String { val s = ms / 1000L; val mm = s / 60L; return if (mm >= 60L) "%d:%02d:%02d".format(mm / 60L, mm % 60L, s % 60L) else "%d:%02d".format(mm, s % 60L) }

    /** La app no da el sonido: es un ritmo, no el de la canción. Arranca y se para sin tirones. */
    private fun bars(c: Canvas, r: Float, y: Float, t: LockTrack) {
        val go = if (left <= 0f || !t.playing) 0f else min(age / 0.5f, 1f) * min(left / 1.2f, 1f)
        ink.color = light(tone, 0.55f)
        for (i in 0..2) {
            val wave = 0.5f + 0.25f * sin(F1[i] * 2f * PI.toFloat() * time) + 0.25f * sin(F2[i] * 2f * PI.toFloat() * time + i)
            val rest = if (t.playing) REST[i] else 0.24f
            val k = rest + (0.3f + 0.7f * wave - rest) * go
            val hh = 17f * u * k; val x = r - (2 - i) * 6.6f * u - 3.6f * u
            c.drawRoundRect(x, y - hh / 2f, x + 3.6f * u, y + hh / 2f, 1.8f * u, 1.8f * u, ink)
        }
    }

    private companion object {
        const val NONE = -1
        const val MOVE_S = 6f
        const val FADE_S = 0.35f
        val BRAND = 0xFF6E6BFF.toInt(); val BRAND2 = 0xFFB58CFF.toInt()
        val F1 = floatArrayOf(1.9f, 2.6f, 2.2f); val F2 = floatArrayOf(3.7f, 4.4f, 5.1f); val REST = floatArrayOf(0.55f, 0.95f, 0.7f)
    }
}
