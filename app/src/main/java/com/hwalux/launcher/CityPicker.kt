package com.hwalux.launcher

import android.app.Activity
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.Window
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/** Buscador de ciudad: los resultados salen al escribir, con su estado y país para no confundirlas. */
object CityPicker {
    private const val WAIT_MS = 250L
    private const val MIN_CHARS = 3

    fun show(act: Activity, dark: Boolean, onPick: (Weather.City) -> Unit) {
        val ui = GlassUi(act, dark)
        val dialog = GlassWindow.dialog(act, dark)
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        val box = LinearLayout(act)
        box.orientation = LinearLayout.VERTICAL
        box.setPadding(ui.px(22f), ui.px(20f), ui.px(22f), ui.px(10f))
        box.addView(TextView(act).apply {
            text = L("Tu ciudad", "Your city"); textSize = 20f; setTextColor(ui.text)
            typeface = Typeface.create(Typeface.DEFAULT, 700, false)
            setPadding(0, 0, 0, ui.px(14f))
        })
        val input = EditText(GlassWindow.themed(act, dark)).apply {
            isSingleLine = true; hint = L("Escribe tu ciudad", "Type your city")
            textSize = 17f; setTextColor(ui.text); setHintTextColor(ui.text2)
            background = GradientDrawable().apply {
                cornerRadius = 18f * ui.d
                setColor(if (dark) 0x1FFFFFFF else 0x8CFFFFFF.toInt())
                setStroke(ui.px(1.5f), (ui.accent and 0xFFFFFF) or 0xB3000000.toInt())
            }
            GlassWindow.tintInput(this, ui)
            setPadding(ui.px(16f), ui.px(12f), ui.px(16f), ui.px(12f))
            imeOptions = EditorInfo.IME_ACTION_SEARCH
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_CAP_WORDS
        }
        box.addView(input, ui.lp())
        val status = TextView(act).apply {
            textSize = 14f; setTextColor(ui.text2); setPadding(ui.px(4f), ui.px(12f), ui.px(4f), ui.px(4f))
            text = L("Al menos $MIN_CHARS letras", "At least $MIN_CHARS letters")
        }
        box.addView(status, ui.lp())
        val rows = LinearLayout(act)
        rows.orientation = LinearLayout.VERTICAL
        val limit = ui.px(228f)
        val scroll = object : ScrollView(act) {
            override fun onMeasure(w: Int, h: Int) = super.onMeasure(w, MeasureSpec.makeMeasureSpec(limit, MeasureSpec.AT_MOST))
        }
        scroll.isVerticalScrollBarEnabled = false
        scroll.isVerticalFadingEdgeEnabled = true; scroll.setFadingEdgeLength(ui.px(18f))
        scroll.addView(rows)
        scroll.visibility = View.GONE
        box.addView(scroll, ui.lp())
        box.addView(TextView(act).apply {
            text = L("Cancelar", "Cancel"); textSize = 16f; setTextColor(ui.text2); gravity = Gravity.END
            setPadding(ui.px(18f), ui.px(12f), ui.px(8f), ui.px(12f))
            setOnClickListener { dialog.cancel() }
        }, ui.lp())

        fun fill(list: List<Weather.City>) {
            rows.removeAllViews()
            for (i in list.indices) {
                if (i > 0) rows.addView(ui.dividerView())
                rows.addView(ui.row(list[i].name, list[i].region.ifEmpty { null }, null, { dialog.dismiss(); onPick(list[i]) }))
            }
            scroll.scrollTo(0, 0)
            scroll.visibility = if (list.isEmpty()) View.GONE else View.VISIBLE
            status.visibility = if (list.isEmpty()) View.VISIBLE else View.GONE
        }

        // Cada búsqueda lleva su número: una respuesta que llega tarde no pisa a la más reciente.
        var turn = 0
        var asked = ""
        fun search() {
            val q = input.text.toString().trim()
            if (q == asked) return
            asked = q
            val mine = ++turn
            if (q.length < MIN_CHARS) { status.text = L("Al menos $MIN_CHARS letras", "At least $MIN_CHARS letters"); fill(emptyList()); return }
            if (rows.childCount == 0) status.text = L("Buscando…", "Searching…")
            Thread {
                val found = try { Cities.find(act.applicationContext, q) } catch (_: Throwable) { emptyList() }
                act.runOnUiThread {
                    if (mine != turn || !dialog.isShowing) return@runOnUiThread
                    status.text = L("No encontré «$q». Prueba con una ciudad cercana más grande", "Couldn’t find “$q”. Try a larger city nearby")
                    fill(found)
                }
            }.start()
        }
        val later = Runnable { search() }
        input.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: Editable?) { input.removeCallbacks(later); input.postDelayed(later, WAIT_MS) }
        })
        input.setOnEditorActionListener { _, _, _ -> input.removeCallbacks(later); search(); true }

        dialog.setContentView(box)
        val w = dialog.window
        if (w != null) {
            w.setLayout((act.resources.displayMetrics.widthPixels * 0.86f).toInt(), WRAP_CONTENT)
            GlassWindow.apply(dialog, act, ui)
            w.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE)
        }
        dialog.show()
        input.requestFocus()
    }
}
