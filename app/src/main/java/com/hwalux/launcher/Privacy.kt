package com.hwalux.launcher

import android.app.Activity
import android.content.ComponentName
import android.content.Context
import android.graphics.Typeface
import android.view.Gravity
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.Window
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/** Política de privacidad, guardada en la app (assets/privacidad.txt y, en inglés, assets/privacy.txt; la página web sale del mismo texto). */
object Privacy {
    val DATE get() = L("21 de diciembre de 2026", "December 21, 2026")

    private const val LOCK = "[bloqueo] "

    fun show(act: Activity, dark: Boolean) {
        val ui = GlassUi(act, dark)
        val dialog = GlassWindow.dialog(act, dark)
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        val box = LinearLayout(act)
        box.orientation = LinearLayout.VERTICAL
        box.setPadding(ui.px(22f), ui.px(20f), ui.px(22f), ui.px(10f))
        fun line(t: String, size: Float, color: Int, bold: Boolean, top: Float) = TextView(act).apply {
            text = t; textSize = size; setTextColor(color); setLineSpacing(0f, 1.15f)
            if (bold) typeface = Typeface.create(Typeface.DEFAULT, 600, false)
            setPadding(0, ui.px(top), 0, 0)
        }
        box.addView(line(L("Privacidad", "Privacy"), 20f, ui.text, true, 0f))
        val inner = LinearLayout(act)
        inner.orientation = LinearLayout.VERTICAL
        val lock = Edition.hasGesture(act)
        for (raw in act.assets.open(if (Lang.es) "privacidad.txt" else "privacy.txt").bufferedReader().use { it.readLines() }) {
            // Lo del reloj del bloqueo solo va en la edición que lo trae.
            if (raw.startsWith(LOCK) && !lock) continue
            val l = raw.removePrefix(LOCK)
            if (l.startsWith("# ")) inner.addView(line(l.substring(2), 16f, ui.text, true, 16f))
            else if (l.isNotBlank()) inner.addView(line(l, 14.5f, ui.text2, false, 5f))
        }
        inner.addView(line(L("Última actualización: $DATE", "Last updated: $DATE"), 12.5f, ui.text2, false, 16f))
        val most = (act.resources.displayMetrics.heightPixels * 0.6f).toInt()
        val scroll = object : ScrollView(act) {
            override fun onMeasure(w: Int, h: Int) = super.onMeasure(w, MeasureSpec.makeMeasureSpec(most, MeasureSpec.AT_MOST))
        }
        scroll.isVerticalScrollBarEnabled = false
        scroll.isVerticalFadingEdgeEnabled = true; scroll.setFadingEdgeLength(ui.px(22f))
        scroll.addView(inner)
        box.addView(scroll, ui.lp())
        box.addView(TextView(act).apply {
            text = L("Cerrar", "Close"); textSize = 16f; setTextColor(ui.accent); gravity = Gravity.END
            typeface = Typeface.create(Typeface.DEFAULT, 600, false)
            setPadding(ui.px(18f), ui.px(14f), ui.px(8f), ui.px(12f))
            setOnClickListener { dialog.dismiss() }
        }, ui.lp())
        dialog.setContentView(box)
        dialog.window?.let { w ->
            w.setLayout((act.resources.displayMetrics.widthPixels * 0.88f).toInt(), WRAP_CONTENT)
            GlassWindow.apply(dialog, act, ui, cornerDp = 28f)
        }
        dialog.show()
    }
}

/** Qué trae esta edición: la de las tiendas sale sin el servicio de accesibilidad, el reloj del bloqueo que depende de él ni el laboratorio (tools/build-apk-win.sh). */
object Edition {
    /** El gesto de la barra y las ventanas flotantes dependen de cómo trabaja EMUI. */
    val huawei = android.os.Build.MANUFACTURER.equals("HUAWEI", true)
    fun hasGesture(ctx: Context) = try { ctx.packageManager.getServiceInfo(ComponentName(ctx, RecentsGesture::class.java), 0); true } catch (_: Throwable) { false }
    /** Una de las dos que se reparten (la completa o la de tienda), no una copia de pruebas. */
    fun real(ctx: Context) = ctx.packageName == "com.hwalux.launcher" || ctx.packageName == "com.hwalux.home"
    fun hasLab(ctx: Context) = try { ctx.packageManager.getActivityInfo(ComponentName(ctx, MainActivity::class.java), 0); true } catch (_: Throwable) { false }
}
