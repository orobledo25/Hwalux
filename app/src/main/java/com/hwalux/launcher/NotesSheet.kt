package com.hwalux.launcher

import android.app.Activity
import android.app.Dialog
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.text.Editable
import android.text.InputType
import android.text.TextUtils
import android.text.TextWatcher
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.Window
import android.view.WindowInsets
import android.view.WindowManager
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import kotlin.math.max

/** El editor de notas y la lista de todas, en una hoja sobre el escritorio. Se guarda solo; una nota vacía no se guarda. */
internal class NotesSheet(private val act: Activity, private val onClose: () -> Unit) {
    // Del color de los widgets: siguen el tema del teléfono.
    private val paper = Paper(act.resources.displayMetrics.density).also { it.dress(act.resources) }
    private val dark = paper.night
    private val ui = GlassUi(act, dark)
    private val dialog = Dialog(act)
    private val root = SheetRoot(act)
    private val body = FrameLayout(act)
    private val head = LinearLayout(act)
    private var note: Notes.Note? = null
    private var input: EditText? = null
    private var pad = 0

    fun close() = dialog.dismiss()
    /** La pantalla se va (llamada, bloqueo, otra app): lo escrito no espera al cierre. */
    fun keep() { root.removeCallbacks(later); store() }

    fun show(n: Notes.Note?) {
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        root.orientation = LinearLayout.VERTICAL
        root.onDismiss = { dialog.dismiss() }
        root.setPadding(ui.px(18f), ui.px(10f), ui.px(18f), 0)
        root.addView(FrameLayout(act).apply {
            addView(View(act).apply { background = GradientDrawable().apply { cornerRadius = 2f * ui.d; setColor(if (dark) 0x55FFFFFF else 0x33000000) } }, FrameLayout.LayoutParams(ui.px(38f), ui.px(4f), Gravity.CENTER))
        }, LinearLayout.LayoutParams(MATCH_PARENT, ui.px(14f)))
        head.gravity = Gravity.CENTER_VERTICAL
        root.addView(head, LinearLayout.LayoutParams(MATCH_PARENT, ui.px(52f)))
        root.addView(body, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
        root.setOnApplyWindowInsetsListener { _, w ->
            pad = max(w.getInsets(WindowInsets.Type.ime()).bottom, w.getInsets(WindowInsets.Type.navigationBars()).bottom)
            body.setPadding(0, 0, 0, pad); w
        }
        dialog.setContentView(root)
        dialog.setOnDismissListener { root.removeCallbacks(later); store(); onClose() }
        dialog.window?.let { w ->
            w.setLayout(MATCH_PARENT, (act.resources.displayMetrics.heightPixels * 0.86f).toInt())
            w.setGravity(Gravity.BOTTOM)
            w.setDecorFitsSystemWindows(false)
            w.attributes = w.attributes.apply { fitInsetsTypes = 0 }
            w.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
            w.setBackgroundDrawable(ColorDrawable(0))
            w.setDimAmount(0.32f)
            w.setWindowAnimations(android.R.style.Animation_InputMethod)
        }
        edit(n ?: Notes.fresh())
        dialog.show()
        dialog.setOnKeyListener { _, code, e ->
            // Atrás desde la lista vuelve al escritorio; desde una nota, también: se abrió para ella.
            if (code == android.view.KeyEvent.KEYCODE_BACK && e.action == android.view.KeyEvent.ACTION_UP && !e.isCanceled) { dialog.dismiss(); true } else false
        }
    }

    private fun tint(color: Int) {
        val c = Notes.sheet(color, dark); val r = 30f * ui.d
        root.background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, c).apply { cornerRadii = floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f); setStroke(1, if (dark) 0x33FFFFFF else 0x88FFFFFF.toInt()) }
    }

    private fun button(icon: Int, name: String, on: Boolean = false, tap: (Glyph) -> Unit) = Glyph(act, icon, if (icon == BIN) ui.danger else paper.ink, Notes.mark(note?.color ?: 1, dark)).apply {
        contentDescription = name; this.on = on; setOnClickListener { tap(this) }
        layoutParams = LinearLayout.LayoutParams(ui.px(44f), ui.px(44f))
    }
    private fun label(t: String, size: Float, weight: Int, color: Int) = TextView(act).apply { text = t; textSize = size; setTextColor(color); typeface = Typeface.create(Typeface.DEFAULT, weight, false) }

    // ---------------- Escribir ----------------

    private val later = Runnable { store() }
    private fun store() {
        val n = note ?: return; val t = input?.text?.toString()?.trimEnd() ?: return
        val old = Notes.get(act, n.id)
        if (t.isBlank()) { if (old != null) Notes.drop(act, n.id); return }
        // Solo cuenta como cambio lo escrito: mirar una nota o cambiarle el color no la sube.
        val new = n.with(text = t, at = if (old == null || old.text != t) System.currentTimeMillis() else old.at)
        if (old == null || old.text != new.text || old.pin != new.pin || old.color != new.color) { note = new; Notes.save(act, new) }
    }

    private fun edit(n: Notes.Note) {
        note = n; tint(n.color)
        head.removeAllViews(); body.removeAllViews()
        head.addView(button(LIST, L("Todas las notas", "All notes")) { store(); list() })
        head.addView(View(act), LinearLayout.LayoutParams(0, 1, 1f))
        head.addView(button(CHECK, L("Casilla", "Checkbox")) { checkbox() })
        head.addView(button(DROP, L("Color", "Colour")) { v ->
            val m = note ?: return@button; val next = m.with(color = (m.color + 1) % Notes.COLORS); note = next
            v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK); tint(next.color); store()
            for (i in 0 until head.childCount) (head.getChildAt(i) as? Glyph)?.mark = Notes.mark(next.color, dark)
        })
        head.addView(button(PIN, L("Fijar arriba", "Pin to top"), n.pin) { v -> note?.let { note = it.with(pin = !it.pin); v.on = !it.pin; v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK); store() } })
        head.addView(button(BIN, L("Borrar nota", "Delete note")) {
            val m = note ?: return@button
            if (input?.text.isNullOrBlank()) dialog.dismiss()
            else GlassConfirm.show(act, dark, L("¿Borrar esta nota?", "Delete this note?"), L("No se puede deshacer.", "This can’t be undone."), L("Borrar", "Delete"), true) {
                note = null; root.removeCallbacks(later); Notes.drop(act, m.id); if (Notes.all(act).isEmpty()) dialog.dismiss() else list()
            }
        })
        val e = Lines(GlassWindow.themed(act, dark)).apply {
            setText(n.text); hint = L("Escribe algo…", "Write something…"); textSize = 17f
            setTextColor(paper.ink); setHintTextColor(paper.sub); background = null
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            gravity = Gravity.TOP or Gravity.START; setLineSpacing(0f, 1.18f); isVerticalScrollBarEnabled = false
            setPadding(ui.px(6f), ui.px(8f), ui.px(6f), ui.px(18f))
            GlassWindow.tintInput(this, ui)
        }
        input = e
        e.addTextChangedListener(object : TextWatcher {
            private var at = -1
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) { at = if (s != null && c == b + 1 && s[a + c - 1] == '\n') a + c - 1 else -1 }
            override fun afterTextChanged(s: Editable) {
                val i = at; at = -1
                // Al pasar de renglón en una lista, otra casilla; si la de antes estaba vacía, la lista acaba.
                if (i >= 0 && i < s.length) {
                    val from = s.lastIndexOf('\n', i - 1) + 1
                    if (boxed(s, from)) { if (i - from <= 2) s.delete(from, i + 1) else s.insert(i + 1, Notes.OPEN) }
                }
                root.removeCallbacks(later); root.postDelayed(later, 900L)
            }
        })
        body.addView(e, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        root.atTop = { !e.canScrollVertically(-1) && !e.hasSelection() }
        e.setSelection(e.text.length)
        // Una nota nueva pide el teclado; una ya escrita se abre para leerla.
        if (n.text.isEmpty()) { e.requestFocus(); e.postDelayed({ e.requestFocus(); act.getSystemService(InputMethodManager::class.java).showSoftInput(e, 0) }, 260L) }
        else { root.isFocusableInTouchMode = true; root.requestFocus() }
    }

    private fun boxed(s: CharSequence, from: Int) = s.startsWith(Notes.OPEN, from) || s.startsWith(Notes.DONE, from)

    /** Pone o quita la casilla del renglón donde se escribe. */
    private fun checkbox() {
        val e = input ?: return; val s = e.text
        val at = e.selectionStart.coerceIn(0, s.length); val from = s.lastIndexOf('\n', at - 1) + 1
        if (boxed(s, from)) s.delete(from, from + 2) else s.insert(from, Notes.OPEN)
        e.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
    }

    /** El campo de texto: tocar una casilla la marca en vez de llevar allí el cursor. */
    private class Lines(ctx: Context) : EditText(ctx) {
        private var box = -1
        @android.annotation.SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(e: MotionEvent): Boolean {
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> { box = boxAt(e.x, e.y); if (box >= 0) return true }
                MotionEvent.ACTION_UP -> if (box >= 0) {
                    val i = box; box = -1
                    if (boxAt(e.x, e.y) == i) { text.replace(i, i + 1, if (text[i] == '☐') "☑" else "☐"); performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK) }
                    return true
                }
                MotionEvent.ACTION_CANCEL -> box = -1
                else -> if (box >= 0) return true
            }
            return super.onTouchEvent(e)
        }
        private fun boxAt(x: Float, y: Float): Int {
            val l = layout ?: return -1
            val yy = y - totalPaddingTop + scrollY; if (yy < 0f || yy > l.height) return -1
            val i = l.getLineStart(l.getLineForVertical(yy.toInt()))
            if (i >= text.length || text[i] != '☐' && text[i] != '☑' || i > 0 && text[i - 1] != '\n') return -1
            return if (x < l.getPrimaryHorizontal(i + 1) + totalPaddingLeft + 6f * resources.displayMetrics.density) i else -1
        }
    }

    // ---------------- Todas ----------------

    private fun list() {
        act.getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(root.windowToken, 0)
        note = null; input = null; tint(1)
        head.removeAllViews(); body.removeAllViews()
        head.addView(label(L("Notas", "Notes"), 24f, 700, paper.ink).apply { setPadding(ui.px(4f), 0, 0, 0) }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        head.addView(button(PLUS, L("Nota nueva", "New note")) { edit(Notes.fresh()) })
        val rows = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL; setPadding(0, ui.px(6f), 0, ui.px(20f)) }
        for (n in Notes.all(act)) {
            val c = Notes.sheet(n.color, dark)
            rows.addView(LinearLayout(act).apply {
                orientation = LinearLayout.VERTICAL; setPadding(ui.px(16f), ui.px(13f), ui.px(16f), ui.px(13f))
                background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, c).apply { cornerRadius = 20f * ui.d; setStroke(max(1, ui.px(0.8f)), if (dark) 0x26FFFFFF else 0x14000000) }
                addView(label((if (n.pin) "● " else "") + n.title, 16f, 600, paper.ink).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END })
                val more = n.text.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.drop(1).joinToString("  ·  ")
                if (more.isNotEmpty()) addView(label(more, 13.5f, 400, paper.sub).apply { maxLines = 2; ellipsize = TextUtils.TruncateAt.END; setPadding(0, ui.px(3f), 0, 0) })
                setOnClickListener { edit(Notes.get(act, n.id) ?: return@setOnClickListener) }
            }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = ui.px(10f) })
        }
        val scroll = ScrollView(act).apply { isVerticalScrollBarEnabled = false; addView(rows) }
        root.atTop = { !scroll.canScrollVertically(-1) }
        body.addView(scroll, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
    }

    /** Los botones de arriba, dibujados. */
    private class Glyph(ctx: Context, private val icon: Int, private val ink: Int, mark: Int) : View(ctx) {
        var mark = mark
            set(v) { field = v; invalidate() }
        var on = false
            set(v) { field = v; isSelected = v; invalidate() }
        private val d = resources.displayMetrics.density
        private val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeWidth = 1.9f * d; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
        private val path = Path()
        override fun onDraw(c: Canvas) {
            val x = width / 2f; val y = height / 2f
            fun line(vararg v: Float) { path.reset(); path.moveTo(x + v[0] * d, y + v[1] * d); for (i in 2 until v.size step 2) path.lineTo(x + v[i] * d, y + v[i + 1] * d); c.drawPath(path, p) }
            p.color = ink; p.style = Paint.Style.STROKE
            when (icon) {
                LIST -> for (i in -1..1) { line(-4f, i * 6f, 9f, i * 6f); p.style = Paint.Style.FILL; c.drawCircle(x - 8.5f * d, y + i * 6f * d, 1.5f * d, p); p.style = Paint.Style.STROKE }
                CHECK -> { c.drawRoundRect(x - 8.5f * d, y - 8.5f * d, x + 8.5f * d, y + 8.5f * d, 4.5f * d, 4.5f * d, p); line(-4f, 0.3f, -1.2f, 3.2f, 4.2f, -3f) }
                DROP -> { p.style = Paint.Style.FILL; p.color = mark; c.drawCircle(x, y, 8.5f * d, p); p.style = Paint.Style.STROKE; p.color = ink; p.alpha = 90; c.drawCircle(x, y, 10.8f * d, p); p.alpha = 255 }
                PIN -> {
                    if (on) p.color = mark
                    path.reset(); path.moveTo(x - 4.5f * d, y - 9f * d); path.lineTo(x + 4.5f * d, y - 9f * d); path.lineTo(x + 3.4f * d, y - 1.5f * d); path.lineTo(x + 7f * d, y + 2.8f * d); path.lineTo(x - 7f * d, y + 2.8f * d); path.lineTo(x - 3.4f * d, y - 1.5f * d); path.close()
                    if (on) p.style = Paint.Style.FILL_AND_STROKE; c.drawPath(path, p); p.style = Paint.Style.STROKE; line(0f, 3f, 0f, 9.5f)
                }
                BIN -> { line(-8f, -5.5f, 8f, -5.5f); line(-3f, -5.5f, -3f, -8.5f, 3f, -8.5f, 3f, -5.5f); line(-6.2f, -5.5f, -5.2f, 9f, 5.2f, 9f, 6.2f, -5.5f) }
                PLUS -> { p.style = Paint.Style.FILL; p.color = mark; c.drawCircle(x, y, 17f * d, p); p.style = Paint.Style.STROKE; p.color = Color.WHITE; line(-6.5f, 0f, 6.5f, 0f); line(0f, -6.5f, 0f, 6.5f) }
            }
        }
    }

    private companion object { const val LIST = 0; const val CHECK = 1; const val DROP = 2; const val PIN = 3; const val BIN = 4; const val PLUS = 5 }
}
