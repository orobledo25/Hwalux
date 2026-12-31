package com.hwalux.launcher

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.min

/** Las piezas del editor del bloqueo: enseñan cada opción con su dibujo, con poco color y quietas mientras no se tocan. */
internal object EditorTone {
    /** El azul-morado de la marca, para lo poco que lleva color. */
    fun from(dark: Boolean) = if (dark) 0xFF8FD0FF.toInt() else 0xFF2F7BFF.toInt()
    fun to(dark: Boolean) = if (dark) 0xFFB0A4FF.toInt() else 0xFF8A63F6.toInt()
}

/** Con la letra del teléfono grande, encoge lo justo para que [t] quepa en [room] px sin cortarse. */
internal fun TextView.snug(t: String, room: Float) {
    val w = paint.measureText(t)
    if (w > room) setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, textSize * room / w)
}

/** Las páginas: solo sus nombres, y una raya de luz que va de uno a otro. */
internal class EditorTabs(ctx: Context, private val ui: GlassUi, names: List<String>, start: Int, private val onTurn: (Int) -> Unit) : LinearLayout(ctx) {
    private val tabs = ArrayList<TextView>()
    private var now = start
    private var at = start.toFloat()
    private val move = Spring { v -> at = v; invalidate() }
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val normal = Typeface.create(Typeface.DEFAULT, 400, false); private val strong = Typeface.create(Typeface.DEFAULT, 600, false)

    init {
        gravity = Gravity.CENTER; setWillNotDraw(false)
        for ((i, n) in names.withIndex()) {
            val t = object : TextView(ctx) {
                override fun getAccessibilityClassName(): CharSequence = "android.widget.Button"
            }
            t.text = n; t.textSize = 15f; t.gravity = Gravity.CENTER; t.maxLines = 1
            // El ancho del elegido, que va en negrita, para que los demás no se corran al cambiar.
            t.typeface = strong; val w = t.paint.measureText(n)
            t.setOnClickListener { if (i != now) { t.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK); now = i; dress(); move.start(at, i.toFloat(), 0f, 0.32f, 0.86f, 0.002f); onTurn(i) } }
            tabs.add(t); addView(t, LayoutParams((w + 34f * ui.d).toInt(), ui.px(40f)))
        }
        dress()
    }
    private fun dress() { for ((i, t) in tabs.withIndex()) { t.isSelected = i == now; t.typeface = if (i == now) strong else normal; t.setTextColor(if (i == now) ui.text else ui.text2) } }

    override fun onDraw(c: Canvas) {
        if (tabs.isEmpty()) return
        fun mid(i: Int) = tabs[i.coerceIn(0, tabs.size - 1)].let { (it.left + it.right) / 2f }
        val a = at.toInt(); val x = mid(a) + (mid(a + 1) - mid(a)) * (at - a); val y = height - 4f * ui.d; val half = 8f * ui.d
        p.shader = LinearGradient(x - half, 0f, x + half, 0f, EditorTone.from(ui.dark), EditorTone.to(ui.dark), Shader.TileMode.CLAMP)
        c.drawRoundRect(x - half, y - 1.25f * ui.d, x + half, y + 1.25f * ui.d, 1.25f * ui.d, 1.25f * ui.d, p)
    }
    override fun onDetachedFromWindow() { move.cancel(); super.onDetachedFromWindow() }
}

/** Una hora en pequeño, con las cifras de verdad de cada forma. */
private class ClockGlyph(ctx: Context, private val ui: GlassUi, style: Int, /** null: solo la forma; si no, también su material. */ private val flat: Boolean?) : View(ctx) {
    var style = style
        set(v) { if (field != v) { field = v; path = null; invalidate() } }
    private val p = Paint(Paint.ANTI_ALIAS_FLAG); private var path: Path? = null; private val box = RectF()
    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) { path = null }

    /** Las proporciones del bloqueo con el tamaño y el grosor de partida, para una cifra de ancho 1. */
    private fun make(): Path {
        val body = 1f + (if (flat == false) 0.08f else LockLook.BODY)
        val rows = if (LockLook.tall(style)) listOf("10:24") else listOf("10", "24")
        fun cells(w: Float) = when (style) {
            LockLook.TALL -> Numerals.Cells(w, w * 3.7f, w * LockLook.SLIM_GAP, 0f, w * LockLook.SLIM * body, slim = true, sleek = true)
            LockLook.BLOCK -> Numerals.Cells(w, w * 2.15f, w * 0.14f, w * 0.15f, w * (1f - LockLook.slot(LockLook.WEIGHT)) / 2f, block = true)
            LockLook.DROPS -> Numerals.Cells(w, w * 8.88f / 4.88f, w * 0.34f, w * 0.34f, w * 0.88f / 4.88f, dots = true)
            else -> Numerals.Cells(w, w * 1.33f, w * 0.15f, w * 0.135f, w * 0.25f * body)
        }
        val one = cells(100f); val wide = Numerals.width(rows[0], one); val tall = rows.size * one.h + (rows.size - 1) * one.gapY
        val room = 2f * ui.d; val k = min((width - 2f * room) / wide, (height - 2f * room) / tall); val s = cells(100f * k)
        val made = Numerals.path(rows, s, (width - wide * k) / 2f, (height - tall * k) / 2f)
        if (s.block || s.sleek) return made
        // Las demás son el recorrido de un trazo: aquí se pasa a figura, para rellenarlas todas igual.
        p.reset(); p.isAntiAlias = true; p.style = Paint.Style.STROKE; p.strokeWidth = s.stem; p.strokeCap = Paint.Cap.ROUND; p.strokeJoin = Paint.Join.ROUND
        val full = Path(); p.getFillPath(made, full); return full
    }

    override fun onDraw(c: Canvas) {
        if (width == 0 || height == 0) return
        val f = path ?: make().also { path = it }
        val d = ui.d; f.computeBounds(box, true); p.reset(); p.isAntiAlias = true
        if (flat == null) { p.color = ui.text; c.drawPath(f, p); return }
        fun sweep(vararg colors: Int) = LinearGradient(box.left, box.top, box.right, box.bottom, colors, null, Shader.TileMode.CLAMP)
        val dark = ui.dark
        if (flat) {
            // La lámina: pareja, con la franja de luz y un filo fino.
            p.shader = if (dark) sweep(0xB3A9CFFF.toInt(), 0xE6E4EEFF.toInt(), 0xB3C4B2FF.toInt()) else sweep(0xB35C8FF2.toInt(), 0xCC8FB4FF.toInt(), 0xB39A7BF0.toInt())
            c.drawPath(f, p)
            p.shader = null; p.style = Paint.Style.STROKE; p.strokeWidth = 0.7f * d; p.color = if (dark) 0xCCFFFFFF.toInt() else 0x99FFFFFF.toInt(); c.drawPath(f, p)
        } else {
            // Con relieve: sombra debajo, luz por arriba a la izquierda y sombra por dentro al otro lado.
            p.color = 0x40000000; c.save(); c.translate(0f, 1.2f * d); c.drawPath(f, p); c.restore()
            p.color = Color.BLACK // opaco: la transparencia de la sombra se le quedaba al degradado
            p.shader = if (dark) sweep(0xFFA9C4FF.toInt(), 0xFFB4BCFF.toInt(), 0xFFC0B0FA.toInt()) else sweep(0xFF5F8CF0.toInt(), 0xFF7383EE.toInt(), 0xFF8C74E6.toInt())
            c.drawPath(f, p); p.shader = null
            c.save(); c.clipPath(f); p.style = Paint.Style.STROKE; p.strokeWidth = 0.8f * d
            c.translate(-0.2f * d, -0.25f * d); p.color = 0x8C1A2560.toInt(); c.drawPath(f, p)
            c.translate(0.4f * d, 0.5f * d); p.color = 0xE6FFFFFF.toInt(); c.drawPath(f, p); c.restore()
        }
    }
}

/** Una opción con su dibujo y su nombre; la elegida, sobre una placa tenue. */
internal class EditorTile(ctx: Context, ui: GlassUi, name: String, style: Int, flat: Boolean?, /** Ancho que le toca, en px. */ room: Float, onPick: () -> Unit) : LinearLayout(ctx) {
    private val glyph = ClockGlyph(ctx, ui, style, flat)
    private val label = TextView(ctx)
    private val ink = ui.text; private val soft = ui.text2; private val faint = if (flat == null) 0.55f else 0.72f
    private val plate = GradientDrawable().apply { cornerRadius = 20f * ui.d; setColor(if (ui.dark) 0x21FFFFFF else 0x8CFFFFFF.toInt()) }
    var style: Int
        get() = glyph.style
        set(v) { glyph.style = v }

    init {
        orientation = VERTICAL; gravity = Gravity.CENTER; background = plate; contentDescription = name; isFocusable = true
        setPadding(0, ui.px(12f), 0, ui.px(9f))
        addView(glyph, LayoutParams(MATCH_PARENT, ui.px(if (flat == null) 55f else 50f)))
        label.text = name; label.textSize = 12f; label.gravity = Gravity.CENTER; label.maxLines = 1; label.snug(name, room - 8f * ui.d)
        label.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        addView(label, LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = ui.px(8f) })
        setOnClickListener { performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK); onPick() }
        setSelected(false)
    }
    override fun setSelected(on: Boolean) {
        super.setSelected(on)
        plate.alpha = if (on) 255 else 0; glyph.alpha = if (on) 1f else faint; label.setTextColor(if (on) ink else soft)
    }
    override fun getAccessibilityClassName(): CharSequence = "android.widget.RadioButton"
    override fun onInitializeAccessibilityNodeInfo(n: AccessibilityNodeInfo) { super.onInitializeAccessibilityNodeInfo(n); n.isCheckable = true; n.isChecked = isSelected }
}
