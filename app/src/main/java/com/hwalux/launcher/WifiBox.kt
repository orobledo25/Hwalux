package com.hwalux.launcher

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.os.SystemClock
import android.text.TextUtils
import android.util.Log
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import kotlin.math.min

/** Una red a la vista. [id]: su número si está guardada, o -1. [bars]: de 0 a 4. */
internal data class WifiNet(val name: String, val bars: Int, val lock: Boolean, val id: Int, val here: Boolean)

/**
 * Las redes Wi‑Fi en una ventana de cristal que nace del control que se mantiene pulsado. Solo con Shizuku encendido: Android no deja que una
 * app cambie de red. Se conecta a las guardadas; para una nueva se abre la ventana del teléfono, que es quien pide la contraseña.
 * Sin Shizuku, o si su ayudante no contesta, sale directamente la del teléfono ([other]).
 */
@SuppressLint("ViewConstructor", "ClickableViewAccessibility")
internal class WifiBox(ctx: Context, private val dark: Boolean, private val soft: Shader, private val from: RectF, private val top: Float, on: Boolean,
                       private val flip: (Boolean) -> Unit, private val other: () -> Unit, private val page: () -> Unit, private val back: () -> Unit, private val gone: () -> Unit) : FrameLayout(ctx) {
    private val d = resources.displayMetrics.density
    private val ui = GlassUi(ctx, dark)
    private val ink = if (dark) Color.WHITE else 0xFF141A2E.toInt()
    private val glass = CardGlass(d, dark, true)
    private val icons = SysIcons()
    private val accent = Palettes.panelColors(ctx)
    private val hue = Paint(Paint.ANTI_ALIAS_FLAG).apply { shader = LinearGradient(0f, 0f, 38f * d, 38f * d, accent[0], accent[1], Shader.TileMode.CLAMP) }
    private fun px(v: Float) = (v * d).toInt()

    // ---------------- La ventana ----------------

    private var show = 0f
    private val move = Spring { v -> show = v; invalidate() }
    /** El alto del cristal, que crece con la lista. */
    private var tall = 0f
    private val grow = Spring { v -> tall = v; invalidate() }
    private var leaving = false
    private val shape = RectF(); private val cut = Path()

    private val rows = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
    private val roll = object : ScrollView(ctx) {
        init { isVerticalScrollBarEnabled = false; overScrollMode = View.OVER_SCROLL_NEVER; isVerticalFadingEdgeEnabled = true; setFadingEdgeLength(px(16f)) }
        override fun onMeasure(w: Int, h: Int) = super.onMeasure(w, MeasureSpec.makeMeasureSpec((resources.displayMetrics.heightPixels * 0.46f).toInt(), MeasureSpec.AT_MOST))
    }
    private val card = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL; setPadding(px(18f), px(14f), px(18f), px(6f)) }
    private var knob = HgSwitch(ctx, ui, on) { flipped(it) }

    private fun line(t: String, size: Float, weight: Int, a: Float) = TextView(context).apply {
        text = t; textSize = size; setTextColor(ink); alpha = a; maxLines = 1; ellipsize = TextUtils.TruncateAt.END; typeface = Typeface.create(Typeface.DEFAULT, weight, false)
    }

    init {
        setWillNotDraw(false)
        val head = LinearLayout(ctx).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(px(4f), px(6f), px(2f), px(10f)) }
        head.addView(line("Wi‑Fi", 21f, 700, 1f), LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        knob.contentDescription = "Wi‑Fi"; head.addView(knob)
        card.addView(head)
        roll.addView(rows); card.addView(roll, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        card.addView(line(L("Más ajustes", "More settings"), 15f, 600, 1f).apply {
            setTextColor(ui.accentText); gravity = Gravity.CENTER; minHeight = px(50f); setOnClickListener { if (!leaving) { performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK); page() } }
        }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = px(4f) })
        val side = px(SIDE)
        addView(card, LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { leftMargin = side; rightMargin = side; topMargin = top.toInt() })
        card.addOnLayoutChangeListener { _, _, t, _, b, _, _, _, _ ->
            val to = (b - t).toFloat()
            if (leaving || to == (if (grow.isRunning) grow.target else tall)) return@addOnLayoutChangeListener
            if (show < 0.05f) { grow.cancel(); tall = to; invalidate() } else grow.start(tall, to, grow.speed, 0.36f, 0.86f, 0.5f)
        }
    }

    override fun dispatchDraw(c: Canvas) {
        val s = show; val k = s.coerceIn(0f, 1f)
        fun mid(a: Float, b: Float) = a + (b - a) * s
        shape.set(mid(from.left, card.left.toFloat()), mid(from.top, card.top.toFloat()), mid(from.right, card.right.toFloat()), mid(from.bottom, card.top + tall))
        if (shape.width() < 2f || shape.height() < 2f) return
        val round = min(from.height() / 2f + (30f * d - from.height() / 2f) * k, shape.height() / 2f)
        glass.draw(c, shape, round, soft, (k * 5f).coerceAtMost(1f), 0f, 0f)
        // Lo de dentro entra cuando el cristal ya tiene sitio, y no se sale de él.
        val a = ((k - 0.35f) / 0.5f).coerceIn(0f, 1f); card.alpha = a
        if (a <= 0f) return
        cut.rewind(); cut.addRoundRect(shape, round, round, Path.Direction.CW)
        c.save(); c.clipPath(cut); c.translate(shape.left - card.left, shape.top - card.top)
        super.dispatchDraw(c); c.restore()
    }

    // La lista se llena aquí y no al crearla: entonces aún no sabría si el Wi‑Fi está encendido.
    fun enter() { fill(); post { move.start(0f, 1f, 0f, 0.40f, 0.80f, 0.002f) }; begin() }
    fun leave() {
        if (leaving) return
        leaving = true; end(); back()
        move.start(show, 0f, 0f, 0.28f, 1f, 0.01f) { gone() }
    }
    override fun onDetachedFromWindow() { super.onDetachedFromWindow(); end(); move.cancel(); grow.cancel() }

    override fun onTouchEvent(e: MotionEvent): Boolean { if (e.actionMasked == MotionEvent.ACTION_UP && !shape.contains(e.x, e.y)) leave(); return true }
    /** Con el dedo puesto la lista no se rehace: se quedaría a medias lo que toca. */
    private var touched = false
    override fun dispatchTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) { MotionEvent.ACTION_DOWN -> touched = true; MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> { touched = false; post { if (late) fill() } } }
        return super.dispatchTouchEvent(e)
    }
    override fun dispatchKeyEvent(e: KeyEvent): Boolean {
        if (e.keyCode != KeyEvent.KEYCODE_BACK) return super.dispatchKeyEvent(e)
        if (e.action == KeyEvent.ACTION_UP) leave()
        return true
    }

    // ---------------- El ayudante ----------------

    @Volatile private var hand: Shizu.Helper? = null
    @Volatile private var ended = false
    private var heard = false
    private var beats = 0
    private val beat = object : Runnable { override fun run() { tell(if (++beats % 4 == 0) "busca" else "mira"); postDelayed(this, BEAT_MS) } }

    private fun begin() {
        val app = context.applicationContext
        Thread({
            val h = try { Shizu.windowHelper(app, "WifiHand") } catch (t: Throwable) { Log.w(Shade.TAG, "redes: $t"); null }
            if (h == null) { post { failed() }; return@Thread }
            hand = h
            if (ended) { h.close(); return@Thread }
            post { postDelayed(beat, FIRST_MS); tell("busca") }
            val got = ArrayList<WifiNet>(); var on = false
            try {
                h.said.bufferedReader().forEachLine { l ->
                    val w = l.split('\t')
                    when (w[0]) {
                        "estado" -> { got.clear(); on = w[1] == "1" }
                        "red" -> got.add(WifiNet(String(android.util.Base64.decode(w[1], android.util.Base64.NO_WRAP)), w[2].toInt(), w[3] == "1", w[4].toInt(), w[5] == "1"))
                        "fin" -> { val all = ArrayList(got); val lit = on; post { news(lit, all) } }
                        "mal" -> { val id = w[1].toIntOrNull(); post { refused(id) } }
                        // Solo la orden y la clase del fallo: los nombres de las redes no van al registro.
                        "no", "tropiezo" -> Log.w(Shade.TAG, "redes: $l")
                    }
                }
            } catch (_: Throwable) { }
            post { if (!ended) failed() }
        }, "redes").start()
        postDelayed(slow, SLOW_MS)
    }
    private val slow = Runnable { if (!heard) failed() }
    /** Las órdenes esperan a que el ayudante las lea: nunca desde el hilo que dibuja. */
    private fun tell(s: String) { val h = hand ?: return; Ears.run { try { h.orders.write("$s\n".toByteArray()); h.orders.flush() } catch (_: Throwable) { } } }
    private fun end() {
        if (ended) return
        ended = true; removeCallbacks(beat); removeCallbacks(slow); removeCallbacks(giveUp)
        hand?.let { h -> Thread { h.close() }.start() }
    }
    private fun failed() { if (ended || leaving) return; Log.i(Shade.TAG, "redes: sin ayudante, sale la ventana del teléfono"); end(); other() }

    // ---------------- La lista ----------------

    private var lit = on
    /** Hasta cuándo manda el interruptor que se acaba de tocar: el teléfono tarda en hacerlo. */
    private var mine = 0L
    private var nets: List<WifiNet> = emptyList()
    private var joining = -1; private var refusedId = -1
    private var late = false
    private var drawn: Any? = null

    private fun news(on: Boolean, all: List<WifiNet>) {
        if (leaving) return
        if (!heard) Log.i(Shade.TAG, "redes: ${all.size} a la vista, ${all.count { it.id >= 0 }} guardadas")
        heard = true
        if (SystemClock.uptimeMillis() > mine || on == lit) {
            lit = on
            if (knob.checked != on) swap(on)
        }
        // Cada una guarda su sitio mientras siga a la vista: bailando con la señal no se podría tocar ninguna.
        val was = nets.withIndex().associate { it.value.name to it.index }
        nets = all.sortedWith(compareBy({ if (it.here) 0 else if (it.id >= 0) 1 else 2 }, { was[it.name] ?: (1000 - it.bars) }))
        if (joining >= 0 && nets.any { it.here && it.id == joining }) { joining = -1; removeCallbacks(giveUp); performHapticFeedback(HapticFeedbackConstants.CONFIRM) }
        fill()
    }
    /** Cambió por otro lado: el interruptor se pone igual, sin volver a pedirlo. */
    private fun swap(on: Boolean) {
        val p = knob.parent as LinearLayout; p.removeView(knob)
        knob = HgSwitch(context, ui, on) { flipped(it) }.apply { contentDescription = "Wi‑Fi" }; p.addView(knob)
    }
    private fun flipped(to: Boolean) {
        lit = to; mine = SystemClock.uptimeMillis() + 4000L; joining = -1; refusedId = -1
        if (!to) nets = emptyList()
        flip(to); fill(); if (to) postDelayed({ tell("busca") }, 1200L)
    }
    private val giveUp = Runnable { refused(joining) }
    private fun refused(id: Int?) {
        if (id == null || id < 0 || id != joining || leaving) return
        joining = -1; refusedId = id; removeCallbacks(giveUp); performHapticFeedback(HapticFeedbackConstants.REJECT); fill()
    }
    private fun pick(n: WifiNet) {
        if (leaving || n.here || joining == n.id && n.id >= 0) return
        performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        if (n.id < 0) { other(); return }
        joining = n.id; refusedId = -1; tell("une ${n.id}")
        removeCallbacks(giveUp); postDelayed(giveUp, JOIN_MS); fill()
    }

    private fun fill() {
        if (touched) { late = true; return }
        late = false
        val now = listOf(lit, heard, nets, joining, refusedId)
        if (now == drawn) return
        drawn = now
        rows.removeAllViews()
        if (!lit || nets.isEmpty()) {
            rows.addView(line(if (!lit) L("El Wi‑Fi está apagado", "Wi‑Fi is off") else L("Buscando redes…", "Looking for networks…"), 15f, 400, 0.7f).apply { gravity = Gravity.CENTER; minHeight = px(76f) }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            return
        }
        for (n in nets) rows.addView(row(n), LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
    }
    private fun row(n: WifiNet) = LinearLayout(context).apply {
        gravity = Gravity.CENTER_VERTICAL; minimumHeight = px(60f); setPadding(px(4f), px(8f), px(4f), px(8f)); isFocusable = true
        addView(Dot(n), LinearLayout.LayoutParams(px(38f), px(38f)))
        val names = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL; setPadding(px(12f), 0, px(8f), 0) }
        names.addView(line(n.name, 16f, if (n.here) 650 else 500, 1f))
        names.addView(line(when {
            n.here -> L("Conectada", "Connected")
            n.id >= 0 && n.id == joining -> L("Conectando…", "Connecting…")
            n.id >= 0 && n.id == refusedId -> L("No se pudo conectar", "Could not connect")
            n.id >= 0 -> L("Guardada", "Saved")
            n.lock -> L("Con contraseña", "Password needed")
            else -> L("Abierta", "Open")
        }, 13f, 400, 0.66f))
        addView(names, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        if (n.lock && !n.here) addView(Lock(), LinearLayout.LayoutParams(px(20f), px(20f)))
        if (!n.here) setOnClickListener { pick(n) }
    }

    /** Su señal, en un círculo como el de los controles; en azul, la que se está usando. */
    private inner class Dot(private val n: WifiNet) : View(context) {
        private val rim = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = ink; alpha = if (dark) 34 else 20 }
        override fun onDraw(c: Canvas) {
            val x = width / 2f; val y = height / 2f
            c.drawCircle(x, y, x, if (n.here) hue else rim)
            icons.wifi(c, n.bars, x, y, 24f * d, if (n.here) Color.WHITE else ink, 0.94f)
        }
    }
    private inner class Lock : View(context) {
        private val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = ink; alpha = 140; strokeWidth = 1.6f * d; strokeCap = Paint.Cap.ROUND }
        override fun onDraw(c: Canvas) {
            val x = width / 2f; val y = height / 2f
            p.style = Paint.Style.STROKE; c.drawArc(x - 3.4f * d, y - 7f * d, x + 3.4f * d, y + 0.6f * d, 180f, 180f, false, p)
            p.style = Paint.Style.FILL; c.drawRoundRect(x - 5.6f * d, y - 2.6f * d, x + 5.6f * d, y + 6f * d, 2.2f * d, 2.2f * d, p)
        }
    }

    private companion object {
        /** El mismo margen que los controles, en dp. */
        const val SIDE = ControlDeck.SIDE
        const val FIRST_MS = 1500L
        const val BEAT_MS = 4000L
        /** Lo que se espera a que el ayudante conteste antes de sacar la ventana del teléfono. */
        const val SLOW_MS = 4000L
        const val JOIN_MS = 20000L
    }
}
