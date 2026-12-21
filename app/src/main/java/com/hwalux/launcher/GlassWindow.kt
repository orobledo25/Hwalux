package com.hwalux.launcher

import android.animation.ValueAnimator
import android.app.Activity
import android.app.Dialog
import android.content.Context
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.LinearGradient
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.RenderEffect
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.view.ContextThemeWrapper
import android.view.View
import android.view.animation.PathInterpolator
import android.widget.EditText
import java.util.WeakHashMap

/**
 * Aspecto común de los diálogos y hojas. EMUI tiene apagado el desenfoque entre ventanas, así que
 * el fondo lo desenfoca la propia pantalla mientras el diálogo está abierto.
 */
object GlassWindow {
    private class Blur { var radius = 0f; var anim: ValueAnimator? = null; var owner: Dialog? = null }
    private val blurs = WeakHashMap<View, Blur>()
    private val ease = PathInterpolator(0.2f, 0f, 0.1f, 1f)

    fun dialog(act: Activity, dark: Boolean) =
        Dialog(themed(act, dark), if (dark) android.R.style.Theme_Material_Dialog else android.R.style.Theme_Material_Light_Dialog)

    /** Llamar antes de mostrar [dialog]. [bottom]: hoja pegada abajo, con solo las esquinas de arriba redondas. */
    fun apply(dialog: Dialog, act: Activity, ui: GlassUi, blurDp: Float = 22f, cornerDp: Float = 28f, dim: Float = 0.12f, bottom: Boolean = false) {
        val w = dialog.window ?: return
        w.setBackgroundDrawable(Sheet(ui, cornerDp * ui.d, bottom))
        w.setDimAmount(dim)
        val target = act.findViewById<View>(android.R.id.content) ?: return
        val b = blurs.getOrPut(target) { Blur() }
        b.owner = dialog
        fade(target, b, blurDp * ui.d, 240)
        // Si ya se abrió otro diálogo encima, el desenfoque es suyo.
        dialog.setOnDismissListener { if (b.owner === dialog) { b.owner = null; fade(target, b, 0f, 180) } }
    }

    private fun fade(target: View, b: Blur, to: Float, ms: Long) {
        b.anim?.cancel()
        val from = b.radius
        b.anim = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = ms; interpolator = ease
            addUpdateListener { v ->
                b.radius = from + (to - from) * v.animatedFraction
                target.setRenderEffect(if (b.radius < 0.5f) null else RenderEffect.createBlurEffect(b.radius, b.radius, Shader.TileMode.CLAMP))
            }
            start()
        }
    }

    /** Contexto del tema elegido en Hwalux, aunque el del teléfono sea otro: de él salen el menú de copiar y pegar. */
    fun themed(ctx: Context, dark: Boolean): Context {
        val c = ContextThemeWrapper(ctx, if (dark) android.R.style.Theme_DeviceDefault else android.R.style.Theme_DeviceDefault_Light)
        c.applyOverrideConfiguration(Configuration().apply {
            fontScale = 0f // sin definir: se respeta el tamaño de letra del teléfono
            uiMode = if (dark) Configuration.UI_MODE_NIGHT_YES else Configuration.UI_MODE_NIGHT_NO
        })
        return c
    }

    /** Cursor, resaltado y tiradores del color de la marca, no los verdes de Android. */
    fun tintInput(e: EditText, ui: GlassUi) {
        e.highlightColor = (ui.accent and 0xFFFFFF) or (if (ui.dark) 0x66000000 else 0x3D000000)
        e.textCursorDrawable = GradientDrawable().apply { setColor(ui.accent); setSize(ui.px(2f), 0); cornerRadius = ui.d }
        e.textSelectHandle?.mutate()?.let { it.setTint(ui.accent); e.setTextSelectHandle(it) }
        e.textSelectHandleLeft?.mutate()?.let { it.setTint(ui.accent); e.setTextSelectHandleLeft(it) }
        e.textSelectHandleRight?.mutate()?.let { it.setTint(ui.accent); e.setTextSelectHandleRight(it) }
    }

    /** Lámina de cristal: deja pasar el fondo y tiene el borde encendido arriba. */
    private class Sheet(private val ui: GlassUi, private val r: Float, private val bottom: Boolean) : Drawable() {
        private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
        private val rim = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 1.2f * ui.d }
        private val path = Path()
        private val box = RectF()

        override fun onBoundsChange(b: Rect) {
            val top = b.top.toFloat(); val low = b.bottom.toFloat()
            fill.shader = if (ui.dark) LinearGradient(0f, top, 0f, low, 0xB82A2E3C.toInt(), 0xC8161821.toInt(), Shader.TileMode.CLAMP)
            else LinearGradient(0f, top, 0f, low, 0xD6FFFFFF.toInt(), 0xC2F1F4FA.toInt(), Shader.TileMode.CLAMP)
            rim.shader = if (ui.dark) LinearGradient(0f, top, 0f, low, 0x80FFFFFF.toInt(), 0x1FFFFFFF, Shader.TileMode.CLAMP)
            else LinearGradient(0f, top, 0f, low, 0xFFFFFFFF.toInt(), 0x66FFFFFF, Shader.TileMode.CLAMP)
            val h = rim.strokeWidth / 2f
            box.set(b.left + h, b.top + h, b.right - h, if (bottom) b.bottom + r else b.bottom - h)
            path.reset(); path.addRoundRect(box, r, r, Path.Direction.CW)
        }

        override fun draw(c: Canvas) { c.drawPath(path, fill); c.drawPath(path, rim) }
        override fun getOutline(o: Outline) { o.setRoundRect(bounds, r); o.alpha = 0f }
        override fun setAlpha(alpha: Int) {}
        override fun setColorFilter(f: ColorFilter?) {}
        @Deprecated("Lo exige Drawable") override fun getOpacity() = PixelFormat.TRANSLUCENT
    }
}
