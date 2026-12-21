package com.hwalux.launcher

import android.app.Activity
import android.app.Dialog
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.text.Editable
import android.text.TextPaint
import android.text.TextUtils
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.Window
import android.view.WindowInsets
import android.view.WindowManager
import android.widget.AbsListView
import android.widget.BaseAdapter
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.GridView
import android.widget.LinearLayout
import android.widget.TextView
import java.text.Normalizer
import java.util.Locale
import kotlin.math.max

/** Apps para meter en una carpeta: se marcan las que se quieran y entran todas a la vez. Los iconos ya están en memoria. */
class AppPickerSheet(
    private val act: Activity,
    private val dark: Boolean,
    private val title: String,
    private val apps: List<AppInfo>,
    private val onPick: (List<String>) -> Unit,
    private val onClose: () -> Unit,
) {
    private val ui = GlassUi(act, dark)
    private val dialog = Dialog(act)
    private val names = apps.map { plain(it.label) }
    private var shown: List<AppInfo> = apps
    private val chosen = LinkedHashSet<String>()
    private val adapter = Cells()
    private lateinit var ok: TextView

    private fun plain(s: String) = Normalizer.normalize(s.lowercase(Locale.ROOT), Normalizer.Form.NFD).filter { Character.getType(it) != Character.NON_SPACING_MARK.toInt() }

    fun close() = dialog.dismiss()

    fun show() {
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        val root = SheetRoot(act)
        root.orientation = LinearLayout.VERTICAL
        root.onDismiss = { dialog.dismiss() }
        root.setPadding(ui.px(18f), ui.px(10f), ui.px(18f), 0)
        // Sin esto el buscador se queda el foco y sale el teclado al abrir.
        root.isFocusableInTouchMode = true
        root.background = GradientDrawable().apply {
            val r = 30f * ui.d
            cornerRadii = floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f)
            setColor(if (dark) 0xF71B1D24.toInt() else 0xF9F3F4F7.toInt())
            setStroke(1, if (dark) 0x33FFFFFF else 0x88FFFFFF.toInt())
        }
        root.addView(FrameLayout(act).apply {
            addView(View(act).apply {
                background = GradientDrawable().apply { cornerRadius = 2f * ui.d; setColor(if (dark) 0x55FFFFFF else 0x33000000) }
            }, FrameLayout.LayoutParams(ui.px(38f), ui.px(4f), Gravity.CENTER))
        }, LinearLayout.LayoutParams(MATCH_PARENT, ui.px(14f)))

        val top = LinearLayout(act)
        top.gravity = Gravity.CENTER_VERTICAL
        top.addView(TextView(act).apply {
            text = title; textSize = 24f; setTextColor(ui.text)
            typeface = Typeface.create(Typeface.DEFAULT, 700, false)
            maxLines = 1; ellipsize = TextUtils.TruncateAt.END
            setPadding(ui.px(4f), ui.px(6f), ui.px(10f), ui.px(4f))
        }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        // Arriba: el teclado no lo tapa.
        ok = TextView(act).apply {
            textSize = 15f; gravity = Gravity.CENTER; maxLines = 1
            typeface = Typeface.create(Typeface.DEFAULT, 600, false)
            setPadding(ui.px(18f), ui.px(10f), ui.px(18f), ui.px(10f))
            setOnClickListener { if (chosen.isNotEmpty()) { val all = chosen.toList(); dialog.dismiss(); onPick(all) } }
        }
        top.addView(ok)
        root.addView(top)
        root.addView(TextView(act).apply {
            text = L("Las que ya estén en el escritorio se mueven aquí", "Apps already on the home screen move here")
            textSize = 14f; setTextColor(ui.text2)
            setPadding(ui.px(4f), 0, 0, ui.px(10f))
        })
        val none = TextView(act).apply { text = L("Ninguna app con ese nombre", "No apps with that name"); textSize = 14f; setTextColor(ui.text2); gravity = Gravity.CENTER; setPadding(0, ui.px(30f), 0, 0); visibility = View.GONE }
        root.addView(EditText(GlassWindow.themed(act, dark)).apply {
            isSingleLine = true; hint = L("Buscar", "Search"); textSize = 16f
            setTextColor(ui.text); setHintTextColor(ui.text2)
            background = GradientDrawable().apply { cornerRadius = 18f * ui.d; setColor(if (dark) 0x1FFFFFFF else 0x12000000) }
            GlassWindow.tintInput(this, ui)
            setPadding(ui.px(16f), ui.px(11f), ui.px(16f), ui.px(11f))
            imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun afterTextChanged(s: Editable?) {
                    val q = plain(s?.toString()?.trim() ?: "")
                    shown = if (q.isEmpty()) apps else apps.filterIndexed { i, _ -> names[i].contains(q) }
                    none.visibility = if (shown.isEmpty()) View.VISIBLE else View.GONE
                    adapter.notifyDataSetChanged()
                }
            })
        }, ui.lp())
        val bottom = ui.px(36f)
        val grid = GridView(act).apply {
            numColumns = 4
            selector = ColorDrawable(0)
            isVerticalScrollBarEnabled = false
            clipToPadding = false
            setPadding(0, ui.px(12f), 0, bottom)
            adapter = this@AppPickerSheet.adapter
            setOnItemClickListener { _, v, i, _ -> toggle(shown[i], v as Cell) }
            setOnApplyWindowInsetsListener { v, w -> v.setPadding(0, ui.px(12f), 0, max(bottom, w.getInsets(WindowInsets.Type.ime()).bottom + ui.px(12f))); w }
        }
        root.atTop = { !grid.canScrollVertically(-1) }
        val body = FrameLayout(act)
        body.addView(grid, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        body.addView(none, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        root.addView(body, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
        paintOk()

        dialog.setContentView(root)
        dialog.setOnDismissListener { onClose() }
        dialog.window?.let { w ->
            w.setLayout(MATCH_PARENT, (act.resources.displayMetrics.heightPixels * 0.80f).toInt())
            w.setGravity(Gravity.BOTTOM)
            w.setDecorFitsSystemWindows(false)
            w.attributes = w.attributes.apply { fitInsetsTypes = 0 }
            w.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_HIDDEN or WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
            w.setBackgroundDrawable(ColorDrawable(0))
            w.setDimAmount(0.32f)
            w.setWindowAnimations(android.R.style.Animation_InputMethod)
        }
        dialog.show()
    }

    private fun toggle(a: AppInfo, v: Cell) {
        if (!chosen.remove(a.key)) chosen.add(a.key)
        v.performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK)
        v.mark(a.key in chosen, true)
        paintOk()
    }

    private fun paintOk() {
        val n = chosen.size
        ok.text = if (n == 0) L("Añadir", "Add") else L("Añadir $n", "Add $n")
        ok.isEnabled = n > 0
        ok.setTextColor(if (n > 0) Color.WHITE else ui.text2)
        ok.background = GradientDrawable().apply { cornerRadius = 20f * ui.d; setColor(if (n > 0) ui.accent else if (dark) 0x1FFFFFFF else 0x12000000) }
    }

    private inner class Cells : BaseAdapter() {
        override fun getCount() = shown.size
        override fun getItem(i: Int): Any = shown[i]
        override fun getItemId(i: Int) = i.toLong()
        override fun getView(i: Int, old: View?, parent: ViewGroup): View {
            val c = old as? Cell ?: Cell(act, ui).apply { layoutParams = AbsListView.LayoutParams(MATCH_PARENT, ui.px(96f)) }
            c.app = shown[i]
            c.mark(shown[i].key in chosen, false)
            return c
        }
    }

    /** Icono, nombre y la marca de elegida, en una sola vista. */
    private class Cell(ctx: Context, private val ui: GlassUi) : View(ctx) {
        private val pic = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
        private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
        private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND; color = Color.WHITE; strokeWidth = 2.2f * ui.d }
        private val name = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { color = ui.text; textSize = 12f * resources.displayMetrics.scaledDensity; textAlign = Paint.Align.CENTER }
        private val r = RectF()
        private val tick = android.graphics.Path()
        private var text: CharSequence = ""
        private var on = 0f
        private var goal = 0f
        private var anim: android.animation.ValueAnimator? = null
        var app: AppInfo? = null
            set(v) { if (field === v) return; field = v; contentDescription = v?.label; fit(); invalidate() }

        fun mark(yes: Boolean, move: Boolean) {
            goal = if (yes) 1f else 0f
            stateDescription = if (yes) L("Elegida", "Selected") else L("Sin elegir", "Not selected")
            anim?.cancel()
            if (!move) { if (on != goal) { on = goal; invalidate() }; return }
            anim = android.animation.ValueAnimator.ofFloat(on, goal).apply {
                duration = 180L; interpolator = android.view.animation.DecelerateInterpolator(1.6f)
                addUpdateListener { on = it.animatedValue as Float; invalidate() }
                start()
            }
        }

        private fun fit() { text = if (width > 0) TextUtils.ellipsize(app?.label ?: "", name, width - 8f * ui.d, TextUtils.TruncateAt.END) else "" }
        override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) = fit()

        override fun onDraw(c: Canvas) {
            val a = app ?: return
            val d = ui.d; val s = 56f * d; val cx = width / 2f; val top = 6f * d
            val cut = s * 0.05f * on
            r.set(cx - s / 2f + cut, top + cut, cx + s / 2f - cut, top + s - cut)
            c.drawBitmap(a.icon, null, r, pic)
            c.drawText(text, 0, text.length, cx, top + s + 17f * d, name)
            if (on <= 0.01f) return
            val x = cx + s / 2f - 5f * d; val y = top + 6f * d; val q = 10.5f * d * on
            fill.color = Color.WHITE; c.drawCircle(x, y, q + 1.5f * d * on, fill)
            fill.color = ui.accent; c.drawCircle(x, y, q, fill)
            tick.rewind(); tick.moveTo(x - q * 0.42f, y + q * 0.04f); tick.lineTo(x - q * 0.1f, y + q * 0.36f); tick.lineTo(x + q * 0.46f, y - q * 0.32f)
            line.alpha = (255 * on).toInt(); c.drawPath(tick, line)
        }
    }
}
