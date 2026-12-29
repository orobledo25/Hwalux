package com.hwalux.launcher

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.RenderNode
import android.graphics.Typeface
import android.os.SystemClock
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.roundToInt

/** Guarda lo que pintan sus hijos para que la [bar] flotante lo doble por debajo. */
class FloatStage(ctx: Context) : FrameLayout(ctx) {
    var bar: FloatBar? = null
    private val back = RenderNode("stage-back")

    override fun dispatchDraw(c: Canvas) {
        val b = bar
        if (b == null || !c.isHardwareAccelerated || width == 0) { super.dispatchDraw(c); return }
        back.setPosition(0, 0, width, height)
        super.dispatchDraw(back.beginRecording(width, height)); back.endRecording()
        c.drawRenderNode(back)
        b.paint(c, back)
    }
}

/**
 * Barra de pestañas de cristal que flota abajo. En reposo, la elegida lleva una lámina clara; al tocar o arrastrar, la lámina se levanta en
 * una gota que sobresale, se estira con la velocidad y dobla los iconos que pisa. Al bajar por la página se encoge ([shrink]).
 *
 * La pinta [FloatStage], por encima de todo: aquí solo están el sitio, el tacto y un hijo vacío por pestaña para los lectores de pantalla.
 */
@SuppressLint("ViewConstructor")
class FloatBar(ctx: Context, private val dark: Boolean, private val tabs: List<Tab>, private val onPick: (Int) -> Unit) : ViewGroup(ctx) {
    class Tab(val name: String, val glyph: Int)

    private val d = resources.displayMetrics.density
    private val n = tabs.size

    var chosen = 0
        private set
    /** Dónde está la gota, en pestañas; cuánto se ha levantado; cuánto se ha encogido la barra. */
    private var at = 0f; private var lift = 0f; private var little = 0f
    private val slide = Spring { v -> at = v; again() }
    private val rise = Spring { v -> lift = v; again() }
    private val fold = Spring { v -> little = v; again() }
    private fun again() { (parent as? View)?.invalidate() }

    init {
        for (i in tabs.indices) addView(View(ctx).apply {
            contentDescription = tabs[i].name; isClickable = true; isSelected = i == 0
            setOnClickListener { pick(i) }
        })
    }

    /** Elegida desde fuera, sin avisar. */
    fun choose(i: Int, animate: Boolean) {
        mark(i)
        if (animate) land(i) else { slide.cancel(); at = i.toFloat(); again() }
    }
    private fun mark(i: Int) { chosen = i; for (k in 0 until childCount) getChildAt(k).isSelected = k == i }
    private fun pick(i: Int) { mark(i); onPick(i); land(i) }
    /** El impulso con el que la soltó el dedo. */
    private var push = 0f
    private fun land(i: Int) {
        // En el cuadro siguiente: montar la página ocupa este, y el movimiento empezaría ya avanzado.
        postOnAnimation {
            if (abs(at - i) > 0.02f && lift < 0.5f) rise.start(lift, 1f, rise.speed, 0.16f, 1f, 0.01f)
            slide.start(at, i.toFloat(), if (slide.isRunning) slide.speed else push, 0.30f, 0.78f, 0.002f); push = 0f
            postDelayed(settle, 190L)
        }
    }
    private val settle = Runnable { if (!down) rise.start(lift, 0f, rise.speed, 0.26f, 1f, 0.004f) }
    fun shrink(on: Boolean) {
        val to = if (on) 1f else 0f
        if (down || fold.target == to && (fold.isRunning || little == to)) return
        fold.start(little, to, fold.speed, 0.32f, 0.86f, 0.003f)
    }

    // ---------------- Medidas ----------------

    private val wide = WIDE * d; private val high = HIGH * d
    override fun onMeasure(w: Int, h: Int) {
        val mw = min(MeasureSpec.getSize(w).toFloat(), wide + 2 * ROOM * d).toInt(); setMeasuredDimension(mw, (high + 2 * ROOM * d).toInt())
        for (i in 0 until childCount) getChildAt(i).measure(MeasureSpec.makeMeasureSpec((cell(mw)).toInt(), MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(high.toInt(), MeasureSpec.EXACTLY))
    }
    private fun cell(w: Int) = (w - 2 * ROOM * d - 2 * PAD * d) / n
    override fun onLayout(ch: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val c = cell(r - l)
        for (i in 0 until childCount) { val x = ((ROOM + PAD) * d + c * i).toInt(); val y = (ROOM * d).toInt(); getChildAt(i).layout(x, y, (x + c).toInt(), (y + high).toInt()) }
    }

    /** La barra en su propio espacio, ya con lo encogida que está. */
    private val body = RectF()
    private fun seat() {
        val k = little.coerceIn(0f, 1.1f)
        val fw = width - 2 * ROOM * d; val sw = 24f * d + 8f * d + name.measureText(tabs[chosen].name) * BIGGER + 40f * d
        val w = fw + (sw - fw) * k; val h = high + (SMALL * d - high) * k
        body.set(width / 2f - w / 2f, ROOM * d + high - h, width / 2f + w / 2f, ROOM * d + high)
    }
    private fun center(i: Float) = (ROOM + PAD) * d + cell(width) * (i + 0.5f)

    // ---------------- Tacto ----------------

    private var down = false
    private var speed: VelocityTracker? = null
    /** Dónde está el dedo, y lo que le falta a la gota para alcanzarlo desde que la llamó: después va pegada a él, sin muelle de por medio. */
    private var finger = 0f; private var behind = 0f
    private val reach = Spring { v -> behind = v; at = finger + v; again() }
    /** A qué velocidad la lleva el dedo, para estirarla. */
    private var flow = 0f; private var moved = 0L
    override fun onInterceptTouchEvent(e: MotionEvent) = true
    /** Fuera de la barra, el toque es de la página. */
    override fun dispatchTouchEvent(e: MotionEvent): Boolean {
        if (e.actionMasked == MotionEvent.ACTION_DOWN) { seat(); if (!body.contains(e.x, e.y)) return false }
        return super.dispatchTouchEvent(e)
    }
    private fun spot(x: Float) = ((x - (ROOM + PAD) * d) / cell(width) - 0.5f).coerceIn(-0.12f, n - 1 + 0.12f)
    private var over = 0
    private var woke = false
    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                // Encogida, el primer toque solo la abre.
                woke = little > 0.5f; shrink(false)
                if (woke) return true
                down = true; removeCallbacks(settle); over = spot(e.x).roundToInt(); speed = VelocityTracker.obtain().also { it.addMovement(e) }
                rise.start(lift, 1f, rise.speed, 0.20f, 0.85f, 0.004f); slide.cancel()
                finger = spot(e.x); behind = at - finger; flow = 0f; reach.start(behind, 0f, 0f, 0.18f, 1f, 0.002f)
            }
            MotionEvent.ACTION_MOVE -> if (down) {
                speed?.run { addMovement(e); computeCurrentVelocity(1000); flow = xVelocity / cell(width) }; moved = SystemClock.uptimeMillis()
                finger = spot(e.x); at = finger + behind; again()
                val i = finger.roundToInt(); if (i != over) { over = i; performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK) }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> if (down) {
                down = false; reach.cancel()
                val v = speed?.run { addMovement(e); computeCurrentVelocity(1000); xVelocity / cell(width) } ?: 0f; speed?.recycle(); speed = null
                // Lanzada, llega a la que apunta y no solo a la que pisa.
                val i = if (e.actionMasked == MotionEvent.ACTION_CANCEL) chosen else (spot(e.x) + (v * 0.06f).coerceIn(-1f, 1f)).roundToInt().coerceIn(0, n - 1)
                push = v
                if (e.actionMasked == MotionEvent.ACTION_UP) pick(i) else land(i)
            }
        }
        return true
    }

    // ---------------- Dibujo ----------------

    private val glassNode = RenderNode("float-glass"); private val board = RenderNode("float-board"); private val lensNode = RenderNode("float-lens")
    private val glass = GlassMaterial(GlassMaterial.ONE).also { it.dark = dark; it.refractPx = 18f * d; it.bezelPx = 16f * d; it.tint = if (dark) 0.10f else 0.34f; it.chroma = 0f; it.shadow = 0.7f }
    /** El borde dobla muy poco, a lo ancho y sin separar colores: con más, las letras que cruza salían repetidas, dobladas y con arcoíris. */
    private val drop = GlassMaterial(GlassMaterial.ONE).also { it.dark = dark; it.refractPx = 2f * d; it.bezelPx = 14f * d; it.tint = if (dark) 0.05f else 0.10f; it.chroma = 0f; it.shadow = 0.6f }
    private val pane = Paint(Paint.ANTI_ALIAS_FLAG); private val rim = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = d }
    private val pen = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
    private val name = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER; textSize = 11f * d; typeface = Typeface.create(Typeface.DEFAULT, 600, false) }
    // Opacos: con transparencia, donde se cruzan dos trazos del icono quedaba un punto más oscuro.
    private val ink = if (dark) 0xFFBCC3E4.toInt() else 0xFF343C62.toInt(); private val lit = if (dark) Color.WHITE else 0xFF3346E8.toInt()
    private val r = RectF(); private var pulled = 0f

    private fun blend(k: Float): Int {
        val t = k.coerceIn(0f, 1f); fun m(a: Int, b: Int) = (a + (b - a) * t).toInt()
        return Color.argb(255, m(Color.red(ink), Color.red(lit)), m(Color.green(ink), Color.green(lit)), m(Color.blue(ink), Color.blue(lit)))
    }

    /** [back]: lo que hay debajo, a tamaño de pantalla. */
    fun paint(c: Canvas, back: RenderNode) {
        if (width == 0 || visibility != VISIBLE) return
        seat()
        val x0 = left + translationX; val y0 = top + translationY; val round = body.height() / 2f; val k = little.coerceIn(0f, 1f)
        glassNode.setPosition(0, 0, width, height)
        glass.clear(); glass.add(body, round); glassNode.setRenderEffect(glass.effect(10f * d, 0f, 0f))
        glassNode.beginRecording(width, height).let { g -> g.translate(-x0, -y0); g.drawRenderNode(back) }; glassNode.endRecording()

        board.setPosition(0, 0, width, height)
        val b = board.beginRecording(width, height)
        b.drawRenderNode(glassNode)
        // En oscuro las letras son claras: sin este velo, se perdían al pasar algo blanco por debajo.
        if (dark) { pane.color = 0xFF0C1024.toInt(); pane.alpha = 105; b.drawRoundRect(body, round, round, pane) }
        rim.color = Color.WHITE; rim.alpha = if (dark) 60 else 170; r.set(body); r.inset(d / 2f, d / 2f); b.drawRoundRect(r, round, round, rim)
        val rest = (1f - lift.coerceIn(0f, 1f)) * (1f - k); val c0 = cell(width)
        if (rest > 0.01f) {
            val x = center(at); r.set(x - c0 / 2f, body.top + PAD * d, x + c0 / 2f, body.bottom - PAD * d); val q = r.height() / 2f
            pane.color = Color.WHITE; pane.alpha = ((if (dark) 52 else 120) * rest).toInt(); b.drawRoundRect(r, q, q, pane)
            rim.alpha = ((if (dark) 105 else 220) * rest).toInt(); r.inset(d / 2f, d / 2f); b.drawRoundRect(r, q, q, rim)
        }
        for (i in 0 until n) item(b, i, k)
        board.endRecording()
        c.save(); c.translate(x0, y0); c.drawRenderNode(board)

        val up = lift * (1f - k)
        if (up > 0.02f) {
            // Se estira hacia donde va, y se afina lo mismo.
            // Con el dedo parado no llegan movimientos: se recoge sola.
            val fast = if (!down) slide.speed else if (SystemClock.uptimeMillis() - moved < 40L) flow else 0f
            val goal = min(abs(fast) * 0.045f, 0.45f); pulled += (goal - pulled) * 0.28f; val pull = pulled
            if (abs(goal - pulled) > 0.01f) (parent as? View)?.postInvalidateOnAnimation()
            val w = c0 * (1f + 0.26f * lift + pull); val h = (high - 2 * PAD * d) * (1f + 0.38f * lift - pull * 0.22f)
            val x = center(at); val y = body.centerY(); val m = 22f * d
            val lw = (w + 2 * m).toInt(); val lh = (h + 2 * m).toInt(); val lx = x - lw / 2f; val ly = y - lh / 2f
            lensNode.setPosition(0, 0, lw, lh); lensNode.alpha = (up * 1.6f).coerceIn(0f, 1f)
            r.set(lw / 2f - w / 2f, lh / 2f - h / 2f, lw / 2f + w / 2f, lh / 2f + h / 2f)
            drop.clear(); drop.add(r, h / 2f); lensNode.setRenderEffect(drop.effect(0f, 0f, 0f))
            lensNode.beginRecording(lw, lh).let { g ->
                g.save(); g.translate(-x0 - lx, -y0 - ly); g.drawRenderNode(back); g.restore()
                // Un poco más grande lo que queda bajo la gota, como con una lupa.
                val z = 1f + 0.10f * lift; g.translate(-lx, -ly); g.scale(z, z, x, y); g.drawRenderNode(board)
            }
            lensNode.endRecording()
            c.translate(lx, ly); c.drawRenderNode(lensNode)
        }
        c.restore()
    }

    private fun item(c: Canvas, i: Int, k: Float) {
        val main = i == chosen
        val a = if (main) 1f else (1f - k * 2.2f).coerceIn(0f, 1f)
        if (a <= 0f) return
        val col = blend(if (k > 0f && main) maxOf(k, 1f - abs(at - i)) else 1f - abs(at - i))
        val g = 23f * d; val h = body.height(); val t = tabs[i].name; val size = 1f + (BIGGER - 1f) * (if (main) k else 0f)
        val half = name.measureText(t) * BIGGER / 2f
        // Encogida: el icono a la izquierda y el nombre al lado.
        val q = if (main) k else 0f
        val ix = center(i.toFloat()).let { it + (body.left + 20f * d + g / 2f - it) * q }; val iy = body.top + (h / 2f - 8f * d) + 8f * d * q
        val tx = center(i.toFloat()).let { it + (body.right - 20f * d - half - it) * q }; val ty = body.top + (h / 2f + 17f * d) + (-17f * d + 4.8f * d) * q
        pen.color = col; pen.alpha = (Color.alpha(col) * a).toInt(); pen.strokeWidth = 1.7f * d; Glyphs.draw(c, tabs[i].glyph, ix, iy, g, pen)
        name.color = col; name.alpha = pen.alpha; c.save(); c.scale(size, size, tx, ty); c.drawText(t, tx, ty, name); c.restore()
    }

    companion object {
        private const val WIDE = 340f; private const val HIGH = 64f; private const val SMALL = 46f
        private const val PAD = 6f; private const val BIGGER = 1.27f
        /** Alrededor, para la sombra y para la gota, que sobresale. */
        const val ROOM = 18f
        /** Lo que ocupa abajo, para que la última fila de la página se pueda ver entera. */
        const val TAKES = HIGH + 28f
    }
}
