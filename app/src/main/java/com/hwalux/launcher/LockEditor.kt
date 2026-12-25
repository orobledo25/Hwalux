package com.hwalux.launcher

import android.app.Activity
import android.content.Context
import kotlin.math.roundToInt
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Outline
import android.graphics.Paint
import android.os.Bundle
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.ViewOutlineProvider
import android.view.WindowInsets
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.hypot
import kotlin.math.min

/** Cómo es el reloj del bloqueo: forma, material, color y tamaño. Todo se guarda en los ajustes de Hwalux. */
data class LockLook(val style: Int, val solid: Int, val color: Int, val size: Int, val clear: Int = CLEAR, val weight: Int = WEIGHT) {
    companion object {
        const val COLUMNS = 0; const val TALL = 1; const val THICK = 2; const val DROPS = 3; const val BLOCK = 4
        /** El de un renglón se llamó «Alto»; desde la 1.0.61 tiene la forma esbelta. */
        val STYLES get() = listOf(L("Columnas", "Columns"), L("Esbelto", "Slim"), L("Gotas", "Drops"), L("Bloque", "Block"))
        /** El estilo de cada botón de [STYLES]. «Grueso» (2) se unió a Columnas en la 1.0.81: su grosor lo da «Fino ↔ Grueso». */
        val SHOWN = intArrayOf(COLUMNS, TALL, DROPS, BLOCK)
        /** La de un solo renglón: la hora entera, de lado a lado. */
        fun tall(style: Int) = style == TALL
        /** Las cifras esbeltas: grosor del trazo y separación, en anchos de cifra. */
        const val SLIM = 0.255f; const val SLIM_GAP = 0.12f
        /** Alto de las cifras de un renglón, en altos de pantalla, para un tamaño [k] de 0 a 1. */
        fun high(k: Float) = 0.18f + 0.30f * k
        /** «Bloque»: lo que mide cada cifra, en anchos y en altos de pantalla, y sus separaciones en dp. Crece en las dos direcciones. */
        fun part(k: Float) = 0.23f + 0.10f * k
        const val BLOCK_X = 15f; const val BLOCK_Y = 16f
        /** Centro de los dos renglones, en altos de pantalla. */
        const val BLOCK_AT = 0.4655f
        /** Parte del ancho que queda de ranura, de fino a grueso. */
        fun slot(weight: Int) = (0.10f * Math.pow(3.2, (WEIGHT - weight) / 10.0).toFloat()).coerceIn(0.045f, 0.34f)
        /** Todo el bloque, en una pantalla de [w]×[h]. */
        fun blockArea(k: Float, w: Float, h: Float, d: Float): android.graphics.RectF {
            val f = part(k); val x = w * f + BLOCK_X * d / 2f; val y = h * f + BLOCK_Y * d / 2f
            return android.graphics.RectF(w / 2f - x, h * BLOCK_AT - y, w / 2f + x, h * BLOCK_AT + y)
        }
        /**
         * Dónde queda la hora en reposo (sin avisos ni música) en una pantalla de [w]×[h] píxeles: lo que la persona
         * de la profundidad no debe tapar. Las mismas cuentas que el bloqueo para cada estilo.
         */
        fun rest(look: LockLook, w: Float, h: Float, d: Float): android.graphics.RectF {
            val k = look.size / STEPS.toFloat()
            return when (look.style) {
                TALL -> android.graphics.RectF(24f * d, h * 0.165f, w - 24f * d, h * 0.165f + h * high(k))
                // La persona pasa por delante de las horas y por detrás de los minutos: solo cuentan las horas.
                BLOCK -> blockArea(k, w, h, d).apply { bottom = top + h * part(k) }
                DROPS -> {
                    val gap = 30f * d * (0.6f + 0.4f * k); val cw = (w - 90f * d) / 2f * (0.6f + 0.4f * k)
                    val all = 2f * cw / 4.88f * 8.88f + gap; val half = cw + gap / 2f
                    android.graphics.RectF(w / 2f - half, h * 0.4525f - all / 2f, w / 2f + half, h * 0.4525f + all / 2f)
                }
                else -> { val all = h * (0.45f + 0.225f * k); android.graphics.RectF(28f * d, h * 0.4525f - all / 2f, w - 28f * d, h * 0.4525f + all / 2f) }
            }
        }
        /** La forma del bloqueo y la del reloj del escritorio ([home], en [rows] renglones) son la misma: la hora puede volar de una a otra. */
        fun matches(style: Int, home: Int, rows: Int) = style == TALL && home == ClockLook.TALL && rows == 1 || style == DROPS && home == ClockLook.DOTS && rows == 2
        /** De cristal a sólido, y de pequeño a grande, en pasos de un 5 %. */
        const val STEPS = 20
        /** De esmerilado a transparente: de partida, bastante claro. */
        const val CLEAR = 12
        /** De fino a grueso: en medio, el trazo de siempre. */
        const val WEIGHT = 10
        /** Lo que engorda o adelgaza el trazo, de 0,55 a 1,45. */
        fun thick(weight: Int) = 0.55f + 0.045f * weight
        /** El primero es sin color: el cristal tal cual y, en sólido, blanco. */
        val COLORS = intArrayOf(0xFFFFFFFF.toInt(), 0xFF141A2E.toInt(), 0xFF7CCBFF.toInt(), 0xFF4F7BFF.toInt(), 0xFFB9A7FF.toInt(), 0xFF8A5CF6.toInt(), 0xFF7CEBC6.toInt(), 0xFFFF9FD6.toInt(), 0xFFFFC68F.toInt())
        val NAMES get() = listOf(L("Sin color", "No color"), L("Noche", "Night"), L("Cielo", "Sky"), L("Azul", "Blue"), L("Lavanda", "Lavender"), L("Violeta", "Violet"), L("Menta", "Mint"), L("Rosa", "Pink"), L("Durazno", "Peach"))

        /** Cada forma recuerda su tamaño. */
        fun size(ctx: Context, style: Int) = ctx.getSharedPreferences(HomeSettings.FILE, Context.MODE_PRIVATE)
            .getInt("lock_size_$style", if (style == TALL) 8 else if (style == BLOCK) 14 else STEPS).coerceIn(0, STEPS)

        fun load(ctx: Context): LockLook {
            val p = ctx.getSharedPreferences(HomeSettings.FILE, Context.MODE_PRIVATE)
            if (p.getInt("lock_style", 0) == THICK) {
                // Pasa a Columnas con el trazo igual de grueso que tenía (Columnas parte de un trazo más fino) y su tamaño.
                val w = p.getInt("lock_weight", WEIGHT).coerceIn(0, STEPS)
                val e = p.edit().putInt("lock_style", COLUMNS).putInt("lock_weight", ((thick(w) * 1.32f - 0.55f) / 0.045f).roundToInt().coerceIn(0, STEPS))
                if (p.contains("lock_size_$THICK")) e.putInt("lock_size_$COLUMNS", p.getInt("lock_size_$THICK", STEPS))
                e.apply()
            }
            val style = p.getInt("lock_style", 0).let { if (it in SHOWN) it else COLUMNS }
            return LockLook(style, p.getInt("lock_solid", 0).coerceIn(0, STEPS), p.getInt("lock_color", 0).coerceIn(0, COLORS.size - 1),
                size(ctx, style),
                p.getInt("lock_clear", CLEAR).coerceIn(0, STEPS), p.getInt("lock_weight", WEIGHT).coerceIn(0, STEPS))
        }
    }
}

/**
 * Editor del reloj del bloqueo. Arriba, la pantalla de verdad en pequeño; abajo, los controles. Cada cambio se ve al
 * momento en la muestra, pero el bloqueo no cambia hasta tocar «Guardar». Tocar la muestra la pone a pantalla completa y otro toque la devuelve.
 */
class LockEditor : Activity() {
    private lateinit var view: LockView
    private lateinit var backdrop: GlassBackdrop
    private lateinit var panel: LinearLayout
    private lateinit var keep: TextView
    /** Lo que hay puesto, lo que se está probando y el tamaño que se le ha dado a cada forma. */
    private lateinit var saved: LockLook
    private lateinit var draft: LockLook
    private val sizes = HashMap<Int, Int>()
    private val changed get() = draft != saved || sizes.any { (s, v) -> v != LockLook.size(this, s) }
    private lateinit var sizeBox: FrameLayout
    private lateinit var ui: GlassUi
    /** 0: con los controles; 1: a pantalla completa. */
    private var full = 0f
    private val open = Spring { v -> full = v; still(); place() }
    /** El fondo se para mientras se toca algo o la muestra lo tapa, y sigue después. */
    private val flow = Runnable { if (full < 0.5f) { backdrop.paused = false; backdrop.invalidate() } }
    private fun still() { backdrop.paused = true; backdrop.removeCallbacks(flow); backdrop.postDelayed(flow, 900L) }
    private var top = 0

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        saved = LockLook.load(this); draft = saved
        b?.getIntArray("draft")?.let { draft = LockLook(it[0], it[1], it[2], it[3], it[4], it[5]) }
        b?.getIntArray("sizes")?.let { for (i in it.indices step 2) sizes[it[i]] = it[i + 1] }
        onBackInvokedDispatcher.registerOnBackInvokedCallback(android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT) { leave() }
        window.setDecorFitsSystemWindows(false)
        val dark = Prefs.isDark(this)
        ui = GlassUi(this, dark)
        val root = FrameLayout(this)
        backdrop = GlassBackdrop(this, dark)
        // Guardado como imagen: mientras está quieto no cuesta nada, y todo el tiempo es para la muestra.
        backdrop.setLayerType(View.LAYER_TYPE_HARDWARE, null)
        root.addView(backdrop, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))

        val fast = FastRoll(this)
        view = LockView(this, fast, editing = true, {}, {})
        view.trial = draft
        view.contentDescription = L("Muestra del reloj. Toca para verla a pantalla completa", "Clock sample. Tap to see it full screen")
        view.setOnClickListener { if (!view.sampled()) { val on = open.target < 0.5f; view.examples(on); open.start(full, if (on) 1f else 0f, 0f, 0.42f, 0.9f, 0.001f) } }
        view.outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(v: View, o: Outline) = o.setRoundRect(0, 0, v.width, v.height, 46f * ui.d * (1f - full.coerceIn(0f, 1f)) + 0.01f)
        }
        view.clipToOutline = true
        view.elevation = 10f * ui.d

        panel = ui.card().apply { setPadding(ui.px(16f), ui.px(14f), ui.px(16f), ui.px(10f)); elevation = 1f }
        fill()
        root.addView(panel, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT, Gravity.BOTTOM))
        backdrop.register(panel)
        root.addView(view, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))

        root.addView(fast)
        root.setOnApplyWindowInsetsListener { _, insets ->
            val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
            top = bars.top
            (panel.layoutParams as FrameLayout.LayoutParams).apply { setMargins(ui.px(12f), 0, ui.px(12f), bars.bottom + ui.px(10f)) }
            panel.requestLayout()
            insets
        }
        root.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> place() }
        panel.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> place(); backdrop.invalidate() }
        setContentView(root)
        SystemBars.apply(this, dark)
    }

    /** La pantalla ocupa lo que dejan los controles; a pantalla completa, los controles salen por abajo. */
    private fun place() {
        val h = view.height; if (h == 0 || panel.height == 0) return
        val gap = ui.px(14f)
        val room = panel.top - top - 2f * gap
        val small = (room / h).coerceIn(0.2f, 1f)
        val s = small + (1f - small) * full
        view.pivotX = view.width / 2f; view.pivotY = 0f
        view.scaleX = s; view.scaleY = s
        view.translationY = (top + gap) * (1f - full)
        view.invalidateOutline()
        val f = full.coerceIn(0f, 1f)
        panel.translationY = ui.px(24f) * f
        panel.alpha = 1f - f
    }

    /** Cambia lo que se prueba; guardar es aparte. */
    private fun test(next: LockLook) { still(); draft = next; view.trial = next; mark() }

    /** «Guardar» solo se enciende si hay algo que guardar. */
    private fun mark() { val on = changed; keep.isEnabled = on; keep.animate().alpha(if (on) 1f else 0.4f).setDuration(160L).start() }

    private fun save() {
        for ((s, v) in sizes) HomeSettings.putInt(this, "lock_size_$s", v)
        HomeSettings.putInt(this, "lock_style", draft.style); HomeSettings.putInt(this, "lock_solid", draft.solid)
        HomeSettings.putInt(this, "lock_color", draft.color); HomeSettings.putInt(this, "lock_clear", draft.clear); HomeSettings.putInt(this, "lock_weight", draft.weight)
        keep.performHapticFeedback(HapticFeedbackConstants.CONFIRM)
        finish()
    }

    /** Gesto de atrás: de la muestra grande a los controles; con cambios sin guardar, pregunta. */
    private fun leave() {
        if (open.target > 0.5f) { view.examples(false); open.start(full, 0f, 0f, 0.42f, 0.9f, 0.001f); return }
        if (!changed) { finish(); return }
        GlassConfirm.show(this, ui.dark, L("¿Guardar este reloj?", "Save this clock?"), L("El reloj del bloqueo sigue como estaba hasta que lo guardes.", "The lock screen clock stays as it was until you save."),
            L("Guardar", "Save"), false, other = L("Descartar", "Discard") to { finish() }) { save() }
    }

    override fun onSaveInstanceState(b: Bundle) {
        super.onSaveInstanceState(b)
        b.putIntArray("draft", intArrayOf(draft.style, draft.solid, draft.color, draft.size, draft.clear, draft.weight))
        b.putIntArray("sizes", sizes.flatMap { listOf(it.key, it.value) }.toIntArray())
    }

    private fun fill() {
        val look = draft
        fun lp(top: Float) = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = ui.px(top) }
        panel.addView(ui.segmented(LockLook.STYLES, LockLook.SHOWN.indexOf(look.style).coerceAtLeast(0)) { i -> val s = LockLook.SHOWN[i]; test(draft.copy(style = s, size = sizes[s] ?: LockLook.size(this, s))); size() }, lp(0f))
        panel.addView(pair(between(L("Cristal", "Glass"), L("Sólido", "Solid"), look.solid) { test(draft.copy(solid = it)) },
            between(L("Esmerilado", "Frosted"), L("Claro", "Clear"), look.clear) { test(draft.copy(clear = it)) }), lp(12f))
        val dots = LinearLayout(this)
        val all = ArrayList<Swatch>()
        for (i in LockLook.COLORS.indices) {
            val s = Swatch(this, LockLook.COLORS[i], ui)
            s.contentDescription = LockLook.NAMES[i]; s.isSelected = i == look.color
            s.setOnClickListener {
                for (o in all) o.isSelected = o === s
                s.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                test(draft.copy(color = i))
            }
            all.add(s); dots.addView(s, LinearLayout.LayoutParams(0, ui.px(42f), 1f))
        }
        panel.addView(dots, lp(4f))
        sizeBox = FrameLayout(this).apply { clipChildren = false }
        panel.addView(pair(sizeBox, between(L("Fino", "Thin"), L("Grueso", "Thick"), look.weight) { test(draft.copy(weight = it)) }), lp(4f))
        size()
        fun key(t: String, strong: Boolean, go: () -> Unit) = TextView(this).apply {
            text = t; textSize = 15f; gravity = Gravity.CENTER; setTextColor(if (strong) Color.WHITE else ui.text)
            typeface = android.graphics.Typeface.create(android.graphics.Typeface.DEFAULT, 600, false)
            background = android.graphics.drawable.GradientDrawable().apply { cornerRadius = 20f * ui.d; setColor(if (strong) ui.accent else if (ui.dark) 0x29FFFFFF else 0x80FFFFFF.toInt()) }
            setOnClickListener { go() }
        }
        keep = key(L("Guardar", "Save"), true) { save() }
        val on = changed; keep.isEnabled = on; keep.alpha = if (on) 1f else 0.4f
        panel.addView(LinearLayout(this).apply {
            addView(key(L("Cancelar", "Cancel"), false) { finish() }, LinearLayout.LayoutParams(0, ui.px(40f), 1f).apply { rightMargin = ui.px(5f) })
            addView(keep, LinearLayout.LayoutParams(0, ui.px(40f), 1f).apply { leftMargin = ui.px(5f) })
        }, lp(4f))
    }

    /** Cada forma recuerda su tamaño. */
    private fun size() {
        val look = draft
        sizeBox.removeAllViews()
        sizeBox.addView(between(L("Pequeño", "Small"), L("Grande", "Large"), look.size) { sizes[look.style] = it; test(draft.copy(size = it)) })
    }

    /** Dos controles en una fila: la muestra no pierde sitio. */
    private fun pair(a: View, b: View) = LinearLayout(this).apply {
        clipChildren = false
        addView(a, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { rightMargin = ui.px(10f) })
        addView(b, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { leftMargin = ui.px(10f) })
    }

    private fun between(from: String, to: String, value: Int, onChange: (Int) -> Unit) = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL; clipChildren = false
        val names = FrameLayout(this@LockEditor)
        fun tag(t: String, side: Int) = TextView(this@LockEditor).apply { text = t; textSize = 13f; setTextColor(ui.text2); gravity = side }
        names.addView(tag(from, Gravity.START)); names.addView(tag(to, Gravity.END))
        addView(names)
        addView(ui.slider(0, LockLook.STEPS, value, onChange).apply { contentDescription = L("$from a $to", "$from to $to") }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { leftMargin = -ui.px(10f); rightMargin = -ui.px(10f) })
    }

    override fun onResume() { super.onResume(); SystemBars.apply(this, ui.dark); flow.run(); view.wake() }
    override fun onPause() { backdrop.paused = true; backdrop.removeCallbacks(flow); view.rest(); super.onPause() }
    override fun onDestroy() { open.cancel(); super.onDestroy() }
}

/** Un color para elegir: círculo con un aro cuando es el actual. */
class Swatch(ctx: Context, private val tint: Int, private val ui: GlassUi, private val tint2: Int = tint) : View(ctx) {
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    override fun setSelected(on: Boolean) { super.setSelected(on); invalidate() }
    override fun onDraw(c: Canvas) {
        val x = width / 2f; val y = height / 2f; val r = min(hypot(x, y), 12f * ui.d)
        p.style = Paint.Style.FILL; p.color = tint
        if (tint2 != tint) p.shader = android.graphics.LinearGradient(x - r, y - r, x + r, y + r, tint, tint2, android.graphics.Shader.TileMode.CLAMP)
        c.drawCircle(x, y, r, p); p.shader = null
        p.style = Paint.Style.STROKE; p.strokeWidth = 1f * ui.d; p.color = if (ui.dark) 0x40FFFFFF else 0x26000000
        c.drawCircle(x, y, r, p)
        if (isSelected) { p.strokeWidth = 2f * ui.d; p.color = ui.accent; c.drawCircle(x, y, r + 3.5f * ui.d, p) }
    }
}
