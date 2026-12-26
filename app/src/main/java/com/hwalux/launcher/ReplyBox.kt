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
import android.text.InputType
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
import android.widget.TextView
import kotlin.math.max

/**
 * Responder a un mensaje desde el panel: una tarjeta de cristal encima del teclado, con lo último que se dijo y dónde escribir.
 * Es una ventana aparte porque el panel se dibuja a mano y no tiene campos de texto. [send] devuelve si salió; [gone], al cerrarse.
 * Lo escrito no se guarda ni se apunta en ningún sitio.
 */
@SuppressLint("ViewConstructor", "ClickableViewAccessibility")
internal class ReplyBox(ctx: Context, private val dark: Boolean, private val soft: Shader, title: String, last: CharSequence, hint: CharSequence?,
                        private val send: (String) -> Boolean, private val gone: () -> Unit) : FrameLayout(ctx) {
    private val d = resources.displayMetrics.density
    private val ink = if (dark) Color.WHITE else 0xFF141A2E.toInt()
    private val glass = CardGlass(d, dark)
    private val box = RectF()
    private val field = EditText(ctx)
    private val said = TextView(ctx)
    private var leaving = false
    private var show = 0f
    private val move = Spring { v -> show = v; pose() }
    /** Lo que tapa el teclado; hasta que se sabe, la tarjeta espera por encima de la mitad de la pantalla. */
    private var low = -1f
    private var lift = 0f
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
        card.orientation = LinearLayout.VERTICAL; card.setWillNotDraw(false); card.setPadding(px(16f), px(13f), px(8f), px(8f))
        fun text(size: Float, weight: Int, a: Int) = TextView(ctx).apply { textSize = size; setTextColor(ink); alpha = a / 255f; typeface = Typeface.create(Typeface.DEFAULT, weight, false); setPadding(0, 0, px(8f), 0) }
        card.addView(text(13f, 600, 255).apply { text = title; maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END })
        if (last.isNotEmpty()) card.addView(text(13.5f, 400, 185).apply { text = last; maxLines = 3; ellipsize = android.text.TextUtils.TruncateAt.END; setPadding(0, px(3f), px(8f), 0) })
        val row = LinearLayout(ctx).apply { gravity = Gravity.BOTTOM }
        field.apply {
            background = null; textSize = 16f; setTextColor(ink); setHintTextColor(ink and 0xFFFFFF or (0x8C shl 24)); this.hint = hint ?: L("Escribe una respuesta", "Write a reply")
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES or InputType.TYPE_TEXT_FLAG_AUTO_CORRECT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            imeOptions = EditorInfo.IME_FLAG_NO_EXTRACT_UI or EditorInfo.IME_FLAG_NO_FULLSCREEN; maxLines = 4; setPadding(0, px(10f), px(8f), px(11f))
        }
        row.addView(field, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        row.addView(Arrow(ctx), LinearLayout.LayoutParams(px(44f), px(44f)))
        card.addView(row, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = px(4f) })
        said.apply { textSize = 13f; setTextColor(if (dark) 0xFFFF8A80.toInt() else 0xFFD93025.toInt()); visibility = View.GONE; setPadding(0, 0, px(8f), px(6f)) }
        card.addView(said)
        addView(card, LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { leftMargin = px(12f); rightMargin = px(12f) })
        setWillNotDraw(false)
        setOnApplyWindowInsetsListener { _, i ->
            val k = i.getInsets(WindowInsets.Type.ime()).bottom
            if (k > 0 && k.toFloat() != low) { val first = low < 0f; low = k.toFloat(); val to = goal(); if (first && show < 0.05f) { lift = to; pose() } else rise.start(lift, to, 0f, 0.30f, 1f, 0.5f) }
            i
        }
        card.addOnLayoutChangeListener { _, _, t, _, b, _, ot, _, ob -> if (b - t != ob - ot) { rise.cancel(); lift = goal(); pose() } }
    }

    private fun goal(): Float { val h = height.toFloat(); return max(60f * d, (if (low > 0f) h - low - 10f * d else h * 0.50f) - card.height) }
    private fun pose() {
        val s = show.coerceIn(0f, 1f)
        card.translationY = lift + (1f - s) * 40f * d; card.alpha = s; card.invalidate()
        setBackgroundColor((92 * s).toInt() shl 24)
    }

    fun enter() {
        card.alpha = 0f
        post {
            lift = goal(); field.requestFocus()
            context.getSystemService(InputMethodManager::class.java).showSoftInput(field, 0)
            move.start(0f, 1f, 0f, 0.32f, 0.9f, 0.003f)
        }
    }
    fun leave() {
        if (leaving) return
        leaving = true
        context.getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(windowToken, 0)
        move.start(show, 0f, 0f, 0.24f, 1f, 0.01f) { gone() }
    }

    private fun go() {
        val t = field.text.toString().trim(); if (t.isEmpty() || leaving) return
        if (send(t)) { performHapticFeedback(HapticFeedbackConstants.CONFIRM); leave() }
        else { performHapticFeedback(HapticFeedbackConstants.REJECT); said.text = L("No se pudo enviar. Ábrelo en su app.", "It could not be sent. Open it in its app."); said.visibility = View.VISIBLE }
    }

    override fun onTouchEvent(e: MotionEvent): Boolean { if (e.actionMasked == MotionEvent.ACTION_UP) leave(); return true }
    override fun dispatchKeyEvent(e: KeyEvent): Boolean {
        if (e.keyCode != KeyEvent.KEYCODE_BACK) return super.dispatchKeyEvent(e)
        if (e.action == KeyEvent.ACTION_UP) leave()
        return true
    }

    /** El botón de enviar: una flecha en un círculo azul-morado. */
    private inner class Arrow(ctx: Context) : View(ctx) {
        private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF5A63F2.toInt() }
        private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; style = Paint.Style.STROKE; strokeWidth = 2.1f * d; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
        private val tip = Path()
        init { contentDescription = L("Enviar", "Send"); setOnClickListener { go() } }
        override fun onDraw(c: Canvas) {
            val x = width / 2f; val y = height / 2f
            c.drawCircle(x, y, 18f * d, fill)
            c.drawLine(x, y + 7f * d, x, y - 6.5f * d, line)
            tip.reset(); tip.moveTo(x - 5.5f * d, y - 1f * d); tip.lineTo(x, y - 6.5f * d); tip.lineTo(x + 5.5f * d, y - 1f * d); c.drawPath(tip, line)
        }
    }
}
