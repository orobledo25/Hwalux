package com.hwalux.launcher

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.os.SystemClock
import android.text.Editable
import android.text.TextPaint
import android.text.TextUtils
import android.text.TextWatcher
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.text.Normalizer
import java.util.Locale
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Cajón de aplicaciones de cristal: el escritorio se desenfoca detrás, las apps van en
 * orden alfabético con encabezados e índice de letras a la derecha; buscador y categorías arriba o abajo.
 */
class AppDrawer(context: Context, private val host: Host) : FrameLayout(context) {

    interface Host {
        fun drawerLaunch(app: AppInfo, screenRect: RectF)
        fun drawerLongPress(app: AppInfo)
        /** Pulsación larga + mover: la app pasa al escritorio y se arrastra allí. */
        fun drawerDragStart(app: AppInfo, rawX: Float, rawY: Float)
        fun drawerDragMove(rawX: Float, rawY: Float)
        fun drawerDragEnd(cancel: Boolean)
        fun drawerProgress(p: Float)
        fun drawerClosed()
        /** El buscador cambió de sitio o de tamaño. */
        fun drawerGlassMoved()
        /** Empieza o termina un movimiento que sigue sin el dedo en la pantalla. */
        fun drawerMoving(on: Boolean)
    }

    private val d = resources.displayMetrics.density
    // Los setters no hacen nada si el valor no cambia: se llaman en cada onResume y
    // reconstruir el cajón al volver de una app provocaba tirones.
    var dark = false
        set(v) { if (field == v) return; field = v; restyle() }
    var insetTop = 0
        set(v) { if (field == v) return; field = v; applyInsets() }
    var insetBottom = 0
        set(v) { if (field == v) return; field = v; applyInsets() }
    var iconPx = (54 * d).roundToInt()
        set(v) { if (field == v) return; field = v; grid.requestLayout(); grid.invalidate() }
    var cols = 4
        set(v) { if (field == v) return; field = v; grid.rebuild() }

    /** Buscador y categorías al alcance del pulgar. */
    var searchBelow = true
        set(v) { if (field == v) return; field = v; arrange() }
    /** Con el teclado ya fuera al abrir; si no, solo al tocar el buscador. */
    var keyboardFirst = false
    /** Primera fila con lo que más se usa. */
    var suggest = true
    /** Fila con las últimas apps usadas, si el servicio de accesibilidad lo sabe. */
    var recent = true
        set(v) { if (field == v) return; field = v; refreshSuggested() }

    private var apps: List<AppInfo> = emptyList()
    private val search = EditText(GlassWindow.themed(context, Prefs.isDark(context)))
    private val searchBox = LinearLayout(context)
    private val scroll = object : ScrollView(context) {
        // Subiendo la lista hasta arriba del todo, el mismo dedo sigue bajando y cierra el cajón: no hace falta soltar y volver a empezar.
        private var handed = false
        private var lastRaw = 0f
        private var topRaw = Float.NaN
        // Cada gesto empieza de cero. Aquí y no en onTouchEvent: el primer toque se lo queda la cuadrícula, y tras ceder
        // un gesto la lista seguía cediéndolos todos y ya no se movía.
        override fun dispatchTouchEvent(e: MotionEvent): Boolean {
            if (e.actionMasked == MotionEvent.ACTION_DOWN) { handed = false; lastRaw = e.rawY; topRaw = Float.NaN }
            return super.dispatchTouchEvent(e)
        }
        override fun onTouchEvent(e: MotionEvent): Boolean {
            if (handed) { closeTouch(e); return true }
            if (e.actionMasked == MotionEvent.ACTION_MOVE && !closing && !swiping) {
                if (scrollY == 0 && e.rawY >= lastRaw) {
                    if (topRaw.isNaN()) topRaw = e.rawY
                    else if (e.rawY - topRaw > slop) {
                        handed = true
                        val stop = MotionEvent.obtain(e).apply { action = MotionEvent.ACTION_CANCEL }
                        super.onTouchEvent(stop); stop.recycle()
                        beginClose(e.rawY)
                        return true
                    }
                } else topRaw = Float.NaN
                lastRaw = e.rawY
            }
            return super.onTouchEvent(e)
        }
    }
    private val grid = Grid(context)
    private val index = IndexBar(context)
    private val content = LinearLayout(context)
    private val body = FrameLayout(context)
    /** Buscador y categorías, juntos: suben con el teclado. */
    private val bar = LinearLayout(context)
    private val chips = Chips(context)
    private val chipScroll = HorizontalScrollView(context)
    private var progress = 0f
    private val anim = Spring { v -> setProgress(v) }
    var animScale = 0.75f
    val isOpen: Boolean get() = visibility == VISIBLE && progress > 0f

    init {
        visibility = INVISIBLE
        isClickable = true
        content.orientation = LinearLayout.VERTICAL
        addView(content, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))

        searchBox.orientation = LinearLayout.HORIZONTAL
        searchBox.gravity = Gravity.CENTER_VERTICAL
        val glyph = TextView(context).apply { text = "⌕"; textSize = 20f; importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO; setPadding((14 * d).toInt(), 0, (6 * d).toInt(), (2 * d).toInt()) }
        searchBox.addView(glyph)
        search.hint = L("Buscar apps", "Search apps")
        search.textSize = 17f
        search.isSingleLine = true
        search.background = null
        search.imeOptions = EditorInfo.IME_ACTION_GO
        search.setPadding(0, (12 * d).toInt(), (14 * d).toInt(), (12 * d).toInt())
        searchBox.addView(search, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        bar.orientation = LinearLayout.VERTICAL
        chipScroll.isHorizontalScrollBarEnabled = false
        chipScroll.overScrollMode = OVER_SCROLL_NEVER
        chipScroll.clipToPadding = false
        chipScroll.setPadding((18 * d).toInt(), 0, (18 * d).toInt(), 0)
        chipScroll.addView(chips)
        scroll.isVerticalScrollBarEnabled = false
        scroll.overScrollMode = OVER_SCROLL_NEVER
        scroll.addView(grid)
        scroll.setOnScrollChangeListener { _, _, _, _, _ -> grid.invalidate() }
        body.addView(scroll, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT).apply { rightMargin = (26 * d).toInt() })
        body.addView(index, LayoutParams((30 * d).toInt(), LayoutParams.MATCH_PARENT, Gravity.END))
        arrange()

        search.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) { grid.query = s?.toString() ?: ""; scroll.scrollTo(0, 0) }
        })
        search.setOnEditorActionListener { _, actionId, ev ->
            if (actionId == EditorInfo.IME_ACTION_GO || ev?.keyCode == KeyEvent.KEYCODE_ENTER) {
                val first = grid.firstResult()
                if (first != null) grid.launch(first)
                true
            } else false
        }
        val moved = OnLayoutChangeListener { _, l, t, r, b, ol, ot, or, ob -> if (l != ol || t != ot || r != or || b != ob) host.drawerGlassMoved() }
        searchBox.addOnLayoutChangeListener(moved); bar.addOnLayoutChangeListener(moved)
        body.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> clipBody() }
        setWindowInsetsAnimationCallback(object : android.view.WindowInsetsAnimation.Callback(DISPATCH_MODE_STOP) {
            override fun onPrepare(a: android.view.WindowInsetsAnimation) { if (a.typeMask and android.view.WindowInsets.Type.ime() != 0) imeMoving = true }
            override fun onProgress(i: android.view.WindowInsets, running: MutableList<android.view.WindowInsetsAnimation>): android.view.WindowInsets {
                if (imeMoving) lift = liftFor(i.getInsets(android.view.WindowInsets.Type.ime()).bottom)
                return i
            }
            override fun onEnd(a: android.view.WindowInsetsAnimation) {
                if (a.typeMask and android.view.WindowInsets.Type.ime() != 0) { imeMoving = false; lift = liftFor(ime); roomForKeyboard() }
            }
        })
        restyle()
    }

    /** Sitio del buscador en la pantalla: su cristal lo pinta el escritorio, que es lo que hay detrás. */
    fun searchGlass(out: RectF): Boolean {
        if (visibility != VISIBLE || searchBox.width == 0) return false
        out.set(searchBox.left.toFloat(), searchBox.top.toFloat(), searchBox.right.toFloat(), searchBox.bottom.toFloat())
        out.offset(0f, content.top + bar.top + bar.translationY + translationY)
        return true
    }

    /** Arriba: buscador, categorías y lista. Abajo: lista, categorías y buscador. */
    private fun arrange() {
        bar.removeAllViews(); content.removeAllViews()
        val box = LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
            setMargins((18 * d).toInt(), ((if (searchBelow) 8 else 12) * d).toInt(), (18 * d).toInt(), ((if (searchBelow) 10 else 8) * d).toInt())
        }
        val strip = LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { topMargin = ((if (searchBelow) 8 else 0) * d).toInt(); bottomMargin = ((if (searchBelow) 0 else 6) * d).toInt() }
        if (searchBelow) { bar.addView(chipScroll, strip); bar.addView(searchBox, box) } else { bar.addView(searchBox, box); bar.addView(chipScroll, strip) }
        val rest = LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f)
        val wrap = LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
        if (searchBelow) { content.addView(body, rest); content.addView(bar, wrap) } else { content.addView(bar, wrap); content.addView(body, rest) }
        bar.translationY = 0f; lift = 0f; clipBody(); roomForKeyboard()
    }

    /** Un aviso encima de la lista, con su botón para dejarlo; null lo quita. */
    private var banner: LinearLayout? = null
    fun banner(text: String?, action: String = "", onAction: () -> Unit = {}) {
        banner?.let { content.removeView(it) }; banner = null
        if (text == null) return
        val fg = if (dark) Color.WHITE else 0xFF16181D.toInt()
        val row = LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL; setPadding((22 * d).toInt(), (4 * d).toInt(), (10 * d).toInt(), (2 * d).toInt())
            addView(TextView(context).apply { this.text = text; textSize = 17f; setTextColor(fg); typeface = android.graphics.Typeface.create(android.graphics.Typeface.DEFAULT, 600, false) },
                LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
            addView(TextView(context).apply {
                this.text = action; textSize = 15f; setTextColor(if (dark) 0xFFC9C6FF.toInt() else 0xFF4B4CE0.toInt()); gravity = Gravity.CENTER
                setPadding((14 * d).toInt(), (10 * d).toInt(), (14 * d).toInt(), (10 * d).toInt())
                setOnClickListener { performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK); onAction() }
            })
        }
        content.addView(row, 0, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        banner = row
    }

    // ---------------- Teclado ----------------

    /** Alto del teclado, con su barra. */
    private var ime = 0
    private var imeMoving = false
    private fun liftFor(h: Int) = max(h - insetBottom, 0).toFloat()
    /** Lo que sube el buscador de abajo para quedar encima del teclado. */
    private var lift = 0f
        set(v) {
            if (field == v) return
            field = v
            if (searchBelow) { bar.translationY = -v; host.drawerGlassMoved() }
            clipBody(); grid.invalidate()
        }

    /** La lista termina donde empieza el buscador o el teclado. */
    private fun clipBody() {
        body.clipBounds = if (lift <= 0f) null else android.graphics.Rect(0, 0, body.width, max(body.height - lift.roundToInt(), 0))
    }

    private fun roomForKeyboard() { scroll.clipToPadding = false; scroll.setPadding(0, 0, 0, lift.roundToInt()) }

    fun keyboard(height: Int) {
        if (ime == height) return
        ime = height
        // Si va a moverse, la animación lleva al buscador; si no, va directo.
        if (!imeMoving) { lift = liftFor(height); roomForKeyboard() }
    }

    private fun showKeyboard() {
        search.requestFocus()
        context.getSystemService(InputMethodManager::class.java)?.showSoftInput(search, 0)
    }

    // ---------------- Categorías y sugeridas ----------------

    /** null = todas. */
    private var category: String? = null
    private var groups: Map<String, List<AppInfo>> = emptyMap()
    private var suggested: List<AppInfo> = emptyList()
    private var recentApps: List<AppInfo> = emptyList()
    /** Cambia con cada lista: la clasificación de una anterior ya no vale. */
    private var sorting = 0

    /** Clasificar mira muchas palabras por app: fuera del hilo principal. */
    private fun classify() {
        val me = ++sorting; val list = apps
        Thread {
            val g = AppSorter.group(list)
            post {
                if (me != sorting) return@post
                groups = g
                chips.names = listOf(L("Todas", "All")) + g.keys
                if (category != null) { if (category !in g) category = null; grid.rebuild() }
                chips.select(max(chips.names.indexOf(category ?: L("Todas", "All")), 0), false)
            }
        }.start()
    }

    /** Las más abiertas últimamente; solo cambia con el cajón cerrado, para que nada se mueva bajo el dedo. */
    private fun refreshSuggested() {
        val s = if (suggest) Usage.scores(context) else emptyMap()
        val best = ArrayList<AppInfo>()
        for (a in apps) if ((s[a.key] ?: 0f) >= 0.8f && a !in recentApps) best.add(a)
        best.sortWith(Comparator { x, y -> (s[y.key] ?: 0f).compareTo(s[x.key] ?: 0f) })
        val now = if (best.size < cols) emptyList() else ArrayList(best.subList(0, cols))
        if (now == suggested) return
        suggested = now; grid.rebuild()
    }

    /** Las últimas apps usadas; como las sugeridas, solo cambia con el cajón cerrado. */
    fun refreshRecent() {
        if (isOpen) return
        val now = if (!recent) emptyList() else RecentsGesture.recent().mapNotNull { c -> apps.firstOrNull { it.component == c } ?: apps.firstOrNull { it.component.packageName == c.packageName } }.distinct().take(cols)
        if (now == recentApps) return
        recentApps = now
        val before = suggested
        refreshSuggested()
        if (before === suggested) grid.rebuild()
    }

    private val slide = Spring { v -> poseGrid(v) }
    /** Posición de la lista al cambiar de categoría: -1..1, 0 = en su sitio. */
    private fun poseGrid(v: Float) {
        grid.translationX = (v * 64f * d).roundToInt().toFloat()
        grid.alpha = 1f - 0.85f * min(abs(v), 1f)
    }
    private var slideAt = 0f

    private fun goCategory(i: Int, haptic: Boolean = true) {
        val from = max(chips.names.indexOf(category ?: L("Todas", "All")), 0)
        val to = i.coerceIn(0, max(chips.names.size - 1, 0))
        if (search.text.isNotEmpty()) search.setText("")
        if (to == from) { slide.start(slideAt, 0f, 0f, 0.28f, 1f, 0.004f); slideAt = 0f; return }
        category = if (to == 0) null else chips.names[to]
        chips.select(to, true)
        if (haptic) performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        grid.rebuild(); scroll.scrollTo(0, 0)
        val side = if (to > from) 1f else -1f
        slideAt = 0f
        poseGrid(side); slide.start(side, 0f, 0f, 0.34f * animScale / 0.75f, 1f, 0.004f)
    }

    private inner class Chips(ctx: Context) : View(ctx) {
        var names: List<String> = listOf(L("Todas", "All"))
            set(v) { if (field == v) return; field = v; place(); requestLayout(); invalidate() }
        private val text = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 14f * d; typeface = Typeface.create(Typeface.DEFAULT, 500, false) }
        private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
        private val rim = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 1f * d }
        private var lefts = FloatArray(0)
        private var rights = FloatArray(0)
        private val tall = 34f * d
        /** Pastilla marcada: se desliza de una a otra. */
        private var at = 0f
        private var chosen = 0
        private val move = Spring { v -> at = v; invalidate() }
        private var tapX = 0f

        init { place() }

        private val reader = Reader(this) { out ->
            for (i in names.indices) if (i in lefts.indices) out.add(Spot("cat ${names[i]}", names[i], RectF(lefts[i], 0f, rights[i], tall + 2f * d), selected = i == chosen, tap = { goCategory(i) }))
        }
        override fun getAccessibilityNodeProvider(): android.view.accessibility.AccessibilityNodeProvider = reader
        override fun dispatchHoverEvent(e: MotionEvent) = reader.hover(e) || super.dispatchHoverEvent(e)

        private fun place() {
            lefts = FloatArray(names.size); rights = FloatArray(names.size)
            var x = 0f
            for (i in names.indices) { lefts[i] = x; x += text.measureText(names[i]) + 28f * d; rights[i] = x; x += 8f * d }
        }

        fun select(i: Int, animate: Boolean) {
            chosen = i.coerceIn(0, names.size - 1)
            if (animate) move.start(at, chosen.toFloat(), 0f, 0.34f * animScale / 0.75f, 0.85f, 0.004f) else { move.cancel(); at = chosen.toFloat(); invalidate() }
            val mid = ((lefts[chosen] + rights[chosen]) / 2f - chipScroll.width / 2f + chipScroll.paddingLeft).roundToInt()
            if (animate) chipScroll.smoothScrollTo(mid, 0) else chipScroll.scrollTo(max(mid, 0), 0)
        }

        override fun onMeasure(w: Int, h: Int) = setMeasuredDimension(ceil(rights.lastOrNull() ?: 0f).toInt(), (tall + 2f * d).roundToInt())

        override fun onDraw(c: Canvas) {
            val r = RectF()
            val t = 1f * d
            fill.color = if (dark) 0x1FFFFFFF else 0x40FFFFFF
            for (i in names.indices) { r.set(lefts[i], t, rights[i], t + tall); c.drawRoundRect(r, tall / 2f, tall / 2f, fill) }
            val a = at.toInt().coerceIn(0, names.size - 1); val b = min(a + 1, names.size - 1); val f = (at - a).coerceIn(-0.2f, 1f)
            r.set(lefts[a] + (lefts[b] - lefts[a]) * f, t, rights[a] + (rights[b] - rights[a]) * f, t + tall)
            fill.color = if (dark) 0x47FFFFFF else 0x99FFFFFF.toInt()
            rim.color = if (dark) 0x80FFFFFF.toInt() else 0xCCFFFFFF.toInt()
            c.drawRoundRect(r, tall / 2f, tall / 2f, fill)
            r.inset(0.5f * d, 0.5f * d); c.drawRoundRect(r, tall / 2f, tall / 2f, rim)
            val base = t + tall / 2f - (text.ascent() + text.descent()) / 2f
            for (i in names.indices) {
                val on = 1f - min(abs(at - i), 1f)
                val al = (175 + 80 * on).toInt()
                text.color = if (dark) Color.argb(al, 255, 255, 255) else Color.argb(al, 0x16, 0x18, 0x1D)
                c.drawText(names[i], lefts[i] + 14f * d, base, text)
            }
        }

        override fun onTouchEvent(e: MotionEvent): Boolean {
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> tapX = e.x
                MotionEvent.ACTION_UP -> {
                    val i = names.indices.firstOrNull { k -> e.x >= lefts[k] - 4f * d && e.x < rights[k] + 4f * d }
                    if (i != null && abs(e.x - tapX) < slop) goCategory(i)
                }
            }
            return true
        }
    }

    private fun applyInsets() {
        content.setPadding(0, insetTop + (6 * d).toInt(), 0, insetBottom)
    }

    private fun restyle() {
        val fg = if (dark) Color.WHITE else 0xFF16181D.toInt()
        val fg2 = if (dark) 0xCCFFFFFF.toInt() else 0x99000000.toInt()
        search.setTextColor(fg); search.setHintTextColor(fg2); GlassWindow.tintInput(search, GlassUi(context, dark))
        (searchBox.getChildAt(0) as TextView).setTextColor(fg2)
        grid.invalidate(); index.invalidate(); chips.invalidate()
    }

    private var pendingApps: List<AppInfo>? = null
    private val applyPending = Runnable { pendingApps?.let { pendingApps = null; setApps(it) } }

    fun setApps(list: List<AppInfo>) {
        // Mientras un icono se pulveriza, su hueco se respeta un momento antes de cerrar filas.
        if (crushed.isNotEmpty()) {
            if (pendingApps == null) postDelayed(applyPending, (850f * animScale / 0.75f).toLong())
            pendingApps = list
            crushed.clear(); crushedShown = true
            return
        }
        if (pendingApps != null) { pendingApps = list; return }
        if (crushedShown) { crushedShown = false; hiddenApps.clear() }
        apps = list
        val before = suggested
        refreshSuggested()
        if (before === suggested) grid.rebuild()
        classify()
        // Subir ya a la GPU los iconos de la primera pantalla: si no, la primera apertura se traba.
        for (i in 0 until min(list.size, cols * 8)) list[i].icon.prepareToDraw()
    }

    // ---------------- Abrir / cerrar ----------------

    /** [top]: baja desde arriba en vez de subir. */
    fun open(top: Boolean = false) {
        if (progress == 0f) { cameTop = top; fromTop = top }
        if (visibility != VISIBLE) {
            reveal()
        }
        animateTo(1f)
    }

    /** Pinta la primera pantalla casi transparente durante un instante: letras e iconos quedan en la GPU. */
    fun prewarm() {
        if (visibility == VISIBLE || width == 0) return
        scroll.scrollTo(0, 0)
        visibility = VISIBLE; alpha = WARM_ALPHA; translationY = 0f
        postOnAnimation { postOnAnimation { if (progress == 0f && !anim.isRunning) visibility = INVISIBLE } }
    }

    /** Un gesto que empezó aquí se sigue hasta el final, aunque el cajón ya se haya cerrado: se puede estar llevando una app al escritorio. */
    private var mine = false
    override fun dispatchTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> { mine = progress > 0f; footX = e.x; footY = if (progress > 0.9f && onFoot(e)) e.y else Float.NaN }
            MotionEvent.ACTION_POINTER_DOWN -> footY = Float.NaN
            // Se mira aquí, antes que el buscador y las categorías: ellos se quedarían el gesto.
            MotionEvent.ACTION_MOVE -> if (mine && !footY.isNaN()) {
                val up = footY - e.y; val side = abs(e.x - footX)
                if (side > slop * 1.5f && side > up) footY = Float.NaN
                else if (up > max(slop * 1.5f, 18f * d) && up > side) {
                    footY = Float.NaN
                    val stop = MotionEvent.obtain(e).apply { action = MotionEvent.ACTION_CANCEL }
                    super.dispatchTouchEvent(stop); stop.recycle()
                    mine = false; close()
                    return true
                }
            }
        }
        return mine && super.dispatchTouchEvent(e)
    }

    /**
     * Subir desde el pie del cajón lo cierra, como hacerlo desde la barra: esa franja es muy fina y con prisa no se acertaba. Con el
     * buscador abajo el pie es todo él, con las categorías, que no se desplazan hacia arriba; si no, solo un poco más que la barra, para
     * no quitarle sitio a la lista.
     */
    private fun onFoot(e: MotionEvent): Boolean =
        if (searchBelow) e.y > content.top + bar.top + bar.translationY
        else e.y > height - max(insetBottom.toFloat(), 22f * d) - 14f * d && e.x < width - 34f * d
    private var footX = 0f
    private var footY = Float.NaN

    // Cerrado queda invisible, no fuera (GONE): ya está medido y ordenado, y al abrir solo se muestra.
    private fun reveal() {
        visibility = VISIBLE
        if (search.text.isNotEmpty()) search.setText("")
        if (category != null) { category = null; chips.select(0, false); grid.rebuild() }
        slide.cancel(); slideAt = 0f; poseGrid(0f)
        refreshRecent(); refreshSuggested()
        scroll.scrollTo(0, 0); chipScroll.scrollTo(0, 0)
        justShown = true
    }
    /** Recién abierto: el teclado sale una vez, no al volver de una app. */
    private var justShown = false

    fun close(animate: Boolean = true) {
        hideKeyboard()
        if (!animate) { fromTop = false; cameTop = false; anim.cancel(); host.drawerMoving(false); setProgress(0f); visibility = INVISIBLE; host.drawerClosed(); return }
        animateTo(0f)
    }

    private fun hideKeyboard() {
        context.getSystemService(InputMethodManager::class.java)?.hideSoftInputFromWindow(search.windowToken, 0)
        search.clearFocus()
    }

    /** [velocity]: pantallas de recorrido por segundo con las que venía el dedo. */
    private fun animateTo(target: Float, velocity: Float = 0f) {
        // Al abrir se pasa un poco y se asienta, como algo que se jala y se suelta.
        val open = target > 0f
        host.drawerMoving(true)
        val push = if (open) velocity.coerceIn(0f, 5f) else velocity
        anim.start(progress, target, push, (if (open) 0.42f else 0.34f) * animScale / 0.75f, if (open) 0.8f else 1f, 0.0015f) {
            host.drawerMoving(false)
            // Ya quieto: desde aquí se irá por donde vino, aunque un dedo lo hubiera llevado un rato hacia abajo.
            if (target == 0f) cameTop = false
            fromTop = cameTop
            if (target == 0f) { visibility = INVISIBLE; host.drawerClosed() }
            else { if (justShown) grid.reader.say(L("Cajón de apps", "App drawer")); if (justShown && keyboardFirst) showKeyboard(); justShown = false }
        }
    }

    /** Arrastre con el dedo desde el escritorio (0 = cerrado, 1 = abierto). */
    fun dragTo(p: Float, down: Boolean = false) {
        anim.cancel(); host.drawerMoving(false)
        if (visibility != VISIBLE) reveal()
        fromTop = down; cameTop = down
        setProgress(p.coerceIn(0f, 1f))
    }

    fun settle(open: Boolean, velocity: Float = 0f) {
        if (!open) hideKeyboard()
        animateTo(if (open) 1f else 0f, velocity)
    }

    /** Parte de la pantalla que recorre al abrirse: la misma que el dedo (ver HomeActivity.drawerDrag). */
    private val PULL = 0.45f

    // Sin capa intermedia para la transparencia: nada se solapa y ahorra memoria de vídeo.
    override fun hasOverlappingRendering() = false

    /**
     * Por dónde se mueve ahora: por arriba o por abajo. Con «atrás» o el gesto de inicio se va por donde vino ([cameTop]); con el dedo
     * bajando la lista, hacia abajo, con él. Antes se olvidaba al acabar de abrirse y el sentido dependía de lo pronto que se cerrara.
     */
    private var fromTop = false
    private var cameTop = false

    private fun setProgress(p: Float) {
        val past = p > 1f || progress > 1f
        progress = p
        alpha = min(1f, p * 1.7f)
        // Sube pegado al dedo. En píxeles enteros: a medio píxel la GPU vuelve a preparar todas las letras en cada cuadro.
        translationY = ((1f - p) * height * (if (fromTop) -PULL else PULL)).roundToInt().toFloat()
        grid.stretch = 1f - p
        host.drawerProgress(p)
        // En el rebote el escritorio ya está del todo tapado y no cambia, pero el cristal del buscador sí se mueve.
        if (past) host.drawerGlassMoved()
    }

    // Cerrar deslizando hacia abajo cuando la lista está arriba del todo.
    private var downY = 0f
    private var downX = 0f
    /** En la pantalla, no en el cajón: el cajón se mueve con el dedo y, medido desde él, el dedo quieto lo hacía saltar entre dos sitios. */
    private var downRaw = 0f
    private var closing = false
    private var closeFromY = 0f
    /** Deslizando de lado para cambiar de categoría. */
    private var swiping = false
    private var swipeFrom = 0f
    private var tracker: VelocityTracker? = null
    private val slop = ViewConfiguration.get(context).scaledTouchSlop

    override fun onInterceptTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> { downY = e.y; downX = e.x; downRaw = e.rawY; closing = false; swiping = false }
            MotionEvent.ACTION_MOVE -> {
                val dy = e.y - downY
                // Con el mismo margen que la lista: con el doble, la lista se quedaba el gesto si el dedo bajaba despacio, y no cerraba.
                if (!closing && scroll.scrollY == 0 && dy > slop && dy > abs(e.x - downX) && (searchBelow || e.y > content.top + bar.bottom)) {
                    beginClose(downRaw + slop)
                    return true
                }
                val dx = e.x - downX
                val list = content.top + body.top
                if (!closing && !swiping && chips.names.size > 1 && search.text.isEmpty() && abs(dx) > slop * 1.5f && abs(dx) > abs(dy) * 1.4f && downY > list && downY < list + body.height && downX < body.width - 34f * d) {
                    swiping = true; swipeFrom = e.x; slide.cancel(); slideAt = 0f
                    tracker?.recycle(); tracker = VelocityTracker.obtain()
                    return true
                }
            }
        }
        return false
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (swiping) { handleSwipe(e); return true }
        if (!closing) return true
        closeTouch(e)
        return true
    }

    private fun beginClose(fromRaw: Float) {
        closing = true; closeFromY = fromRaw; hideKeyboard()
        tracker?.recycle(); tracker = VelocityTracker.obtain()
    }

    /** Cerrar con el dedo: todo en coordenadas de pantalla. */
    private fun closeTouch(e: MotionEvent) {
        tracker?.let { val r = MotionEvent.obtain(e); r.setLocation(e.rawX, e.rawY); it.addMovement(r); r.recycle() }
        val span = height * PULL
        when (e.actionMasked) {
            MotionEvent.ACTION_MOVE -> { anim.cancel(); host.drawerMoving(false); fromTop = false; setProgress(1f - ((e.rawY - closeFromY) / span).coerceIn(0f, 1f)) }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                closing = false
                val t = tracker; tracker = null
                t?.computeCurrentVelocity(1000)
                val vy = t?.yVelocity ?: 0f
                t?.recycle()
                settle(vy < 400f * d && (progress > 0.75f || vy < -400f * d), -vy / span)
            }
        }
    }

    private fun handleSwipe(e: MotionEvent) {
        tracker?.addMovement(e)
        val i = max(chips.names.indexOf(category ?: L("Todas", "All")), 0)
        val dx = e.x - swipeFrom
        when (e.actionMasked) {
            MotionEvent.ACTION_MOVE -> {
                val end = dx > 0 && i == 0 || dx < 0 && i == chips.names.size - 1
                slideAt = (dx / (if (end) 500f else 210f) / d).coerceIn(-0.7f, 0.7f)
                poseGrid(slideAt)
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                swiping = false
                val t = tracker; tracker = null
                t?.computeCurrentVelocity(1000)
                val vx = t?.xVelocity ?: 0f
                t?.recycle()
                val go = if (e.actionMasked == MotionEvent.ACTION_CANCEL) 0 else if (vx < -350f * d || dx < -80f * d && vx < 200f * d) 1 else if (vx > 350f * d || dx > 80f * d && vx > -200f * d) -1 else 0
                goCategory(i + go)
            }
        }
    }

    // ---------------- Búsqueda ----------------

    private fun norm(s: String): String {
        val n = Normalizer.normalize(s.lowercase(Locale.ROOT), Normalizer.Form.NFD)
        val sb = StringBuilder(n.length)
        for (ch in n) if (Character.getType(ch) != Character.NON_SPACING_MARK.toInt()) sb.append(ch)
        return sb.toString()
    }

    /** Letra índice: A–Z (Ñ va con N), # para números y símbolos. */
    private fun letterOf(label: String): Char {
        val n = norm(label.trim())
        val c = if (n.isEmpty()) '#' else n[0].uppercaseChar()
        return if (c in 'A'..'Z') c else '#'
    }

    // ---------------- Cuadrícula (dibujada a mano: rápida con cientos de apps) ----------------

    private inner class Grid(ctx: Context) : View(ctx) {
        private inner class Row(val letter: String?, val apps: List<AppInfo>)
        /** Fila del icono tocado: una app sugerida sale también en su letra. */
        private var tapRow = -1
        override fun hasOverlappingRendering() = false
        private val rows = ArrayList<Row>()
        val letterRow = HashMap<Char, Int>()
        private val keys = HashMap<AppInfo, String>()
        private val short = HashMap<String, CharSequence>()
        private var shortW = 0f
        var query = ""
            set(v) { field = v; rebuild() }
        private val bmp = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
        private val label = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 12f * d; textAlign = Paint.Align.CENTER }
        private val header = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 15f * d; typeface = Typeface.create(Typeface.DEFAULT, 700, false) }
        private val press = Paint(Paint.ANTI_ALIAS_FLAG)
        /** Jalón: al subir, las filas vienen separadas y se juntan al llegar (negativo = se pasan un poco). */
        var stretch = 0f
            set(v) { if (field == v) return; field = v; invalidate() }
        private val headerH get() = 34f * d
        private val cellH get() = iconPx + 40f * d
        private var pressed: AppInfo? = null
        private var tapX = 0f
        private var tapY = 0f
        private var downAt = 0L
        private var longDone = false
        private var longApp: AppInfo? = null
        private var forwarding = false
        private var lastRawX = 0f
        private var lastRawY = 0f
        private val longRun = Runnable {
            val a = pressed ?: return@Runnable
            longDone = true
            longApp = a
            performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            parent?.requestDisallowInterceptTouchEvent(true)
            this@AppDrawer.parent?.requestDisallowInterceptTouchEvent(true)
            pressed = null; invalidate()
        }

        fun rebuild() {
            rows.clear(); letterRow.clear()
            val q = norm(query.trim())
            val group = category
            tapRow = -1
            if (q.isEmpty() && group != null) addChunks(null, groups[group] ?: emptyList())
            else if (q.isEmpty()) {
                if (recentApps.size >= 2) { rows.add(Row(L("Recientes", "Recent"), emptyList())); rows.add(Row(null, recentApps)) }
                if (suggested.isNotEmpty()) { rows.add(Row(L("Sugeridas", "Suggested"), emptyList())); rows.add(Row(null, suggested)) }
                var cur: Char? = null
                var buf = ArrayList<AppInfo>()
                for (a in apps) {
                    val l = letterOf(a.label)
                    if (l != cur) {
                        if (buf.isNotEmpty()) addChunks(cur, buf)
                        cur = l; buf = ArrayList()
                    }
                    buf.add(a)
                }
                if (buf.isNotEmpty()) addChunks(cur, buf)
            } else {
                // Puntuación: empieza igual > alguna palabra empieza igual > contiene > paquete.
                val scored = ArrayList<AppInfo>()
                val score = HashMap<AppInfo, Int>()
                for (a in apps) {
                    val k = keys.getOrPut(a) { norm(a.label) }
                    val sc = when {
                        k.startsWith(q) -> 0
                        k.contains(" $q") -> 1
                        initials(k).startsWith(q) -> 2
                        k.contains(q) -> 3
                        a.component.packageName.contains(q) -> 4
                        else -> -1
                    }
                    if (sc >= 0) { scored.add(a); score[a] = sc }
                }
                java.util.Collections.sort(scored, java.util.Comparator<AppInfo> { x, y -> (score[x] ?: 9) - (score[y] ?: 9) })
                addChunks(null, scored)
            }
            index.letters = if (q.isEmpty() && group == null) ArrayList(letterRow.keys).also { l -> java.util.Collections.sort(l) } else emptyList()
            requestLayout(); invalidate()
            if (reader.live) reader.sync("$q $group ${rows.size}", false) { if (q.isEmpty()) group else { var n = 0; for (r in rows) n += r.apps.size; if (n == 1) L("1 resultado", "1 result") else L("$n resultados", "$n results") } }
        }

        private fun initials(k: String): String {
            val sb = StringBuilder()
            var prevSpace = true
            for (ch in k) { if (prevSpace && ch != ' ') sb.append(ch); prevSpace = ch == ' ' }
            return sb.toString()
        }

        private fun addChunks(letter: Char?, list: List<AppInfo>) {
            if (letter != null) { letterRow[letter] = rows.size; rows.add(Row(letter.toString(), emptyList())) }
            var i = 0
            while (i < list.size) { rows.add(Row(null, list.subList(i, min(i + cols, list.size)))); i += cols }
        }

        /** Para el lector de pantalla: cada app en su casilla y, como encabezados, las letras. */
        val reader = Reader(this) { out ->
            var top = 0f; val cw = (width - 24f * d) / cols
            for (ri in rows.indices) {
                val row = rows[ri]; val h = if (row.letter != null) headerH else cellH
                if (row.letter != null) out.add(Spot("letra ${row.letter}", row.letter, RectF(0f, top, width.toFloat(), top + h), heading = true))
                for (ci in row.apps.indices) {
                    val a = row.apps[ci]
                    if (a !in hiddenApps) out.add(Spot("$ri ${a.key}", a.label, RectF(12f * d + ci * cw, top, 12f * d + (ci + 1) * cw, top + h), L("Abrir", "Open"), L("Más opciones", "More options"),
                        hold = { tapRow = ri; host.drawerLongPress(a) }, tap = { tapRow = ri; launch(a) }))
                }
                top += h
            }
        }
        override fun getAccessibilityNodeProvider(): android.view.accessibility.AccessibilityNodeProvider = reader
        override fun dispatchHoverEvent(e: MotionEvent) = reader.hover(e) || super.dispatchHoverEvent(e)

        fun firstResult(): AppInfo? { for (r in rows) if (r.apps.isNotEmpty()) return r.apps[0]; return null }

        fun rowTop(row: Int): Float {
            var y = 0f
            for (i in 0 until min(row, rows.size)) y += if (rows[i].letter != null) headerH else cellH
            return y
        }

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val h = rowTop(rows.size) + 24f * d
            setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), max(h.roundToInt(), 1))
        }

        private fun cellRect(row: Int, col: Int, top: Float, out: RectF): RectF {
            val cw = (width - 24f * d) / cols
            val x = 12f * d + col * cw + cw / 2f - iconPx / 2f
            val y = top + 6f * d
            out.set(x, y, x + iconPx, y + iconPx)
            return out
        }

        override fun onDraw(c: Canvas) {
            val fg = if (dark) Color.WHITE else 0xFF16181D.toInt()
            label.color = fg
            header.color = if (dark) 0xB3FFFFFF.toInt() else 0x99000000.toInt()
            val visTop = scroll.scrollY.toFloat() - cellH
            val visBottom = scroll.scrollY + scroll.height.toFloat() + cellH
            val r = RectF()
            val cw = (width - 24f * d) / cols
            if (cw != shortW) { short.clear(); shortW = cw }
            var top = 0f
            for (ri in rows.indices) {
                if (top > visBottom) break
                val row = rows[ri]
                val h = if (row.letter != null) headerH else cellH
                if (top + h >= visTop) {
                    val y = top + (max(top - scroll.scrollY, 0f) * stretch * 0.3f).roundToInt()
                    // Se desvanece por filas al llegar a los bordes: el desvanecido del sistema crea capas en cada cuadro.
                    val low = scroll.scrollY + scroll.height - lift - y
                    val high = y + h - scroll.scrollY
                    val seen = (min(low, high) / (h * 0.85f)).coerceIn(0f, 1f)
                    if (seen <= 0.01f) { top += h; continue }
                    bmp.alpha = (255 * seen).roundToInt(); label.alpha = (Color.alpha(fg) * seen).roundToInt(); header.alpha = ((if (dark) 0xB3 else 0x99) * seen).roundToInt()
                    if (row.letter != null) {
                        c.drawText(row.letter, 20f * d, y + headerH * 0.7f, header)
                    } else for (ci in row.apps.indices) {
                        val a = row.apps[ci]
                        if (a in hiddenApps) continue
                        // Solo se esconde el icono, que es el que viaja: con el nombre también, este volvía tarde, cuando la ventana ya estaba quieta.
                        val gone = a.key == launching?.key && (tapRow < 0 || tapRow == ri)
                        cellRect(ri, ci, y, r)
                        if (a === pressed && !gone) {
                            press.color = if (dark) 0x22FFFFFF else 0x18000000
                            val pr = RectF(r); pr.inset(-8f * d, -6f * d); pr.bottom += 20f * d
                            c.drawRoundRect(pr, 16f * d, 16f * d, press)
                        }
                        if (!gone) c.drawBitmap(a.icon, null, r, bmp)
                        val t = short.getOrPut(a.label) { TextUtils.ellipsize(a.label, label, cw - 8f * d, TextUtils.TruncateAt.END) }
                        c.drawText(t, 0, t.length, r.centerX(), r.bottom + 17f * d, label)
                    }
                }
                top += h
            }
        }

        private fun appAt(x: Float, y: Float, out: RectF): AppInfo? {
            var top = 0f
            for (ri in rows.indices) {
                if (top > y) break
                val row = rows[ri]
                val h = if (row.letter != null) headerH else cellH
                if (y >= top && y < top + h && row.letter == null) {
                    val cw = (width - 24f * d) / cols
                    val ci = ((x - 12f * d) / cw).toInt()
                    if (ci in row.apps.indices) { cellRect(ri, ci, top, out); tapRow = ri; return row.apps[ci] }
                    return null
                }
                top += h
            }
            return null
        }

        /** Sitio del icono dentro de la lista; false si no está. */
        fun rectOf(a: AppInfo, out: RectF): Boolean {
            // La que se tocó; si no, la primera.
            val mine = if (tapRow in rows.indices && rows[tapRow].apps.any { it.key == a.key }) tapRow else -1
            for (ri in rows.indices) {
                if (mine >= 0 && ri != mine) continue
                val ci = rows[ri].apps.indexOfFirst { it.key == a.key }
                if (ci >= 0) { cellRect(ri, ci, rowTop(ri), out); return true }
            }
            return false
        }

        fun launch(a: AppInfo) {
            val r = RectF()
            // Rectángulo en pantalla (mismo origen que el escritorio).
            var top = 0f
            loop@ for (ri in rows.indices) {
                val row = rows[ri]
                val h = if (row.letter != null) headerH else cellH
                val ci = row.apps.indexOf(a)
                if (ci >= 0 && (tapRow !in rows.indices || a !in rows[tapRow].apps || tapRow == ri)) { cellRect(ri, ci, top, r); break@loop }
                top += h
            }
            val loc = IntArray(2); getLocationInWindow(loc)
            val me = IntArray(2); this@AppDrawer.getLocationInWindow(me)
            r.offset((loc[0]).toFloat(), (loc[1]).toFloat())
            hideKeyboard()
            host.drawerLaunch(a, r)
        }

        override fun onTouchEvent(e: MotionEvent): Boolean {
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    tapX = e.x; tapY = e.y; longDone = false; longApp = null; forwarding = false; downAt = SystemClock.uptimeMillis()
                    lastRawX = e.rawX; lastRawY = e.rawY
                    pressed = appAt(e.x, e.y, RectF())
                    if (pressed != null) postDelayed(longRun, ViewConfiguration.getLongPressTimeout().toLong())
                    invalidate()
                }
                MotionEvent.ACTION_MOVE -> {
                    lastRawX = e.rawX; lastRawY = e.rawY
                    val far = abs(e.x - tapX) > slop || abs(e.y - tapY) > slop
                    val la = longApp
                    if (forwarding) host.drawerDragMove(e.rawX, e.rawY)
                    else if (la != null && far) { forwarding = true; host.drawerDragStart(la, e.rawX, e.rawY) }
                    else if (far) { removeCallbacks(longRun); if (pressed != null) { pressed = null; invalidate() } }
                }
                MotionEvent.ACTION_UP -> {
                    removeCallbacks(longRun)
                    val a = pressed
                    pressed = null; invalidate()
                    when {
                        forwarding -> { forwarding = false; host.drawerDragEnd(false) }
                        longApp != null -> host.drawerLongPress(longApp!!)
                        a != null && !longDone -> launch(a)
                    }
                    longApp = null
                }
                MotionEvent.ACTION_CANCEL -> {
                    removeCallbacks(longRun); pressed = null; invalidate()
                    if (forwarding) { forwarding = false; host.drawerDragEnd(true) }
                    longApp = null
                }
            }
            return true
        }
    }

    // ---------------- Índice de letras ----------------

    private inner class IndexBar(ctx: Context) : View(ctx) {
        var letters: List<Char> = emptyList()
            set(v) { field = v; invalidate() }
        private val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER; textSize = 11f * d; typeface = Typeface.create(Typeface.DEFAULT, 600, false) }
        private val bubble = Paint(Paint.ANTI_ALIAS_FLAG)
        private val bubbleText = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER; textSize = 30f * d; typeface = Typeface.create(Typeface.DEFAULT, 700, false); color = Color.WHITE }
        private var active: Char? = null
        private var activeY = 0f

        // Las letras ya son encabezados de la lista: leerlas otra vez aquí solo estorba.
        init { clipToOutline = false; importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO }

        private fun step(): Float = if (letters.isEmpty()) 0f else min(18f * d, (height - 16f * d) / letters.size)

        override fun onDraw(c: Canvas) {
            if (letters.isEmpty()) return
            val st = step()
            val top = (height - st * letters.size) / 2f
            for (i in letters.indices) {
                val on = letters[i] == active
                p.color = if (on) (if (dark) 0xFF4D8DFF.toInt() else 0xFF0A59F7.toInt()) else (if (dark) 0xB3FFFFFF.toInt() else 0x99000000.toInt())
                c.drawText(letters[i].toString(), width / 2f, top + st * i + st * 0.72f, p)
            }
        }

        override fun onTouchEvent(e: MotionEvent): Boolean {
            if (letters.isEmpty()) return false
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> {
                    parent?.requestDisallowInterceptTouchEvent(true)
                    this@AppDrawer.parent?.requestDisallowInterceptTouchEvent(true)
                    val st = step()
                    val top = (height - st * letters.size) / 2f
                    val i = ((e.y - top) / st).toInt().coerceIn(0, letters.size - 1)
                    val l = letters[i]
                    activeY = e.y
                    if (l != active) {
                        active = l
                        performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                        val row = grid.letterRow[l]
                        if (row != null) scroll.scrollTo(0, grid.rowTop(row).roundToInt())
                    }
                    invalidate(); this@AppDrawer.invalidate()
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> { active = null; invalidate(); this@AppDrawer.invalidate() }
            }
            return true
        }

        /** Burbuja grande con la letra, a la izquierda del índice (la dibuja el cajón). */
        fun drawBubble(c: Canvas) {
            val l = active ?: return
            val loc = IntArray(2); getLocationInWindow(loc)
            val me = IntArray(2); this@AppDrawer.getLocationInWindow(me)
            val cx = loc[0] - me[0] - 44f * d
            val cy = loc[1] - me[1] + activeY
            bubble.color = if (dark) 0xE64D8DFF.toInt() else 0xE60A59F7.toInt()
            c.drawCircle(cx, cy, 30f * d, bubble)
            c.drawText(l.toString(), cx, cy + 11f * d, bubbleText)
        }
    }

    private val dissolves = ArrayList<Dissolve>()
    /** Recién pulverizadas cuya lista nueva aún no ha llegado. */
    private val crushed = HashSet<AppInfo>()

    /** Lo que se dibuja encima de todo: la ventana de una app que se abre desde aquí. */
    var overlay: ((Canvas) -> Unit)? = null
    val isFullyOpen: Boolean get() = visibility == VISIBLE && progress >= 0.999f
    /** App que se está abriendo: su icono ya va en la ventana que crece. */
    var launching: AppInfo? = null
        set(v) {
            if (field === v) return
            field = v; grid.invalidate()
            // Mientras se aleja o se acerca va en una capa: así no se redibujan letras a cada tamaño.
            content.setLayerType(if (v != null) LAYER_TYPE_HARDWARE else LAYER_TYPE_NONE, null)
            if (v == null) zoom = 1f
        }
    /** El cajón se aleja al abrir una app y se acerca al volver, como el escritorio. */
    var zoom = 1f
        set(v) { if (field == v) return; field = v; content.pivotX = width / 2f; content.pivotY = height / 2f; content.scaleX = v; content.scaleY = v }

    /** Dónde se ve ahora el icono de [app]; false si no está en la lista o, salvo con [anywhere], si queda fuera de la vista. */
    fun iconRect(app: AppInfo, out: RectF, anywhere: Boolean = false): Boolean {
        if (!isOpen || !grid.rectOf(app, out)) return false
        out.offset(0f, (content.top + (scroll.parent as View).top - scroll.scrollY).toFloat())
        val top = content.top + body.top
        return anywhere || out.centerY() > top && out.centerY() < top + body.height - lift
    }
    /** Lo que se ve de la lista, de arriba abajo: los iconos no salen de ahí. */
    fun listRect(out: RectF) { val top = (content.top + body.top).toFloat(); out.set(0f, top, width.toFloat(), top + body.height - lift) }
    private var crushedShown = false
    /** Ya no se dibujan en la lista, pero conservan su hueco. */
    private val hiddenApps = HashSet<AppInfo>()

    /** Pulveriza el icono de una app recién desinstalada. Llamar antes de [setApps]. */
    fun dissolve(app: AppInfo) {
        val r = RectF()
        if (!android.animation.ValueAnimator.areAnimatorsEnabled() || !grid.rectOf(app, r)) return
        r.offset(0f, (content.top + (scroll.parent as View).top - scroll.scrollY).toFloat())
        if (r.bottom < content.top + body.top || r.top > content.top + body.bottom) return
        dissolves.add(Dissolve(app.icon, r, true, null, true, d, animScale / 0.75f))
        crushed.add(app); hiddenApps.add(app)
        grid.invalidate()
        invalidate()
    }

    override fun dispatchDraw(canvas: Canvas) {
        super.dispatchDraw(canvas)
        index.drawBubble(canvas)
        if (dissolves.isNotEmpty()) drawDissolves(canvas)
        if (launching != null) overlay?.invoke(canvas)
    }

    private fun drawDissolves(canvas: Canvas) {
        val now = android.view.animation.AnimationUtils.currentAnimationTimeMillis()
        val it = dissolves.iterator()
        var moving = false
        while (it.hasNext()) {
            val s = it.next()
            // Espera a que se quite el diálogo de desinstalar.
            val p = s.progress(now, !hasWindowFocus())
            if (p >= 1f) it.remove() else { s.draw(canvas, p, 0f); if (p > 0f || hasWindowFocus()) moving = true }
        }
        // Mientras el diálogo está delante todo espera quieto: no hace falta pedir cuadros iguales; sigue al volver el foco.
        if (moving) postInvalidateOnAnimation()
    }

    override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
        super.onWindowFocusChanged(hasWindowFocus)
        if (hasWindowFocus && dissolves.isNotEmpty()) invalidate()
    }
}
