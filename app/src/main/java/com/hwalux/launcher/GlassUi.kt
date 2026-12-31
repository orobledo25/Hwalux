package com.hwalux.launcher

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.RenderNode
import android.graphics.RuntimeShader
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.SystemClock
import android.text.TextUtils
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.animation.PathInterpolator
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.roundToInt

/**
 * Fondo de luz inmersiva con cristal real detrás de las tarjetas registradas
 * (desenfoque + refracción del borde), para las pantallas propias de la app.
 */
class GlassBackdrop(context: Context, var dark: Boolean) : View(context) {
    private val start = SystemClock.elapsedRealtime()
    private val light = RuntimeShader(Shaders.LIGHT)
    private val bgPaint = Paint().apply { shader = light }
    private val bgNode = RenderNode("ui-bg")
    private val glassNode = RenderNode("ui-glass")
    private val glass = GlassMaterial()
    private val cards = ArrayList<View>()
    private val d = resources.displayMetrics.density
    var paused = false
    var palette = Palettes.index(context)
    /** La barra flotante enseña lo que hay debajo: cuando el fondo se mueve, ella también se repinta. */
    private val tick = Runnable { invalidate(); (parent as? FloatStage)?.invalidate() }

    fun register(v: View) { cards.add(v) }
    /** La página cambia y el fondo se queda, para que la luz no salte. */
    fun forget() { cards.clear() }

    override fun onDraw(canvas: Canvas) {
        val w = width; val h = height
        if (w == 0 || h == 0) return
        val t = (SystemClock.elapsedRealtime() - start) / 1000f
        // A media resolución: todo es luz difusa y desenfoque, y a pantalla completa no daba tiempo al desplazarse.
        val k = SCALE; val sw = (w * k).toInt().coerceAtLeast(1); val sh = (h * k).toInt().coerceAtLeast(1)
        bgNode.setPosition(0, 0, sw, sh)
        val bc = bgNode.beginRecording(sw, sh)
        light.setFloatUniform("iResolution", sw.toFloat(), sh.toFloat())
        light.setFloatUniform("iTime", t)
        light.setFloatUniform("iTilt", 0f, 0f)
        light.setFloatUniform("iPage", 0.3f)
        light.setFloatUniform("iDark", if (dark) 1f else 0f)
        Palettes.apply(light, palette, dark)
        bc.drawPaint(bgPaint)
        bgNode.endRecording()

        glass.clear()
        glass.dark = dark
        glass.refractPx = 16f * d * k
        glass.bezelPx = 14f * d * k
        glass.scale = k
        glass.tint = if (dark) 0.10f else 0.34f
        glass.chroma = 0.05f
        glass.phase = t
        glass.shadow = 0.5f
        val me = IntArray(2); getLocationInWindow(me)
        val loc = IntArray(2)
        val r = RectF()
        for (c in cards) {
            if (!c.isShown || c.width == 0) continue
            c.getLocationInWindow(loc)
            r.set((loc[0] - me[0]).toFloat(), (loc[1] - me[1]).toFloat(), (loc[0] - me[0] + c.width).toFloat(), (loc[1] - me[1] + c.height).toFloat())
            if (r.bottom < 0 || r.top > h) continue
            r.left *= k; r.top *= k; r.right *= k; r.bottom *= k
            if (!glass.add(r, 24f * d * k)) break
        }
        glassNode.setPosition(0, 0, sw, sh)
        glassNode.setRenderEffect(glass.effect(22f * d * k, 0f, 0f))
        val gc = glassNode.beginRecording(sw, sh)
        gc.drawRenderNode(bgNode)
        glassNode.endRecording()
        canvas.save(); canvas.scale(w / sw.toFloat(), h / sh.toFloat())
        canvas.drawRenderNode(bgNode)
        canvas.drawRenderNode(glassNode)
        canvas.restore()
        // Uno solo en espera: cada redibujado por otro motivo añadía una cadena más.
        removeCallbacks(tick)
        if (!paused) postDelayed(tick, 33)
    }

    private companion object { const val SCALE = 0.5f }
}

/** Colores y piezas de interfaz con estilo HarmonyOS sobre cristal. */
class GlassUi(private val ctx: Context, val dark: Boolean) {
    val d = ctx.resources.displayMetrics.density
    val text = if (dark) Color.WHITE else 0xFF16181D.toInt()
    val text2 = if (dark) 0x99FFFFFF.toInt() else 0x99000000.toInt()
    val accent = if (dark) 0xFF4D8DFF.toInt() else 0xFF0A59F7.toInt()
    /** El mismo azul para textos: más claro en oscuro, que se lee sobre un fondo azul. */
    val accentText = if (dark) 0xFFA6C8FF.toInt() else accent
    val danger = 0xFFE84026.toInt()
    val divider = if (dark) 0x1FFFFFFF else 0x14000000

    fun px(v: Float) = (v * d).roundToInt()

    fun largeTitle(t: String) = TextView(ctx).apply {
        text = t; textSize = 30f; setTextColor(this@GlassUi.text)
        typeface = Typeface.create(Typeface.DEFAULT, 700, false)
        setPadding(px(8f), px(8f), px(8f), px(2f))
    }

    /** El nombre de Hwalux con su logo al lado, del alto de los títulos de las demás pestañas. */
    fun brandTitle(): LinearLayout = LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
        setPadding(px(8f), px(8f), px(8f), px(2f))
        addView(BrandLogo(ctx), LinearLayout.LayoutParams(px(34f), px(34f)).apply { rightMargin = px(10f) })
        val name = android.text.SpannableString("Hwalux")
        fun weight(w: Int, from: Int, to: Int) = name.setSpan(android.text.style.TypefaceSpan(Typeface.create(Typeface.DEFAULT, w, false)), from, to, 0)
        weight(700, 0, 3); weight(200, 3, 6)
        addView(TextView(ctx).apply { text = name; textSize = 30f; letterSpacing = -0.02f; setTextColor(this@GlassUi.text) })
    }

    /** Fichas en fila; si no caben, se desplazan de lado. */
    fun chips(names: List<String>, chosen: Int, onPick: (Int) -> Unit): View {
        val line = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; setPadding(px(4f), px(10f), px(4f), px(2f)) }
        for (i in names.indices) line.addView(TextView(ctx).apply {
            val on = i == chosen
            text = names[i]; textSize = 14f; maxLines = 1; gravity = Gravity.CENTER; isSelected = on; minHeight = px(38f)
            typeface = Typeface.create(Typeface.DEFAULT, if (on) 600 else 450, false); setTextColor(if (on) Color.WHITE else this@GlassUi.text)
            setPadding(px(15f), 0, px(15f), 0)
            background = GradientDrawable().apply {
                cornerRadius = 19f * d
                if (on) setColor(0xFF4F62FF.toInt()) else { setColor(if (dark) 0x1FFFFFFF else 0x55FFFFFF); setStroke(px(1f).coerceAtLeast(1), if (dark) 0x2EFFFFFF else 0x80FFFFFF.toInt()) }
            }
            setOnClickListener { if (!on) { performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK); onPick(i) } }
        }, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { rightMargin = px(8f) })
        val roll = android.widget.HorizontalScrollView(ctx).apply { isHorizontalScrollBarEnabled = false; clipToPadding = false; addView(line) }
        // La elegida, a la vista desde el principio.
        roll.post { line.getChildAt(chosen)?.let { v -> roll.scrollTo((v.left - (roll.width - v.width) / 2).coerceAtLeast(0), 0) } }
        return roll
    }

    fun subtitle(t: String) = TextView(ctx).apply {
        text = t; textSize = 14f; setTextColor(text2)
        setPadding(px(8f), 0, px(8f), px(8f))
    }

    fun section(t: String) = TextView(ctx).apply {
        text = t; textSize = 13f; setTextColor(text2)
        typeface = Typeface.create(Typeface.DEFAULT, 500, false)
        setPadding(px(18f), px(20f), px(18f), px(8f))
    }

    /** Tarjeta transparente: el cristal lo dibuja [GlassBackdrop]. */
    fun card(): LinearLayout = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(px(16f), px(4f), px(16f), px(4f))
        clipToPadding = false; clipChildren = false
        background = GradientDrawable().apply {
            cornerRadius = 24f * d
            setColor(if (dark) 0x14FFFFFF else 0x33FFFFFF)
            setStroke(px(1f).coerceAtLeast(1), if (dark) 0x2EFFFFFF else 0x66FFFFFF)
        }
    }

    fun lp(): LinearLayout.LayoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT)

    fun dividerView(): View = View(ctx).apply {
        setBackgroundColor(divider)
        layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, px(0.7f).coerceAtLeast(1))
    }

    /** Fila con título, subtítulo opcional y un control a la derecha. */
    fun row(title: String, sub: String?, trailing: View?, onClick: (() -> Unit)? = null, color: Int = text): LinearLayout {
        val r = if (trailing is Segments) SegmentRow(ctx, title, sub, trailing) else LinearLayout(ctx)
        r.orientation = LinearLayout.HORIZONTAL
        r.gravity = Gravity.CENTER_VERTICAL
        r.minimumHeight = px(56f)
        r.setPadding(0, px(8f), 0, px(8f))
        val texts = LinearLayout(ctx)
        texts.orientation = LinearLayout.VERTICAL
        texts.addView(TextView(ctx).apply { text = title; textSize = 16f; setTextColor(if (color == accent) accentText else color) })
        if (sub != null) texts.addView(TextView(ctx).apply { text = sub; textSize = 13f; setTextColor(text2) })
        r.addView(texts, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        if (trailing is HgSwitch) trailing.contentDescription = title
        // Con aire: los textos largos llegaban a tocar el interruptor.
        if (trailing != null) r.addView(trailing, ((trailing.layoutParams as? LinearLayout.LayoutParams) ?: LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT)).apply { if (leftMargin == 0) leftMargin = px(14f) })
        if (onClick != null) {
            r.isClickable = true
            r.setOnClickListener { onClick() }
            if (trailing == null) r.addView(chevron())
        }
        return r
    }

    /** Cuadro de color redondeado con un icono blanco, como en los ajustes de HarmonyOS. */
    fun iconBadge(glyph: Int, badgeColor: Int): View = object : View(ctx) {
        private val fill = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { color = badgeColor }
        private val gp = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            style = android.graphics.Paint.Style.STROKE; strokeCap = android.graphics.Paint.Cap.ROUND
            strokeJoin = android.graphics.Paint.Join.ROUND; this.color = Color.WHITE
        }
        override fun onDraw(c: android.graphics.Canvas) {
            val s = height.toFloat()
            val r = android.graphics.RectF(0f, 0f, s, s)
            c.drawRoundRect(r, s * 0.3f, s * 0.3f, fill)
            Glyphs.draw(c, glyph, s / 2, s / 2, s * 0.62f, gp)
        }
    }.apply {
        layoutParams = LinearLayout.LayoutParams(px(32f), px(32f)).apply { rightMargin = px(14f) }
    }

    fun chevron() = TextView(ctx).apply { text = "›"; importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO; textSize = 22f; setTextColor(text2); setPadding(px(8f), 0, 0, px(2f)) }

    fun valueText(t: String) = TextView(ctx).apply {
        text = t; textSize = 14f; setTextColor(accentText)
        typeface = Typeface.create(Typeface.DEFAULT, 500, false)
    }

    /** Control segmentado tipo píldora. */
    fun segmented(options: List<String>, selected: Int, onChange: (Int) -> Unit): LinearLayout {
        val box = Segments(ctx)
        box.orientation = LinearLayout.HORIZONTAL
        val pad = px(3f)
        box.setPadding(pad, pad, pad, pad)
        box.background = GradientDrawable().apply { cornerRadius = 20f * d; setColor(if (dark) 0x1FFFFFFF else 0x14000000) }
        val views = ArrayList<TextView>()
        var current = selected
        fun paint() {
            for (i in views.indices) {
                val v = views[i]
                val on = i == current
                v.isSelected = on
                v.setTextColor(if (on) (if (dark) Color.WHITE else accent) else text2)
                v.typeface = Typeface.create(Typeface.DEFAULT, if (on) 600 else 400, false)
                v.background = if (on) GradientDrawable().apply {
                    cornerRadius = 17f * d; setColor(if (dark) 0x40FFFFFF else Color.WHITE)
                } else null
            }
        }
        for (i in options.indices) {
            val tv = TextView(ctx)
            // Con cinco o más, letra algo menor y menos margen: los nombres caben enteros.
            val many = options.size > 4
            tv.text = options[i]; tv.textSize = if (many) 12.5f else 14f; tv.gravity = Gravity.CENTER
            tv.maxLines = 1; tv.ellipsize = TextUtils.TruncateAt.END
            tv.setPadding(px(if (many) 3f else 10f), px(7f), px(if (many) 3f else 10f), px(7f))
            tv.setOnClickListener {
                if (current != i) {
                    current = i; paint(); onChange(i)
                    tv.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                }
            }
            views.add(tv)
            box.addView(tv, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        }
        paint()
        return box
    }

    fun switchView(on: Boolean, onChange: (Boolean) -> Unit) = HgSwitch(ctx, this, on, onChange)
    fun slider(min: Int, max: Int, value: Int, onChange: (Int) -> Unit) = HgSlider(ctx, this, min, max, value, onChange)

    /** De [from] a [to], de 0 a [steps], con los dos nombres encima. */
    fun between(from: String, to: String, value: Int, steps: Int = 20, onChange: (Int) -> Unit) = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL; clipChildren = false
        val names = android.widget.FrameLayout(ctx)
        fun tag(t: String, side: Int) = TextView(ctx).apply { text = t; textSize = 13f; setTextColor(text2); gravity = side }
        names.addView(tag(from, Gravity.START)); names.addView(tag(to, Gravity.END))
        addView(names)
        addView(slider(0, steps, value, onChange).apply { contentDescription = L("$from a $to", "$from to $to") }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { leftMargin = -px(10f); rightMargin = -px(10f) })
    }

    /** Nombre, valor y deslizador, que avanza de [step] en [step]. */
    fun sliderRow(name: String, minV: Int, maxV: Int, value: Int, unit: String, step: Int = 1, onChange: (Int) -> Unit): View {
        val box = LinearLayout(ctx)
        box.orientation = LinearLayout.VERTICAL
        box.setPadding(0, px(10f), 0, px(6f))
        box.clipChildren = false; box.clipToPadding = false // el pulgar sobresale de la pista en los extremos
        val valueTv = valueText("$value$unit")
        val head = row(name, null, valueTv)
        head.minimumHeight = 0
        head.setPadding(0, 0, 0, 0)
        box.addView(head)
        box.addView(slider(minV / step, maxV / step, value / step) { n -> val v = n * step; valueTv.text = "$v$unit"; onChange(v) }.apply { contentDescription = name }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
            leftMargin = -px(10f); rightMargin = -px(10f)
        })
        return box
    }
}

/** Ancho de un texto con la letra del teléfono, incluido el tamaño que haya elegido el usuario. */
private fun wide(ctx: Context, t: String, sp: Float, weight: Int): Float = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    textSize = android.util.TypedValue.applyDimension(android.util.TypedValue.COMPLEX_UNIT_SP, sp, ctx.resources.displayMetrics)
    typeface = Typeface.create(Typeface.DEFAULT, weight, false)
}.measureText(t)

/** Opciones en una fila. Sabe cuánto necesita para que ningún nombre se corte, ni siquiera el elegido, que va en negrita. */
class Segments(context: Context) : LinearLayout(context) {
    private val d = resources.displayMetrics.density
    private fun names() = (0 until childCount).mapNotNull { (getChildAt(it) as? TextView)?.text?.toString() }
    private fun size() = if (childCount > 4) 12.5f else 14f
    private fun air() = if (childCount > 4) 3f else 10f

    /** El ancho con todas las casillas iguales. */
    fun wants(): Int = kotlin.math.ceil((names().maxOfOrNull { wide(context, it, size(), 600) } ?: 0f) + 2f * air() * d + 1f).toInt() * childCount + paddingLeft + paddingRight

    override fun onMeasure(w: Int, h: Int) {
        // Si ni a todo el ancho caben iguales, cada casilla según su nombre y con menos margen: antes que puntos suspensivos.
        val tight = MeasureSpec.getMode(w) != MeasureSpec.UNSPECIFIED && MeasureSpec.getSize(w) < wants()
        // Con la letra del teléfono muy grande puede no bastar: se encoge lo justo.
        val sum = if (tight) names().sumOf { wide(context, it, size(), 600).toDouble() }.toFloat() else 0f
        val fit = if (tight) ((MeasureSpec.getSize(w) - paddingLeft - paddingRight - 8f * d * childCount) / sum).coerceIn(0.6f, 1f) else 1f
        val px = android.util.TypedValue.applyDimension(android.util.TypedValue.COMPLEX_UNIT_SP, size(), resources.displayMetrics) * fit
        for (i in 0 until childCount) {
            val v = getChildAt(i) as? TextView ?: continue
            if (kotlin.math.abs(v.textSize - px) > 0.5f) v.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, px)
            val side = ((if (tight) 3f else air()) * d).roundToInt()
            if (v.paddingLeft != side) v.setPadding(side, v.paddingTop, side, v.paddingBottom)
            (v.layoutParams as LayoutParams).weight = if (tight) wide(context, v.text.toString(), size(), 600) * fit + 8f * d else 1f
        }
        super.onMeasure(w, h)
    }
}

/**
 * Título y opciones en la misma línea solo si caben los dos con holgura. Si no, las opciones bajan a su propia línea, a todo el ancho:
 * al lado de una explicación larga, el texto quedaba en una columna estrecha y los nombres, cortados.
 */
private class SegmentRow(context: Context, private val title: String, private val sub: String?, private val seg: Segments) : LinearLayout(context) {
    private val d = resources.displayMetrics.density
    private val fixed = seg.layoutParams?.width ?: 0

    override fun onMeasure(w: Int, h: Int) {
        val side = maxOf(fixed, seg.wants())
        val room = MeasureSpec.getSize(w) - paddingLeft - paddingRight - side - 14f * d
        // La explicación, en dos líneas como mucho; el 1.8 deja sitio a los cortes de palabra.
        val beside = wide(context, title, 16f, 400) <= room && (sub == null || wide(context, sub, 13f, 400) <= room * 1.8f)
        val o = if (beside) HORIZONTAL else VERTICAL
        if (orientation != o) orientation = o
        for (i in 0 until childCount) {
            val v = getChildAt(i); val p = v.layoutParams as LayoutParams
            if (v === seg) {
                p.width = if (beside) side else MATCH_PARENT
                p.leftMargin = if (beside) (14f * d).roundToInt() else 0
                p.topMargin = if (beside) 0 else (10f * d).roundToInt(); p.bottomMargin = if (beside) 0 else (4f * d).roundToInt()
            } else { p.width = if (beside) 0 else MATCH_PARENT; p.weight = if (beside) 1f else 0f }
        }
        super.onMeasure(w, h)
    }
}

/** Interruptor tipo HarmonyOS: píldora azul con pulgar blanco animado. */
class HgSwitch(context: Context, private val ui: GlassUi, on: Boolean, private val onChange: (Boolean) -> Unit) : View(context) {
    var checked = on
        private set
    private var pos = if (on) 1f else 0f
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val ease = PathInterpolator(0.2f, 0f, 0.1f, 1f)

    init {
        isClickable = true
        setOnClickListener { toggle() }
        describe()
    }

    private fun describe() { stateDescription = if (checked) L("Activado", "On") else L("Desactivado", "Off") }
    override fun getAccessibilityClassName(): CharSequence = "android.widget.Switch"

    fun toggle() {
        checked = !checked; describe()
        performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        val a = ValueAnimator.ofFloat(pos, if (checked) 1f else 0f)
        a.duration = 220; a.interpolator = ease
        a.addUpdateListener { v -> pos = v.animatedValue as Float; invalidate() }
        a.start()
        onChange(checked)
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        setMeasuredDimension(ui.px(48f), ui.px(28f))
    }

    override fun onDraw(c: Canvas) {
        val w = width.toFloat(); val h = height.toFloat()
        val off = if (ui.dark) 0x40FFFFFF else 0x26000000
        paint.color = blend(off, ui.accent, pos)
        c.drawRoundRect(0f, 0f, w, h, h / 2, h / 2, paint)
        val r = h / 2 - 3f * ui.d
        val cx = h / 2 + (w - h) * pos
        paint.color = Color.WHITE
        paint.setShadowLayer(3f * ui.d, 0f, 1f * ui.d, 0x33000000)
        c.drawCircle(cx, h / 2, r, paint)
        paint.clearShadowLayer()
    }

    private fun blend(a: Int, b: Int, t: Float): Int {
        fun ch(x: Int, y: Int) = (x + (y - x) * t).roundToInt()
        return Color.argb(ch(Color.alpha(a), Color.alpha(b)), ch(Color.red(a), Color.red(b)), ch(Color.green(a), Color.green(b)), ch(Color.blue(a), Color.blue(b)))
    }
}

/** Deslizador con pista redondeada y pulgar blanco. */
class HgSlider(context: Context, private val ui: GlassUi, private val minV: Int, private val maxV: Int, value: Int, private val onChange: (Int) -> Unit) : View(context) {
    var value = value.coerceIn(minV, maxV)
        private set
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private var dragging = false
    /** Más fina y con la luz de la marca: la del editor del bloqueo. */
    var fine = false
        set(v) { field = v; invalidate() }

    // Lector de pantalla: se sube y se baja de paso en paso, sin tener que arrastrar.
    init { isScreenReaderFocusable = true }
    override fun getAccessibilityClassName(): CharSequence = "android.widget.SeekBar"
    override fun onInitializeAccessibilityNodeInfo(n: android.view.accessibility.AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(n)
        n.rangeInfo = android.view.accessibility.AccessibilityNodeInfo.RangeInfo(android.view.accessibility.AccessibilityNodeInfo.RangeInfo.RANGE_TYPE_INT, minV.toFloat(), maxV.toFloat(), value.toFloat())
        if (value < maxV) n.addAction(android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_FORWARD)
        if (value > minV) n.addAction(android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_BACKWARD)
        n.addAction(android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_PROGRESS)
    }
    override fun performAccessibilityAction(action: Int, args: android.os.Bundle?): Boolean {
        val step = ((maxV - minV) / 20).coerceAtLeast(1)
        val to = when (action) {
            android.view.accessibility.AccessibilityNodeInfo.ACTION_SCROLL_FORWARD -> value + step
            android.view.accessibility.AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD -> value - step
            android.R.id.accessibilityActionSetProgress -> args?.getFloat(android.view.accessibility.AccessibilityNodeInfo.ACTION_ARGUMENT_PROGRESS_VALUE)?.roundToInt() ?: return false
            else -> return super.performAccessibilityAction(action, args)
        }.coerceIn(minV, maxV)
        if (to == value) return false
        value = to; onChange(to); invalidate()
        sendAccessibilityEvent(android.view.accessibility.AccessibilityEvent.TYPE_VIEW_SELECTED)
        return true
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), ui.px(34f))
    }

    private val pad get() = 12f * ui.d

    override fun onDraw(c: Canvas) {
        val w = width.toFloat(); val h = height.toFloat()
        val th = (if (fine) 3f else 6f) * ui.d
        val f = (value - minV).toFloat() / (maxV - minV).coerceAtLeast(1)
        val x = pad + (w - 2 * pad) * f
        paint.color = if (ui.dark) 0x33FFFFFF else 0x1F000000
        c.drawRoundRect(pad, h / 2 - th / 2, w - pad, h / 2 + th / 2, th / 2, th / 2, paint)
        paint.color = ui.accent
        if (fine) paint.shader = android.graphics.LinearGradient(pad, 0f, w - pad, 0f, EditorTone.from(ui.dark), EditorTone.to(ui.dark), android.graphics.Shader.TileMode.CLAMP)
        c.drawRoundRect(pad, h / 2 - th / 2, x, h / 2 + th / 2, th / 2, th / 2, paint)
        paint.shader = null; paint.color = Color.WHITE
        paint.setShadowLayer(4f * ui.d, 0f, 1f * ui.d, 0x40000000)
        c.drawCircle(x, h / 2, ((if (dragging) 12f else 10f) - (if (fine) 1f else 0f)) * ui.d, paint)
        paint.clearShadowLayer()
    }

    private val slop = android.view.ViewConfiguration.get(context).scaledTouchSlop
    private var downX = 0f
    private var downY = 0f
    /** Del dedo al pulgar al empezar: el valor sigue al dedo sin saltar hasta él. */
    private var grab = 0f
    private var gaveUp = false

    /**
     * Apoyar el dedo no cambia nada: solo mueve el valor un gesto claramente horizontal (o un
     * toque). Así, desplazar la página pasando por encima no toca el ajuste.
     */
    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> { downX = e.x; downY = e.y; dragging = false; gaveUp = false }
            MotionEvent.ACTION_MOVE -> {
                val dx = kotlin.math.abs(e.x - downX); val dy = kotlin.math.abs(e.y - downY)
                if (!dragging && !gaveUp) {
                    if (dx > slop && dx > dy * 1.5f) {
                        dragging = true
                        parent?.requestDisallowInterceptTouchEvent(true)
                        grab = pad + (width - 2 * pad) * (value - minV) / (maxV - minV).coerceAtLeast(1) - e.x
                        invalidate()
                    } else if (dy > slop) gaveUp = true
                }
                if (dragging) set(e.x + grab)
            }
            MotionEvent.ACTION_UP -> {
                if (!dragging && !gaveUp && kotlin.math.abs(e.x - downX) <= slop) set(e.x)
                dragging = false; invalidate()
            }
            MotionEvent.ACTION_CANCEL -> { dragging = false; invalidate() }
        }
        return true
    }

    private fun set(x: Float) {
        val f = ((x - pad) / (width - 2 * pad)).coerceIn(0f, 1f)
        val v = (minV + f * (maxV - minV)).roundToInt()
        if (v != value) {
            value = v
            performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            onChange(v)
        }
        invalidate()
    }
}

/** Diálogos de cristal (desenfocan lo que hay detrás). */
object GlassDialog {
    fun askText(act: android.app.Activity, dark: Boolean, title: String, initial: String, hint: String, ok: String, done: (String) -> Unit) {
        val ui = GlassUi(act, dark)
        val dialog = GlassWindow.dialog(act, dark)
        dialog.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE)
        val box = LinearLayout(act)
        box.orientation = LinearLayout.VERTICAL
        box.setPadding(ui.px(22f), ui.px(20f), ui.px(22f), ui.px(10f))
        box.addView(TextView(act).apply {
            text = title; textSize = 20f; setTextColor(ui.text)
            typeface = Typeface.create(Typeface.DEFAULT, 700, false)
            setPadding(0, 0, 0, ui.px(14f))
        })
        val input = android.widget.EditText(GlassWindow.themed(act, dark)).apply {
            // Todo seleccionado: escribir sustituye el nombre anterior.
            setText(initial); isSingleLine = true; setSelectAllOnFocus(true)
            this.hint = hint; textSize = 17f; setTextColor(ui.text); setHintTextColor(ui.text2)
            background = GradientDrawable().apply {
                cornerRadius = 18f * ui.d
                setColor(if (dark) 0x1FFFFFFF else 0x8CFFFFFF.toInt())
                setStroke(ui.px(1.5f), (ui.accent and 0xFFFFFF) or 0xB3000000.toInt())
            }
            GlassWindow.tintInput(this, ui)
            setPadding(ui.px(16f), ui.px(12f), ui.px(16f), ui.px(12f))
            imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_DONE
        }
        box.addView(input, ui.lp())
        val buttons = LinearLayout(act)
        buttons.orientation = LinearLayout.HORIZONTAL
        buttons.gravity = Gravity.END
        buttons.setPadding(0, ui.px(14f), 0, 0)
        fun btn(t: String, color: Int, bold: Boolean, onClick: () -> Unit) = TextView(act).apply {
            text = t; textSize = 16f; setTextColor(color); gravity = Gravity.CENTER
            typeface = Typeface.create(Typeface.DEFAULT, if (bold) 600 else 400, false)
            setPadding(ui.px(18f), ui.px(12f), ui.px(18f), ui.px(12f))
            setOnClickListener { onClick() }
        }
        val submit = {
            val v = input.text.toString().trim()
            if (v.isNotEmpty()) { dialog.dismiss(); done(v) }
        }
        buttons.addView(btn(L("Cancelar", "Cancel"), ui.text2, false) { dialog.dismiss() })
        buttons.addView(btn(ok, ui.accent, true) { submit() })
        input.setOnEditorActionListener { _, _, _ -> submit(); true }
        box.addView(buttons, ui.lp())
        dialog.setContentView(box)
        val w = dialog.window
        if (w != null) {
            w.setLayout((act.resources.displayMetrics.widthPixels * 0.86f).toInt(), WRAP_CONTENT)
            GlassWindow.apply(dialog, act, ui, cornerDp = 28f)
            w.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE)
        }
        dialog.show()
        input.requestFocus()
    }
}

/** Lista de opciones en un diálogo de cristal. */
object GlassChoice {
    fun show(act: android.app.Activity, dark: Boolean, title: String, options: List<String>, danger: Set<Int>, done: (Int) -> Unit) {
        val ui = GlassUi(act, dark)
        val dialog = GlassWindow.dialog(act, dark)
        dialog.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE)
        val box = LinearLayout(act)
        box.orientation = LinearLayout.VERTICAL
        box.setPadding(ui.px(8f), ui.px(16f), ui.px(8f), ui.px(8f))
        box.addView(TextView(act).apply {
            text = title; textSize = 14f; setTextColor(ui.text2)
            typeface = Typeface.create(Typeface.DEFAULT, 600, false)
            setPadding(ui.px(16f), 0, ui.px(16f), ui.px(8f))
            maxLines = 1; ellipsize = TextUtils.TruncateAt.END
        })
        val rows = LinearLayout(act)
        rows.orientation = LinearLayout.VERTICAL
        val limit = (act.resources.displayMetrics.heightPixels * 0.6f).toInt()
        box.addView(object : android.widget.ScrollView(act) {
            override fun onMeasure(w: Int, h: Int) = super.onMeasure(w, MeasureSpec.makeMeasureSpec(limit, MeasureSpec.AT_MOST))
        }.apply { isVerticalScrollBarEnabled = false; isVerticalFadingEdgeEnabled = true; setFadingEdgeLength(ui.px(20f)); addView(rows) }, ui.lp())
        for (i in options.indices) {
            if (i > 0) rows.addView(ui.dividerView().apply {
                layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, ui.px(0.7f).coerceAtLeast(1)).apply { leftMargin = ui.px(16f); rightMargin = ui.px(16f) }
            })
            rows.addView(TextView(act).apply {
                text = options[i]; textSize = 16f
                setTextColor(if (danger.contains(i)) ui.danger else ui.text)
                setPadding(ui.px(16f), ui.px(14f), ui.px(16f), ui.px(14f))
                background = act.getDrawable(android.R.drawable.list_selector_background)
                setOnClickListener { dialog.dismiss(); done(i) }
            }, ui.lp())
        }
        dialog.setContentView(box)
        val w = dialog.window
        if (w != null) {
            w.setLayout((act.resources.displayMetrics.widthPixels * 0.78f).toInt(), WRAP_CONTENT)
            GlassWindow.apply(dialog, act, ui, cornerDp = 26f)
        }
        dialog.show()
    }
}

/** Vista previa en vivo del cristal: luz inmersiva con un dock y una carpeta de muestra. */
class GlassPreview(context: Context, private val dark: Boolean) : View(context) {
    private val start = SystemClock.elapsedRealtime()
    private val light = RuntimeShader(Shaders.LIGHT)
    private val bgPaint = Paint().apply { shader = light }
    private val bgNode = RenderNode("pv-bg")
    private val glassNode = RenderNode("pv-glass")
    private val glass = GlassMaterial()
    private val d = resources.displayMetrics.density
    private val dot = Paint(Paint.ANTI_ALIAS_FLAG)
    private val palette = Palettes.index(context)
    var blurDp = 16f; set(v) { field = v; invalidate() }
    var refractDp = 14f; set(v) { field = v; invalidate() }
    var tintPct = 14f; set(v) { field = v; invalidate() }

    init {
        clipToOutline = true
        outlineProvider = object : android.view.ViewOutlineProvider() {
            override fun getOutline(v: View, o: android.graphics.Outline) { o.setRoundRect(0, 0, v.width, v.height, 18f * d) }
        }
    }

    override fun onDraw(canvas: Canvas) {
        val w = width; val h = height
        if (w == 0 || h == 0) return
        val t = (SystemClock.elapsedRealtime() - start) / 1000f
        bgNode.setPosition(0, 0, w, h)
        val bc = bgNode.beginRecording(w, h)
        light.setFloatUniform("iResolution", w.toFloat(), h.toFloat())
        light.setFloatUniform("iTime", t)
        light.setFloatUniform("iTilt", 0f, 0f)
        light.setFloatUniform("iPage", 0.3f)
        light.setFloatUniform("iDark", if (dark) 1f else 0f)
        Palettes.apply(light, palette, dark)
        bc.drawPaint(bgPaint)
        // Algo de detalle detrás del cristal para que se note el desenfoque.
        dot.color = if (dark) 0x66FFFFFF else 0x99FFFFFF.toInt()
        for (i in 0 until 7) bc.drawCircle(w * (0.12f + i * 0.13f), h * 0.74f, 9f * d, dot)
        bgNode.endRecording()

        val dock = RectF(14f * d, h - 64f * d, w - 14f * d, h - 12f * d)
        val folder = RectF(w / 2f - 34f * d, 14f * d, w / 2f + 34f * d, 82f * d)
        glass.clear()
        glass.dark = dark
        glass.refractPx = refractDp * d
        glass.bezelPx = 12f * d
        glass.tint = tintPct / 100f
        glass.chroma = 0.06f
        glass.phase = t
        glass.shadow = 0.6f
        glass.add(dock, 24f * d)
        glass.add(folder, 20f * d)
        glassNode.setPosition(0, 0, w, h)
        glassNode.setRenderEffect(glass.effect(blurDp * d, if (GlassMaterial.space) 0.35f * kotlin.math.sin(t * 0.7f) else 0f, 0f))
        val gc = glassNode.beginRecording(w, h)
        gc.drawRenderNode(bgNode)
        glassNode.endRecording()
        // Base dibujada directamente (por si el sistema no compone los nodos) y luego el cristal.
        canvas.drawPaint(bgPaint)
        try { canvas.drawRenderNode(glassNode) } catch (_: Throwable) { }
        // Iconos de muestra.
        dot.color = if (dark) 0xCCFFFFFF.toInt() else 0xE6FFFFFF.toInt()
        val s = 30f * d
        for (i in 0 until 4) {
            val cx = dock.left + dock.width() * (i + 0.5f) / 4f
            canvas.drawRoundRect(cx - s / 2, dock.centerY() - s / 2, cx + s / 2, dock.centerY() + s / 2, s * 0.3f, s * 0.3f, dot)
        }
        val m = 13f * d
        for (k in 0 until 4) {
            val x = folder.left + 10f * d + (k % 2) * (m + 8f * d) + 6f * d
            val y = folder.top + 10f * d + (k / 2) * (m + 8f * d) + 6f * d
            canvas.drawRoundRect(x, y, x + m + 4f * d, y + m + 4f * d, 5f * d, 5f * d, dot)
        }
        postInvalidateDelayed(33)
    }
}

/**
 * Aviso breve con estilo de cristal dentro de la propia ventana. Sustituye a Toast, que en
 * EMUI sale blanco con el texto del tema oscuro de la app (casi ilegible).
 */
object Notice {
    /** Para decir algo en una pantalla que está a punto de rehacerse. */
    var next: String? = null

    /**
     * Algo que tarda: el aviso se queda con un círculo que gira hasta llamar a lo que devuelve, con el resultado.
     * null si ya hay algo en marcha en esta pantalla.
     */
    fun busy(act: android.app.Activity, msg: CharSequence): ((String, Boolean) -> Unit)? {
        val root = act.window?.decorView as? android.view.ViewGroup ?: return null
        if (root.findViewWithTag<View>("hg-busy") != null) return null
        show(act, msg)
        val tv = root.findViewWithTag<TextView>("hg-notice") ?: return null
        tv.tag = "hg-busy"; tv.removeCallbacks(hide(tv))
        val d = act.resources.displayMetrics.density
        val wheel = Wheel(d, tv.currentTextColor, 0xFF7B7CFF.toInt())
        wheel.setBounds(0, 0, (18 * d).toInt(), (18 * d).toInt())
        tv.setCompoundDrawablesRelative(wheel, null, null, null); tv.compoundDrawablePadding = (11 * d).toInt()
        val from = android.os.SystemClock.uptimeMillis()
        return { text, ok ->
            // Un mínimo a la vista: si acaba enseguida, que no sea un destello.
            tv.postDelayed({
                if (tv.isAttachedToWindow) {
                    tv.tag = "hg-notice"; tv.text = text; wheel.finish(ok)
                    tv.announceForAccessibility(text); tv.postDelayed(hide(tv), 2000L)
                }
            }, (700L - (android.os.SystemClock.uptimeMillis() - from)).coerceAtLeast(0L))
        }
    }

    private val hiding = java.util.WeakHashMap<View, Runnable>()
    private fun hide(v: View) = hiding.getOrPut(v) {
        val r = java.lang.ref.WeakReference(v)
        Runnable { r.get()?.let { t -> t.animate().alpha(0f).translationY(10f * t.resources.displayMetrics.density).setDuration(220).withEndAction { (t.parent as? android.view.ViewGroup)?.removeView(t) }.start() } }
    }

    /** El círculo que gira y, al terminar, una marca que se dibuja. */
    private class Wheel(private val d: Float, private val ink: Int, private val accent: Int) : android.graphics.drawable.Drawable() {
        private val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 2.2f * d; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
        private var ended = 0L
        private var good = true
        private val mark = android.graphics.Path(); private val part = android.graphics.Path()
        fun finish(ok: Boolean) { good = ok; ended = android.os.SystemClock.uptimeMillis(); invalidateSelf() }
        override fun draw(c: Canvas) {
            val now = android.os.SystemClock.uptimeMillis(); val b = bounds; val x = b.exactCenterX(); val y = b.exactCenterY(); val r = b.width() / 2f - 1.5f * d
            if (ended == 0L) {
                p.color = (ink and 0xFFFFFF) or (0x2E shl 24); c.drawCircle(x, y, r, p)
                p.color = accent; c.drawArc(x - r, y - r, x + r, y + r, (now % 900L) * 0.4f, 96f, false, p)
                invalidateSelf(); return
            }
            val t = ((now - ended) / 300f).coerceIn(0f, 1f); val k = 1f - (1f - t) * (1f - t)
            p.color = accent
            mark.reset()
            if (good) { mark.moveTo(x - r * 0.75f, y + r * 0.05f); mark.lineTo(x - r * 0.18f, y + r * 0.62f); mark.lineTo(x + r * 0.85f, y - r * 0.60f) }
            else { mark.moveTo(x, y - r * 0.85f); mark.lineTo(x, y + r * 0.25f) }
            val m = android.graphics.PathMeasure(mark, false); part.reset(); m.getSegment(0f, m.length * k, part, true); c.drawPath(part, p)
            if (!good && k >= 1f) c.drawPoint(x, y + r * 0.8f, p)
            if (t < 1f) invalidateSelf()
        }
        override fun setAlpha(a: Int) { }
        override fun setColorFilter(f: android.graphics.ColorFilter?) { }
        @Deprecated("Deprecated in Java") override fun getOpacity() = android.graphics.PixelFormat.TRANSLUCENT
    }

    fun show(act: android.app.Activity, msg: CharSequence, long: Boolean = false) {
        if (act.isFinishing || act.isDestroyed) return
        val root = act.window?.decorView as? android.view.ViewGroup ?: return
        val dark = Prefs.isDark(act)
        val d = act.resources.displayMetrics.density
        val old = root.findViewWithTag<View>("hg-notice")
        if (old != null) root.removeView(old)
        val tv = TextView(act).apply {
            tag = "hg-notice"
            text = msg; textSize = 15f; gravity = Gravity.CENTER
            setTextColor(if (dark) Color.WHITE else 0xFF16181D.toInt())
            setPadding((20 * d).toInt(), (12 * d).toInt(), (20 * d).toInt(), (12 * d).toInt())
            background = GradientDrawable().apply {
                cornerRadius = 22f * d
                setColor(if (dark) 0xE6262830.toInt() else 0xF2F6F7FA.toInt())
                setStroke(1, if (dark) 0x33FFFFFF else 0x22000000)
            }
            elevation = 8f * d
            alpha = 0f; translationY = 20f * d
        }
        val lp = android.widget.FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL)
        val bottom = root.rootWindowInsets?.getInsets(android.view.WindowInsets.Type.systemBars())?.bottom ?: 0
        lp.bottomMargin = bottom + (110 * d).toInt()
        lp.leftMargin = (28 * d).toInt(); lp.rightMargin = (28 * d).toInt()
        root.addView(tv, lp)
        tv.animate().alpha(1f).translationY(0f).setDuration(180).start()
        tv.postDelayed(hide(tv), if (long) 3200L else 2000L)
    }
}

/** Confirmación con estilo de cristal (sustituye a AlertDialog). */
object GlassConfirm {
    fun show(act: android.app.Activity, dark: Boolean, title: String, message: String, ok: String, danger: Boolean, onCancel: () -> Unit = {}, /** En vez de «Cancelar», otra salida con lo suyo; tocar fuera sigue sin hacer nada. */ other: Pair<String, () -> Unit>? = null, onOk: () -> Unit) {
        val ui = GlassUi(act, dark)
        val dialog = GlassWindow.dialog(act, dark)
        dialog.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE)
        val box = LinearLayout(act)
        box.orientation = LinearLayout.VERTICAL
        box.setPadding(ui.px(22f), ui.px(20f), ui.px(22f), ui.px(10f))
        box.addView(TextView(act).apply {
            text = title; textSize = 20f; setTextColor(ui.text)
            typeface = Typeface.create(Typeface.DEFAULT, 700, false)
            setPadding(0, 0, 0, ui.px(10f))
        })
        box.addView(TextView(act).apply { text = message; textSize = 15f; setTextColor(ui.text2); setLineSpacing(0f, 1.15f) })
        val buttons = LinearLayout(act)
        buttons.orientation = LinearLayout.HORIZONTAL
        buttons.gravity = Gravity.END
        buttons.setPadding(0, ui.px(14f), 0, 0)
        fun btn(t: String, color: Int, bold: Boolean, onClick: () -> Unit) = TextView(act).apply {
            text = t; textSize = 16f; setTextColor(color); gravity = Gravity.CENTER
            typeface = Typeface.create(Typeface.DEFAULT, if (bold) 600 else 400, false)
            setPadding(ui.px(18f), ui.px(12f), ui.px(18f), ui.px(12f))
            setOnClickListener { onClick() }
        }
        if (other != null) buttons.addView(btn(other.first, ui.text2, false) { dialog.dismiss(); other.second() })
        else buttons.addView(btn(L("Cancelar", "Cancel"), ui.text2, false) { dialog.cancel() })
        dialog.setOnCancelListener { onCancel() }
        buttons.addView(btn(ok, if (danger) ui.danger else ui.accent, true) { dialog.dismiss(); onOk() })
        box.addView(buttons, ui.lp())
        dialog.setContentView(box)
        val w = dialog.window
        if (w != null) {
            w.setLayout((act.resources.displayMetrics.widthPixels * 0.86f).toInt(), WRAP_CONTENT)
            GlassWindow.apply(dialog, act, ui, cornerDp = 28f)
        }
        dialog.show()
    }
}

/** El icono del launcher con sus dos capas, recortado con esquinas continuas y un halo rojo debajo. */
class BrandLogo(context: Context) : View(context) {
    private val layers = listOf("ic_launcher_bg", "ic_launcher_fg").mapNotNull {
        val id = resources.getIdentifier(it, "drawable", "com.hwalux.launcher")
        if (id != 0) context.getDrawable(id) else null
    }

    init {
        outlineProvider = object : android.view.ViewOutlineProvider() {
            override fun getOutline(v: View, o: android.graphics.Outline) = o.setRoundRect(0, 0, v.width, v.height, v.width * 0.25f)
        }
        clipToOutline = true
        elevation = 14f * resources.displayMetrics.density
        outlineSpotShadowColor = 0xFFB00020.toInt(); outlineAmbientShadowColor = 0xFFB00020.toInt()
        contentDescription = L("Logo de Hwalux Launcher", "Hwalux Launcher logo")
    }

    override fun onDraw(c: Canvas) {
        // Las capas de un icono adaptable traen margen: se ven los 72 puntos centrales de 108.
        val m = width / 4
        for (l in layers) { l.setBounds(-m, -m, width + m, height + m); l.draw(c) }
    }
}
