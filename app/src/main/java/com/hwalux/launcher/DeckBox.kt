package com.hwalux.launcher

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.min

/**
 * Elegir y ordenar los botones sin salir del panel: una ventana de cristal que nace de donde se tocó ([from]) mientras los controles se apartan.
 * Cada cambio llega al panel al momento ([changed]).
 */
@SuppressLint("ViewConstructor", "ClickableViewAccessibility")
internal class DeckBox(ctx: Context, dark: Boolean, private val soft: Shader, private val from: RectF, wide: Boolean, remote: Boolean, start: List<Switches.Id>,
                       private val changed: (List<Switches.Id>) -> Unit, private val back: () -> Unit, private val gone: () -> Unit) : FrameLayout(ctx) {
    private val d = resources.displayMetrics.density
    private val ui = GlassUi(ctx, dark)
    private val ink = if (dark) Color.WHITE else 0xFF141A2E.toInt()
    private val glass = CardGlass(d, dark, true)
    private fun px(v: Float) = (v * d).toInt()

    private var show = 0f
    private val move = Spring { v -> show = v; invalidate() }
    private var leaving = false
    private val shape = RectF(); private val cut = Path()

    private fun line(t: String, size: Float, weight: Int, tone: Int) = TextView(context).apply { text = t; textSize = size; setTextColor(tone); typeface = Typeface.create(Typeface.DEFAULT, weight, false) }
    private fun key(t: String, weight: Int, go: () -> Unit) = line(t, 15f, weight, ui.accentText).apply {
        gravity = Gravity.CENTER; minHeight = px(44f); setPadding(px(10f), 0, px(10f), 0); maxLines = 1
        setOnClickListener { if (!leaving) { performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK); go() } }
    }
    private val told = L("Toca para cambiar, arrastra para ordenar", "Tap to change, drag to reorder")
    private val help = line(told, 13f, 400, ink).apply { alpha = 0.7f }
    /** Lleno: se dice donde estaba la ayuda, que vuelve sola. */
    private val calm = Runnable { help.text = told; help.alpha = 0.7f }
    private fun full() { performHapticFeedback(HapticFeedbackConstants.REJECT); help.text = DeckTiles.FULL; help.alpha = 1f; removeCallbacks(calm); postDelayed(calm, 2400L) }

    // De lado no hay alto para cuatro columnas ni para un pie: van ocho, y «volver» sube a la cabecera.
    private val board = DeckBoard(ctx, ui, dark, remote, start, { full() }, if (wide) 8 else 4, if (wide) 78f else 84f) { changed(it) }
    private val card = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL; clipChildren = false; setPadding(px(14f), px(12f), px(14f), px(if (wide) 4f else 6f)) }

    init {
        setWillNotDraw(false)
        val reset = key(L("Volver a los de serie", "Back to default"), 500) { board.reset() }
        val head = LinearLayout(ctx).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(px(6f), 0, 0, px(12f)) }
        val names = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        names.addView(line(L("Botones del panel", "Panel buttons"), 20f, 700, ink)); names.addView(help)
        head.addView(names, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        if (wide) head.addView(reset)
        head.addView(key(L("Listo", "Done"), 650) { leave() })
        card.addView(head); card.addView(board, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        if (!wide) card.addView(reset, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        val side = px(ControlDeck.SIDE)
        addView(card, LayoutParams(if (wide) min(px(680f), resources.displayMetrics.widthPixels - 2 * side) else MATCH_PARENT, WRAP_CONTENT, Gravity.CENTER).apply { leftMargin = side; rightMargin = side })
    }

    override fun dispatchDraw(c: Canvas) {
        val s = show; val k = s.coerceIn(0f, 1f)
        fun mid(a: Float, b: Float) = a + (b - a) * s
        shape.set(mid(from.left, card.left.toFloat()), mid(from.top, card.top.toFloat()), mid(from.right, card.right.toFloat()), mid(from.bottom, card.bottom.toFloat()))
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

    fun enter() { post { move.start(0f, 1f, 0f, 0.40f, 0.80f, 0.002f) } }
    fun leave() {
        if (leaving) return
        leaving = true; back()
        move.start(show, 0f, 0f, 0.28f, 1f, 0.01f) { gone() }
    }
    override fun onDetachedFromWindow() { super.onDetachedFromWindow(); move.cancel(); removeCallbacks(calm) }
    override fun onInterceptTouchEvent(e: MotionEvent) = leaving
    /** Fuera del cristal se cierra: ya está todo guardado. */
    override fun onTouchEvent(e: MotionEvent): Boolean { if (e.actionMasked == MotionEvent.ACTION_UP && !shape.contains(e.x, e.y)) leave(); return true }
    override fun dispatchKeyEvent(e: KeyEvent): Boolean {
        if (e.keyCode != KeyEvent.KEYCODE_BACK) return super.dispatchKeyEvent(e)
        if (e.action == KeyEvent.ACTION_UP) leave()
        return true
    }
}
