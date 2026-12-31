package com.hwalux.launcher

import android.content.ComponentName
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PointF
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.SystemClock
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.view.animation.PathInterpolator
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Panel de widgets a la izquierda de la primera página: el escritorio se desenfoca detrás, como con el cajón, y encima van los que la
 * persona elija, en una lista vertical. Son widgets de verdad, con su propio id, aparte de los del escritorio.
 */
class SidePanel(context: Context, private val host: Host) : FrameLayout(context) {

    interface Host {
        fun sideProgress(p: Float)
        /** Empieza o termina un movimiento que sigue sin el dedo en la pantalla. */
        fun sideMoving(on: Boolean)
        /** La vista del widget [id]; si ya no existe, un aviso en su lugar. */
        fun sideView(id: Int): View
        fun sideAdd()
        fun sideRemoved(id: Int)
        fun sideSized(id: Int, w: Int, h: Int)
        /** Escala a la que se dibuja, según lo ancho que quede. */
        fun sideScale(v: View, w: Int): Float
        /** Le da el aspecto y el fondo que tendría en el escritorio, estando en ([x], [y]) de la pantalla. */
        fun sideDress(v: SafeWidgetView, k: Float, corner: Float, square: Boolean, x: Float, y: Float)
        fun sideGlass(v: View): Boolean
        /** Alto de una celda del escritorio. */
        val sideCell: Float
        /** Con el ahorro de energía nada se mueve solo. */
        val sideSaver: Boolean
    }

    /** Un widget del panel, con lo que ocupa en [COLS] columnas. */
    class Entry(val id: Int, val provider: ComponentName, val sx: Int, val sy: Int)

    companion object {
        const val FILE = "hwalux_side"
        const val KEY = "list"
        const val ON = "side_panel"
        const val COLS = 4

        fun parse(text: String?): ArrayList<Entry> {
            val out = ArrayList<Entry>()
            for (line in (text ?: "").split('\n')) {
                val p = line.split('|'); if (p.size < 4) continue
                val id = p[0].toIntOrNull() ?: continue
                if (out.any { it.id == id }) continue
                out.add(Entry(id, ComponentName.unflattenFromString(p[1]) ?: continue, (p[2].toIntOrNull() ?: 2).coerceIn(1, COLS), (p[3].toIntOrNull() ?: 2).coerceIn(1, 6)))
            }
            return out
        }
        private fun text(list: List<Entry>) = list.joinToString("\n") { "${it.id}|${it.provider.flattenToString()}|${it.sx}|${it.sy}" }
        fun load(ctx: Context) = parse(ctx.getSharedPreferences(FILE, Context.MODE_PRIVATE).getString(KEY, null))
        /** Los mismos con los ids de ahora, al restaurar una copia; los que faltan se quitan. */
        fun remap(saved: String, ids: Map<Int, Int>) = text(parse(saved).mapNotNull { e -> ids[e.id]?.let { Entry(it, e.provider, e.sx, e.sy) } })
        fun enabled(ctx: Context) = ctx.getSharedPreferences(HomeSettings.FILE, Context.MODE_PRIVATE).getBoolean(ON, false)

        private const val HOLD_MS = 400L
        /** Ya editando, cogerlo es más rápido, pero aún se distingue de desplazar la lista. */
        private const val LIFT_MS = 170L
        private const val WARM_ALPHA = 0.004f
    }

    private val d = resources.displayMetrics.density
    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private val ease = PathInterpolator(0.2f, 0f, 0f, 1f)
    var animScale = 0.75f
    private fun ms(base: Long) = (base * animScale / 0.75f).toLong()

    var dark = false
        set(v) { if (field == v) return; field = v; restyle() }
    var insetTop = 0
        set(v) { if (field == v) return; field = v; applyInsets() }
    var insetBottom = 0
        set(v) { if (field == v) return; field = v; applyInsets() }

    private var entries = load(context)
    val ids: List<Int> get() = entries.map { it.id }
    fun has(id: Int) = entries.any { it.id == id }

    private val board = Board()
    private val list = LinearLayout(context)
    /** Cede el gesto vertical al widget debajo cuando su lista aún tiene recorrido, igual que HomeView. */
    private val scroll = object : ScrollView(context) {
        private var sx = 0f; private var sy = 0f
        private var childTakes = false
        override fun onInterceptTouchEvent(e: MotionEvent): Boolean {
            if (editing) return super.onInterceptTouchEvent(e)
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> { sx = e.x; sy = e.y; childTakes = false }
                MotionEvent.ACTION_MOVE -> {
                    if (childTakes) return false
                    val dx = e.x - sx; val dy = e.y - sy
                    val s = slotAt(sx + left, sy + top)
                    val v = s?.view as? SafeWidgetView
                    if (v != null && (v.live?.holding == true || (abs(dy) > slop * 0.5f && abs(dy) >= abs(dx) && widgetScrolls(s, v, sx + left, sy + top, if (dy < 0f) 1 else -1)))) {
                        childTakes = true; return false
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> childTakes = false
            }
            return super.onInterceptTouchEvent(e)
        }
    }
    private fun widgetScrolls(s: Slot, v: SafeWidgetView, px: Float, py: Float, dir: Int): Boolean {
        val k = max(s.k, 0.1f)
        return try { v.canScrollAt((boardX(px) - s.left) / k, (boardY(py) - s.top) / k, dir) } catch (_: Throwable) { false }
    }
    private val title = TextView(context)
    private val empty = TextView(context)
    private val buttons = LinearLayout(context)
    private val addButton = pill { host.sideAdd() }
    private val doneButton = pill { stopEditing() }
    /** Lo único que asoma con widgets puestos: tres puntos tenues junto al título, para que luzcan ellos. */
    private val more = Dots(context).apply {
        contentDescription = L("Editar widgets", "Edit widgets")
        setOnClickListener { performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK); edit() }
    }

    init {
        visibility = INVISIBLE
        isClickable = true
        clipChildren = false
        setAccessibilityPaneTitle(L("Panel de widgets", "Widget panel"))
        // La fecha, pequeña y tenue: qué es este panel ya lo dicen los propios widgets.
        title.textSize = 15f; title.gravity = Gravity.CENTER_VERTICAL
        title.typeface = Typeface.create(Typeface.DEFAULT, 500, false)
        title.setPadding(px(22f), 0, px(76f), 0)
        empty.text = L("Aquí van los widgets que tú elijas, aparte de los del escritorio.", "The widgets you choose go here, separate from the home screen ones.")
        empty.textSize = 16f; empty.setPadding(px(22f), px(4f), px(22f), px(10f)); empty.setLineSpacing(0f, 1.12f)
        buttons.gravity = Gravity.CENTER
        buttons.setPadding(0, px(18f), 0, px(26f))
        addButton.text = L("Añadir widget", "Add widget")
        buttons.addView(addButton)
        doneButton.text = L("Listo", "Done"); doneButton.setPadding(px(18f), px(8f), px(18f), px(8f))
        val head = FrameLayout(context); head.clipChildren = false
        head.addView(title, LayoutParams(LayoutParams.MATCH_PARENT, px(48f)))
        head.addView(more, LayoutParams(px(48f), px(48f), Gravity.END or Gravity.CENTER_VERTICAL).apply { rightMargin = px(10f) })
        head.addView(doneButton, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.END or Gravity.CENTER_VERTICAL).apply { rightMargin = px(20f) })
        list.orientation = LinearLayout.VERTICAL; list.clipChildren = false
        val full = { LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT) }
        list.addView(head, full()); list.addView(empty, full()); list.addView(board, full()); list.addView(buttons, full())
        scroll.isVerticalScrollBarEnabled = false; scroll.overScrollMode = OVER_SCROLL_NEVER
        scroll.clipToPadding = false; scroll.clipChildren = false; scroll.isFillViewport = true
        scroll.addView(list, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        scroll.setOnScrollChangeListener { _, _, _, _, _ -> dress() }
        addView(scroll, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        restyle(); refreshChrome()
    }

    private fun px(v: Float) = (v * d).roundToInt()

    private fun pill(tap: () -> Unit) = TextView(context).apply {
        textSize = 15f; gravity = Gravity.CENTER
        typeface = Typeface.create(Typeface.DEFAULT, 600, false)
        setPadding(px(20f), px(11f), px(20f), px(11f))
        accessibilityDelegate = object : AccessibilityDelegate() {
            override fun onInitializeAccessibilityNodeInfo(v: View, i: AccessibilityNodeInfo) { super.onInitializeAccessibilityNodeInfo(v, i); i.className = "android.widget.Button" }
        }
        setOnClickListener { performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK); tap() }
    }

    private fun applyInsets() { scroll.setPadding(0, insetTop + px(6f), 0, insetBottom + px(8f)) }

    private fun restyle() {
        val fg = if (dark) Color.WHITE else 0xFF16181D.toInt()
        title.setTextColor(if (dark) 0xA6FFFFFF.toInt() else 0x8C000000.toInt()); empty.setTextColor(if (dark) 0xCCFFFFFF.toInt() else 0xB3000000.toInt())
        more.color = if (dark) 0x8CFFFFFF.toInt() else 0x73000000
        for (b in arrayOf(addButton, doneButton)) {
            b.setTextColor(fg)
            b.background = GradientDrawable().apply { cornerRadius = 24f * d; setColor(if (dark) 0x33FFFFFF else 0x80FFFFFF.toInt()); setStroke(max(1, px(0.7f)), if (dark) 0x40FFFFFF else 0xA6FFFFFF.toInt()) }
        }
        for (s in board.slots()) s.invalidate()
        dress()
    }

    private fun refreshChrome() {
        empty.visibility = if (entries.isEmpty()) VISIBLE else GONE
        show(more, entries.isNotEmpty() && !editing); show(doneButton, editing)
        // Añadir, solo al editar o si aún no hay ninguno.
        show(addButton, entries.isEmpty() || editing)
    }

    private fun show(v: View, on: Boolean) {
        if (on == (v.visibility == VISIBLE)) return
        // Ocupan siempre su sitio: entrar y salir de la edición no recoloca nada.
        v.animate().cancel(); v.visibility = if (on) VISIBLE else INVISIBLE
        if (on && isOpen) { v.alpha = 0f; v.animate().alpha(1f).setDuration(ms(160L)).start() } else v.alpha = 1f
    }

    private class Dots(ctx: Context) : View(ctx) {
        var color = 0; set(v) { if (field == v) return; field = v; invalidate() }
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        override fun onDraw(c: Canvas) {
            val d = resources.displayMetrics.density
            paint.color = color
            for (k in -1..1) c.drawCircle(width / 2f + k * 6.5f * d, height / 2f, 1.9f * d, paint)
        }
        override fun onInitializeAccessibilityNodeInfo(i: AccessibilityNodeInfo) { super.onInitializeAccessibilityNodeInfo(i); i.className = "android.widget.Button" }
    }

    // ---------------- Contenido ----------------

    private var built = false

    /** Crea las vistas la primera vez que hacen falta: apagado, el panel no cuesta nada. */
    fun build() {
        if (built) return
        built = true
        for (e in entries) board.add(e)
        board.requestLayout()
    }

    /** Se apagó en los ajustes: suelta las vistas, pero recuerda los widgets. */
    fun release() {
        if (!built) return
        close(false)
        built = false; board.removeAllViews()
    }

    /** La lista guardada ha cambiado por fuera (una copia restaurada). */
    fun reload() {
        val was = built
        close(false); board.removeAllViews(); built = false
        entries = load(context); refreshChrome()
        if (was) build()
    }

    fun add(e: Entry) {
        build()
        entries.add(e); save()
        board.keepPlaces(); board.add(e); board.requestLayout(); refreshChrome()
        // El nuevo queda a la vista.
        scroll.postDelayed({ board.slot(e.id)?.let { s -> scroll.smoothScrollTo(0, max(0, board.top + s.bottom - scroll.height + scroll.paddingTop + scroll.paddingBottom + px(90f))) } }, 60L)
    }

    /** El contenido de este widget se vuelve a crear. */
    fun recreate(id: Int) { board.slot(id)?.fill() }

    private fun remove(s: Slot) {
        if (s.leaving) return
        s.leaving = true
        performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        s.animate().scaleX(0.7f).scaleY(0.7f).alpha(0f).setDuration(ms(170L)).setInterpolator(ease).withEndAction {
            board.keepPlaces()
            entries.remove(s.entry); board.removeView(s); save()
            host.sideRemoved(s.entry.id)
            if (entries.isEmpty()) stopEditing()
            refreshChrome(); board.requestLayout()
        }.start()
    }

    private fun save() = context.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit().putString(KEY, text(entries)).apply()

    /** Al volver al escritorio pueden haber cambiado el fondo, el tono o los colores. */
    fun refresh() { if (isOpen) dress() }

    /** Fondo y aspecto de cada widget. Con el sitio que tienen con el panel abierto: mientras entra no se rehacen en cada cuadro. */
    private fun dress() {
        if (!built || width == 0) return
        val top = (scroll.top + list.top + board.top - scroll.scrollY).toFloat()
        for (s in board.slots()) {
            val y = top + s.top
            if (y > height * 1.2f || y + s.height < -height * 0.2f) continue
            (s.view as? SafeWidgetView)?.let { host.sideDress(it, s.k, s.corner, s.square, s.left.toFloat(), y) }
        }
    }

    // ---------------- Abrir / cerrar ----------------

    private var progress = 0f
    private val anim = Spring { v -> setProgress(v) }
    val isOpen: Boolean get() = visibility == VISIBLE && progress > 0f

    private fun reveal() {
        // Se cerró con una app de aquí abierta: nada puede quedar escondido ni encogido.
        window(-1, 1f, false)
        title.text = Lang.longDate().format(java.util.Date()).replaceFirstChar { it.titlecase(java.util.Locale.getDefault()) }
        build(); visibility = VISIBLE
        scroll.scrollTo(0, 0); refreshChrome(); dress()
    }

    fun open() { if (visibility != VISIBLE || progress == 0f) reveal(); animateTo(1f) }

    fun close(animate: Boolean = true) {
        stopEditing()
        if (!animate) {
            anim.cancel(); host.sideMoving(false)
            if (visibility == VISIBLE) { setProgress(0f); visibility = INVISIBLE }
            return
        }
        animateTo(0f)
    }

    /** «Atrás»: primero deja de editar. */
    fun back() { if (editing) stopEditing() else close() }

    /** Con el dedo desde el escritorio: 0 = fuera, 1 = dentro. */
    fun dragTo(p: Float) {
        anim.cancel(); host.sideMoving(false)
        if (visibility != VISIBLE || progress == 0f) reveal()
        setProgress(p.coerceIn(0f, 1f))
    }

    /** [velocity]: pantallas por segundo hacia la derecha con las que venía el dedo. */
    fun settle(open: Boolean, velocity: Float = 0f) { if (!open) stopEditing(); animateTo(if (open) 1f else 0f, velocity) }

    private fun animateTo(target: Float, velocity: Float = 0f) {
        val open = target > 0f
        host.sideMoving(true)
        anim.start(progress, target, velocity.coerceIn(-7f, if (open) 4f else 7f), (if (open) 0.40f else 0.34f) * animScale / 0.75f, if (open) 0.88f else 1f, 0.0012f) {
            host.sideMoving(false)
            if (target == 0f) visibility = INVISIBLE
        }
    }

    // Nada se solapa: sin capa intermedia para la transparencia.
    override fun hasOverlappingRendering() = false

    private fun setProgress(p: Float) {
        progress = p
        alpha = min(1f, p * 1.8f)
        translationX = ((p - 1f) * width).roundToInt().toFloat()
        // Lo que se mueve solo, solo con el panel quieto y a la vista.
        val still = p >= 0.999f && !host.sideSaver
        for (s in board.slots()) (s.view as? SafeWidgetView)?.live?.quiet = !still
        host.sideProgress(p)
    }

    /** Pinta el panel casi transparente un instante: letras e imágenes quedan en la GPU y la primera apertura no se traba. */
    fun prewarm() {
        build()
        if (visibility == VISIBLE || width == 0) return
        dress(); visibility = VISIBLE; alpha = WARM_ALPHA; translationX = 0f
        postOnAnimation { postOnAnimation { if (progress == 0f && !anim.isRunning) visibility = INVISIBLE } }
    }

    // ---------------- Apps que salen de un widget ----------------

    private var tapId = -1
    private var tapAt = 0L
    /** El widget que se acaba de tocar, o -1. */
    fun tapped(within: Long) = if (isOpen && tapId >= 0 && SystemClock.uptimeMillis() - tapAt <= within) tapId else -1

    /** Sitio del widget [id] en la pantalla, y su vista; null si no está aquí o no se ve. */
    fun place(id: Int, out: RectF): View? {
        if (!isOpen) return null
        val s = board.slot(id) ?: return null
        val top = (scroll.top + list.top + board.top - scroll.scrollY + s.top).toFloat()
        if (s.width <= 1 || top + s.height < insetTop || top > height - insetBottom) return null
        out.set(s.left.toFloat(), top, s.right.toFloat(), top + s.height)
        return s.view
    }
    fun cornerOf(id: Int) = board.slot(id)?.corner ?: (22f * d)

    /** Lo que dibuja la ventana de la app por encima del panel. */
    var overlay: ((Canvas) -> Unit)? = null
    private var flying = -1

    /** La ventana del widget [id] está en marcha (-1: ninguna): su contenido va en ella, y el panel se aleja lo mismo que el escritorio. */
    fun window(id: Int, scale: Float, shown: Boolean) {
        if (flying != id) { board.slot(flying)?.alpha = 1f; flying = id; board.slot(id)?.alpha = 0f }
        val z = if (shown || scale < 1f) scale else 1f
        if (scroll.scaleX != z) { scroll.pivotX = width / 2f; scroll.pivotY = height / 2f; scroll.scaleX = z; scroll.scaleY = z }
        invalidate()
    }

    override fun dispatchDraw(canvas: Canvas) { super.dispatchDraw(canvas); overlay?.invoke(canvas) }

    // ---------------- Editar ----------------

    var editing = false
        private set

    fun edit() {
        if (editing || entries.isEmpty()) return
        editing = true; refreshChrome()
        for (s in board.slots()) s.showBadge(true)
    }

    private fun stopEditing() {
        drop()
        if (!editing) return
        editing = false; refreshChrome()
        for (s in board.slots()) s.showBadge(false)
    }

    private var pressed: Slot? = null
    private var lifted: Slot? = null
    private val grab = PointF()
    private val finger = PointF()
    /** El último con el que cambió de sitio: hasta que el dedo no salga de él no vuelven a cambiarse. */
    private var over: Slot? = null
    private val hold = Runnable { pressed?.let { lift(it) } }

    /** Del panel a la lista de widgets. */
    private fun boardX(x: Float) = x - scroll.left - list.left - board.left
    private fun boardY(y: Float) = y - scroll.top - list.top - board.top + scroll.scrollY

    private fun lift(s: Slot) {
        if (s.leaving) return
        pressed = null; edit(); lifted = s; over = null; tapId = -1
        performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        s.animate().cancel()
        grab.set(boardX(finger.x) - s.left - s.translationX, boardY(finger.y) - s.top - s.translationY)
        s.translationZ = 14f * d
        s.animate().scaleX(1.04f).scaleY(1.04f).setDuration(ms(160L)).setInterpolator(ease).start()
        postOnAnimation(edges)
    }

    private fun carry() {
        val s = lifted ?: return
        val x = boardX(finger.x); val y = boardY(finger.y)
        s.translationX = x - grab.x - s.left; s.translationY = y - grab.y - s.top
        val t = board.slots().firstOrNull { it !== s && !it.leaving && x >= it.left && x < it.right && y >= it.top && y < it.bottom }
        if (t === over) return
        over = t
        if (t == null) return
        val from = entries.indexOf(s.entry); val to = entries.indexOf(t.entry)
        if (from < 0 || to < 0) return
        board.keepPlaces(s)
        entries.removeAt(from); entries.add(to, s.entry)
        performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        board.requestLayout()
    }

    /** Cerca de los bordes la lista avanza sola. */
    private val edges = object : Runnable {
        override fun run() {
            if (lifted == null) return
            val up = insetTop + 80f * d; val down = height - insetBottom - 90f * d
            val v = if (finger.y < up) (finger.y - up) / (80f * d) else if (finger.y > down) (finger.y - down) / (90f * d) else 0f
            if (v != 0f) { scroll.scrollBy(0, (v.coerceIn(-1f, 1f) * 11f * d).roundToInt()); carry() }
            postOnAnimation(this)
        }
    }

    private fun drop() {
        removeCallbacks(hold); pressed = null
        val s = lifted ?: return
        lifted = null; over = null; save()
        s.animate().translationX(0f).translationY(0f).scaleX(1f).scaleY(1f).setDuration(ms(240L)).setInterpolator(ease).withEndAction { s.translationZ = 0f }.start()
    }

    // ---------------- Toques ----------------

    private var mine = false
    private var downX = 0f
    private var downY = 0f
    private var downRaw = 0f
    private var moved = false
    private var closing = false
    private var closeFrom = 0f
    private var tracker: VelocityTracker? = null

    /** Un gesto que empezó en el escritorio sigue siendo suyo aunque el panel ya haya entrado. */
    override fun dispatchTouchEvent(e: MotionEvent): Boolean {
        if (e.actionMasked == MotionEvent.ACTION_DOWN) mine = progress > 0f
        return mine && super.dispatchTouchEvent(e)
    }

    override fun requestDisallowInterceptTouchEvent(no: Boolean) { if (no && lifted == null) removeCallbacks(hold); super.requestDisallowInterceptTouchEvent(no) }

    private fun slotAt(x: Float, y: Float): Slot? {
        val bx = boardX(x); val by = boardY(y)
        return board.slots().firstOrNull { !it.leaving && bx >= it.left && bx < it.right && by >= it.top && by < it.bottom }
    }

    override fun onInterceptTouchEvent(e: MotionEvent): Boolean {
        finger.set(e.x, e.y)
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = e.x; downY = e.y; downRaw = e.rawX; moved = false; closing = false
                pressed = slotAt(e.x, e.y); tapId = pressed?.entry?.id ?: -1; tapAt = 0L
                removeCallbacks(hold)
                val s = pressed
                // En el botón de quitar no se coge: un toque algo largo también quita.
                if (s != null && !(editing && boardX(e.x) - s.left < 40f * d && boardY(e.y) - s.top < 40f * d)) postDelayed(hold, if (editing) LIFT_MS else HOLD_MS)
                // Aún entrando o saliendo: el dedo la para y la lleva.
                if (anim.isRunning && progress < 0.98f) { removeCallbacks(hold); pressed = null; beginClose(e.rawX, progress); return true }
            }
            MotionEvent.ACTION_MOVE -> {
                if (lifted != null) { carry(); return true }
                // Está jugando con lo de dentro del widget.
                val live = ((pressed?.view as? SafeWidgetView)?.live)?.holding == true && !editing
                val dx = e.x - downX; val dy = e.y - downY
                if (!moved && (abs(dx) > slop || abs(dy) > slop)) {
                    moved = true; removeCallbacks(hold); pressed = null
                    if (!live && dx < 0f && abs(dx) > abs(dy) * 1.2f) { beginClose(downRaw - slop, 1f); return true }
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                removeCallbacks(hold); pressed = null
                if (lifted != null) { drop(); return true }
                if (e.actionMasked == MotionEvent.ACTION_UP && !moved) {
                    if (editing) { tapId = -1; if (slotAt(e.x, e.y) == null && boardY(e.y) < board.height) stopEditing() } else tapAt = SystemClock.uptimeMillis()
                }
            }
        }
        return false
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        finger.set(e.x, e.y)
        if (lifted != null) {
            when (e.actionMasked) { MotionEvent.ACTION_MOVE -> carry(); MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> drop() }
            return true
        }
        if (closing) closeTouch(e)
        return true
    }

    private var closeAt = 1f
    private fun beginClose(raw: Float, at: Float) {
        closing = true; closeFrom = raw; closeAt = at
        anim.cancel(); host.sideMoving(false)
        tracker?.recycle(); tracker = VelocityTracker.obtain()
    }

    /** Todo en coordenadas de pantalla: el panel se mueve con el dedo. */
    private fun closeTouch(e: MotionEvent) {
        tracker?.let { val r = MotionEvent.obtain(e); r.setLocation(e.rawX, e.rawY); it.addMovement(r); r.recycle() }
        when (e.actionMasked) {
            MotionEvent.ACTION_MOVE -> setProgress((closeAt + (e.rawX - closeFrom) / max(width, 1)).coerceIn(0f, 1f))
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                closing = false
                val t = tracker; tracker = null
                t?.computeCurrentVelocity(1000); val vx = t?.xVelocity ?: 0f; t?.recycle()
                settle(if (abs(vx) > 400f * d) vx > 0f else progress > 0.6f, vx / max(width, 1))
            }
        }
    }

    // ---------------- La cuadrícula ----------------

    /** Un hueco con su widget, su cristal si lo necesita y, al editar, el botón de quitarlo. */
    private inner class Slot(val entry: Entry) : FrameLayout(context) {
        var view: View = View(context)
        var k = 1f
        var leaving = false
        val square = entry.sx == 2 && entry.sy == 2
        val corner: Float get() = if (square) width * 0.2f else 22f * d
        private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
        private val rim = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 0.8f * d }
        private val sign = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeWidth = 2.2f * d; strokeCap = Paint.Cap.ROUND }
        private var badge = 0f
        private val badgeAnim = Spring { v -> badge = v; invalidate() }

        init {
            clipChildren = false; clipToPadding = false; setWillNotDraw(false); fill()
            accessibilityDelegate = object : AccessibilityDelegate() {
                override fun onInitializeAccessibilityNodeInfo(v: View, i: AccessibilityNodeInfo) {
                    super.onInitializeAccessibilityNodeInfo(v, i)
                    i.addAction(AccessibilityNodeInfo.AccessibilityAction(OUT, L("Quitar del panel", "Remove from the panel")))
                }
                override fun performAccessibilityAction(v: View, action: Int, args: Bundle?): Boolean {
                    if (action == OUT) { remove(this@Slot); return true }
                    return super.performAccessibilityAction(v, action, args)
                }
            }
        }

        fun fill() {
            removeAllViews()
            view = host.sideView(entry.id)
            // Con la ventana aún sin crear, un widget que falle al engancharse cerraría el launcher: ver HomeView.attachWidget.
            try { addView(view, LayoutParams(1, 1)) } catch (t: Throwable) {
                val retry = WidgetGuard.recover(t)
                try { removeAllViews() } catch (_: Throwable) { }
                view = if (retry) View(context) else WidgetGuard.errorView(context)
                addView(view, LayoutParams(1, 1))
            }
            requestLayout(); post { dress() }
        }

        fun showBadge(on: Boolean) = badgeAnim.start(badge, if (on) 1f else 0f, 0f, 0.3f * animScale / 0.75f, if (on) 0.72f else 1f, 0.004f)

        override fun onMeasure(ws: Int, hs: Int) {
            val w = MeasureSpec.getSize(ws); val h = MeasureSpec.getSize(hs)
            k = host.sideScale(view, w)
            val vw = (w / k).roundToInt(); val vh = (h / k).roundToInt()
            view.measure(MeasureSpec.makeMeasureSpec(vw, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(vh, MeasureSpec.EXACTLY))
            setMeasuredDimension(w, h)
            if (view is SafeWidgetView) host.sideSized(entry.id, vw, vh)
        }

        override fun onLayout(c: Boolean, l: Int, t: Int, r: Int, b: Int) {
            view.pivotX = 0f; view.pivotY = 0f; view.scaleX = k; view.scaleY = k
            view.layout(0, 0, view.measuredWidth, view.measuredHeight)
        }

        // Editando, los toques son del panel.
        override fun onInterceptTouchEvent(e: MotionEvent) = editing
        override fun onTouchEvent(e: MotionEvent): Boolean {
            if (!editing) return false
            if (e.actionMasked == MotionEvent.ACTION_UP && e.x < 40f * d && e.y < 40f * d) remove(this)
            return true
        }

        override fun dispatchDraw(c: Canvas) {
            if (host.sideGlass(view)) {
                // Por dentro del borde: bajo una tarjeta sólida no asoma.
                val o = 0.6f * d; val r = corner - o
                fill.color = if (dark) 0x2BFFFFFF else 0x66FFFFFF; rim.color = if (dark) 0x33FFFFFF else 0x80FFFFFF.toInt()
                c.drawRoundRect(o, o, width - o, height - o, r, r, fill)
                if ((view as? SafeWidgetView)?.live == null) c.drawRoundRect(o, o, width - o, height - o, r, r, rim)
            }
            super.dispatchDraw(c)
            if (badge > 0.01f) {
                val x = 13f * d; val y = 13f * d; val r = 12f * d * badge
                fill.color = 0xF2F4F5F8.toInt(); c.drawCircle(x, y, r, fill)
                sign.color = 0xFF3C4048.toInt(); c.drawLine(x - r * 0.45f, y, x + r * 0.45f, y, sign)
            }
        }
    }

    private val OUT = 0x01000071

    /** De arriba abajo y en orden: cada uno en el sitio más alto donde quepa. */
    private inner class Board : ViewGroup(context) {
        private val side = px(18f)
        private val gap = px(14f)
        private val boxes = HashMap<Int, Rect>()
        /** Dónde se veía cada uno antes de recolocar: desde ahí van a su sitio nuevo. */
        private var before: HashMap<Slot, PointF>? = null

        init { clipChildren = false }

        fun slots(): List<Slot> = (0 until childCount).map { getChildAt(it) as Slot }
        fun slot(id: Int) = if (id < 0) null else slots().firstOrNull { it.entry.id == id }
        fun add(e: Entry) { addView(Slot(e)); if (editing) slot(e.id)?.showBadge(true) }

        fun keepPlaces(except: Slot? = null) {
            if (width == 0) return
            before = HashMap<Slot, PointF>().also { m -> for (s in slots()) if (s !== except && !s.leaving) m[s] = PointF(s.left + s.translationX, s.top + s.translationY) }
        }

        private fun place(w: Int): Int {
            boxes.clear()
            val col = (w - 2 * side - (COLS - 1) * gap) / COLS
            val low = IntArray(COLS)
            for (e in entries) {
                val bw = e.sx * (col + gap) - gap
                // Los nuestros y los cuadrados guardan su proporción; los demás, el alto que tendrían en el escritorio.
                val even = e.provider.packageName == context.packageName || e.sx == 2 && e.sy == 2
                val bh = if (even) e.sy * (col + gap) - gap else max((e.sy * host.sideCell).roundToInt() - gap, col)
                var at = 0; var y = Int.MAX_VALUE
                for (c in 0..COLS - e.sx step (if (e.sx == 2) 2 else 1)) { val t = (c until c + e.sx).maxOf { low[it] }; if (t < y) { y = t; at = c } }
                val x = side + at * (col + gap)
                boxes[e.id] = Rect(x, y, x + bw, y + bh)
                for (c in at until at + e.sx) low[c] = y + bh + gap
            }
            return max(low.max() - gap, 0)
        }

        override fun onMeasure(ws: Int, hs: Int) {
            val w = MeasureSpec.getSize(ws); val h = place(w)
            for (s in slots()) boxes[s.entry.id]?.let { b -> s.measure(MeasureSpec.makeMeasureSpec(b.width(), MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(b.height(), MeasureSpec.EXACTLY)) }
            setMeasuredDimension(w, h)
        }

        override fun onLayout(c: Boolean, l: Int, t: Int, r: Int, b: Int) {
            val was = before; before = null
            for (s in slots()) {
                val box = boxes[s.entry.id] ?: continue
                s.layout(box.left, box.top, box.right, box.bottom)
                if (s === lifted) { s.translationX = boardX(finger.x) - grab.x - s.left; s.translationY = boardY(finger.y) - grab.y - s.top; continue }
                val p = was?.get(s) ?: continue
                if (abs(p.x - s.left) + abs(p.y - s.top) < 1f) continue
                s.translationX = p.x - s.left; s.translationY = p.y - s.top
                s.animate().translationX(0f).translationY(0f).setDuration(ms(280L)).setInterpolator(ease).start()
            }
            post { dress() }
        }
    }
}
