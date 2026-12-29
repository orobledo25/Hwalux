package com.hwalux.launcher

import android.app.Activity
import android.content.Context
import android.graphics.Canvas
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.RuntimeShader
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewOutlineProvider
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.Window
import android.view.WindowManager
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView

/** Miniatura viva de una paleta de la luz inmersiva o, con [scene], de un fondo de cristal. */
class PaletteSwatch(context: Context, index: Int, private val dark: Boolean, private val accent: Int, private val scene: Int = -1) : View(context) {
    /** Cambia si se elige otra paleta: los fondos de cristal la siguen. */
    var index = index
        set(v) { field = v; invalidate() }
    fun indexIs(i: Int) = index == i
    private val shader = RuntimeShader(if (scene >= 0) Shaders.SCENE else Shaders.LIGHT)
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.shader = this@PaletteSwatch.shader }
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val d = resources.displayMetrics.density
    var chosen = false
        set(v) { field = v; invalidate() }

    init {
        outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) { outline.setRoundRect(0, 0, view.width, view.height, 18f * d) }
        }
        clipToOutline = true
        // Guardada como imagen: al desplazar la página no se vuelve a calcular el sombreado en cada cuadro.
        setLayerType(LAYER_TYPE_HARDWARE, null)
    }

    override fun onDraw(c: Canvas) {
        val w = width.toFloat(); val h = height.toFloat()
        if (scene >= 0) Wallpaper.paintScene(shader, w, h, scene, index, 1f, dark) else {
        shader.setFloatUniform("iResolution", w, h)
        shader.setFloatUniform("iTime", 6f)
        shader.setFloatUniform("iTilt", 0f, 0f)
        shader.setFloatUniform("iPage", 0.2f)
        shader.setFloatUniform("iDark", if (dark) 1f else 0f)
        Palettes.apply(shader, index, dark, 1f)
        }
        c.drawRect(0f, 0f, w, h, paint)
        if (chosen) {
            ring.color = accent; ring.strokeWidth = 4f * d
            c.drawRoundRect(2f * d, 2f * d, w - 2f * d, h - 2f * d, 16f * d, 16f * d, ring)
        }
    }
}

object PalettePicker {
    /** Fila horizontal de paletas con nombre; [onPick] al tocar una. */
    fun row(ctx: Context, ui: GlassUi, current: Int, onPick: (Int) -> Unit): HorizontalScrollView {
        val hs = HorizontalScrollView(ctx)
        hs.isHorizontalScrollBarEnabled = false
        val row = LinearLayout(ctx)
        row.orientation = LinearLayout.HORIZONTAL
        val swatches = ArrayList<PaletteSwatch>()
        for (i in Palettes.shown) {
            val col = LinearLayout(ctx)
            col.orientation = LinearLayout.VERTICAL
            col.gravity = Gravity.CENTER_HORIZONTAL
            col.setPadding(0, 0, ui.px(10f), 0)
            val sw = PaletteSwatch(ctx, i, ui.dark, ui.accent)
            sw.chosen = i == current
            swatches.add(sw)
            col.addView(sw, LinearLayout.LayoutParams(ui.px(74f), ui.px(128f)))
            col.addView(TextView(ctx).apply {
                text = Palettes.all[i].name; textSize = 12f; setTextColor(ui.text); gravity = Gravity.CENTER
                setPadding(0, ui.px(6f), 0, 0)
            })
            sw.setOnClickListener {
                for (s in swatches) s.chosen = s === sw
                sw.performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK)
                onPick(i)
            }
            row.addView(col)
        }
        hs.addView(row)
        // La elegida, a la vista desde el principio aunque esté al final de la fila.
        val seat = Palettes.shown.indexOf(current)
        if (seat > 1) hs.post { row.getChildAt(seat)?.let { hs.scrollTo((it.left + it.width / 2 - hs.width / 2).coerceAtLeast(0), 0) } }
        return hs
    }

    /** Cuál de las miniaturas de [sceneRow] está puesta; -2: ninguna. */
    fun chosen(mode: Int, scene: Int) = when (mode) { Wallpaper.MODE_SCENE -> scene; Wallpaper.MODE_LIGHT -> -1; else -> -2 }

    /** Los fondos de cristal en la paleta actual; el primero, -1, es la luz sola. [swatches] recibe las miniaturas. */
    fun sceneRow(ctx: Context, ui: GlassUi, swatches: MutableList<PaletteSwatch>, now: Int = chosen(Wallpaper.mode(ctx), Wallpaper.scene(ctx)), onPick: (Int) -> Unit): LinearLayout {
        val box = LinearLayout(ctx); box.orientation = LinearLayout.VERTICAL
        var row = box
        for ((n, scene) in (listOf(-1 to L("Luz", "Light")) + Wallpaper.SCENES).withIndex()) {
            val (i, name) = scene
            // De tres en tres: seis en una fila quedaban demasiado estrechos para ver el dibujo.
            if (n % 3 == 0) row = LinearLayout(ctx).also { box.addView(it, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { if (n > 0) topMargin = ui.px(12f) }) }
            val sw = PaletteSwatch(ctx, Palettes.index(ctx), ui.dark, ui.accent, i)
            sw.chosen = i == now; sw.contentDescription = name; swatches.add(sw)
            sw.setOnClickListener {
                for (s in swatches) s.chosen = s === sw
                sw.performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK)
                onPick(i)
            }
            val col = LinearLayout(ctx); col.orientation = LinearLayout.VERTICAL; col.gravity = Gravity.CENTER_HORIZONTAL; col.setPadding(0, 0, ui.px(10f), 0)
            col.addView(sw, LinearLayout.LayoutParams(MATCH_PARENT, ui.px(168f)))
            col.addView(TextView(ctx).apply { text = name; textSize = 12f; setTextColor(ui.text); gravity = Gravity.CENTER; setPadding(0, ui.px(6f), 0, 0) })
            row.addView(col, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        }
        return box
    }

    /** Hoja con los fondos de cristal (desde el escritorio). */
    fun scenes(act: Activity, dark: Boolean, onPick: (Int) -> Unit) {
        val ui = GlassUi(act, dark)
        sheet(act, ui, dark, L("Fondos de cristal", "Glass wallpapers"), L("Toman los colores de la luz que elijas", "They take the colors of the light you choose")) { it.addView(sceneRow(act, ui, ArrayList(), onPick = onPick), LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT)) }
    }

    /** Hoja de cristal con las paletas (desde el escritorio). */
    fun show(act: Activity, dark: Boolean, current: Int, onLevel: () -> Unit, onPick: (Int) -> Unit) {
        val ui = GlassUi(act, dark)
        sheet(act, ui, dark, L("Colores de la luz", "Light colors"), L("Elige una paleta para el fondo", "Choose a palette for the wallpaper")) { box ->
            box.addView(row(act, ui, current) { i -> onPick(i) }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            box.addView(ui.sliderRow(L("Intensidad", "Intensity"), 0, Palettes.MAX_LEVEL, Palettes.levelPct(act), " %", 5) { v -> Palettes.setLevelPct(act, v); onLevel() },
                LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = ui.px(12f); rightMargin = ui.px(10f) })
        }
    }

    /** Hoja de cristal pegada abajo. [blurDp] 0: lo de detrás se ve nítido, para ver los cambios en él. */
    internal fun sheet(act: Activity, ui: GlassUi, dark: Boolean, title: String, about: String, blurDp: Float = 8f, fill: (LinearLayout) -> Unit): android.app.Dialog {
        val dialog = GlassWindow.dialog(act, dark)
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        val box = LinearLayout(act)
        box.orientation = LinearLayout.VERTICAL
        box.setPadding(ui.px(20f), ui.px(18f), ui.px(10f), ui.px(26f))
        box.addView(TextView(act).apply {
            text = title; textSize = 22f; setTextColor(ui.text)
            typeface = Typeface.create(Typeface.DEFAULT, 700, false)
        })
        box.addView(TextView(act).apply {
            text = about; textSize = 14f; setTextColor(ui.text2)
            setPadding(0, 0, 0, ui.px(14f))
        })
        fill(box)
        box.clipChildren = false; box.clipToPadding = false
        dialog.setContentView(box)
        val w = dialog.window
        if (w != null) {
            w.setLayout(MATCH_PARENT, WRAP_CONTENT)
            w.setGravity(Gravity.BOTTOM)
            GlassWindow.apply(dialog, act, ui, blurDp = blurDp, cornerDp = 30f, dim = 0f, bottom = true)
            w.setWindowAnimations(android.R.style.Animation_InputMethod)
        }
        dialog.show()
        return dialog
    }
}
