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
data class LockLook(val style: Int, val solid: Int, val color: Int, val size: Int, val clear: Int = CLEAR, val weight: Int = WEIGHT, /** Lámina plana o, si no, cifras con relieve. */ val flat: Boolean = true) {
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
        /** Lo que gana el trazo en el cristal plano: sin relieve hace falta más cuerpo para ver el fondo dentro. */
        const val BODY = 0.18f
        val GLASSES get() = listOf(L("Plano", "Flat"), L("Relieve", "Raised"))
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
                p.getInt("lock_clear", CLEAR).coerceIn(0, STEPS), p.getInt("lock_weight", WEIGHT).coerceIn(0, STEPS), p.getInt("lock_relief", 0) == 0)
        }
    }
}

/**
 * Editor del bloqueo: el reloj y el fondo, juntos. Arriba, la pantalla de verdad en pequeño; abajo, los controles. Cada cambio se ve al
 * momento en la muestra, pero el bloqueo no cambia hasta tocar «Guardar». Tocar la muestra la pone a pantalla completa y otro toque la devuelve.
 */
class LockEditor : Activity() {
    private lateinit var view: LockView
    private lateinit var root: FrameLayout
    private lateinit var fast: FastRoll
    /** El fondo puesto y el que se prueba. */
    private lateinit var wallSaved: Wallpaper.LockWall
    private lateinit var wall: Wallpaper.LockWall
    /** Se acaba de encuadrar una foto: ya está puesta, y al cancelar vuelve lo que había. */
    private var shot = false
    private var done = false
    private var tab = 0
    private lateinit var backdrop: GlassBackdrop
    private lateinit var panel: LinearLayout
    private lateinit var head: View
    private lateinit var keep: TextView
    /** Lo que hay puesto, lo que se está probando y el tamaño que se le ha dado a cada forma. */
    private lateinit var saved: LockLook
    private lateinit var draft: LockLook
    private val sizes = HashMap<Int, Int>()
    private val changed get() = wall != wallSaved || shot || draft != saved || sizes.any { (s, v) -> v != LockLook.size(this, s) }
    private lateinit var sizeBox: FrameLayout
    private lateinit var ui: GlassUi
    /** 0: con los controles; 1: a pantalla completa. */
    private var full = 0f
    private val open = Spring { v -> full = v; still(); place() }
    /** El fondo se para mientras se toca algo o la muestra lo tapa, y sigue después. */
    private val flow = Runnable { if (full < 0.5f) { backdrop.paused = false; backdrop.invalidate() } }
    private fun still() { backdrop.paused = true; backdrop.removeCallbacks(flow); backdrop.postDelayed(flow, 900L) }
    private var top = 0
    private var barLit = false

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        saved = LockLook.load(this); draft = saved
        // Un cambio de foto que quedó a medias, con el editor cerrado de golpe.
        if (b == null && Wallpaper.lockHeld(this)) Wallpaper.undoLock(this)
        wallSaved = Wallpaper.lockWall(this); wall = wallSaved
        tab = b?.getInt("tab") ?: if (intent.getBooleanExtra(WALL, false)) 2 else 0
        b?.getIntArray("wall")?.let { wall = Wallpaper.LockWall(it[0], it[1], it[2]) }
        shot = Wallpaper.lockHeld(this)
        b?.getIntArray("draft")?.let { draft = LockLook(it[0], it[1], it[2], it[3], it[4], it[5], it.getOrElse(6) { 1 } == 1) }
        b?.getIntArray("sizes")?.let { for (i in it.indices step 2) sizes[it[i]] = it[i + 1] }
        onBackInvokedDispatcher.registerOnBackInvokedCallback(android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT) { leave() }
        window.setDecorFitsSystemWindows(false)
        val dark = Prefs.isDark(this)
        ui = GlassUi(this, dark)
        root = FrameLayout(this)
        backdrop = GlassBackdrop(this, dark).also { it.palette = wall.palette }
        // Guardado como imagen: mientras está quieto no cuesta nada, y todo el tiempo es para la muestra.
        backdrop.setLayerType(View.LAYER_TYPE_HARDWARE, null)
        root.addView(backdrop, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))

        fast = FastRoll(this)
        view = sample()

        panel = ui.card().apply { setPadding(ui.px(SIDE), ui.px(8f), ui.px(SIDE), ui.px(14f)); elevation = 1f }
        head = bar()
        fill()
        root.addView(head, FrameLayout.LayoutParams(MATCH_PARENT, ui.px(HEAD), Gravity.TOP))
        root.addView(panel, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT, Gravity.BOTTOM))
        backdrop.register(panel)
        root.addView(view, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))

        root.addView(fast)
        root.setOnApplyWindowInsetsListener { _, insets ->
            val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
            top = bars.top
            (head.layoutParams as FrameLayout.LayoutParams).setMargins(ui.px(10f), top, ui.px(10f), 0); head.requestLayout()
            (panel.layoutParams as FrameLayout.LayoutParams).apply { setMargins(ui.px(12f), 0, ui.px(12f), bars.bottom + ui.px(10f)) }
            panel.requestLayout()
            insets
        }
        root.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> place() }
        panel.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> place(); backdrop.invalidate() }
        setContentView(root)
        SystemBars.apply(this, dark)
    }

    /** El bloqueo de verdad, con el reloj y el fondo que se prueban. */
    private fun sample() = LockView(this, fast, editing = true, {}, {}, wall).also { v ->
        v.trial = draft
        v.contentDescription = L("Muestra del bloqueo. Toca para verla a pantalla completa", "Lock screen sample. Tap to see it full screen")
        v.setOnClickListener { if (v === view && !v.sampled()) { val on = open.target < 0.5f; v.examples(on); open.start(full, if (on) 1f else 0f, 0f, 0.42f, 0.9f, 0.001f) } }
        v.outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(v: View, o: Outline) = o.setRoundRect(0, 0, v.width, v.height, 46f * ui.d * (1f - full.coerceIn(0f, 1f)) + 0.01f)
        }
        v.clipToOutline = true
        v.elevation = 10f * ui.d
    }

    /** Otro fondo: la muestra nueva se prepara debajo de la que hay, que se funde cuando la nueva ya se ve entera. */
    private fun swap() {
        still(); backdrop.palette = wall.palette; backdrop.invalidate()
        val old = view; val new = sample()
        old.isClickable = false; old.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        root.addView(new, root.indexOfChild(old), FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        view = new; place()
        new.wake(); new.instant()
        var gone = false
        val fade = Runnable { if (!gone) { gone = true; old.animate().alpha(0f).setDuration(260L).withEndAction { old.rest(); root.removeView(old) }.start() } }
        new.onShown = { fade.run() }
        // Por si la foto no se puede leer: la muestra vieja no se queda encima.
        root.postDelayed(fade, 1500L)
    }
    private fun tryWall(next: Wallpaper.LockWall) { if (next == wall) return; wall = next; swap(); marks(); mark() }

    /** La pantalla ocupa lo que dejan los controles; a pantalla completa, los controles salen por abajo. */
    private fun place() {
        val h = view.height; if (h == 0 || panel.height == 0) return
        val gap = ui.px(14f); val from = top + ui.px(HEAD + 4f)
        val room = panel.top - from - gap
        val small = (room.toFloat() / h).coerceIn(0.2f, 1f)
        val s = small + (1f - small) * full
        view.pivotX = view.width / 2f; view.pivotY = 0f
        view.scaleX = s; view.scaleY = s
        view.translationY = from * (1f - full)
        view.invalidateOutline()
        val f = full.coerceIn(0f, 1f)
        // A pantalla completa, los iconos de arriba como en el bloqueo: en blanco, salvo sobre un fondo muy claro.
        val lit = f > 0.5f; if (lit != barLit) { barLit = lit; SystemBars.apply(this, ui.dark || lit && !view.inked) }
        panel.translationY = ui.px(24f) * f
        panel.alpha = 1f - f; head.alpha = 1f - f
    }

    /** Cambia lo que se prueba; guardar es aparte. */
    private fun test(next: LockLook) { still(); draft = next; view.trial = next; mark() }

    /** «Guardar» solo se enciende si hay algo que guardar. */
    private fun mark() { val on = changed; keep.isEnabled = on; keep.animate().alpha(if (on) 1f else 0.4f).setDuration(160L).start() }

    private fun save() {
        for ((s, v) in sizes) HomeSettings.putInt(this, "lock_size_$s", v)
        HomeSettings.putInt(this, "lock_style", draft.style); HomeSettings.putInt(this, "lock_solid", draft.solid)
        HomeSettings.putInt(this, "lock_color", draft.color); HomeSettings.putInt(this, "lock_clear", draft.clear); HomeSettings.putInt(this, "lock_weight", draft.weight)
        HomeSettings.putInt(this, "lock_relief", if (draft.flat) 0 else 1); ClockLook.rev++ // el del escritorio lo sigue
        keep.performHapticFeedback(HapticFeedbackConstants.CONFIRM)
        done = true
        if (wall != wallSaved || shot) {
            Wallpaper.putLock(this, wall)
            // El del teléfono, y la persona de la foto, mientras se cierra.
            val app = applicationContext
            Thread { if (Depth.on(app)) Depth.make(app); Wallpaper.push(app) }.start()
        }
        finish()
    }

    /** Gesto de atrás: de la muestra grande a los controles; con cambios sin guardar, pregunta. */
    private fun leave() {
        if (open.target > 0.5f) { view.examples(false); open.start(full, 0f, 0f, 0.42f, 0.9f, 0.001f); return }
        if (!changed) { finish(); return }
        GlassConfirm.show(this, ui.dark, L("¿Guardar los cambios?", "Save the changes?"), L("El bloqueo sigue como estaba hasta que los guardes.", "The lock screen stays as it was until you save them."),
            L("Guardar", "Save"), false, other = L("Descartar", "Discard") to { finish() }) { save() }
    }

    override fun onSaveInstanceState(b: Bundle) {
        super.onSaveInstanceState(b)
        b.putIntArray("draft", intArrayOf(draft.style, draft.solid, draft.color, draft.size, draft.clear, draft.weight, if (draft.flat) 1 else 0))
        b.putInt("tab", tab); b.putIntArray("wall", intArrayOf(wall.mode, wall.scene, wall.palette))
        b.putIntArray("sizes", sizes.flatMap { listOf(it.key, it.value) }.toIntArray())
    }

    private fun fill() {
        val look = draft
        fun lp(top: Float) = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = ui.px(top) }
        // Todas las páginas ocupan lo mismo: al pasar de una a otra la muestra no cambia de tamaño. Cada una lleva pocas cosas:
        // con la forma y el cristal juntos había ocho controles seguidos y costaba encontrar el que se buscaba.
        fun page() = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; clipChildren = false }
        val shape = page(); val glass = page()
        val pages = listOf(shape, glass, walls())
        fun turn(i: Int) {
            tab = i
            for ((n, p) in pages.withIndex()) {
                p.animate().cancel(); p.visibility = if (n == i) View.VISIBLE else View.INVISIBLE
                if (n == i && p.isLaidOut) { p.alpha = 0f; p.animate().alpha(1f).setDuration(180L).start() } else p.alpha = 1f
            }
        }
        panel.addView(EditorTabs(this, ui, listOf(L("Forma", "Shape"), L("Cristal", "Glass"), L("Fondo", "Wallpaper")), tab) { i -> turn(i) }, lp(0f))
        turn(tab)
        panel.addView(FrameLayout(this).apply {
            clipChildren = false
            // Forma y Cristal empiezan a la misma altura: centradas, la primera fila saltaba al cambiar.
            for (p in pages) addView(p, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT, if (p === pages[2]) Gravity.CENTER_VERTICAL else Gravity.TOP))
        }, lp(8f))

        /** Una fila de opciones dibujadas. */
        fun choices(tiles: List<EditorTile>, on: Int) = LinearLayout(this).apply {
            for ((i, t) in tiles.withIndex()) { t.isSelected = i == on; addView(t, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { if (i > 0) leftMargin = ui.px(6f) }) }
        }
        val wide = resources.displayMetrics.widthPixels - 2f * ui.px(12f + SIDE)
        val glasses = ArrayList<EditorTile>(); val shapes = ArrayList<EditorTile>()
        for ((i, name) in LockLook.STYLES.withIndex()) {
            val s = LockLook.SHOWN[i]
            shapes.add(EditorTile(this, ui, name, s, null, (wide - 18f * ui.d) / 4f) {
                for (o in shapes) o.isSelected = o.style == s
                for (o in glasses) o.style = s
                test(draft.copy(style = s, size = sizes[s] ?: LockLook.size(this, s))); size()
            })
        }
        shape.addView(choices(shapes, LockLook.SHOWN.indexOf(look.style).coerceAtLeast(0)), lp(0f))
        sizeBox = FrameLayout(this).apply { clipChildren = false }
        shape.addView(pair(sizeBox, level(L("Grosor", "Thickness"), look.weight) { test(draft.copy(weight = it)) }), lp(28f))
        size()

        for ((i, name) in LockLook.GLASSES.withIndex()) glasses.add(EditorTile(this, ui, name, look.style, i == 0, (wide - 6f * ui.d) / 2f) {
            for ((n, o) in glasses.withIndex()) o.isSelected = n == i
            test(draft.copy(flat = i == 0))
        })
        glass.addView(choices(glasses, if (look.flat) 0 else 1), lp(0f))
        glass.addView(pair(level(L("Sólido", "Solid"), look.solid) { test(draft.copy(solid = it)) },
            level(L("Transparencia", "Clarity"), look.clear) { test(draft.copy(clear = it)) }), lp(12f))
        val dots = LinearLayout(this)
        val all = ArrayList<Swatch>()
        for (i in LockLook.COLORS.indices) {
            val s = Swatch(this, LockLook.COLORS[i], ui).apply { small = true }
            s.contentDescription = LockLook.NAMES[i]; s.isSelected = i == look.color
            s.setOnClickListener {
                for (o in all) o.isSelected = o === s
                s.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                test(draft.copy(color = i))
            }
            all.add(s); dots.addView(s, LinearLayout.LayoutParams(0, ui.px(38f), 1f))
        }
        glass.addView(dots, lp(2f))
    }

    /** «Cancelar» y «Guardar», arriba y a los lados: abajo ocupaban una fila entera y le quitaban sitio a la muestra. */
    private fun bar() = FrameLayout(this).apply {
        fun word(t: String, strong: Boolean, go: () -> Unit) = object : TextView(this@LockEditor) {
            override fun getAccessibilityClassName(): CharSequence = "android.widget.Button"
        }.apply {
            text = t; textSize = 16f; gravity = Gravity.CENTER; setTextColor(if (strong) ui.text else ui.text2); setPadding(ui.px(14f), 0, ui.px(14f), 0)
            typeface = android.graphics.Typeface.create(android.graphics.Typeface.DEFAULT, if (strong) 600 else 400, false)
            setOnClickListener { go() }
        }
        addView(word(L("Cancelar", "Cancel"), false) { finish() }, FrameLayout.LayoutParams(WRAP_CONTENT, MATCH_PARENT, Gravity.START))
        keep = word(L("Guardar", "Save"), true) { save() }
        val on = changed; keep.isEnabled = on; keep.alpha = if (on) 1f else 0.4f
        addView(keep, FrameLayout.LayoutParams(WRAP_CONTENT, MATCH_PARENT, Gravity.END))
    }

    private fun key(t: String, strong: Boolean, go: () -> Unit) = TextView(this).apply {
        text = t; textSize = 15f; gravity = Gravity.CENTER; setTextColor(if (strong) Color.WHITE else ui.text)
        typeface = android.graphics.Typeface.create(android.graphics.Typeface.DEFAULT, 600, false)
        background = android.graphics.drawable.GradientDrawable().apply { cornerRadius = 20f * ui.d; setColor(if (strong) ui.accent else if (ui.dark) 0x29FFFFFF else 0x80FFFFFF.toInt()) }
        setOnClickListener { go() }
    }

    // ---------------- El fondo ----------------

    /** Una miniatura de la fila, y para qué fondo es. */
    private class Tile(val mode: Int, val scene: Int, val view: View)
    private val tiles = ArrayList<Tile>()
    private val hues = ArrayList<PaletteSwatch>()
    private lateinit var tones: View
    private lateinit var photoKeys: View
    private lateinit var about: TextView
    private lateinit var photoTile: PhotoSwatch

    /** Todos los fondos en una fila y, debajo, solo lo que vale para el elegido: el color de la luz o la foto. */
    private fun walls(): View {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; clipChildren = false }
        val row = LinearLayout(this)
        fun tile(mode: Int, scene: Int, name: String, v: View, go: () -> Unit) {
            tiles.add(Tile(mode, scene, v)); v.contentDescription = name
            v.setOnClickListener { v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK); go() }
            row.addView(LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                addView(v, LinearLayout.LayoutParams(ui.px(62f), ui.px(96f)))
                addView(TextView(this@LockEditor).apply { text = name; textSize = 12f; setTextColor(ui.text); gravity = Gravity.CENTER; maxLines = 1; setPadding(0, ui.px(4f), 0, 0); snug(name, 62f * ui.d * 0.97f) }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            }, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { rightMargin = ui.px(10f) })
        }
        // El del escritorio, tal como está: su foto, su cristal o la luz.
        val main = Wallpaper.mode(this)
        val desk: View = if (main == Wallpaper.MODE_PHOTO) PhotoSwatch(this, ui) else PaletteSwatch(this, wall.palette, ui.dark, ui.accent, if (main == Wallpaper.MODE_SCENE) Wallpaper.scene(this) else -1)
        tile(Wallpaper.FOLLOW, 0, L("Escritorio", "Home"), desk) { tryWall(wall.copy(mode = Wallpaper.FOLLOW)) }
        photoTile = PhotoSwatch(this, ui)
        tile(Wallpaper.MODE_PHOTO, 0, L("Foto", "Photo"), photoTile) { if (Wallpaper.hasLockPhoto(this) && wall.mode != Wallpaper.MODE_PHOTO) tryWall(wall.copy(mode = Wallpaper.MODE_PHOTO)) else pick() }
        tile(Wallpaper.MODE_LIGHT, 0, L("Luz", "Light"), PaletteSwatch(this, wall.palette, ui.dark, ui.accent)) { tryWall(wall.copy(mode = Wallpaper.MODE_LIGHT)) }
        for ((i, name) in Wallpaper.SCENES) tile(Wallpaper.MODE_SCENE, i, name, PaletteSwatch(this, wall.palette, ui.dark, ui.accent, i)) { tryWall(wall.copy(mode = Wallpaper.MODE_SCENE, scene = i)) }
        val shelf = android.widget.HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(row) }
        box.addView(shelf)
        val colors = LinearLayout(this)
        for (i in Palettes.shown) {
            val s = PaletteSwatch(this, i, ui.dark, ui.accent); s.contentDescription = Palettes.all[i].name; hues.add(s)
            s.setOnClickListener { s.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK); tryWall(wall.copy(palette = i)) }
            colors.addView(s, LinearLayout.LayoutParams(ui.px(36f), ui.px(36f)).apply { rightMargin = ui.px(10f) })
        }
        val strip = android.widget.HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(colors) }
        tones = strip
        photoKeys = LinearLayout(this).apply {
            addView(key(L("Cambiar foto", "Change photo"), false) { pick() }, LinearLayout.LayoutParams(0, ui.px(36f), 1f).apply { rightMargin = ui.px(5f) })
            addView(key(L("Encuadrar", "Frame"), false) { frame(null) }, LinearLayout.LayoutParams(0, ui.px(36f), 1f).apply { leftMargin = ui.px(5f) })
        }
        box.addView(FrameLayout(this).apply { addView(tones); addView(photoKeys) }, LinearLayout.LayoutParams(MATCH_PARENT, ui.px(36f)).apply { topMargin = ui.px(12f) })
        about = TextView(this).apply { textSize = 12.5f; setTextColor(ui.text2); gravity = Gravity.CENTER; maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END }
        box.addView(about, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = ui.px(8f) })
        marks(); thumbs(desk as? PhotoSwatch)
        // Lo elegido, a la vista desde el principio.
        shelf.post { tiles.firstOrNull { on(it) }?.view?.parent?.let { val v = it as View; shelf.scrollTo((v.left + v.width / 2 - shelf.width / 2).coerceAtLeast(0), 0) } }
        strip.post { colors.getChildAt(Palettes.shown.indexOf(wall.palette))?.let { strip.scrollTo((it.left + it.width / 2 - strip.width / 2).coerceAtLeast(0), 0) } }
        return box
    }
    private fun on(t: Tile) = t.mode == wall.mode && (t.mode != Wallpaper.MODE_SCENE || t.scene == wall.scene)
    private fun marks() {
        for (t in tiles) { val v = t.view; if (v is PaletteSwatch) { v.chosen = on(t); v.index = wall.palette } else if (v is PhotoSwatch) v.chosen = on(t) }
        for (s in hues) s.chosen = s.indexIs(wall.palette)
        val lit = wall.shows(this) != Wallpaper.MODE_PHOTO; val own = wall.mode == Wallpaper.MODE_PHOTO
        tones.visibility = if (lit) View.VISIBLE else View.INVISIBLE; photoKeys.visibility = if (own) View.VISIBLE else View.INVISIBLE
        about.text = if (own) L("En «Encuadrar» también pones a la persona delante de la hora", "“Frame” also lets you put the person in front of the time")
            else if (!lit) L("El mismo que el del escritorio, y cambia con él", "The same as your home screen, and changes with it")
            else L("El color de la luz también cambia en el escritorio", "The light color also changes on the home screen")
        about.textSize = 12.5f; about.snug(about.text.toString(), (resources.displayMetrics.widthPixels - 2f * ui.px(12f + SIDE)) * 0.97f)
    }
    /** Las fotos de la fila, en pequeño. */
    private fun thumbs(desk: PhotoSwatch?) {
        val app = applicationContext
        Thread {
            fun small(lock: Boolean) = Wallpaper.loadPhoto(app, lock, false)?.let { b -> val w = 220; android.graphics.Bitmap.createScaledBitmap(b, w, (b.height * w / b.width.coerceAtLeast(1)).coerceAtLeast(1), true) }
            val a = if (Wallpaper.hasLockPhoto(app)) small(true) else null; val m = if (desk != null) small(false) else null
            runOnUiThread { photoTile.photo = a; desk?.photo = m }
        }.start()
    }

    private fun pick() {
        val i = android.content.Intent(android.content.Intent.ACTION_GET_CONTENT).setType("image/*").addCategory(android.content.Intent.CATEGORY_OPENABLE)
        try { @Suppress("DEPRECATION") startActivityForResult(android.content.Intent.createChooser(i, L("Elige una foto", "Choose a photo")), REQ_PICK) }
        catch (_: Throwable) { Notice.show(this, L("No hay galería disponible", "No gallery available")) }
    }
    /** Encuadrar pone la foto; lo que había se aparta antes, por si se cancela. */
    private fun frame(uri: android.net.Uri?) {
        val app = applicationContext
        Thread { Wallpaper.holdLock(app); runOnUiThread { if (!isFinishing && !isDestroyed) FramingActivity.start(this, uri, REQ_FRAME, Wallpaper.LOCK, ask = false) } }.start()
    }
    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: android.content.Intent?) {
        @Suppress("DEPRECATION") super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQ_PICK) { val u = data?.data; if (resultCode == RESULT_OK && u != null) frame(u); return }
        if (requestCode != REQ_FRAME) return
        if (resultCode != RESULT_OK) {
            // No se cambió nada: si no había otra foto a medias, no queda nada que guardar.
            if (!shot) Wallpaper.keepLock(this)
            if (resultCode == RESULT_FIRST_USER) Notice.show(this, L("No se pudo usar esa imagen", "Couldn’t use that image"))
            return
        }
        shot = true; wall = wall.copy(mode = Wallpaper.MODE_PHOTO); swap(); marks(); mark(); thumbs(null)
        if (Depth.on(this)) {
            // La persona se recorta aparte: llega un momento después.
            val app = applicationContext
            Thread { Depth.make(app); runOnUiThread { if (!isFinishing && !isDestroyed && wall.mode == Wallpaper.MODE_PHOTO) swap() } }.start()
        }
    }

    /** Cada forma recuerda su tamaño. */
    private fun size() {
        val look = draft
        sizeBox.removeAllViews()
        sizeBox.addView(level(L("Tamaño", "Size"), look.size) { sizes[look.style] = it; test(draft.copy(size = it)) })
    }

    /** Dos controles en una fila: la muestra no pierde sitio. */
    private fun pair(a: View, b: View) = LinearLayout(this).apply {
        clipChildren = false
        addView(a, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { rightMargin = ui.px(10f) })
        addView(b, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { leftMargin = ui.px(10f) })
    }

    /** Una barra con su nombre encima: a la derecha, más. */
    private fun level(name: String, value: Int, onChange: (Int) -> Unit) = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL; clipChildren = false
        addView(TextView(this@LockEditor).apply { text = name; textSize = 13f; setTextColor(ui.text2); maxLines = 1; importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO })
        addView(ui.slider(0, LockLook.STEPS, value, onChange).apply { fine = true; contentDescription = name }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { leftMargin = -ui.px(11f); rightMargin = -ui.px(11f) })
    }

    override fun onResume() { super.onResume(); SystemBars.apply(this, ui.dark || barLit && !view.inked); flow.run(); view.wake() }
    override fun onPause() { backdrop.paused = true; backdrop.removeCallbacks(flow); view.rest(); super.onPause() }
    override fun onDestroy() { open.cancel(); if (isFinishing && !done && shot) Wallpaper.undoLock(this); super.onDestroy() }

    companion object {
        /** Se abre por el fondo. */
        const val WALL = "wall"
        /** Margen de los controles por dentro y alto de la fila de «Cancelar» y «Guardar», en dp. */
        private const val SIDE = 20f; private const val HEAD = 40f
        private const val REQ_PICK = 9
        private const val REQ_FRAME = 10
    }
}

/** Miniatura de una foto; sin foto, un «+» para elegirla. */
class PhotoSwatch(ctx: Context, private val ui: GlassUi) : View(ctx) {
    var photo: android.graphics.Bitmap? = null
        set(v) { field = v; invalidate() }
    var chosen = false
        set(v) { field = v; invalidate() }
    private val p = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val at = android.graphics.RectF()
    init {
        outlineProvider = object : ViewOutlineProvider() { override fun getOutline(v: View, o: Outline) = o.setRoundRect(0, 0, v.width, v.height, 18f * ui.d) }
        clipToOutline = true
    }
    override fun onDraw(c: Canvas) {
        val w = width.toFloat(); val h = height.toFloat(); val b = photo; val d = ui.d
        if (b != null) {
            val k = kotlin.math.max(w / b.width, h / b.height); val x = (w - b.width * k) / 2f; val y = (h - b.height * k) / 2f
            at.set(x, y, x + b.width * k, y + b.height * k); p.alpha = 255; c.drawBitmap(b, null, at, p)
        } else {
            p.style = Paint.Style.FILL; p.color = if (ui.dark) 0x29FFFFFF else 0x80FFFFFF.toInt(); c.drawRect(0f, 0f, w, h, p)
            p.style = Paint.Style.STROKE; p.strokeWidth = 2f * d; p.strokeCap = Paint.Cap.ROUND; p.color = ui.text2
            c.drawLine(w / 2f - 8f * d, h / 2f, w / 2f + 8f * d, h / 2f, p); c.drawLine(w / 2f, h / 2f - 8f * d, w / 2f, h / 2f + 8f * d, p)
        }
        if (chosen) { p.style = Paint.Style.STROKE; p.strokeWidth = 4f * d; p.color = ui.accent; c.drawRoundRect(2f * d, 2f * d, w - 2f * d, h - 2f * d, 16f * d, 16f * d, p) }
        p.style = Paint.Style.FILL
    }
}

/** Un color para elegir: círculo con un aro cuando es el actual. */
class Swatch(ctx: Context, private val tint: Int, private val ui: GlassUi, private val tint2: Int = tint) : View(ctx) {
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    /** Puntos pequeños, y el elegido con un aro neutro: en el editor del bloqueo el color lo pone el reloj. */
    var small = false
    override fun setSelected(on: Boolean) { super.setSelected(on); invalidate() }
    override fun onDraw(c: Canvas) {
        val x = width / 2f; val y = height / 2f; val r = min(hypot(x, y), (if (small) 9f else 12f) * ui.d)
        p.style = Paint.Style.FILL; p.color = tint
        if (tint2 != tint) p.shader = android.graphics.LinearGradient(x - r, y - r, x + r, y + r, tint, tint2, android.graphics.Shader.TileMode.CLAMP)
        c.drawCircle(x, y, r, p); p.shader = null
        p.style = Paint.Style.STROKE; p.strokeWidth = 1f * ui.d; p.color = if (ui.dark) 0x40FFFFFF else 0x26000000
        c.drawCircle(x, y, r, p)
        if (isSelected) { p.strokeWidth = (if (small) 1.5f else 2f) * ui.d; p.color = if (small) (if (ui.dark) 0xB3FFFFFF.toInt() else 0x80000000.toInt()) else ui.accent; c.drawCircle(x, y, r + 3.5f * ui.d, p) }
    }
}
