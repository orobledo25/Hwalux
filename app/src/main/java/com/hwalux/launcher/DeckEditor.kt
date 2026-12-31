package com.hwalux.launcher

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.os.Bundle
import android.text.TextPaint
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.view.animation.PathInterpolator
import android.widget.LinearLayout
import android.widget.TextView
import com.hwalux.launcher.Switches.Id
import kotlin.math.hypot

/** Los accesos redondos del panel de controles. Wi‑Fi, Bluetooth, Datos y No molestar no están: sostienen el diseño y son fijos. */
internal object DeckTiles {
    const val KEY = "deck_tiles"
    /** Tres filas de cuatro: lo que cabe de pie sin tapar los botones de abajo. */
    const val MAX = 12
    val FULL: String get() = L("Caben $MAX. Quita uno primero", "$MAX fit. Remove one first")
    fun offered(remote: Boolean): List<Id> = listOf(Id.TORCH, Id.SOUND, Id.ROTATE, Id.PLACE, Id.PLANE, Id.NFC, Id.DARK, Id.HOTSPOT, Id.RECORD, Id.LOCK) +
        (if (remote) listOf(Id.REMOTE) else emptyList()) + listOf(Id.HWALUX, Id.SETTINGS, Id.CAPTURE)
    /** Los de serie. En los teléfonos con infrarrojos, el mando en vez de Hwalux. */
    fun born(remote: Boolean): List<Id> = offered(remote).filter { it != Id.CAPTURE && (it != Id.HWALUX || !remote) }
    private fun prefs(c: Context) = c.getSharedPreferences(HomeSettings.FILE, Context.MODE_PRIVATE)
    fun chosen(c: Context, remote: Boolean): List<Id> =
        DeckOrder.read(prefs(c).getString(KEY, null), offered(remote).map { it.name }, born(remote).map { it.name }, MAX).map { Id.valueOf(it) }
    /** Igual que los de serie no se guarda: así recibe los cambios que traiga otra versión. */
    fun save(c: Context, list: List<Id>, remote: Boolean) {
        prefs(c).edit().apply { if (list == born(remote)) remove(KEY) else putString(KEY, list.joinToString(",") { it.name }) }.apply()
    }
    /** El nombre y el dibujo sin su estado: aquí no están encendidos ni apagados. */
    fun name(k: Id) = when (k) {
        Id.TORCH -> L("Linterna", "Torch"); Id.SOUND -> L("Sonido", "Sound"); Id.ROTATE -> L("Giro", "Rotate"); Id.PLACE -> L("Ubicación", "Location")
        Id.PLANE -> L("Avión", "Airplane"); Id.NFC -> "NFC"; Id.DARK -> L("Oscuro", "Dark"); Id.HOTSPOT -> L("Zona Wi‑Fi", "Hotspot"); Id.RECORD -> L("Grabar", "Record")
        Id.LOCK -> L("Bloquear", "Lock"); Id.REMOTE -> L("Control", "Remote"); Id.HWALUX -> "Hwalux"; Id.SETTINGS -> L("Ajustes", "Settings"); Id.CAPTURE -> L("Captura", "Capture")
        Id.WIFI -> "Wi‑Fi"; Id.BLUE -> "Bluetooth"; Id.DATA -> L("Datos", "Data"); Id.DND -> L("No molestar", "Focus")
    }
    fun kind(k: Id) = when (k) {
        Id.TORCH -> SysIcons.Kind.TORCH; Id.SOUND -> SysIcons.Kind.RING; Id.ROTATE -> SysIcons.Kind.ROTATE; Id.PLACE -> SysIcons.Kind.PLACE; Id.PLANE -> SysIcons.Kind.PLANE
        Id.NFC -> SysIcons.Kind.NFC; Id.DARK -> SysIcons.Kind.DARK; Id.HOTSPOT -> SysIcons.Kind.HOTSPOT; Id.RECORD -> SysIcons.Kind.RECORD; Id.LOCK -> SysIcons.Kind.POWER
        Id.REMOTE -> SysIcons.Kind.REMOTE; Id.HWALUX -> SysIcons.Kind.SPARK; Id.SETTINGS -> SysIcons.Kind.GEAR; Id.CAPTURE -> SysIcons.Kind.CAPTURE
        Id.WIFI -> SysIcons.Kind.WIFI; Id.BLUE -> SysIcons.Kind.BLUE; Id.DATA -> SysIcons.Kind.DATA; Id.DND -> SysIcons.Kind.MOON
    }
}

/** La hoja para elegirlos y ordenarlos. Cada cambio se guarda al momento. */
internal object DeckEditor {
    fun show(act: Activity, dark: Boolean) {
        val ui = GlassUi(act, dark)
        val remote = try { act.packageManager.getLaunchIntentForPackage("com.huawei.android.remotecontroller") != null } catch (_: Throwable) { false }
        PalettePicker.sheet(act, ui, dark, L("Botones del panel", "Panel buttons"),
            L("Arrastra para ordenar. Toca para quitar o añadir. Con el teléfono de lado, los cuatro primeros salen arriba", "Drag to reorder. Tap to remove or add. With the phone sideways, the first four go on top")) { box ->
            val board = DeckBoard(act, ui, dark, remote, DeckTiles.chosen(act, remote), { Notice.show(act, DeckTiles.FULL) }) { DeckTiles.save(act, it, remote) }
            box.addView(board, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { rightMargin = ui.px(10f) })
            box.addView(TextView(act).apply {
                text = L("Volver a los de serie", "Back to default"); textSize = 15f; setTextColor(ui.accentText); gravity = android.view.Gravity.CENTER; minHeight = ui.px(48f)
                typeface = Typeface.create(Typeface.DEFAULT, 500, false); isClickable = true; setOnClickListener { board.reset() }
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { rightMargin = ui.px(10f) })
        }
    }
}

/** Arriba los que salen en el panel, en su orden; debajo, los demás. Quieto no dibuja nada. */
@SuppressLint("ViewConstructor")
internal class DeckBoard(ctx: Context, private val ui: GlassUi, private val dark: Boolean, private val remote: Boolean, start: List<Id>, private val full: () -> Unit, private val cols: Int = 4, private val row: Float = 84f, private val changed: (List<Id>) -> Unit) : ViewGroup(ctx) {
    private val d = resources.displayMetrics.density
    private val offered = DeckTiles.offered(remote)
    var chosen = start; private set
    private val others get() = offered.filter { it !in chosen }
    private val icons = SysIcons()
    private val cells = offered.associateWith { Cell(it) }
    private val head = TextView(ctx).apply { text = L("Más botones", "More buttons"); textSize = 13f; setTextColor(ui.text2); typeface = Typeface.create(Typeface.DEFAULT, 500, false); gravity = android.view.Gravity.CENTER_VERTICAL }
    private val ease = PathInterpolator(0.22f, 0.9f, 0.24f, 1f)
    private val slop = ViewConfiguration.get(ctx).scaledTouchSlop

    init { clipChildren = false; clipToPadding = false; addView(head); for (c in cells.values) addView(c) }

    private fun rows(n: Int) = (n + cols - 1) / cols
    /** Dónde acaba lo elegido. Sin ninguno se guarda una fila, para tener dónde soltar. */
    private fun split() = rows(chosen.size).coerceAtLeast(1) * row * d
    override fun onMeasure(w: Int, h: Int) {
        val wide = MeasureSpec.getSize(w); val cell = wide / cols
        for (c in cells.values) c.measure(MeasureSpec.makeMeasureSpec(cell, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec((row * d).toInt(), MeasureSpec.EXACTLY))
        head.measure(MeasureSpec.makeMeasureSpec(wide, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec((HEAD * d).toInt(), MeasureSpec.EXACTLY))
        // Lo más que puede ocupar, siempre: si la hoja creciera al quitar uno, todo saltaría bajo el dedo.
        val most = (0..minOf(DeckTiles.MAX, offered.size)).maxOf { rows(it).coerceAtLeast(1) + rows(offered.size - it) }
        setMeasuredDimension(wide, ((most * row + HEAD) * d).toInt())
    }
    override fun onLayout(moved: Boolean, l: Int, t: Int, r: Int, b: Int) {
        for (c in cells.values) c.layout(0, 0, c.measuredWidth, c.measuredHeight)
        head.layout(0, 0, head.measuredWidth, head.measuredHeight); settle(false)
    }
    private fun slide(v: View, x: Float, y: Float, soft: Boolean) {
        v.animate().cancel()
        if (soft) v.animate().translationX(x).translationY(y).setDuration(300L).setInterpolator(ease).start() else { v.translationX = x; v.translationY = y }
    }
    /** Cada uno a su sitio, menos el que va en el dedo. */
    private fun settle(soft: Boolean) {
        val cell = width / cols.toFloat(); val low = split() + HEAD * d
        fun spread(list: List<Id>, top: Float) { for ((i, k) in list.withIndex()) if (!(dragging && held?.id == k)) slide(cells.getValue(k), i % cols * cell, top + i / cols * row * d, soft) }
        spread(chosen, 0f); spread(others, low); slide(head, 0f, split(), soft)
        for (c in cells.values) c.dress(c.id in chosen)
    }
    private fun put(list: List<Id>) { if (list == chosen) return; chosen = list; settle(true) }
    private fun toggle(k: Id) {
        val to = if (k in chosen) chosen - k else DeckOrder.put(chosen, k, chosen.size, DeckTiles.MAX)
        if (to == chosen) { full(); return }
        performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK); put(to); changed(chosen)
    }
    fun reset() { val to = DeckTiles.born(remote); if (to != chosen) { put(to); changed(chosen) } }

    // ---------------- El dedo ----------------

    private var held: Cell? = null
    private var dragging = false
    private var before = chosen
    private var downX = 0f; private var downY = 0f; private var gripX = 0f; private var gripY = 0f
    private var told = false

    /** El tablero lleva todos los toques; las piezas solo reciben el del lector de pantalla. */
    override fun onInterceptTouchEvent(e: MotionEvent) = true
    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                val c = cells.values.firstOrNull { e.x >= it.translationX && e.x < it.translationX + it.width && e.y >= it.translationY && e.y < it.translationY + it.height } ?: return false
                parent.requestDisallowInterceptTouchEvent(true)
                held = c; dragging = false; told = false; before = chosen; downX = e.x; downY = e.y; gripX = e.x - c.translationX; gripY = e.y - c.translationY
                c.grow(0.94f)
            }
            MotionEvent.ACTION_MOVE -> {
                val c = held ?: return true
                if (!dragging && hypot(e.x - downX, e.y - downY) > slop) { dragging = true; c.animate().cancel(); c.bringToFront(); c.grow(1.12f); performHapticFeedback(HapticFeedbackConstants.GESTURE_START) }
                if (dragging) { c.translationX = e.x - gripX; c.translationY = e.y - gripY; over(c) }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                val c = held ?: return true; val was = dragging; held = null; dragging = false; c.grow(1f)
                if (was) {
                    if (e.actionMasked == MotionEvent.ACTION_CANCEL) chosen = before
                    settle(true); if (chosen != before) changed(chosen)
                } else if (e.actionMasked == MotionEvent.ACTION_UP) toggle(c.id)
            }
        }
        return true
    }
    /** Los demás se apartan según por dónde pasa. */
    private fun over(c: Cell) {
        val x = c.translationX + c.width / 2f; val y = c.translationY + ROUND / 2f * d
        if (y > split() + HEAD * d / 2f) { put(chosen - c.id); return }
        val at = (y / (row * d)).toInt().coerceAtLeast(0) * cols + (x / (width / cols.toFloat())).toInt().coerceIn(0, cols - 1)
        val to = DeckOrder.put(chosen, c.id, at, DeckTiles.MAX)
        if (c.id !in to) { if (!told) { told = true; full() }; return }
        if (to != chosen) { performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK); put(to) }
    }

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val mark = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 1.8f * d; strokeCap = Paint.Cap.ROUND }
    private val label = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 11.5f * d; textAlign = Paint.Align.CENTER; typeface = Typeface.create(Typeface.DEFAULT, 500, false) }

    private inner class Cell(val id: Id) : View(this@DeckBoard.context) {
        private var on: Boolean? = null
        init {
            setOnClickListener { toggle(id) }
            // Con el lector de pantalla no se puede arrastrar: se mueve con sus acciones.
            accessibilityDelegate = object : AccessibilityDelegate() {
                override fun onInitializeAccessibilityNodeInfo(v: View, n: AccessibilityNodeInfo) {
                    super.onInitializeAccessibilityNodeInfo(v, n); val i = chosen.indexOf(id)
                    if (i > 0) n.addAction(AccessibilityNodeInfo.AccessibilityAction(R_BACK, L("Mover antes", "Move earlier")))
                    if (i in 0 until chosen.size - 1) n.addAction(AccessibilityNodeInfo.AccessibilityAction(R_NEXT, L("Mover después", "Move later")))
                }
                override fun performAccessibilityAction(v: View, action: Int, args: Bundle?): Boolean {
                    if (action != R_BACK && action != R_NEXT) return super.performAccessibilityAction(v, action, args)
                    put(DeckOrder.put(chosen, id, chosen.indexOf(id) + (if (action == R_BACK) -1 else 1), DeckTiles.MAX)); changed(chosen); return true
                }
            }
        }
        fun dress(now: Boolean) {
            if (now == on) return
            on = now; contentDescription = DeckTiles.name(id) + ", " + (if (now) L("en el panel. Quitar", "in the panel. Remove") else L("fuera del panel. Añadir", "not in the panel. Add")); invalidate()
        }
        fun grow(k: Float) { pivotX = width / 2f; pivotY = ROUND / 2f * d; animate().scaleX(k).scaleY(k).setDuration(180L).setInterpolator(ease).start() }
        override fun onDraw(c: Canvas) {
            val inn = on == true; val x = width / 2f; val r = ROUND / 2f * d; val y = r; val seen = if (inn) 1f else 0.62f
            fill.color = ui.text; fill.alpha = if (inn) (if (dark) 44 else 26) else (if (dark) 20 else 13); c.drawCircle(x, y, r, fill)
            icons.draw(c, DeckTiles.kind(id), x, y, 25f * d, ui.text, 0.94f * seen)
            val text = DeckTiles.name(id); label.color = ui.text; label.alpha = (225 * seen).toInt(); label.textScaleX = 1f
            label.textScaleX = ((width - 4f * d) / label.measureText(text)).coerceAtMost(1f); c.drawText(text, x, y + r + 16f * d, label)
            // La marca dice qué pasa al tocar.
            val bx = x + r * 0.76f; val by = y - r * 0.76f; val q = 9f * d; val arm = 3.6f * d
            fill.color = if (inn) (if (dark) 0xFF59607A.toInt() else 0xFF8A91A8.toInt()) else ui.accent; c.drawCircle(bx, by, q, fill)
            mark.color = 0xFFFFFFFF.toInt(); c.drawLine(bx - arm, by, bx + arm, by, mark); if (!inn) c.drawLine(bx, by - arm, bx, by + arm, mark)
        }
    }

    private companion object {
        const val ROUND = 54f; const val HEAD = 40f
        /** Fuera de los números que Android usa para sus propias acciones. */
        const val R_BACK = 0x7F0F0001; const val R_NEXT = 0x7F0F0002
    }
}
