package com.hwalux.launcher

import android.animation.ValueAnimator
import android.graphics.RenderEffect
import android.graphics.RenderNode
import android.graphics.Shader
import android.view.Choreographer
import android.view.animation.AnimationUtils
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * La hora de cada cuadro de una animación. Sin el dedo en la pantalla (cerrar con Atrás), EMUI adelanta el aviso del cuadro que
 * viene y lo da con la hora del que ya está en pantalla: la animación calculaba la misma posición, ese cuadro se perdía y se
 * veía a 60 en vez de a 120. Si la hora no avanza, es la del cuadro siguiente.
 */
class FrameTime {
    private var real = 0L
    private var used = 0L
    /** Lo que dura un cuadro, o 0 si aún no se sabe. */
    var step = 0L
        private set

    fun reset() { real = 0L; used = 0L; step = 0L }

    fun at(now: Long): Long {
        if (real == 0L) { real = now; used = now; return now }
        val gone = now - real
        if (gone > 1_000_000L) {
            // Lo que dura un cuadro: la menor separación vista.
            if (gone in 4_000_000L..17_500_000L) step = if (step == 0L) gone else minOf(step, gone)
            real = now
        }
        used = if (now > used + 1_000_000L) now else maxOf(used, now + if (step > 0L) step else 8_333_333L)
        return used
    }
}

/**
 * Muelle que continúa el movimiento del dedo: arranca con su velocidad y se asienta sin corte.
 * Usa la solución exacta, así que se ve igual a 60 que a 120 Hz.
 */
class Spring(private val onUpdate: (Float) -> Unit) : Choreographer.FrameCallback {
    var isRunning = false
        private set
    var target = 0f
        private set
    private var from = 0f
    private var v0 = 0f
    private var w = 1f
    private var zeta = 1f
    private var eps = 0.5f
    private var startMs = 0L
    private val clock = FrameTime()
    private var onEnd: (() -> Unit)? = null
    /** Lo deprisa que va: para cambiarle el destino a medio camino sin que se frene. */
    var speed = 0f
        get() = if (isRunning) field else 0f
        private set

    /**
     * [response]: segundos aproximados del movimiento. [damping]: 1 = sin rebote.
     * [velocity]: unidades por segundo. [epsilon]: diferencia que ya no se ve.
     */
    fun start(from: Float, to: Float, velocity: Float, response: Float, damping: Float = 1f, epsilon: Float = 0.5f, onEnd: (() -> Unit)? = null) {
        cancel()
        this.from = from; target = to; eps = epsilon; zeta = damping; this.onEnd = onEnd
        w = (2 * PI / response).toFloat()
        // Sin rebote: limitar el impulso para no pasarse del destino.
        val limit = w * abs(to - from)
        v0 = if (damping >= 1f) velocity.coerceIn(-limit, limit) else velocity
        if (!ValueAnimator.areAnimatorsEnabled() || abs(to - from) < epsilon) { finish(); return }
        isRunning = true; speed = v0; clock.reset()
        startMs = AnimationUtils.currentAnimationTimeMillis()
        Choreographer.getInstance().postFrameCallback(this)
    }

    fun cancel() {
        if (!isRunning) return
        isRunning = false
        Choreographer.getInstance().removeFrameCallback(this)
    }

    private fun finish() {
        isRunning = false
        onUpdate(target)
        val e = onEnd; onEnd = null
        e?.invoke()
    }

    override fun doFrame(frameTimeNanos: Long) {
        if (!isRunning) return
        val t = ((clock.at(frameTimeNanos) / 1_000_000L - startMs).coerceAtLeast(0L)) / 1000f
        val c = from - target
        val x: Float; val envelope: Float
        if (zeta >= 1f) {
            val b = v0 + w * c
            val e = exp(-w * t)
            x = (c + b * t) * e; envelope = (abs(c) + abs(b) * t) * e; speed = (b - w * (c + b * t)) * e
        } else {
            val wd = w * sqrt(1f - zeta * zeta)
            val b = (v0 + zeta * w * c) / wd
            val e = exp(-zeta * w * t)
            x = (c * cos(wd * t) + b * sin(wd * t)) * e; envelope = (abs(c) + abs(b)) * e
            speed = ((b * wd - zeta * w * c) * cos(wd * t) - (c * wd + zeta * w * b) * sin(wd * t)) * e
        }
        if (envelope < eps) { finish(); return }
        Choreographer.getInstance().postFrameCallback(this)
        onUpdate(target + x)
    }
}

/**
 * Reloj de una animación, en segundos a velocidad normal. Si un cuadro llega tarde, el reloj lo
 * espera: la animación sigue desde donde se quedó en vez de saltar hasta donde debería ir.
 * [onFrame] recibe el tiempo y si es el último cuadro.
 */
class Timeline(private val onFrame: (Float, Boolean) -> Unit) : Choreographer.FrameCallback {
    var isRunning = false
        private set
    private var total = 0f
    private var speed = 1f
    private var t = 0f
    private var last = 0L
    private val clock = FrameTime()
    /**
     * Un parón suelto se espera en vez de recuperarlo de un salto. Al abrir una app, la ventana aparecía ya crecida: un zoom de golpe.
     * Dos cuadros largos seguidos no son un parón, es que la pantalla va más lenta: ahí se sigue la hora de verdad.
     */
    var gentle = false
    private var late = false

    /**
     * [scale]: cuánto se alarga la animación (1 = velocidad normal). [ahead]: segundos que ya lleva en su primer cuadro. Siguiendo algo que
     * se estaba moviendo, empezar en cero repetía la última posición: un cuadro parado que se notaba como un tropiezo.
     */
    fun start(seconds: Float, scale: Float, ahead: Float = 0f) {
        cancel()
        total = seconds; speed = scale; t = ahead / scale; last = 0L; late = false
        if (!ValueAnimator.areAnimatorsEnabled()) { onFrame(total, true); return }
        isRunning = true; clock.reset()
        Choreographer.getInstance().postFrameCallback(this)
    }

    fun cancel() {
        if (!isRunning) return
        isRunning = false
        Choreographer.getInstance().removeFrameCallback(this)
    }

    override fun doFrame(frameTimeNanos: Long) {
        if (!isRunning) return
        val now = clock.at(frameTimeNanos)
        if (last != 0L) {
            var gone = (now - last).coerceIn(0L, MAX_STEP)
            if (gentle) {
                val usual = if (clock.step > 0L) clock.step else 8_333_333L
                val long = gone > usual * 3 / 2
                if (long && !late) gone = usual * 5 / 4
                late = long
            }
            t += gone / 1e9f / speed
        }
        last = now
        if (t >= total) { isRunning = false; onFrame(total, true); return }
        Choreographer.getInstance().postFrameCallback(this)
        onFrame(t, false)
    }

    /** Dos cuadros a 60 Hz: un parón más largo se espera, pero con la pantalla lenta (la cámara) no se alarga la animación. */
    private companion object { const val MAX_STEP = 34_000_000L }
}

/**
 * El sistema deja a veces la pantalla a 60 Hz (tras la cámara, al desbloquear) y solo la sube a 120 cuando ve un
 * desplazamiento con impulso, como el de una lista: esta vista hace uno, sin dibujar nada, mientras dura una animación.
 */
class FastRoll(ctx: android.content.Context) : android.view.View(ctx) {
    private val roll = android.widget.OverScroller(ctx)
    override fun computeScroll() { if (roll.computeScrollOffset()) { scrollTo(0, roll.currY); postInvalidateOnAnimation() } }
    fun roll(on: Boolean) {
        if (on) { roll.fling(0, 0, 0, 9000, 0, 0, 0, 200000); postInvalidateOnAnimation() } else roll.forceFinished(true)
    }
}

/** Casi nada, pero no cero: lo transparente del todo no llega a dibujarse. */
const val WARM_ALPHA = 0.006f

object Motion {
    /**
     * Recorrido de 0 a 1 de un muelle a los [t] segundos. [response]: duración aproximada;
     * [damping] < 1 rebota un poco; [velocity]: impulso inicial en recorridos por segundo.
     */
    fun spring(t: Float, response: Float, damping: Float, velocity: Float = 0f): Float {
        val w = (2 * PI / response).toFloat()
        val k = damping * w
        if (damping < 1f) {
            val wd = w * sqrt(1f - damping * damping)
            return 1f - exp(-k * t) * (cos(wd * t) + (k - velocity) / wd * sin(wd * t))
        }
        val s = w * sqrt((damping * damping - 1f).coerceAtLeast(1e-6f))
        val r1 = -k + s; val r2 = -k - s
        val a = (-velocity - r2) / (r1 - r2)
        return 1f - (a * exp(r1 * t) + (1f - a) * exp(r2 * t))
    }

    /** Resistencia elástica: cuanto más se tira más allá del borde, menos avanza. */
    fun rubber(value: Float, min: Float, max: Float, size: Float): Float {
        fun pull(over: Float) = (1f - 1f / (over * 0.55f / size + 1f)) * size
        return when {
            value < min -> min - pull(min - value)
            value > max -> max + pull(value - max)
            else -> value
        }
    }
}

/**
 * Copia desenfocada de otro nodo a un cuarto de resolución (16 veces menos píxeles): permite
 * animar el radio en cada cuadro. Solo se vuelve a grabar cuando cambia el contenido.
 */
class SoftCopy(name: String) {
    private val node = RenderNode(name).apply { setUseCompositingLayer(true, null) }
    private var px = -1f
    private var w = 0
    private var h = 0

    val ready: Boolean get() = node.hasDisplayList()

    fun update(source: RenderNode, width: Int, height: Int, radiusPx: Float, changed: Boolean) {
        val q = Math.round(radiusPx / SCALE * 4f) / 4f
        if (q != px) {
            px = q
            node.setRenderEffect(if (q < 0.25f) null else RenderEffect.createBlurEffect(q, q, Shader.TileMode.CLAMP))
        }
        if (!changed && ready && width == w && height == h) return
        w = width; h = height
        val sw = (w + SCALE - 1) / SCALE; val sh = (h + SCALE - 1) / SCALE
        node.setPosition(0, 0, sw, sh)
        val c = node.beginRecording(sw, sh)
        c.scale(1f / SCALE, 1f / SCALE)
        c.drawRenderNode(source)
        node.endRecording()
    }

    /** Dibuja la copia ampliada al tamaño original. */
    fun draw(c: android.graphics.Canvas, alpha: Float = 1f) {
        node.alpha = alpha
        c.save()
        c.scale(SCALE.toFloat(), SCALE.toFloat())
        c.drawRenderNode(node)
        c.restore()
    }

    /** Otra vez en el mismo cuadro, con la transparencia que ya tiene. */
    fun repeat(c: android.graphics.Canvas) {
        c.save()
        c.scale(SCALE.toFloat(), SCALE.toFloat())
        c.drawRenderNode(node)
        c.restore()
    }

    companion object { const val SCALE = 4 }
}
