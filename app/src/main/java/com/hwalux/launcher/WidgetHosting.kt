package com.hwalux.launcher

import android.app.Application
import android.app.PendingIntent
import android.appwidget.AppWidgetHost
import android.appwidget.AppWidgetHostView
import android.appwidget.AppWidgetProviderInfo
import android.content.Context
import android.content.Intent
import android.content.IntentSender
import android.content.pm.ApplicationInfo
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Outline
import android.graphics.Rect
import android.graphics.RenderEffect
import android.graphics.RuntimeShader
import android.graphics.drawable.BitmapDrawable
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Parcel
import android.util.Log
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.widget.AdapterView
import android.widget.RemoteViews
import android.widget.TextView
import java.util.Collections
import java.util.WeakHashMap
import kotlin.math.abs
import kotlin.math.max

/**
 * Los widgets de algunas apps del sistema ejecutan código propio dentro del launcher (el
 * calendario de Huawei, por ejemplo, lee el fondo de pantalla sin tener permiso aquí). Si fallan
 * al leer el fondo se vuelven a crear con [legacyWallpaper]; si fallan por otra causa, queda un
 * aviso en su hueco. El launcher no se cierra.
 */
object WidgetGuard {
    private const val FILE = "hwalux_widget_guard"
    private const val KEY_WALLPAPER = "legacy_wallpaper"
    /** Algún widget necesita leer el fondo del sistema: ver [App]. */
    @Volatile var legacyWallpaper = false
        private set
    private var app: Context? = null
    private val views = Collections.newSetFromMap(WeakHashMap<SafeWidgetView, Boolean>())
    private val main = Handler(Looper.getMainLooper())
    /** Vuelve a crear la vista del widget con ese id. */
    var rebuild: ((Int) -> Unit)? = null

    /** Ya se ha creado algún widget. */
    @Volatile var hosting = false
        private set

    fun track(v: SafeWidgetView) { views.add(v); hosting = true }

    fun load(ctx: Context) {
        app = ctx
        legacyWallpaper = ctx.getSharedPreferences(FILE, Context.MODE_PRIVATE).getBoolean(KEY_WALLPAPER, false)
    }

    /** Anota un fallo. Devuelve true si tiene remedio: entonces los widgets se vuelven a crear. */
    fun recover(t: Throwable, now: Boolean = false): Boolean {
        Log.e("Hwalux", "Un widget falló", t)
        if (legacyWallpaper || t !is SecurityException || t.stackTrace.none { it.className.startsWith(WALLPAPER) }) return false
        legacyWallpaper = true
        app?.getSharedPreferences(FILE, Context.MODE_PRIVATE)?.edit()?.putBoolean(KEY_WALLPAPER, true)?.let { if (now) it.commit() else it.apply() }
        // Puede haber fallado en un hilo aparte, sin saberse de qué widget era: se recrean todos.
        main.post { for (v in ArrayList(views)) if (v.isAttachedToWindow || v.failed) rebuild?.invoke(v.appWidgetId) }
        return true
    }

    /**
     * Fallo que nadie atrapó. El launcher solo lleva clases propias y de Kotlin: cualquier otra en
     * la traza vino con un widget. Devuelve true si se puede seguir (era un hilo del widget).
     */
    fun handleUncaught(thread: Thread, t: Throwable): Boolean {
        var foreign = false
        var c: Throwable? = t
        while (c != null) {
            for (f in c.stackTrace) if (OWN.none { f.className.startsWith(it) }) foreign = true
            c = c.cause
        }
        if (!foreign) return false
        val isMain = thread === Looper.getMainLooper().thread
        recover(t, isMain)
        return !isMain
    }

    const val WALLPAPER = "android.app.WallpaperManager"
    private val OWN = arrayOf("com.hwalux.", "kotlin.", "java.", "javax.", "jdk.", "sun.", "android.", "androidx.", "com.android.internal.", "com.android.org.", "dalvik.", "libcore.")

    fun errorView(ctx: Context): View = TextView(ctx).apply {
        text = L("Este widget no funciona en Hwalux Launcher", "This widget doesn’t work in Hwalux Launcher")
        textSize = 13f
        setTextColor(0xFFFFFFFF.toInt())
        gravity = Gravity.CENTER
        val p = (12 * resources.displayMetrics.density).toInt()
        setPadding(p, p, p, p)
    }
}

/**
 * Los widgets se crean con el contexto de la aplicación. Dos consultas del sistema sobre ella, y
 * solo esas, se responden distinto para que funcionen los widgets propios de Huawei:
 * - WallpaperManager: leer el fondo exige un permiso que ya no se da a otras apps. A las apps
 *   antiguas Android no les falla, les devuelve el fondo de fábrica.
 * - RemoteViews: EMUI solo carga las vistas propias de las filas de una lista (los eventos del
 *   calendario) si quien aloja el widget es una app de sistema.
 */
class App : Application() {
    override fun onCreate() { super.onCreate(); WidgetGuard.load(this); HomeSettings.firstRun(this) }

    override fun getApplicationInfo(): ApplicationInfo {
        val info = super.getApplicationInfo()
        if (!WidgetGuard.hosting) return info
        return when (asker()) {
            1 -> if (WidgetGuard.legacyWallpaper) ApplicationInfo(info).apply { targetSdkVersion = 26 } else info
            2 -> ApplicationInfo(info).apply { flags = flags or ApplicationInfo.FLAG_SYSTEM }
            else -> info
        }
    }

    /** El widget de Galería busca sus fotos por aquí: ver [WidgetPhotos.resolver]. */
    override fun getContentResolver(): android.content.ContentResolver {
        val real = super.getContentResolver()
        if (!WidgetPhotos.hosting) return real
        val its = if (Build.VERSION.SDK_INT >= 34) WALKER.walk { f -> f.limit(8L).anyMatch { WidgetPhotos.isQuery(it.className, it.methodName) } }
            else Throwable().stackTrace.take(8).any { WidgetPhotos.isQuery(it.className, it.methodName) }
        return if (its) WidgetPhotos.resolver(this, real) else real
    }

    /** Quién pregunta: 1 = WallpaperManager, 2 = el cargador de vistas de Huawei, 0 = otro. */
    private fun asker(): Int {
        if (Build.VERSION.SDK_INT >= 34) return WALKER.walk { frames ->
            frames.limit(8L).map { who(it.className, it.methodName) }.filter { it != 0 }.findFirst().orElse(0)
        }
        for (f in Throwable().stackTrace.take(8)) { val w = who(f.className, f.methodName); if (w != 0) return w }
        return 0
    }

    // Lo que abre un widget pasa por aquí: él solo conoce el contexto con el que se creó.
    override fun startIntentSender(intent: IntentSender, fill: Intent?, mask: Int, values: Int, extra: Int, options: Bundle?) {
        if (opensActivity(intent) && fromWidget(intent.creatorPackage, options, true) { super.startIntentSender(intent, fill, mask, values, extra, it) }) return
        super.startIntentSender(intent, fill, mask, values, extra, options)
    }
    override fun startActivity(intent: Intent) = startActivity(intent, null)
    override fun startActivity(intent: Intent, options: Bundle?) {
        if (HomeActivity.current?.photosForWidget(intent) == true) return
        // Lo que un widget abre para elegir algo suele ser un cuadro pequeño sobre el escritorio. Nuestra ventana crecía hasta
        // taparlo y se recogía al segundo, al no haber app debajo: parecía que se cerraba solo.
        if (intent.action == android.appwidget.AppWidgetManager.ACTION_APPWIDGET_CONFIGURE) { super.startActivity(intent, options); return }
        // A lo que se abre con un Intent propio, EMUI sí le hace caso cuando se le pide que no lo anime.
        if (fromWidget(intent.component?.packageName ?: intent.`package`, options, false) { super.startActivity(Intent(intent).addFlags(Intent.FLAG_ACTIVITY_NO_ANIMATION), it) }) return
        super.startActivity(intent, options)
    }

    private fun fromWidget(pkg: String?, options: Bundle?, slides: Boolean, send: (Bundle?) -> Unit): Boolean {
        if (Looper.myLooper() != Looper.getMainLooper()) return false
        return HomeActivity.current?.openFromWidget(pkg, options, slides, send) == true
    }

    /** Un widget también usa esto para avisos que no abren nada (pausar la música, por ejemplo). */
    private fun opensActivity(s: IntentSender): Boolean {
        if (HomeActivity.current?.widgetTapped != true) return false
        val p = Parcel.obtain()
        return try {
            s.writeToParcel(p, 0); p.setDataPosition(0)
            PendingIntent.readPendingIntentOrNullFromParcel(p)?.isActivity == true
        } catch (_: Throwable) { false } finally { p.recycle() }
    }

    private fun who(cls: String, method: String) = when {
        cls.startsWith(WidgetGuard.WALLPAPER) -> 1
        method == "isUseHuaweiWidgetFactory" -> 2
        else -> 0
    }

    private companion object { val WALKER: StackWalker by lazy { StackWalker.getInstance() } }
}

class SafeWidgetHost(context: Context, id: Int) : AppWidgetHost(context, id) {
    override fun onCreateView(context: Context, appWidgetId: Int, appWidget: AppWidgetProviderInfo?): AppWidgetHostView = SafeWidgetView(context)
}

// Sin envolver el contexto: EMUI solo carga las clases propias de sus widgets con el de la app.
class SafeWidgetView(context: Context) : AppWidgetHostView(context) {
    var failed = false
        private set
    /** Se le quitó su propio fondo: lleva cristal aunque el ajuste general esté apagado. */
    var needsGlass = false
        private set
    init {
        WidgetGuard.track(this)
        clipToOutline = true
        // Misma esquina que la tarjeta de cristal: un contenido cuadrado no asoma por fuera.
        outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(v: View, o: Outline) = o.setRoundRect(0, 0, v.width, v.height, corner / contentScale)
        }
    }

    override fun setAppWidget(appWidgetId: Int, info: AppWidgetProviderInfo?) {
        if (WidgetPhotos.isGallery(info?.provider)) WidgetPhotos.hosting = true
        super.setAppWidget(appWidgetId, info)
    }

    /** Escala a la que lo dibuja el escritorio; la esquina se compensa para que mida lo mismo. */
    var contentScale = 1f
        set(value) { if (abs(field - value) > 0.001f) { field = value; invalidateOutline() } }

    /** Radio de las esquinas, en píxeles. */
    var corner = 22f * context.resources.displayMetrics.density
        set(value) { if (abs(field - value) > 0.5f) { field = value; invalidateOutline() } }

    /** Sin el margen que Android deja alrededor: si no hay cristal detrás, solo lo haría más pequeño que una carpeta. */
    var edgeToEdge = false
        set(value) { if (field != value) { field = value; fitMargin() } }
    private var margin: Rect? = null
    private fun fitMargin() {
        val m = margin ?: Rect(paddingLeft, paddingTop, paddingRight, paddingBottom).also { margin = it }
        if (edgeToEdge && !needsGlass || live != null) setPadding(0, 0, 0, 0) else setPadding(m.left, m.top, m.right, m.bottom)
    }

    /** Su contenido es una lista de textos. */
    var hasList = false
        private set

    /** Sobre un fondo oscuro: lo negro y gris del widget (letras, botones) se dibuja claro. */
    var onDark = false
        set(value) { if (field != value) { field = value; applyInk() } }
    private val own: Boolean get() = appWidgetInfo?.provider?.packageName == context.packageName

    /** Va directo sobre el fondo, sin tarjeta de cristal detrás: el reloj y la foto con forma. */
    val bare: Boolean get() = live is ClockView || live is PhotoView

    /** El nuestro va como los textos del escritorio: blanco con sombra, salvo sobre fondos casi blancos. */
    var whiteText = true
        set(value) { if (field != value) { field = value; if (own) { live?.whiteText = value; paintText(this) } } }
    private fun paintText(g: ViewGroup) {
        for (i in 0 until g.childCount) {
            val c = g.getChildAt(i)
            if (c is TextView) {
                val d = resources.displayMetrics.density
                c.setTextColor(if (whiteText) 0xFFFFFFFF.toInt() else 0xDE000000.toInt())
                if (whiteText) c.setShadowLayer(5f * d, 0f, d, 0x66000000) else c.setShadowLayer(0f, 0f, 0f, 0)
            } else if (c is ViewGroup) paintText(c)
        }
    }

    /** Los nuestros que se dibujan en vivo, encima de lo que verían otros launchers. */
    var live: LiveView? = null
        private set
    private fun bringToLife() {
        val v = live ?: LiveView.of(context, appWidgetInfo?.provider?.className ?: return)?.also { live = it; it.whiteText = whiteText } ?: return
        (v as? PhotoView)?.owner = appWidgetId
        for (i in 0 until childCount) getChildAt(i).let { if (it !== v) it.visibility = View.INVISIBLE }
        if (v.parent == null) addView(v, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)) else v.bringToFront()
    }

    private var inkOn = false
    var ink: RenderEffect? = null
        private set

    /** Solo en los que van sobre nuestro cristal: en una tarjeta blanca propia el negro está bien. */
    private fun applyInk() {
        val on = onDark && needsGlass && !failed && !own
        if (on == inkOn) return
        inkOn = on
        ink = if (on) RenderEffect.createRuntimeShaderEffect(RuntimeShader(Shaders.INK), "content") else null
        setRenderEffect(ink)
    }

    private fun named(g: ViewGroup, name: String, level: Int): View? {
        for (i in 0 until g.childCount) {
            val c = g.getChildAt(i)
            if (c.id != View.NO_ID && try { c.resources.getResourceEntryName(c.id) == name } catch (_: Throwable) { false }) return c
            if (level < 8 && c is ViewGroup && c !is AdapterView<*>) named(c, name, level + 1)?.let { return it }
        }
        return null
    }

    private fun firstImage(v: View): View? {
        if (v is android.widget.ImageView) return v
        if (v is ViewGroup) for (i in 0 until v.childCount) firstImage(v.getChildAt(i))?.let { return it }
        return null
    }

    private var headerFitted = false

    /**
     * La cabecera del calendario de Huawei («15 de diciembre martes») ocupa todo el ancho y en dos
     * celdas el día queda debajo del botón «+»: se reduce hasta que acaba antes del botón.
     */
    private fun fitHeader() {
        if (failed || !hasList) return
        val row = named(this, "agenda_title_weekday_horizontal", 0)?.parent as? ViewGroup ?: return
        val add = named(this, "agenda_add", 0) ?: return
        val button = firstImage(add) ?: add
        val a = Rect(0, 0, button.width, button.height); offsetDescendantRectToMyCoords(button, a)
        // Sin la escala: es la posición que le dio su padre.
        val b = Rect(row.left, row.top, row.right, row.bottom); offsetDescendantRectToMyCoords(row.parent as? View ?: return, b)
        val room = a.left - b.left - 8f * resources.displayMetrics.density
        if (room <= 0f || row.height == 0) return
        val h = MeasureSpec.makeMeasureSpec(row.height, MeasureSpec.EXACTLY)
        val was = row.width
        row.measure(MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED), h)
        val need = row.measuredWidth
        val k = if (need > room) max(room / need, 0.6f) else 1f
        val w = if (k < 1f) need else if (headerFitted) room.toInt() else was
        row.measure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY), h)
        row.layout(row.left, row.top, row.left + w, row.bottom)
        row.pivotX = 0f; row.pivotY = row.height / 2f
        row.scaleX = k; row.scaleY = k
        headerFitted = k < 1f
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        try { fitHeader() } catch (t: Throwable) { Log.w("Hwalux", "Cabecera del widget", t) }
    }

    /** Bajo ese punto hay algo que puede desplazarse hacia [dir] (1 = hacia abajo, -1 = hacia arriba). */
    fun canScrollAt(x: Float, y: Float, dir: Int): Boolean = !failed && scrolls(this, x, y, dir, 0)
    private fun scrolls(g: ViewGroup, x: Float, y: Float, dir: Int, level: Int): Boolean {
        for (i in g.childCount - 1 downTo 0) {
            val c = g.getChildAt(i)
            if (c.visibility != View.VISIBLE) continue
            val cx = x + g.scrollX - c.x; val cy = y + g.scrollY - c.y
            if (cx < 0f || cy < 0f || cx >= c.width || cy >= c.height) continue
            if (c.canScrollVertically(dir)) return true
            if (level < 10 && c is ViewGroup && scrolls(c, cx, cy, dir, level + 1)) return true
        }
        return false
    }

    private fun findList(g: ViewGroup, level: Int): Boolean {
        for (i in 0 until g.childCount) {
            val c = g.getChildAt(i)
            if (c is android.widget.AbsListView || level < 8 && c is ViewGroup && findList(c, level + 1)) return true
        }
        return false
    }

    override fun updateAppWidget(remoteViews: RemoteViews?) {
        if (failed) return
        drawLayouts = 0
        try { super.updateAppWidget(remoteViews) } catch (t: Throwable) { fail(t) }
        // Ya al recibir el contenido, no al dibujarlo: así su cristal está desde el primer cuadro.
        if (WidgetGuard.legacyWallpaper && !failed) try { clearBackdrop(this, 0) } catch (_: Throwable) { }
        // El nuestro trae una tarjeta blanca para otros launchers; aquí va sobre nuestro cristal.
        if (!failed && own) {
            paintText(this)
            bringToLife()
            getChildAt(0)?.let { it.background = null; val m = (8 * resources.displayMetrics.density).toInt(); it.setPadding(m, m, m, m) }
            // El halo de las cifras puede asomar: ni tarjeta ni recorte.
            if (bare) { clipToOutline = false; clipChildren = false }
            else if (!needsGlass) { needsGlass = true; applyInk(); (parent as? View)?.invalidate() }
        }
        fitMargin()
        val had = hasList
        hasList = !failed && findList(this, 0)
        if (hasList != had) (parent as? View)?.invalidate()
    }

    // Las filas del calendario de Huawei piden recolocarse cada vez que se dibujan, y al
    // recolocarse se vuelven a dibujar: el escritorio entero se repetía sin parar, aun quieto.
    /** Veces seguidas que el contenido ha pedido recolocarse desde su propio dibujo. */
    private var drawLayouts = 0
    private val settle = Runnable { settle(this, 0) }

    override fun requestLayout() {
        if (!isLaidOut || !fromDraw()) { drawLayouts = 0; super.requestLayout(); return }
        // Las primeras pueden hacer falta (alturas que se deciden al dibujar); el resto se repite.
        if (drawLayouts < DRAW_LAYOUTS) { drawLayouts++; super.requestLayout(); return }
        handler?.let { it.removeCallbacks(settle); it.postAtFrontOfQueue(settle) }
    }

    private fun fromDraw(): Boolean {
        if (Build.VERSION.SDK_INT >= 34) return FRAMES.walk { f -> f.limit(40L).anyMatch { it.methodName == DRAWING } }
        return Throwable().stackTrace.any { it.methodName == DRAWING }
    }

    /**
     * Da por hecha la petición absorbida: colocar una vista donde ya está no recoloca nada, solo
     * le quita la marca de pendiente. Con la marca puesta, sus próximas peticiones no llegarían aquí.
     */
    private fun settle(g: ViewGroup, level: Int) {
        for (i in 0 until g.childCount) {
            val c = g.getChildAt(i)
            if (!c.isLayoutRequested) continue
            c.layout(c.left, c.top, c.right, c.bottom)
            if (level < 12 && c is ViewGroup) settle(c, level + 1)
        }
    }

    private companion object {
        const val DRAW_LAYOUTS = 3
        const val DRAWING = "updateDisplayListIfDirty"
        val FRAMES: StackWalker by lazy { StackWalker.getInstance() }
    }

    /** Vista provisional hasta el primer contenido: Android la crea con un contexto al que no llega lo de [App]. */
    override fun getDefaultView(): View {
        val info = appWidgetInfo
        if (WidgetGuard.legacyWallpaper && info != null && info.initialLayout != 0) try {
            return RemoteViews(info.provider.packageName, info.initialLayout).apply(context, this)
        } catch (_: Throwable) { }
        return super.getDefaultView()
    }

    private var blurClass: Class<*>? = null
    private var blurFields: List<java.lang.reflect.Field> = emptyList()

    /**
     * El calendario no usa el fondo normal de la vista: guarda en estos campos la imagen que
     * dibuja él mismo. Se cambia por otra vacía del mismo tamaño.
     */
    private fun clearBlur(v: View) {
        if (blurClass !== v.javaClass) {
            val f = v.javaClass.declaredFields.filter { it.name == "mBlurEffect" || it.name == "mBitmapEnd" }
            if (f.isEmpty()) return
            blurClass = v.javaClass; blurFields = f
            needsGlass = true
            post { applyInk() }
            (parent as? View)?.postInvalidate()
            // La pinta reemplazando lo que haya debajo: en una capa propia, lo vacío queda transparente.
            v.setLayerType(LAYER_TYPE_HARDWARE, null)
        }
        for (f in blurFields) try {
            f.isAccessible = true
            when (val old = f.get(v)) {
                is BitmapDrawable -> if (old !is EmptyImage) f.set(v, EmptyImage(empty(old.bitmap ?: continue)))
                is Bitmap -> if (old !== emptyBitmap) f.set(v, empty(old))
            }
        } catch (_: Throwable) { }
    }

    private inner class EmptyImage(b: Bitmap) : BitmapDrawable(resources, b)
    private var emptyBitmap: Bitmap? = null
    private fun empty(like: Bitmap): Bitmap {
        val e = emptyBitmap
        if (e != null && e.width == like.width && e.height == like.height) return e
        return Bitmap.createBitmap(like.width, like.height, Bitmap.Config.ARGB_8888).also { emptyBitmap = it }
    }

    /**
     * Transparente y con las medidas del fondo al que sustituye. Quitarlo sin más obliga a recolocar
     * el widget, y el calendario al recolocarse lo vuelve a poner: se redibujaba sin parar.
     */
    private class NoBackdrop(private val w: Int, private val h: Int) : android.graphics.drawable.ColorDrawable(0) {
        override fun getMinimumWidth() = w
        override fun getMinimumHeight() = h
    }

    /** Su fondo es el de fábrica desenfocado, que aquí no pega: se quita para que se vea nuestro cristal. */
    private fun clearBackdrop(g: ViewGroup, level: Int) {
        for (i in 0 until g.childCount) {
            val c = g.getChildAt(i)
            if (c.javaClass.name.startsWith("com.")) {
                val bg = c.background
                if (bg != null && bg !is NoBackdrop) c.background = NoBackdrop(bg.minimumWidth, bg.minimumHeight)
                clearBlur(c)
            }
            if (level < 2 && c is ViewGroup && c !is AdapterView<*>) clearBackdrop(c, level + 1)
        }
    }

    /** Destello diagonal que cruza la tarjeta al girar la pila, de 0 a 1; en los extremos no se ve. */
    var shine = 0f
        set(v) {
            val x = if (v >= 1f) 0f else v
            if (field == x) return
            field = x
            invalidate()
        }
    private var shinePaint: android.graphics.Paint? = null
    private val shineMatrix = android.graphics.Matrix()
    private fun drawShine(c: Canvas) {
        // Sin tarjeta no hay cristal en el que reflejarse: se vería un rectángulo en el aire.
        if (shine <= 0f || bare) return
        val p = shinePaint ?: android.graphics.Paint().also {
            it.shader = android.graphics.LinearGradient(-1f, 0f, 1f, 0f,
                intArrayOf(0x00FFFFFF, 0x06DDE6FF, 0x18FFFFFF, 0x08E9D8FF, 0x00FFFFFF), floatArrayOf(0f, 0.36f, 0.5f, 0.66f, 1f), android.graphics.Shader.TileMode.CLAMP)
            shinePaint = it
        }
        val w = width.toFloat(); val h = height.toFloat(); val half = w * 0.42f
        shineMatrix.setScale(half, 1f)
        shineMatrix.postRotate(24f)
        shineMatrix.postTranslate(-half * 1.5f + (w + half * 3f) * shine, h / 2f)
        p.shader.setLocalMatrix(shineMatrix)
        p.alpha = (255 * kotlin.math.sin(Math.PI * shine)).toInt().coerceIn(0, 255)
        c.drawRect(0f, 0f, w, h, p)
    }

    override fun dispatchDraw(canvas: Canvas) {
        if (WidgetGuard.legacyWallpaper) clearBackdrop(this, 0)
        val saved = canvas.saveCount
        try { super.dispatchDraw(canvas) } catch (t: Throwable) {
            canvas.restoreToCount(saved)
            if (!failed) { failed = true; post { fail(t) } }
        }
        drawShine(canvas)
    }

    private fun fail(t: Throwable) {
        failed = true
        val retry = WidgetGuard.recover(t)
        try { removeAllViews() } catch (_: Throwable) { try { removeAllViewsInLayout() } catch (_: Throwable) { } }
        if (!retry) try { addView(WidgetGuard.errorView(context), LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)) } catch (_: Throwable) { }
    }
}
