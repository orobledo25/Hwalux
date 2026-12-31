package com.hwalux.launcher

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.Editable
import android.text.InputType
import android.text.SpannableStringBuilder
import android.text.TextUtils
import android.text.TextWatcher
import android.text.style.StyleSpan
import android.util.Log
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowInsets
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import kotlin.math.max
import kotlin.math.min

/**
 * Responder a un mensaje desde el panel, en su propia tarjeta: sale en el sitio [from] de la que se tocó, con la conversación y dónde
 * escribir, y solo sube si el teclado la tapa. Los demás avisos se apartan mientras tanto.
 * Es una ventana aparte porque el panel se dibuja a mano y no tiene campos de texto. [send] devuelve si salió; [back], al empezar a irse;
 * [gone], al cerrarse. Lo escrito solo se conserva en memoria, en [draft], para no perderlo si se toca fuera sin querer.
 */
@SuppressLint("ViewConstructor", "ClickableViewAccessibility")
internal class ReplyBox(ctx: Context, private val dark: Boolean, private val soft: Shader, n: LockAlert, private val from: RectF, hint: CharSequence?,
                        private val send: (String) -> Boolean, private val back: () -> Unit, private val gone: () -> Unit) : FrameLayout(ctx) {
    private val d = resources.displayMetrics.density
    private val ink = if (dark) Color.WHITE else 0xFF141A2E.toInt()
    private val glass = CardGlass(d, dark, true)
    private val box = RectF()
    private val key = n.key
    private val flat = resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE
    private val field = EditText(ctx)
    private val said = TextView(ctx)
    private val arrow = Arrow(ctx)
    private val talk = Talk(ctx)
    private var leaving = false
    private var show = 0f
    private val move = Spring { v -> show = v; pose() }
    /** Lo que tapa el teclado. */
    private var low = 0f
    private var lift = from.top
    private val rise = Spring { v -> lift = v; pose() }

    private val card = object : LinearLayout(ctx) {
        override fun onDraw(c: Canvas) {
            box.set(0f, 0f, width.toFloat(), height.toFloat())
            // El fondo desenfocado está en coordenadas de la pantalla.
            c.save(); c.translate(-x, -y); box.offset(x, y); glass.draw(c, box, 24f * d, soft, 1f, 0f, 0f); c.restore()
        }
    }

    init {
        fun px(v: Float) = (v * d).toInt()
        card.orientation = LinearLayout.VERTICAL; card.setWillNotDraw(false); card.setPadding(px(13f), px(12f), px(13f), px(12f))
        // La cabecera, con las medidas de la tarjeta de la que sale: así parece la misma.
        val head = LinearLayout(ctx).apply { gravity = Gravity.CENTER_VERTICAL }
        head.addView(Face(ctx, n), LinearLayout.LayoutParams(px(41f), px(41f)))
        val names = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL; setPadding(px(9f), 0, px(8f), 0) }
        fun line(t: String, size: Float, weight: Int, a: Float) = names.addView(TextView(ctx).apply { text = t; textSize = size; setTextColor(ink); alpha = a; maxLines = 1; ellipsize = TextUtils.TruncateAt.END; typeface = Typeface.create(Typeface.DEFAULT, weight, false) })
        line(n.title, 15f, 600, 1f); if (n.app.isNotEmpty() && n.app != n.title) line(n.app, 12.5f, 400, 0.62f)
        head.addView(names, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f)); card.addView(head)
        // Lo último que se dijo, entero: si no cabe, se desliza, y empieza por el final.
        val t = SpannableStringBuilder()
        (n.more?.lines?.takeIf { it.isNotEmpty() } ?: listOf("" to n.text)).forEach { (who, what) ->
            if (t.isNotEmpty()) t.append("\n")
            val at = t.length
            if (who.isNotEmpty()) { t.append(who).append("  "); t.setSpan(StyleSpan(Typeface.BOLD), at, at + who.length, 0) }
            t.append(what)
        }
        talk.addView(TextView(ctx).apply { text = t; textSize = 14.5f; setTextColor(ink); alpha = 0.88f; setLineSpacing(4f * d, 1f) })
        card.addView(talk, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = px(9f); leftMargin = px(3f) })
        // Dónde se escribe se ve: una píldora clara con la flecha dentro.
        val row = LinearLayout(ctx).apply { gravity = Gravity.BOTTOM; background = GradientDrawable().apply { cornerRadius = 22f * d; setColor(if (dark) 0x2EFFFFFF else 0x99FFFFFF.toInt()) } }
        field.apply {
            background = null; textSize = 16f; setTextColor(ink); setHintTextColor(ink and 0xFFFFFF or (0x8C shl 24)); this.hint = hint ?: L("Escribe una respuesta", "Write a reply")
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES or InputType.TYPE_TEXT_FLAG_AUTO_CORRECT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            imeOptions = EditorInfo.IME_FLAG_NO_EXTRACT_UI or EditorInfo.IME_FLAG_NO_FULLSCREEN; maxLines = 4; setPadding(px(16f), px(11f), px(6f), px(11f))
            draft?.let { (k, s) -> if (k == key) { setText(s); setSelection(s.length) } }
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun afterTextChanged(s: Editable?) { arrow.invalidate(); said.visibility = View.GONE }
            })
        }
        row.addView(field, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        row.addView(arrow, LinearLayout.LayoutParams(px(44f), px(44f)))
        card.addView(row, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = px(11f) })
        said.apply { textSize = 13f; setTextColor(if (dark) 0xFFFF8A80.toInt() else 0xFFD93025.toInt()); visibility = View.GONE; setPadding(px(4f), px(6f), px(4f), 0) }
        card.addView(said)
        val side = from.left.toInt()
        addView(card, if (flat) LayoutParams(from.width().toInt(), WRAP_CONTENT).apply { leftMargin = side } else LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { leftMargin = side; rightMargin = side })
        // De lado el teclado se queda con media pantalla: la conversación no cabe.
        if (flat) talk.visibility = View.GONE
        setOnApplyWindowInsetsListener { _, i ->
            val k = i.getInsets(WindowInsets.Type.ime()).bottom.toFloat()
            if (k != low && !leaving) { low = k; talk.requestLayout(); settle() }
            i
        }
        card.addOnLayoutChangeListener { _, _, t0, _, b, _, ot, _, ob -> if (b - t0 != ob - ot && !leaving) settle() }
    }

    /** Donde estaba, o lo justo más arriba para que el teclado no la tape. */
    private fun goal(): Float = max((if (flat) 12f else TOP) * d, min(from.top, height - low - 10f * d - card.height))
    private fun settle() {
        if (height == 0 || card.height == 0) return
        val to = goal()
        if (show < 0.02f) { rise.cancel(); lift = to; pose() } else rise.start(lift, to, 0f, 0.30f, 1f, 0.5f)
    }
    private fun pose() {
        val s = show.coerceIn(0f, 1f)
        card.translationY = from.top + (lift - from.top) * s; card.alpha = min(1f, s * 1.6f); card.invalidate()
    }

    fun enter() {
        card.alpha = 0f
        post { settle(); field.requestFocus(); move.start(0f, 1f, 0f, 0.34f, 0.92f, 0.003f); if (hasWindowFocus()) type(0) }
    }
    /** Pedido antes de que la ventana tenga el foco, Android no lo saca y no avisa. */
    override fun onWindowFocusChanged(on: Boolean) { super.onWindowFocusChanged(on); if (on) type(0) }
    private fun type(again: Int) {
        if (leaving || !isAttachedToWindow || low > 0f) return
        field.requestFocus()
        val asked = context.getSystemService(InputMethodManager::class.java).showSoftInput(field, 0)
        if (again > 0) Log.i(Shade.TAG, "el teclado no salía; se pide otra vez: $asked")
        if (again < 3) postDelayed({ type(again + 1) }, 260L)
    }
    fun leave() {
        if (leaving) return
        leaving = true
        val t = field.text.toString(); draft = if (t.isBlank()) null else key to t
        context.getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(windowToken, 0)
        rise.cancel(); back()
        move.start(show, 0f, 0f, 0.26f, 1f, 0.01f) { gone() }
    }

    private fun go() {
        val t = field.text.toString().trim(); if (t.isEmpty() || leaving) return
        if (send(t)) { performHapticFeedback(HapticFeedbackConstants.CONFIRM); field.setText(""); leave() }
        else { performHapticFeedback(HapticFeedbackConstants.REJECT); said.text = L("No se pudo enviar. Ábrelo en su app.", "It could not be sent. Open it in its app."); said.visibility = View.VISIBLE }
    }

    override fun onTouchEvent(e: MotionEvent): Boolean { if (e.actionMasked == MotionEvent.ACTION_UP) leave(); return true }
    override fun dispatchKeyEvent(e: KeyEvent): Boolean {
        if (e.keyCode != KeyEvent.KEYCODE_BACK) return super.dispatchKeyEvent(e)
        if (e.action == KeyEvent.ACTION_UP) leave()
        return true
    }

    /** La conversación, sin pasar de lo que deja libre el teclado. */
    private inner class Talk(ctx: Context) : ScrollView(ctx) {
        init { isVerticalScrollBarEnabled = false; overScrollMode = View.OVER_SCROLL_NEVER; isVerticalFadingEdgeEnabled = true; setFadingEdgeLength((14f * d).toInt()) }
        override fun onMeasure(w: Int, h: Int) {
            val screen = resources.displayMetrics.heightPixels; val free = screen - (if (low > 0f) low else screen * 0.42f) - (TOP + 170f) * d
            super.onMeasure(w, MeasureSpec.makeMeasureSpec(min(free, screen * 0.30f).coerceAtLeast(44f * d).toInt(), MeasureSpec.AT_MOST))
        }
        override fun onLayout(ch: Boolean, l: Int, t: Int, r: Int, b: Int) { super.onLayout(ch, l, t, r, b); if (ch) scrollTo(0, max(0, getChildAt(0).height - height)) }
    }

    /** Quien escribe y, en su esquina, la app; o solo el icono de la app. */
    private inner class Face(ctx: Context, private val n: LockAlert) : View(ctx) {
        private val cut = Path()
        private fun put(c: Canvas, i: android.graphics.drawable.Drawable, x: Float, y: Float, s: Float, r: Float) {
            cut.reset(); cut.addRoundRect(x, y, x + s, y + s, r, r, Path.Direction.CW); i.setBounds(x.toInt(), y.toInt(), (x + s).toInt(), (y + s).toInt())
            c.save(); c.clipPath(cut); i.draw(c); c.restore()
        }
        override fun onDraw(c: Canvas) {
            val f = n.more?.face; val s = 38f * d
            if (f != null) { put(c, f, 0f, 0f, s, s / 2f); n.icon?.let { put(c, it, 24f * d, 24f * d, 17f * d, 5f * d) } } else n.icon?.let { put(c, it, 0f, 0f, s, 10f * d) }
        }
    }

    /** El botón de enviar: una flecha en un círculo azul, apagado hasta que hay algo escrito. */
    private inner class Arrow(ctx: Context) : View(ctx) {
        private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
        private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 2.1f * d; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
        private val tip = Path()
        init { contentDescription = L("Enviar", "Send"); setOnClickListener { go() } }
        override fun onDraw(c: Canvas) {
            val x = width / 2f; val y = height / 2f; val on = field.text.isNotBlank()
            fill.color = if (on) 0xFF4F71FF.toInt() else ink and 0xFFFFFF or (0x1C shl 24); line.color = if (on) Color.WHITE else ink and 0xFFFFFF or (0x80 shl 24)
            c.drawCircle(x, y, 17.5f * d, fill)
            c.drawLine(x, y + 7f * d, x, y - 6.5f * d, line)
            tip.reset(); tip.moveTo(x - 5.5f * d, y - 1f * d); tip.lineTo(x, y - 6.5f * d); tip.lineTo(x + 5.5f * d, y - 1f * d); c.drawPath(tip, line)
        }
    }

    private companion object {
        /** Lo que queda libre arriba, con la hora del panel, en dp. */
        const val TOP = 88f
        /** Lo último sin enviar y en qué aviso. Nunca sale de la memoria. */
        var draft: Pair<String, String>? = null
    }
}
