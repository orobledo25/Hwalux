package com.hwalux.launcher

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.RenderNode
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowInsets
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max

/** Qué parte de la foto se ve: aumento sobre lo justo para llenar la pantalla y centro, en partes de la foto. */
class PhotoFrame(val zoom: Float = 1f, val x: Float = 0.5f, val y: Float = 0.5f)

/**
 * Encuadrar la foto del fondo: se arrastra y se acerca a pantalla completa, con el reloj y los iconos insinuados encima.
 * Con una foto recién elegida (en los datos del Intent) se dice si es para el principal, el bloqueo o los dos, y no cambia
 * nada hasta aceptar; sin ella, reajusta la que ya está puesta.
 */
class FramingActivity : Activity() {
    private lateinit var view: FramingView
    /** El reloj del bloqueo de verdad, sobre la foto; null si el bloqueo es el del teléfono. */
    private var real: LockView? = null
    private var ahead = false
    private lateinit var fast: FastRoll
    /** La foto nueva ya está copiada; se aceptó antes de que lo estuviera. */
    private var copied = false
    private var wanted = false
    private var saving = false
    /** [Wallpaper.MAIN], [Wallpaper.LOCK] o [Wallpaper.BOTH]. */
    private var where = Wallpaper.MAIN
    /** Profundidad: se ve aquí mismo, con la persona delante de la hora mientras se encuadra. */
    private var deepOk = false
    private var deepOn = false
    private var small: Bitmap? = null
    private var masking = false
    private lateinit var deepRow: LinearLayout
    private lateinit var deepSay: TextView

    override fun onSaveInstanceState(out: Bundle) { super.onSaveInstanceState(out); out.putInt(WHERE, where) }

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        where = (b?.getInt(WHERE) ?: intent.getIntExtra(WHERE, Wallpaper.MAIN)).coerceIn(Wallpaper.MAIN, Wallpaper.BOTH)
        window.setDecorFitsSystemWindows(false)
        val d = resources.displayMetrics.density
        fun px(v: Float) = (v * d).toInt()
        val root = FrameLayout(this)
        fast = FastRoll(this)
        view = FramingView(this, Prefs.isDark(this), HomeSettings.load(this)) { on -> fast.roll(on) }
        view.contentDescription = L("Tu foto. Arrástrala para moverla y pellizca para acercarla", "Your photo. Drag to move it and pinch to zoom")
        view.lock(where == Wallpaper.LOCK, false)
        root.addView(view, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        if (Edition.hasGesture(this) && LockActivity.wanted(this)) {
            // Su propio empuje a 120 Hz: si compartiera el de los dedos, al calmarse el reloj se lo quitaría.
            val roll = FastRoll(this)
            real = LockView(this, roll, editing = true, {}, {}).apply { hosted = true; importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS }
            view.real = real
            root.addView(real, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT)); root.addView(roll)
        }
        // El cristal del panel, por encima del reloj.
        val lid = object : View(this) { override fun onDraw(c: Canvas) = view.panelGlass(c) }
        view.lid = lid
        root.addView(lid, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))

        val panel = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(px(14f), px(12f), px(14f), px(14f)); isClickable = true }
        if (intent.getBooleanExtra(ASK, false)) panel.addView(GlassUi(this, true).segmented(listOf(L("Principal", "Home"), L("Bloqueo", "Lock"), L("Los dos", "Both")), where) { i -> where = i; view.lock(i == Wallpaper.LOCK, true); clockRuns(); deepShown() },
            LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = px(11f) })
        // Profundidad del bloqueo, aquí mismo: se enciende y se ve al momento cómo queda al mover la foto.
        deepOk = Depth.available(this) && real != null
        deepOn = deepOk && Depth.on(this)
        deepRow = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        val deepText = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        deepText.addView(TextView(this).apply {
            text = L("Profundidad", "Depth"); textSize = 15f; setTextColor(0xF2FFFFFF.toInt()); typeface = Typeface.create(Typeface.DEFAULT, 600, false)
            setShadowLayer(3f * d, 0f, 1f, 0x59000000)
        })
        deepSay = TextView(this).apply { textSize = 12.5f; setTextColor(0xCCFFFFFF.toInt()); setShadowLayer(3f * d, 0f, 1f, 0x59000000) }
        deepText.addView(deepSay)
        deepRow.addView(deepText, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { rightMargin = px(10f) })
        deepRow.addView(GlassUi(this, true).switchView(deepOn) { v -> deepOn = v; deepShown() })
        panel.addView(deepRow, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = px(11f); leftMargin = px(4f); rightMargin = px(2f) })
        view.onDepth = { s -> say(s) }
        deepShown()
        panel.addView(TextView(this).apply {
            text = L("Arrastra para encuadrar · Pellizca para acercar", "Drag to frame · Pinch to zoom"); textSize = 13.5f; gravity = Gravity.CENTER
            setTextColor(0xE6FFFFFF.toInt()); setShadowLayer(3f * d, 0f, 1f, 0x59000000)
        }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = px(11f) })
        val row = LinearLayout(this)
        fun pill(t: String, strong: Boolean, go: () -> Unit) = TextView(this).apply {
            text = t; textSize = 16f; gravity = Gravity.CENTER; setTextColor(if (strong) 0xFF1E1A66.toInt() else 0xF2FFFFFF.toInt())
            typeface = Typeface.create(Typeface.DEFAULT, 600, false)
            background = GradientDrawable().apply { cornerRadius = 24f * d; setColor(if (strong) 0xF2FFFFFF.toInt() else 0x33FFFFFF); if (!strong) setStroke(1, 0x40FFFFFF) }
            isFocusable = true
            setOnClickListener { performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK); go() }
        }
        row.addView(pill(L("Cancelar", "Cancel"), false) { finish() }, LinearLayout.LayoutParams(0, px(48f), 1f))
        row.addView(pill(L("Centrar", "Center"), false) { view.centre() }, LinearLayout.LayoutParams(0, px(48f), 1f).apply { leftMargin = px(8f); rightMargin = px(8f) })
        row.addView(pill(L("Usar", "Use"), true) { accept() }, LinearLayout.LayoutParams(0, px(48f), 1f))
        panel.addView(row)
        panel.addOnLayoutChangeListener { _, l, t, r, b2, _, _, _, _ -> view.panel(l.toFloat(), t.toFloat(), r.toFloat(), b2.toFloat()) }
        root.addView(panel, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT, Gravity.BOTTOM))
        root.addView(fast)
        root.setOnApplyWindowInsetsListener { _, insets ->
            val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
            (panel.layoutParams as FrameLayout.LayoutParams).setMargins(px(14f), 0, px(14f), bars.bottom + px(12f))
            panel.requestLayout()
            insets
        }
        setContentView(root)
        SystemBars.apply(this, true)
        open(intent.data)
    }

    /** El reloj solo está despierto (con su sensor) cuando se enseña. */
    private var runs = false
    private fun clockRuns() {
        val on = ahead && where == Wallpaper.LOCK
        if (on == runs) return
        runs = on; val r = real ?: return
        // Al elegir «Principal» se desvanece entero antes de dormirse.
        if (on) r.wake() else if (ahead) view.postDelayed({ if (!runs) r.rest() }, 500L) else r.rest()
    }
    override fun onResume() { super.onResume(); ahead = true; clockRuns() }
    override fun onPause() { ahead = false; clockRuns(); super.onPause() }

    private fun open(uri: Uri?) {
        val app = applicationContext
        Thread {
            val soft = if (uri != null) Wallpaper.read(app, uri) else Wallpaper.stored(app, where == Wallpaper.LOCK)
            // Antes que la foto: con ella se prepara lo que se ve a través de las cifras.
            val sm = if (real != null && soft != null) Depth.small(soft) else null
            val shown = try { soft?.copy(Bitmap.Config.HARDWARE, false) ?: soft } catch (_: Throwable) { soft }
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                if (shown == null) { setResult(RESULT_FIRST_USER); finish() } else { small = sm; view.show(shown, if (uri == null) Wallpaper.frame(app, where == Wallpaper.LOCK) else PhotoFrame(), sm); deepShown() }
            }
            if (soft == null) return@Thread
            val ok = uri == null || Wallpaper.keepNew(app, soft)
            runOnUiThread { if (!ok) { setResult(RESULT_FIRST_USER); finish() } else { copied = true; if (wanted) save() } }
        }.start()
    }

    /** La fila de la profundidad solo con el bloqueo; encendida, busca a la persona una vez y la enseña. */
    private fun deepShown() {
        val lock = deepOk && where != Wallpaper.MAIN
        deepRow.visibility = if (lock) View.VISIBLE else View.GONE
        view.deep(lock && deepOn)
        if (!lock || !deepOn) { say(-1); return }
        val sm = small
        if (view.hasMask || masking) return
        say(FramingView.LOOKING)
        if (sm == null) return
        masking = true
        val app = applicationContext
        Thread {
            val m = Depth.mask(app, sm)
            runOnUiThread { masking = false; if (!isFinishing && !isDestroyed) { if (m == null) say(FramingView.FAILED) else view.mask(m) } }
        }.start()
    }

    private fun say(s: Int) {
        deepSay.text = when (s) {
            FramingView.LOOKING -> L("Buscando a la persona…", "Finding the person…")
            FramingView.FRONT -> L("La persona va delante de la hora", "The person stays in front of the time")
            FramingView.HIDES -> L("Sin profundidad: la persona tapa la hora. Bájala o aléjala", "No depth: the person covers the time. Move it down or zoom out")
            FramingView.NOBODY -> L("Sin profundidad: no hay nadie en la foto", "No depth: there’s nobody in the photo")
            FramingView.FAILED -> L("No se pudo recortar la foto", "Couldn’t cut out the photo")
            else -> L("La persona de la foto, delante de la hora", "The person in the photo, in front of the time")
        }
    }

    private fun accept() {
        if (saving || wanted || !view.ready) return
        view.settle()
        wanted = true
        if (deepOk && where != Wallpaper.MAIN) Depth.setOn(this, deepOn)
        if (copied) save() else Notice.busy(this, L("Preparando la foto…", "Preparing the photo…"))
    }

    /** El escritorio recibe la foto ya recortada: al volver está puesta, sin un cuadro con la anterior. */
    private fun save() {
        if (saving) return
        saving = true
        val app = applicationContext; val f = view.frame(); val fresh = intent.data != null; val to = where
        Thread {
            val ok = Wallpaper.accept(app, f, fresh, to)
            runOnUiThread { setResult(if (ok) RESULT_OK else RESULT_FIRST_USER, Intent().putExtra(WHERE, to)); finish() }
        }.start()
    }

    override fun onDestroy() {
        view.stop()
        if (isFinishing && !saving) Wallpaper.dropNew(this)
        super.onDestroy()
    }

    companion object {
        const val WHERE = "where"
        private const val ASK = "ask"
        /** [uri]: foto recién elegida; null para reajustar la puesta. [ask]: dejar elegir dónde va. El resultado llega como [req], con [WHERE]. */
        @Suppress("DEPRECATION")
        fun start(act: Activity, uri: Uri?, req: Int, where: Int = Wallpaper.MAIN, ask: Boolean = uri != null) {
            act.startActivityForResult(Intent(act, FramingActivity::class.java).setData(uri).putExtra(WHERE, where).putExtra(ASK, ask).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), req)
        }
    }
}

/** La foto bajo los dedos. Se mueve con ellos, cede un poco al pasarse del borde y vuelve sola. */
private class FramingView(ctx: Context, private val dark: Boolean, private val s: HomeSettings, private val onMove: (Boolean) -> Unit) : View(ctx) {
    private val d = resources.displayMetrics.density
    private val clock = s.clock || HomeActivity.current?.clockOnTop == true
    private var photo: Bitmap? = null
    private var first: PhotoFrame? = null
    /** Aumento y distancia del centro de la foto al de la pantalla: lo que piden los dedos, quizá fuera de los límites. */
    private var z = 1f; private var tx = 0f; private var ty = 0f
    private val m = Matrix()
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val ink = Paint(Paint.ANTI_ALIAS_FLAG)
    private val node = RenderNode("framing-photo")
    private val glassNode = RenderNode("framing-glass")
    private val glass = GlassMaterial(GlassMaterial.ONE).apply { dark = true; refractPx = 16f * d; bezelPx = 14f * d; tint = 0.12f; chroma = 0.05f; shadow = 0.5f }
    private val box = RectF(); private val r = RectF()

    val ready get() = photo != null

    // ---------------- Profundidad ----------------

    /** Qué se le dice a quien encuadra; lo cambia [onDepth]. */
    var onDepth: ((Int) -> Unit)? = null
    private var said = -1
    private var person: Bitmap? = null
    private var personPart = 0f
    private var mask: Depth.Mask? = null
    val hasMask get() = mask != null
    private var deepWanted = false
    /** Lo que se ve la persona delante: aparece y se va con suavidad, como en iOS, al pasar del límite. */
    private var deepShown = 0f
    private val deepSpring = Spring { v -> deepShown = v; invalidate() }
    private val inv = Matrix()
    private val area = Depth.clockArea(ctx)
    private val probe = FloatArray(2 * 24 * 12)
    fun mask(m: Depth.Mask) { mask = m; person = m.bitmap(); personPart = m.part; invalidate() }
    fun deep(on: Boolean) { deepWanted = on; invalidate() }

    /** Qué parte de la hora tapa la persona con la foto puesta según [mat]. */
    private fun covered(m: Depth.Mask, b: Bitmap, mat: Matrix): Float {
        if (!mat.invert(inv)) return 1f
        val w = width.toFloat(); val h = height.toFloat(); var k = 0
        for (j in 0 until 12) for (i in 0 until 24) {
            probe[k++] = (area.left + area.width() * (i + 0.5f) / 24f) * w; probe[k++] = (area.top + area.height() * (j + 0.5f) / 12f) * h
        }
        inv.mapPoints(probe)
        var hit = 0
        for (n in 0 until 24 * 12) if (m.at(probe[2 * n] / b.width, probe[2 * n + 1] / b.height) >= 128) hit++
        return hit / (24f * 12f)
    }

    /** Pone o quita a la persona según lo que tape ahora, y lo dice solo cuando cambia. */
    private fun depthFor(b: Bitmap, mat: Matrix) {
        val m = mask
        val state = when { !deepWanted -> -1; m == null -> LOOKING; personPart < 0.004f -> NOBODY; covered(m, b, mat) > Depth.LIMIT -> HIDES; else -> FRONT }
        val to = if (state == FRONT) 1f else 0f
        if (deepSpring.target != to || !deepSpring.isRunning && deepShown != to) deepSpring.start(deepShown, to, 0f, 0.32f, 1f, 0.004f)
        if (state != said && m != null || state == -1 && said != -1) { said = state; post { onDepth?.invoke(state) } }
    }

    /** El reloj de verdad y el cristal del panel, que van encima y siguen a la foto. */
    var real: LockView? = null
        set(v) { field = v; reveal() }
    var lid: View? = null
    private var guest: LockView.Guest? = null
    /** Claridad de la foto, en pequeño: de ella depende el velo del bloqueo. */
    private var tones: FloatArray? = null
    private var tonesW = 0; private var tonesH = 0
    private var veil = 0f
    override fun invalidate() { super.invalidate(); lid?.invalidate(); if (locked > 0f) real?.invalidate() }
    private fun reveal() { real?.let { val a = locked * shown; it.visibility = if (a > 0f && guest != null) View.VISIBLE else View.INVISIBLE; it.alpha = a.coerceIn(0f, 1f) } }

    private val fade = Spring { v -> shown = v; reveal(); invalidate() }
    private var shown = 0f
    private val hint = Spring { v -> over = v; invalidate() }
    /** Lo que se ven el reloj y los iconos insinuados. */
    private var over = 1f

    /** 0: se insinúa el escritorio; 1: la pantalla de bloqueo. */
    private var locked = 0f
    private val swap = Spring { v -> locked = v; reveal(); invalidate() }
    fun lock(on: Boolean, move: Boolean) { val to = if (on) 1f else 0f; if (move) swap.start(locked, to, 0f, 0.35f, 1f, 0.004f) else { locked = to; reveal() } }

    fun show(b: Bitmap, f: PhotoFrame, small: Bitmap?) {
        photo = b; first = f
        if (small != null && real != null) {
            guest = LockView.Guest(b, small).also { real?.guest = it }
            val k = 48f / max(small.width, small.height); tonesW = max(1, (small.width * k).toInt()); tonesH = max(1, (small.height * k).toInt())
            val px = IntArray(tonesW * tonesH); Bitmap.createScaledBitmap(small, tonesW, tonesH, true).getPixels(px, 0, tonesW, 0, 0, tonesW, tonesH)
            tones = FloatArray(px.size) { val p = px[it]; (0.2126f * (p shr 16 and 255) + 0.7152f * (p shr 8 and 255) + 0.0722f * (p and 255)) / 255f }
        }
        place(); fade.start(0f, 1f, 0f, 0.45f, 1f, 0.004f)
    }
    /** El velo que llevará en el bloqueo la parte que se ve ahora. */
    private fun veilNow(b: Bitmap, mat: Matrix): Float {
        val t = tones ?: return 0f; val lock = real ?: return 0f
        if (!mat.invert(inv)) return veil
        var k = 0
        for (j in 0 until 12) for (i in 0 until 24) { probe[k++] = width * (i + 0.5f) / 24f; probe[k++] = height * (j + 0.5f) / 12f }
        inv.mapPoints(probe)
        var sum = 0f
        for (n in 0 until 24 * 12) sum += t[(probe[2 * n + 1] / b.height * tonesH).toInt().coerceIn(0, tonesH - 1) * tonesW + (probe[2 * n] / b.width * tonesW).toInt().coerceIn(0, tonesW - 1)]
        return lock.veilFor(sum / (24f * 12f))
    }
    fun panel(l: Float, t: Float, r: Float, b: Float) { box.set(l, t, r, b); invalidate() }

    private fun base(): Float { val b = photo ?: return 1f; return max(width / b.width.toFloat(), height / b.height.toFloat()) }
    private fun limX(zoom: Float) = max(0f, ((photo?.width ?: 0) * base() * zoom - width) / 2f)
    private fun limY(zoom: Float) = max(0f, ((photo?.height ?: 0) * base() * zoom - height) / 2f)

    private fun place() {
        val f = first ?: return; val b = photo ?: return
        if (width == 0 || height == 0) return
        first = null
        z = f.zoom.coerceIn(1f, MAX); val k = base() * z
        tx = ((0.5f - f.x) * b.width * k).coerceIn(-limX(z), limX(z)); ty = ((0.5f - f.y) * b.height * k).coerceIn(-limY(z), limY(z))
        invalidate()
    }
    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) { place() }

    /** El encuadre elegido: adonde va a parar, aunque aún se esté moviendo. */
    fun frame(): PhotoFrame {
        val b = photo ?: return PhotoFrame()
        val k = base() * z; val x = tx.coerceIn(-limX(z), limX(z)); val y = ty.coerceIn(-limY(z), limY(z))
        return PhotoFrame(z.coerceIn(1f, MAX), 0.5f - x / (b.width * k), 0.5f - y / (b.height * k))
    }

    // ---------------- Movimiento ----------------

    private val slideX = Spring { v -> tx = v; invalidate() }
    private val slideY = Spring { v -> ty = v; invalidate() }
    private var z0 = 1f; private var x0 = 0f; private var y0 = 0f; private var z1 = 1f; private var x1 = 0f; private var y1 = 0f
    /** Aumento y sitio a la vez: el punto que se acerca no se mueve de debajo del dedo. */
    private val glide = Spring { p -> z = z0 + (z1 - z0) * p; tx = x0 + (x1 - x0) * p; ty = y0 + (y1 - y0) * p; invalidate() }

    private fun go(zoom: Float, x: Float, y: Float, seconds: Float = 0.42f) {
        halt()
        z0 = z; x0 = tx; y0 = ty; z1 = zoom.coerceIn(1f, MAX); x1 = x.coerceIn(-limX(z1), limX(z1)); y1 = y.coerceIn(-limY(z1), limY(z1))
        onMove(true)
        glide.start(0f, 1f, 0f, seconds, 1f, 0.0004f) { onMove(false) }
    }
    private fun halt() { slideX.cancel(); slideY.cancel(); glide.cancel() }
    fun centre() { if (photo != null) go(1f, 0f, 0f, 0.5f) }
    /** Se queda quieta donde está, dentro de los límites. */
    fun settle() { halt(); z = z.coerceIn(1f, MAX); tx = tx.coerceIn(-limX(z), limX(z)); ty = ty.coerceIn(-limY(z), limY(z)); hint.start(over, 0f, 0f, 0.25f, 1f, 0.004f) }
    fun stop() { halt(); fade.cancel(); hint.cancel(); swap.cancel() }

    /** Pasado el límite, cada vez cede menos; [stiffen] a la inversa, para retomarla sin salto. */
    private fun soft(v: Float, lim: Float, size: Float): Float {
        val o = abs(v) - lim; if (o <= 0f) return v
        return (lim + (1f - 1f / (o * 0.5f / size + 1f)) * size) * if (v < 0f) -1f else 1f
    }
    private fun stiffen(v: Float, lim: Float, size: Float): Float {
        val o = abs(v) - lim; if (o <= 0f) return v
        return (lim + (1f / (1f - (o / size).coerceAtMost(0.9f)) - 1f) * size / 0.5f) * if (v < 0f) -1f else 1f
    }

    private var track: VelocityTracker? = null
    private var lastX = 0f; private var lastY = 0f; private var span = 0f
    private var downX = 0f; private var downY = 0f; private var moved = false; private var dragging = false
    private var tapAt = 0L; private var tapX = 0f; private var tapY = 0f
    private val slop = ViewConfiguration.get(ctx).scaledTouchSlop
    private val top = ViewConfiguration.get(ctx).scaledMaximumFlingVelocity.toFloat()

    /** Centro de los dedos y lo que se separan de él, sin el que se levanta. */
    private fun measure(e: MotionEvent): Int {
        val gone = if (e.actionMasked == MotionEvent.ACTION_POINTER_UP) e.actionIndex else -1
        var n = 0; var x = 0f; var y = 0f
        for (i in 0 until e.pointerCount) if (i != gone) { x += e.getX(i); y += e.getY(i); n++ }
        x /= n; y /= n
        var far = 0f
        for (i in 0 until e.pointerCount) if (i != gone) far += hypot(e.getX(i) - x, e.getY(i) - y)
        fx = x; fy = y; fs = far / n
        return n
    }
    private var fx = 0f; private var fy = 0f; private var fs = 0f

    @android.annotation.SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (photo == null) return true
        val t = track ?: VelocityTracker.obtain().also { track = it }
        t.addMovement(e)
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                val moving = slideX.isRunning || slideY.isRunning || glide.isRunning
                halt()
                // Las cuentas se llevan sin la cesión del borde: se deshace para seguir desde donde se ve.
                z = if (z < 1f) 1f - (1f - z) / 0.4f else if (z > MAX) MAX + (z - MAX) / 0.4f else z; tx = stiffen(tx, limX(z), width.toFloat()); ty = stiffen(ty, limY(z), height.toFloat())
                downX = e.x; downY = e.y; moved = moving; dragging = true; onMove(true)
                measure(e); lastX = fx; lastY = fy; span = fs
            }
            MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_POINTER_UP -> { measure(e); lastX = fx; lastY = fy; span = fs; moved = true; t.clear() }
            MotionEvent.ACTION_MOVE -> {
                val n = measure(e)
                if (!moved) {
                    if (hypot(e.x - downX, e.y - downY) < slop) return true
                    // Arranca desde aquí: sin el salto de lo que se tardó en decidir que era un arrastre.
                    moved = true; lastX = fx; lastY = fy
                    hint.start(over, 0.3f, 0f, 0.3f, 1f, 0.004f)
                    return true
                }
                tx += fx - lastX; ty += fy - lastY
                if (n > 1 && span > 8f * d && fs > 0f) {
                    val to = (z * fs / span).coerceIn(0.6f, MAX * 1.35f); val k = to / z
                    // Alrededor de los dedos: lo que hay debajo no se les escapa.
                    val cx = fx - width / 2f; val cy = fy - height / 2f
                    tx = cx + (tx - cx) * k; ty = cy + (ty - cy) * k; z = to
                    if (over == 1f && !hint.isRunning) hint.start(over, 0.3f, 0f, 0.3f, 1f, 0.004f)
                }
                lastX = fx; lastY = fy; span = fs
                invalidate()
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                // Desde donde se ve.
                val sz = softZoom(z); tx = soft(tx, limX(sz), width.toFloat()); ty = soft(ty, limY(sz), height.toFloat()); z = sz
                dragging = false
                t.computeCurrentVelocity(1000, top)
                val vx = if (moved) t.xVelocity else 0f; val vy = if (moved) t.yVelocity else 0f
                t.recycle(); track = null
                if (over < 1f || hint.isRunning) hint.start(over, 1f, 0f, 0.5f, 1f, 0.004f)
                if (!moved && e.actionMasked == MotionEvent.ACTION_UP) { performClick(); tapped(e) }
                else if (z < 1f || z > MAX) {
                    val to = z.coerceIn(1f, MAX); val k = to / z; val cx = lastX - width / 2f; val cy = lastY - height / 2f
                    go(to, cx + (tx - cx) * k, cy + (ty - cy) * k)
                } else release(vx, vy)
            }
        }
        return true
    }
    override fun performClick(): Boolean { super.performClick(); return true }

    /** Sigue con el impulso del dedo y se para dentro de la foto. */
    private fun release(vx: Float, vy: Float) {
        val lx = limX(z); val ly = limY(z)
        val px = (tx + vx * 0.17f).coerceIn(-lx, lx); val py = (ty + vy * 0.17f).coerceIn(-ly, ly)
        val rest = { if (!slideX.isRunning && !slideY.isRunning && !dragging) onMove(false) }
        slideX.start(tx, px, vx, if (abs(tx) > lx) 0.45f else 0.85f, 1f, 0.3f, rest)
        onMove(true)
        slideY.start(ty, py, vy, if (abs(ty) > ly) 0.45f else 0.85f, 1f, 0.3f, rest)
    }

    /** Dos toques: acerca hacia ahí, o vuelve a lo justo. */
    private fun tapped(e: MotionEvent) {
        val twice = e.eventTime - tapAt < 300L && hypot(e.x - tapX, e.y - tapY) < 40f * d
        tapAt = if (twice) 0L else e.eventTime; tapX = e.x; tapY = e.y
        if (!twice) { release(0f, 0f); return }
        val to = if (z > 1.05f) 1f else 1.8f; val k = to / z; val cx = e.x - width / 2f; val cy = e.y - height / 2f
        go(to, cx + (tx - cx) * k, cy + (ty - cy) * k)
    }
    private fun softZoom(v: Float) = if (v < 1f) 1f - (1f - v) * 0.4f else if (v > MAX) MAX + (v - MAX) * 0.4f else v

    // ---------------- Dibujo ----------------

    override fun onDraw(c: Canvas) {
        c.drawColor(0xFF000000.toInt())
        val b = photo ?: return
        val w = width; val h = height
        val sz = if (dragging) softZoom(z) else z
        val x = if (dragging) soft(tx, limX(sz), w.toFloat()) else tx; val y = if (dragging) soft(ty, limY(sz), h.toFloat()) else ty
        val k = base() * sz
        m.setScale(k, k); m.postTranslate((w - b.width * k) / 2f + x, (h - b.height * k) / 2f + y)
        node.setPosition(0, 0, w, h)
        val nc = node.beginRecording(w, h)
        nc.drawColor(0xFF000000.toInt()); nc.drawBitmap(b, m, paint)
        // Igual que en el escritorio: en oscuro la foto baja un poco.
        // En el bloqueo, lo que haga falta para que se lea la hora: el mismo velo que llevará.
        val g = guest
        if (g != null) veil = veilNow(b, m)
        val shade = (if (dark) 0.2f else 0f).let { if (g != null) it + (veil - it) * locked else it }
        if (shade > 0f) nc.drawColor((shade * 255f).toInt() shl 24)
        node.endRecording()
        node.alpha = shown
        c.drawRenderNode(node)
        ghosts(c, over * shown * (1f - locked)); if (g == null) lockGhost(c, over * shown * locked)
        depthFor(b, m)
        if (g != null) {
            // El reloj se dibuja después, en este mismo cuadro, con la foto ya en su sitio.
            g.rect.set(0f, 0f, b.width.toFloat(), b.height.toFloat()); m.mapRect(g.rect)
            g.veil = veil; g.person = person; g.front = deepShown
            g.moving = dragging || slideX.isRunning || slideY.isRunning || glide.isRunning
        }
    }

    /** El cristal del panel, por encima de la foto y del reloj. */
    fun panelGlass(c: Canvas) {
        if (box.isEmpty || photo == null || width == 0) return
        // La capa del cristal es solo del tamaño del panel.
        val gap = (26f * d).toInt(); val l = box.left.toInt() - gap; val t = box.top.toInt() - gap
        val gw = (box.width() + 2 * gap).toInt(); val gh = (box.height() + 2 * gap).toInt()
        glass.clear(); r.set(box); r.offset(-l.toFloat(), -t.toFloat()); glass.add(r, 34f * d)
        glass.fromX = l.toFloat(); glass.fromY = t.toFloat()
        glassNode.setPosition(l, t, l + gw, t + gh)
        glassNode.setRenderEffect(glass.effect(18f * d, 0f, 0f))
        val gc = glassNode.beginRecording(gw, gh)
        gc.translate(-l.toFloat(), -t.toFloat()); gc.drawRenderNode(node)
        glassNode.endRecording()
        c.drawRenderNode(glassNode)
    }

    /** Dónde caerán el reloj y los iconos, para no taparse lo importante. */
    private fun ghosts(c: Canvas, a: Float) {
        if (a <= 0.01f) return
        val w = width.toFloat(); val h = height.toFloat()
        fun look(strength: Float) { ink.style = Paint.Style.FILL; ink.color = 0xFFFFFF or ((strength * a * 255f).toInt() shl 24) }
        if (clock) {
            ink.typeface = Typeface.create(Typeface.DEFAULT, 600, false); ink.textAlign = Paint.Align.CENTER; ink.textSize = h * 0.125f
            look(0.42f)
            val fit = (w * 0.74f / ink.measureText("10:24")).coerceAtMost(1f); ink.textSize *= fit
            c.drawText("10:24", w / 2f, h * 0.228f, ink)
        }
        val cell = w * 0.925f / s.cols; val size = cell * 0.62f; val round = size * 0.27f
        for (row in 0 until 3) for (col in 0 until s.cols) {
            val x = w * 0.0375f + cell * (col + 0.5f); val y = h * (0.371f + 0.127f * row)
            look(0.24f); r.set(x - size / 2f, y - size / 2f, x + size / 2f, y + size / 2f); c.drawRoundRect(r, round, round, ink)
            ink.style = Paint.Style.STROKE; ink.strokeWidth = 1f * d; ink.color = 0xFFFFFF or ((0.38f * a * 255f).toInt() shl 24); c.drawRoundRect(r, round, round, ink)
        }
    }

    private val style = if (Edition.hasGesture(ctx) && LockActivity.wanted(ctx)) LockLook.load(ctx) else LockLook(LockLook.TALL, 0, 0, 0)
    /** La hora del bloqueo, donde caerá con la forma y el tamaño elegidos. */
    private fun lockGhost(c: Canvas, a: Float) {
        if (a <= 0.01f) return
        val w = width.toFloat(); val h = height.toFloat(); val k = style.size / LockLook.STEPS.toFloat()
        ink.style = Paint.Style.FILL; ink.color = 0xFFFFFF or ((0.42f * a * 255f).toInt() shl 24); ink.textAlign = Paint.Align.CENTER
        ink.typeface = Typeface.create(Typeface.DEFAULT, 600, false)
        fun line(t: String, top: Float, high: Float, wide: Float = w - 56f * d) {
            ink.textScaleX = 1f; ink.textSize = high / 0.71f
            ink.textScaleX = wide / ink.measureText(t)
            c.drawText(t, w / 2f, top + high, ink)
        }
        if (LockLook.tall(style.style)) line("1024", h * 0.165f, h * LockLook.high(k))
        else if (style.style == LockLook.BLOCK) { val r = LockLook.blockArea(k, w, h, d); val one = h * LockLook.part(k); line("10", r.top, one, r.width()); line("24", r.bottom - one, one, r.width()) }
        else { val all = h * (0.45f + 0.225f * k); val gap = 20f * d; val one = (all - gap) / 2f; val top = h * 0.4525f - all / 2f; line("10", top, one); line("24", top + one + gap, one) }
        ink.textScaleX = 1f
    }

    companion object {
        private const val MAX = 3f
        const val LOOKING = 0; const val FRONT = 1; const val HIDES = 2; const val NOBODY = 3; const val FAILED = 4
    }
}
