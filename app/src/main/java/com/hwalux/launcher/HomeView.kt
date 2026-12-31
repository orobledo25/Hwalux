package com.hwalux.launcher

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PointF
import android.graphics.RenderEffect
import android.graphics.LinearGradient
import android.graphics.Shader
import android.graphics.RectF
import android.graphics.RenderNode
import android.graphics.RuntimeShader
import android.graphics.Typeface
import android.os.SystemClock
import android.text.TextPaint
import android.text.TextUtils
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.animation.DecelerateInterpolator
import android.view.animation.LinearInterpolator
import android.view.animation.PathInterpolator
import android.widget.FrameLayout
import java.util.IdentityHashMap
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Escritorio de Hwalux Launcher.
 *
 * Capas: fondo de luz → cristal (reloj, carpetas, widgets, dock) → iconos y textos
 * (onDraw) → vistas de widgets (hijos) → carpeta abierta, arrastre y animaciones
 * (dispatchDraw).
 *
 * Cuadrícula libre: cada elemento tiene página, columna y fila, y puede ocupar
 * varias celdas (carpeta grande 2×2, widgets de cualquier tamaño).
 */
class HomeView(context: Context, private val tilt: TiltSensor, private val host: Host) : FrameLayout(context) {

    interface Host {
        fun launch(app: AppInfo, bounds: RectF)
        fun longPressApp(app: AppInfo, x: Float, y: Float)
        fun longPressFolder(folder: FolderItem, x: Float, y: Float)
        fun longPressWidget(widget: WidgetItem, x: Float, y: Float)
        fun longPressEmpty(x: Float, y: Float)
        /** Dos toques seguidos en un hueco vacío. */
        fun doubleTapEmpty()
        fun dismissMenus()
        fun expandNotifications()
        fun renameFolder(folder: FolderItem)
        /** Elegir más apps para la carpeta abierta. */
        fun addToFolder(folder: FolderItem)
        /** Deslizar hacia arriba: [dy] px recorridos; [release] al soltar con la decisión. */
        fun drawerDrag(dy: Float, down: Boolean = false)
        /** [velocity]: px/s hacia arriba al soltar. */
        fun drawerRelease(open: Boolean, velocity: Float)
        fun recreateWidget(id: Int)
        fun widgetResized(widgetId: Int, wPx: Int, hPx: Int)
        /** Los tamaños (en celdas) de los widgets de [app], con el nombre de cada uno; vacío si no tiene. */
        fun widgetSizes(app: AppInfo): List<Sprout>
        /** El icono se estiró hasta [to] y se soltó: su widget va en ese hueco. */
        fun sprout(item: AppItem, to: Sprout)
        fun noRoom()
        fun stackRotated()
        fun openDrawer()
        /** Hacia la derecha en la primera página: [dx] px recorridos con el dedo. */
        fun sideDrag(dx: Float)
        /** [velocity]: px/s hacia la derecha al soltar. */
        fun sideRelease(open: Boolean, velocity: Float)
        fun openSide()
    }

    /** Un tamaño al que se puede estirar un icono. */
    class Sprout(val sx: Int, val sy: Int, val name: String, val provider: android.content.ComponentName)

    init {
        setWillNotDraw(false)
        clipChildren = false
    }

    /** Va antes que nada: lo usan los cambios de estado. */
    private val lightClock = LightClock()
    var model: HomeModel? = null
        set(value) {
            cancelDrag(); resizing = null; field = value
            // La carpeta abierta sigue abierta tras recargar: se busca la misma en lo nuevo.
            openFolder?.let { f -> value?.folders()?.firstOrNull { it.name == f.name && it.page == f.page && it.col == f.col && it.row == f.row }?.let { openFolder = it; panelPos.clear() } }
            // Si el modelo recarga en segundo plano con una app abierta, re-enlazar la referencia para que siga ocultándose al volver.
            fun rebind(a: AppInfo?): AppInfo? {
                val key = a?.key ?: return null; val m = value ?: return a
                return m.dock.firstOrNull { it.key == key }
                    ?: m.items.firstNotNullOfOrNull { when (it) { is AppItem -> if (it.app.key == key) it.app else null; is FolderItem -> it.apps.firstOrNull { c -> c.key == key }; else -> null } }
                    ?: m.allApps.firstOrNull { it.key == key } ?: a
            }
            launchApp = rebind(launchApp)?.also { launchIcon = it.icon }
            asideApp = rebind(asideApp)
            anim.clear(); filling = filling?.onto(value)
            miniSheets.clear(); prepareSheets(); clampScroll(); sceneRev++; invalidate()
        }
    var dark = false
    var insetTop = 0
    var insetBottom = 0
    var paused = false
        set(v) { field = v; lightClock.skip(); if (!v) lightClock.stir() }
    /** 0..1: cuánto tapa el cajón. El escritorio se aleja y se desenfoca, sin volver a grabarse. */
    var drawerAmt = 0f
        set(v) {
            if (field == v) return
            if ((v > 0f) != (field > 0f)) {
                lightClock.skip(); lightClock.stir(); removeCallbacks(idleTick)
                // Con el cajón delante, el lector de pantalla no debe seguir leyendo el escritorio.
                importantForAccessibility = if (v > 0f && reader.live) IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS else IMPORTANT_FOR_ACCESSIBILITY_AUTO
            }
            field = v
            invalidate()
        }
    private val covered: Boolean get() = drawerAmt > 0f
    /** Latido en reposo. */
    private val idleTick = object : Runnable {
        override fun run() {
            if (paused || covered) return
            invalidate()
        }
    }
    /** Ritmo de la luz al inclinar: al paso de la pantalla, sin pasar de 60 cuadros por segundo. */
    private val tiltTick = object : Runnable {
        override fun run() {
            if (paused || covered) return
            // Con el reloj de la pantalla, no con el del final del dibujo: ese se comía un refresco de cada dos.
            if (android.view.animation.AnimationUtils.currentAnimationTimeMillis() - lastFrameMs < 11L) postOnAnimation(this) else invalidate()
        }
    }
    private var drawnMinute = -1L
    init { tilt.onWake = { if (!paused && !covered && !saver && !underWindow && isShown) invalidate() } }
    /** Arrastrando o cambiando de tamaño: no conviene sustituir el modelo ahora. */
    val isEditing: Boolean get() = isDragging || resizing != null || panelApp != null
    /** Clima actual para la línea de fecha (null = solo fecha). */
    var weather: Weather.Now? = null
        set(v) { field = v; sceneRev++ }
    /** Foto de fondo (null = luz inmersiva animada). */
    var photo: android.graphics.Bitmap? = null
        set(v) { field = v; photoLight = if (v == null) 0f else Wallpaper.lightness(v); WidgetTint.photo(context, v); sceneRev++; invalidate() }
    private var photoLight = 0f
    /**
     * Texto sobre el fondo: blanco con sombra, también en tema claro. Solo es oscuro si el fondo
     * es casi blanco y no se leería.
     */
    /** La imagen de fondo es un fondo de cristal: ya viene hecho para el tono claro u oscuro. */
    var made = false
    /** La foto es más ancha que la pantalla y se recorre al cambiar de página. */
    var roam = false
    val darkInk: Boolean get() = !dark && (if (photo == null) Palettes.lightness(palette) > 0.76f else photoLight > (if (made) 0.68f else 0.74f))
    private val photoRect = RectF()
    /** La foto del fondo sin desenfocar, para el reloj de cristal claro. */
    private var sharpOf: android.graphics.Bitmap? = null
    private var sharpShader: android.graphics.BitmapShader? = null
    private val sharpAt = android.graphics.Matrix()
    private var widgetSharp: Shader? = null
    private var widgetVeil = 0f
    private var clockRev = -1
    /** Paleta de la luz inmersiva (índice en [Palettes.all]). */
    var palette = 0

    private val d = resources.displayMetrics.density

    // Ajustes
    private var cols = 4
    private var rows = 6
    private var showLabels = true
    private var showFolderLabels = true
    private var showClock = true
    private var blurDp = 16f
    private var refractDp = 14f
    private var tint = 0.14f
    private var ownSaver = false
    /** El ahorro de Hwalux o el del teléfono: la luz no se mueve ni sigue la inclinación. */
    val saver: Boolean get() = ownSaver || PowerSave.on
    /** Otra ventana encima que no lo tapa del todo (una flotante, la pantalla dividida, el panel de avisos): la luz se queda quieta y la GPU es para ella. */
    var underWindow = false
        set(v) { if (field == v) return; field = v; if (!v) { lightClock.stir(); invalidate() } }
    private var dockGlass = true
    private var dockStyle = 0
    private var widgetGlass = true
    var iconPx = (54 * d).roundToInt()
        private set
    /** Tamaño al que se cargan los bitmaps (el máximo del ajuste). */
    val loadIconPx = (64 * d).roundToInt()

    fun applySettings(s: HomeSettings) {
        cols = s.cols; rows = s.rows
        iconPx = (s.iconDp * d).roundToInt()
        showLabels = s.labels; showFolderLabels = s.folderLabels; showClock = s.clock
        blurDp = s.blurDp.toFloat(); refractDp = s.refractDp.toFloat(); tint = s.tintPct / 100f
        ownSaver = s.saver; holdMs = s.holdMs
        dockGlass = s.dockGlass; dockStyle = s.dockStyle
        widgetGlass = s.widgetGlass
        clampScroll(); sceneRev++
        invalidate()
    }

    private val clockRows: Int get() = if (showClock) 2 else 0
    val gridSpec: GridSpec get() = GridSpec(cols, rows, clockRows)

    // Reloj de la luz: solo avanza mientras el escritorio se dibuja, así no da un salto al
    // reanudar después de una pausa.
    private var lightTime = 0f

    // Render
    private val light = RuntimeShader(Shaders.LIGHT)
    private val bgPaint = Paint().apply { shader = light }
    private val bgNode = RenderNode("hg-bg")
    /** Contenido del escritorio sin el fondo: cristal, reloj, iconos y dock. */
    private val contentNode = RenderNode("hg-content")
    /** Cristal del escritorio, por tipo (GlassMaterial.MANY, ONE, GRID). Se pinta directo, sin capas. */
    // Uno por clase: MANY, ONE, GRID y TWO (el índice es la clase).
    private val sceneGlass = Array(4) { k -> GlassMaterial(k) }
    private val glassPaint = Paint()
    private val softBackdrop = SoftBackdrop()
    /** Carpetas normales quietas de cada página visible: filas de bits (ver GLASS_GRID). */
    private val glassGrids = HashMap<Int, IntArray>()
    private val glassRects = ArrayList<RectF>()
    private val glassPages = ArrayList<Int>()
    private val glassRadii = ArrayList<Float>()
    /** Con capa propia solo si algo se anima encima (ver [composeScene]); al pasar páginas sobra. */
    private val pageNode = RenderNode("hg-page")
    private val panelNode = RenderNode("hg-panel")
    private val panelGlass = GlassMaterial(GlassMaterial.TWO)

    private val labelPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE; textSize = 12f * d; textAlign = Paint.Align.CENTER
        setShadowLayer(3f * d, 0f, 0.5f * d, 0x80000000.toInt())
    }
    /**
     * Los nombres: blancos con su sombra o, sobre un fondo casi blanco, en tinta oscura. Ahí la sombra no basta: para que el blanco se
     * lea tendría que ser tan fuerte que ensucia la letra.
     */
    private var labelsDark = false
    private var labelsOf = 0L
    private fun inkLabels() {
        val now = ((palette * 1000L + (Palettes.level * 100).toInt()) * 4L + (if (dark) 2L else 0L) + (if (made) 1L else 0L)) * 1000L + (if (photo == null) 999L else (photoLight * 900).toLong())
        if (now == labelsOf) return
        labelsOf = now
        val on = darkInk; if (on == labelsDark) return
        labelsDark = on
        val ink = if (on) 0xFF1B1F2E.toInt() else Color.WHITE
        // La luz de alrededor de la letra oscura es apenas un halo, para cuando cae sobre una mancha más viva.
        if (on) { labelPaint.setShadowLayer(3f * d, 0f, 0f, 0x73FFFFFF); titlePaint.setShadowLayer(4f * d, 0f, 0f, 0x73FFFFFF); morePaint.setShadowLayer(3f * d, 0f, 0f, 0x50FFFFFF) }
        else { labelPaint.setShadowLayer(3f * d, 0f, 0.5f * d, 0x80000000.toInt()); titlePaint.setShadowLayer(4f * d, 0f, 1f * d, 0x80000000.toInt()); morePaint.setShadowLayer(3f * d, 0f, 0.5f * d, 0x50000000) }
        labelPaint.color = ink; titlePaint.color = ink; morePaint.color = ink
        sceneRev++
    }
    private val clockFace = ClockFace(context, d) { sceneRev++; invalidate() }
    private val titlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE; typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        textSize = 22f * d; textAlign = Paint.Align.CENTER
        setShadowLayer(4f * d, 0f, 1f * d, 0x80000000.toInt())
    }
    private val bmpPaint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val dimPaint = Paint()
    private val morePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; setShadowLayer(3f * d, 0f, 0.5f * d, 0x50000000) }
    private val fallbackPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = 2f * d; color = 0xCCFFFFFF.toInt()
    }
    private val dashPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = 1.2f * d; color = 0x66FFFFFF
    }
    private val handlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
    private val mergeFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x40FFFFFF }
    private val targetFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x22FFFFFF }

    // Geometría
    private val marginX = 14f * d
    private var cellW = 0f
    private var cellH = 0f
    private var gridTop = 0f
    private var gridBottom = 0f
    private val dockRect = RectF()
    private val clockRect = RectF()

    // Posiciones animadas: cuadrícula en coordenadas de contenido, dock en pantalla.
    private val anim = IdentityHashMap<Any, RectF>()
    private var settling = false
    /** Algún icono sigue viajando a su celda. */
    private var rectsSettling = false

    // Paginación
    /** En píxeles enteros, como cualquier lista: con fracciones la GPU rehacía los textos de iconos y widgets en cada cuadro. */
    private var scrollX0 = 0f
        set(v) { field = v.roundToInt().toFloat() }
    private val scrollAnim = Spring { v -> scrollX0 = v; invalidate() }

    // Carpeta abierta: geometría con resorte y desvanecido por separado.
    private var openFolder: FolderItem? = null
    private var folderGeo = 0f
    private var folderFade = 0f
    /** Cuánto se ve el cristal del panel. Al cerrar no se apaga: llega entero al icono y se confunde con él. */
    private var folderSolid = 0f
    /** Cuánto se parece ya el cristal del panel al del icono de la carpeta. */
    private var folderAsIcon = 0f
    /** Al final del cierre el cristal del icono lo dibuja el panel, unido al suyo: con los dos a la vez se veía una estela. */
    private val folderTakes: Boolean get() = folderCloseT >= 0f && folderGeo <= FOLDER_TAKE
    private val FOLDER_TAKE = 0.25f
    /** Escritorio completo (página y widgets): lo que se aleja y desenfoca detrás de algo. */
    private val sceneNode = RenderNode("hg-scene")
    /** El escritorio nítido mientras se funde con el desenfocado. La transparencia va aquí y no en
     *  [sceneNode]: la copia desenfocada sale de él y se quedaría transparente también. */
    private val sceneFade = RenderNode("hg-scene-fade")
    private val sceneSoft = SoftCopy("hg-scene-soft")
    private val bgSoft = SoftCopy("hg-bg-soft")
    private val panelSoft = SoftCopy("hg-panel-soft")
    private val menuSoft = SoftCopy("hg-menu-soft")
    // Cristal del buscador del cajón: se pinta aquí porque refracta el escritorio.
    /** Coloca el rectángulo del buscador; false si no se ve. */
    var searchGlass: ((RectF) -> Boolean)? = null
    private val searchRect = RectF()
    private val searchNode = RenderNode("hg-search")
    private val searchSoft = SoftCopy("hg-search-soft")
    private val searchMaterial = GlassMaterial(GlassMaterial.ONE)
    private val searchBehind = RenderNode("hg-search-behind")
    private var searchBehindStale = true
    private val lightNode = RenderNode("hg-light").apply { setUseCompositingLayer(true, null) }
    /** 0..1: cuánto se aleja el escritorio detrás de una carpeta abierta. */
    private var depthAmt = 0f
    private val depth: Float get() = if (openFolder != null) depthAmt else 0f
    /** Sube con cada cambio del contenido del escritorio que no se ve en la firma del cuadro. */
    private var sceneRev = 0
    private var sceneKey: Array<Any?> = emptyArray()
    /** El escritorio se volvió a grabar en este cuadro. */
    private var sceneFresh = true
    private var sceneNodeStale = true
    /** Cuadros de 60 Hz transcurridos desde el anterior: las transiciones duran igual a 60 y a 120 Hz. */
    private var frames60 = 1f
    private var lastFrameMs = 0L
    private fun ease(k: Float) = 1f - Math.pow((1f - k).toDouble(), frames60.toDouble()).toFloat()

    private var folderAnim: ValueAnimator? = null
    private val folderFrom = RectF()
    private val panelRect = RectF()
    /** Llega con impulso, se pasa un 5 % y se asienta: un muelle amortiguado, en tanto por uno de su duración. */
    private val openSpring = android.view.animation.Interpolator { t ->
        val w = 9.1f; val z = 0.68f; val b = w * 0.733f
        1f - exp(-z * w * t) * (kotlin.math.cos(b * t) + z * w / b * kotlin.math.sin(b * t))
    }
    /** Multiplicador de duración de las animaciones (ajuste Velocidad). */
    var animScale = 0.75f
    private fun dur(ms: Int): Long = (ms * animScale).toLong()
    /** Vuelve al icono y llega todavía con algo de velocidad, que se gasta en el rebote. */
    private val closeEase = PathInterpolator(0.32f, 0f, 0.5f, 0.93f)
    private val fadeOut = PathInterpolator(0.4f, 0f, 0.6f, 1f)

    // Toque
    private val slop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()
    private var downX = 0f
    private var downY = 0f
    private var dragH = false
    /** El panel de widgets está encendido: ver [SidePanel]. */
    var hasSide = false
    /** El dedo lo está sacando. */
    private var dragSide = false
    private var dragV = false
    /** El deslizamiento vertical empezó hacia abajo. */
    private var dragDown = false
    /** Hacia dónde se desliza para abrir el cajón. Si no es hacia abajo, ahí se abren los avisos. */
    var drawerUp = true
    var drawerDown = false
    /** Hay cajón de apps. */
    var hasDrawer = false
    private var moved = false
    private var longFired = false
    private var touching = false
    private var widgetTouch = false
    private var lastInteraction = 0L
    private var velocity: VelocityTracker? = null
    private var longDue = 0L
    private val longPress: Runnable = Runnable {
        // Si la pantalla se atascó, el dedo pudo moverse o soltarse y aún no lo sabemos: antes de
        // darlo por pulsación larga se deja pasar lo que esté en espera.
        if (SystemClock.uptimeMillis() - longDue > 48) armLongPress(32) else onLongPress()
    }
    private fun armLongPress(delay: Long) {
        removeCallbacks(longPress)
        longDue = SystemClock.uptimeMillis() + delay
        postDelayed(longPress, delay)
    }
    private var pageAtDown = 0
    private var scrollAtDown = 0f
    private var folderScrollAtDown = 0f
    /** Donde empezó de verdad el deslizamiento (tras el umbral): así no da un salto al arrancar. */
    private var dragFromX = 0f
    private var dragFromY = 0f
    /** El dedo paró una página en movimiento: al soltar se coloca, no abre nada. */
    private var caught = false
    /** Con el dedo parado este tiempo sobre un icono, tirar hacia arriba lo levanta. */
    private val HELD_MS = 200L
    /** Un toque más largo que esto ya no cuenta para el doble toque. */
    private val TAP_MS = 250L
    /** Con el dedo parado este tiempo, moverlo en cualquier dirección ya lo arrastra, aunque el menú aún no haya salido. */
    private val LIFT_MS = 380L
    /** Lo que tarda en salir el menú (ajuste «Mantener presionado»). */
    private var holdMs = 700L
    private var downAt = 0L
    private var longHit: Hit? = null

    // Arrastre
    private sealed class Source
    private class FromGrid(val page: Int, val col: Int, val row: Int) : Source()
    private class FromDock(val index: Int) : Source()
    private class FromFolder(val folder: FolderItem, val index: Int) : Source()
    private object FromDrawer : Source()

    private var drag: HomeItem? = null
    private var dragSource: Source? = null
    private var dragX = 0f
    private var dragY = 0f
    private var dragOffX = 0f
    private var dragOffY = 0f
    private var dragW = 0f
    private var dragHt = 0f
    private var hoverDock = -1
    private var hoverMerge: HomeItem? = null
    private var hoverPage = -1
    private var hoverCol = 0
    private var hoverRow = 0
    private var edgeSince = 0L
    private var glow = 0f
    private var glowX = 0f
    private var glowY = 0f
    private var touchX = 0f
    private var touchY = 0f

    private val isDragging: Boolean get() = drag != null

    // Redimensionar un widget o una carpeta
    private var resizing: HomeItem? = null
    private var resizeEdge = -1
    /** Dónde estaba todo al agarrar el tirador. */
    private var resizeBase: IdentityHashMap<HomeItem, Reorder.Cell>? = null

    // Vistas de widgets (hijas de esta vista).
    private val widgetViews = HashMap<Int, View>()
    private val widgetItems = HashMap<Int, WidgetItem>()
    private val widgetSizes = HashMap<Int, Long>()

    // Vuelta al escritorio: el escritorio se acerca desde el icono de la app.
    private var returnProgress = 1f

    // Apertura dibujada por el launcher: el icono crece a pantalla completa con el
    // color de la app; al volver se encoge de nuevo hasta el icono.
    private var launchProgress = -1f
        set(v) { field = v; if (v < 0f) launchWidget = -1 }
    private var launchAnim: Timeline? = null
    private val launchFrom = RectF()
    private var launchColor = Color.BLACK
    /** Color del propio icono arriba y abajo: con él se rellena la ventana mientras es pequeña. */
    private var iconTop = Color.WHITE
    private var iconBottom = Color.WHITE
    private var launchIcon: android.graphics.Bitmap? = null
    /** App que se está abriendo/cerrando: su icono real se oculta mientras dura la animación. */
    private var launchApp: AppInfo? = null
    private val launchPaint = Paint(Paint.ANTI_ALIAS_FLAG)

    private fun averageColor(b: android.graphics.Bitmap): Int {
        val px = android.graphics.Bitmap.createScaledBitmap(b, 1, 1, true).getPixel(0, 0)
        val a = Color.alpha(px) / 255f
        // Mezcla con blanco lo transparente para no quedar oscuro.
        val r = (Color.red(px) * a + 255 * (1 - a)).toInt()
        val g = (Color.green(px) * a + 255 * (1 - a)).toInt()
        val bl = (Color.blue(px) * a + 255 * (1 - a)).toInt()
        return Color.rgb(r, g, bl)
    }

    /** Color del fondo del icono arriba y abajo: el más corriente (mediana) cerca de cada borde, sin contar el
     *  filo, que suele llevar brillo o sombra. Lo transparente cuenta como placa clara. */
    /** Margen transparente del icono hasta su placa, como parte de su lado: el fondo de la ventana acaba justo ahí. */
    private var iconMargin = 0f
    private fun readMargin(b: android.graphics.Bitmap): Float = try {
        var x = 0; val y = b.height / 2; val top = b.width / 5
        while (x < top && Color.alpha(b.getPixel(x, y)) < 230) x++
        if (x >= top) 0f else x.toFloat() / b.width
    } catch (_: Throwable) { 0f }

    private fun readIconColors(b: android.graphics.Bitmap) {
        iconMargin = readMargin(b)
        fun body(y: Float, step: Float): Int {
            val all = ArrayList<Int>(27)
            for (j in 0..2) for (i in 0..8) {
                val c = b.getPixel((b.width * (0.22f + 0.07f * i)).toInt(), (b.height * (y + step * j)).toInt())
                val a = Color.alpha(c) / 255f
                all.add(Color.rgb((Color.red(c) * a + 247 * (1f - a)).toInt(), (Color.green(c) * a + 247 * (1f - a)).toInt(), (Color.blue(c) * a + 249 * (1f - a)).toInt()))
            }
            all.sortBy { Color.luminance(it) }
            return all[all.size / 2]
        }
        try { iconTop = body(0.07f, 0.03f); iconBottom = body(0.93f, -0.03f) } catch (_: Throwable) { iconTop = launchColor; iconBottom = launchColor }
    }

    /** [bgColor]: fondo real de la app (su splash o windowBackground); si no se sabe, el del icono. [soft]: ya está cargando debajo, sin prisa. */
    fun playLaunch(app: AppInfo, from: RectF, bgColor: Int?, fromDrawer: Boolean, soft: Boolean, last: android.graphics.Bitmap?, onOpen: Runnable) {
        launchFrom.set(from)
        launchIn = if (fromDrawer) IN_DRAWER else tappedIn; tappedIn = IN_PLACE
        launchScroll = scrollOf(launchIn)
        launchColor = bgColor ?: averageColor(app.icon)
        launchIcon = app.icon
        readIconColors(app.icon)
        launchApp = app; launchPkg = app.component.packageName; launchFade = false; launchWidget = -1
        Relay.opened(app.component)
        fromWidget.remove(app.component.packageName) // ahora se abrió desde su icono
        grow = last; bare = false
        open(onOpen, soft)
    }

    /** Esquinas de la pantalla, como parte de su ancho, y cuánto se alargan las animaciones: para quien mueva la ventana de verdad. */
    val fullCorner: Float get() = (if (screenRadius > 0) screenRadius.toFloat() else 40f * d) / max(width, 1)
    val pace: Float get() = speed

    /** Por dónde va la apertura en cada cuadro, en segundos: la ventana de verdad se mueve con este reloj y no con el suyo. */
    var onOpenStep: ((Float) -> Unit)? = null
    private fun open(onOpen: Runnable, soft: Boolean = false) {
        softOpen = soft
        val whole = if (soft) SOFT_S else OPEN_S
        closeAnim?.cancel(); closing = false; returnProgress = 1f; homeScale = 1f
        launchAnim?.cancel()
        opening = true
        var done = false
        val a = Timeline { t, end ->
            stepOpen(t); onOpenStep?.invoke(t)
            invalidate(); onWindowFrame?.invoke()
            // Una app que ya estaba en memoria nos tapa enseguida: se pide de modo que aparezca
            // justo cuando la ventana llena la pantalla, ni antes (se cortaría) ni después.
            if (!done && (whole - t) * speed <= COVER_S) { done = true; post(onOpen) }
            // Ya está la app de verdad: su imagen ocupa memoria y no hace falta.
            if (end && grow != null) { grow = null; dropPicture() }
        }
        held = false; forgetShot(); fromFull()
        stepOpen(0f)
        launchAnim = a
        a.gentle = true
        a.start(whole, speed)
    }

    // ---------------- Apps abiertas desde un widget ----------------

    /** Widget del que sale la ventana (o al que vuelve), en vez de un icono; -1 si no hay. */
    private var launchWidget = -1
    /** App de la ventana; null si se abrió desde un widget y aún no se sabe cuál es. */
    private var launchPkg: String? = null
    /** Esquinas de la ventana en su sitio, como parte de su ancho. */
    private var launchCorner = 0.24f
    /** El contenido del widget, que crece con la ventana mientras se funde con la app. */
    private val widgetNode = RenderNode("ventana de un widget")

    private var tapId = -1
    private var tapAt = 0L
    /** El widget tocado hace un momento, o -1. */
    fun tappedWidget(within: Long): Int = if (tapId >= 0 && widgetViews.containsKey(tapId) && SystemClock.uptimeMillis() - tapAt <= within) tapId else -1

    /** Como [playLaunch], desde el widget [id]; [pkg], la app que se espera. */
    fun playWidget(id: Int, pkg: String?, bgColor: Int, soft: Boolean, onOpen: Runnable) {
        settleStack(id); Relay.opened(null)
        launchApp = null; launchIcon = null; launchPkg = pkg; launchColor = bgColor; iconTop = bgColor; iconBottom = bgColor; launchFade = false
        launchWidget = id; grow = null
        if (pkg != null) fromWidget[pkg] = id
        // Sin sitio del que salir (ya no está a la vista), se abre sin más; con [soft] de la app ya se encarga el escenario.
        if (!placeWidget()) { launchWidget = -1; onOpen.run(); onWindowFrame?.invoke(); return }
        open(onOpen, soft)
    }

    /** Una app ya nos tapa y la abrió el widget [id] por su cuenta: al cerrarse volverá a él. */
    fun openedFrom(id: Int, bgColor: Int) {
        settleStack(id); Relay.opened(null)
        launchApp = null; launchIcon = null; launchPkg = null; launchColor = bgColor; iconTop = bgColor; iconBottom = bgColor; launchFade = false
        launchWidget = id
        if (!placeWidget()) { launchWidget = -1; return }
        closeAnim?.cancel(); closing = false; returnProgress = 1f
        fillScreen()
    }

    /** Se ve la app [pkg]: si la abrió un widget, la ventana es suya. */
    fun appInFront(pkg: String) { if (launchWidget >= 0 && launchPkg == null) { launchPkg = pkg; fromWidget[pkg] = launchWidget } }

    /** La app [pkg] se abrió la última vez desde el widget de este id: al cerrarla vuelve a él aunque se perdiera la pista. */
    private val fromWidget: HashMap<String, Int> get() = WIDGET_OF
    /** La carpeta en la que acaba de entrar la ventana: al llegar da un pequeño rebote. */
    private var intoFolder: FolderItem? = null

    /** Un widget del panel de la izquierda: su vista y su sitio en la pantalla. */
    var sideWidget: ((Int, RectF) -> View?)? = null
    var sideCorner: ((Int) -> Float)? = null
    /** El widget cuyo contenido va ahora en la ventana de una app, o -1. */
    val windowWidget: Int get() = if (launchProgress >= 0f) launchWidget else -1

    /** Un widget del panel: con el mismo aspecto y el mismo fondo que tendría aquí. */
    fun dressAside(v: SafeWidgetView, k: Float, corner: Float, square: Boolean, x: Float, y: Float) {
        v.contentScale = k; v.onDark = dark || photo != null && photoLight < 0.45f; v.whiteText = !darkInk
        v.corner = corner; v.edgeToEdge = square && !widgetGlass
        (v.live as? ClockView)?.look(dark, weather)
        widgetSoft?.let { v.live?.feed(it, x, y, 0f, 0f, corner, widgetSharp, widgetVeil) }
    }
    fun glassAside(v: View): Boolean = v is SafeWidgetView && !v.bare && (widgetGlass || v.needsGlass)
    private var widgetSoft: Shader? = null

    /** Sitio y contenido del widget de la ventana; false si ya no está a la vista. */
    private fun placeWidget(): Boolean {
        val beside = sideWidget?.invoke(launchWidget, launchFrom)
        val v: View
        val corner: Float
        if (beside != null) {
            // Está en el panel de la izquierda: la ventana va por encima de él, como con el cajón.
            v = beside; corner = sideCorner?.invoke(launchWidget) ?: (22f * d)
            launchIn = IN_DRAWER; launchScroll = 0f
        } else {
            val w = widgetItems[launchWidget] ?: return false
            v = widgetViews[launchWidget] ?: return false
            if (w.widgetId != launchWidget || w.page != currentPage || v.width <= 1 || v.height <= 1) return false
            targetRect(w, launchFrom)
            corner = radiusOf(w, launchFrom)
            launchFrom.offset(-scrollX0, 0f)
            launchIn = IN_PAGE; launchScroll = scrollX0
        }
        launchCorner = corner / max(launchFrom.width(), 1f)
        // Sus propias vistas, no una foto: nítido a cualquier tamaño y sin esperar a la GPU.
        widgetNode.setPosition(0, 0, v.width, v.height)
        widgetNode.setOutline(android.graphics.Outline().apply { setRoundRect(0, 0, v.width, v.height, corner / max(v.scaleX, 0.1f)) })
        widgetNode.clipToOutline = true
        widgetNode.setRenderEffect((v as? SafeWidgetView)?.ink)
        val c = widgetNode.beginRecording(v.width, v.height)
        try { v.draw(c) } catch (_: Throwable) { } finally { widgetNode.endRecording() } // código ajeno: sin contenido, pero se abre igual
        return true
    }

    private fun drawWidgetWindow(c: Canvas, r: RectF, all: Float) {
        // 0 = en su sitio, 1 = pantalla completa. En su sitio es el propio widget sobre su cristal.
        val q = (1f - closeMove).coerceIn(0f, 1f)
        fun ramp(from: Float, to: Float): Float { val x = ((q - from) / (to - from)).coerceIn(0f, 1f); return x * x * (3f - 2f * x) }
        val back = ramp(0f, 0.22f) * all
        if (back > 0f) {
            val pic = shot
            if (pic != null) { launchPaint.color = Color.BLACK; launchPaint.shader = pictureIn(pic, r) } else launchPaint.color = launchColor
            launchPaint.alpha = (255 * back).toInt()
            c.drawRoundRect(r, closeRadius, closeRadius, launchPaint)
            launchPaint.shader = null
        }
        val seen = (1f - ramp(0.06f, if (shot != null) 0.34f else 0.5f)) * all
        if (seen <= 0f || !widgetNode.hasDisplayList()) return
        val s = r.width() / max(widgetNode.width, 1)
        widgetNode.alpha = seen
        c.save()
        c.translate(r.centerX() - widgetNode.width * s / 2f, r.centerY() - widgetNode.height * s / 2f)
        c.scale(s, s)
        c.drawRenderNode(widgetNode)
        c.restore()
    }

    // Algo se abrió sin taparnos (un aviso, una ventana pequeña): el color de la app no puede quedarse detrás.
    private var asideApp: AppInfo? = null
    private var asideWidget = -1
    fun stepAside() {
        if (launchProgress < 0f || held) return
        asideApp = launchApp; asideWidget = launchWidget
        playReturn()
    }
    /** Al final sí nos tapó: todo como si la ventana siguiera llenando la pantalla. */
    fun stepBack() {
        closeAnim?.cancel(); closing = false; returnProgress = 1f
        launchApp = asideApp; launchWidget = asideWidget
        if (launchApp == null && !placeWidget()) { launchWidget = -1; homeScale = 1f; return }
        fillScreen()
    }
    private fun fillScreen() {
        held = false; forgetShot(); fromFull()
        opening = true; homeScale = 0.88f
        poseWindow(0f, 0f); launchProgress = 1f
        invalidate(); onWindowFrame?.invoke()
    }

    /** Toda la apertura, en segundos a velocidad normal. */
    private val OPEN_S = 0.30f
    /** Lo mismo cuando la app ya carga debajo del escenario: crecer con más calma no la retrasa. */
    private val SOFT_S = 0.42f
    private var softOpen = false
    /** Lo que tarda en taparnos, como poco, una app desde que se pide (medido: 45-50 ms). */
    private val COVER_S = 0.042f
    /** Se está abriendo una app o ya llena la pantalla (hasta que se vuelve de ella). */
    private var opening = false
    val isLaunching: Boolean get() = launchAnim?.isRunning == true
    /** Cada cuadro de la ventana que se abre o se cierra, y al terminar. */
    var onWindowFrame: (() -> Unit)? = null
    /** Se ve la ventana de una app, abriéndose, cerrándose o llenando la pantalla. */
    val windowShown: Boolean get() = launchProgress >= 0f
    /** Una ventana parada: con el escritorio delante y sin nada abriéndose, lo tapa todo. */
    val windowStill: Boolean get() = !floating && windowShown && launchAnim?.isRunning != true && closeAnim?.isRunning != true
    fun windowState() = "held=$held opening=$opening closing=$closing p=$launchProgress in=$launchIn widget=$launchWidget drawer=$drawerAmt"
    val windowPkg: String? get() = launchPkg
    val windowApp: AppInfo? get() = launchApp
    /** Sitio de una app en el cajón tal como está ahora; false si no se ve. */
    var drawerIcon: ((AppInfo, RectF, Boolean) -> Boolean)? = null
    /** Lo que se ve de la lista del cajón. */
    var drawerList: ((RectF) -> Unit)? = null

    /** La apertura del launcher de EMUI: un solo muelle lleva a la vez la posición, el tamaño, el alto
     *  y las esquinas, así que cada borde va recto a su sitio; el escritorio se aleja con él. */
    private fun stepOpen(t: Float) {
        val w = width.toFloat(); val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        // Ajustado para llegar exactamente a su sitio al acabar.
        val p = (if (softOpen) Motion.spring(t, 0.38f, 1.06f) / Motion.spring(SOFT_S, 0.38f, 1.06f)
            else Motion.spring(t, 0.2733f, 1.157f) / Motion.spring(OPEN_S, 0.2733f, 1.157f)).coerceIn(0f, 1f)
        // Creciendo su imagen, la ventana acaba de llenar la pantalla un poco antes: solo entonces se funde con la app de verdad. A medio
        // llegar no coincidían y cada texto se veía dos veces.
        val x = if (growing) ((p - 0.8f) / 0.17f).coerceIn(0f, 1f) else 0f
        val q = p + (1f - p) * x * x * (3f - 2f * x)
        homeScale = lerp(1f, 0.88f, q)
        poseWindow(1f - q, 1f - q)
        launchProgress = p
    }

    /**
     * Con la app ya cargando debajo del escenario: sitio de la ventana que crece ([out]) y cuánto la deja ver. Si aún no ha llegado,
     * debajo está este mismo escritorio dibujando lo mismo: no se nota.
     */
    fun windowHole(out: RectF): Float {
        if (!opening || launchProgress < 0f) return 0f
        out.set(closeRect); out.offset((launchScroll - scrollOf(launchIn)) * closeMove, 0f)
        // Con su imagen creciendo, por aquí solo se ve la barra de estado.
        return if (growing) between(0.52f, 0.78f) else between(HOLE_FROM, HOLE_TO)
    }
    /**
     * Cuánto se ha fundido ya lo que rodea a la ventana. Al final esta avanza muy despacio y su borde cruzaba la hora y la batería, blancas
     * por encima y del color de la app por debajo: parecía un temblor. Se funde justo antes de llegar ahí y no antes: con la ventana
     * aún al 80 %, la app llenaba la pantalla de golpe.
     */
    fun windowGone(): Float = if (!opening || launchProgress < 0f) 0f else if (growing) between(0.97f, 0.994f) else between(GONE_FROM, GONE_TO)
    private fun between(from: Float, to: Float): Float { val x = ((launchProgress - from) / (to - from)).coerceIn(0f, 1f); return x * x * (3f - 2f * x) }
    val windowRadius: Float get() = closeRadius
    fun behindBar() = "${openFolder != null} $scrollX0 $dark $palette ${System.identityHashCode(photo)}"
    // Lo que se ve es la app a su tamaño, quieta: con la ventana aún a medias salía cortada por los lados y parecía que se desplazaba.
    // Hasta que casi llena la pantalla crece el color de la app.
    private val HOLE_FROM = 0.86f
    private val HOLE_TO = 0.955f
    private val GONE_FROM = 0.93f
    private val GONE_TO = 0.988f

    fun cancelLaunch() {
        closeAnim?.cancel(); closing = false; returnProgress = 1f; homeScale = 1f; opening = false
        launchAnim?.cancel(); launchProgress = -1f; launchApp = null; invalidate(); onWindowFrame?.invoke()
    }

    /** Con el cajón abierto la ventana crece y vuelve por encima de él: la dibuja el cajón. */
    /**
     * Se abre el cajón mientras una app aún vuelve al escritorio: su icono ya está en su sitio, detrás y desenfocado con lo demás, y la
     * ventana se quita enseguida. Seguía dibujándose nítida hasta el final del muelle, flotando sobre el cajón.
     */
    private val yielding: Boolean get() = closing && launchIn != IN_DRAWER && drawerAmt > 0f
    private val launchOverDrawer: Boolean get() = (opening || closing) && launchIn == IN_DRAWER && drawerAmt > 0f
    fun drawLaunchOverDrawer(c: Canvas) {
        if (!launchOverDrawer || launchProgress < 0f || apart) return
        val app = launchApp
        val list = drawerList
        if (!closing || launchFade || app == null || list == null || !drawerMoved || drawerIcon?.invoke(app, drawerRect, true) != true) { drawWindow(c); return }
        // Con la lista en marcha, el icono es parte de ella: se mueve lo que haya avanzado en este mismo cuadro y se esconde
        // por sus bordes, sin pasar por encima del buscador. El recorte se cierra a medida que la ventana llega.
        val p = closeMove.coerceIn(0f, 1f)
        val dy = (drawerRect.centerY() - launchFrom.centerY()) * p
        list(drawerRect)
        c.save()
        c.clipRect(0f, lerp(0f, drawerRect.top, p), width.toFloat(), lerp(height.toFloat(), drawerRect.bottom, p))
        c.translate(0f, dy)
        drawWindow(c)
        c.restore()
    }

    // Dónde vive el icono que se abrió: si su página se mueve mientras vuelve, va con ella.
    private val IN_PLACE = 0
    private val IN_PAGE = 1
    private val IN_FOLDER = 2
    private val IN_DRAWER = 3
    /** Su icono no está a la vista: la ventana se desvanece al cerrarse en vez de ir hasta él. */
    private var launchFade = false

    /** La app de la entrada [old] cambió de icono, quizá estando abierta: su ventana vuelve al de ahora. */
    fun swapped(old: String, app: AppInfo) { if (launchApp?.key == old) { launchApp = app; launchIcon = app.icon } }

    /**
     * Donde se ve ahora el icono de una app abierta desde el cajón: el dock o la página actual,
     * suelto o dentro de una carpeta. El cajón ya está cerrado, así que su sitio de allí no vale.
     */
    private fun findReturnPlace() {
        val app = launchApp
        val r = RectF()
        val m = model
        var found: AppInfo? = null
        launchWidget = -1
        intoFolder = null
        val pkg0 = launchPkg ?: app?.component?.packageName
        val wid = pkg0?.let { fromWidget[it] }
        if (wid != null) {
            launchWidget = wid
            if (placeWidget()) { launchFade = false; launchApp = null; launchPkg = pkg0; return }
            launchWidget = -1
        }
        if (m != null && app != null) {
            val i = m.dock.indexOfFirst { it.key == app.key }
            if (i >= 0) { found = m.dock[i]; dockIcon(i, m.dock.size, r) }
            else for (it in m.items) {
                if (it.page != currentPage) continue
                if (it is AppItem && it.app.key == app.key) { found = it.app; targetRect(it, r); r.offset(-scrollX0, 0f); break }
                if (it !is FolderItem) continue
                val k = it.apps.indexOfFirst { a -> a.key == app.key }
                if (k < 0 || k >= (if (it.big) it.shownApps else 9)) continue
                found = it.apps[k]; miniSlot(it, targetRect(it, RectF()), k, r); r.offset(-scrollX0, 0f); break
            }
        }
        if (found != null) { launchFade = false; launchApp = found; launchIcon = found.icon; launchFrom.set(r); launchIn = if (m != null && found in m.dock) IN_PLACE else IN_PAGE }
        else {
            // Sin icono a la vista, a un widget suyo.
            val pkg = launchPkg
            val w = if (pkg == null) null else m?.items?.firstOrNull { it is WidgetItem && it.page == currentPage && it.provider.packageName == pkg } as? WidgetItem
            if (w != null) { launchWidget = w.widgetId; if (placeWidget()) { launchFade = false; launchApp = null; return }; launchWidget = -1 }
            launchIn = IN_PLACE
            if (app == null || m == null || !fadeTowards(m, app)) fadeInMiddle()
        }
        launchScroll = scrollOf(launchIn)
    }

    /**
     * Su icono existe, pero no se ve desde esta página: la ventana se desvanece yendo hacia él
     * (dentro de su carpeta, hacia la página de al lado, o abajo si solo está en el cajón).
     */
    private fun fadeTowards(m: HomeModel, app: AppInfo): Boolean {
        val it = m.items.firstOrNull { i -> i is AppItem && i.app.key == app.key }
            ?: m.items.firstOrNull { i -> i is FolderItem && i.apps.any { a -> a.key == app.key } }
        if (it == null) { fadeAt(width / 2f, (height - insetBottom - iconPx).toFloat()); return true }
        val r = targetRect(it, RectF())
        if (it is FolderItem && it.page == currentPage) {
            // En su carpeta, sin miniatura a la vista: la ventana entra en ella por el centro y la carpeta rebota al recibirla.
            r.offset(-scrollX0, 0f); val s = r.width() * 0.5f
            launchFade = true; intoFolder = it
            launchFrom.set(r.centerX() - s / 2f, r.centerY() - s / 2f, r.centerX() + s / 2f, r.centerY() + s / 2f)
            return true
        }
        fadeAt((r.centerX() - scrollX0).coerceIn(-iconPx.toFloat(), (width + iconPx).toFloat()), r.centerY())
        return true
    }

    private fun fadeInMiddle() = fadeAt(width / 2f, height / 2f)

    /**
     * Con una carpeta abierta y una app que está en ella, abierta desde donde sea: la ventana vuelve a su icono del panel. Si está en
     * otra página, el panel pasa a esa antes de empezar, con la ventana aún tapándolo todo. Si ya no está en la carpeta, la ventana
     * entra en el panel por su centro y se desvanece.
     */
    private fun aimFolder() {
        val f = openFolder ?: return
        if (launchWidget >= 0 || launchIn == IN_DRAWER) return
        val p = panelLayout(f, RectF())
        val app = launchApp
        val i = if (app == null) -1 else f.apps.indexOfFirst { it.key == app.key }
        if (i >= 0) {
            val at = (i / panelPerPage) * p.width()
            if (abs(at - folderScroll) >= 0.5f || folderScrollAnim.isRunning) { folderScrollAnim.cancel(); panelPos.clear(); folderScroll = at }
            launchApp = f.apps[i]; launchIcon = f.apps[i].icon
            panelIcon(i, p, launchFrom)
            launchIn = IN_FOLDER; launchScroll = folderScroll; launchFade = false
            return
        }
        if (launchIn != IN_FOLDER) return
        val s = iconPx * 0.6f
        launchFrom.set(p.centerX() - s / 2f, p.centerY() - s / 2f, p.centerX() + s / 2f, p.centerY() + s / 2f)
        launchIn = IN_PLACE; launchScroll = 0f; launchFade = true
    }

    private fun logReturn(how: String) = android.util.Log.i("Hwalux", "vuelta $how: en=$launchIn desvanece=$launchFade carpeta=${openFolder != null} " +
        "página=${launchScroll.toInt()}/${scrollOf(launchIn).toInt()} widget=${launchWidget >= 0} a=${launchFrom.centerX().toInt()},${launchFrom.centerY().toInt()}")

    private fun fadeAt(x: Float, y: Float) {
        launchFade = true
        launchFrom.set(x - iconPx / 2f, y - iconPx / 2f, x + iconPx / 2f, y + iconPx / 2f)
    }

    private val drawerRect = RectF()
    /** La ventana vuelve a su icono del cajón aunque la lista se mueva mientras tanto. */
    private fun followDrawer(start: Boolean) {
        val app = launchApp ?: return
        if (!start && launchFade) return
        // Una vez en marcha se le sigue también fuera de la vista: si no, la ventana volaba al último sitio donde se vio el icono
        // y se quedaba flotando debajo del buscador.
        if (drawerIcon?.invoke(app, drawerRect, !start) == true) {
            launchFade = false; launchFrom.set(drawerRect)
            if (!start) { if (drawerFrom.isNaN()) drawerFrom = drawerRect.top else if (abs(drawerRect.top - drawerFrom) > 1f) drawerMoved = true }
        } else if (start) fadeInMiddle()
    }
    /** Dónde estaba el icono al empezar a volver, y si la lista se ha movido desde entonces. */
    private var drawerFrom = Float.NaN
    private var drawerMoved = false
    private var tappedIn = IN_PLACE
    private var launchIn = IN_PLACE
    private var launchScroll = 0f
    private fun scrollOf(place: Int) = when (place) { IN_PAGE -> scrollX0; IN_FOLDER -> folderScroll; else -> 0f }

    // Cierre de una app, con el muelle del launcher de EMUI: el mismo para la posición, el tamaño, el
    // alto y el escritorio; solo las esquinas, más rápidas, llevan el suyo.
    private var closing = false
    /** Vuelve la ventana de una app (con el dedo o sola): no es momento de la entrada del desbloqueo. */
    val returning: Boolean get() = held || closing
    /** Soltada hacia el inicio, volviendo a su icono. */
    val closingHeld: Boolean get() = held && closing
    private var closeAnim: Timeline? = null
    private val closeRect = RectF()
    private var closeRadius = 0f
    private var closeAlpha = 0f
    private var closeMove = 0f
    /** De dónde parte la ventana al cerrarse: la pantalla entera, o donde la dejó el dedo. */
    private val fromRect = RectF()
    private var fromCorner = 0f
    private var flingX = 0f
    private var flingY = 0f
    /** Lo que ha subido el dedo con la ventana cogida, y a qué velocidad iban al soltarla su centro y su tamaño (en partes de la pantalla). */
    private var heldUp = 0f
    private var heldX = 0f
    private var heldY = 0f
    private var heldGrow = 0f
    private fun fromFull() {
        fromRect.set(0f, 0f, width.toFloat(), height.toFloat()); flingX = 0f; flingY = 0f; heldX = 0f; heldY = 0f; heldGrow = 0f
        fromCorner = (if (screenRadius > 0) screenRadius.toFloat() else 40f * d) / max(width, 1)
    }

    // ---------------- La ventana en el dedo (gesto de subir desde la barra) ----------------

    /** Imagen de la app mientras dura el gesto; solo en memoria. */
    private var shot: android.graphics.Bitmap? = null
    /** El dedo lleva la ventana, o se está terminando un gesto que empezó así. */
    var held = false
        private set
    private var hadWindow = false
    /** Lo más pequeña que se hace la ventana con el dedo. */
    private val HELD_MIN = 0.3f

    /**
     * Se vuelve de una app que no se abrió desde aquí (un aviso, un enlace): su ventana, llena, para recogerla en su icono.
     * False si no tiene icono en el escritorio ni en el cajón.
     */
    fun adopt(seen: String, apps: List<AppInfo>): Boolean {
        if (windowShown || held) return false
        val app = ownerOf(seen, apps) ?: return false; val pkg = app.component.packageName
        launchAnim?.cancel(); closeAnim?.cancel(); endRise(); stopWave()
        closing = false; returnProgress = 1f; forgetShot(); apart = false
        launchWidget = -1; launchPkg = pkg; launchApp = app; launchIcon = app.icon
        launchColor = LaunchColors.known(app, dark) ?: averageColor(app.icon)
        readIconColors(app.icon)
        launchIn = IN_PLACE; launchScroll = 0f
        if (drawerAmt > 0f) { launchIn = IN_DRAWER; followDrawer(true) }
        else if (openFolder == null) findReturnPlace()
        else { fadeInMiddle(); aimFolder() }
        opening = true; launchProgress = 1f; fromFull()
        return true
    }

    /** La app a cuyo icono vuelve una pantalla de [pkg]: la que la abrió, si le hizo el relevo, o la suya. */
    private fun ownerOf(pkg: String?, apps: List<AppInfo>): AppInfo? {
        // Se abrió la gemela desde su icono: vuelve a él. Android no dice cuál de las dos está delante, solo de qué app es.
        val twin = launchApp
        if (twin?.user != null && twin.component.packageName == pkg) apps.firstOrNull { it.key == twin.key }?.let { return it }
        val icon = Relay.of(pkg)
        return (if (icon == null) null else apps.firstOrNull { it.component == icon }) ?: apps.firstOrNull { it.component.packageName == pkg }
    }

    /**
     * El dedo sube desde la barra con la app de [seen] delante: desde ahora su ventana la lleva él.
     * Si se abrió desde aquí volverá al mismo icono; si no, al que esté a la vista.
     */
    fun hold(seen: String?, picture: android.graphics.Bitmap, bare: Boolean, apps: List<AppInfo>) {
        this.bare = bare; grow = null; floating = false; alive = false
        val app = ownerOf(seen, apps); val pkg = app?.component?.packageName ?: seen
        val flying = launchAnim?.isRunning == true && opening && launchProgress in 0f..0.999f && !closeRect.isEmpty
        if (flying) { catchRect.set(closeRect); catchCorner = closeRadius; catchScale = homeScale }
        launchAnim?.cancel(); closeAnim?.cancel()
        // Desbloquear abriendo un aviso deja a medias la entrada del escritorio (todo esperando lejos):
        // la ventana aterrizaría en su icono y este aún subiría desde abajo.
        endRise(); stopWave()
        closing = false; returnProgress = 1f
        shot = picture; shotCut = 0f; apart = false
        // Una apertura de antes desde la carpeta abierta o el cajón no vale si ya se cerraron: su icono está ahora en el escritorio.
        hadWindow = launchProgress >= 0f && (launchPkg == pkg || launchPkg == null && launchWidget >= 0) &&
            (launchWidget < 0 || placeWidget()) && (launchIn != IN_FOLDER || openFolder != null) && (launchIn != IN_DRAWER || drawerAmt > 0f)
        if (!hadWindow) {
            launchWidget = -1; launchPkg = pkg
            launchApp = app; launchIcon = app?.icon
            launchColor = if (app != null) averageColor(app.icon) else Color.DKGRAY
            if (app != null) readIconColors(app.icon) else { iconTop = launchColor; iconBottom = launchColor }
            launchIn = IN_PLACE; launchScroll = 0f
            if (app != null && drawerAmt > 0f) { launchIn = IN_DRAWER; followDrawer(true) }
            else if (openFolder == null) findReturnPlace()
            else { fadeInMiddle(); aimFolder() }
        } else aimFolder()
        logReturn("con el dedo")
        held = true; opening = true; launchProgress = 1f
        sceneKey = emptyArray() // una vez por gesto se graba entero
        fromFull(); endCatch()
        // Cogida al vuelo mientras se abría: sigue desde donde iba y alcanza al dedo, sin saltar a la pantalla entera.
        if (flying) {
            catchLeft = 1f
            catchAnim = Timeline { t, end ->
                catchLeft = if (end) 0f else (1f - Motion.spring(t, 0.16f, 1f)).coerceIn(0f, 1f)
                if (held && !closing) dragHeld(catchDx, heldUp)
            }.also { it.start(0.24f, speed) }
        }
        dragHeld(0f, 0f)
    }
    private val catchRect = RectF()
    private var catchCorner = 0f
    private var catchScale = 0.88f
    /** Lo que aún le falta a la ventana cogida al vuelo para ir con el dedo, de 1 a 0. */
    private var catchLeft = 0f
    private var catchDx = 0f
    private var catchAnim: Timeline? = null
    private fun endCatch() { catchAnim?.cancel(); catchAnim = null; catchLeft = 0f }

    /** Lo que ha recorrido el dedo, en píxeles ([up], hacia arriba). */
    fun dragHeld(dx: Float, up: Float) {
        val w = width.toFloat(); val h = height.toFloat()
        if (!held || w <= 0f || h <= 0f) return
        val y = max(up, 0f); heldUp = y; catchDx = dx
        // Encoge rápido al principio y cada vez menos, sin llegar a un tope seco.
        val s = HELD_MIN + (1f - HELD_MIN) * exp(-1.57f * y / h)
        val cx = w / 2f + dx * 0.7f
        closeRect.set(cx - w * s / 2f, y * 0.22f, cx + w * s / 2f, y * 0.22f + h * s)
        closeRadius = closeRect.width() * fromCorner
        closeAlpha = 1f; closeMove = 0f
        homeScale = 0.88f
        val k = catchLeft
        if (k > 0f) {
            closeRect.set(closeRect.left + catchRect.left * k, closeRect.top + catchRect.top * k, closeRect.right + (catchRect.right - w) * k, closeRect.bottom + (catchRect.bottom - h) * k)
            closeRadius = lerp(closeRadius, catchCorner, k); homeScale = lerp(homeScale, catchScale, k)
        }
        invalidate(); onWindowFrame?.invoke()
    }

    /** Va a quedarse como ventana flotante de EMUI: la imagen vuela a su sitio y espera ahí, sin volver a su icono. */
    var floating = false
        private set
    fun floatHeld() {
        if (!held) return
        closeAnim?.cancel(); floating = true
        val a = RectF(closeRect); val r0 = closeRadius; val w = width.toFloat(); val h = height.toFloat()
        val b = RectF(w * 0.107f, h * 0.205f, w * 0.89f, h * 0.792f); val z = homeScale
        closeAnim = Timeline { t, end ->
            val p = if (end) 1f else Motion.spring(t, 0.34f, 0.92f)
            closeRect.set(lerp(a.left, b.left, p), lerp(a.top, b.top, p), lerp(a.right, b.right, p), lerp(a.bottom, b.bottom, p))
            closeRadius = lerp(r0, 18f * d, p); homeScale = lerp(z, 1f, p.coerceAtMost(1f))
            invalidate(); onWindowFrame?.invoke()
        }.also { it.start(0.5f, speed) }
    }
    /** La de verdad ya está delante (o no pudo ser): la imagen se va. */
    fun endFloat() {
        if (!floating) return
        closeAnim?.cancel()
        closeAnim = Timeline { t, end ->
            closeAlpha = if (end) 0f else 1f - (t / 0.12f).coerceIn(0f, 1f)
            if (end) {
                floating = false; held = false; closing = false; forgetShot(); fromFull()
                launchProgress = -1f; launchApp = null; opening = false; homeScale = 1f; returnProgress = 1f
            }
            invalidate(); onWindowFrame?.invoke()
        }.also { it.start(0.13f, 1f) }
    }

    /** Se soltó hacia el inicio: la ventana sigue desde donde está, con el impulso del dedo, hasta su icono. */
    fun releaseHeld(vx: Float, vy: Float) {
        if (!held) return
        endCatch()
        fromRect.set(closeRect)
        flingX = vx.coerceIn(-6000f, 6000f); flingY = vy.coerceIn(-6000f, 6000f)
        // Lo que de verdad llevaba la ventana, que con el dedo se mueve bastante menos que él y va encogiendo: ver [dragHeld].
        val h = max(height, 1).toFloat()
        heldGrow = (1f - HELD_MIN) * 1.57f / h * exp(-1.57f * heldUp / h) * flingY
        heldX = flingX * 0.7f; heldY = -flingY * 0.22f + h * heldGrow / 2f
        opening = false; closing = true
        runReturn()
    }

    /** El dedo se arrepintió: la app vuelve a llenar la pantalla. */
    fun cancelHeld(done: Runnable) {
        if (!held) return
        endCatch()
        val a = RectF(closeRect)
        closeAnim = Timeline { t, end ->
            val p = if (end) 1f else Motion.spring(t, 0.28f, 1f)
            closeRect.set(lerp(a.left, 0f, p), lerp(a.top, 0f, p), lerp(a.right, width.toFloat(), p), lerp(a.bottom, height.toFloat(), p))
            closeRadius = closeRect.width() * fromCorner
            invalidate(); onWindowFrame?.invoke()
            if (end) done.run()
        }.also { it.start(0.4f, speed) }
    }

    /** Lo que se recorta por arriba a la imagen de la app, en sus píxeles: las tarjetas de recientes no llevan la barra de estado. */
    private var shotCut = 0f
    /** La ventana se dibuja aparte, encima del escritorio que se desvanece ([drawApart]). */
    var apart = false
        set(v) { if (field != v) { field = v; invalidate() } }
    /** El escritorio no cambia: solo se mueve la ventana, que va aparte. Al volver al inicio sí, porque crece hasta su sitio. */
    val deskStill: Boolean get() = apart && held && !closing && !settling && !rectsSettling
    fun drawApart(c: Canvas) { if (apart && held && launchProgress >= 0f) drawWindow(c) }

    /**
     * Se paró el dedo a medio camino: la ventana va al sitio exacto que tendrá su tarjeta en la vista de recientes.
     * Viniendo de una app, EMUI centra la anterior y deja esta a la derecha; [centered], si no es así.
     */
    fun toCard(centered: Boolean, response: Float) {
        if (!held) return
        endCatch(); closeAnim?.cancel()
        val a = RectF(closeRect); val r0 = closeRadius
        val w = width.toFloat(); val h = height.toFloat()
        val cw = (w * CARD_W).roundToInt().toFloat(); val ch = (h - insetTop) * CARD_W
        val b = RectF((w - cw) / 2f, h * CARD_Y - ch / 2f, (w + cw) / 2f, h * CARD_Y + ch / 2f)
        if (!centered) b.offset(cw + CARD_GAP * d, 0f)
        closeAnim = Timeline { t, end ->
            val p = if (end) 1f else Motion.spring(t, response, 0.95f)
            closeRect.set(lerp(a.left, b.left, p), lerp(a.top, b.top, p), lerp(a.right, b.right, p), lerp(a.bottom, b.bottom, p))
            closeRadius = lerp(r0, CARD_CORNER * d, p); shotCut = insetTop * p
            invalidate(); onWindowFrame?.invoke()
        }.also { it.start(0.45f, speed) }
    }
    /** Dónde queda en las recientes la tarjeta del centro. */
    fun cardPlace(out: RectF): Float {
        val w = width.toFloat(); val cw = (w * CARD_W).roundToInt().toFloat(); val ch = (height - insetTop) * CARD_W
        out.set((w - cw) / 2f, height * CARD_Y - ch / 2f, (w + cw) / 2f, height * CARD_Y + ch / 2f)
        return CARD_CORNER * d
    }
    /** Medidas de la tarjeta central de EMUI 16: ancho y centro como parte de la pantalla, y esquinas en dp. */
    private val CARD_W = 0.6f
    private val CARD_Y = 0.5158f
    private val CARD_CORNER = 28f
    private val CARD_GAP = 16f

    /** Se acaba el gesto sin ir al inicio: la app sigue delante o se pasa a recientes. */
    fun dropHeld() {
        if (!held) return
        endCatch(); closeAnim?.cancel(); held = false; closing = false; forgetShot(); fromFull()
        if (hadWindow) { poseWindow(0f, 0f); launchProgress = 1f; opening = true }
        else { launchProgress = -1f; launchApp = null; opening = false; homeScale = 1f }
        returnProgress = 1f
        invalidate(); onWindowFrame?.invoke()
    }

    private fun forgetShot() { dropHaze(); alive = false; shot = null; shotCut = 0f; apart = false; if (grow == null) dropPicture() }
    var homeScale = 1f
        private set
    /** Radio de las esquinas de la pantalla, el de la ventana al empezar a cerrarse (0 = el sistema no lo dice). */
    var screenRadius = 0

    // Al desbloquear, la luz recorre la pantalla de arriba abajo y se asienta (como los fondos Cerulean
    // y Twilight de EMUI, que tardan 800 ms, pero calculado en vivo con la paleta propia).
    /** Desplazamiento de la luz, altura de la franja y su brillo; en reposo, todo 0. */
    private val wave = FloatArray(3)
    private var waveAnim: Timeline? = null
    private val WAVE_S = 1f
    /** Lo que dura el nacimiento, lo que espera la última franja, desde qué tamaño viene y hacia qué altura está lo lejano. */
    private val RISE_S = 0.95f
    private val RISE_STEP = 0.26f
    private val RISE_FAR = 0.74f
    private val RISE_FROM = 0.45f
    val canWave: Boolean get() = photo == null && !covered && openFolder == null
    fun playWave() {
        if (!canWave) return
        waveAnim?.cancel()
        stepWave(0f)
        waveAnim = Timeline { t, end ->
            if (end) wave.fill(0f) else stepWave(t)
            invalidate()
        }.also { it.start(WAVE_S, 1f) }
    }
    /** La luz es del desbloqueo: si una app vuelve a su icono, ya no le toca (al final de la vuelta parpadearía). */
    private fun stopWave() {
        waveAnim?.cancel(); waveAnim = null
        if (wave[2] != 0f || wave[0] != 0f) { wave.fill(0f); invalidate() }
    }
    private fun stepWave(t: Float) {
        val q = t / WAVE_S
        // Empieza y acaba en la luz en reposo: no hay ningún salto que se note al entrar.
        wave[0] = 0.15f * sin(Math.PI.toFloat() * q.pow(0.65f))
        wave[1] = lerp(0.02f, 0.92f, 1f - (1f - q).pow(1.5f))
        wave[2] = sin(Math.PI.toFloat() * q).coerceAtLeast(0f)
    }

    // Al desbloquear, el escritorio nace del fondo: cada franja (una fila, o varias si las une un widget) viene
    // de lejos y se aclara, de arriba abajo, al paso de la luz. El contenido se graba una sola vez por cuadro;
    // aquí solo se coloca esa imagen por franjas.
    /** Segundos desde que empezó; 0 = esperando, con todo aún sin nacer; negativo = en reposo. */
    private var riseT = -1f
    private var riseAnim: Timeline? = null
    private val riseNodes = ArrayList<RenderNode>()
    private val riseEnds = ArrayList<Float>()
    private val riseClip = android.graphics.Rect()
    private val rising: Boolean get() = riseT >= 0f && !zoomed && !isBehind

    /** Deja el escritorio sin nacer hasta [playRise]. False si hay algo delante que lo impide. */
    fun holdRise(): Boolean {
        if (covered || openFolder != null || menuEntries != null || launchProgress >= 0f || held || width == 0 || !ValueAnimator.areAnimatorsEnabled()) return false
        riseAnim?.cancel()
        closeAnim?.cancel(); endReturn()
        riseT = 0f; riseEnds.clear()
        // Sale con la misma luz que tiene el reloj que se va.
        tilt.adopt(); sceneRev++
        poseRiseWidgets(); invalidate()
        return true
    }
    /** [touch]: se desbloqueó con la huella. Todo sale del lector, en el borde derecho. [drop]: solo se abulta el borde ahí, y lo demás aparece quieto. */
    fun playRise(touch: Boolean = false, drop: Boolean = false) {
        if (riseT < 0f) return
        riseTouch = touch; riseDrop = drop
        riseAnim = Timeline { t, end ->
            if (end) endRise() else { riseT = max(t, 0.001f); poseRiseWidgets() }
            invalidate()
        }.also { it.start(if (drop) DROP_S else RISE_S, speed) }
    }
    /** La gota de la huella, entera: se infla, casi no se queda y se va. Más largo se siente como una espera. */
    private val DROP_S = 0.46f
    fun endRise() {
        riseAnim?.cancel()
        if (riseT < 0f) return
        riseT = -1f
        for (v in widgetViews.values) if (v !== heldClock) v.transitionAlpha = 1f
        if (heldClock?.transitionAlpha == 1f) heldClock = null
        invalidate()
    }
    /** Lo que lleva nacido algo que está a la altura [y] (0 a 1): posición y transparencia. */
    private var riseTouch = false
    private var riseDrop = false
    /** A qué altura está el lector (el botón de encendido), como parte de la pantalla. */
    private val KEY_Y = 0.40f
    private val risePivotX: Float get() = if (riseTouch) width.toFloat() else width / 2f
    private val risePivotY: Float get() = height * (if (riseTouch) KEY_Y else RISE_FROM)
    // Con la huella, primero lo que está a su altura; lo demás, según se aleja.
    private fun riseTime(y: Float): Float { if (riseDrop) return riseT; val k = y / max(height, 1); return riseT - RISE_STEP * (if (riseTouch) abs(k - KEY_Y) / (1f - KEY_Y) else k).coerceIn(0f, 1f) }
    private fun riseScale(y: Float): Float { if (riseDrop) return 1f; val t = riseTime(y); return if (t <= 0f) RISE_FAR else lerp(RISE_FAR, 1f, Motion.spring(t, 0.52f, 0.86f)) }
    private fun riseAlpha(y: Float): Float { val k = (riseTime(y) / (if (riseDrop) 0.16f else 0.26f)).coerceIn(0f, 1f); return k * k * (3f - 2f * k) }
    private fun poseRiseWidgets() { for (v in widgetViews.values) if (v !== heldClock) v.transitionAlpha = riseAlpha(bandCenter(v.translationY + v.height * v.scaleY / 2f)) }

    /** El reloj que recibe la hora del bloqueo: no nace con lo demás y se ve cuanto diga [holdClock]. */
    private var heldClock: View? = null
    private var clockHost: View? = null
    private val freeClock = Runnable { holdClock(1f) }
    /** Las cifras del reloj de esta página, en pantalla. False si no hay o no es buen momento. */
    fun clockDigits(out: RectF, fits: (Int, Int) -> Boolean): Boolean {
        clockHost = null
        val m = model ?: return false
        if (openFolder != null || isDragging || launchProgress >= 0f || zoomed) return false
        for (it in m.items) {
            if (it !is WidgetItem || it.page != currentPage || it.provider.className != ClockWidget::class.java.name) continue
            val v = widgetViews[it.widgetId] as? SafeWidgetView ?: continue
            val cv = v.live as? ClockView ?: continue
            val (style, rows) = cv.shape()
            if (!fits(style, rows)) continue
            if (cv.width > 0 && cv.digits(out)) { clockHost = v; return true }
        }
        return false
    }
    /** [a]: cuánto se ve el reloj que recibe la hora (0 escondido, 1 suelto y normal). */
    fun holdClock(a: Float) {
        val v = clockHost ?: heldClock ?: return
        removeCallbacks(freeClock)
        // Suelto mientras lo demás aún entra, cogería la escala de la entrada y daría un salto: sigue aparte hasta que acabe.
        if (a >= 1f) { v.transitionAlpha = 1f; if (!rising) heldClock = null }
        else { heldClock = v; v.transitionAlpha = a; postDelayed(freeClock, 2000L) }
        invalidate()
    }

    /** Dónde acaba cada franja: entre filas de la página a la vista, sin cortar nada que ocupe varias. El dock va en la última. */
    private fun splitRise() {
        riseEnds.clear()
        val m = model ?: return
        val joined = BooleanArray(rows + 1)
        if (showClock && rows > 1) joined[1] = true
        for (it in m.items) if (it.page == currentPage) for (r in it.row + 1 until min(it.row + it.spanY, rows)) joined[r] = true
        for (r in 1..rows) if (!joined[r]) riseEnds.add(gridTop + r * cellH)
    }
    private fun bandCenter(y: Float): Float {
        var top = gridTop
        for (end in riseEnds) { if (y < end) return (top + end) / 2f; top = end }
        return if (riseEnds.isEmpty()) y else (top + height) / 2f
    }

    private val touchPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val touchPath = android.graphics.Path()
    /** El dedo en el lector: el borde se hincha ahí como una gota de cristal y de ella sale una onda de luz tenue que cruza el escritorio. */
    private fun drawTouch(c: Canvas, w: Float, h: Float) {
        val t = riseT; val y = h * KEY_Y
        val q = (t / 0.80f).coerceIn(0f, 1f)
        if (q > 0f && q < 1f) {
            val r = lerp(24f * d, hypot(w, h * (1f - KEY_Y)) * 1.12f, 1f - (1f - q) * (1f - q))
            // Fuerte junto al dedo y cada vez más tenue: al llegar al otro lado ya no está.
            val a = (q / 0.08f).coerceAtMost(1f) * (1f - q) * (1f - q)
            val k = if (dark) 0.42f else 0.50f
            fun tone(rgb: Int, v: Float) = ((255 * a * v * k).toInt() shl 24) or rgb
            touchPaint.shader = android.graphics.RadialGradient(w, y, r, intArrayOf(tone(0x7A6BFF, 0.35f), tone(0x7A6BFF, 0.30f), tone(0x9C7BFF, 0.75f), tone(0xC4B8FF, 1f), tone(0x5E8BFF, 0.45f), 0x005E8BFF),
                floatArrayOf(0f, 0.45f, 0.74f, 0.86f, 0.94f, 1f), Shader.TileMode.CLAMP)
            c.drawCircle(w, y, r, touchPaint); touchPaint.shader = null
        }
        // Se hincha enseguida y se recoge con un muelle.
        val out = if (t < 0.10f) (t / 0.10f).let { it * (2f - it) } else 1f - Motion.spring(t - 0.10f, 0.34f, 0.72f)
        if (t <= 0f || t > 0.75f || out <= 0.01f) return
        val deep = 17f * d * out; val tall = (40f + 16f * (1f - out)) * d
        touchPath.rewind(); touchPath.moveTo(w + 2f * d, y - tall)
        touchPath.cubicTo(w - 1f * d, y - tall * 0.52f, w - deep, y - tall * 0.42f, w - deep, y)
        touchPath.cubicTo(w - deep, y + tall * 0.42f, w - 1f * d, y + tall * 0.52f, w + 2f * d, y + tall); touchPath.close()
        val seen = min(1f, out * 1.6f)
        touchPaint.style = Paint.Style.FILL
        touchPaint.shader = LinearGradient(w - deep, 0f, w, 0f, ((90 * seen).toInt() shl 24) or 0xFFFFFF, ((40 * seen).toInt() shl 24) or 0x8FA0FF, Shader.TileMode.CLAMP)
        c.drawPath(touchPath, touchPaint); touchPaint.shader = null
        touchPaint.style = Paint.Style.STROKE; touchPaint.strokeWidth = 1f * d; touchPaint.color = ((170 * seen).toInt() shl 24) or 0xFFFFFF
        c.drawPath(touchPath, touchPaint); touchPaint.style = Paint.Style.FILL; touchPaint.color = Color.BLACK
    }

    private val glowTurn = android.graphics.Matrix()
    /** La otra manera de la huella: bajo el pulgar el borde se abulta como una gota de cristal, casi no se queda y se va. No llega al centro y el escritorio no se mueve. */
    private fun drawBalloon(c: Canvas, w: Float, y: Float) {
        val t = riseT; if (t <= 0f) return
        val p = ((t - 0.19f) / 0.26f).coerceIn(0f, 1f)
        // Se infla con un poco de rebote; al irse, despacio al principio y cada vez más deprisa hacia el borde.
        val g = Motion.spring(t, 0.20f, 0.62f) * (1f - p * sqrt(p)); if (g <= 0.03f) return
        // Del ancho de un pulgar y poco salida: es lo que hace que parezca empujada por el dedo y no un globo suelto.
        val out = 23f * d * g; val half = 70f * d * (0.80f + 0.20f * g); val e = w + 2f * d; val top = w - out
        touchPath.rewind(); touchPath.moveTo(e, y - half)
        touchPath.cubicTo(w, y - half * 0.62f, top, y - half * 0.66f, top, y)
        touchPath.cubicTo(top, y + half * 0.66f, w, y + half * 0.62f, e, y + half); touchPath.close()
        val seen = min(1f, g * 1.8f); fun tone(a: Int, rgb: Int) = ((a * seen).toInt() shl 24) or rgb
        // Una sombra suave la despega del fondo, también si es claro.
        touchPaint.style = Paint.Style.STROKE; touchPaint.color = tone(if (dark) 18 else 8, 0x1B1F4A)
        for (i in 1..4) { touchPaint.strokeWidth = i * 2.6f * d; c.drawPath(touchPath, touchPaint) }
        touchPaint.style = Paint.Style.FILL; touchPaint.color = Color.BLACK
        // Cristal: más denso en la curva y casi vacío hacia el borde de la pantalla.
        touchPaint.shader = LinearGradient(top, 0f, w, 0f, intArrayOf(tone(150, 0x9FAEFF), tone(74, 0xC4CEFF), tone(58, 0xDDE4FF)), floatArrayOf(0f, 0.42f, 1f), Shader.TileMode.CLAMP)
        c.drawPath(touchPath, touchPaint)
        // La luz, arriba y alargada siguiendo la curva, y su reflejo abajo.
        glow(c, w - out * 0.62f, y - half * 0.20f, out * 0.30f, tone(135, 0xFFFFFF), 0x00FFFFFF)
        glow(c, w - out * 0.34f, y + half * 0.28f, out * 0.40f, tone(80, 0xBFA8FF), 0x00BFA8FF)
        touchPaint.shader = null
        touchPaint.style = Paint.Style.STROKE; touchPaint.strokeWidth = 1.1f * d; touchPaint.color = tone(190, 0xFFFFFF)
        c.drawPath(touchPath, touchPaint); touchPaint.style = Paint.Style.FILL; touchPaint.color = Color.BLACK
    }
    /** Una luz alargada dentro de la gota: el propio trazado la recorta. */
    private fun glow(c: Canvas, x: Float, y: Float, r: Float, from: Int, to: Int) {
        glowTurn.setScale(1f, 3.4f); glowTurn.postTranslate(x, y)
        touchPaint.shader = android.graphics.RadialGradient(0f, 0f, max(r, 0.1f), from, to, Shader.TileMode.CLAMP).apply { setLocalMatrix(glowTurn) }
        c.drawPath(touchPath, touchPaint)
    }

    private fun drawRise(canvas: Canvas, w: Int, h: Int) {
        canvas.drawRenderNode(bgNode)
        if (riseTouch && !riseDrop) drawTouch(canvas, w.toFloat(), h.toFloat())
        if (riseEnds.isEmpty()) { splitRise(); poseRiseWidgets() }
        while (riseNodes.size <= riseEnds.size) riseNodes.add(RenderNode("hg-rise-${riseNodes.size}").apply { setHasOverlappingRendering(false) })
        for (i in 0..riseEnds.size) {
            val n = riseNodes[i]
            val top = if (i == 0) 0f else riseEnds[i - 1]
            val bottom = if (i == riseEnds.size) h.toFloat() else riseEnds[i]
            val y = bandCenter((top + bottom) / 2f)
            val a = riseAlpha(y)
            if (a <= 0.004f) continue
            if (!n.hasDisplayList() || n.width != w || n.height != h) {
                n.setPosition(0, 0, w, h)
                n.beginRecording(w, h).drawRenderNode(contentNode); n.endRecording()
            }
            riseClip.set(0, top.roundToInt(), w, bottom.roundToInt()); n.setClipRect(riseClip)
            val s = riseScale(y)
            n.pivotX = risePivotX; n.pivotY = risePivotY
            n.scaleX = s; n.scaleY = s; n.alpha = a
            canvas.drawRenderNode(n)
        }
    }

    override fun drawChild(canvas: Canvas, child: View, drawingTime: Long): Boolean {
        if (!rising) return super.drawChild(canvas, child, drawingTime)
        // El reloj que recibe la hora del bloqueo ya está en su sitio: no viene de lejos.
        if (child === heldClock) return if (child.transitionAlpha <= 0.004f) false else super.drawChild(canvas, child, drawingTime)
        if (child.transitionAlpha <= 0.004f) return false
        val s = riseScale(bandCenter(child.translationY + child.height * child.scaleY / 2f))
        canvas.save()
        canvas.scale(s, s, risePivotX, risePivotY)
        // Viene de lejos, y por el lado cabría el principio de la página vecina, como en dispatchDraw.
        canvas.clipRect(0f, -height.toFloat(), width.toFloat(), 2f * height)
        val more = super.drawChild(canvas, child, drawingTime)
        canvas.restore()
        return more
    }

    /** [window]: con la ventana de la app encogiéndose hasta su icono; si no, solo se acerca el escritorio. */
    fun playReturn(window: Boolean = true) {
        launchAnim?.cancel()
        closeAnim?.cancel()
        if (!window) { launchProgress = -1f; launchApp = null }
        closing = launchProgress >= 0f
        if (closing) { endRise(); stopWave() } // ver hold(): una entrada del desbloqueo a medias no puede seguir debajo
        opening = false
        held = false; forgetShot(); fromFull()
        if (closing && launchWidget >= 0 && !placeWidget()) findReturnPlace()
        if (closing && launchIn == IN_DRAWER) { if (drawerAmt > 0f) followDrawer(true) else findReturnPlace() }
        // Se abrió desde la carpeta abierta, que ya está cerrada: a su miniatura, no a donde estaba en el panel.
        if (closing && launchIn == IN_FOLDER && openFolder == null) findReturnPlace()
        if (closing) { aimFolder(); logReturn("sola") }
        runReturn()
    }

    private fun runReturn() {
        drawerFrom = Float.NaN; drawerMoved = false
        val out = held; var n = 0; var before = System.nanoTime(); val first = StringBuilder()
        val a = Timeline { t, end ->
            stepReturn(t)
            if (out && n < 8) { val now = System.nanoTime(); first.append(" %.0f/%.0f".format((now - before) / 1e6f, t * 1000f)); before = now; if (++n == 8) android.util.Log.i("Hwalux", "al soltar, ms y por dónde va:$first") }
            if (end) endReturn()
            invalidate(); onWindowFrame?.invoke()
        }
        stepReturn(0f)
        onWindowFrame?.invoke()
        closeAnim = a
        // Al soltar se juntan pedir el inicio y volver a dibujar el escritorio: si se pierde un cuadro, se espera. Recuperarlo daba un salto.
        a.gentle = true
        a.start(if (held) 0.9f else 0.8f, speed, if (held) (1f / (display?.refreshRate ?: 60f)).coerceIn(0.004f, 0.017f) else 0f)
    }

    private fun endReturn() {
        returnProgress = 1f; homeScale = 1f
        held = false; forgetShot()
        if (closing) { closing = false; launchProgress = -1f; launchApp = null }
        intoFolder?.let { f -> intoFolder = null; if (model?.items?.contains(f) == true && openFolder == null) bounce(f, 0.6f) }
    }

    /** El sitio del icono deja de existir (se arrastra o su carpeta se cierra): terminar ya. */
    private fun finishReturn() {
        if (closeAnim?.isRunning != true) return
        closeAnim?.cancel(); endReturn(); invalidate(); onWindowFrame?.invoke()
    }

    private fun stepReturn(t: Float) {
        val w = width.toFloat(); val h = height.toFloat()
        // Casi sin rebote: el recorrido es tan largo que un 0,8 % de más dejaba el icono un 4 % más pequeño, y luego crecía.
        val p = Motion.spring(t, if (held) 0.53f else 0.47f, 0.92f)
        homeScale = lerp(0.88f, 1f, p)
        returnProgress = min(p, 0.999f)
        if (!closing || w <= 0f || h <= 0f) return
        if (launchIn == IN_DRAWER) {
            // El cajón se cerró mientras volvía: ya no hay icono al que llegar.
            if (drawerAmt <= 0f) { closing = false; launchProgress = -1f; launchApp = null; return }
            followDrawer(false)
        }
        poseWindow(p, Motion.spring(t, 0.2f, 1f))
        // El impulso del dedo se suma y se agota enseguida.
        if (flingX != 0f || flingY != 0f) {
            // En segundos de verdad: yendo más rápida, el impulso se multiplicaba y la ventana salía disparada al soltar.
            val k = t * exp(-13f * t) * speed
            // Sale con la velocidad que llevaba y enseguida toma la del dedo. Con la del dedo desde el primer cuadro daba un tirón al soltar.
            val u = 1f - exp(-t / 0.03f)
            closeRect.offset((heldX + (flingX - heldX) * u) * k, (heldY + (flingY - heldY) * u) * k)
            closeRect.inset(-w * heldGrow * k / 2f, -h * heldGrow * k / 2f)
        }
        launchProgress = (1f - p).coerceIn(0f, 1f)
        followStack(p)
        // Con la lista en marcha, en cuanto llega se queda el icono de la lista: nada va por encima mientras el muelle se asienta.
        if (launchIn == IN_DRAWER && drawerMoved && !apart && p > 0.995f) finishReturn()
    }

    /**
     * Se desliza la pila de la que salió la app mientras esta aún vuelve. Su ventana lleva dentro la tarjeta de delante y va por encima de
     * todo: se quedaba quieta tapando el giro y, al acabar, aparecía la siguiente de golpe. Va con el dedo y, en cuanto llega, deja paso.
     */
    private fun followStack(p: Float) {
        val w = stackSwipe ?: return
        if (!closing || launchWidget < 0 || w.widgetId != launchWidget) return
        val h = max(targetRect(w, RectF()).height(), 1f)
        if (p > 0.985f || abs(stackOffset) > h * 0.4f) finishReturn()
        else if (stackOffset != 0f) closeRect.offset(0f, turnPose(0, h).dy * p)
    }

    /** Coloca la ventana de la app entre la pantalla completa (0) y su icono (1); [corner], sus esquinas. */
    private fun poseWindow(p: Float, corner: Float) {
        val icon = max(launchFrom.width(), 1f)
        val from = fromRect
        if (from.isEmpty) fromFull()
        val rw = lerp(from.width(), icon, p)
        val rh = rw * lerp(from.height() / from.width(), max(launchFrom.height(), 1f) / icon, min(p, 1f))
        val cx = lerp(from.centerX(), launchFrom.centerX(), p); val cy = lerp(from.centerY(), launchFrom.centerY(), p)
        closeMove = p
        closeRect.set(cx - rw / 2f, cy - rh / 2f, cx + rw / 2f, cy + rh / 2f)
        // Cerca del icono la ventana es solo el icono; su fondo asoma en cuanto es algo mayor que él.
        closeAlpha = ((rw / icon - 1.02f) / 0.14f).coerceIn(0f, 1f)
        // Las esquinas son parte de la ventana: encogen y crecen con ella.
        closeRadius = rw * lerp(fromCorner, if (launchWidget >= 0) launchCorner else 0.24f, corner)
    }

    private fun drawWindow(c: Canvas) {
        val by = (launchScroll - scrollOf(launchIn)) * closeMove
        val r = RectF(closeRect); r.offset(by, 0f)
        // Sin icono al que volver, se va desvaneciendo mientras se encoge.
        val all = (if (closing && launchFade) ((0.92f - closeMove) / 0.47f).coerceIn(0f, 1f) else 1f) * (if (yielding) (1f - drawerAmt / 0.2f).coerceIn(0f, 1f) else 1f)
        if (all <= 0f) return
        if (launchWidget >= 0) { drawWidgetWindow(c, r, all); return }
        c.save()
        val f = openFolder
        // Dentro de una carpeta, al pasar de página no se sale del panel.
        if (launchIn == IN_FOLDER && f != null && abs(by) > 1f && closeAlpha <= 0f) { val p = panelLayout(f, RectF()); c.clipRect(p.left, 0f, p.right, height.toFloat()) }
        // El icono crece con la ventana y su propio fondo la rellena; el color de la app aparece encima
        // a medida que se hace grande, así nunca asoma detrás del icono.
        val wide = r.width() / width
        fun ramp(from: Float, to: Float): Float { val x = ((wide - from) / (to - from)).coerceIn(0f, 1f); return x * x * (3f - 2f * x) }
        val s = r.width()
        val pic = shot ?: if (growing) grow else null
        // Como el launcher de Huawei: la imagen de la app viaja dentro de la ventana y se va fundiendo con su icono entre algo más de la
        // mitad del ancho y un cuarto. Fundida nada más soltar, un icono blanco enorme aparecía de golpe sobre una app oscura; aguantando
        // hasta el final, el que salía de golpe era el icono.
        val ic = launchIcon
        var soft = 0f
        val app = if (pic == null) (if (opening && softOpen && !closing) ramp(0.28f, 0.56f) else ramp(APP_FROM, APP_TO)) else if (growing && shot == null) ramp(PIC_TO, PIC_FROM) else if (!closing || ic == null) 1f else {
            // Soltada ya pequeña, empieza desde ahí: nunca de golpe.
            val from = min(SHUT_FROM, fromRect.width() / width * 0.92f)
            val to = max(min(SHUT_TO, from * 0.55f), launchFrom.width() / width * 1.15f).coerceAtMost(from * 0.85f)
            // Nítida hasta el final parecía una foto metiéndose en el icono. Pierde el detalle desde que se suelta, por delante del fundido.
            soft = 1f - ramp(lerp(to, from, 0.35f), min(0.86f, fromRect.width() / width * 0.98f))
            ramp(to, from)
        }
        picAlpha = if (pic != null) app * all else 0f
        picSoft = if (pic != null) soft else 0f
        // Con la ventana de verdad debajo, aquí solo va el icono, ya entero: el escenario abre un hueco por el que se la ve (ver [liveAlpha]).
        val live = alive && pic != null
        if (closeAlpha > 0f) {
            if (app < 1f || live) {
                launchPaint.shader = LinearGradient(0f, r.centerY() - s * 0.43f, 0f, r.centerY() + s * 0.43f, iconTop, iconBottom, Shader.TileMode.CLAMP)
                launchPaint.alpha = (255 * closeAlpha * all).toInt()
                // Llega al tamaño de la placa del icono y no al de su hueco: si no, asomaba como un cerco alrededor.
                val near = 1f - ((s / max(launchFrom.width(), 1f) - 1f) / 1.2f).coerceIn(0f, 1f)
                val m = iconMargin * s * near
                c.drawRoundRect(r.left + m, r.top + m, r.right - m, r.bottom - m, closeRadius, closeRadius, launchPaint)
                launchPaint.shader = null
            }
            if (app > 0f && !live) {
                val zoom = zoomOf(soft)
                if (pic != null) {
                    // Ocupa el ancho de la ventana y se recorta por abajo al irse haciendo cuadrada.
                    launchPaint.color = Color.BLACK
                    launchPaint.shader = pictureIn(pic, r, zoom)
                } else launchPaint.color = launchColor
                launchPaint.alpha = (255 * closeAlpha * all * app).toInt()
                if (soft < 0.995f) c.drawRoundRect(r, closeRadius, closeRadius, launchPaint)
                launchPaint.shader = null
                // Con el dedo aún puesto se deja hecha, sin que se vea: al soltar ya está.
                if (pic != null && shot != null && (soft > 0f || held && !closing)) haze(c, pic, r, zoom, max(soft, 0.004f) * closeAlpha * all * app)
            }
        }
        val seen = if (live) 1f else 1f - (if (pic != null) app else ramp(0.17f, 0.5f))
        if (ic != null && seen > 0f) {
            val tall = ((r.height() / max(s, 1f) - 1.03f) / 0.3f).coerceIn(0f, 1f)
            val at = RectF(r.centerX() - s / 2f, r.centerY() - s / 2f, r.centerX() + s / 2f, r.centerY() + s / 2f)
            if (tall > 0f && c.isHardwareAccelerated) {
                // El borde de su placa se pierde en el fondo que la alarga: entero, se veía una costura por arriba y por abajo.
                if (meltOf !== ic) { meltOf = ic; melt.setInputShader("icon", BitmapShader(ic, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply { filterMode = BitmapShader.FILTER_MODE_LINEAR }) }
                melt.setFloatUniform("o", at.left, at.top); melt.setFloatUniform("k", s / ic.width)
                melt.setFloatUniform("size", ic.width.toFloat()); melt.setFloatUniform("m", iconMargin); melt.setFloatUniform("tall", tall)
                launchPaint.color = Color.BLACK; launchPaint.shader = melt
                launchPaint.alpha = (255 * seen * all).roundToInt()
                c.drawRect(at, launchPaint)
                launchPaint.shader = null; launchPaint.alpha = 255
            } else {
                bmpPaint.alpha = (255 * seen * all).roundToInt()
                c.drawBitmap(ic, null, at, bmpPaint)
                bmpPaint.alpha = 255
            }
            // Su globo viaja con él: crece mientras llega y encoge al abrirse. Esperando a que el muelle acabara, salía de golpe medio segundo tarde.
            val near = ((1.55f - s / max(launchFrom.width(), 1f)) / 0.5f).coerceIn(0f, 1f) * all
            if (near > 0.02f) launchApp?.let { a -> if (wearsBadge(a)) drawBadge(c, at, badgeCount(a), iconPx * 0.28f * s / max(launchFrom.width(), 1f), near * near * (3f - 2f * near)) }
        }
        c.restore()
    }
    /** Si en su sitio lleva globo propio: dentro de una carpeta cerrada lo lleva la carpeta, y en el cajón no hay. */
    private fun wearsBadge(a: AppInfo): Boolean {
        val m = model ?: return false; val f = openFolder
        if (launchFade || launchIn == IN_DRAWER) return false
        return if (f != null) f.apps.any { it.key == a.key }
            else m.dock.any { it.key == a.key } || m.items.any { it is AppItem && it.app.key == a.key }
    }

    /** La ventana de la app está de verdad debajo del escenario, siguiendo a esta: sobra su imagen. */
    var alive = false
    /** Cuánto se ha perdido ya el detalle de la imagen, de 0 a 1. */
    private var picSoft = 0f
    private fun zoomOf(soft: Float) = 1f + 0.14f * soft
    /** Cuánto se acerca la imagen dentro de su ventana. */
    val liveZoom: Float get() = zoomOf(picSoft)
    /**
     * Cuánto se ve de ella. Encima va la misma imagen desenfocada de siempre ([drawLiveHaze]) y entre las dos suman lo que sumaba la foto:
     * si no, al llegar la de verdad volvía a verse nítido lo que ya se estaba deshaciendo.
     */
    val liveAlpha: Float get() = if (!alive) 0f else picAlpha * (1f - picSoft) / max(1f - picAlpha * picSoft, 0.001f) * closeAlpha
    fun drawLiveHaze(c: Canvas) {
        val pic = shot ?: return
        if (!alive || picSoft <= 0f) return
        val r = RectF()
        if (windowShape(r)) haze(c, pic, r, liveZoom, picSoft * picAlpha * closeAlpha)
    }
    /** Va hacia su icono y aún se ve la app: merece la pena traer la de verdad. */
    val worthLive: Boolean get() = closing && held && launchWidget < 0 && shot != null && picAlpha * (1f - picSoft) > 0.6f
    /** Cuánto se ve nítida, sin contar lo que ya se ha desenfocado. */
    val picSharp: Float get() = picAlpha * (1f - picSoft)
    /** Cuánto se ve ahora la imagen de la app dentro de su ventana. */
    var picAlpha = 0f
        private set
    /** La imagen de la app que lleva el dedo, y si salía a pantalla completa, sin barra de estado. */
    val heldPicture: android.graphics.Bitmap? get() = shot
    var bare = false
        private set
    /** Sitio de la ventana en pantalla; false si no hay. */
    fun windowShape(out: RectF): Boolean {
        if (launchProgress < 0f) return false
        out.set(closeRect); out.offset((launchScroll - scrollOf(launchIn)) * closeMove, 0f)
        return true
    }

    /** Cómo se dejó la app que se está abriendo: crece ella, y no un color liso. */
    private var grow: android.graphics.Bitmap? = null
    /** Esa imagen, mientras crece: si el dedo la coge al vuelo, no hace falta otra. */
    val growPicture: android.graphics.Bitmap? get() = if (growing) grow?.takeIf { !it.isRecycled } else null
    /** Aún va creciendo una app, y se sabe por dónde: ver [hold]. */
    val midLaunch: Boolean get() = launchAnim?.isRunning == true && opening && !closing && !held && launchWidget < 0 && launchProgress in 0f..0.999f && !closeRect.isEmpty
    val growing: Boolean get() = grow != null && opening && !closing && !held && launchWidget < 0

    private var pictureOf: android.graphics.Bitmap? = null
    private val picture by lazy { android.graphics.RuntimeShader(PICTURE) }
    /** El sombreador retiene la imagen aunque ya no se dibuje: se le cambia por un punto. */
    private fun dropPicture() {
        if (pictureOf == null) return
        pictureOf = null
        picture.setInputShader("pic", BitmapShader(android.graphics.Bitmap.createBitmap(1, 1, android.graphics.Bitmap.Config.ARGB_8888), Shader.TileMode.CLAMP, Shader.TileMode.CLAMP))
    }
    private var meltOf: android.graphics.Bitmap? = null
    private val melt by lazy { android.graphics.RuntimeShader(MELT) }
    /** La imagen [pic] a lo ancho de [r], sin su barra de estado: la de verdad se queda quieta arriba y esta encogía con la ventana. */
    private fun pictureIn(pic: android.graphics.Bitmap, r: RectF, zoom: Float = 1f): Shader {
        if (pictureOf !== pic) {
            pictureOf = pic
            picture.setInputShader("pic", BitmapShader(pic, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply { filterMode = BitmapShader.FILTER_MODE_LINEAR })
        }
        val k = r.width() / pic.width; val px = pic.width / max(width, 1).toFloat()
        val x = r.centerX(); val y = r.centerY()
        picture.setFloatUniform("o", x - (x - r.left) * zoom, y - (y - r.top + shotCut * px * k) * zoom); picture.setFloatUniform("k", max(k * zoom, 0.001f))
        picture.setFloatUniform("bar", if (bare) 0f else insetTop * px)
        val at = if (bare) null else MusicIsland.trace()
        if (at == null) picture.setFloatUniform("pill", -1f, -1f, -1f, -1f) else picture.setFloatUniform("pill", at.left * px, at.top * px, at.right * px, at.bottom * px)
        return picture
    }

    /** La misma imagen en pequeño y desenfocada. Se calcula una vez y la guarda la tarjeta gráfica: rehacerla en cada cuadro los hacía llegar tarde. */
    private val hazeNode = RenderNode("bruma")
    private var hazeOf: android.graphics.Bitmap? = null
    private val hazePath = android.graphics.Path()
    private fun haze(c: Canvas, pic: android.graphics.Bitmap, r: RectF, zoom: Float, a: Float) {
        val hw = width / HAZE; val hh = height / HAZE
        if (!c.isHardwareAccelerated || hw < 8 || a <= 0f) return
        if (hazeOf !== pic || !hazeNode.hasDisplayList()) {
            hazeOf = pic
            hazeNode.setPosition(0, 0, hw, hh); hazeNode.pivotX = 0f; hazeNode.pivotY = 0f
            hazeNode.setUseCompositingLayer(true, null)
            val b = hw * 0.034f
            hazeNode.setRenderEffect(RenderEffect.createBlurEffect(b, b, Shader.TileMode.CLAMP))
            val n = hazeNode.beginRecording(hw, hh)
            val cut = shotCut; shotCut = 0f
            launchPaint.color = Color.BLACK; launchPaint.shader = pictureIn(pic, RectF(0f, 0f, hw.toFloat(), hh.toFloat()))
            n.drawRect(0f, 0f, hw.toFloat(), hh.toFloat(), launchPaint)
            launchPaint.shader = null; shotCut = cut
            hazeNode.endRecording()
        }
        val k = r.width() / hw; val x = r.centerX(); val y = r.centerY()
        hazeNode.alpha = a
        c.save()
        hazePath.rewind(); hazePath.addRoundRect(r, closeRadius, closeRadius, Path.Direction.CW); c.clipPath(hazePath)
        c.translate(x - (x - r.left) * zoom, y - (y - r.top + shotCut * r.width() / max(width, 1)) * zoom); c.scale(k * zoom, k * zoom)
        c.drawRenderNode(hazeNode)
        c.restore()
    }
    private fun dropHaze() { if (hazeOf != null) { hazeOf = null; hazeNode.discardDisplayList() } }

    // ---------------- Widgets ----------------

    fun setWidgetView(w: WidgetItem, id: Int, v: View) {
        removeWidgetView(id)
        widgetViews[id] = v
        widgetItems[id] = w
        // Con la ventana aún sin crear, un widget que falle al engancharse cerraría el launcher
        // sin que se pueda evitar: se espera a que exista.
        if (isAttachedToWindow) attachWidget(id) else post { attachWidget(id) }
    }

    /** Engancha la vista del widget; si su código falla, deja un aviso en su lugar. */
    private fun attachWidget(id: Int) {
        val v = widgetViews[id] ?: return
        if (v.parent != null) return
        try { addView(v, LayoutParams(1, 1)) } catch (t: Throwable) {
            val retry = WidgetGuard.recover(t)
            try { removeView(v) } catch (_: Throwable) { }
            // Si tiene remedio, este hueco se rehace enseguida.
            val e = if (retry) View(context) else WidgetGuard.errorView(context)
            if (retry) post { host.recreateWidget(id) }
            widgetViews[id] = e
            addView(e, LayoutParams(1, 1))
        }
        sceneRev++
        invalidate()
    }

    // ---------------- Una app entra en el cristal de una carpeta ----------------

    /** [from]: dónde estaba cada app que entra (la soltada y, en una carpeta nueva, también la de debajo). */
    private class Dive(val folder: FolderItem, val apps: List<AppInfo>, val from: List<RectF>) { var t = 0f; var landed = false }
    private var dive: Dive? = null
    private var diveAnim: Timeline? = null
    /** Caída hasta el cristal y todo el movimiento, en segundos a velocidad normal. */
    private val DIVE_HIT = 0.18f
    private val DIVE_S = 0.90f

    private fun playDive(v: Dive) {
        diveAnim?.cancel()
        dive = v
        diveAnim = Timeline { t, end ->
            v.t = t
            if (!v.landed && t >= DIVE_HIT) { v.landed = true; landDive(v) }
            if (end && dive === v) { dive = null; sceneRev++ }
            invalidate()
        }.also { it.start(DIVE_S, speed) }
    }

    /** Toca la superficie: la carpeta cede un poco y vuelve. */
    private fun landDive(v: Dive) {
        performHapticFeedback(HapticFeedbackConstants.GESTURE_END)
        bounce(v.folder, 0.6f)
        val r = RectF(); diveTarget(v, 0, r)
        if (!touching) { glowX = r.centerX(); glowY = r.centerY(); glow = 0.45f }
    }

    /** Sitio en pantalla de la app [i] dentro de su carpeta; false si ahí no se ve (hay demasiadas). */
    private fun diveTarget(v: Dive, i: Int, out: RectF): Boolean {
        val f = v.folder
        val r = RectF(anim[f] ?: targetRect(f, RectF())); r.offset(-scrollX0, 0f)
        val k = f.apps.indexOf(v.apps[i])
        if (k >= 0 && k < (if (f.big) f.shownApps else 9)) { miniSlot(f, r, k, out); return true }
        miniSlot(f, r, if (f.big) f.slots - 1 else 8, out)
        return false
    }

    private fun diving(f: FolderItem, a: AppInfo) = dive?.let { it.folder === f && a in it.apps } == true

    /** Cae encogiéndose hasta su sitio; al tocar el cristal se hunde, se apaga un poco y sale a flote. */
    private fun drawDive(c: Canvas) {
        val v = dive ?: return
        val to = RectF(); val r = RectF()
        for (i in v.apps.indices.reversed()) {
            val seen = diveTarget(v, i, to)
            var a = 1f
            if (v.t < DIVE_HIT) {
                val u = v.t / DIVE_HIT; val p = u * u * (1.6f - 0.6f * u)
                r.set(v.from[i])
                val s = lerp(r.width(), to.width() * 1.22f, p)
                val x = lerp(r.centerX(), to.centerX(), p); val y = lerp(r.centerY(), to.centerY(), p)
                r.set(x - s / 2f, y - s / 2f, x + s / 2f, y + s / 2f)
            } else {
                val s = v.t - DIVE_HIT
                val half = to.width() / 2f * (1f + 0.22f * exp(-7.5f * s) * kotlin.math.cos(21f * s))
                r.set(to.centerX() - half, to.centerY() - half, to.centerX() + half, to.centerY() + half)
                a = 1f - 0.38f * min(s / 0.05f, 1f) * exp(-7f * s)
                if (!seen) a *= (1f - s / 0.2f).coerceIn(0f, 1f)
            }
            if (a <= 0f) continue
            bmpPaint.alpha = (255 * a).roundToInt()
            c.drawBitmap(v.apps[i].icon, null, r, bmpPaint)
            bmpPaint.alpha = 255
        }
    }

    // ---------------- Lo que se quita se deshace en partículas ----------------

    private val dissolves = ArrayList<Dissolve>()

    /** Deshace el icono de [app] donde se ve ahora; [crush] = desinstalada. Llamar antes de quitarlo del modelo. */
    fun dissolve(app: AppInfo, crush: Boolean) {
        val m = model ?: return
        if (!canDissolve()) return
        val open = openFolder
        if (open != null) {
            val k = open.apps.indexOf(app); if (k < 0) return
            val panel = panelLayout(open, RectF()); val r = panelIcon(k, panel, RectF())
            if (!panel.contains(r.centerX(), r.centerY())) return
            if (addDissolve(app.icon, r, true, if (showLabels) app.label else null, crush)) openHole(open, k)
            return
        }
        val f = m.folderOf(app)
        if (f != null) {
            val k = f.apps.indexOf(app)
            if (k >= (if (f.big) f.shownApps else 9)) return
            if (addDissolve(app.icon, miniSlot(f, targetRect(f, RectF()), k, RectF()), false, null, crush)) openHole(f, k)
            return
        }
        val i = m.dock.indexOf(app)
        if (i >= 0) { addDissolve(app.icon, dockIcon(i, m.dock.size, RectF()), true, null, crush); return }
        val item = m.items.firstOrNull { it is AppItem && it.app === app } ?: return
        addDissolve(app.icon, targetRect(item, RectF()), false, if (showLabels) app.label else null, crush)
    }

    /** Deshace el widget que se ve en [w]. */
    fun dissolve(w: WidgetItem) {
        val v = widgetViews[w.widgetId] ?: return
        if (openFolder != null || !canDissolve() || v.width <= 1 || v.height <= 1) return
        try {
            val pic = android.graphics.Picture()
            val s = min(1f, 900f / max(v.width, v.height))
            val bw = max(1, (v.width * s).toInt()); val bh = max(1, (v.height * s).toInt())
            val pc = pic.beginRecording(bw, bh)
            pc.scale(s, s)
            val clip = Path().apply { addRoundRect(RectF(0f, 0f, v.width.toFloat(), v.height.toFloat()), radiusOf(w, RectF()) / v.scaleX, radiusOf(w, RectF()) / v.scaleX, Path.Direction.CW) }
            pc.clipPath(clip)
            v.draw(pc)
            pic.endRecording()
            val b = android.graphics.Bitmap.createBitmap(pic, bw, bh, android.graphics.Bitmap.Config.HARDWARE)
            addDissolve(b, targetRect(w, RectF()), false, null, false)
        } catch (_: Throwable) { } // código ajeno: sin efecto, pero se quita igual
    }

    private fun canDissolve() = width > 0 && !covered && android.animation.ValueAnimator.areAnimatorsEnabled()

    private fun addDissolve(b: android.graphics.Bitmap, r: RectF, fixed: Boolean, label: String?, crush: Boolean): Boolean {
        val x = if (fixed) r.centerX() else r.centerX() - scrollX0
        if (x < 0f || x > width) return false
        // Su página aguanta hasta que acabe el polvo, aunque fuera lo único que tenía.
        if (!fixed && width > 0 && HomeModel.holdPage < 0) { val pg = (r.centerX() / width).toInt(); if (pg > 0) HomeModel.holdPage = pg }
        dissolves.add(Dissolve(b, r, fixed, label, crush, d, animScale / 0.75f))
        performHapticFeedback(HapticFeedbackConstants.GESTURE_END)
        invalidate()
        return true
    }

    /** Hueco que deja en su carpeta una app que se deshace: las demás esperan a que se vaya y lo cierran. */
    private class Hole(val page: Int, val col: Int, val row: Int, val index: Int, val dust: Dissolve)
    private var hole: Hole? = null

    private fun openHole(f: FolderItem, index: Int) { hole = Hole(f.page, f.col, f.row, index, dissolves.last()) }

    private fun holeIn(f: FolderItem): Int {
        val h = hole ?: return -1
        return if (h.page == f.page && h.col == f.col && h.row == f.row) h.index else -1
    }

    /** 1 = hueco entero, 0 = ya cerrado. */
    private fun holeSize(): Float {
        val x = (((hole ?: return 0f).dust.shown - 0.5f) / 0.22f).coerceIn(0f, 1f)
        return 1f - x * x * (3f - 2f * x)
    }

    private fun mix(a: RectF, b: RectF, t: Float) = a.set(lerp(a.left, b.left, t), lerp(a.top, b.top, t), lerp(a.right, b.right, t), lerp(a.bottom, b.bottom, t))

    private fun drawDissolves(c: Canvas) {
        if (dissolves.isEmpty()) return
        val now = android.view.animation.AnimationUtils.currentAnimationTimeMillis()
        val it = dissolves.iterator()
        while (it.hasNext()) {
            val s = it.next()
            val p = s.progress(now, paused || returnProgress < 1f)
            if (p >= 1f) { it.remove(); if (hole?.dust === s) { hole = null; sceneRev++ }; continue }
            val dx = if (s.fixed) 0f else -scrollX0
            s.draw(c, p, dx)
            val a = 1f - p / 0.3f
            if (s.label != null && a > 0f) {
                val text = shortLabel(s.label, cellW - 6f * d)
                labelPaint.alpha = (255 * a).toInt()
                c.drawText(text, 0, text.length, s.rect.centerX() + dx, s.rect.bottom + 16f * d, labelPaint)
                labelPaint.alpha = 255
            }
        }
        if (dissolves.isEmpty()) releasePage()
    }

    /** Terminó el polvo: si su página se quedó vacía, se vuelve a la anterior y, ya allí, la página se quita. */
    private var releasing = false
    private fun releasePage() {
        val p = HomeModel.holdPage
        if (p < 0 || releasing) return
        val m = model
        if (m == null || m.items.any { it.page == p }) { HomeModel.holdPage = -1; return }
        releasing = true
        if (currentPage == p) goToPage(p - 1)
        postDelayed({
            releasing = false
            if (HomeModel.holdPage == p) { HomeModel.holdPage = -1; model?.let { it.compactPages(); it.save() }; refresh() }
        }, (420 * speed).toLong())
    }

    fun removeWidgetView(id: Int) {
        val v = widgetViews.remove(id)
        widgetItems.remove(id)
        widgetSizes.remove(id)
        // Desengancharlo también ejecuta código suyo.
        if (v != null) try { removeView(v) } catch (_: Throwable) { v.visibility = View.GONE }
        sceneRev++
    }

    /** Reutiliza la vista ya creada de un widget (evita volver a inflarlo al recargar). */
    fun rebindWidget(w: WidgetItem, id: Int): Boolean {
        if (!widgetViews.containsKey(id)) return false
        widgetItems[id] = w
        return true
    }

    fun widgetIds(): Set<Int> = HashSet(widgetViews.keys)

    fun clearWidgetViews() {
        for (v in widgetViews.values) removeView(v)
        widgetViews.clear(); widgetItems.clear(); widgetSizes.clear()
    }

    val cellWidthPx: Float get() { computeGeometry(); return cellW }
    val cellHeightPx: Float get() { computeGeometry(); return cellH }

    /** Ancho (dp) a partir del cual una lista se dibuja a su tamaño natural. */
    private val LIST_WIDTH = 188f

    /** Escala de una lista: usan la misma letra a cualquier ancho y en dos celdas cortan los textos, así que se preparan para un ancho cómodo y se dibujan reducidas. */
    internal fun listScale(v: View, w: Int): Float = if (v is SafeWidgetView && v.hasList) (w / (LIST_WIDTH * d)).coerceIn(0.76f, 1f) else 1f

    /** Le da su tamaño y, si cambió, se lo dice al widget. */
    private fun sizeWidget(id: Int, v: View, w: Int, h: Int, tell: Boolean) {
        val lp = v.layoutParams
        if (lp.width != w || lp.height != h) { lp.width = w; lp.height = h; v.layoutParams = lp }
        val key = (w.toLong() shl 32) or h.toLong()
        if (tell && widgetSizes[id] != key) { widgetSizes[id] = key; host.widgetResized(id, w, h) }
    }

    /**
     * La cuadrícula cambió con otra pantalla delante: todo aparece ya en su sitio, sin venir deslizándose desde el de antes. Los widgets se
     * miden aquí, y no al dibujar, para que el primer cuadro los tenga a su tamaño; también los que esperan en una pila.
     */
    fun regrid() {
        anim.clear(); filling = null
        if (width == 0) return
        computeGeometry()
        val tr = RectF()
        for ((id, v) in widgetViews) {
            val w = widgetItems[id] ?: continue
            if (v.parent == null) continue
            targetRect(w, tr)
            val tw = tr.width().roundToInt(); val k = listScale(v, tw)
            sizeWidget(id, v, (tw / k).roundToInt(), (tr.height().roundToInt() / k).roundToInt(), true)
        }
    }

    /** Coloca cada vista de widget sobre su rectángulo (animado) en pantalla. */
    private fun positionWidgets(rects: IdentityHashMap<HomeItem, RectF>, soft: Shader) {
        widgetSoft = soft
        val m = model
        val onDark = dark || photo != null && photoLight < 0.45f
        for ((id, v) in widgetViews) {
            val w = widgetItems[id] ?: continue
            if (v.parent == null) continue // aún sin enganchar: espera a que exista la ventana
            // Pila: solo se ve el actual; al deslizar, también el que entra.
            var role = 0 // 0 actual, 1 entrante
            if (id != w.widgetId) {
                if (w === stackSwipe && stackOffset != 0f && id == w.peek(if (stackOffset < 0f) 1 else -1)) role = 1
                else { v.visibility = View.INVISIBLE; continue }
            }
            val r = RectF()
            when {
                w === drag -> r.set(dragX - dragOffX, dragY - dragOffY, dragX - dragOffX + dragW, dragY - dragOffY + dragHt)
                m != null && rects.containsKey(w) -> { r.set(rects[w]!!); r.offset(-scrollX0, 0f) }
                else -> { v.visibility = View.INVISIBLE; continue }
            }
            v.visibility = View.VISIBLE
            // El tamaño real es el de destino (no el animado) para no relayoutear cada frame.
            val tr = targetRect(w, RectF())
            val tw = if (w === drag) dragW.roundToInt() else tr.width().roundToInt()
            val th = if (w === drag) dragHt.roundToInt() else tr.height().roundToInt()
            val k = listScale(v, tw)
            val lw = (tw / k).roundToInt(); val lh = (th / k).roundToInt()
            (v as? SafeWidgetView)?.let { it.contentScale = k; it.onDark = onDark; it.whiteText = !darkInk; it.corner = radiusOf(w, tr); it.edgeToEdge = isSquare(w) && !widgetGlass }
            sizeWidget(id, v, lw, lh, w !== drag)
            v.translationX = r.left
            v.translationY = r.top
            v.scaleX = r.width() / max(lw.toFloat(), 1f)
            v.scaleY = r.height() / max(lh.toFloat(), 1f)
            if (w === pulled && onGlass(w) && (v as? SafeWidgetView)?.live == null) {
                // Se estira el cristal, no las letras: el contenido flota centrado en él.
                val s = tw * pullFit / max(lw.toFloat(), 1f)
                v.scaleX = s; v.scaleY = s
                v.translationX = r.centerX() - lw * s / 2f; v.translationY = r.centerY() - lh * s / 2f
            }
            if (deepNow && w !== drag) {
                val p = deepAway(w.page); val s = PagePreview.depthScale(p)
                val cx = (p + 0.5f) * width; val cy = height / 2f
                v.translationX = cx + (v.translationX - cx) * s + PagePreview.depthShift(p, s) * width
                v.translationY = cy + (v.translationY - cy) * s
                v.scaleX *= s; v.scaleY *= s
            }
            v.pivotX = 0f; v.pivotY = 0f
            v.alpha = if (w === drag) 0.9f else if (id == launchWidget && !yielding) 0f else if (id == bornId) bornAlpha() else 1f // su contenido va en la ventana
            v.rotationX = 0f; v.rotationY = 0f; v.rotation = 0f
            (v as? SafeWidgetView)?.shine = 0f
            ((v as? SafeWidgetView)?.live as? ClockView)?.look(dark, weather)
            if (r.right > 0f && r.left < width) (v as? SafeWidgetView)?.live?.feed(soft, r.left, r.top, tilt.x, tilt.y, radiusOf(w, tr), widgetSharp, widgetVeil)
            if (w === stackSwipe && stackOffset != 0f) { poseStacked(v, role, r); if (id == launchWidget && !yielding) v.alpha = 0f }
        }
    }

    // ---------------- Pilas de widgets ----------------

    private var stackSwipe: WidgetItem? = null
    private var stackOffset = 0f
    private var stackGrab = 0f
    /** Giro pendiente de aplicar al acabar: +1 siguiente, -1 anterior, 0 vuelve a su sitio. */
    private var stackTurn = 0
    private val stackSpring = Spring { v ->
        stackOffset = v
        val w = stackSwipe
        if (w != null && stackTurn != 0 && stackLanded == 0L && abs(v) >= targetRect(w, RectF()).height()) landStack(w)
        invalidate()
    }
    init { isChildrenDrawingOrderEnabled = true; clipChildren = false }

    /** Cristal de las dos tarjetas de una pila que gira (la que sale y la que entra): vuela con cada una. */
    private val turnRect = RectF()
    private val turnAlpha = FloatArray(2)
    private val turnMatrix = Array(2) { android.graphics.Matrix() }

    /** Si un widget lleva cristal. En una pila que gira va aparte: se mueve y se desvanece con su tarjeta. */
    private fun ownGlass(w: WidgetItem, r: RectF): Boolean {
        fun needs(id: Int) = glassUnder(id)
        if (w !== stackSwipe || stackOffset == 0f) return needs(w.widgetId)
        turnRect.set(r)
        for (role in 0..1) {
            turnAlpha[role] = 0f
            if (!needs(if (role == 0) w.widgetId else w.peek(if (stackOffset < 0f) 1 else -1))) continue
            val p = turnPose(role, r.height())
            turnAlpha[role] = p.alpha
            // El cristal gira con su tarjeta, con la misma cámara que usan las vistas.
            turnCamera.save()
            turnCamera.setLocation(0f, 0f, -TURN_DEPTH / resources.displayMetrics.densityDpi)
            turnCamera.rotateX(p.rx); turnCamera.rotateY(p.ry); turnCamera.rotateZ(-p.rz)
            val mx = turnMatrix[role]
            turnCamera.getMatrix(mx)
            turnCamera.restore()
            mx.preScale(p.scale, p.scale)
            mx.preTranslate(-r.centerX(), -r.centerY())
            mx.postTranslate(r.centerX(), r.centerY() + p.dy)
        }
        return false
    }

    private class TurnPose(val dy: Float, val scale: Float, val rx: Float, val ry: Float, val rz: Float, val alpha: Float)

    // La tarjeta es una lámina de cristal: se levanta con el dedo, se tuerce por donde se agarró y sale
    // lanzada hacia atrás; la siguiente viene del fondo, se pasa un poco y tiembla hasta asentarse.
    /** Por dónde se agarró, de -1 (borde izquierdo) a 1 (derecho). */
    private var stackGrabX = 0f
    /** Fuerza del lanzamiento (0 mientras la lleva el dedo) y desde qué punto del giro se aplica. */
    private var stackPower = 0f
    private var stackFrom = 0f
    /** Momento en que la siguiente llegó a su sitio (0 = aún no). */
    private var stackLanded = 0L
    private val turnCamera = android.graphics.Camera()
    private val TURN_DEPTH get() = 5200f * d

    /** Postura de una tarjeta durante el giro: [role] 0 la que sale, 1 la que entra. */
    private fun turnPose(role: Int, h: Float): TurnPose {
        val q = abs(stackOffset) / max(h, 1f)
        val t = q.coerceIn(0f, 1f)
        val side = if (stackOffset < 0f) -1f else 1f
        fun smooth(a: Float, b: Float): Float { val x = ((t - a) / (b - a)).coerceIn(0f, 1f); return x * x * (3f - 2f * x) }
        if (role == 0) {
            if (stackLanded != 0L) return TurnPose(0f, 0.5f, 0f, 0f, 0f, 0f)
            val arc = sin(PI * t).toFloat()
            val go = stackPower * smooth(stackFrom, min(stackFrom + 0.4f, 1f))
            return TurnPose(side * arc * h * (0.40f + 0.28f * go), lerp(1f, 0.5f, smooth(0.08f, 1f)),
                -side * (arc * 24f + smooth(0.2f, 0.95f) * 46f * (0.6f + 0.4f * go)),
                stackGrabX * arc * (9f + 9f * go), side * stackGrabX * arc * (6f + 8f * go), 1f - smooth(0.44f, 0.74f))
        }
        // Ya en su sitio, lo que le sobra o le falta al muelle es el temblor.
        if (stackLanded != 0L) {
            val o = (q - 1f).coerceIn(-0.25f, 0.25f)
            return TurnPose(side * o * h * 0.22f, 1f + o * 0.30f, -side * o * 60f, stackGrabX * o * 34f, side * stackGrabX * o * 16f, 1f)
        }
        val k = smooth(0f, 1f)
        return TurnPose(-side * (1f - k) * h * 0.10f, lerp(0.70f, 1f, k), side * (1f - k) * 20f, 0f, 0f, smooth(0.05f, 0.5f))
    }

    /** Destello que cruza la tarjeta, de 0 a 1 (fuera de ahí no se ve): al lanzarse y al llegar. */
    private fun turnShine(role: Int, h: Float): Float {
        if (role == 0) return if (stackPower > 0f) ((abs(stackOffset) / max(h, 1f) - stackFrom * 0.5f) / 0.7f).coerceIn(0f, 1f) else 0f
        return if (stackLanded != 0L) ((SystemClock.uptimeMillis() - stackLanded) / 420f).coerceIn(0f, 1f) else 0f
    }

    /** La siguiente acaba de llegar: golpe en el dedo. El brillo es solo de su tarjeta ([turnShine]); lo de alrededor no cambia. */
    private fun landStack(w: WidgetItem) {
        stackLanded = SystemClock.uptimeMillis()
        performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
    }

    /** El dedo bajó sobre una pila. */
    private var stackTouch = false

    private fun grabStack(w: WidgetItem, e: MotionEvent) {
        endStackTurn()
        stackSwipe = w; stackGrab = e.y
        val r = targetRect(w, RectF()); r.offset(-scrollX0, 0f)
        stackGrabX = ((e.x - r.centerX()) / max(r.width() / 2f, 1f)).coerceIn(-1f, 1f)
        followStack(closeMove)
    }

    private fun handleStackSwipe(e: MotionEvent, w: WidgetItem) {
        when (e.actionMasked) {
            MotionEvent.ACTION_MOVE -> {
                velocity?.addMovement(e)
                stackOffset = e.y - stackGrab
                invalidate()
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                touching = false
                val h = max(targetRect(w, RectF()).height(), 1f)
                velocity?.addMovement(e)
                velocity?.computeCurrentVelocity(1000)
                val vy = velocity?.yVelocity ?: 0f
                val flung = abs(vy) > 350f * d
                // Con impulso manda su sentido; sin él, lo que se haya recorrido.
                val go = e.actionMasked == MotionEvent.ACTION_UP && stackOffset != 0f &&
                    if (flung) vy * stackOffset > 0f else abs(stackOffset) > h * 0.3f
                val dir = if (stackOffset < 0f) 1 else -1
                stackTurn = if (go) dir else 0
                if (go) performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                stackPower = if (go) (abs(vy) / (2600f * d)).coerceIn(0.35f, 1f) else 0f
                stackFrom = (abs(stackOffset) / h).coerceIn(0f, 0.6f)
                // Al lanzarla, la siguiente llega con rebote; si se arrepiente, vuelve sin él.
                if (go) stackSpring.start(stackOffset, -dir * h, vy.coerceIn(-5f * h, 5f * h), 0.6f * speed, 0.5f, h * 0.002f) { endStackTurn() }
                else stackSpring.start(stackOffset, 0f, vy, 0.5f * speed, 1f, 0.5f) { endStackTurn() }
            }
        }
    }

    /** La vuelta terminó: el que llegó al frente pasa a ser el actual. */
    private fun endStackTurn() {
        stackSpring.cancel()
        val w = stackSwipe
        if (w != null && stackTurn != 0) { w.rotate(stackTurn); host.stackRotated() }
        stackTurn = 0; stackOffset = 0f; stackSwipe = null
        stackPower = 0f; stackLanded = 0L
        invalidate()
    }

    /**
     * El widget que se ve delante en [w]. En una pila recién deslizada el nuevo ya está a la vista y se puede tocar, pero hasta que el rebote
     * se apaga el actual sigue siendo el anterior: la app se apuntaba a ese y, al cerrarla, no encontraba a dónde volver.
     */
    private fun frontOf(w: WidgetItem): Int =
        if (w === stackSwipe && stackTurn != 0 && abs(stackOffset) > targetRect(w, RectF()).height() * 0.5f) w.peek(stackTurn) else w.widgetId
    /** Se abre algo desde el widget [id]: si su pila aún rebotaba, ya ha llegado. */
    private fun settleStack(id: Int) { if (stackTurn != 0 && stackSwipe?.peek(stackTurn) == id) endStackTurn() }

    /**
     * El de delante sale en el sentido del dedo, volcándose hacia atrás, y a mitad de camino pasa
     * por detrás del siguiente, que se acerca hasta ocupar su sitio.
     */
    private fun poseStacked(v: View, role: Int, r: RectF) {
        val h = max(r.height(), 1f)
        v.pivotX = v.layoutParams.width / 2f; v.pivotY = v.layoutParams.height / 2f
        // El contenido puede ir reducido (listas en dos celdas): se centra y se respeta su escala.
        val k = v.scaleX
        v.translationX = r.centerX() - v.pivotX
        val top = r.centerY() - v.pivotY
        v.cameraDistance = TURN_DEPTH
        val p = turnPose(role, h)
        v.translationY = top + p.dy
        v.rotationX = p.rx; v.rotationY = p.ry; v.rotation = p.rz
        v.scaleX = p.scale * k; v.scaleY = p.scale * k
        v.alpha = p.alpha
        (v as? SafeWidgetView)?.shine = turnShine(role, h)
    }

    /** En una pila que gira, los dos widgets se dibujan al final y en su orden de profundidad. */
    override fun getChildDrawingOrder(childCount: Int, drawingPosition: Int): Int {
        val w = stackSwipe ?: return drawingPosition
        val front = indexOfChild(widgetViews[w.widgetId])
        val next = indexOfChild(widgetViews[w.peek(if (stackOffset < 0f) 1 else -1)])
        if (front < 0 || next < 0 || front == next) return drawingPosition
        val turned = abs(stackOffset) > targetRect(w, RectF()).height() * 0.5f
        if (drawingPosition == childCount - 1) return if (turned) next else front
        if (drawingPosition == childCount - 2) return if (turned) front else next
        var i = drawingPosition
        val lo = min(front, next); val hi = max(front, next)
        if (i >= lo) i++
        if (i >= hi) i++
        return i
    }

    /** Puntos verticales junto a una pila de widgets. */
    private fun drawStackDots(c: Canvas, w: WidgetItem, r: RectF) {
        val n = w.stackSize
        if (n <= 1) return
        val gap = 7f * d; val rad = 2.4f * d
        val x = r.right + 5f * d
        var y = r.centerY() - (n - 1) * gap / 2f
        // El actual es siempre el primero de la rotación lógica: se marca su índice original.
        var cur = w.stackIndexHint
        if (w === stackSwipe && abs(stackOffset) > r.height() * 0.5f) cur = (cur + (if (stackOffset < 0f) 1 else n - 1)) % n
        for (i in 0 until n) {
            fallbackPaint.color = if (i == cur) (if (darkInk) 0xCC000000.toInt() else 0xF2FFFFFF.toInt()) else (if (darkInk) 0x40000000 else 0x73FFFFFF)
            c.drawCircle(x, y, rad, fallbackPaint); y += gap
        }
    }

    /**
     * Si el gesto vertical que empezó en el widget es para su lista: cae sobre ella y le queda recorrido
     * hacia [dir] (1 = ver lo de abajo). En una pila, el borde derecho, junto a los puntos, siempre la gira.
     */
    private fun listTakes(dir: Int): Boolean {
        val w = widgetAt(downX, downY) ?: return false
        val v = widgetViews[w.widgetId] as? SafeWidgetView ?: return false
        val r = targetRect(w, RectF()); r.offset(-scrollX0, 0f)
        if (w.stack.isNotEmpty() && downX > r.right - STACK_EDGE * d) return false
        val k = max(v.scaleX, 0.1f)
        return try { v.canScrollAt((downX - r.left) / k, (downY - r.top) / k, dir) } catch (_: Throwable) { false }
    }
    private val STACK_EDGE = 34f

    /** El dedo agarró algo de un widget en vivo (no en el borde con que se gira una pila). */
    private fun liveTakes(): Boolean {
        val w = widgetAt(downX, downY) ?: return false
        if ((widgetViews[w.widgetId] as? SafeWidgetView)?.live?.holding != true) return false
        return w.stack.isEmpty() || downX <= targetRect(w, RectF()).right - scrollX0 - STACK_EDGE * d
    }

    private fun widgetAt(x: Float, y: Float): WidgetItem? {
        val m = model ?: return null
        val r = RectF()
        for (it in m.items) {
            if (it !is WidgetItem) continue
            targetRect(it, r); r.offset(-scrollX0, 0f)
            if (r.contains(x, y)) return it
        }
        return null
    }

    fun startResize(w: HomeItem) {
        resizing = w; resizeEdge = -1
        host.dismissMenus()
        performHapticFeedback(HapticFeedbackConstants.CONFIRM)
        invalidate()
    }

    fun stopResize() {
        if (resizing == null) return
        (resizing as? AppItem)?.let { quickResize = false; resizing = null; resizeEdge = -1; foldSprout(it); return }
        resizing = null; resizeEdge = -1; resizeBase = null
        model?.compactPages()
        model?.save()
        invalidate()
    }

    // ---------------- Tirón del cristal ----------------

    /**
     * Elemento que se estira con un tirador: el borde agarrado sigue al dedo, el cristal se
     * adelgaza por los otros lados y, al soltarlo, tiembla hasta quedarse en su tamaño.
     */
    private var pulled: HomeItem? = null
    private var pullEdge = -1
    /** Bordes actuales (izquierda, arriba, derecha, abajo) en coordenadas de contenido, y su velocidad. */
    private val pullAt = FloatArray(4)
    private val pullV = FloatArray(4)
    private val pullGoal = FloatArray(4)
    /** Dónde quiere el dedo el borde, dónde se agarró respecto a él y su posición a lo largo del borde. */
    private var pullFinger = 0f
    private var pullGrab = 0f
    private var pullAlong = 0f
    private var pullSide = 0f
    /** No hay sitio para el tamaño que se pide: el cristal cede mucho menos. */
    private var pullBlocked = false
    /** 0..1: cuánto se aleja el borde de su sitio. */
    private var pullTense = 0f
    private var pullFit = 1f
    private var pullRadius = 0f
    private var ringAmt = 1f
    private val pullHeld: Boolean get() = pulled != null && resizeEdge >= 0
    /** El marco del tamaño: se aparta mientras el propio cristal hace de borde. */
    private fun ringGoal(w: HomeItem) = if (pulled === w && onGlass(w) && (pullHeld || pullTense > 0.05f)) 0f else 1f
    /** En el modo Tamaño algo se mueve: el dedo en un tirador, el cristal volviendo, la onda o el marco. Sin esto se
     *  pedían cuadros a 120 Hz todo el rato que el modo estuviera abierto, aunque nada cambiara. */
    private val resizeMoving: Boolean get() {
        val w = resizing ?: return false
        return resizeEdge >= 0 || pulled != null || pulseT >= 0f || ringAmt != ringGoal(w)
    }

    /** Onda que sale del borde al cambiar de tamaño o al soltar. Segundos desde que salió; < 0, ninguna. */
    private var pulseT = -1f
    private var pulseX = 0f
    private var pulseY = 0f
    private var pulsePush = 0f
    private val PULSE_S = 0.8f

    private fun startPull(w: HomeItem, x: Float, y: Float) {
        val r = RectF(anim[w] ?: targetRect(w, RectF()))
        if (pulled !== w) {
            pullV.fill(0f); pullFit = 1f; pullRadius = radiusOf(w, r)
            pullAt[0] = r.left; pullAt[1] = r.top; pullAt[2] = r.right; pullAt[3] = r.bottom
        }
        pulled = w; pullEdge = resizeEdge; pullBlocked = false; pullLanding = false
        val across = pullEdge == 0 || pullEdge == 2
        pullGrab = pullAt[pullEdge] - if (across) x + scrollX0 else y
        pullSide = if (across) r.centerY() else r.centerX()
        movePull(x, y)
    }

    private fun movePull(x: Float, y: Float) {
        val across = pullEdge == 0 || pullEdge == 2
        pullFinger = pullGrab + if (across) x + scrollX0 else y
        pullAlong = if (across) y else x + scrollX0
    }

    /** Lanza una onda desde el borde agarrado. */
    private fun pulse(push: Float) {
        val across = pullEdge == 0 || pullEdge == 2
        pulseX = if (across) pullAt[pullEdge] else pullSide
        pulseY = if (across) pullSide else pullAt[pullEdge]
        pulsePush = push; pulseT = 0f
    }

    private fun canGrow(w: HomeItem) = when (pullEdge) {
        0 -> w.col > 0 && w.spanX < w.maxX
        1 -> w.row > firstRow(w.page) && w.spanY < w.maxY
        2 -> w.col + w.spanX < cols && w.spanX < w.maxX
        else -> w.row + w.spanY < rows && w.spanY < w.maxY
    }

    /** Un paso del cristal de [w] hacia [t], su sitio. */
    private fun pullStep(w: HomeItem, t: RectF): RectF {
        val held = pullHeld
        val across = pullEdge == 0 || pullEdge == 2
        pullGoal[0] = t.left; pullGoal[1] = t.top; pullGoal[2] = t.right; pullGoal[3] = t.bottom
        val home = pullGoal[pullEdge]
        val bud = w is AppItem; val ex = if (quickRight) 2 else 0; val ey = if (quickBottom) 3 else 1
        if (held && bud) {
            // Un icono: los dos lados de la esquina van con el dedo, con algo de imán hacia el tamaño que se quedaría.
            val least = iconPx * 0.92f
            pullGoal[ex] = lerp(budX, t.let { if (quickRight) it.right else it.left }, 0.3f)
            pullGoal[ey] = lerp(budY, t.let { if (quickBottom) it.bottom else it.top }, 0.3f)
            pullGoal[ex] = if (quickRight) max(pullGoal[ex], t.left + least) else min(pullGoal[ex], t.right - least)
            pullGoal[ey] = if (quickBottom) max(pullGoal[ey], t.top + least) else min(pullGoal[ey], t.bottom - least)
        } else if (held) {
            // Hasta el siguiente tamaño el borde va pegado al dedo; más allá cede cada vez menos.
            val dir = if (pullEdge < 2) -1f else 1f
            val out = (pullFinger - home) * dir
            val room = if (out > 0f) canGrow(w) else (if (across) w.spanX else w.spanY) > 1
            val free = if (!room) 0f else (if (across) cellW else cellH) * if (pullBlocked) 0.12f else 0.7f
            val far = abs(out); val over = max(far - free, 0f); val give = 30f * d
            val go = min(far, free) + (1f - 1f / (over * 0.55f / give + 1f)) * give
            pullGoal[pullEdge] = home + dir * if (out < 0f) -go else go
        }
        // Lo que se estira por un lado se adelgaza por el otro, como una gota.
        val len = if (across) pullAt[2] - pullAt[0] else pullAt[3] - pullAt[1]
        val len0 = if (across) t.width() else t.height()
        val thin = ((len / max(len0, 1f) - 1f) * 0.2f).coerceIn(-0.05f, 0.05f) * (if (across) t.height() else t.width()) * 0.5f
        val a = if (across) 1 else 0
        if (!bud) { pullGoal[a] += thin; pullGoal[a + 2] -= thin }

        val steps = 4; val dt = frames60 / 60f / steps
        var moving = held
        for (i in 0..3) {
            val mine = held && (i == pullEdge || bud && i == ey)
            val om = 6.2832f / if (mine) 0.10f else 0.40f
            val z = if (mine) 1f else if (bud) 0.78f else if (pullLanding) 0.55f else 0.42f
            for (s in 0 until steps) {
                pullV[i] += (om * om * (pullGoal[i] - pullAt[i]) - 2f * z * om * pullV[i]) * dt
                pullAt[i] += pullV[i] * dt
            }
            if (abs(pullGoal[i] - pullAt[i]) > 0.4f || abs(pullV[i]) > 5f * d) moving = true
        }
        pullTense = (abs(pullAt[pullEdge] - home) / (34f * d)).coerceIn(0f, 1f)
        val rad = radiusOf(w, t)
        pullRadius += (rad - pullRadius) * ease(0.22f)
        val lo = (if (across) t.top else t.left) + rad; val hi = (if (across) t.bottom else t.right) - rad
        val mid = (lo + hi) / 2f
        pullSide += ((if (held && hi > lo) pullAlong.coerceIn(lo, hi) else mid) - pullSide) * ease(0.3f)
        val r = anim.getOrPut(w) { RectF() }
        r.set(pullAt[0], pullAt[1], pullAt[2], pullAt[3])
        val fit = min(r.width() / max(t.width(), 1f), r.height() / max(t.height(), 1f))
        pullFit += (fit - pullFit) * ease(0.38f)
        if (!moving && abs(pullFit - 1f) < 0.003f && abs(pullRadius - rad) < 0.5f) { r.set(t); pulled = null; pullTense = 0f }
        else { settling = true; rectsSettling = true }
        return r
    }

    /** [w] aterriza donde se soltó: la tarjeta llega a su sitio temblando y una onda la cruza. */
    private fun landPull(w: HomeItem) {
        val r = anim[w] ?: return
        pullLanding = true; pulled = w; pullEdge = 3; pullBlocked = false
        pullV.fill(0f); pullFit = 1f; pullRadius = radiusOf(w, r); pullTense = 0f
        pullAt[0] = r.left; pullAt[1] = r.top; pullAt[2] = r.right; pullAt[3] = r.bottom
    }
    private var pullLanding = false

    // ---------------- Gota que lleva lo que se arrastra ----------------

    /** Lo que se lleva (o se acaba de soltar) dentro de una gota de cristal. */
    private var carried: HomeItem? = null
    private val carryRect = RectF()
    private var carryAmt = 0f
    private var carryV = 0f
    /** La cola de la gota: sigue al centro con retraso. */
    private var tailX = 0f
    private var tailY = 0f
    private var tailVX = 0f
    private var tailVY = 0f
    private val carryGlass = GlassMaterial(GlassMaterial.TWO)
    private val carryNode = RenderNode("hg-carry")
    private var carrySoft: Shader? = null

    private fun stepCarry() {
        val dg = drag ?: panelHeld
        if (dg != null && carried !== dg) {
            carried = dg; carryAmt = 0f; carryV = 0f; tailVX = 0f; tailVY = 0f
            tailX = dragX - dragOffX + dragW / 2f; tailY = dragY - dragOffY + dragHt / 2f
        }
        val it = carried ?: return
        if (dg != null) {
            val sc = if (it is WidgetItem) 1f else 1.1f
            val l = dragX - dragOffX * sc; val t = dragY - dragOffY * sc
            carryRect.set(l, t, l + dragW * sc, t + dragHt * sc)
        } else {
            val at = anim[it]
            val slot = if (it is AppItem) panelPos[it.app] else null
            if (at != null) { carryRect.set(at); carryRect.offset(-scrollX0, 0f) }
            else if (slot != null) carryRect.set(slot.x - folderScroll, slot.y, slot.x - folderScroll + iconPx, slot.y + iconPx)
            else { carried = null; return }
        }
        val goal = if (dg != null && drawerAmt < 0.01f) 1f else 0f
        val cx = carryRect.centerX(); val cy = carryRect.centerY()
        val steps = 4; val dt = frames60 / 60f / steps
        val om = 6.2832f / if (goal > 0f) 0.34f else 0.20f; val z = if (goal > 0f) 0.5f else 1f
        val ot = 6.2832f / 0.30f
        for (s in 0 until steps) {
            carryV += (om * om * (goal - carryAmt) - 2f * z * om * carryV) * dt; carryAmt += carryV * dt
            tailVX += (ot * ot * (cx - tailX) - 1.3f * ot * tailVX) * dt; tailX += tailVX * dt
            tailVY += (ot * ot * (cy - tailY) - 1.3f * ot * tailVY) * dt; tailY += tailVY * dt
        }
        // Sin soltarse del todo: la cola nunca queda más lejos que su cuello.
        val far = hypot(tailX - cx, tailY - cy); val most = iconPx * 1.05f
        if (far > most) { tailX = cx + (tailX - cx) * most / far; tailY = cy + (tailY - cy) * most / far }
        if (dg == null && carryAmt < 0.02f) { carried = null; return }
        settling = true
        if (openFolder == null) rectsSettling = true // con una carpeta delante el escritorio no cambia
    }

    // ---------------- Cambio de página: marea ----------------

    /** Lo que está cerca del dedo va primero y lo demás lo sigue con un retraso mínimo, como si flotara. */
    private val tideOn: Boolean get() = pageFx == PagePreview.TIDE
    /** Transición elegida entre páginas (ver [PagePreview]). */
    var pageFx = PagePreview.TIDE
    /** Pasando de página con profundidad: cada una se dibuja a su tamaño. */
    private var deepNow = false
    /** Página que se está dibujando aparte, [ALL] = todo de una vez o [LOOSE] = solo lo que no es de ninguna (el dock). */
    private val ALL = Int.MIN_VALUE
    private val LOOSE = Int.MIN_VALUE + 1
    private var onlyPage = ALL
    private var deepS = 1f
    private fun deepAway(page: Int) = page - scrollX0 / width

    /** La página, con retraso: la sigue con un muelle. */
    private var tideS = 0f
    private var tideV = 0f
    /** Píxeles de retraso ahora mismo; 0 = todo en su sitio. */
    private var tide = 0f
    private var tideX = 0f
    private var tideY = 0f

    private fun stepTide() {
        if (!tideOn || isDragging) { tideS = scrollX0; tideV = 0f; tide = 0f; return }
        if (tide == 0f) { tideX = touchX; tideY = touchY }
        else if (touching) { val k = ease(0.3f); tideX += (touchX - tideX) * k; tideY += (touchY - tideY) * k }
        val steps = 4; val dt = frames60 / 60f / steps / speed
        // Poco freno: se pasa de su sitio y vuelve, una vez que se nota y otra que apenas.
        val om = 6.2832f / 0.27f
        for (s in 0 until steps) { tideV += (om * om * (scrollX0 - tideS) - 2f * 0.4f * om * tideV) * dt; tideS += tideV * dt }
        tide = scrollX0 - tideS
        if (abs(tide) < 0.5f && abs(tideV) < 20f) { tideS = scrollX0; tideV = 0f; tide = 0f }
        else { settling = true; rectsSettling = true }
    }

    /** Cuánto va por detrás lo que está en ([x], [y]) de la pantalla. Hacia el dedo cede menos: nada llega a tocarse. */
    private fun tideAt(x: Float, y: Float): Float {
        if (tide == 0f) return 0f
        val far = min(abs(x - tideX) / cellW + 0.35f * abs(y - tideY) / cellH, 6f)
        val most = (if ((x - tideX) * tide < 0f) 5f else 13f) * d
        return far * most * kotlin.math.tanh(tide * 0.25f / most)
    }

    /**
     * Lo que se ensancha (o se encoge) lo que está en ([x], [y]): lo mismo que se abren los huecos de su alrededor, como si todo fuera una
     * sola pieza de gelatina. Lo que hay bajo el dedo no cambia.
     */
    private fun jellyAt(x: Float, y: Float): Float {
        if (tide == 0f) return 0f
        val most = (if ((x - tideX) * tide < 0f) 5f else 13f) * d
        val side = ((x - tideX) / cellW).coerceIn(-1f, 1f)
        return (side * most * kotlin.math.tanh(tide * 0.25f / most) / cellW * 1.15f).coerceIn(-0.13f, 0.17f)
    }
    /** Corre y estira [r], que está en la pantalla más [off]; lo que gana de ancho lo pierde en parte de alto. */
    private fun jelly(r: RectF, off: Float) {
        val x = r.centerX() - off; val y = r.centerY(); val g = jellyAt(x, y)
        val cx = r.centerX() + tideAt(x, y); val hw = r.width() * (1f + g) / 2f; val hh = r.height() * (1f - 0.55f * g) / 2f
        r.set(cx - hw, y - hh, cx + hw, y + hh)
    }

    /** Muestra la transición: la página se asoma a la vecina y vuelve. */
    fun showTransition() {
        if (width == 0 || isBehind) return
        val page = currentPage; val way = if (page + 1 < pageCount) 1f else -1f
        touchX = if (way > 0) width * 0.85f else width * 0.15f; touchY = height * 0.5f
        scrollAnim.cancel()
        scrollAnim.start(scrollX0 + way, page * width.toFloat(), 0f, 0.1f) // deja el muelle parado en la página
        val v = android.animation.ValueAnimator.ofFloat(0f, 1f)
        v.duration = dur(900); v.interpolator = LinearInterpolator()
        v.addUpdateListener { a ->
            if (touching || scrollAnim.isRunning) { v.cancel(); if (!touching) goToPage(page); return@addUpdateListener }
            val f = sin(a.animatedFraction * PI.toFloat()); scrollX0 = page * width + way * width * 0.55f * f * f; invalidate()
        }
        postDelayed({ if (!touching) { scrollAnim.cancel(); v.start() } }, 220)
    }

    // ---------------- Hacia las recientes desde el escritorio ----------------

    /** Cuánto se aleja el escritorio con el dedo que sube desde la barra, de 0 a 1. */
    var lift = 0f
        private set
    private val liftBack = Spring { v -> lift = v; invalidate() }
    fun liftTo(p: Float) { liftBack.cancel(); if (lift != p) { lift = p; invalidate() } }
    /** El dedo se soltó sin ir a ningún sitio: vuelve a su tamaño. */
    fun liftDone() { if (lift > 0f) liftBack.start(lift, 0f, 0f, 0.32f * speed, 0.85f, 0.004f) }

    // ---------------- Pellizco: opciones rápidas ----------------

    private var pinching = false
    private var pinchFrom = 0f
    private var pinchAmt = 0f
    private val pinchBack = Spring { v -> pinchAmt = v; invalidate() }

    private fun spread(e: MotionEvent) = if (e.pointerCount < 2) 0f else hypot(e.getX(0) - e.getX(1), e.getY(0) - e.getY(1))

    private fun canPinch() = !isDragging && panelApp == null && resizing == null && menuEntries == null && openFolder == null && !covered &&
        stackSwipe == null && !dragH && !dragV && !longFired && launchProgress < 0f && returnProgress >= 1f

    /** El escritorio se encoge un poco con los dedos; al juntarlos lo bastante salen las opciones. */
    private fun handlePinch(e: MotionEvent) {
        lastInteraction = SystemClock.elapsedRealtime()
        when (e.actionMasked) {
            MotionEvent.ACTION_MOVE -> if (pinchFrom > 0f && e.pointerCount >= 2) {
                val closer = (pinchFrom - spread(e)).coerceAtLeast(0f)
                val need = max(pinchFrom * 0.28f, 44f * d)
                pinchAmt = min(closer / need, 1f)
                if (closer >= need) {
                    pinchFrom = 0f
                    performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
                    pinchBack.start(pinchAmt, 0f, 0f, 0.34f * speed, 0.8f, 0.004f)
                    menuHit = HitEmpty; host.longPressEmpty((e.getX(0) + e.getX(1)) / 2f, (e.getY(0) + e.getY(1)) / 2f)
                }
                invalidate()
            }
            MotionEvent.ACTION_POINTER_UP, MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (pinchFrom > 0f) { pinchFrom = 0f; pinchBack.start(pinchAmt, 0f, 0f, 0.34f * speed, 0.8f, 0.004f) }
                if (e.actionMasked != MotionEvent.ACTION_POINTER_UP) pinching = false
            }
        }
    }

    // ---------------- Una carpeta que acoge el icono que tiene encima ----------------

    /** Cuánto se abre hacia el icono (muelle) y hacia dónde: [cuánto, velocidad, dx, dy]. */
    private val merges = IdentityHashMap<HomeItem, FloatArray>()
    /** 1 = el icono que se lleva ya lo sujeta el cristal de la carpeta. */
    private var mergeAmt = 0f
    private val mergeGlass = GlassMaterial(GlassMaterial.TWO)

    /** Donde se dibuja lo que se lleva, sin contar lo que encoge sobre una carpeta. */
    private fun heldRect(out: RectF): RectF {
        val l = dragX - dragOffX * 1.1f; val t = dragY - dragOffY * 1.1f
        out.set(l, t, l + dragW * 1.1f, t + dragHt * 1.1f)
        return out
    }

    private fun stepMerges() {
        val over = if (isDragging) hoverMerge else null
        val falling = dive?.takeIf { !it.landed }?.folder
        if (over != null && merges[over] == null) merges[over] = FloatArray(4)
        mergeAmt = 0f
        if (merges.isEmpty()) return
        val r = RectF()
        val steps = 4; val dt = frames60 / 60f / steps
        val it = merges.entries.iterator()
        while (it.hasNext()) {
            val (item, s) = it.next()
            val open = item === over || item === falling
            val om = 6.2832f / if (open) 0.36f else 0.26f; val z = if (open) 0.62f else 0.9f
            val was = s[0]
            for (k in 0 until steps) { s[1] += (om * om * ((if (open) 1f else 0f) - s[0]) - 2f * z * om * s[1]) * dt; s[0] += s[1] * dt }
            if (item === over) {
                // El cristal sigue al icono.
                r.set(anim[item] ?: targetRect(item, r)); r.offset(-scrollX0, 0f)
                val cx = r.centerX(); val cy = r.centerY(); heldRect(r)
                val k = if (was < 0.02f) 1f else ease(0.4f)
                s[2] += (r.centerX() - cx - s[2]) * k; s[3] += (r.centerY() - cy - s[3]) * k
                // Ya está abierta: no al cruzarla de paso.
                if (was < 0.7f && s[0] >= 0.7f) performHapticFeedback(HapticFeedbackConstants.SEGMENT_TICK)
            }
            if (!open && s[0] < 0.004f && abs(s[1]) < 0.05f) { it.remove(); continue }
            mergeAmt = max(mergeAmt, s[0].coerceIn(0f, 1f))
        }
        settling = true; rectsSettling = true
    }

    /** La carpeta crece un poco y se inclina hacia el icono. */
    private fun leaned(item: HomeItem, r: RectF): RectF {
        val s = merges[item] ?: return r
        if (item !is FolderItem) return r
        val grow = iconPx * 0.045f * s[0]
        val out = RectF(r); out.inset(-grow, -grow); out.offset(s[2] * 0.05f * s[0], s[3] * 0.05f * s[0])
        return out
    }

    /** Su cristal y el que rodea al icono son una misma gota: se estira al acercarse y vuelve al alejarse. */
    private fun drawMergeGlass(c: Canvas, rects: IdentityHashMap<HomeItem, RectF>, soft: Shader, glowNow: Float) {
        val blob = RectF()
        for ((item, s) in merges) {
            val r = RectF(rects[item] ?: continue); r.offset(-scrollX0, 0f)
            if (r.right < -cellW || r.left > width + cellW) continue
            val a = s[0].coerceIn(0f, 1.2f)
            if (item is AppItem) { val g = iconPx * (0.07f - 0.15f * a); r.inset(g, g) } // asoma bajo el icono
            val rad = if (item is AppItem) r.width() * 0.3f else if (item === pulled) pullRadius else radiusOf(item, r)
            val half = iconPx * 0.54f * a
            val x = r.centerX() + s[2] * min(a, 1f); val y = r.centerY() + s[3] * min(a, 1f)
            val g = mergeGlass
            g.clear(); g.add(r, rad)
            if (half > 2f * d) { blob.set(x - half, y - half, x + half, y + half); g.add(blob, half * 0.62f); r.union(blob) }
            g.mergePx = 22f * d * a
            prepareGlass(g, soft, glowNow * (1f - 0.62f * min(a, 1f)), bulge * (1f - min(a, 1f))) // claro, no blanco
            val pad = 72f + bulge + g.mergePx / 4f
            c.drawRect(r.left - pad, r.top - pad, r.right + pad, r.bottom + pad, glassPaint)
        }
    }

    /** Bajo un icono, una lente que dobla el escritorio; una tarjeta lleva su propio cristal. */
    private fun drawCarry(c: Canvas) {
        val it = carried ?: return
        val main = RectF(carryRect); val g = carryGlass
        val dx = tailX - main.centerX(); val dy = tailY - main.centerY()
        val lag = min(hypot(dx, dy) / iconPx, 1f)
        g.clear(); g.dark = dark; g.glowStrength = 0f; g.dropStrength = 0f
        g.mergePx = (6f + 26f * lag) * d
        if (it !is AppItem) {
            if (!onGlass(it)) return
            val soft = carrySoft ?: return
            val tail = RectF(main); tail.inset(main.width() * 0.07f, main.height() * 0.07f); tail.offset(dx * 0.6f, dy * 0.6f)
            val rad = radiusOf(it, main)
            g.fromX = 0f; g.fromY = 0f
            g.add(main, rad); g.add(tail, rad)
            g.refractPx = refractDp * d; g.bezelPx = 12f * d; g.tint = tint * 0.6f; g.chroma = 0.09f; g.shadow = 1f
            glassPaint.shader = g.paintShader(soft, tilt.x, tilt.y)
            main.union(tail); val pad = 72f + 10f * d
            c.drawRect(main.left - pad, main.top - pad, main.right + pad, main.bottom + pad, glassPaint)
            return
        }
        val a = carryAmt * (1f - mergeAmt) // sobre una carpeta lo sujeta el cristal de ella
        if (a <= 0.02f) return
        val out = 10f * d * a
        main.inset(-out, -out)
        val half = main.width() * 0.29f * min(a, 1f)
        val tail = RectF(tailX - half, tailY - half, tailX + half, tailY + half)
        val area = RectF(main); area.union(tail); area.inset(-26f * d, -26f * d)
        val l = floor(area.left / 32f).toInt() * 32; val t = floor(area.top / 32f).toInt() * 32
        val r = ceil(area.right / 32f).toInt() * 32; val b = ceil(area.bottom / 32f).toInt() * 32
        val rad = iconPx * 0.31f + out
        main.offset(-l.toFloat(), -t.toFloat()); tail.offset(-l.toFloat(), -t.toFloat())
        g.add(main, rad); g.add(tail, half)
        g.refractPx = 30f * d; g.bezelPx = 15f * d; g.tint = if (dark) 0.05f else 0.08f; g.chroma = 0.16f; g.shadow = 0.9f
        carryNode.setPosition(l, t, r, b)
        g.fromX = l.toFloat(); g.fromY = t.toFloat()
        carryNode.setRenderEffect(g.effect(0f, tilt.x, tilt.y))
        carryNode.alpha = min(a * 2.5f, 1f)
        val rc = carryNode.beginRecording(r - l, b - t)
        rc.translate(-l.toFloat(), -t.toFloat())
        if (isBehind) {
            // Con la carpeta abierta: el escritorio desenfocado y, encima, la propia carpeta.
            rc.drawRenderNode(bgNode)
            if (depth < 0.3f) rc.drawRenderNode(contentNode)
            sceneSoft.repeat(rc)
            if (openFolder != null && panelScene.hasDisplayList()) rc.drawRenderNode(panelScene)
        } else {
            rc.drawRenderNode(pageNode)
            super.dispatchDraw(rc) // los widgets también se ven a través
        }
        carryNode.endRecording()
        c.drawRenderNode(carryNode)
        // Ya suelto, el icono de verdad está debajo: se repite encima para que la lente no lo deforme.
        if (drag == null && panelHeld == null) c.drawBitmap((it as AppItem).app.icon, null, carryRect, bmpPaint)
    }

    private fun pulseForce(): Float =
        if (pulseT < 0f) 0f else 0.5f * pulsePush * min(pulseT / 0.05f, 1f) * exp(-3f * pulseT) * ((PULSE_S - pulseT) / 0.15f).coerceIn(0f, 1f)

    /** El cristal de [w] lo pone el escritorio (y no una tarjeta opaca del propio widget). */
    private fun onGlass(w: HomeItem) = w !is WidgetItem || glassUnder(w.widgetId)
    private fun glassUnder(id: Int): Boolean { val v = widgetViews[id] as? SafeWidgetView; return v?.bare != true && (widgetGlass || v?.needsGlass == true) }

    // ---------------- Geometría y paginación ----------------

    private fun firstRow(page: Int) = if (page == 0) clockRows else 0

    val pageCount: Int
        get() {
            val base = max(model?.pageCount() ?: 1, 1)
            return if (isDragging) base + 1 else base
        }

    private fun computeGeometry() {
        val w = width.toFloat(); val h = height.toFloat()
        val dockH = max(82f * d, iconPx + 28f * d)
        dockRect.set(marginX + 4 * d, h - insetBottom - 14 * d - dockH, w - marginX - 4 * d, h - insetBottom - 14 * d)
        gridTop = insetTop + 10f * d
        gridBottom = dockRect.top - 30f * d
        cellW = (w - 2 * marginX) / cols
        cellH = (gridBottom - gridTop) / rows
    }

    /** Igual para apps y carpetas, para que los iconos de una fila queden alineados. */
    private val labelH: Float get() = if (showLabels || showFolderLabels) 18f * d else 0f

    /** Área de celdas en coordenadas de contenido. */
    private fun areaContent(page: Int, col: Int, row: Int, sx: Int, sy: Int, out: RectF): RectF {
        val x = page * width + marginX + col * cellW
        val y = gridTop + row * cellH
        out.set(x, y, x + sx * cellW, y + sy * cellH)
        return out
    }

    private fun iconInCell(cell: RectF, out: RectF): RectF {
        val top = cell.top + (cell.height() - iconPx - labelH) / 2f
        val left = cell.centerX() - iconPx / 2f
        out.set(left, top, left + iconPx, top + iconPx)
        return out
    }

    /** Carpeta de varias celdas. Las de una fila miden de alto lo que un icono y las de dos, lo que una de 2×2. */
    private fun bigFolderIn(f: FolderItem, area: RectF, out: RectF): RectF {
        val icon = iconPx.toFloat(); val two = squareSide
        val h = if (f.spanY == 1) icon else two
        val w = when { f.spanX == 1 -> icon; f.spanX == 2 && f.spanY == 2 -> two; else -> area.width() - cellW * 0.3f }
        val left = area.centerX() - w / 2f
        val top = area.top + (area.height() - h - labelH) / 2f
        out.set(left, top, left + w, top + h)
        return out
    }

    /** Lado de lo que ocupa 2×2, sea carpeta o widget. */
    private val squareSide: Float get() = min(cellW * 1.7f, cellH * 2f - labelH - 14f * d)
    private fun isSquare(w: HomeItem) = w.spanX == 2 && w.spanY == 2

    /** Un widget de 2×2 es un cuadrado igual que una carpeta de 2×2 y a su misma altura; los demás llenan su hueco. */
    private fun widgetIn(w: HomeItem, area: RectF, out: RectF): RectF {
        if (!isSquare(w)) { out.set(area); out.inset(6f * d, 6f * d); return out }
        val s = squareSide
        val left = area.centerX() - s / 2f
        val top = area.top + (area.height() - s - labelH) / 2f
        out.set(left, top, left + s, top + s)
        return out
    }

    private fun folderRadius(f: FolderItem, r: RectF) = when {
        !f.big -> iconPx * 0.3f
        f.spanX == 1 || f.spanY == 1 -> min(r.width(), r.height()) * 0.3f
        else -> min(r.width(), r.height()) * 0.2f
    }

    /** Rectángulo visible de un elemento en (page, col, row), en coordenadas de contenido. */
    private fun visualRect(item: HomeItem, page: Int, col: Int, row: Int, out: RectF): RectF {
        val area = areaContent(page, col, row, item.spanX, item.spanY, areaTmp)
        return when (item) {
            is WidgetItem -> widgetIn(item, area, out)
            is FolderItem -> if (item.big) bigFolderIn(item, area, out) else iconInCell(area, out)
            is AppItem -> if (item.stretched) widgetIn(item, area, out) else iconInCell(area, out)
        }
    }

    /** Sitio de [item]: el suyo o, mientras se arrastra otro, aquel al que se apartó. */
    private fun targetRect(item: HomeItem, out: RectF): RectF {
        val s = shift?.get(item) ?: return visualRect(item, item.page, item.col, item.row, out)
        return visualRect(item, s.page, s.col, s.row, out)
    }

    private fun radiusOf(item: HomeItem, r: RectF): Float = when (item) {
        is WidgetItem -> if (isSquare(item)) squareSide * 0.2f else 22f * d
        is FolderItem -> folderRadius(item, r)
        is AppItem -> if (!item.stretched) iconPx * 0.28f else if (isSquare(item)) squareSide * 0.2f else 22f * d
    }

    private fun dockIcon(i: Int, n: Int, out: RectF): RectF {
        val gap = (dockRect.width() - n * iconPx) / (n + 1)
        val x = dockRect.left + gap + i * (iconPx + gap)
        val y = dockRect.centerY() - iconPx / 2f
        out.set(x, y, x + iconPx, y + iconPx)
        return out
    }

    /** Sin objetos nuevos en cada cuadro: la celda de [visualRect], la meta de cada elemento y los mapas del cuadro. */
    private val areaTmp = RectF()
    private val goalTmp = RectF()
    private val frameRects = IdentityHashMap<HomeItem, RectF>()
    private val frameDock = ArrayList<RectF>()

    /** Posición animada hacia [target]. */
    private fun animated(key: Any, target: RectF): RectF {
        val cur = anim[key]
        if (cur == null) { val r = RectF(target); anim[key] = r; return r }
        val k = ease(0.28f)
        cur.left += (target.left - cur.left) * k
        cur.top += (target.top - cur.top) * k
        cur.right += (target.right - cur.right) * k
        cur.bottom += (target.bottom - cur.bottom) * k
        if (abs(cur.left - target.left) > 0.5f || abs(cur.top - target.top) > 0.5f ||
            abs(cur.width() - target.width()) > 0.5f || abs(cur.height() - target.height()) > 0.5f) { settling = true; rectsSettling = true }
        else cur.set(target)
        return cur
    }

    // ---- El hueco de una app que se quita: las de detrás corren un lugar. ----

    /** [from]: de dónde sale cada una. Esperan a que casi no quede polvo de [dust] y arrancan una tras otra. */
    private inner class Filling(val from: IdentityHashMap<HomeItem, RectF>, val dust: Dissolve?) {
        private var began = 0L
        private var t = -1f
        private val turn = IdentityHashMap<HomeItem, Int>().also { m -> from.keys.sortedWith(compareBy({ it.page }, { it.row }, { it.col })).forEachIndexed { i, it -> m[it] = min(i, 9) } }
        val due: Boolean get() = began != 0L || dust == null || dust.shown >= 0.4f || dust !in dissolves
        var over = false
            private set
        fun step() {
            if (!due) return
            val now = android.view.animation.AnimationUtils.currentAnimationTimeMillis(); if (began == 0L) began = now
            t = (now - began) / 1000f / speed; settling = true; rectsSettling = true
            over = t > 0.62f + 0.018f * min(from.size, 10)
        }
        fun at(it: HomeItem, goal: RectF): RectF? {
            val a = from[it] ?: return null
            val r = anim.getOrPut(it) { RectF() }
            if (t < 0f) r.set(a) else if (over) r.set(goal) else mix(r, a, goal, Motion.spring(max(0f, t - 0.018f * (turn[it] ?: 0)), 0.38f, 0.9f))
            return r
        }
        private fun mix(r: RectF, a: RectF, b: RectF, k: Float) = r.set(lerp(a.left, b.left, k), lerp(a.top, b.top, k), lerp(a.right, b.right, k), lerp(a.bottom, b.bottom, k))
        /** El escritorio se volvió a cargar a mitad: sigue con lo mismo, que ahora son otros objetos. */
        fun onto(m: HomeModel?): Filling? {
            val to = IdentityHashMap<HomeItem, RectF>()
            for ((o, r) in from) m?.items?.firstOrNull { it.page == o.page && it.col == o.col && it.row == o.row && it.spanX == 1 && it.spanY == 1 }?.let { to[it] = r }
            return if (to.isEmpty()) null else Filling(to, dust).also { it.began = began; it.t = t }
        }
    }
    private var filling: Filling? = null

    /** Hace [change], que cierra huecos, y desliza hasta su casilla nueva lo que haya cambiado de sitio. */
    fun sliding(change: () -> Unit) {
        val m = model
        if (m == null || !canDissolve()) { change(); return }
        val was = IdentityHashMap<HomeItem, RectF>(); val page = IdentityHashMap<HomeItem, Int>()
        for (it in m.items) { was[it] = RectF(anim[it] ?: targetRect(it, RectF())); page[it] = it.page }
        change()
        val from = IdentityHashMap<HomeItem, RectF>()
        for (it in m.items) {
            val a = was[it] ?: continue
            if (page[it] != it.page) continue
            val b = targetRect(it, goalTmp)
            if (abs(a.left - b.left) > 1f || abs(a.top - b.top) > 1f) from[it] = a
        }
        filling = if (from.isEmpty()) null else Filling(from, dissolves.lastOrNull())
        sceneRev++; invalidate()
    }

    private fun clampScroll() {
        if (width == 0) return
        val maxScroll = (pageCount - 1) * width.toFloat()
        if (!touching) scrollX0 = scrollX0.coerceIn(0f, maxScroll)
    }

    private var pendingPage = -1

    /** Vuelve a [page] en cuanto se conozca el tamaño (al recrear la actividad). */
    fun restorePage(page: Int) { if (width == 0) pendingPage = page else goToPage(page, false) }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (pendingPage >= 0 && w > 0) { val p = pendingPage; pendingPage = -1; post { goToPage(p, false) } }
    }

    /** [velocity]: px/s con los que ya se movía el contenido (continúa el gesto). */
    fun goToPage(page: Int, animate: Boolean = true, velocity: Float = 0f) {
        val target = (page.coerceIn(0, pageCount - 1) * width).toFloat()
        scrollAnim.cancel()
        if (!animate) { scrollX0 = target; tideS = target; tideV = 0f; tide = 0f; invalidate(); return }
        scrollAnim.start(scrollX0, target, velocity, 0.36f * speed)
    }

    /** Ajuste Velocidad aplicado a los muelles (1 = Normal). */
    private val speed: Float get() = animScale / 0.75f
    /** Ancho de la ventana (parte de la pantalla) entre el que pasa del fondo del icono al color de la app. */
    private val APP_FROM = 0.4f
    private val APP_TO = 0.88f
    /** Parte del recorrido, ya suelta, en la que la imagen de la app se vuelve su icono. */
    /** Entre qué anchos de la ventana, como parte de la pantalla, se funden la imagen de la app y su icono. Medido en el launcher de Huawei. */
    private val PIC_FROM = 0.57f
    private val PIC_TO = 0.27f
    /** Al cerrar, algo antes: ya desenfocada, el cambio no se nota, y con ella pequeña se leía lo de dentro. */
    private val SHUT_FROM = 0.64f
    private val SHUT_TO = 0.33f
    /** Cuánto más pequeña es la copia desenfocada. */
    private val HAZE = 4
    /**
     * La franja de la barra de estado se rellena con lo que la app tiene justo por encima y por debajo de sus iconos.
     * [soft]: al volver a su icono se desenfoca y encoge algo menos que su ventana; así se disuelve en ella en vez de ir pegada como una foto.
     */
    private val PICTURE = """
        uniform shader pic; uniform float2 o; uniform float k; uniform float bar; uniform float4 pill;
        // El fondo de su barra de estado, entre la primera y la última fila, donde no hay iconos: así acaba donde acaba en la app.
        half4 row(float2 q) {
            if (q.y >= bar) return pic.eval(q);
            float v = clamp(q.y / bar, 0.0, 1.0);
            return mix(pic.eval(float2(q.x, 2.0)), pic.eval(float2(q.x, bar - 2.0)), half(v * v * (3.0 - 2.0 * v)));
        }
        half4 main(float2 p) {
            float2 q = (p - o) / k;
            // La cápsula de la cámara no es de la app: en su sitio, lo que hay a sus lados.
            if (q.x > pill.x && q.x < pill.z && q.y < pill.w)
                return mix(row(float2(pill.x - 1.0, q.y)), row(float2(pill.z + 1.0, q.y)), half((q.x - pill.x) / (pill.z - pill.x)));
            return row(q);
        }"""
    private val MELT = """
        uniform shader icon; uniform float2 o; uniform float k; uniform float size; uniform float m; uniform float tall;
        half4 main(float2 p) {
            float2 q = (p - o) / k;
            float h = 0.5 - m; float rad = 0.24;
            float2 e = abs(q / size - 0.5) - (h - rad);
            float inside = rad - (length(max(e, 0.0)) + min(max(e.x, e.y), 0.0));
            return icon.eval(q) * half(mix(1.0, smoothstep(0.0, 0.13, inside), tall));
        }"""

    private val currentPage: Int get() = if (width == 0) 0 else (scrollX0 / width).roundToInt()
    val currentPageIndex: Int get() = currentPage

    // ---------------- Carpetas ----------------

    val isFolderOpen: Boolean get() = openFolder != null
    val folderShown: FolderItem? get() = openFolder
    /** Se está escribiendo el nombre sobre la propia carpeta: aquí no se dibuja. */
    var naming = false
        set(v) { field = v; invalidate() }
    /** Línea del nombre de [f] con la carpeta abierta, y lo que ocupa a lo ancho. */
    fun titleLine(f: FolderItem): Float = panelLayout(f, RectF()).top - 22f * d
    fun titleRoom(f: FolderItem): Float = panelLayout(f, RectF()).width()

    fun openFolder(f: FolderItem, from: RectF) {
        finishReturn()
        openFolder = f
        panelPos.clear()
        folderScrollAnim.cancel()
        folderScroll = 0f
        folderFrom.set(from)
        animateFolder(true)
    }

    /** Abre [f] desde donde está en el escritorio. */
    fun openFolder(f: FolderItem) { val r = targetRect(f, RectF()); r.offset(-scrollX0, 0f); openFolder(f, r) }

    fun closeFolder(animate: Boolean = true) {
        if (openFolder == null) return
        finishReturn()
        endPanelDrag()
        if (!animate) { folderAnim?.cancel(); openFolder = null; folderGeo = 0f; folderFade = 0f; folderSolid = 0f; folderAsIcon = 0f; folderCloseT = -1f; depthAmt = 0f; invalidate(); return }
        // Volver al icono actual de la carpeta (puede haber cambiado de sitio).
        val f = openFolder
        val m = model
        if (f != null && m != null && m.items.contains(f)) {
            val r = targetRect(f, RectF()); r.offset(-scrollX0, 0f)
            folderFrom.set(r)
        }
        animateFolder(false)
    }

    /**
     * Abrir: el panel crece desde el icono con un resorte suave.
     * Cerrar: vuelve al icono con algo de impulso, que gasta en un rebote ([folderLanded]), mientras
     * el desenfoque y el oscurecido se desvanecen poco a poco. El panel no: llega entero, ya con el aspecto del icono.
     */
    private fun animateFolder(open: Boolean) {
        folderAnim?.cancel()
        folderCloseT = -1f
        if (open) folderDrop = 1f
        // Al cerrar desde otra página, esa página se va con el panel y las miniaturas aparecen
        // en su sitio del icono con un fundido: llegan completas y el rebote se ve igual.
        if (!open) folderScrollAnim.cancel()
        folderAway = !open && folderScroll > 1f
        val drop0 = folderDrop
        val g0 = folderGeo
        val f0 = folderFade
        val s0 = folderSolid; val i0 = folderAsIcon
        val d0 = depthAmt
        val a = ValueAnimator.ofFloat(0f, 1f)
        // Al cerrar, los iconos entran uno tras otro: con más iconos la cola dura un poco más.
        val queue = openFolder?.let { queueOf(it) } ?: 1
        a.duration = dur(if (open) 600 else min(540, 430 + 20 * (queue - 1)))
        a.interpolator = LinearInterpolator()
        a.addUpdateListener { v ->
            val t = v.animatedValue as Float
            if (open) {
                folderGeo = lerp(g0, 1f, openSpring.getInterpolation(t))
                folderFade = lerp(f0, 1f, min(1f, t * 2.3f))
                folderSolid = lerp(s0, 1f, min(1f, t * 4.14f)); folderAsIcon = lerp(i0, 0f, min(1f, t * 2.3f))
                depthAmt = lerp(d0, 1f, menuEase.getInterpolation(min(1f, t * 2.3f)))
            } else {
                folderDrop = drop0 * (1f - 8f * t).coerceAtLeast(0f)
                folderCloseT = t
                folderGeo = lerp(g0, 0f, closeEase.getInterpolation(t))
                folderFade = lerp(f0, 0f, fadeOut.getInterpolation(t))
                folderSolid = lerp(s0, 1f, min(1f, t * 4f))
                folderAsIcon = lerp(i0, 1f, ((1f - folderGeo) / (1f - FOLDER_TAKE)).coerceIn(0f, 1f).let { it * it * (3f - 2f * it) })
                // El escritorio vuelve a verse nítido antes de que la carpeta llegue al icono,
                // así el relevo final ocurre sobre el escritorio ya quieto (sin parpadeo).
                depthAmt = lerp(d0, 0f, menuEase.getInterpolation(min(1f, t * 1.7f)))
                if (t >= 1f) {
                    val f = openFolder
                    openFolder = null; folderGeo = 0f; folderFade = 0f; folderSolid = 0f; folderAsIcon = 0f; depthAmt = 0f; folderCloseT = -1f
                    if (f != null) folderLanded(f)
                }
            }
            invalidate()
        }
        a.start()
        folderAnim = a
    }

    // Panel de carpeta: 3×4 por página, centrado, con páginas al deslizar. Tras la última app, la casilla «+».
    private val panelCols = 3
    private val panelRows = 4
    private val panelPerPage = panelCols * panelRows
    /** En pantallas bajas las filas se juntan: arriba va el nombre y abajo los puntos. */
    private val panelCellH: Float get() = min(iconPx + 40f * d, (height - insetTop - insetBottom - 120f * d - 2 * panelPad) / panelRows)
    private val panelPad: Float get() = 18f * d
    private var folderScroll = 0f
    private val folderScrollAnim = Spring { v -> folderScroll = v; invalidate() }
    private var dragFolderH = false
    /** Cuánto se estira el panel como una gota en su recorrido: 1 al abrir, nada al cerrar. */
    private var folderDrop = 1f
    /** Se está cerrando desde una página que no es la primera. */
    private var folderAway = false
    private var folderPageAtDown = 0

    /** Avance del cierre de la carpeta (0..1), o -1 si no se está cerrando: marca el turno de cada icono. */
    private var folderCloseT = -1f

    /**
     * Cuánto ha entrado ya en el icono de la carpeta el icono [i] de [n]: el primero sale enseguida y cada uno
     * espera un poco al anterior, así se recogen uno a uno en vez de encogerse todos a la vez. Todos llegan al final.
     */
    private fun closeTurn(i: Int, n: Int): Float {
        val last = if (n > 1) min(0.3f, 0.075f * (n - 1)) else 0f
        val wait = if (n > 1) last * i / (n - 1) else 0f
        return closeEase.getInterpolation(((folderCloseT - wait) / (1f - last)).coerceIn(0f, 1f))
    }

    /** La página del panel que se ve ahora. */
    private fun shownPage(f: FolderItem) = (folderScroll / max(panelLayout(f, RectF()).width(), 1f)).roundToInt().coerceIn(0, folderPages(f) - 1)
    /** Cuántos iconos hacen cola al cerrar: los de la página que se ve. */
    private fun queueOf(f: FolderItem) = min(panelPerPage, f.apps.size - shownPage(f) * panelPerPage).coerceAtLeast(1)

    /** Con la casilla «+», que va detrás de la última app. */
    private fun folderPages(f: FolderItem) = f.apps.size / panelPerPage + 1
    /** Las que tienen alguna app: ordenando no se pasa a una que solo tenga el «+». */
    private fun appPages(f: FolderItem) = max(1, ceil(f.apps.size / panelPerPage.toFloat()).toInt())
    /** Enseña el final de la carpeta abierta: lo que se acaba de añadir. */
    fun showFolderEnd() { openFolder?.let { goToFolderPage(appPages(it) - 1) } }

    private fun panelLayout(f: FolderItem, out: RectF): RectF {
        val cw = iconPx + 40f * d
        val pw = min(width - 2 * 36f * d, panelCols * cw + 2 * panelPad)
        val ph = panelRows * panelCellH + 2 * panelPad - 8f * d
        val left = (width - pw) / 2f
        val top = (height - ph) / 2f
        out.set(left, top, left + pw, top + ph)
        return out
    }

    private fun panelIcon(i: Int, panel: RectF, out: RectF): RectF {
        val page = i / panelPerPage
        val k = i % panelPerPage
        val cw = (panel.width() - 2 * panelPad) / panelCols
        val col = k % panelCols; val row = k / panelCols
        val cx = panel.left + panelPad + cw * col + cw / 2f + page * panel.width() - folderScroll
        val top = panel.top + panelPad + row * panelCellH + 2f * d
        out.set(cx - iconPx / 2f, top, cx + iconPx / 2f, top + iconPx)
        return out
    }

    private fun goToFolderPage(page: Int, velocity: Float = 0f) {
        val f = openFolder ?: return
        val pw = panelLayout(f, RectF()).width()
        val target = page.coerceIn(0, folderPages(f) - 1) * pw
        folderScrollAnim.start(folderScroll, target, velocity, 0.34f * speed)
    }

    // El panel también es una gota: al abrir sale del icono con un cuello que se rompe, al cerrar
    // vuelve a fundirse con él, y mientras se lleva una app se abomba y se estira hacia el dedo.
    private val panelScene = RenderNode("hg-panel-scene")
    private var panelHeld: AppItem? = null
    /** Cuánto tira el dedo del panel hacia cada lado. */
    private var panelPX = 0f
    private var panelPY = 0f
    private var panelVX = 0f
    private var panelVY = 0f
    private var panelGlow = 0f
    private var panelTense = 0f
    private var panelMoves = false
    /** Onda que cruza el panel: segundos (< 0, ninguna), origen y fuerza. */
    /** Más allá de [from] el panel cede, cada vez menos, hasta [most]. */
    private fun give(over: Float, most: Float) = (1f - 1f / (over * 0.6f / most + 1f)) * most

    private fun stepPanel(t: RectF) {
        val dt0 = frames60 / 60f
        val held = panelHeld != null && panelApp != null
        var gx = 0f; var gy = 0f
        if (held) {
            val cx = dragX - dragOffX + dragW / 2f; val cy = dragY - dragOffY + dragHt / 2f
            val near = iconPx * 0.62f; val most = 34f * d
            if (cx > t.right - near) gx = give(cx - t.right + near, most) else if (cx < t.left + near) gx = -give(t.left + near - cx, most)
            if (cy > t.bottom - near) gy = give(cy - t.bottom + near, most) else if (cy < t.top + near) gy = -give(t.top + near - cy, most)
        }
        val steps = 4; val dt = dt0 / steps
        val om = 6.2832f / if (held) 0.22f else 0.36f; val z = if (held) 0.8f else 0.36f
        for (s in 0 until steps) {
            panelVX += (om * om * (gx - panelPX) - 2f * z * om * panelVX) * dt; panelPX += panelVX * dt
            panelVY += (om * om * (gy - panelPY) - 2f * z * om * panelVY) * dt; panelPY += panelVY * dt
        }
        panelGlow += ((if (held) 0.34f else 0f) - panelGlow) * ease(if (held) 0.2f else 0.12f)
        panelTense = (max(abs(panelPX), abs(panelPY)) / (26f * d)).coerceIn(0f, 1f)
        panelMoves = panelGlow > 0.01f || abs(panelPX - gx) + abs(panelPY - gy) > 0.4f ||
            abs(panelVX) + abs(panelVY) > 6f * d
        if (!panelMoves) { panelPX = gx; panelPY = gy; panelVX = 0f; panelVY = 0f; panelGlow = 0f }
    }

    /** Tira de un lado del panel: el otro lo sigue un poco y los perpendiculares se estrechan. */
    private fun pullPanel(r: RectF) {
        val px = panelPX; val py = panelPY
        if (px > 0f) { r.right += px; r.left += px * 0.15f } else { r.left += px; r.right += px * 0.15f }
        if (py > 0f) { r.bottom += py; r.top += py * 0.15f } else { r.top += py; r.bottom += py * 0.15f }
        r.inset(abs(py) * 0.12f, abs(px) * 0.12f)
    }

    /** La carpeta ya es otra vez su icono: rebota con el impulso que traía. Lo demás se queda quieto. */
    private fun folderLanded(f: FolderItem) {
        val m = model ?: return
        if (!m.items.contains(f) || hiddenApp != null || launchProgress >= 0f || returnProgress < 1f) return
        if (!isDragging) bounce(f, 1f)
    }

    /** El icono de [f] se comprime y recupera su forma. */
    private fun bounce(f: FolderItem, push: Float) {
        if (pulled != null && pulled !== f || isDragging) return
        val r = targetRect(f, RectF())
        anim[f] = RectF(r)
        landPull(f)
        val v = min(r.width(), r.height()) * 1.15f * push
        pullV[0] = v; pullV[1] = v; pullV[2] = -v; pullV[3] = -v
        sceneRev++; invalidate()
    }

    // Ordenar dentro de la carpeta abierta: la app sigue al dedo y las demás le hacen hueco.
    // La lista no cambia hasta soltar, así que cancelar no necesita deshacer nada.
    private var panelApp: AppInfo? = null
    /** Posición en la que quedaría la app si se soltara ahora. */
    private var panelGap = 0
    /** Esquina animada de cada icono, sin contar el desplazamiento de página. */
    private val panelPos = IdentityHashMap<AppInfo, PointF>()
    private var panelSettling = false
    private var panelFlipDir = 0
    private var panelLeaving = false
    private val panelFlip = Runnable {
        val f = openFolder
        if (f != null && panelApp != null && panelFlipDir != 0) {
            goToFolderPage(folderPageNow(f) + panelFlipDir)
            performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            panelFlipDir = 0
            updatePanelHover()
        }
    }
    private val panelLeave = Runnable { leavePanel() }

    /** Página de la carpeta en la que está o a la que va. */
    private fun folderPageNow(f: FolderItem): Int {
        val pw = max(panelLayout(f, RectF()).width(), 1f)
        return ((if (folderScrollAnim.isRunning) folderScrollAnim.target else folderScroll) / pw).roundToInt().coerceIn(0, folderPages(f) - 1)
    }

    private fun startPanelDrag(f: FolderItem, app: AppInfo) {
        val panel = panelLayout(f, RectF()); val r = RectF()
        panelPos.clear()
        for (i in f.apps.indices) { panelIcon(i, panel, r); panelPos[f.apps[i]] = PointF(r.left + folderScroll, r.top) }
        panelGap = f.apps.indexOf(app)
        panelFlipDir = 0; panelLeaving = false
        panelApp = app; panelHeld = AppItem(app)
    }

    private fun updatePanelHover() {
        val f = openFolder ?: return
        val t = panelLayout(f, RectF())
        val page = folderPageNow(f)
        val edge = 22f * d
        // En el borde lateral: pasar de página si la hay; si no, o por arriba y abajo, salir.
        val dir = when {
            dragX > t.right - edge && page < appPages(f) - 1 -> 1
            dragX < t.left + edge && page > 0 -> -1
            else -> 0
        }
        val outY = dragY < t.top - 36f * d || dragY > t.bottom + 36f * d
        val out = outY || dir == 0 && (dragX < t.left - 12f * d || dragX > t.right + 12f * d)
        val flip = if (out) 0 else dir
        if (flip != panelFlipDir) {
            removeCallbacks(panelFlip); panelFlipDir = flip
            if (flip != 0) postDelayed(panelFlip, if (folderScrollAnim.isRunning) 800L else 420L)
        }
        if (out != panelLeaving) {
            removeCallbacks(panelLeave); panelLeaving = out
            if (out) postDelayed(panelLeave, 220L)
        }
        if (out) return
        val cw = (t.width() - 2 * panelPad) / panelCols
        val col = floor((dragX - dragOffX + dragW / 2f - t.left - panelPad) / cw).toInt().coerceIn(0, panelCols - 1)
        val row = floor((dragY - dragOffY + dragHt / 2f - t.top - panelPad) / panelCellH).toInt().coerceIn(0, panelPerPage / panelCols - 1)
        val gap = (page * panelPerPage + row * panelCols + col).coerceIn(0, f.apps.size - 1)
        if (gap != panelGap) { panelGap = gap; performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK) }
    }

    /** Termina el arrastre dentro de la carpeta sin cambiar el orden. */
    private fun endPanelDrag() {
        panelApp = null; panelHeld = null; panelFlipDir = 0; panelLeaving = false
        removeCallbacks(panelFlip); removeCallbacks(panelLeave)
    }

    private fun dropInPanel() {
        val f = openFolder; val app = panelApp
        endPanelDrag()
        if (f == null || app == null) return
        panelPos[app] = PointF(dragX - dragOffX + folderScroll, dragY - dragOffY)
        if (f.apps.indexOf(app) != panelGap && f.apps.remove(app)) {
            f.apps.add(panelGap.coerceIn(0, f.apps.size), app)
            model?.save()
            sceneRev++
            prepareSheets()
        }
        performHapticFeedback(HapticFeedbackConstants.GESTURE_END)
        invalidate()
    }

    /** La app sale de la carpeta y sigue en el dedo, ya sobre el escritorio. */
    private fun leavePanel() {
        val f = openFolder; val app = panelApp; val m = model; val inHand = panelHeld
        endPanelDrag()
        if (f == null || app == null || m == null) return
        val index = f.apps.indexOf(app)
        if (!f.apps.remove(app)) return
        panelPos.clear()
        m.collapseFolder(f)
        drag = inHand ?: AppItem(app); dragSource = FromFolder(f, index)
        edgeSince = 0L; hoverPage = -1
        closeFolder(m.items.contains(f))
        sceneRev++
        performHapticFeedback(HapticFeedbackConstants.DRAG_START)
        updateHover()
        invalidate()
    }

    /** Casilla k de una carpeta grande [f] dibujada en [r]: 3×3 en la de 2×2, 6×3 en la de 4×2 y 7×3 en la de 5×2; o una de las cuatro pequeñas del final. */
    private fun bigSlot(f: FolderItem, r: RectF, k: Int, out: RectF): RectF {
        val j = k - f.directApps
        if (!f.cluster || j < 0) return wholeSlot(f, r, k, out)
        wholeSlot(f, r, f.directApps, out)
        val s = out.width() * 0.45f
        val x = if (j % 2 == 0) out.left else out.right - s; val y = if (j < 2) out.top else out.bottom - s
        out.set(x, y, x + s, y + s)
        return out
    }

    /** Las casillas enteras: el grupo de pequeñas cuenta como una. */
    private fun wholeSlot(f: FolderItem, r: RectF, k: Int, out: RectF): RectF {
        val nx = f.slotCols; val ny = f.slotRows
        val u = min(r.width() / nx, r.height() / ny)
        // Con dos filas, márgenes y huecos iguales.
        val ms = u * 0.72f
        val ex = if (ny == 2) (r.width() - nx * ms) / (nx + 1) + ms / 2f else u * 0.63f
        val ey = if (ny == 2) (r.height() - ny * ms) / (ny + 1) + ms / 2f else u * 0.63f
        val cx = if (nx == 1) r.centerX() else r.left + ex + (k % nx) * (r.width() - 2 * ex) / (nx - 1)
        val cy = if (ny == 1) r.centerY() else r.top + ey + (k / nx) * (r.height() - 2 * ey) / (ny - 1)
        out.set(cx - ms / 2f, cy - ms / 2f, cx + ms / 2f, cy + ms / 2f)
        return out
    }

    // ---------------- Dibujo ----------------

    override fun onDraw(canvas: Canvas) {
        val w = width; val h = height
        if (w == 0 || h == 0) return
        inkLabels()
        computeGeometry()
        val now = SystemClock.elapsedRealtime()
        val frameMs = android.view.animation.AnimationUtils.currentAnimationTimeMillis()
        frames60 = if (lastFrameMs == 0L) 1f else ((frameMs - lastFrameMs) / 16.667f).coerceIn(0.1f, 2f)
        lastFrameMs = frameMs
        // Ya no se ve debajo: apagar la luz del dedo y el icono hundido antes de volver.
        if (max(max(drawerAmt, depth), launchProgress) > 0.6f && (glow > 0f || pressAmt > 0f)) {
            glow = 0f; pressAmt = 0f; pressHit = null; sceneRev++
        }
        // Mientras se anima algo por encima, el escritorio no cambia: se reutiliza tal cual.
        val key = sceneSignature()
        // Al irse el escenario de un gesto, el sistema puede vaciar el fondo y los iconos y dejar solo la página que los contiene: en el
        // gesto siguiente se veían los widgets, que se redibujan solos, y nada más.
        val reuse = somethingMovesAbove() && pageNode.hasDisplayList() && bgNode.hasDisplayList() && contentNode.hasDisplayList() && key.contentEquals(sceneKey)
        sceneFresh = !reuse
        if (reuse) lightClock.skip() else {
            if (tilt.gliding || touching || now - lastInteraction < 400) lightClock.stir()
            lightTime = lightClock.step(saver || underWindow)
        }
        if (!reuse) tilt.advance()
        if (widgetChanged || !sceneNode.hasDisplayList()) { widgetChanged = false; if (isBehind) sceneNodeStale = true }
        if (!reuse) { sceneKey = key; sceneNodeStale = true; recording = true; recordScene(w, h, lightTime); recording = false }
        stepCarry()
        for (v in widgetViews.values) (v as? SafeWidgetView)?.live?.let { it.follow = isBehind; it.quiet = saver || underWindow || covered }
        composeScene(canvas, w, h)
        scheduleNext()
    }

    /** Se está grabando el escritorio: los widgets que cambian ahora se dibujan a continuación, en este mismo cuadro. */
    private var recording = false
    /** Cada widget en vivo (el reloj, siempre) pedía además otro cuadro, vacío: en reposo y al inclinar se dibujaba todo el doble de veces. */
    override fun onDescendantInvalidated(child: View, target: View) { if (!recording) { widgetChanged = true; super.onDescendantInvalidated(child, target) } }
    /** Un widget cambió. Detrás del cajón o de una carpeta solo se dibujan al rehacer la copia del escritorio, y sin avisar tardaba hasta un minuto. */
    private var widgetChanged = false

    private fun sceneSignature(): Array<Any?> = arrayOf(
        openFolder, folderTakes, hiddenKey, launchWidget, yielding, longHit, hoverMerge, photo, Badges.counts, badgesOn, sceneRev, scrollX0, dark, palette, Palettes.level,
        width, height, insetTop, insetBottom, System.currentTimeMillis() / 60000L,
    )

    private fun somethingMovesAbove(): Boolean = waveAnim?.isRunning != true &&
        // Con el dedo llevando la ventana de una app, o alejando el escritorio hacia las recientes, se grababa entero en cada cuadro
        // sin que cambiara nada (medido: 3,6 ms del hilo principal por cuadro; sin grabarlo, 1,8).
        ((held || lift > 0f) && !settling || riseAnim?.isRunning == true || covered || folderAnim?.isRunning == true || folderScrollAnim.isRunning || dragFolderH && touching || panelApp != null || panelSettling ||
            menuAnim?.isRunning == true || menuFx || closeAnim?.isRunning == true || launchAnim?.isRunning == true || dissolves.isNotEmpty() && glow == 0f && !touching && (hole == null || openFolder != null) && filling?.due != true) &&
            !isDragging && resizing == null && stackSwipe == null && !rectsSettling && !scrollAnim.isRunning && !(dragH && touching)

    /** Graba el escritorio en [pageNode]: fondo, cristal, iconos y textos. */
    private fun recordScene(w: Int, h: Int, t: Float) {
        settling = false; rectsSettling = false
        if (dive != null) settling = true
        stepRestyle()
        if (pulseT >= 0f) {
            pulseT += frames60 / 60f / speed
            if (pulseT >= PULSE_S) pulseT = -1f
            settling = true; rectsSettling = true
        }
        if (isDragging) { updateEdgeFlip(); updateHover(); updateReorder() }
        val pages = pageCount

        // 1) Fondo de luz con parallax por página.
        // La luz es muy suave: se calcula a media resolución en una capa propia y se
        // reutiliza (escalada) en todos los nodos que la muestrean, una sola vez por cuadro.
        val lw = (w / 2).coerceAtLeast(1); val lh = (h / 2).coerceAtLeast(1)
        lightNode.setPosition(0, 0, lw, lh)
        bgNode.setPosition(0, 0, w, h)
        light.setFloatUniform("iResolution", lw.toFloat(), lh.toFloat())
        light.setFloatUniform("iTime", t)
        for (g in sceneGlass) g.phase = t
        light.setFloatUniform("iTilt", tilt.x, tilt.y)
        light.setFloatUniform("iWave", wave[0], wave[1], wave[2])
        light.setFloatUniform("iPage", if (pages > 1) (scrollX0 / ((pages - 1) * w)).coerceIn(0f, 1f) else 0f)
        light.setFloatUniform("iDark", if (dark) 1f else 0f)
        Palettes.apply(light, palette, dark)
        val ph = photo
        if (ph == null) {
            val lc = lightNode.beginRecording(lw, lh)
            lc.drawPaint(bgPaint)
            lightNode.endRecording()
        }
        // Lo que se ve a través del cristal.
        val soft: Shader
        val bc = bgNode.beginRecording(w, h)
        if (ph == null) {
            soft = softBackdrop.light(w, h, t, tilt.x, tilt.y, if (pages > 1) (scrollX0 / ((pages - 1) * w)).coerceIn(0f, 1f) else 0f, palette, dark, wave)
            widgetSharp = null; widgetVeil = 0f
            bc.save(); bc.scale(w / lw.toFloat(), h / lh.toFloat())
            bc.drawRenderNode(lightNode)
            bc.restore()
        } else {
            // Una foto se encuadra en la pantalla y no se mueve, salvo que se pida. Horizonte va siempre centrado; los demás fondos de cristal se desplazan con las páginas.
            val centered = made && ph.width * h <= ph.height * w * 1.05f
            val moves = made || roam
            val sc = max(w / ph.width.toFloat(), h / ph.height.toFloat()) * (if (centered) 1.04f else if (moves) 1.08f else 1f)
            val dw = ph.width * sc; val dh = ph.height * sc
            val pf = if (moves && !centered && pages > 1) (scrollX0 / ((pages - 1) * w)).coerceIn(0f, 1f) else 0.5f
            // En la primera página y en la última no sobra imagen por ese lado: sin tope, al inclinar se separaba del borde y por esa franja
            // se veía lo de detrás (la app que se está cerrando). El reloj del bloqueo tiene el mismo tope: al desbloquear, encajan.
            val left = (-(dw - w) * pf + if (moves) tilt.x * 6f * d else 0f).coerceIn(min(0f, w - dw), 0f)
            val top = (-(dh - h) / 2f + if (moves) tilt.y * 6f * d else 0f).coerceIn(min(0f, h - dh), 0f)
            photoRect.set(left, top, left + dw, top + dh)
            bc.drawBitmap(ph, null, photoRect, bmpPaint)
            soft = softBackdrop.photo(ph, photoRect, blurDp * d, dark && !made)
            if (sharpOf !== ph) { sharpOf = ph; sharpShader = android.graphics.BitmapShader(ph, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply { filterMode = android.graphics.BitmapShader.FILTER_MODE_LINEAR } }
            sharpAt.setScale(photoRect.width() / ph.width, photoRect.height() / ph.height); sharpAt.postTranslate(photoRect.left, photoRect.top)
            widgetSharp = sharpShader?.apply { setLocalMatrix(sharpAt) }; widgetVeil = if (dark && !made) 0.2f else 0f
            if (dark && !made) bc.drawColor(0x33000000)
        }
        bgNode.endRecording()

        val m = model

        // Posiciones (animadas) de cuadrícula y dock.
        val rects = frameRects.apply { clear() }
        val dockRects = frameDock.apply { clear() }
        if (m != null) {
            if (isDragging) pulled = null
            val fill = filling?.also { it.step() }
            for (it in m.items) rects[it] = if (it === pulled) pullStep(it, targetRect(it, RectF())) else targetRect(it, goalTmp).let { goal -> fill?.at(it, goal) ?: animated(it, goal) }
            if (fill?.over == true) filling = null
            stepMerges()
            for (it in merges.keys) rects[it]?.let { r -> rects[it] = leaned(it, r) }
            stepTide()
            deepNow = pageFx == PagePreview.DEPTH && !isDragging && resizing == null && pulled == null && abs(scrollX0 - (scrollX0 / w).roundToInt() * w) > 0.5f
            if (tide != 0f) for (it in m.items) {
                val r = rects[it] ?: continue
                val x = r.centerX() - scrollX0
                if (x > -width && x < 2 * width) rects[it] = RectF(r).apply { jelly(this, scrollX0) }
            }
            val n = m.dock.size + if (hoverDock >= 0) 1 else 0
            val tr = RectF()
            for (i in m.dock.indices) {
                val slot = if (hoverDock >= 0 && i >= hoverDock) i + 1 else i
                dockRects.add(animated(m.dock[i], dockIcon(slot, max(n, 1), tr)))
            }
        }

        // 2) Superficies de cristal del escritorio.
        glassRects.clear(); glassRadii.clear(); glassPages.clear(); glassGrids.clear(); turnAlpha.fill(0f)
        val still = RectF()
        if (showClock) {
            clockRect.set(marginX + 4 * d - scrollX0, gridTop + 4 * d, w - marginX - 4 * d - scrollX0, gridTop + 2 * cellH - 8 * d)
            clockRect.offset(tideAt(clockRect.centerX(), clockRect.centerY()), 0f)
        } else clockRect.setEmpty()
        if (dockGlass && dockStyle == 0) { glassRects.add(RectF(dockRect)); glassRadii.add(30f * d); glassPages.add(LOOSE) }
        if (m != null) {
            val minGlassPage = max(0, floor(scrollX0 / w).toInt() - 1)
            val maxGlassPage = ceil((scrollX0 + w) / w).toInt()
            for (it in m.items) {
                if (it is AppItem && !budding(it) || merges.containsKey(it) || it === openFolder && folderTakes) continue
                // Descartar páginas lejanas antes de reservar RectF cuando no hay arrastre ni reordenación activa.
                if (it !== pulled && !anim.containsKey(it) && it.page !in minGlassPage..maxGlassPage) continue
                val r = RectF(rects[it]!!); r.offset(-scrollX0, 0f)
                if (it is WidgetItem && !ownGlass(it, r)) continue
                if (r.right < 0 || r.left > w) continue
                // Las carpetas normales en su sitio van todas en una pasada por página.
                if (it is FolderItem && !it.big && it.row < 8 && it !== pulled && shift?.containsKey(it) != true) {
                    targetRect(it, still); still.offset(-scrollX0, 0f); if (tide != 0f) jelly(still, 0f)
                    if (abs(still.left - r.left) < 0.5f && abs(still.top - r.top) < 0.5f && abs(still.width() - r.width()) < 0.5f) {
                        val bits = glassGrids.getOrPut(it.page) { IntArray(min(rows, 8)) }
                        if (it.row < bits.size) { bits[it.row] = bits[it.row] or (1 shl it.col); continue }
                    }
                }
                glassRects.add(r); glassRadii.add(if (it === pulled) pullRadius else radiusOf(it, r)); glassPages.add(it.page)
            }
        }
        // La luz sigue al dedo en tiempo real: ilumina el cristal que roza (carpetas,
        // widgets, dock, reloj).
        val glowTarget = when {
            isDragging -> 0.8f
            pullHeld -> PULL_GLOW
            // Sobre una pila no: se vería también en las tarjetas vecinas.
            touching && (stackSwipe != null || stackTouch) -> 0f
            touching && !covered && openFolder == null && resizing == null -> 0.8f
            else -> 0f
        }
        glow += (glowTarget - glow) * ease(if (glowTarget > glow) 0.35f else 0.10f)
        val pt = if (touching && !covered && pressHit != null && !moved && !isDragging) 1f else 0f
        pressAmt += (pt - pressAmt) * ease(0.3f)
        if (abs(pt - pressAmt) > 0.01f) settling = true else { pressAmt = pt; if (pt == 0f) pressHit = null }
        if (glow < 0.005f) glow = 0f else settling = true
        if (isDragging) {
            glowX = dragX - dragOffX + dragW / 2f
            glowY = dragY - dragOffY + dragHt / 2f
        } else if (pulled != null && !pullLanding && (pullHeld || !touching)) {
            // La luz y el pico del cristal van en el borde, a la altura del dedo.
            val across = pullEdge == 0 || pullEdge == 2
            glowX = (if (across) pullAt[pullEdge] else pullSide) - scrollX0
            glowY = if (across) pullSide else pullAt[pullEdge]
        } else if (touching) {
            glowX = touchX; glowY = touchY
        }

        // 3) Página completa en su propio nodo (el panel de carpeta la muestrea).
        contentNode.setPosition(0, 0, w, h)
        val pc = contentNode.beginRecording(w, h)
        val deep = deepNow && m != null
        if (deep) {
            // Cada página, alejada lo que le toca; el dock y los puntos no se mueven.
            onlyPage = LOOSE; drawSceneGlass(pc, soft, glow)
            val first = floor(scrollX0 / w).toInt()
            for (pg in first..first + 1) {
                if (pg !in 0 until pages) continue // al tirar más allá de la primera o la última no hay vecina
                val p = deepAway(pg); deepS = PagePreview.depthScale(p); onlyPage = pg
                pc.save()
                pc.translate(PagePreview.depthShift(p, deepS) * w, 0f)
                pc.scale(deepS, deepS, (p + 0.5f) * w, h / 2f)
                drawSceneGlass(pc, soft, glow)
                if (pg == 0) drawClock(pc, soft)
                drawGrid(pc, m!!, rects)
                pc.restore()
            }
            onlyPage = ALL; deepS = 1f
        } else {
            drawSceneGlass(pc, soft, glow)
            if (merges.isNotEmpty()) drawMergeGlass(pc, rects, soft, glow)
            drawClock(pc, soft)
        }
        if (m == null) {
            labelPaint.textSize = 15f * d
            pc.drawText(L("Cargando apps…", "Loading apps…"), w / 2f, h / 2f, labelPaint)
            labelPaint.textSize = 12f * d
        } else {
            if (!deep) drawGrid(pc, m, rects)
            drawDock(pc, m, dockRects)
            drawDots(pc, pages)
        }
        contentNode.endRecording()
        pageNode.setPosition(0, 0, w, h)
        val fc = pageNode.beginRecording(w, h)
        fc.drawRenderNode(bgNode)
        fc.drawRenderNode(contentNode)
        pageNode.endRecording()
        carrySoft = soft
        positionWidgets(rects, soft)
    }

    /**
     * Cristal del escritorio: las carpetas en cuadrícula de cada página con un mismo shader, y las
     * demás superficies sueltas o en grupos de 8 por filas.
     */
    private fun drawSceneGlass(c: Canvas, soft: Shader, glowNow: Float) {
        // Alcance de la sombra y del borde que se estira hacia el dedo.
        val pad = 72f + bulge * min(glowNow, 1f)
        val cell = RectF(); val area = RectF()
        for ((page, bits) in glassGrids) {
            if (onlyPage != ALL && page != onlyPage) continue
            iconInCell(areaContent(page, 0, 0, 1, 1, RectF()), cell)
            cell.offset(-scrollX0, 0f)
            val g = sceneGlass[GlassMaterial.GRID]
            g.setGrid(cell.centerX() - cellW / 2f, cell.centerY() - cellH / 2f, cellW, cellH, cols, cell.width() / 2f, cell.height() / 2f, iconPx * 0.3f, bits)
            prepareGlass(g, soft, glowNow)
            val px = min(pad, (cellW - cell.width()) / 2f); val py = min(pad, (cellH - cell.height()) / 2f)
            for (row in bits.indices) for (col in 0 until cols) if (bits[row] and (1 shl col) != 0) {
                var l = cell.left + col * cellW; val t = cell.top + row * cellH
                if (tide != 0f) {
                    // Con la marea cada carpeta va a su paso: el mismo shader, corrido.
                    val x = l + cell.width() / 2f; val y = t + cell.height() / 2f
                    val go = tideAt(x, y); val g0 = jellyAt(x, y)
                    l += go
                    if (l - px > width || l + cell.width() + px < 0f) continue
                    g.setGrid(cell.centerX() - cellW / 2f + go, cell.centerY() - cellH / 2f, cellW, cellH, cols, cell.width() * (1f + g0) / 2f, cell.height() * (1f - 0.55f * g0) / 2f, iconPx * 0.3f, bits)
                    prepareGlass(g, soft, glowNow)
                }
                if (l - px > width || l + cell.width() + px < 0f) continue
                c.drawRect(l - px, t - py, l + cell.width() + px, t + cell.height() + py, glassPaint)
            }
        }
        val idx = ArrayList<Int>()
        for (i in glassRects.indices) if (onlyPage == ALL || glassPages[i] == onlyPage) idx.add(i)
        idx.sortWith(Comparator { a, b -> glassRects[a].top.compareTo(glassRects[b].top) })
        var i = 0
        while (i < idx.size) {
            area.set(glassRects[idx[i]])
            var n = i + 1
            // Un grupo nuevo si ya hay 8 o si queda lejos (el dock, por ejemplo, va aparte).
            while (n < idx.size && n - i < GlassMaterial.MAX && glassRects[idx[n]].top - area.bottom < cellH * 0.6f) { area.union(glassRects[idx[n]]); n++ }
            val g = sceneGlass[when (n - i) { 1 -> GlassMaterial.ONE; 2 -> GlassMaterial.TWO; else -> GlassMaterial.MANY }]
            g.clear()
            for (k in i until n) g.add(glassRects[idx[k]], glassRadii[idx[k]])
            prepareGlass(g, soft, glowNow)
            c.drawRect(area.left - pad, area.top - pad, area.right + pad, area.bottom + pad, glassPaint)
            i = n
        }
        // Primero la tarjeta que esté más al fondo.
        val turned = abs(stackOffset) > turnRect.height() * 0.5f
        if (onlyPage == ALL || stackSwipe?.page == onlyPage) for (k in 0..1) {
            val role = if (turned) k else 1 - k
            if (turnAlpha[role] <= 0.004f) continue
            val g = sceneGlass[GlassMaterial.ONE]
            g.clear(); g.add(turnRect, stackSwipe?.let { radiusOf(it, turnRect) } ?: (22f * d))
            prepareGlass(g, soft, glowNow)
            glassPaint.alpha = (255 * turnAlpha[role]).roundToInt()
            c.save()
            c.concat(turnMatrix[role])
            c.drawRect(turnRect.left - pad, turnRect.top - pad, turnRect.right + pad, turnRect.bottom + pad, glassPaint)
            c.restore()
            glassPaint.alpha = 255
        }
    }

    private val PULL_GLOW = 0.32f
    /** Cuánto se estira el borde hacia la luz (a plena intensidad). */
    private val bulge: Float get() = when {
        isDragging -> 12f * d
        pulled != null && !pullLanding -> (8f + 34f * pullTense) * d
        else -> 8f * d
    }

    private fun prepareGlass(g: GlassMaterial, soft: Shader, glowNow: Float, stretch: Float = bulge) {
        g.dark = dark
        g.refractPx = refractDp * d; g.bezelPx = 12f * d
        g.tint = tint * 0.6f; g.chroma = 0.09f; g.shadow = 0.6f
        g.glowX = glowX; g.glowY = glowY; g.glowRadius = iconPx * 1.25f
        g.bulgePx = stretch
        g.glowStrength = glowNow
        g.dropX = pulseX - scrollX0; g.dropY = pulseY; g.dropR = pulseT * 300f * d; g.dropW = 8f * d; g.dropStrength = pulseForce()
        glassPaint.shader = g.paintShader(soft, tilt.x, tilt.y)
    }

    /** Dibuja el escritorio ya grabado: normal, acercándose al volver de una app, o alejado detrás de algo. */
    private fun composeScene(canvas: Canvas, w: Int, h: Int) {
        val layered = isBehind || menuEntries != null || zoomed || launchProgress >= 0f || rising
        if (pageNode.useCompositingLayer != layered) pageNode.setUseCompositingLayer(layered, null)
        val growing = zoomed && !isBehind
        if (contentNode.useCompositingLayer != (growing || rising)) contentNode.setUseCompositingLayer(growing || rising, null)
        if (rising) { drawRise(canvas, w, h); return }
        if (growing) {
            // Al abrir una app el escritorio se aleja, y al volver crece hasta su sitio, sobre un fondo quieto.
            canvas.drawRenderNode(bgNode)
            canvas.save()
            canvas.scale(deskScale, deskScale, w / 2f, h / 2f)
            canvas.drawRenderNode(contentNode)
            canvas.restore()
            return
        }
        if (!isBehind) {
            if (sceneFade.useCompositingLayer) sceneFade.setUseCompositingLayer(false, null)
            canvas.drawRenderNode(pageNode); return
        }
        if (sceneNodeStale) {
            sceneNodeStale = false
            searchBehindStale = true
            sceneNode.setPosition(0, 0, w, h)
            val sc = sceneNode.beginRecording(w, h)
            sc.drawRenderNode(contentNode)
            super.dispatchDraw(sc)
            sceneNode.endRecording()
            sceneSoft.update(sceneNode, w, h, behindBlur, true)
            if (photo != null) bgSoft.update(bgNode, w, h, behindBlur, true)
        } else {
            sceneSoft.update(sceneNode, w, h, behindBlur, false)
            if (photo != null) bgSoft.update(bgNode, w, h, behindBlur, false)
        }
        val amt = max(depth, drawerAmt)
        // Con una carpeta el escritorio no se mueve: solo se desenfoca, y el movimiento es todo de ella.
        val sc = 1f - 0.05f * drawerAmt
        // Al principio el radio es mínimo: se funde desde la imagen nítida a la desenfocada.
        val s = (amt / 0.3f).coerceIn(0f, 1f)
        // El fondo no se encoge (se vería el borde); solo la foto necesita desenfocarse.
        canvas.drawRenderNode(bgNode)
        if (photo != null) bgSoft.draw(canvas, s)
        canvas.save()
        canvas.scale(sc, sc, w / 2f, h / 2f)
        // Mientras se funde, en una capa: con transparencia la GPU volvía a dibujar el escritorio entero
        // en cada cuadro. Ya desenfocado no hace falta, y sin ella la luz al inclinar sale más barata.
        val crisp = s < 1f
        if (sceneFade.useCompositingLayer != crisp) sceneFade.setUseCompositingLayer(crisp, null)
        if (crisp) {
            if (!sceneFade.hasDisplayList() || sceneFade.width != w || sceneFade.height != h) {
                sceneFade.setPosition(0, 0, w, h)
                sceneFade.beginRecording(w, h).drawRenderNode(sceneNode)
                sceneFade.endRecording()
            }
            sceneFade.alpha = (2f - 2f * s).coerceIn(0f, 1f)
            canvas.drawRenderNode(sceneFade)
        }
        sceneSoft.draw(canvas, (2f * s).coerceIn(0f, 1f))
        canvas.restore()
        if (drawerAmt > 0f) {
            canvas.drawColor(Color.argb((64 * drawerAmt).toInt(), 0, 0, 0))
            // Abriendo o cerrando una app desde el cajón, el cristal del buscador se aleja con él.
            canvas.save()
            if (launchOverDrawer) canvas.scale(homeScale, homeScale, w / 2f, h / 2f)
            drawSearchGlass(canvas, w, h)
            canvas.restore()
        }
    }

    private fun drawSearchGlass(canvas: Canvas, w: Int, h: Int) {
        if (searchGlass?.invoke(searchRect) != true) return
        val fresh = searchBehindStale
        if (fresh) {
            searchBehindStale = false
            searchBehind.setPosition(0, 0, w, h)
            val c = searchBehind.beginRecording(w, h)
            c.drawRenderNode(bgNode)
            c.drawRenderNode(contentNode)
            super.dispatchDraw(c)
            searchBehind.endRecording()
        }
        val g = searchMaterial
        g.dark = dark
        g.refractPx = (refractDp + 10f) * d; g.bezelPx = 18f * d
        // Abajo tiene detrás el dock: con poco desenfoque sus iconos se ven como manchas.
        val low = searchRect.top > h * 0.35f
        g.tint = if (low) 0.20f else if (dark) 0.10f else 0.14f
        g.chroma = 0.10f; g.shadow = 0.8f
        drawGlass(canvas, searchNode, searchSoft, g, searchRect, searchRect.height() / 2f, (if (low) 34f else 12f) * d, min(1f, drawerAmt * 1.4f), searchBehind, fresh, sliding = true)
    }

    /** Hay una carpeta o el cajón delante. */
    // Al volver de una app abierta desde una carpeta, el escritorio sigue detrás de ella: si se
    // dibujara nítido mientras vuelve, al terminar saltaría de golpe al desenfocado.
    private val isBehind: Boolean get() = (returnProgress >= 1f || openFolder != null || drawerAmt > 0.001f) && (depth > 0.001f || drawerAmt > 0.001f)
    /** El escritorio se dibuja a [homeScale]. */
    private val zoomed: Boolean get() = opening || returnProgress < 1f || pinchAmt > 0.001f || lift > 0.001f
    private val deskScale: Float get() = homeScale * (1f - 0.08f * pinchAmt) * (1f - 0.12f * lift)
    private val behindBlur: Float get() = max(10f * depth, 36f * drawerAmt) * d

    /**
     * Cristal de un panel flotante: solo procesa su zona (no toda la pantalla) y parte de una
     * copia del escritorio ya desenfocada a baja resolución.
     */
    private fun drawGlass(canvas: Canvas, node: RenderNode, soft: SoftCopy, glass: GlassMaterial, rect: RectF, radius: Float, blurPx: Float, alpha: Float,
                          source: RenderNode = pageNode, fresh: Boolean = sceneFresh, sliding: Boolean = false, also: RectF? = null, alsoRadius: Float = -1f) {
        soft.update(source, width, height, blurPx, fresh)
        // Margen para la sombra y la refracción; en pasos de 32 px para no cambiar de capa en cada cuadro.
        val m = 44f * d
        val all = if (also == null) rect else RectF(rect).apply { union(also) }
        val l = max(0, floor((all.left - m) / 32f).toInt() * 32)
        val r = min(width, ceil((all.right + m) / 32f).toInt() * 32)
        // Si solo sube o baja, la capa se mueve con él: el efecto es el mismo y no hay que rehacerlo.
        val t = if (sliding) (rect.top - m).roundToInt() else max(0, floor((all.top - m) / 32f).toInt() * 32)
        val b = if (sliding) t + ceil(rect.height() + 2f * m).toInt() else min(height, ceil((all.bottom + m) / 32f).toInt() * 32)
        if (r <= l || b <= t) return
        glass.clear()
        val local = RectF(rect); local.offset(-l.toFloat(), -t.toFloat())
        if (sliding) local.offsetTo(local.left, m)
        glass.add(local, radius)
        if (also != null) RectF(also).let { it.offset(-l.toFloat(), -t.toFloat()); glass.add(it, if (alsoRadius >= 0f) alsoRadius else min(it.width(), it.height()) * 0.3f) }
        glass.shiftX = l.toFloat(); glass.shiftY = t.toFloat()
        glass.fromX = if (sliding) 0f else l.toFloat(); glass.fromY = if (sliding) 0f else t.toFloat()
        node.setPosition(l, t, r, b)
        node.setRenderEffect(glass.effect(0f, tilt.x, tilt.y))
        node.alpha = alpha
        val c = node.beginRecording(r - l, b - t)
        c.translate(-l.toFloat(), -t.toFloat())
        soft.draw(c)
        node.endRecording()
        canvas.drawRenderNode(node)
    }

    override fun dispatchDraw(canvas: Canvas) {
        if (drag is WidgetItem) drawCarry(canvas)
        // Widgets (hijos), con la misma entrada que el escritorio al volver de una app.
        if (zoomed && !isBehind) {
            canvas.save()
            canvas.scale(deskScale, deskScale, width / 2f, height / 2f)
            // Alejado, por los lados cabría el principio de la página vecina: una tira de su primer widget.
            canvas.clipRect(0f, -height.toFloat(), width.toFloat(), 2f * height)
            super.dispatchDraw(canvas)
            canvas.restore()
        } else if (!isBehind) super.dispatchDraw(canvas) // detrás de algo ya van en sceneNode
        if (rising && riseDrop) drawBalloon(canvas, width.toFloat(), height * KEY_Y)

        // Encima de todo: destino del arrastre, marco de redimensionado, carpeta abierta,
        // animación de apertura y el elemento arrastrado.
        drawDropTarget(canvas)
        drawResizeFrame(canvas)
        val f = openFolder
        // Mientras haya carpeta abierta sus iconos del escritorio están ocultos: el panel se dibuja hasta
        // el último cuadro, o la carpeta se vería vacía un instante.
        if (f != null) {
            // Al abrir una app suya o volver de ella es la carpeta la que se aleja o se acerca.
            canvas.save()
            if (zoomed) canvas.scale(homeScale, homeScale, width / 2f, height / 2f)
            if (carried != null) {
                // La gota dobla lo que tiene debajo: aquí, la propia carpeta.
                panelScene.setPosition(0, 0, width, height)
                drawFolderPanel(panelScene.beginRecording(width, height), f)
                panelScene.endRecording()
                canvas.drawRenderNode(panelScene)
            } else drawFolderPanel(canvas, f)
            canvas.restore()
        } else { panelSettling = false; panelPX = 0f; panelPY = 0f; panelGlow = 0f; }
        drawDissolves(canvas)
        drawDive(canvas)
        if (launchProgress >= 0f && !launchOverDrawer && !apart) drawWindow(canvas)
        val dg = drag ?: panelHeld
        drawMenu(canvas)
        if (carried is AppItem || drag is FolderItem) drawCarry(canvas)
        if (dg != null) drawDragged(canvas, dg)
        if (warm > 0) drawWarm(canvas)
        if (reader.live) readAgain()
    }

    // ---------------- Calentamiento ----------------

    /** Nada abierto ni moviéndose. */
    val isIdle: Boolean get() = !touching && !isDragging && resizing == null && menuEntries == null && openFolder == null && !covered &&
        launchProgress < 0f && returnProgress >= 1f && !scrollAnim.isRunning && width > 0

    private var warm = 0
    private var warmSofts: List<SoftCopy>? = null

    /**
     * La GPU prepara cada efecto la primera vez que se usa, y eso cuesta hasta 30 ms: el primer
     * menú, carpeta o cajón tras arrancar daba un tirón. Se usan todos un momento, casi
     * invisibles, con el escritorio quieto.
     */
    fun warmUp() { warm = 3; invalidate() }

    private fun drawWarm(canvas: Canvas) {
        val softs = warmSofts ?: List(4) { SoftCopy("hg-warm-$it") }.also { warmSofts = it }
        if (warm == 3) for ((i, s) in softs.withIndex()) { s.update(pageNode, width, height, WARM_BLUR[i] * d, true); s.draw(canvas, WARM_ALPHA) }
        else {
            val g = GlassMaterial(if (warm == 2) GlassMaterial.ONE else GlassMaterial.TWO)
            g.dark = dark; g.refractPx = refractDp * d; g.bezelPx = 18f * d; g.tint = tint; g.chroma = 0.1f; g.shadow = 0.8f
            val r = RectF(width / 2f - 90f * d, height / 2f - 60f * d, width / 2f + 90f * d, height / 2f + 60f * d)
            drawGlass(canvas, RenderNode("hg-warm-glass"), softs[1], g, r, 30f * d, WARM_BLUR[1] * d, WARM_ALPHA)
            if (warm == 1) warmSofts = null
        }
        warm--
        if (warm > 0) postInvalidateOnAnimation()
    }

    private val WARM_BLUR = floatArrayOf(4f, 10f, 19f, 36f)

    /** Solo si el sistema no dejó ponerlo como widget (ver HomeActivity.clockToWidget). */
    private fun drawClock(c: Canvas, soft: Shader) {
        if (clockRect.isEmpty || clockRect.right < 0 || clockRect.left > width) return
        if (clockRev != ClockLook.rev) { clockRev = ClockLook.rev; clockFace.look = ClockLook.load(context) }
        clockFace.draw(c, clockRect, soft, 0f, 0f, tilt.x, tilt.y, dark, darkInk, weather, false, widgetSharp, widgetVeil)
    }

    /** Las miniaturas de una carpeta ya reducidas, en una sola imagen. */
    private class MiniSheet(val icons: List<android.graphics.Bitmap>, val size: Int, val image: android.graphics.Bitmap)
    private val miniSheets = IdentityHashMap<List<AppInfo>, MiniSheet>()
    private var sheetsAt = 0L
    private var sheetsNow = 0
    private var sheetsBusy = false

    /**
     * Dibujar cada miniatura con su icono completo llena la caché de texturas de la GPU (9 por
     * carpeta): al no caber, se volvían a subir todas en cada cuadro. Devuelve null si aún no
     * toca prepararla (como mucho dos por cuadro) o si una app se está dibujando aparte.
     */
    private fun miniSheet(apps: List<AppInfo>, from: Int, width: Float): android.graphics.Bitmap? {
        val n = min(9, apps.size - from)
        val hidden = hiddenKey
        if (hidden != null) for (k in 0 until n) if (apps[from + k].key == hidden) return null
        val s = miniSheets[apps]
        if (s != null && abs(s.size - width) <= width * 0.2f && s.icons.size == n) {
            var same = true
            for (k in 0 until n) if (s.icons[k] !== apps[from + k].icon) { same = false; break }
            if (same) return s.image
        }
        val now = drawingTime
        if (now != sheetsAt) { sheetsAt = now; sheetsNow = 0 }
        if (sheetsNow >= 2) { settling = true; return null }
        sheetsNow++
        val icons = ArrayList<android.graphics.Bitmap>()
        for (k in 0 until n) icons.add(apps[from + k].icon)
        if (miniSheets.size > 80) miniSheets.clear()
        val made = makeSheet(icons, width.roundToInt().coerceAtLeast(8))
        miniSheets[apps] = made
        return made.image
    }

    private fun makeSheet(icons: List<android.graphics.Bitmap>, size: Int): MiniSheet {
        val out = android.graphics.Bitmap.createBitmap(size, size, android.graphics.Bitmap.Config.ARGB_8888)
        val c = Canvas(out); val paint = Paint(Paint.FILTER_BITMAP_FLAG); val r = RectF()
        val pad = size * 0.11f; val gap = size * 0.055f
        val ms = (size - 2 * pad - 2 * gap) / 3f
        for (k in icons.indices) {
            // A mitades: reducir de golpe a una quinta parte deja los bordes dentados.
            var b = icons[k]
            while (b.width > ms * 2f) b = android.graphics.Bitmap.createScaledBitmap(b, b.width / 2, b.height / 2, true)
            val x = pad + (k % 3) * (ms + gap); val y = pad + (k / 3) * (ms + gap)
            r.set(x, y, x + ms, y + ms)
            c.drawBitmap(b, null, r, paint)
        }
        out.prepareToDraw()
        return MiniSheet(icons, size, out)
    }

    /** Prepara en segundo plano las imágenes de las carpetas normales que falten. */
    private fun prepareSheets() {
        if (sheetsBusy) return
        val todo = ArrayList<Pair<List<AppInfo>, List<android.graphics.Bitmap>>>()
        for (f in model?.folders() ?: return) {
            if (f.big || miniSheets.containsKey(f.apps)) continue
            val icons = ArrayList<android.graphics.Bitmap>()
            for (k in 0 until min(9, f.apps.size)) icons.add(f.apps[k].icon)
            todo.add(Pair(f.apps, icons))
        }
        if (todo.isEmpty()) return
        sheetsBusy = true
        val size = iconPx
        Thread {
            val done = ArrayList<Pair<List<AppInfo>, MiniSheet>>()
            for ((apps, icons) in todo) done.add(Pair(apps, makeSheet(icons, size)))
            post { for ((apps, s) in done) if (!miniSheets.containsKey(apps)) miniSheets[apps] = s; sheetsBusy = false }
        }.start()
    }

    private fun squareIn(r: RectF): RectF { val s = min(r.width(), r.height()) / 2f; return RectF(r.centerX() - s, r.centerY() - s, r.centerX() + s, r.centerY() + s) }

    /** Miniaturas 3×3 de [apps] desde [from] dentro de [ir]. */
    private fun drawMinis(c: Canvas, apps: List<AppInfo>, from: Int, ir: RectF) {
        val sheet = miniSheet(apps, from, ir.width())
        if (sheet != null) { c.drawBitmap(sheet, null, ir, bmpPaint); return }
        val mini = RectF()
        val pad = ir.width() * 0.11f; val gap = ir.width() * 0.055f
        val ms = (ir.width() - 2 * pad - 2 * gap) / 3f
        for (k in 0 until min(9, apps.size - from)) {
            val x = ir.left + pad + (k % 3) * (ms + gap)
            val y = ir.top + pad + (k / 3) * (ms + gap)
            mini.set(x, y, x + ms, y + ms)
            if (!isHidden(apps[from + k])) c.drawBitmap(apps[from + k].icon, null, mini, bmpPaint)
        }
    }

    /** Carpeta normal mientras entra una app: las demás se mecen con la onda. */
    private fun drawRippled(c: Canvas, f: FolderItem, ir: RectF) {
        val slot = RectF()
        for (k in 0 until min(9, f.apps.size)) {
            if (diving(f, f.apps[k])) continue
            miniSlot(f, ir, k, slot)
            c.drawBitmap(f.apps[k].icon, null, slot, bmpPaint)
        }
    }

    /** Carpeta normal mientras una de sus apps se deshace. */
    private fun drawHoled(c: Canvas, f: FolderItem, ir: RectF) {
        val slot = RectF(); val next = RectF(); val gap = holeIn(f); val size = holeSize()
        for (k in 0 until min(9, f.apps.size)) {
            miniSlot(f, ir, k, slot)
            if (k >= gap) { if (k == 8 && size > 0.5f) continue; if (k < 8) mix(slot, miniSlot(f, ir, k + 1, next), size) }
            c.drawBitmap(f.apps[k].icon, null, slot, bmpPaint)
        }
    }

    /** Posición exacta de la miniatura k dentro del icono de la carpeta [ir]. */
    private fun miniSlot(f: FolderItem, ir: RectF, k: Int, out: RectF): RectF {
        if (f.big) return bigSlot(f, ir, k, out)
        val pad = ir.width() * 0.11f; val gap = ir.width() * 0.055f
        val ms = (ir.width() - 2 * pad - 2 * gap) / 3f
        val x = ir.left + pad + (k % 3) * (ms + gap)
        val y = ir.top + pad + (k / 3) * (ms + gap)
        out.set(x, y, x + ms, y + ms)
        return out
    }

    var badgesOn = true
    private val badgeFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFF33B3B.toInt() }
    private val badgeText = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE; textAlign = Paint.Align.CENTER
        typeface = android.graphics.Typeface.create(android.graphics.Typeface.DEFAULT, 600, false)
    }

    private val badgeWide = HashMap<String, Float>()
    private fun badgeCount(a: AppInfo) = if (badgesOn) max(Badges.of(a.badge), updateBadge(a)) else 0
    /** Una versión nueva de Hwalux cuenta como un aviso en el icono de sus ajustes, hasta que se abren. */
    private fun updateBadge(a: AppInfo) = if (Updates.fresh && a.component.className == HomeSettingsActivity::class.java.name && a.component.packageName == context.packageName) 1 else 0

    private fun badgeCount(apps: List<AppInfo>): Int {
        if (!badgesOn) return 0
        var n = 0
        if (Updates.fresh) for (i in apps.indices) if (Badges.of(apps[i].component.packageName) == 0) n += updateBadge(apps[i])
        if (Badges.counts.isEmpty()) return n
        for (i in apps.indices) {
            val p = apps[i].badge
            val k = Badges.of(p); if (k == 0) continue
            var twice = false
            for (j in 0 until i) if (apps[j].badge == p) { twice = true; break }
            if (!twice) n += k
        }
        return n
    }

    /**
     * Globo rojo sobre la esquina superior derecha de [r], estilo HarmonyOS. Mide lo mismo en
     * iconos y en carpetas grandes; [corner] es el radio de la esquina donde se apoya.
     */
    private fun drawBadge(c: Canvas, r: RectF, n: Int, corner: Float = iconPx * 0.28f, grown: Float = 1f) {
        if (n <= 0) return
        val txt = if (n > 99) "99+" else n.toString()
        val h = max(15f * d, iconPx * 0.30f)
        if (badgeText.textSize != h * 0.66f) { badgeText.textSize = h * 0.66f; badgeWide.clear() }
        val w = max(h, badgeWide.getOrPut(txt) { badgeText.measureText(txt) } + h * 0.5f)
        val cx = r.right - corner * 0.29f; val cy = r.top + corner * 0.29f
        val br = RectF(cx - w / 2, cy - h / 2, cx + w / 2, cy + h / 2)
        if (grown < 1f) { c.save(); c.scale(grown, grown, cx, cy) }
        c.drawRoundRect(br, h / 2, h / 2, badgeFill)
        c.drawText(txt, br.centerX(), br.centerY() - (badgeText.ascent() + badgeText.descent()) / 2, badgeText)
        if (grown < 1f) c.restore()
    }

    // Si la ventana se desvanece en otro sitio, el icono sigue en el suyo: oculto dejaba un hueco y salía de golpe al acabar.
    // Desde el cajón solo se mueve su icono de allí: el del escritorio, si lo hay, sigue en su sitio. Escondiéndolo, se veía irse y volver
    // en el fondo difuminado.
    private val hiddenApp: AppInfo? get() = if (launchProgress >= 0f && launchIn != IN_DRAWER && !yielding && !(launchFade && (closing || held))) launchApp else null
    /** Comparar por clave evita que una recarga del modelo deje sin ocultar el icono del escritorio y se vea duplicado al volver. */
    private val hiddenKey: String? get() = hiddenApp?.key
    private fun isHidden(a: AppInfo): Boolean = hiddenKey != null && a.key == hiddenKey

    /** Opacidad del contenido del panel de carpeta (0..1); las miniaturas usan la inversa. */
    private val panelContent: Float get() {
        val e = ((folderFade - 0.12f) / 0.5f).coerceIn(0f, 1f)
        return e * e * (3f - 2f * e)
    }

    /** Hay más apps de las que se ven: tres puntos diminutos en el borde derecho de la carpeta. */
    private fun drawMore(c: Canvas, f: FolderItem, r: RectF, alpha: Float) {
        if (f.cluster || f.apps.size <= f.slots || alpha <= 0.01f) return
        morePaint.alpha = (215 * alpha).roundToInt()
        val x = moreX(f, r)
        for (k in -1..1) c.drawCircle(x, r.centerY() + k * 5f * d, 1.4f * d, morePaint)
    }

    /** A media distancia entre la última app y el borde. */
    private fun moreX(f: FolderItem, r: RectF): Float = (bigSlot(f, r, f.slotCols - 1, RectF()).right + r.right) / 2f

    /** De dónde salen al abrir, y adónde vuelven, las que no se ven: los tres puntos o el centro del grupo de pequeñas. */
    private fun moreBox(f: FolderItem, r: RectF, out: RectF) {
        val x: Float; val y: Float
        if (f.cluster) { wholeSlot(f, r, f.directApps, out); x = out.centerX(); y = out.centerY() } else { x = moreX(f, r); y = r.centerY() }
        out.set(x - 4f * d, y - 4f * d, x + 4f * d, y + 4f * d)
    }

    /** Carpeta grande: sus apps se abren desde aquí. */
    private fun drawBigFolder(c: Canvas, f: FolderItem, r: RectF) {
        val slot = RectF(); val next = RectF()
        val gap = holeIn(f)
        val n = f.shownApps
        // Dónde estaban con el otro estilo, mientras cambia.
        var was: Array<RectF>? = null
        if (f === restyled) { f.nested = !f.nested; was = Array(f.shownApps) { bigSlot(f, r, it, RectF()) }; f.nested = !f.nested }
        val e = if (was == null) 1f else menuEase.getInterpolation(restyleT)
        val full = bmpPaint.alpha
        drawMore(c, f, r, e)
        for (k in 0 until max(n, was?.size ?: 0)) {
            if (k < n) bigSlot(f, r, k, slot) else slot.set(was!![k])
            if (was != null) { if (k < n && k < was.size) mix(slot, was[k], 1f - e); bmpPaint.alpha = (full * (if (k >= n) 1f - e else if (k >= was.size) e else 1f)).toInt() }
            if (gap in 0..k && k + 1 < f.slots) mix(slot, bigSlot(f, r, k + 1, next), holeSize())
            if (!isHidden(f.apps[k]) && !diving(f, f.apps[k])) {
                // El icono tocado se hunde: se ve qué se va a abrir antes de soltar.
                val ps = pressScale(f.apps[k])
                if (ps < 1f) { val cut = slot.width() * (1f - ps) * 0.9f; slot.inset(cut, cut) }
                c.drawBitmap(f.apps[k].icon, null, slot, bmpPaint)
            }
        }
        bmpPaint.alpha = full
    }

    /** Nombres ya recortados por ancho: medir el texto en cada cuadro sale caro. */
    private val labelCache = HashMap<Int, HashMap<String, CharSequence>>()
    private fun shortLabel(label: String, maxW: Float): CharSequence {
        if (labelCache.size > 8) labelCache.clear()
        val byW = labelCache.getOrPut(maxW.toInt()) { HashMap() }
        return byW.getOrPut(label) { TextUtils.ellipsize(label, labelPaint, maxW, TextUtils.TruncateAt.END) }
    }

    private fun drawGrid(c: Canvas, m: HomeModel, rects: IdentityHashMap<HomeItem, RectF>) {
        val ir = RectF()
        ghost?.let { g ->
            bmpPaint.alpha = (255 * (1f - ((SystemClock.uptimeMillis() - bornAt) / 200f).coerceIn(0f, 1f))).toInt()
            c.drawBitmap(g, null, ghostBox, bmpPaint); bmpPaint.alpha = 255
        }
        val minVisPage = if (width > 0) max(0, floor((scrollX0 - cellW * 2f) / width).toInt()) else 0
        val maxVisPage = if (width > 0) ceil((scrollX0 + width + cellW * 2f) / width).toInt() else Int.MAX_VALUE
        for (item in m.items) {
            if (onlyPage != ALL && item.page != onlyPage) continue
            if (onlyPage == ALL && !anim.containsKey(item) && item !== pulled && item.page !in minVisPage..maxVisPage) continue
            ir.set(rects[item]!!); ir.offset(-scrollX0, 0f)
            if (ir.right < -cellW * 2 || ir.left > width + cellW * 2) continue
            if (item is WidgetItem) { drawStackDots(c, item, ir); continue }
            val ps = pressScale(item)
            if (ps < 1f) { val cx = ir.centerX(); val cy = ir.centerY(); val hw = ir.width() * ps / 2; val hh = ir.height() * ps / 2; ir.set(cx - hw, cy - hh, cx + hw, cy + hh) }
            val lh = longHit
            if (!isDragging && lh is HitItem && lh.item === item) {
                val rr = RectF(ir); rr.inset(-iconPx * 0.08f, -iconPx * 0.08f)
                val rad = radiusOf(item, ir) * 1.1f
                c.drawRoundRect(rr, rad, rad, mergeFill)
            }
            val near = merges[item]?.get(0) ?: 0f
            val textY = ir.bottom + (16f + 4f * near) * d
            // Una app se encoge dentro de la carpeta que se forma a su alrededor.
            if (near > 0f && item is AppItem) { val cut = ir.width() * 0.07f * near; ir.inset(cut, cut) }
            val label: String = when (item) {
                is AppItem -> {
                    if (budding(item)) { drawBud(c, item, ir); continue }
                    if (!isHidden(item.app)) c.drawBitmap(item.app.icon, null, ir, bmpPaint); item.app.label
                }
                is FolderItem -> {
                    // Con la carpeta abierta sus miniaturas "viajan" al panel: se ocultan aquí.
                    val a = if (item === openFolder) 0f else 1f
                    if (a > 0.01f) {
                        bmpPaint.alpha = (255 * a).toInt()
                        if (item.big) drawBigFolder(c, item, ir) else if (holeIn(item) >= 0) drawHoled(c, item, ir) else if (dive?.folder === item) drawRippled(c, item, ir) else drawMinis(c, item.apps, 0, if (item === pulled) squareIn(ir) else ir)
                        bmpPaint.alpha = 255
                    }
                    if (item.big) item.name + "  ›" else item.name
                }
                is WidgetItem -> ""
            }
            when (item) {
                is AppItem -> if (!isHidden(item.app)) drawBadge(c, ir, badgeCount(item.app))
                is FolderItem -> if (item !== openFolder) drawBadge(c, ir, badgeCount(item.apps), radiusOf(item, ir))
                else -> {}
            }
            if (if (item is FolderItem) showFolderLabels else showLabels) {
                val maxW = cellW * item.spanX - 6f * d
                val text = shortLabel(label, maxW)
                if (deepS == 1f) c.drawText(text, 0, text.length, ir.centerX(), textY, labelPaint)
                else {
                    // La letra cambia de tamaño a pasitos: a cada tamaño nuevo la GPU prepara todas otra vez.
                    val q = (deepS * 50f).roundToInt() / 50f / deepS
                    c.save(); c.scale(q, q, ir.centerX(), textY)
                    c.drawText(text, 0, text.length, ir.centerX(), textY, labelPaint)
                    c.restore()
                }
            }
        }
    }

    // ---------------- Fondos del dock ----------------

    private val dockPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.DITHER_FLAG)
    private val dockPath = Path()
    private var dockVeil: Shader? = null
    private var dockThread: Shader? = null
    private var dockKey = 0
    /** El reflejo de cada icono, ya girado y desvanecido: hacerlo en cada cuadro pediría una capa por icono. */
    private val mirrors = java.util.WeakHashMap<android.graphics.Bitmap, android.graphics.Bitmap>()
    private val MIRROR = 0.40f
    private fun mirrorOf(icon: android.graphics.Bitmap): android.graphics.Bitmap? = mirrors[icon] ?: try {
        val src = if (icon.config == android.graphics.Bitmap.Config.HARDWARE) icon.copy(android.graphics.Bitmap.Config.ARGB_8888, false) else icon
        val b = android.graphics.Bitmap.createBitmap(src.width, (src.height * MIRROR).toInt().coerceAtLeast(1), android.graphics.Bitmap.Config.ARGB_8888)
        val c = Canvas(b)
        c.save(); c.translate(0f, src.height.toFloat()); c.scale(1f, -1f); c.drawBitmap(src, 0f, 0f, null); c.restore()
        c.drawRect(0f, 0f, b.width.toFloat(), b.height.toFloat(), Paint().apply {
            shader = LinearGradient(0f, 0f, 0f, b.height.toFloat(), 0x66000000, 0, Shader.TileMode.CLAMP)
            xfermode = android.graphics.PorterDuffXfermode(android.graphics.PorterDuff.Mode.DST_IN)
        })
        b.prepareToDraw(); mirrors[icon] = b; b
    } catch (_: Throwable) { null }

    /** Los colores del hilo de luz y del velo, según el fondo. */
    private fun tuneDock(): Int {
        val tone = WidgetTint.menu(dark)
        val key = java.util.Arrays.hashCode(intArrayOf(tone, width, height, dockStyle, dockRect.top.toInt(), iconPx, if (darkInk) 1 else 0))
        if (key == dockKey && dockThread != null) return tone
        dockKey = key
        fun of(c: Int, a: Int) = (c and 0xFFFFFF) or (a shl 24)
        // Sobre un fondo claro, un hilo blanco no se ve: ahí lleva el tono.
        val hot = if (darkInk) tone else WidgetTint.blend(Color.WHITE, tone, 0.18f)
        val l = if (dockStyle == 1) dockRect.left else 0f; val r = if (dockStyle == 1) dockRect.right else width.toFloat()
        dockThread = LinearGradient(l, 0f, r, 0f, intArrayOf(of(hot, 0), of(hot, 120), of(hot, 230), of(hot, 120), of(hot, 0)), floatArrayOf(0f, 0.2f, 0.5f, 0.8f, 1f), Shader.TileMode.CLAMP)
        val body = WidgetTint.blend(Color.WHITE, tone, if (darkInk) 0.06f else 0.30f)
        dockVeil = LinearGradient(0f, dockRect.top - 4f * d, 0f, height.toFloat(), of(body, if (darkInk) 120 else 62), of(body, if (darkInk) 40 else 12), Shader.TileMode.CLAMP)
        return tone
    }

    /** Un hilo de luz con un resplandor corto alrededor, por [dockPath]. */
    private fun drawThread(c: Canvas) {
        dockPaint.style = Paint.Style.STROKE; dockPaint.strokeCap = Paint.Cap.ROUND; dockPaint.shader = dockThread
        dockPaint.alpha = 20; dockPaint.strokeWidth = 9f * d; c.drawPath(dockPath, dockPaint)
        dockPaint.alpha = 40; dockPaint.strokeWidth = 4f * d; c.drawPath(dockPath, dockPaint)
        dockPaint.alpha = 255; dockPaint.strokeWidth = 1.2f * d; c.drawPath(dockPath, dockPaint)
        dockPaint.shader = null; dockPaint.style = Paint.Style.FILL
    }

    /** Repisa: los iconos se apoyan en un canto de luz y se reflejan debajo. */
    private fun drawShelf(c: Canvas, m: HomeModel, rects: List<RectF>) {
        tuneDock()
        val foot = dockRect.centerY() + iconPx / 2f; val y = foot + 3f * d; val r = RectF()
        for (i in m.dock.indices) {
            if (isHidden(m.dock[i])) continue
            val s = rects[i]
            // Al levantarlo, el reflejo se apaga.
            val near = 1f - abs(s.bottom - foot) / (22f * d); if (near <= 0.02f) continue
            val b = mirrorOf(m.dock[i].icon) ?: continue
            r.set(s.left, y + 1.5f * d, s.right, y + 1.5f * d + s.height() * MIRROR)
            bmpPaint.alpha = (255 * near).toInt(); c.drawBitmap(b, null, r, bmpPaint)
        }
        bmpPaint.alpha = 255
        dockPath.rewind(); dockPath.moveTo(dockRect.left, y); dockPath.lineTo(dockRect.right, y); drawThread(c)
    }

    /** Horizonte: un velo de cristal que sube desde el borde de la pantalla y acaba en una curva muy abierta. */
    private fun drawHorizon(c: Canvas) {
        tuneDock()
        val w = width.toFloat(); val top = dockRect.top - 4f * d; val side = dockRect.top + 12f * d
        dockPath.rewind(); dockPath.moveTo(0f, side); dockPath.quadTo(w / 2f, 2f * top - side, w, side)
        dockPath.lineTo(w, height.toFloat()); dockPath.lineTo(0f, height.toFloat()); dockPath.close()
        dockPaint.shader = dockVeil; dockPaint.alpha = 255; c.drawPath(dockPath, dockPaint)
        dockPath.rewind(); dockPath.moveTo(0f, side); dockPath.quadTo(w / 2f, 2f * top - side, w, side); drawThread(c)
    }

    private fun drawDock(c: Canvas, m: HomeModel, rects: List<RectF>) {
        if (dockGlass) when (dockStyle) { 1 -> drawShelf(c, m, rects); 2 -> drawHorizon(c) }
        val r = RectF()
        for (i in m.dock.indices) {
            if (isHidden(m.dock[i])) continue
            r.set(rects[i])
            val ps = pressScale(m.dock[i])
            if (ps < 1f) { val cx = r.centerX(); val cy = r.centerY(); val hw = r.width() * ps / 2; val hh = r.height() * ps / 2; r.set(cx - hw, cy - hh, cx + hw, cy + hh) }
            c.drawBitmap(m.dock[i].icon, null, r, bmpPaint)
            drawBadge(c, r, badgeCount(m.dock[i]))
        }
    }

    private fun drawDots(c: Canvas, pages: Int) {
        if (pages <= 1) return
        val ink = if (darkInk) 0x1B1F2E else 0xFFFFFF
        val y = dockRect.top - 16f * d
        val spacing = 12f * d
        val x0 = width / 2f - (pages - 1) * spacing / 2f
        val pos = scrollX0 / width
        for (p in 0 until pages) {
            val a = (1f - min(abs(pos - p), 1f))
            dotPaint.color = ((if (ink == 0xFFFFFF) 90 + 165 * a else 60 + 140 * a).toInt() shl 24) or ink
            c.drawCircle(x0 + p * spacing, y, (2.6f + 1.2f * a) * d, dotPaint)
        }
    }

    private fun drawDropTarget(c: Canvas) {
        val dg = drag ?: return
        if (hoverPage < 0 || hoverMerge != null || hoverDock >= 0) return
        // Sin contorno encima de otro icono: aparece cuando ya se apartó.
        if (shiftKey == cellKey(hoverPage, hoverCol, hoverRow)) { if (shift == null) return }
        else if (!shift.isNullOrEmpty() || model?.fits(hoverPage, hoverCol, hoverRow, dg.spanX, dg.spanY) != true) return
        val r = visualRect(dg, hoverPage, hoverCol, hoverRow, RectF())
        r.offset(-scrollX0, 0f)
        r.inset(-4f * d, -4f * d)
        val rad = radiusOf(dg, r) + 4f * d
        c.drawRoundRect(r, rad, rad, targetFill)
        c.drawRoundRect(r, rad, rad, dashPaint)
    }

    private fun resizeHandles(w: HomeItem, out: Array<RectF>) {
        val r = RectF(anim[w] ?: targetRect(w, RectF())); r.offset(-scrollX0, 0f)
        val hs = 14f * d
        out[0].set(r.left - hs, r.centerY() - hs, r.left + hs, r.centerY() + hs)
        out[1].set(r.centerX() - hs, r.top - hs, r.centerX() + hs, r.top + hs)
        out[2].set(r.right - hs, r.centerY() - hs, r.right + hs, r.centerY() + hs)
        out[3].set(r.centerX() - hs, r.bottom - hs, r.centerX() + hs, r.bottom + hs)
    }

    private val handles = arrayOf(RectF(), RectF(), RectF(), RectF())

    private fun drawResizeFrame(c: Canvas) {
        val w = resizing ?: run { drawGrip(c); return }
        val r = RectF(anim[w] ?: targetRect(w, RectF())); r.offset(-scrollX0, 0f)
        r.inset(-3f * d, -3f * d)
        val rad = (if (w === pulled) pullRadius else radiusOf(w, r)) + 3f * d
        // Mientras se estira, el propio borde del cristal hace de marco.
        ringAmt += (ringGoal(w) - ringAmt) * ease(0.25f)
        if (abs(ringGoal(w) - ringAmt) < 0.004f) ringAmt = ringGoal(w)
        ringPaint.alpha = (204 * ringAmt).toInt()
        c.drawRoundRect(r, rad, rad, ringPaint)
        ringPaint.alpha = 204
        resizeHandles(w, handles)
        if (pulled === w) {
            // El tirador va en la punta del cristal.
            val h = handles[pullEdge]; val tip = if (onGlass(w)) bulge * min(glow, 1f) else 0f
            if (pullEdge == 0 || pullEdge == 2) h.offset(if (pullEdge == 0) -tip else tip, pullSide - h.centerY())
            else h.offset(pullSide - scrollX0 - h.centerX(), if (pullEdge == 1) -tip else tip)
        }
        // Agarrada por la esquina, sin tiradores: el propio cristal sigue al dedo.
        if (!quickResize) for (i in 0 until 4) {
            val h = handles[i]
            handlePaint.color = if (i == resizeEdge) 0xFFBFE3FF.toInt() else Color.argb((255 * (0.25f + 0.75f * ringAmt)).toInt(), 255, 255, 255)
            c.drawCircle(h.centerX(), h.centerY(), (if (i == resizeEdge) 9f else 7f) * d, handlePaint)
        }
        if (quickResize) {
            // La esquina agarrada: un arco de luz que sigue la curva del cristal, para saber que va en el dedo.
            val g = if (pulled === w) quickAt.apply { set(pullAt[0] - scrollX0, pullAt[1], pullAt[2] - scrollX0, pullAt[3]) } else quickAt.apply { set(r); inset(3f * d, 3f * d) }
            val q = (if (pulled === w) pullRadius else rad - 3f * d).coerceAtLeast(8f * d)
            val x0 = if (quickRight) g.right - 2f * q else g.left; val y0 = if (quickBottom) g.bottom - 2f * q else g.top
            quickArc.set(x0, y0, x0 + 2f * q, y0 + 2f * q)
            val from = when { quickRight && quickBottom -> 0f; quickBottom -> 90f; !quickRight -> 180f; else -> 270f } + 12f
            cornerPaint.strokeWidth = 9f * d; cornerPaint.alpha = 46; c.drawArc(quickArc, from, 66f, false, cornerPaint)
            cornerPaint.strokeWidth = 3f * d; cornerPaint.alpha = 225; c.drawArc(quickArc, from, 66f, false, cornerPaint)
        }
    }
    /** Con el menú de un icono abierto, el arco de su esquina: tirando de él sale su widget. */
    private fun drawGrip(c: Canvas) {
        val it = budItem ?: return
        if (menuEntries == null || menuP <= 0.01f) return
        val r = targetRect(it, quickAt); r.offset(-scrollX0, 0f); r.inset(-5f * d, -5f * d)
        val q = iconPx * 0.28f + 5f * d
        val x0 = if (quickRight) r.right - 2f * q else r.left; val y0 = if (quickBottom) r.bottom - 2f * q else r.top
        quickArc.set(x0, y0, x0 + 2f * q, y0 + 2f * q)
        val from = when { quickRight && quickBottom -> 0f; quickBottom -> 90f; !quickRight -> 180f; else -> 270f } + 10f
        cornerPaint.strokeWidth = 9f * d; cornerPaint.alpha = (46 * menuP).toInt(); c.drawArc(quickArc, from, 70f, false, cornerPaint)
        cornerPaint.strokeWidth = 3.2f * d; cornerPaint.alpha = (235 * menuP).toInt(); c.drawArc(quickArc, from, 70f, false, cornerPaint)
    }
    private val quickAt = RectF()
    private val quickArc = RectF()
    private val cornerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; color = Color.WHITE }

    private fun drawDragged(c: Canvas, item: HomeItem) {
        if (item is WidgetItem) return // la vista del widget sigue al dedo
        val r = heldRect(RectF())
        if (item is AppItem) { val cut = r.width() * 0.1f * mergeAmt; r.inset(cut, cut) }
        // Se alarga hacia donde va y se inclina un poco, como si pesara.
        val lx = r.centerX() - tailX; val ly = r.centerY() - tailY
        val lag = if (carried === item) min(hypot(lx, ly) / iconPx, 1f) else 0f
        c.save()
        if (lag > 0.01f) {
            val way = Math.toDegrees(kotlin.math.atan2(ly, lx).toDouble()).toFloat()
            c.translate(r.centerX(), r.centerY())
            c.rotate((lx / iconPx).coerceIn(-1f, 1f) * 7f)
            c.rotate(way); c.scale(1f + 0.09f * lag, 1f - 0.07f * lag); c.rotate(-way)
            c.translate(-r.centerX(), -r.centerY())
        }
        when (item) {
            is AppItem -> c.drawBitmap(item.app.icon, null, r, bmpPaint)
            is FolderItem -> {
                if (item.big) drawBigFolder(c, item, r) else drawMinis(c, item.apps, 0, r)
            }
            is WidgetItem -> Unit
        }
        c.restore()
    }

    private fun drawFolderPanel(canvas: Canvas, f: FolderItem) {
        val w = width; val h = height
        val p = folderGeo
        val fade = folderFade.coerceIn(0f, 1f)
        dimPaint.color = Color.argb((fade * 70).toInt(), 0, 0, 0)
        // De sobra por los lados: al volver de una app se dibuja algo encogido.
        canvas.drawRect(-0.1f * w, -0.1f * h, 1.1f * w, 1.1f * h, dimPaint)

        val target = panelLayout(f, RectF())
        val from = folderFrom
        // A medio camino el lado que mira al icono se queda atrás y el contrario se adelanta: se estira como una gota.
        // Solo al abrir: al cerrar, una carpeta del borde parecía tirar hacia la esquina.
        val pull = if (folderAnim?.isRunning == true) (4f * p * (1f - p)).coerceIn(0f, 1f) * folderDrop else 0f
        val dirX = from.centerX() - target.centerX(); val dirY = from.centerY() - target.centerY()
        val away = max(hypot(dirX, dirY), iconPx.toFloat())
        fun side(a: Float, b: Float, toward: Float) = lerp(a, b, p - pull * toward * if (toward > 0f) 0.24f else 0.07f)
        panelRect.set(
            side(from.left, target.left, -dirX / away), side(from.top, target.top, -dirY / away),
            side(from.right, target.right, dirX / away), side(from.bottom, target.bottom, dirY / away),
        )
        stepPanel(target)
        pullPanel(panelRect)
        panelGlass.dark = dark
        // Casi sin blanco: el color lo pone el escritorio, doblado en un borde ancho como una gota.
        // Al cerrar acaba con las medidas exactas del cristal del icono (prepareGlass): el relevo no se nota.
        val near = folderAsIcon
        panelGlass.refractPx = lerp(refractDp + 26f, refractDp, near) * d
        panelGlass.bezelPx = lerp(30f, 12f, near) * d
        panelGlass.tint = lerp(if (dark) tint * 0.7f else tint * 0.35f, tint * 0.6f, near)
        panelGlass.chroma = lerp(0.14f, 0.09f, near)
        // Lo de alrededor se oscurece: sin esto el panel parece encendido.
        panelGlass.dim = 0.16f * fade * (1f - near)
        panelGlass.shadow = lerp(fade, 0.6f, near)
        panelGlass.glowX = dragX - dragOffX + dragW / 2f; panelGlass.glowY = dragY - dragOffY + dragHt / 2f
        panelGlass.glowRadius = iconPx * 1.7f; panelGlass.glowStrength = panelGlow
        panelGlass.bulgePx = (10f + 62f * panelTense) * d
        // Lo que queda del icono mientras el panel se aleja de él; el cuello entre los dos lo pone el propio cristal.
        val rest = if (pull > 0.01f && folderDrop >= 1f && p < 0.62f) RectF(from).apply { val k = p.coerceAtLeast(0f) / 0.62f * 0.5f; inset(width() * k, height() * k) } else null
        val fromR = folderRadius(f, folderFrom)
        val takes = folderTakes
        panelGlass.mergePx = if (rest != null) (10f + 60f * pull) * d else if (takes) 16f * d * (p / FOLDER_TAKE).coerceIn(0f, 1f) else 0f
        // El desenfoque se va con el desvanecido, no de golpe.
        drawGlass(canvas, panelNode, panelSoft, panelGlass, panelRect, max(4f * d, lerp(fromR, 34f * d, p)),
            max(0.5f, lerp(lerp(blurDp * 0.6f, blurDp, near), 19f, fade)) * d, folderSolid, also = rest ?: if (takes) from else null, alsoRadius = if (takes) fromR else -1f)

        // Contenido: cada app viaja entre su miniatura exacta en el icono de la carpeta y
        // su sitio en el panel. Al terminar de cerrar ya está donde va la miniatura real,
        // así el relevo es invisible (sin "clic" final).
        // Al cerrar, los textos se van en cuanto el panel empieza a encoger: si esperan al
        // desvanecido se quedan un instante en pantalla cuando la carpeta ya es un icono.
        val textA = (255 * ((min(folderFade, p) - 0.7f) / 0.3f).coerceIn(0f, 1f)).toInt()
        val pw = max(target.width(), 1f)
        val nMini = if (f.big) f.shownApps else min(9, f.apps.size)
        labelPaint.alpha = textA
        val r = RectF()
        val mini = RectF()
        val cellW2 = (target.width() - 2 * panelPad) / panelCols
        canvas.save()
        // Al cerrar desde la primera página cada icono va a su ritmo: uno que ya llegó a su miniatura queda fuera
        // del panel, que aún viene de camino, así que no se recorta (las de otras páginas no se dibujan).
        val queued = folderCloseT >= 0f
        val page0 = if (folderAway) shownPage(f) else 0
        val queue = queueOf(f)
        // Recorte con la forma del panel: al pasar de página los iconos no salen de la carpeta.
        val inside = Path().apply { val cr = max(4f * d, lerp(fromR, 34f * d, p)); addRoundRect(panelRect, cr, cr, Path.Direction.CW) }
        if (!queued) canvas.clipPath(inside)
        val dragged = panelApp
        val held = if (dragged != null) f.apps.indexOf(dragged) else -1
        val gap = holeIn(f)
        panelSettling = panelMoves
        var iconsMove = false
        for (i in f.apps.indices) {
            if (i == held) continue
            val j = if (held < 0 || i < held) i else i - 1
            panelIcon(if (held >= 0 && j >= panelGap) j + 1 else j, target, r)
            if (gap in 0..j) mix(r, panelIcon(j + 1, target, mini), holeSize())
            if (panelPos.size > 0) {
                val tx = r.left + folderScroll
                val cur = panelPos.getOrPut(f.apps[i]) { PointF(tx, r.top) }
                val k = ease(0.28f)
                cur.x += (tx - cur.x) * k; cur.y += (r.top - cur.y) * k
                if (abs(tx - cur.x) > 0.5f || abs(r.top - cur.y) > 0.5f) { panelSettling = true; iconsMove = true } else cur.set(tx, r.top)
                r.offsetTo(cur.x - folderScroll, cur.y)
            }
            // En una carpeta ancha se ven también apps de la segunda página del panel: viajan igual.
            val morph = i < nMini
            // Cerrando desde otra página: las de la primera aparecen en el icono (más abajo, sin recorte).
            if (morph && folderAway) continue
            if ((!morph || p >= 0.999f) && (r.right < target.left - cellW2 || r.left > target.right + cellW2)) continue
            if (queued) {
                val k = i - page0 * panelPerPage
                if (k !in 0 until queue) continue
                // Adónde va: su miniatura; si no cabe en el icono, los tres puntos; desde otra página, el centro.
                if (morph) miniSlot(f, from, i, mini)
                else if (f.big && !folderAway) moreBox(f, from, mini)
                else { val s = from.width() * 0.24f; mini.set(from.centerX() - s / 2f, from.centerY() - s / 2f, from.centerX() + s / 2f, from.centerY() + s / 2f) }
                // Mientras le llega el turno viaja dentro del panel que se encoge, ya con el tamaño camino del de su
                // sitio: si se encogiera con el panel quedaría más pequeña que su hueco y crecería al llegar (una estela).
                val sx = panelRect.width() / pw; val sy = panelRect.height() / max(target.height(), 1f)
                val cx = panelRect.left + (r.centerX() - target.left) * sx; val cy = panelRect.top + (r.centerY() - target.top) * sy
                val hw = lerp(mini.width(), r.width(), p) / 2f; val hh = lerp(mini.height(), r.height(), p) / 2f
                val q = closeTurn(k, queue)
                val x = lerp(cx, mini.centerX(), q); val y = lerp(cy, mini.centerY(), q)
                val qw = lerp(hw, mini.width() / 2f, q); val qh = lerp(hh, mini.height() / 2f, q)
                r.set(x - qw, y - qh, x + qw, y + qh)
                // Las que no se quedan a la vista en el icono se apagan al entrar.
                bmpPaint.alpha = if (morph) 255 else if (!folderAway) (255 * (1f - q) * (1f - q)).toInt()
                    else (255 * (1f - ((q - 0.5f) / 0.5f).coerceIn(0f, 1f).let { it * it * (3f - 2f * it) })).toInt()
            } else if (morph) {
                miniSlot(f, from, i, mini)
                r.set(lerp(mini.left, r.left, p), lerp(mini.top, r.top, p), lerp(mini.right, r.right, p), lerp(mini.bottom, r.bottom, p))
                bmpPaint.alpha = 255
            } else if (f.big && i < panelPerPage && !folderAway) {
                // Las demás salen de los tres puntos y vuelven a ellos.
                moreBox(f, from, mini)
                r.set(lerp(mini.left, r.left, p), lerp(mini.top, r.top, p), lerp(mini.right, r.right, p), lerp(mini.bottom, r.bottom, p))
                val a = (p * 1.8f).coerceIn(0f, 1f)
                bmpPaint.alpha = (255 * a * a).toInt()
            } else {
                // Las de otras páginas se encogen con el panel y se desvanecen.
                val sx = panelRect.width() / pw; val sy = panelRect.height() / max(target.height(), 1f)
                val l = panelRect.left + (r.left - target.left) * sx
                val t = panelRect.top + (r.top - target.top) * sy
                r.set(l, t, l + r.width() * sx, t + r.height() * sy)
                bmpPaint.alpha = (255 * p.coerceIn(0f, 1f) * p.coerceIn(0f, 1f)).toInt()
            }
            if (!isHidden(f.apps[i])) { canvas.drawBitmap(f.apps[i].icon, null, r, bmpPaint); if (panelContent > 0.9f) drawBadge(canvas, r, badgeCount(f.apps[i])) }
            if (showLabels && textA > 0) {
                val text = shortLabel(f.apps[i].label, cellW2 - 6f * d)
                canvas.drawText(text, 0, text.length, r.centerX(), r.bottom + 16f * d, labelPaint)
            }
        }
        // La casilla «+», tras la última app: entra y se va con los textos.
        if (textA > 0) {
            panelIcon(f.apps.size, target, r)
            if (gap >= 0) mix(r, panelIcon(f.apps.size + 1, target, mini), holeSize())
            if (r.right > target.left - cellW2 && r.left < target.right + cellW2) {
                val sx = panelRect.width() / pw; val sy = panelRect.height() / max(target.height(), 1f)
                val l = panelRect.left + (r.left - target.left) * sx; val t = panelRect.top + (r.top - target.top) * sy
                r.set(l, t, l + r.width() * sx, t + r.height() * sy)
                // Al cerrar no hay recorte: la casilla que está en la página de al lado asomaba suelta por el borde.
                canvas.save(); if (queued) canvas.clipPath(inside)
                drawAdd(canvas, r, textA)
                if (showLabels) canvas.drawText(L("Añadir", "Add"), r.centerX(), r.bottom + 16f * d, labelPaint)
                canvas.restore()
            }
        }
        if (f.big) drawMore(canvas, f, from, (1f - p * 3f).coerceIn(0f, 1f))
        if (dragged == null && (!panelSettling || panelMoves && !iconsMove)) panelPos.clear()
        canvas.restore()
        if (folderAway) {
            // Las miniaturas se asoman en su sitio mientras la página de delante se encoge y se va.
            val a = ((1f - p) / 0.6f).coerceIn(0f, 1f)
            if (a > 0.004f) for (i in 0 until nMini) {
                if (isHidden(f.apps[i])) continue
                miniSlot(f, from, i, mini)
                val k = mini.width() * 0.09f * (1f - a); mini.inset(k, k)
                bmpPaint.alpha = (255 * a * a * (3f - 2f * a)).toInt()
                canvas.drawBitmap(f.apps[i].icon, null, mini, bmpPaint)
            }
        }
        bmpPaint.alpha = 255
        if (textA > 0) {
            titlePaint.alpha = textA
            if (!naming) canvas.drawText(f.name, panelRect.centerX(), panelRect.top - 22f * d, titlePaint)
            val pages = folderPages(f)
            if (pages > 1) {
                val spacing = 12f * d
                val x0 = panelRect.centerX() - (pages - 1) * spacing / 2f
                val y = panelRect.bottom + 18f * d
                val pos = folderScroll / max(target.width(), 1f)
                for (pg in 0 until pages) {
                    val a = 1f - min(abs(pos - pg), 1f)
                    dotPaint.color = Color.argb(((90 + 165 * a) * textA / 255f).toInt(), 255, 255, 255)
                    canvas.drawCircle(x0 + pg * spacing, y, (2.6f + 1.2f * a) * d, dotPaint)
                }
            }
        }
        bmpPaint.alpha = 255
        labelPaint.alpha = 255
        titlePaint.alpha = 255
    }

    // Casilla «+»: una placa de cristal pintada. Doblar de verdad lo de detrás costaría otra pasada de la GPU y rehacerla en cada
    // cuadro al pasar de página; sobre un panel que ya es cristal, el brillo y el canto bastan.
    private val addFill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val addRim = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val addMark = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; color = Color.WHITE }
    private var addKey = 0
    private fun drawAdd(c: Canvas, r: RectF, alpha: Int) {
        val s = iconPx.toFloat()
        val key = iconPx * 2 + if (dark) 1 else 0
        if (key != addKey) {
            addKey = key
            val k = if (dark) 0.6f else 1f
            fun w(a: Float) = Color.argb((255 * a * k).toInt(), 255, 255, 255)
            addFill.shader = LinearGradient(0f, 0f, s, s, intArrayOf(w(0.40f), w(0.16f), w(0.24f)), floatArrayOf(0f, 0.55f, 1f), Shader.TileMode.CLAMP)
            addRim.shader = LinearGradient(0f, 0f, s, s, intArrayOf(w(0.95f), w(0.22f), w(0.60f)), floatArrayOf(0f, 0.5f, 1f), Shader.TileMode.CLAMP)
            addRim.strokeWidth = 1.2f * d; addMark.strokeWidth = 2.6f * d
        }
        addFill.alpha = alpha; addRim.alpha = alpha; addMark.alpha = alpha
        val m = s * 0.004f; val q = s * 0.24f; val h = s * 0.18f
        c.save()
        c.translate(r.left, r.top); c.scale(r.width() / s, r.height() / s)
        c.drawRoundRect(m, m, s - m, s - m, q, q, addFill)
        val e = m + addRim.strokeWidth / 2f
        c.drawRoundRect(e, e, s - e, s - e, q, q, addRim)
        c.drawLine(s / 2f - h, s / 2f, s / 2f + h, s / 2f, addMark)
        c.drawLine(s / 2f, s / 2f - h, s / 2f, s / 2f + h, addMark)
        c.restore()
    }

    private fun lerp(a: Float, b: Float, t: Float) = a + (b - a) * t

    /** Ritmo de refresco: fluido al interactuar; en reposo ~12 fps con la luz (60 al inclinar, 8 tras un menú o carpeta) y 0 con la luz en calma, en ahorro, con foto o bajo el cajón. */
    private fun scheduleNext() {
        // La luz se mueve muy despacio: 12 cuadros por segundo bastan salvo que se incline el teléfono;
        // entonces va a 60, o se vería avanzar a saltos.
        val tilting = tilt.gliding && !underWindow
        drawnMinute = System.currentTimeMillis() / 60000L
        if (paused) return
        val now = SystemClock.elapsedRealtime()
        // Con algo encima (cajón, menú o carpeta) el escritorio casi no se ve: basta con
        // terminar lo que esté animándose, sin alargar el refresco tras el último toque.
        val behind = covered || menuEntries != null || openFolder != null
        val active = (touching && !covered) || settling && !covered || isDragging || resizeMoving || panelSettling ||
            // Lo que se mueve lo dice cada animación: esto solo enlaza un toque con lo que arranque después.
            (!behind && now - lastInteraction < 150) ||
            scrollAnim.isRunning || folderAnim?.isRunning == true || folderScrollAnim.isRunning ||
            closeAnim?.isRunning == true || launchAnim?.isRunning == true || menuAnim?.isRunning == true || dissolves.isNotEmpty() || waveAnim?.isRunning == true || riseAnim?.isRunning == true
        // Un solo aviso pendiente a la vez: si no, cada redibujado externo añadía otra cadena.
        removeCallbacks(idleTick); removeCallbacks(tiltTick)
        // Pedir la frecuencia alta solo mientras algo se mueve (Android 15+).
        if (android.os.Build.VERSION.SDK_INT >= 35) {
            val rate = if (active || drawerAmt > 0f && drawerAmt < 1f) REQUESTED_FRAME_RATE_CATEGORY_HIGH else if (tilting) REQUESTED_FRAME_RATE_CATEGORY_NORMAL else REQUESTED_FRAME_RATE_CATEGORY_DEFAULT
            if (requestedFrameRate != rate) requestedFrameRate = rate
        }
        when {
            active -> postInvalidateOnAnimation()
            covered -> Unit
            // También con un menú o una carpeta abiertos: su cristal deja ver la luz, y a 4 cuadros
            // por segundo se veía avanzar a tirones al ladear el teléfono.
            tilting -> postOnAnimation(tiltTick)
            // Nada se mueve: con foto, en ahorro o con la luz ya en calma. Solo queda la hora.
            photo != null || saver || underWindow || lightClock.still -> if (showClock) postDelayed(idleTick, LightClock.toNextMinute())
            behind -> postDelayed(idleTick, 120)
            else -> postDelayed(idleTick, 83)
        }
        // Con foto la luz no se dibuja y su reloj no llega a calmarse (no hay cuadros que lo lleven): el sensor se quedaba rápido.
        tilt.rest(!tilting && !active && (lightClock.still || photo != null || saver || underWindow || covered))
    }

    // ---------------- Menú de cristal (pulsación larga) ----------------

    /** [look]: una opción que se ve dibujada (LOOK_…); [on]: es la que está puesta. [own]: un acceso de la propia app, con su icono [pic]. */
    class MenuEntry(val id: Int, val label: String, val danger: Boolean = false, val icon: Int = 0, val tile: Boolean = false, val fx: Int = -1, val look: Int = 0, var on: Boolean = false, val own: Boolean = false) {
        var pic: android.graphics.Bitmap? = null
        /** Una fila de texto, a todo lo ancho. */
        val row: Boolean get() = !tile && look == 0 && !own
    }

    private var menuEntries: List<MenuEntry>? = null
    private var menuTitle: String? = null
    private var menuPick: ((Int) -> Unit)? = null
    private val menuRect = RectF()
    private var menuCells: Array<RectF> = emptyArray()
    private var menuTileBottom = 0f
    private var menuP = 0f
    private var menuAnim: ValueAnimator? = null
    private var menuPressed = -1
    private var menuAnchorX = 0f
    private var menuAnchorY = 0f
    private val menuNode = RenderNode("hg-menu")
    private val menuGlass = GlassMaterial(GlassMaterial.ONE)
    private val menuText = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 15.5f * d }
    private val menuTileText = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 11.5f * d; textAlign = Paint.Align.CENTER }
    private val menuTitlePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = 13f * d; typeface = Typeface.create(Typeface.DEFAULT, 600, false)
    }
    private val glyphPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
    private val menuRowH get() = 46f * d
    private val menuTileH get() = (if (menuFx) 124f else 62f) * d
    private val menuLookH get() = 84f * d
    private val MENU_OWN = 45f
    /** El menú enseña transiciones en movimiento. */
    private val menuFx: Boolean get() = menuEntries?.any { it.fx >= 0 } == true
    private val menuTitleH get() = if (menuTitle != null) 34f * d else 0f
    private val menuEase = PathInterpolator(0.2f, 0f, 0f, 1f)

    val isMenuOpen: Boolean get() = menuEntries != null

    // De dónde sale: lo que se mantuvo pulsado, o nada si fue en un hueco.
    private var menuHit: Hit? = null
    private val menuSource = RectF()
    /** El menú queda a un lado de lo elegido, sin pisarlo: puede ir unido a ello. */
    private var menuTied = false
    /** Forma de la que nace: una gota en el borde de lo elegido, o el menú anterior si este lo sustituye. */
    private val menuSeed = RectF()
    private var menuSwap = false
    private val menuNow = RectF()
    /** El orden del escritorio al abrirlo: si cambia, lo elegido ya no está donde estaba. */
    private var menuRev = 0

    private fun hitRect(h: Hit?): RectF? = when (h) {
        is HitItem -> h.rect; is HitBigFolderApp -> h.rect; is HitDockApp -> h.rect; is HitPanelApp -> h.rect; else -> null
    }
    /** El nombre que ya se lee debajo de lo elegido: el menú no lo repite. */
    private fun shownName(h: Hit?): String? = when (h) {
        is HitItem -> when (val i = h.item) { is AppItem -> if (showLabels) i.app.label else null; is FolderItem -> if (showFolderLabels) i.name else null; else -> null }
        is HitPanelApp -> if (showLabels) h.app.label else null
        else -> null
    }

    fun showMenu(x: Float, y: Float, title: String?, entries: List<MenuEntry>, onPick: (Int) -> Unit) {
        if (entries.isEmpty()) return
        val was = if (menuEntries != null && menuP > 0.5f && !menuNow.isEmpty) RectF(menuNow) else null
        val name = shownName(menuHit)
        menuEntries = entries; menuTitle = if (title == name) null else title; menuPick = onPick; menuPressed = -1
        menuRev = HomeModel.revision
        var tiles = 0; var looks = 0; var owns = 0; for (e in entries) if (e.tile) tiles++ else if (e.look != 0) looks++ else if (e.own) owns++
        val rows = entries.size - tiles - looks - owns
        // Muchos botones, en dos filas parejas: en una lista el menú no cabía junto al icono.
        val across = if (tiles <= 5 || menuFx) tiles else (tiles + 1) / 2
        val tileRows = if (tiles == 0) 0 else (tiles + across - 1) / across
        val ownRows = (owns + 1) / 2
        val pad = 8f * d
        val mw = max(236f * d, across * (if (menuFx) 88f else 63f) * d + 2f * pad)
        val mh = 2f * pad + menuTitleH + tileRows * menuTileH + (if (owns > 0) ownRows * MENU_OWN * d + 8f * d else 0f) + (if (looks > 0) menuLookH + 2f * d else 0f) + rows * menuRowH + (if (rows > 0 && entries.size > rows) 6f * d else 0f)
        val margin = 14f * d
        val from = hitRect(menuHit)
        // Sin pisar el nombre, que se sigue leyendo entre lo elegido y el menú.
        var top = if (from != null) from.bottom + (if (name != null) 30f else 14f) * d else y + 20f * d
        val above = if (from != null) from.top - 14f * d else y - 20f * d
        if (top + mh > height - insetBottom - margin) top = above - mh
        top = top.coerceIn(insetTop + margin, max(insetTop + margin, height - insetBottom - margin - mh))
        val left = max(margin, min((from?.centerX() ?: x) - mw / 2f, width - margin - mw))
        menuRect.set(left, top, left + mw, top + mh)
        // Celdas: una fila de botones, luego las opciones dibujadas y después las filas de texto.
        val cells = Array(entries.size) { RectF() }
        var yy = top + pad + menuTitleH
        if (tiles > 0) {
            val tw = (mw - 2f * pad) / across
            var k = 0
            for (i in entries.indices) if (entries[i].tile) { val x = left + pad + (k % across) * tw; val y0 = yy + (k / across) * menuTileH; cells[i].set(x, y0, x + tw, y0 + menuTileH); k++ }
            yy += tileRows * menuTileH
        }
        if (looks > 0) {
            val gap = 8f * d; val lw = (mw - 2f * pad - gap * (looks - 1)) / looks
            var k = 0
            yy += 2f * d
            for (i in entries.indices) if (entries[i].look != 0) { cells[i].set(left + pad + k * (lw + gap), yy, left + pad + k * (lw + gap) + lw, yy + menuLookH); k++ }
            yy += menuLookH
        }
        if (owns > 0) {
            val gap = 6f * d; val ow = (mw - 2f * pad - gap) / 2f; val oh = MENU_OWN * d
            var k = 0
            yy += 6f * d
            for (i in entries.indices) if (entries[i].own) {
                val x = left + pad + (k % 2) * (ow + gap); val y0 = yy + (k / 2) * oh
                // El último, si va solo, ocupa la fila.
                cells[i].set(x, y0, if (k == owns - 1 && k % 2 == 0) left + mw - pad else x + ow, y0 + oh - 5f * d); k++
            }
            yy += ownRows * oh + 2f * d
        }
        if (rows > 0 && entries.size > rows) yy += 6f * d
        menuTileBottom = yy
        for (i in entries.indices) if (entries[i].row) { cells[i].set(left + pad, yy, left + mw - pad, yy + menuRowH); yy += menuRowH }
        menuCells = cells
        menuSource.setEmpty(); if (from != null) menuSource.set(from)
        menuTied = from != null && !RectF.intersects(menuRect, from)
        menuAnchorX = (from?.centerX() ?: x).coerceIn(left + 40f * d, left + mw - 40f * d)
        menuAnchorY = if (top + mh / 2f > (from?.centerY() ?: y)) top else top + mh
        menuSwap = was != null
        if (was != null) { menuSeed.set(was); menuP = 0f } else seedMenu(x, y)
        animateMenu(true)
        if (resizing == null) performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK) // por la esquina ya vibró
    }

    /** La gota de la que nace, y a la que vuelve. */
    private fun seedMenu(x: Float, y: Float) {
        if (!menuTied) { menuSeed.set(x - 10f * d, y - 10f * d, x + 10f * d, y + 10f * d); menuSeed.offset(menuAnchorX - x, if (menuSource.isEmpty) 0f else menuAnchorY - y); return }
        val half = min(menuSource.width() * 0.3f, 34f * d)
        val edge = if (menuAnchorY >= menuSource.bottom) menuSource.bottom - 7f * d else menuSource.top + 7f * d
        menuSeed.set(menuAnchorX - half, edge - 6f * d, menuAnchorX + half, edge + 6f * d)
    }

    fun dismissMenu(animate: Boolean = true) {
        if (menuEntries == null) return
        if (!animate) { menuAnim?.cancel(); menuEntries = null; menuP = 0f; menuNow.setEmpty(); invalidate(); return }
        // Aunque sustituyera a otro, al cerrar vuelve a lo elegido.
        if (menuSwap) { menuSwap = false; seedMenu(menuAnchorX, menuAnchorY) }
        animateMenu(false)
    }

    private fun animateMenu(open: Boolean) {
        menuAnim?.cancel()
        val from = menuP
        val a = ValueAnimator.ofFloat(0f, 1f)
        a.duration = dur(if (open) 380 else 240)
        a.interpolator = LinearInterpolator()
        a.addUpdateListener { v ->
            val t = v.animatedValue as Float
            menuP = lerp(from, if (open) 1f else 0f, menuEase.getInterpolation(t))
            if (!open && t >= 1f) { menuEntries = null; menuP = 0f; menuNow.setEmpty() }
            invalidate()
        }
        a.start()
        menuAnim = a
    }

    private fun menuRowAt(x: Float, y: Float): Int {
        if (menuEntries == null || !menuRect.contains(x, y)) return -1
        for (i in menuCells.indices) if (menuCells[i].contains(x, y)) return i
        return -1
    }

    /** El gesto empezó con un menú abierto: es suyo hasta levantar el dedo, aunque el menú se cierre antes. */
    private var menuTouch = false

    private fun handleMenuTouch(e: MotionEvent) {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                if (grabGrip(e)) return
                touching = true; menuTouch = true
                if (!menuRect.contains(e.x, e.y)) { menuPressed = -2; dismissMenu() } else menuPressed = menuRowAt(e.x, e.y)
                invalidate()
            }
            MotionEvent.ACTION_MOVE -> if (menuPressed >= -1 && menuEntries != null) { menuPressed = menuRowAt(e.x, e.y); invalidate() }
            MotionEvent.ACTION_UP -> {
                touching = false
                val es = menuEntries
                val i = menuPressed
                menuPressed = -1
                if (es != null && i >= 0 && i == menuRowAt(e.x, e.y)) {
                    pickMenu(es[i])
                }
                invalidate()
            }
            MotionEvent.ACTION_CANCEL -> { touching = false; menuPressed = -1 }
        }
    }

    private fun pickMenu(e: MenuEntry) {
        val pick = menuPick
        if (e.look != 0) {
            // Se ve al momento y el menú sigue: así se comparan.
            for (o in menuEntries ?: return) if (o.look != 0) o.on = o === e
            performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            pick?.invoke(e.id); menuRev = HomeModel.revision
            invalidate(); return
        }
        dismissMenu()
        performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        pick?.invoke(e.id)
    }

    private val haloPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val haloSpot = Paint(Paint.ANTI_ALIAS_FLAG)
    /** El color con el que está hecho [haloSpot]: solo se rehace al cambiar de fondo o de color. */
    private var haloTone = 0
    private fun haloOf(tone: Int) {
        if (tone == haloTone) return
        haloTone = tone; val c = tone and 0xFFFFFF
        haloSpot.shader = android.graphics.RadialGradient(0f, 0f, 1f, intArrayOf(0xB0000000.toInt() or c, 0x6A000000 or c, c), floatArrayOf(0f, 0.6f, 1f), Shader.TileMode.CLAMP)
    }
    private val litPath = Path()
    private val menuShape = Path()
    private val ownBox = RectF()
    private val menuOwnText = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 13f * d }

    private fun drawMenu(canvas: Canvas) {
        val es = menuEntries ?: return
        val p = menuP
        if (p <= 0.001f && !menuSwap) return
        val shade = if (menuSwap) 1f else p
        // El color sale del fondo, como el del reloj: un lavanda fijo desentonaba con los demás.
        val brand = WidgetTint.menu(dark); haloOf(brand)
        // Lo elegido sigue encendido mientras esté en su sitio: no si se arrastra, se movió o se abrió encima.
        val hit = menuHit
        val lit = !menuSource.isEmpty && !isDragging && panelApp == null && pulled == null && menuRev == HomeModel.revision && !(hit is HitItem && openFolder != null)
        val app = when (hit) { is HitItem -> (hit.item as? AppItem)?.takeIf { !it.stretched }?.app; is HitBigFolderApp -> hit.app; is HitDockApp -> hit.app; is HitPanelApp -> hit.app; else -> null }
        val item = if (app == null) (hit as? HitItem)?.item else null
        val hole = lit && item != null
        canvas.save()
        if (hole) {
            val cr = radiusOf(item!!, menuSource)
            litPath.reset(); litPath.addRoundRect(menuSource, cr, cr, Path.Direction.CW); canvas.clipOutPath(litPath)
        }
        dimPaint.color = Color.argb((shade * 62).toInt(), 4, 4, 20)
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), dimPaint)
        if (lit) {
            val bare = item is WidgetItem && (widgetViews[item.widgetId] as? SafeWidgetView)?.bare == true
            if (app != null) {
                val k = menuSource.width() * 0.86f
                haloSpot.alpha = (255 * shade).toInt()
                canvas.save(); canvas.translate(menuSource.centerX(), menuSource.centerY()); canvas.scale(k, k); canvas.drawCircle(0f, 0f, 1f, haloSpot); canvas.restore()
            } else if (item != null && !bare) {
                val cr = radiusOf(item, menuSource)
                haloPaint.color = brand; haloPaint.setShadowLayer(13f * d, 0f, 0f, (brand and 0xFFFFFF) or ((165 * shade).toInt() shl 24))
                canvas.drawRoundRect(menuSource, cr, cr, haloPaint)
            }
        }
        if (hole && !menuTied) { canvas.restore(); canvas.save() } // sin sitio a un lado, el menú va por encima

        // La gota crece desde el borde de lo elegido hasta ser el menú. El cuello aguanta hasta casi el final y se suelta.
        val r = menuNow; r.set(menuSeed); mix(r, menuRect, p)
        val round = lerp(min(menuSeed.width(), menuSeed.height()) / 2f, 26f * d, min(1f, p * 1.4f))
        val neck = if (menuTied && !menuSwap && lit) 1f - ((p - 0.74f) / 0.24f).coerceIn(0f, 1f).let { it * it * (3f - 2f * it) } else 0f
        val gap = max(0f, if (menuAnchorY >= menuSource.bottom) r.top - menuSource.bottom else menuSource.top - r.bottom)
        menuGlass.dark = dark
        menuGlass.refractPx = (refractDp + 6f) * d
        menuGlass.bezelPx = 16f * d
        menuGlass.tint = if (dark) tint + 0.12f else tint + 0.32f
        menuGlass.chroma = 0.06f
        menuGlass.shadow = shade
        // Dos formas se unen cuando la mezcla pasa del doble de lo que las separa.
        menuGlass.mergePx = if (neck > 0.001f) (8f * d + gap * 2.7f) * neck else 0f
        drawGlass(canvas, menuNode, menuSoft, menuGlass, r, round, 28f * d, if (menuSwap) 1f else min(1f, p * 4f), also = if (neck > 0.001f) menuSeed else null, alsoRadius = 6f * d)
        canvas.restore()
        if (lit) {
            // Encima de la gota, que nace por debajo.
            if (app != null) { if (menuTied) canvas.drawBitmap(app.icon, null, menuSource, bmpPaint); if (menuTied) drawBadge(canvas, menuSource, badgeCount(app)) }
            else if (item is FolderItem) drawBadge(canvas, menuSource, badgeCount(item.apps), radiusOf(item, menuSource))
        }

        val seen = ((p - 0.42f) / 0.5f).coerceIn(0f, 1f)
        val a = (255 * seen).toInt()
        if (a == 0) return
        val fg = if (dark) Color.WHITE else 0xFF16181D.toInt()
        val soft = if (dark) WidgetTint.blend(0xFFC6C9DA.toInt(), brand, 0.34f) else WidgetTint.blend(0xFF5E6276.toInt(), brand, 0.26f)
        fun wash(alpha: Int) = (brand and 0xFFFFFF) or (alpha shl 24)
        val hair = if (dark) 0x24FFFFFF else 0x16000000
        fun ink(color: Int, k: Float = 1f): Int = (color and 0xFFFFFF) or ((Color.alpha(color) * seen * k).toInt() shl 24)
        canvas.save()
        menuShape.reset(); menuShape.addRoundRect(r, round, round, Path.Direction.CW); canvas.clipPath(menuShape)
        // Un velo del mismo tono, apenas: más oscuro de noche, para que las letras blancas se lean.
        fallbackPaint.color = ink(if (dark) (WidgetTint.blend(brand, 0xFF0A0E2C.toInt(), 0.45f) and 0xFFFFFF) or 0x34000000 else wash(0x14)); canvas.drawRect(r, fallbackPaint)
        val sc = lerp(0.94f, 1f, p)
        canvas.scale(sc, sc, menuAnchorX, menuAnchorY)
        val t = menuTitle
        if (t != null) {
            menuTitlePaint.color = ink(soft)
            val tt = TextUtils.ellipsize(t, menuTitlePaint, menuRect.width() - 36f * d, TextUtils.TruncateAt.END)
            canvas.drawText(tt, 0, tt.length, menuRect.left + 18f * d, menuRect.top + 8f * d + menuTitleH * 0.62f, menuTitlePaint)
        }
        var before: MenuEntry? = null
        for (i in es.indices) {
            val e = es[i]; val cell = menuCells[i]; val last = before; before = e
            val col = if (e.danger) soft else fg
            if (e.look != 0) { drawLook(canvas, e, cell, i == menuPressed, ::ink, soft, fg, brand); continue }
            if (e.own) {
                fallbackPaint.color = ink(if (dark) (if (i == menuPressed) wash(0x4A) else 0x17FFFFFF) else wash(if (i == menuPressed) 0x2E else 0x12))
                canvas.drawRoundRect(cell, 14f * d, 14f * d, fallbackPaint)
                val s = 22f * d; val x = cell.left + 9f * d; val pic = e.pic
                if (pic != null) { bmpPaint.alpha = a; ownBox.set(x, cell.centerY() - s / 2f, x + s, cell.centerY() + s / 2f); canvas.drawBitmap(pic, null, ownBox, bmpPaint); bmpPaint.alpha = 255 }
                else drawGlyph(canvas, G_OUT, x + s / 2f, cell.centerY(), 16f * d, soft, a)
                menuOwnText.color = ink(fg)
                val lt = TextUtils.ellipsize(e.label, menuOwnText, cell.right - 8f * d - (x + s + 8f * d), TextUtils.TruncateAt.END)
                canvas.drawText(lt, 0, lt.length, x + s + 8f * d, cell.centerY() + menuOwnText.textSize * 0.35f, menuOwnText)
                continue
            }
            if (i == menuPressed) { fallbackPaint.color = ink(wash(if (dark) 0x38 else 0x1E)); canvas.drawRoundRect(cell, 18f * d, 18f * d, fallbackPaint) }
            if (e.tile) {
                if (e.fx >= 0) {
                    val box = RectF(cell.centerX() - 30f * d, cell.top + 6f * d, cell.centerX() + 30f * d, cell.top + 96f * d)
                    PagePreview.draw(canvas, box, e.fx, dark, a)
                    if (e.icon == G_CHECK) {
                        box.inset(-3f * d, -3f * d)
                        glyphPaint.color = brand; glyphPaint.alpha = a; glyphPaint.strokeWidth = 2f * d
                        canvas.drawRoundRect(box, 14f * d, 14f * d, glyphPaint)
                    }
                    menuTileText.color = ink(col)
                    canvas.drawText(e.label, cell.centerX(), cell.top + 115f * d, menuTileText)
                    postInvalidateOnAnimation()
                    continue
                }
                // Lo que quita algo va aparte, tras una línea.
                if (e.danger && last != null && !last.danger && cell.left > menuRect.left + 20f * d) { fallbackPaint.color = ink(hair); canvas.drawRect(cell.left - 0.4f * d, cell.top + 12f * d, cell.left + 0.4f * d, cell.bottom - 10f * d, fallbackPaint) }
                drawGlyph(canvas, e.icon, cell.centerX(), cell.top + 23f * d, 23f * d, col, a)
                menuTileText.color = ink(col)
                val lt = TextUtils.ellipsize(e.label, menuTileText, cell.width() - 3f * d, TextUtils.TruncateAt.END)
                canvas.drawText(lt, 0, lt.length, cell.centerX(), cell.top + 51f * d, menuTileText)
                continue
            }
            // Una sola línea entre grupos, no una por fila.
            if (last != null && (!last.row || e.danger && !last.danger)) { fallbackPaint.color = ink(hair); canvas.drawRect(menuRect.left + 18f * d, cell.top - (if (!last.row) 3f else 0f) * d, menuRect.right - 18f * d, cell.top + (if (!last.row) -2.2f else 0.8f) * d, fallbackPaint) }
            var tx = menuRect.left + 20f * d
            val chosen = e.icon == G_CHECK
            if (e.icon != 0) { drawGlyph(canvas, e.icon, tx + 10f * d, cell.centerY(), 19f * d, if (chosen) brand else col, a); tx += 34f * d }
            menuText.color = ink(if (chosen) brand else col)
            val lt = TextUtils.ellipsize(e.label, menuText, menuRect.right - 18f * d - tx, TextUtils.TruncateAt.END)
            canvas.drawText(lt, 0, lt.length, tx, cell.centerY() + menuText.textSize * 0.35f, menuText)
        }
        canvas.restore()
    }

    /** Una opción dibujada: la carpeta con sus apps todas iguales, o las grandes con cuatro pequeñas. */
    private fun drawLook(c: Canvas, e: MenuEntry, cell: RectF, pressed: Boolean, ink: (Int, Float) -> Int, soft: Int, fg: Int, brand: Int) {
        val strong = if (e.on) 1f else 0.62f
        fallbackPaint.color = ink(if (dark) 0xFFFFFFFF.toInt() else brand, if (pressed) 0.2f else if (e.on) 0.14f else 0.05f)
        c.drawRoundRect(cell, 18f * d, 18f * d, fallbackPaint)
        if (e.on) {
            glyphPaint.color = ink(brand, 1f); glyphPaint.strokeWidth = 1.6f * d
            val i = 0.8f * d; c.drawRoundRect(cell.left + i, cell.top + i, cell.right - i, cell.bottom - i, 17.2f * d, 17.2f * d, glyphPaint)
        }
        val s = 46f * d; val x = cell.centerX() - s / 2f; val y = cell.top + 9f * d
        fallbackPaint.color = ink(fg, 0.13f * strong); c.drawRoundRect(x, y, x + s, y + s, 11f * d, 11f * d, fallbackPaint)
        fun dot(l: Float, t: Float, q: Float, color: Int) { fallbackPaint.color = ink(color, strong); c.drawRoundRect(l, t, l + q, t + q, q * 0.27f, q * 0.27f, fallbackPaint) }
        val n = if (e.look == LOOK_EVEN) 3 else 2
        val q = (if (n == 3) 9.8f else 16f) * d; val g = (s - n * q) / (n + 1)
        for (k in 0 until n * n) {
            val l = x + g + (k % n) * (q + g); val t = y + g + (k / n) * (q + g)
            if (n == 3 || k < 3) dot(l, t, q, fg)
            else { val m = 7f * d; for (j in 0..3) dot(l + (j % 2) * (q - m), t + (j / 2) * (q - m), m, brand) }
        }
        menuTileText.color = ink(if (e.on) fg else soft, 1f)
        c.drawText(e.label, cell.centerX(), cell.bottom - 10f * d, menuTileText)
    }

    // Cambio de estilo de una carpeta: cada icono va de su sitio de antes al nuevo.
    private var restyled: FolderItem? = null
    private var restyledAt = 0L
    private var restyleT = 1f
    fun restyle(f: FolderItem, nested: Boolean) {
        if (f.nested == nested) return
        f.nested = nested; restyled = f; restyledAt = SystemClock.uptimeMillis(); restyleT = 0f
        sceneRev++; invalidate()
    }
    private fun stepRestyle() {
        if (restyled == null) return
        restyleT = ((SystemClock.uptimeMillis() - restyledAt) / max(dur(280), 1L).toFloat()).coerceIn(0f, 1f)
        if (restyleT >= 1f) { restyled = null; sceneRev++ } else settling = true
    }

    private fun drawGlyph(c: Canvas, id: Int, cx: Float, cy: Float, s: Float, color: Int, alpha: Int) {
        glyphPaint.color = color; glyphPaint.alpha = alpha
        Glyphs.draw(c, id, cx, cy, s, glyphPaint)
    }

    // ---------------- Lector de pantalla ----------------

    private val reader = Reader(this, { if (openFolder != null || menuEntries != null || covered) emptyList() else widgetsHere() }) { spots(it) }
    override fun getAccessibilityNodeProvider(): android.view.accessibility.AccessibilityNodeProvider = reader
    override fun dispatchHoverEvent(e: MotionEvent) = reader.hover(e) || super.dispatchHoverEvent(e)

    private fun widgetsHere(): List<View> {
        val m = model ?: return emptyList(); val out = ArrayList<View>()
        for (i in m.items) if (i is WidgetItem && i.page == currentPage) widgetViews[i.widgetId]?.let { if (it.visibility == VISIBLE) out.add(it) }
        return out
    }

    private fun apps(n: Int) = if (n == 1) L("1 app", "1 app") else L("$n apps", "$n apps")
    private fun notices(n: Int) = if (n <= 0) "" else if (n == 1) L(", 1 aviso", ", 1 notification") else L(", $n avisos", ", $n notifications")

    /** Una app o una carpeta en [r]: hace lo mismo que tocarla o mantenerla pulsada ahí. */
    private fun spot(key: String, text: String, r: RectF, below: Float, open: Boolean, hit: Hit) = Spot(key, text, RectF(r.left - 8f * d, r.top - 6f * d, r.right + 8f * d, r.bottom + below),
        tapLabel = L("Abrir", "Open"), holdLabel = L("Más opciones", "More options"),
        hold = { downX = r.centerX(); downY = r.centerY(); showLongPressMenu(hit); invalidate() }, tap = { act(hit); if (open) invalidate() })

    private fun spots(out: ArrayList<Spot>) {
        val m = model ?: return
        if (width == 0 || covered || isDragging || panelApp != null) return
        computeGeometry()
        val es = menuEntries
        if (es != null) {
            menuTitle?.let { out.add(Spot("menu", it, RectF(menuRect.left, menuRect.top, menuRect.right, menuRect.top + 8f * d + menuTitleH), heading = true)) }
            for (i in es.indices) if (i in menuCells.indices) out.add(Spot("menu$i ${es[i].label}", es[i].label, menuCells[i], selected = es[i].on, tap = { pickMenu(es[i]) }))
            return
        }
        if (resizing != null) {
            out.add(Spot("listo", L("Cambiando el tamaño. Terminar", "Resizing. Finish"), RectF(0f, 0f, width.toFloat(), height.toFloat()), tap = { stopResize() }))
            return
        }
        val below = if (showLabels) 22f * d else 6f * d
        val f = openFolder
        if (f != null) {
            val t = panelLayout(f, RectF())
            out.add(Spot("nombre", f.name, RectF(t.left, t.top - 56f * d, t.right, t.top - 4f * d), tapLabel = L("Cambiar el nombre", "Rename"), heading = true, tap = { host.renameFolder(f) }))
            for (i in f.apps.indices) {
                val r = panelIcon(i, t, RectF()); val a = f.apps[i]
                if (t.contains(r.centerX(), r.centerY())) out.add(spot("dentro ${a.key}", a.label + notices(badgeCount(a)), r, 22f * d, false, HitPanelApp(f, a, r)))
            }
            val plus = panelIcon(f.apps.size, t, RectF())
            if (t.contains(plus.centerX(), plus.centerY())) out.add(Spot("mas", L("Añadir apps a la carpeta", "Add apps to the folder"), RectF(plus.left - 8f * d, plus.top - 6f * d, plus.right + 8f * d, plus.bottom + 22f * d), tap = { host.addToFolder(f) }))
            val n = folderPages(f); val p = shownPage(f)
            if (n > 1) out.add(Spot("hojas", L("Página ${p + 1} de $n de la carpeta", "Folder page ${p + 1} of $n"), RectF(t.left, t.bottom, t.right, t.bottom + 44f * d), tapLabel = L("Página siguiente", "Next page"),
                next = if (p < n - 1) ({ goToFolderPage(p + 1) }) else null, back = if (p > 0) ({ goToFolderPage(p - 1) }) else null, tap = { goToFolderPage((p + 1) % n) }))
            out.add(Spot("cerrar", L("Cerrar la carpeta", "Close folder"), RectF(t.left, dockRect.top, t.right, dockRect.bottom), tap = { closeFolder() }))
            return
        }
        val here = currentPage
        if (here == 0 && showClock && clockRect.width() > 0f) {
            val now = java.util.Date()
            val day = java.text.SimpleDateFormat(android.text.format.DateFormat.getBestDateTimePattern(java.util.Locale.getDefault(), "EEEEdMMMM"), java.util.Locale.getDefault()).format(now)
            val sky = weather?.let { ", ${Weather.degrees(it.tempC)}, ${Weather.describe(it.symbol)}" } ?: ""
            val r = RectF(clockRect)
            out.add(Spot("reloj", android.text.format.DateFormat.getTimeFormat(context).format(now) + ", " + day + sky, r))
        }
        val list = ArrayList<HomeItem>()
        for (i in m.items) if (i.page == here && i !is WidgetItem) list.add(i)
        java.util.Collections.sort(list, java.util.Comparator<HomeItem> { a, b -> if (a.row != b.row) a.row - b.row else a.col - b.col })
        for (it in list) {
            val r = targetRect(it, RectF()); r.offset(-scrollX0, 0f)
            when (it) {
                is AppItem -> out.add(spot("app ${it.app.key}", it.app.label + notices(badgeCount(it.app)), r, below, false, HitItem(it, r)))
                is FolderItem -> {
                    if (it.big) for (k in 0 until it.directApps) {
                        val s = bigSlot(it, r, k, RectF()); val a = it.apps[k]
                        out.add(Spot("en ${it.page}.${it.col}.${it.row} ${a.key}", a.label + notices(badgeCount(a)), RectF(s), L("Abrir", "Open"), L("Más opciones", "More options"),
                            hold = { downX = s.centerX(); downY = s.centerY(); showLongPressMenu(HitBigFolderApp(it, a, s)); invalidate() }, tap = { act(HitBigFolderApp(it, a, s)) }))
                    }
                    val name = it.name.ifEmpty { L("Sin nombre", "Unnamed") }
                    val whole = spot("carpeta ${it.page}.${it.col}.${it.row}", L("Carpeta $name, ", "Folder $name, ") + apps(it.apps.size) + notices(badgeCount(it.apps)), r, if (showFolderLabels) 24f * d else 6f * d, true, HitItem(it, r))
                    out.add(whole)
                }
                is WidgetItem -> Unit
            }
        }
        val n = max(model?.pageCount() ?: 1, 1)
        val y = dockRect.top - 32f * d
        out.add(Spot("paginas", L("Escritorio, página ${here + 1} de $n", "Home screen, page ${here + 1} of $n"), RectF(0f, y, width.toFloat(), dockRect.top - 2f * d),
            tapLabel = if (hasDrawer) L("Abrir el cajón de apps", "Open the app drawer") else L("Página siguiente", "Next page"), holdLabel = L("Menú del escritorio", "Home screen menu"),
            next = if (here < n - 1) ({ goToPage(here + 1) }) else null, back = if (here > 0) ({ goToPage(here - 1) }) else if (hasSide) ({ host.openSide() }) else null,
            hold = { menuHit = HitEmpty; host.longPressEmpty(width / 2f, y); invalidate() }, tap = if (hasDrawer) ({ host.openDrawer() }) else if (n > 1) ({ goToPage((here + 1) % n) }) else null))
        for (i in m.dock.indices) {
            val r = dockIcon(i, max(m.dock.size, 1), RectF()); val a = m.dock[i]
            out.add(spot("dock ${a.key}", a.label + notices(badgeCount(a)), r, 6f * d, false, HitDockApp(a, i, r)))
        }
    }

    /** Con un lector encendido, en cada cuadro: si lo que hay cambió, se le dice. */
    private fun readAgain() {
        val f = openFolder; val es = menuEntries
        val key = "${System.identityHashCode(model)} ${model?.items?.size} $currentPage ${f?.name} ${f?.apps?.size} ${if (f != null) shownPage(f) else 0} ${es?.size} $menuTitle ${resizing != null} $covered"
        reader.sync(key, f != null || es != null) {
            if (covered || resizing != null) null
            else if (es != null) menuTitle ?: L("Menú", "Menu")
            else if (f != null) L("Carpeta ${f.name}", "Folder ${f.name}")
            else L("Página ${currentPage + 1} de ${max(model?.pageCount() ?: 1, 1)}", "Page ${currentPage + 1} of ${max(model?.pageCount() ?: 1, 1)}")
        }
    }

    // ---------------- Hit test ----------------

    private sealed class Hit
    private class HitItem(val item: HomeItem, val rect: RectF) : Hit()
    private class HitBigFolderApp(val folder: FolderItem, val app: AppInfo, val rect: RectF) : Hit()
    private class HitDockApp(val app: AppInfo, val index: Int, val rect: RectF) : Hit()
    private class HitPanelApp(val folder: FolderItem, val app: AppInfo, val rect: RectF) : Hit()
    private class HitPanelAdd(val folder: FolderItem) : Hit()
    private object HitPanel : Hit()
    private object HitEmpty : Hit()

    private fun hitTest(x: Float, y: Float): Hit {
        val m = model ?: return HitEmpty
        val f = openFolder
        if (f != null) {
            val panel = panelLayout(f, RectF())
            if (!panel.contains(x, y)) return HitEmpty
            for (i in f.apps.indices) {
                val r = panelIcon(i, panel, RectF())
                if (!panel.contains(r.centerX(), r.centerY())) continue
                val hit = RectF(r); hit.inset(-10f * d, -10f * d)
                if (hit.contains(x, y)) return HitPanelApp(f, f.apps[i], r)
            }
            val plus = panelIcon(f.apps.size, panel, RectF())
            if (panel.contains(plus.centerX(), plus.centerY())) { plus.inset(-10f * d, -10f * d); if (plus.contains(x, y)) return HitPanelAdd(f) }
            return HitPanel
        }
        if (dockRect.contains(x, y)) {
            val n = max(m.dock.size, 1)
            for (i in m.dock.indices) {
                val r = dockIcon(i, n, RectF())
                val hit = RectF(r); hit.inset(-10f * d, -10f * d)
                if (hit.contains(x, y)) return HitDockApp(m.dock[i], i, r)
            }
            return HitEmpty
        }
        val r = RectF()
        for (it in m.items) {
            targetRect(it, r)
            r.offset(-scrollX0, 0f)
            if (it is WidgetItem) {
                if (r.contains(x, y)) return HitItem(it, RectF(r))
                continue
            }
            if (it is FolderItem && it.big) {
                // El nombre abre la carpeta; sobre el cristal manda la casilla más cercana, sin
                // franjas muertas entre iconos. Con los nombres ocultos, la abre también el borde.
                val named = showFolderLabels
                if (!r.contains(x, y)) {
                    if (named && x >= r.left && x <= r.right && y > r.bottom && y < r.bottom + 30f * d) return HitItem(it, RectF(r))
                    continue
                }
                val rim = RectF(r); if (!named) rim.inset(9f * d, 9f * d)
                if (rim.contains(x, y)) {
                    val slot = RectF(); var best = 0; var bestD = Float.MAX_VALUE
                    // El borde de los tres puntos abre la carpeta.
                    if (!it.cluster && it.apps.size > it.slots && x > bigSlot(it, r, it.slotCols - 1, slot).right) return HitItem(it, RectF(r))
                    for (k in 0 until it.slotCols * it.slotRows) {
                        wholeSlot(it, r, k, slot)
                        val dist = hypot(slot.centerX() - x, slot.centerY() - y)
                        if (dist < bestD) { bestD = dist; best = k }
                    }
                    if (best < it.directApps) return HitBigFolderApp(it, it.apps[best], RectF(bigSlot(it, r, best, slot)))
                }
                return HitItem(it, RectF(r))
            }
            val hit = RectF(r); hit.inset(-cellW * 0.12f, -cellH * 0.12f)
            if (hit.contains(x, y)) return HitItem(it, RectF(r))
        }
        return HitEmpty
    }

    // ---------------- Toque ----------------

    /**
     * Al soltar no queda nada del gesto, llegara por donde llegara el aviso. Sobre un widget, con el
     * menú ya abierto, soltar no pasaba por ningún sitio: el gesto seguía abierto y cada toque
     * siguiente terminaba en otro menú.
     */
    override fun dispatchTouchEvent(e: MotionEvent): Boolean {
        if (e.actionMasked == MotionEvent.ACTION_DOWN) pinching = false
        if (pinching) { handlePinch(e); return true }
        if (e.actionMasked == MotionEvent.ACTION_POINTER_DOWN && e.pointerCount == 2 && canPinch()) {
            // Lo que empezó el primer dedo se anula: ni toque, ni página, ni cajón.
            val c = MotionEvent.obtain(e); c.action = MotionEvent.ACTION_CANCEL
            dispatchTouchEvent(c); c.recycle()
            pinching = true; pinchFrom = spread(e); pinchBack.cancel()
            return true
        }
        val handled = super.dispatchTouchEvent(e)
        if (e.actionMasked == MotionEvent.ACTION_UP || e.actionMasked == MotionEvent.ACTION_CANCEL) {
            removeCallbacks(longPress)
            longFired = false; longHit = null; menuGesture = false; widgetTouch = false; menuTouch = false
            if (touching) { touching = false; invalidate() }
        }
        return handled
    }

    private fun handleDown(e: MotionEvent) {
        if (isDragging) cancelDrag() // un toque nuevo: lo que quedara a medio arrastrar vuelve a su sitio
        touching = true
        downX = e.x; downY = e.y; downAt = e.eventTime
        dragH = false; dragSide = false; dragV = false; moved = false; longFired = false; longHit = null; menuGesture = false
        dragFolderH = false
        val folderScrollAnim0 = folderScrollAnim.isRunning
        folderScrollAnim.cancel()
        openFolder?.let { f -> folderPageAtDown = (folderScroll / max(panelLayout(f, RectF()).width(), 1f)).roundToInt() }
        caught = scrollAnim.isRunning && abs(scrollX0 - scrollAnim.target) > slop ||
            folderScrollAnim0 && abs(folderScroll - folderScrollAnim.target) > slop
        scrollAnim.cancel()
        pageAtDown = currentPage
        scrollAtDown = scrollX0; folderScrollAtDown = folderScroll
        velocity?.recycle()
        velocity = VelocityTracker.obtain().also { v -> v.addMovement(e) }
        armLongPress(holdMs)
        pressHit = if (openFolder == null && menuEntries == null) hitTest(e.x, e.y) else null
        invalidate()
    }

    /**
     * Los widgets reciben sus toques (botones, listas). Les quitamos el gesto cuando es
     * una pulsación larga (mover/menú) o un deslizamiento horizontal (cambiar de página).
     */
    override fun onInterceptTouchEvent(e: MotionEvent): Boolean {
        if (resizing != null || isDragging || menuEntries != null) return true
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                lastInteraction = SystemClock.elapsedRealtime()
                touchX = e.x; touchY = e.y
                stackTouch = false
                if (openFolder != null || widgetAt(e.x, e.y) == null) { widgetTouch = false; return true }
                stackTouch = widgetAt(e.x, e.y)?.stack?.isNotEmpty() == true
                widgetTouch = true
                tapId = widgetAt(e.x, e.y)?.let { frontOf(it) } ?: -1; tapAt = 0L
                handleDown(e)
                return false
            }
            MotionEvent.ACTION_MOVE -> {
                if (!widgetTouch) return false
                touchX = e.x; touchY = e.y
                lastInteraction = SystemClock.elapsedRealtime()
                velocity?.addMovement(e)
                if (longFired) return true
                val dx = e.x - downX; val dy = e.y - downY
                if (liveTakes()) {
                    // Está jugando con lo de dentro del widget: ni página, ni pila, ni menú.
                    if (!moved && (abs(dx) > slop * 0.6f || abs(dy) > slop * 0.6f)) { moved = true; removeCallbacks(longPress) }
                    return false
                }
                if (!moved && abs(dy) > slop && abs(dy) > abs(dx) && listTakes(if (dy < 0f) 1 else -1)) {
                    // Su lista aún tiene recorrido hacia ahí: el gesto es suyo, también en una pila.
                    moved = true; removeCallbacks(longPress); return false
                }
                if (!moved && (abs(dx) > slop || abs(dy) > slop) && e.eventTime - downAt >= LIFT_MS) {
                    // Ya lo tenía agarrado: se arrastra, como tras la pulsación larga.
                    removeCallbacks(longPress)
                    longFired = true; menuGesture = true; longHit = hitTest(downX, downY); pressHit = null
                    return true
                }
                if (!moved && abs(dx) > slop && abs(dx) > abs(dy)) {
                    moved = true; dragH = true; anchorDrag(dx, dy); removeCallbacks(longPress); return true
                }
                val sw = widgetAt(downX, downY)
                // Un widget dibujado reducido nota el movimiento antes que nosotros: sin esto, a veces se lo quedaba su lista.
                val early = slop * 0.9f * ((sw?.let { widgetViews[it.widgetId] } as? SafeWidgetView)?.contentScale ?: 1f)
                if (!moved && sw != null && sw.stack.isNotEmpty() && abs(dy) > early && abs(dy) > abs(dx) && !listTakes(if (dy < 0f) 1 else -1)) {
                    moved = true; removeCallbacks(longPress); grabStack(sw, e); return true
                }
                if (!moved && abs(dy) > slop) {
                    removeCallbacks(longPress)
                    // Deslizar sobre un widget suelto es del escritorio, como sobre un icono. Si se le dejaba, al levantar el dedo aún dentro lo
                    // tomaba por un toque y abría su app. Lo que cae sobre una lista con recorrido sigue siendo suyo.
                    if (!listTakes(1) && !listTakes(-1)) return true
                    moved = true
                }
                return false
            }
            MotionEvent.ACTION_UP -> {
                if (!widgetTouch) return false
                widgetTouch = false
                touching = false
                removeCallbacks(longPress)
                if (longFired) { longHit = null; menuGesture = false; return true }
                if (!moved) tapAt = SystemClock.uptimeMillis()
                return false
            }
            MotionEvent.ACTION_CANCEL -> {
                if (widgetTouch) { touching = false; removeCallbacks(longPress); widgetTouch = false }
            }
        }
        return false
    }

    /**
     * El arrastre empieza donde el dedo superó el umbral, no donde está ahora: así no hay salto
     * y, si un tirón junta todo el gesto en un solo evento, el recorrido no se pierde.
     */
    private fun anchorDrag(dx: Float, dy: Float) {
        dragFromX = downX + dx.coerceIn(-slop, slop)
        dragFromY = downY + dy.coerceIn(-slop, slop)
    }

    /** Mueve páginas, carpeta o cajón con el dedo. */
    private fun trackMove(e: MotionEvent) {
        val dx = e.x - downX; val dy = e.y - downY
        if (!moved && (abs(dx) > slop || abs(dy) > slop)) {
            moved = true
            anchorDrag(dx, dy)
            val lifted = touching && e.eventTime - downAt >= LIFT_MS
            val held = if (lifted) hitTest(downX, downY) else pressHit
            pressHit = null
            removeCallbacks(longPress)
            // Dedo parado sobre un icono y luego hacia arriba: lo está levantando, aunque aún
            // faltara un poco para la pulsación larga. Abrir el cajón ahí era un accidente.
            // Lo mismo por la esquina: ya la tenía agarrada, así que se estira en vez de moverse.
            if (lifted && held != null && cornerResize(held, menu = false)) { invalidate(); return }
            if (lifted && held != null && startDrag(held)) {
                longFired = true
                performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                dragX = e.x; dragY = e.y
                if (isDragging) updateHover() else updatePanelHover()
                invalidate()
                return
            }
            if (touching && held != null && (held as? HitItem)?.item !is WidgetItem && openFolder == null && dy < 0f && abs(dy) > abs(dx) && e.eventTime - downAt >= HELD_MS && startDrag(held)) {
                longFired = true
                dragX = e.x; dragY = e.y
                updateHover(); invalidate()
                return
            }
            val of = openFolder
            if (of == null) {
                // Sobre una parte del widget que no se puede pulsar, el gesto llega por aquí.
                val sw = if (touching && abs(dy) >= abs(dx)) widgetAt(downX, downY) else null
                if (sw != null && sw.stack.isNotEmpty()) { grabStack(sw, e); return }
                // Vertical solo si va claramente hacia arriba o abajo: un pase de página algo torcido abría el cajón.
                if (abs(dy) > abs(dx) * 1.25f) { dragV = true; dragDown = dy > 0f } else dragH = true
            } else if (abs(dx) > abs(dy) && folderPages(of) > 1) {
                dragFolderH = true
            }
        }
        if (dragFolderH) {
            val of = openFolder
            if (of != null) {
                val pw = panelLayout(of, RectF()).width()
                folderScroll = Motion.rubber(folderScrollAtDown - (e.x - dragFromX), 0f, (folderPages(of) - 1) * pw, pw)
                invalidate()
            }
        }
        if (dragV && openFolder == null) {
            if (dragDown) { if (drawerDown) host.drawerDrag(max(0f, e.y - dragFromY), true) }
            else if (drawerUp && (dy < 0f || drawerAmt > 0f)) host.drawerDrag(max(0f, dragFromY - e.y))
        }
        if (dragH) {
            val past = e.x - dragFromX - scrollAtDown
            if (hasSide && openFolder == null && pageAtDown == 0 && past > 0f && !isDragging) dragSide = true
            if (dragSide) host.sideDrag(max(past, 0f))
            scrollX0 = if (dragSide && past > 0f) 0f else Motion.rubber(scrollAtDown - (e.x - dragFromX), 0f, (pageCount - 1) * width.toFloat(), width.toFloat())
            invalidate()
        }
    }

    /** El resto de este toque no hace nada: ya cumplió al bajar el dedo (terminó de cambiar un tamaño). */
    private var spent = false

    override fun onTouchEvent(e: MotionEvent): Boolean {
        lastInteraction = SystemClock.elapsedRealtime()
        touchX = e.x; touchY = e.y
        if (e.actionMasked == MotionEvent.ACTION_DOWN) spent = false
        if (spent) {
            // Sin esto se medía desde el toque anterior y parecía un deslizamiento: abría las notificaciones.
            if (e.actionMasked == MotionEvent.ACTION_UP || e.actionMasked == MotionEvent.ACTION_CANCEL) { spent = false; touching = false; invalidate() }
            return true
        }
        if (resizing !is AppItem && (menuTouch || menuEntries != null && !menuGesture)) { handleMenuTouch(e); return true }
        if (resizing != null) { handleResizeTouch(e); return true }
        val ss = stackSwipe
        if (ss != null && !stackSpring.isRunning) { handleStackSwipe(e, ss); return true }
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> handleDown(e)
            MotionEvent.ACTION_MOVE -> {
                velocity?.addMovement(e)
                val dx = e.x - downX; val dy = e.y - downY
                if (isDragging || panelApp != null) {
                    dragX = e.x; dragY = e.y
                    if (isDragging) updateHover() else updatePanelHover()
                    invalidate()
                    return true
                }
                if (longFired) {
                    // Tras la pulsación larga, mover = empezar a arrastrar.
                    if (abs(dx) > slop * 1.5f || abs(dy) > slop * 1.5f) {
                        val h = longHit
                        if (h != null && startDrag(h)) {
                            longHit = null
                            host.dismissMenus()
                            dragX = e.x; dragY = e.y
                            if (isDragging) updateHover() else updatePanelHover()
                            invalidate()
                        }
                    }
                    return true
                }
                trackMove(e)
            }
            MotionEvent.ACTION_UP -> {
                touching = false
                widgetTouch = false
                removeCallbacks(longPress)
                velocity?.addMovement(e)
                // El último tramo cuenta: con un tirón puede llegar aquí casi todo el gesto.
                if (!isDragging && !longFired) trackMove(e)
                when {
                    isDragging -> drop()
                    panelApp != null -> dropInPanel()
                    dragFolderH -> {
                        val of = openFolder
                        if (of != null) {
                            val pw = max(panelLayout(of, RectF()).width(), 1f)
                            val v = velocity
                            v?.computeCurrentVelocity(1000)
                            val vx = v?.xVelocity ?: 0f
                            var target = (folderScroll / pw).roundToInt()
                            if (abs(vx) > 400 * d) target = if (vx < 0) folderPageAtDown + 1 else folderPageAtDown - 1
                            goToFolderPage(target, -vx)
                        }
                    }
                    longFired -> { longHit = null; menuGesture = false }
                    dragH -> {
                        val v = velocity
                        v?.computeCurrentVelocity(1000)
                        val vx = v?.xVelocity ?: 0f
                        if (dragSide) {
                            dragSide = false
                            val past = e.x - dragFromX - scrollAtDown
                            if (past > 0f) { host.sideRelease(if (abs(vx) > 400 * d) vx > 0f else past > width * 0.35f, vx); goToPage(0); velocity?.recycle(); velocity = null; return true }
                            host.sideRelease(false, 0f)
                        }
                        var target = (scrollX0 / width).roundToInt()
                        if (abs(vx) > 400 * d) target = if (vx < 0) pageAtDown + 1 else pageAtDown - 1
                        goToPage(target, velocity = -vx)
                    }
                    dragV -> {
                        val v = velocity
                        v?.computeCurrentVelocity(1000)
                        val vy = v?.yVelocity ?: 0f
                        val dy = e.y - downY
                        if (dragDown && drawerDown) { if (openFolder == null) host.drawerRelease(vy > 500 * d && dy > 40 * d || dy > height * 0.12f && vy > -300 * d, vy) }
                        else if (dy > 70 * d && drawerAmt == 0f) host.expandNotifications()
                        // También si el dedo volvió atrás: si no, el cajón se quedaba a medio abrir.
                        // Para abrirlo hace falta intención: o un gesto rápido con algo de recorrido, o subirlo una buena parte.
                        // Antes bastaba un toque que se escapara un poco hacia arriba.
                        else if (drawerUp && openFolder == null && (dy < 0f || drawerAmt > 0f)) host.drawerRelease(vy < -900 * d && dy < -56 * d || dy < -height * 0.2f && vy < 400 * d, -vy)
                    }
                    caught && !moved -> { goToPage(currentPage); if (openFolder != null) goToFolderPage(folderPageAtDown) }
                    !moved && !longFired -> onTap(e.x, e.y)
                }
                velocity?.recycle(); velocity = null
                invalidate()
            }
            MotionEvent.ACTION_CANCEL -> {
                touching = false
                widgetTouch = false
                removeCallbacks(longPress)
                if (isDragging) cancelDrag()
                if (panelApp != null) { endPanelDrag(); invalidate() }
                if (dragFolderH) goToFolderPage(folderPageAtDown)
                if (dragH || caught) goToPage((scrollX0 / width).roundToInt())
                // El sistema se quedó el gesto: sin esto el cajón se quedaba a medio abrir.
                if (dragV && drawerAmt > 0f) host.drawerRelease(false, 0f)
                if (dragSide) { dragSide = false; host.sideRelease(false, 0f) }
                velocity?.recycle(); velocity = null
            }
        }
        return true
    }

    // ---------------- Estirar un icono hasta su widget ----------------

    /** El icono que se puede estirar (el del menú abierto o el que se está estirando) y a qué tamaños. */
    private var budItem: AppItem? = null
    private var budSizes: List<Sprout> = emptyList()
    private var budCol = 0
    private var budRow = 0
    /** Por dónde va la esquina agarrada, en coordenadas de contenido, y de dónde salió. */
    private var budX = 0f
    private var budY = 0f
    private val budFrom = RectF()
    private var budTo: Sprout? = null
    private var budFull = false
    private fun budding(it: HomeItem) = it is AppItem && (it === pulled || it.stretched)

    /** Prepara [it] si tiene widgets; el lado del que se tira es aquel donde hay sitio. */
    private fun readyBud(it: AppItem): Boolean {
        budItem = null
        budSizes = host.widgetSizes(it.app).filter { s -> s.sx <= cols && s.sy <= rows - firstRow(it.page) }
        if (budSizes.isEmpty()) return false
        budItem = it; budCol = it.col; budRow = it.row; budTo = null; budFull = false
        quickRight = it.col < cols - it.col - 1 || it.col == 0; quickBottom = it.row < rows - 1
        return true
    }

    /** El dedo cae en el arco de la esquina, con el menú abierto. */
    private fun grabGrip(e: MotionEvent): Boolean {
        val it = budItem ?: return false
        if (menuEntries == null || menuRect.contains(e.x, e.y)) return false
        val r = targetRect(it, RectF()); r.offset(-scrollX0, 0f)
        if (hypot(e.x - (if (quickRight) r.right else r.left), e.y - (if (quickBottom) r.bottom else r.top)) > 38f * d) return false
        downX = e.x; downY = e.y
        dismissMenu(); startBud(it)
        return true
    }

    private fun startBud(it: AppItem) {
        targetRect(it, budFrom)
        touching = true; longHit = null; pressHit = null
        resizeBase = model?.places()
        startResize(it); quickResize = true
    }

    private fun handleBud(e: MotionEvent, w: AppItem) {
        val m = model ?: return
        when (e.actionMasked) {
            MotionEvent.ACTION_MOVE -> {
                val dx = e.x - downX; val dy = e.y - downY
                budX = (if (quickRight) budFrom.right else budFrom.left) + dx; budY = (if (quickBottom) budFrom.bottom else budFrom.top) + dy
                if (resizeEdge < 0) {
                    // Con el menú abierto, un temblor del dedo no lo cierra.
                    val need = if (menuEntries != null) slop * 1.5f else slop
                    if (abs(dx) < need && abs(dy) < need) return
                    dismissMenu()
                    resizeEdge = if (quickRight) 2 else 0
                    startPull(w, e.x, e.y); sceneRev++
                }
                movePull(e.x, e.y)
                // El tamaño más parecido a lo estirado; el propio icono cuenta como uno más.
                val fx = 1f + max(if (quickRight) dx else -dx, 0f) * 1.15f / cellW; val fy = 1f + max(if (quickBottom) dy else -dy, 0f) * 1.15f / cellH
                var to: Sprout? = null; var best = hypot(fx - 1f, fy - 1f)
                for (s in budSizes) { val far = hypot(fx - s.sx.toFloat(), fy - s.sy.toFloat()); if (far < best) { best = far; to = s } }
                if (to !== budTo) {
                    val sx = to?.sx ?: 1; val sy = to?.sy ?: 1
                    val c0 = if (quickRight) min(budCol, cols - sx) else max(0, budCol + 1 - sx)
                    val r0 = if (quickBottom) min(budRow, rows - sy) else max(firstRow(w.page), budRow + 1 - sy)
                    budFull = !m.reshape(w, c0, r0, sx, sy, resizeBase ?: return)
                    if (!budFull) { budTo = to; performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK); pulse(0.6f) }
                }
                invalidate()
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                touching = false
                val still = resizeEdge < 0; val to = budTo; val full = budFull && to == null
                resizeEdge = -1; quickResize = false; resizing = null
                if (e.actionMasked == MotionEvent.ACTION_UP && to != null) host.sprout(w, to)
                // Sin widget (no cupo, o el sistema aún tiene que preguntar): vuelve a ser un icono, con su rebote.
                foldSprout(w)
                if (still && e.actionMasked == MotionEvent.ACTION_UP) { readyBud(w); if (menuEntries == null) showLongPressMenu(HitItem(w, onScreen(w))) }
                else if (full && e.actionMasked == MotionEvent.ACTION_UP) host.noRoom()
                invalidate()
            }
        }
    }

    private fun foldSprout(w: AppItem) {
        val base = resizeBase; resizeBase = null; budItem = null; budTo = null; budFull = false
        val m = model ?: return
        if (w.stretched && m.items.contains(w) && base != null) m.reshape(w, budCol, budRow, 1, 1, base)
        w.setSpan(1, 1)
        sceneRev++; invalidate()
    }

    /** El widget [id] ocupa el hueco del icono estirado: el mismo cristal sigue como tarjeta y el icono sale de él hacia su sitio nuevo. */
    fun sprouted(key: String, col: Int, row: Int, sx: Int, sy: Int, id: Int, provider: android.content.ComponentName): WidgetItem? {
        val m = model ?: return null
        val app = m.items.firstOrNull { it is AppItem && it.app.key == key } as? AppItem ?: return null
        val from = RectF(anim[app] ?: targetRect(app, RectF()))
        val w = m.sprout(app, id, provider, col, row, sx, sy) ?: return null
        anim[w] = from
        val half = iconPx / 2f
        if (app.page == w.page) anim[app] = RectF(from.centerX() - half, from.centerY() - half, from.centerX() + half, from.centerY() + half) else {
            anim.remove(app)
            // Se va a otra página: aquí se desvanece mientras aparece el widget.
            ghost = app.app.icon; ghostBox.set(budBox)
        }
        bornId = id; bornAt = SystemClock.uptimeMillis()
        landPull(w); pulse(0.7f)
        performHapticFeedback(HapticFeedbackConstants.CONFIRM)
        sceneRev++; invalidate()
        return w
    }

    /** Mientras se estira: el icono en medio del cristal y, en cuanto hay tamaño, el nombre del widget que saldrá. */
    private fun drawBud(c: Canvas, item: AppItem, r: RectF) {
        val to = if (item.stretched) budTo else null
        val s = min(iconPx.toFloat(), min(r.width(), r.height())) / 2f
        val room = to != null && r.height() > iconPx * 1.7f
        val y = r.centerY() - if (room) 10f * d else 0f
        budBox.set(r.centerX() - s, y - s, r.centerX() + s, y + s)
        c.drawBitmap(item.app.icon, null, budBox, bmpPaint)
        if (!room || to == null) return
        val text = shortLabel(to.name, r.width() - 24f * d)
        c.drawText(text, 0, text.length, r.centerX(), budBox.bottom + 18f * d, labelPaint)
    }
    private val budBox = RectF()

    /** El widget recién salido entra fundiéndose, y el icono que se fue a otra página se desvanece donde estaba. */
    private var bornId = -1
    private var bornAt = 0L
    private var ghost: android.graphics.Bitmap? = null
    private val ghostBox = RectF()
    private fun bornAlpha(): Float {
        val a = ((SystemClock.uptimeMillis() - bornAt) / 240f).coerceIn(0f, 1f)
        if (a >= 1f) { bornId = -1; ghost = null } else { settling = true; invalidate() }
        return a
    }

    private fun handleResizeTouch(e: MotionEvent) {
        val w = resizing ?: return
        if (w is AppItem) { handleBud(e, w); return }
        val m = model ?: return
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                touching = true
                resizeHandles(w, handles)
                resizeEdge = -1
                var best = Float.MAX_VALUE
                for (i in 0 until 4) {
                    val dist = abs(handles[i].centerX() - e.x) + abs(handles[i].centerY() - e.y)
                    if (dist < 44f * d && dist < best) { best = dist; resizeEdge = i }
                }
                resizeBase = if (resizeEdge >= 0) m.places() else null
                if (resizeEdge >= 0) startPull(w, e.x, e.y)
                if (resizeEdge < 0) {
                    // Tocar fuera termina; dentro no hace nada.
                    val r = targetRect(w, RectF()); r.offset(-scrollX0, 0f)
                    if (!r.contains(e.x, e.y)) { stopResize(); spent = true }
                }
                invalidate()
            }
            MotionEvent.ACTION_MOVE -> {
                if (quickResize && resizeEdge < 0) {
                    // Por la esquina: el lado que se agarra es hacia donde va primero el dedo; el otro también le sigue.
                    val dx = e.x - downX; val dy = e.y - downY
                    val need = if (menuEntries != null) slop * 1.5f else slop
                    if (abs(dx) < need && abs(dy) < need) return
                    dismissMenu()
                    resizeEdge = if (abs(dx) > abs(dy)) (if (quickRight) 2 else 0) else (if (quickBottom) 3 else 1)
                    resizeBase = m.places(); startPull(w, e.x, e.y)
                }
                if (resizeEdge < 0) return
                val baseX = w.page * width - scrollX0 + marginX
                if (pulled !== w) return
                movePull(e.x, e.y)
                val gx = ((pullFinger - scrollX0 - baseX) / cellW).roundToInt()
                val gy = ((pullFinger - gridTop) / cellH).roundToInt()
                var c0 = w.col; var r0 = w.row; var c1 = w.col + w.spanX; var r1 = w.row + w.spanY
                when (resizeEdge) {
                    0 -> c0 = gx.coerceIn(if (w.maxX < c1) c1 - w.maxX else 0, c1 - 1)
                    1 -> r0 = gy.coerceIn(max(firstRow(w.page), if (w.maxY < r1) r1 - w.maxY else 0), r1 - 1)
                    2 -> c1 = gx.coerceIn(c0 + 1, if (w.maxX < cols - c0) c0 + w.maxX else cols)
                    3 -> r1 = gy.coerceIn(r0 + 1, if (w.maxY < rows - r0) r0 + w.maxY else rows)
                }
                if (quickResize) {
                    val ex = (if (quickRight) quickFrom.right else quickFrom.left) + e.x - downX
                    val ey = (if (quickBottom) quickFrom.bottom else quickFrom.top) + e.y - downY
                    val qx = ((ex - baseX) / cellW).roundToInt(); val qy = ((ey - gridTop) / cellH).roundToInt()
                    if (resizeEdge == 1 || resizeEdge == 3) {
                        if (quickRight) c1 = qx.coerceIn(c0 + 1, if (w.maxX < cols - c0) c0 + w.maxX else cols)
                        else c0 = qx.coerceIn(if (w.maxX < c1) c1 - w.maxX else 0, c1 - 1)
                    } else {
                        if (quickBottom) r1 = qy.coerceIn(r0 + 1, if (w.maxY < rows - r0) r0 + w.maxY else rows)
                        else r0 = qy.coerceIn(max(firstRow(w.page), if (w.maxY < r1) r1 - w.maxY else 0), r1 - 1)
                    }
                }
                val other = c0 != w.col || r0 != w.row || c1 - c0 != w.spanX || r1 - r0 != w.spanY
                val fits = other && m.reshape(w, c0, r0, c1 - c0, r1 - r0, resizeBase ?: return)
                pullBlocked = other && !fits
                if (fits) {
                    performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                    pulse(0.75f)
                }
                invalidate()
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                touching = false
                if (resizeEdge >= 0) {
                    m.save()
                    if (pullHeld && pullTense > 0.15f) pulse(0.35f + 0.5f * pullTense)
                }
                val still = resizeEdge < 0
                resizeEdge = -1
                if (quickResize) {
                    // Al soltar termina; si no se llegó a arrastrar, era una pulsación larga normal: su menú.
                    quickResize = false
                    val f = w as? FolderItem
                    stopResize()
                    // Terminar guarda el orden, pero nada se ha movido: lo elegido sigue encendido.
                    if (still && menuEntries != null) menuRev = HomeModel.revision
                    else if (still && e.actionMasked == MotionEvent.ACTION_UP && f != null) showLongPressMenu(HitItem(f, onScreen(f)))
                }
                invalidate()
            }
        }
    }

    /** Cuándo y dónde terminó el último toque en un hueco vacío; 0 si lo último fue otra cosa. */
    private var emptyTapAt = 0L
    private var emptyTapX = 0f
    private var emptyTapY = 0f

    /** Dos toques cortos, seguidos y en el mismo sitio. El hueco entre iconos del dock no cuenta: ahí es fácil errar un icono. */
    private fun emptyTap(x: Float, y: Float) {
        val now = SystemClock.uptimeMillis()
        val short = now - downAt <= TAP_MS && !dockRect.contains(x, y)
        val second = emptyTapAt != 0L && downAt - emptyTapAt <= ViewConfiguration.getDoubleTapTimeout() &&
            abs(x - emptyTapX) < 40f * d && abs(y - emptyTapY) < 40f * d
        if (short && second) { emptyTapAt = 0L; host.doubleTapEmpty(); return }
        emptyTapAt = if (short) now else 0L
        emptyTapX = x; emptyTapY = y
    }

    private fun onTap(x: Float, y: Float) {
        val of = openFolder
        if (of == null && hitTest(x, y) === HitEmpty) { emptyTap(x, y); return }
        emptyTapAt = 0L
        if (of != null) {
            val t = panelLayout(of, RectF())
            if (y > t.top - 56f * d && y < t.top - 4f * d && x > t.left && x < t.right) { host.renameFolder(of); return }
        }
        act(hitTest(x, y))
    }

    private fun act(hit: Hit) {
        when (hit) {
            is HitItem -> when (val it = hit.item) {
                is AppItem -> { tappedIn = IN_PAGE; host.launch(it.app, hit.rect) }
                is FolderItem -> openFolder(it, hit.rect)
                is WidgetItem -> Unit
            }
            is HitBigFolderApp -> { tappedIn = IN_PAGE; host.launch(hit.app, hit.rect) }
            is HitDockApp -> { tappedIn = IN_PLACE; host.launch(hit.app, hit.rect) }
            is HitPanelApp -> { tappedIn = IN_FOLDER; host.launch(hit.app, hit.rect) }
            is HitPanelAdd -> host.addToFolder(hit.folder)
            HitPanel -> Unit
            HitEmpty -> if (openFolder != null) closeFolder()
        }
    }

    /** El menú sale en cuanto se cumple la pulsación larga; si luego mueves el dedo, se cierra y arrastras. */
    private fun onLongPress() {
        if (moved) return
        longFired = true
        performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        val h = hitTest(downX, downY)
        if (cornerResize(h)) return
        if ((h as? HitItem)?.item !is AppItem) budItem = null
        longHit = h
        pressHit = null
        menuGesture = true
        showLongPressMenu(h)
        invalidate()
    }

    /** Carpeta agarrada por una esquina: cambia de tamaño al arrastrar, sin tiradores. Su menú sale igual que en el centro, y se va si se tira. */
    private var quickResize = false
    private var quickRight = true
    private var quickBottom = true
    private val quickFrom = RectF()
    private fun cornerResize(h: Hit, menu: Boolean = true): Boolean {
        val own = (h as? HitItem)?.item
        if (openFolder != null || isDragging || resizing != null) return false
        if (own is AppItem) {
            // Solo la esquina de fuera: el resto del icono sigue sirviendo para moverlo.
            if (!readyBud(own)) return false
            val r = targetRect(own, RectF()); r.offset(-scrollX0, 0f)
            val inX = if (quickRight) downX - r.right else r.left - downX; val inY = if (quickBottom) downY - r.bottom else r.top - downY
            if (inX < -12f * d || inY < -12f * d) return false
            longFired = false; startBud(own)
            if (menu) { menuGesture = true; showLongPressMenu(h) }
            return true
        }
        val f = own as? FolderItem ?: return false
        val r = targetRect(f, RectF()); r.offset(-scrollX0, 0f)
        val zone = (min(r.width(), r.height()) * 0.28f).coerceIn(17f * d, 44f * d)
        val dl = abs(downX - r.left); val dr = abs(downX - r.right); val dt = abs(downY - r.top); val db = abs(downY - r.bottom)
        if (min(dl, dr) > zone || min(dt, db) > zone) return false
        quickRight = dr <= dl; quickBottom = db <= dt; quickFrom.set(r)
        longFired = false; pressHit = null
        startResize(f); quickResize = true
        if (menu) { menuGesture = true; showLongPressMenu(h) }
        return true
    }

    private var menuGesture = false
    private var pressHit: Hit? = null
    private var pressAmt = 0f

    /** Escala de "presionado" para un elemento (respuesta inmediata al tocar). */
    private fun pressScale(item: Any): Float {
        val h = pressHit ?: return 1f
        val hit = (h is HitItem && h.item === item) || (h is HitDockApp && h.app === item) || (h is HitBigFolderApp && h.app === item)
        return if (hit) 1f - 0.07f * pressAmt else 1f
    }

    /** El menú sale al levantar el dedo si no se arrastró (así el arrastre nunca compite con el menú). */
    private fun onScreen(i: HomeItem) = targetRect(i, RectF()).apply { offset(-scrollX0, 0f) }
    private fun showLongPressMenu(hit: Hit) {
        menuHit = hit
        when (hit) {
            is HitItem -> when (val it = hit.item) {
                is AppItem -> host.longPressApp(it.app, downX, downY)
                is FolderItem -> host.longPressFolder(it, downX, downY)
                is WidgetItem -> host.longPressWidget(it, downX, downY)
            }
            is HitBigFolderApp -> host.longPressApp(hit.app, downX, downY)
            is HitDockApp -> host.longPressApp(hit.app, downX, downY)
            is HitPanelApp -> host.longPressApp(hit.app, downX, downY)
            is HitPanelAdd, HitPanel -> Unit
            HitEmpty -> if (openFolder == null) host.longPressEmpty(downX, downY)
        }
    }

    // ---------------- Arrastre ----------------

    private fun startDrag(hit: Hit): Boolean {
        val m = model ?: return false
        finishReturn()
        val iconRect: RectF
        when (hit) {
            is HitItem -> {
                val it = hit.item
                if (!m.items.remove(it)) return false
                drag = it; dragSource = FromGrid(it.page, it.col, it.row); iconRect = hit.rect
            }
            is HitBigFolderApp -> {
                val index = hit.folder.apps.indexOf(hit.app)
                if (!hit.folder.apps.remove(hit.app)) return false
                m.collapseFolder(hit.folder)
                drag = AppItem(hit.app); dragSource = FromFolder(hit.folder, index); iconRect = hit.rect
                // La app sale de la carpeta con el tamaño normal de icono.
                iconRect.set(hit.rect.centerX() - iconPx / 2f, hit.rect.centerY() - iconPx / 2f, hit.rect.centerX() + iconPx / 2f, hit.rect.centerY() + iconPx / 2f)
            }
            is HitDockApp -> {
                if (m.dock.getOrNull(hit.index) !== hit.app) return false
                m.dock.removeAt(hit.index); drag = AppItem(hit.app); dragSource = FromDock(hit.index); iconRect = hit.rect
            }
            is HitPanelApp -> {
                if (openFolder !== hit.folder || !hit.folder.apps.contains(hit.app)) return false
                // Se queda en la carpeta para ordenarla; al llevarla fuera pasa al escritorio.
                startPanelDrag(hit.folder, hit.app)
                iconRect = hit.rect
            }
            else -> return false
        }
        dragOffX = (downX - iconRect.left).coerceIn(0f, iconRect.width())
        dragOffY = (downY - iconRect.top).coerceIn(0f, iconRect.height())
        dragW = iconRect.width(); dragHt = iconRect.height()
        edgeSince = 0L
        hoverPage = -1
        performHapticFeedback(HapticFeedbackConstants.DRAG_START)
        return true
    }

    private fun updateHover() {
        val m = model ?: return
        val dg = drag ?: return
        // Centro del elemento arrastrado.
        val cx = dragX - dragOffX + dragW / 2f
        val cy = dragY - dragOffY + dragHt / 2f
        val lastMerge = hoverMerge
        hoverMerge = null

        val dockZone = RectF(dockRect); dockZone.inset(0f, -12f * d)
        if (dockZone.contains(cx, cy)) {
            if (dg is AppItem && m.dock.size < HomeModel.MAX_DOCK) {
                val n = m.dock.size + 1
                var best = 0; var bestD = Float.MAX_VALUE
                val r = RectF()
                for (i in 0 until n) {
                    val dist = abs(dockIcon(i, n, r).centerX() - cx)
                    if (dist < bestD) { bestD = dist; best = i }
                }
                hoverDock = best
            } else hoverDock = -1
            hoverPage = -1
            return
        }
        hoverDock = -1
        if (cy < gridTop - cellH * 0.3f || cy > gridBottom) { hoverPage = -1; return }

        // ¿Encima de otra app o carpeta? → carpeta. Tiene prioridad sobre mover.
        if (dg is AppItem) {
            val r = RectF()
            for (it in m.items) {
                if (it is WidgetItem) continue
                val shown = anim[it]
                if (shown != null) r.set(shown) else targetRect(it, r)
                r.offset(-scrollX0, 0f)
                // Solo el centro hace carpeta; los bordes apartan. Una vez dentro, cuesta más salir.
                if (!(it is FolderItem && it.big)) {
                    val k = iconPx * (if (it === lastMerge) 0.04f else if (it is FolderItem) 0.12f else 0.2f)
                    r.inset(k, k)
                }
                if (r.contains(cx, cy)) {
                    hoverMerge = it
                    hoverPage = -1
                    return
                }
            }
        }

        // Celda bajo el elemento en la página visible.
        val page = currentPage
        val sx = dg.spanX; val sy = dg.spanY
        val baseX = page * width - scrollX0 + marginX
        val first = firstRow(page)
        if (first + sy > rows || sx > cols) { hoverPage = -1; return }
        val col = floor((cx - sx * cellW / 2f - baseX) / cellW + 0.5f).toInt().coerceIn(0, cols - sx)
        val row = floor((cy - sy * cellH / 2f - gridTop) / cellH + 0.5f).toInt().coerceIn(first, rows - sy)
        hoverPage = page; hoverCol = col; hoverRow = row
    }

    private fun updateEdgeFlip() {
        if (drag is WidgetItem && resizing != null) return
        val w = width
        val edge = w * 0.07f
        val now = SystemClock.elapsedRealtime()
        val page = currentPage
        val dir = when {
            dragX < edge && page > 0 -> -1
            dragX > w - edge && page < pageCount - 1 -> 1
            else -> 0
        }
        if (dir == 0) { edgeSince = 0L; return }
        if (edgeSince == 0L) { edgeSince = now; return }
        if (now - edgeSince > 550) {
            goToPage(page + dir)
            edgeSince = now + 350
        }
    }

    private fun drop() {
        val m = model
        val dg = drag
        if (m == null || dg == null) { cancelDrag(); return }
        val merge = hoverMerge
        val dropRect = RectF(dragX - dragOffX, dragY - dragOffY, dragX - dragOffX + dragW, dragY - dragOffY + dragHt)
        if (merge != null) { applyMoves(shift); shift = null }
        val shown = heldRect(RectF()); (shown.width() * 0.1f * mergeAmt).let { shown.inset(it, it) }
        var into: Dive? = null
        when {
            merge != null && dg is AppItem -> when (merge) {
                is FolderItem -> {
                    // Siempre al final: las que ya estaban no se mueven de su sitio.
                    merge.apps.add(dg.app)
                    into = Dive(merge, listOf(dg.app), listOf(shown))
                }
                is AppItem -> {
                    val idx = m.items.indexOf(merge)
                    val folder = FolderItem(L("Carpeta", "Folder"), arrayListOf(merge.app, dg.app))
                    folder.page = merge.page; folder.col = merge.col; folder.row = merge.row
                    val old = anim[merge]
                    if (old != null) anim[folder] = RectF(old)
                    merges.remove(merge)?.let { merges[folder] = it }
                    if (idx >= 0) m.items[idx] = folder else m.items.add(folder)
                    val under = RectF(old ?: targetRect(folder, RectF())); under.offset(-scrollX0, 0f)
                    into = Dive(folder, listOf(dg.app, merge.app), listOf(shown, under))
                }
                is WidgetItem -> restore(m, dg)
            }
            hoverDock >= 0 && dg is AppItem -> {
                anim[dg.app] = dropRect
                m.dock.add(min(hoverDock, m.dock.size), dg.app)
            }
            hoverPage >= 0 -> placeAt(m, dg, hoverPage, hoverCol, hoverRow, dropRect)
            else -> restore(m, dg)
        }
        endDrag()
        m.compactPages()
        m.save()
        if (m.items.contains(dg)) {
            if (dg !is AppItem) { carried = null; landPull(dg) }
            val t = targetRect(dg, RectF())
            pulseX = t.centerX(); pulseY = t.centerY(); pulsePush = 0.7f; pulseT = 0f
        } else carried = null
        if (into != null) playDive(into) else performHapticFeedback(HapticFeedbackConstants.GESTURE_END)
        goToPage(currentPage)
    }

    /** Suelta [dg] en la celda; lo que estorba se aparta como se enseñó al arrastrar. */
    private fun placeAt(m: HomeModel, dg: HomeItem, page: Int, col: Int, row: Int, dropRect: RectF) {
        val moves = if (shiftKey == cellKey(page, col, row)) shift else planFor(m, dg, page, col, row)
        dropRect.offset(scrollX0, 0f)
        anim[dg] = dropRect
        if (moves == null) { restore(m, dg); return }
        applyMoves(moves)
        dg.page = page; dg.col = col; dg.row = row
        m.items.add(dg)
    }

    // Reacomodo en vivo: a dónde se apartan los demás mientras se sostiene algo sobre una casilla.
    private var shift: IdentityHashMap<HomeItem, Reorder.Cell>? = null
    private var shiftKey = -1
    private var dwellKey = -1
    private var dwellAt = 0L
    private var dwellX = 0f
    private var dwellY = 0f

    private fun cellKey(page: Int, col: Int, row: Int) = page * 10000 + col * 100 + row

    private fun planFor(m: HomeModel, dg: HomeItem, page: Int, col: Int, row: Int): IdentityHashMap<HomeItem, Reorder.Cell>? {
        val s = dragSource as? FromGrid
        return Reorder.plan(m.items, m.spec, Reorder.Cell(page, col, row), dg.spanX, dg.spanY, s?.let { Reorder.Cell(it.page, it.col, it.row) })
    }

    private fun applyMoves(moves: Map<HomeItem, Reorder.Cell>?) {
        for ((it, c) in moves ?: return) { it.page = c.page; it.col = c.col; it.row = c.row }
    }

    /**
     * Los demás se apartan cuando el dedo se detiene un momento, no al pasar por encima: así
     * se puede cruzar la pantalla sin desordenar nada y llegar al centro de un icono para
     * hacer carpeta.
     */
    private fun updateReorder() {
        val m = model ?: return
        val dg = drag ?: return
        // Sobre una app o carpeta se queda como se ve, para que no se escape de debajo del dedo.
        if (hoverMerge != null) { dwellKey = -1; return }
        if (hoverPage < 0) { shift = null; shiftKey = -1; dwellKey = -1; return }
        val key = cellKey(hoverPage, hoverCol, hoverRow)
        if (key == shiftKey) { dwellKey = -1; return }
        val now = SystemClock.elapsedRealtime()
        if (key != dwellKey || scrollAnim.isRunning || abs(dragX - dwellX) > 12f * d || abs(dragY - dwellY) > 12f * d) {
            dwellKey = key; dwellAt = now; dwellX = dragX; dwellY = dragY
            return
        }
        if (now - dwellAt < 160) return
        val had = shift?.isNotEmpty() == true
        shift = planFor(m, dg, hoverPage, hoverCol, hoverRow)
        shiftKey = key
        if (had || shift?.isNotEmpty() == true) performHapticFeedback(HapticFeedbackConstants.SEGMENT_TICK)
    }

    private fun restore(m: HomeModel, dg: HomeItem) {
        when (val s = dragSource) {
            is FromGrid -> {
                if (m.fits(s.page, s.col, s.row, dg.spanX, dg.spanY, dg)) { dg.page = s.page; dg.col = s.col; dg.row = s.row; m.items.add(dg) }
                else if (m.placeFree(dg, s.page)) m.items.add(dg)
            }
            is FromDock -> if (dg is AppItem) m.dock.add(min(s.index, m.dock.size), dg.app)
            is FromFolder -> if (dg is AppItem) {
                if (m.items.contains(s.folder)) s.folder.apps.add(s.index.coerceIn(0, s.folder.apps.size), dg.app)
                else if (m.placeFree(dg, currentPage)) m.items.add(dg)
            }
            FromDrawer -> if (m.placeFree(dg, currentPage)) m.items.add(dg)
            null -> if (m.placeFree(dg, currentPage)) m.items.add(dg)
        }
    }

    private fun cancelDrag() {
        val m = model
        val dg = drag
        shift = null
        if (m != null && dg != null) { restore(m, dg); m.save() }
        carried = null
        endDrag()
    }

    private fun endDrag() {
        drag = null; dragSource = null
        hoverDock = -1; hoverMerge = null; hoverPage = -1
        shift = null; shiftKey = -1; dwellKey = -1
        invalidate()
    }

    // ---------------- Arrastre desde el cajón ----------------

    fun startExternalDrag(app: AppInfo, x: Float, y: Float) {
        val m = model ?: return
        if (m.isOnDesktop(app)) m.removeFromDesktop(app)
        closeFolder(false); dismissMenu(false)
        drag = AppItem(app); dragSource = FromDrawer
        dragW = iconPx.toFloat(); dragHt = iconPx.toFloat()
        dragOffX = iconPx / 2f; dragOffY = iconPx * 0.6f
        dragX = x; dragY = y
        edgeSince = 0L; hoverPage = -1
        touching = true; moved = true
        lastInteraction = SystemClock.elapsedRealtime()
        updateHover(); invalidate()
    }

    fun externalDragMove(x: Float, y: Float) {
        if (!isDragging) return
        dragX = x; dragY = y; touchX = x; touchY = y
        lastInteraction = SystemClock.elapsedRealtime()
        updateHover(); invalidate()
    }

    fun externalDragEnd(cancel: Boolean) {
        touching = false
        if (!isDragging) return
        if (cancel) cancelDrag() else drop()
    }

    /** Tras editar el modelo desde un menú. */
    fun refresh() {
        val f = openFolder
        if (f != null && (f.apps.isEmpty() || model?.items?.contains(f) != true)) closeFolder(false)
        else if (f != null && !dragFolderH) goToFolderPage(folderPageNow(f))
        val r = resizing
        if (r != null && model?.items?.contains(r) != true) resizing = null
        prepareSheets()
        clampScroll(); sceneRev++
        invalidate()
    }
}

/** Qué widget abrió cada app (por paquete); dura lo que el proceso. */
private val WIDGET_OF = HashMap<String, Int>()
