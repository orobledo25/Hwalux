package com.hwalux.launcher

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RenderNode
import android.graphics.RuntimeShader
import android.graphics.Typeface
import android.view.View
import android.view.animation.AnimationUtils
import kotlin.math.PI
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Al enchufar el teléfono con el reloj a la vista: del borde de abajo, donde va el cable, suben burbujas que se funden en un círculo
 * de cristal, con el líquido a la altura de la carga y el porcentaje dentro. Dura tres segundos y medio y después no cuesta nada.
 * Es una vista aparte, sobre un velo oscuro: mientras el velo lo tapa todo ([covers]), el reloj no se dibuja.
 */
internal class LockCharge(ctx: Context, private val d: Float) : View(ctx) {
    private val body = RuntimeShader(SHAPE + BODY); private val glow = RuntimeShader(SHAPE + GLOW)
    private val bodyPaint = Paint().apply { shader = body }; private val glowPaint = Paint().apply { shader = glow }
    /** El resplandor, a un cuarto de resolución: es difuso y así cuesta dieciséis veces menos. */
    private val haze = RenderNode("resplandor").apply { setUseCompositingLayer(true, null) }
    private val turn = FloatArray(4)
    private fun text(weight: Int, size: Float) = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; textSize = size * d; typeface = Typeface.create(Typeface.DEFAULT, weight, false) }
    private val big = text(300, 62f); private val unit = text(300, 28f); private val small = text(400, 15f).apply { textAlign = Paint.Align.CENTER }
    private var now = Battery.Now(0, false, false, 0, -1L, 0f, 0f, "")
    private var from = 0L
    private var last = 0L
    private val phase = FloatArray(4)
    private val drops = FloatArray(N * 4)

    init { visibility = GONE; importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO }

    /** Se está viendo. */
    val live get() = from != 0L
    /** El velo lo tapa todo: lo de debajo no hace falta dibujarlo. */
    var covers = false
        private set
    /** Lo de debajo vuelve a verse. */
    var bare: () -> Unit = {}

    fun play(n: Battery.Now) {
        now = n
        if (!ValueAnimator.areAnimatorsEnabled()) return
        from = AnimationUtils.currentAnimationTimeMillis(); last = from; covers = false
        alpha = 1f; visibility = VISIBLE; invalidate()
    }
    /** Cambió la carga mientras se ve. */
    fun now(n: Battery.Now) { now = n }
    fun stop() { from = 0L; visibility = GONE; if (covers) { covers = false; bare() } }

    private fun spring(t: Float, response: Float, z: Float): Float {
        if (t <= 0f) return 0f
        val o = 2f * PI.toFloat() / response; val w = o * sqrt(1f - z * z)
        return 1f - exp(-z * o * t) * (cos(w * t) + z * o / w * sin(w * t))
    }
    /** Como un muelle que no rebota. */
    private fun settle(t: Float, response: Float): Float { if (t <= 0f) return 0f; val o = 2f * PI.toFloat() / response; return 1f - exp(-o * t) * (1f + o * t) }

    override fun onDraw(c: Canvas) {
        if (from == 0L) return
        val ms = AnimationUtils.currentAnimationTimeMillis(); val t = (ms - from) / 1000f
        if (t >= LONG) { post { stop() }; return }
        val dt = ((ms - last) / 1000f).coerceIn(0f, 0.05f); last = ms
        for (i in 0..3) phase[i] = (phase[i] + TURN[i] * dt) % (2f * PI.toFloat())
        val w = width.toFloat(); val h = height.toFloat(); val out = ((t - STAY) / (LONG - STAY)).coerceIn(0f, 1f)
        val veil = min(1f, t / 0.28f) * (1f - out * out)
        c.drawColor(((255 * veil).roundToInt() shl 24) or 0x02060B)
        val full = veil >= 0.999f
        if (full != covers) { covers = full; if (!full) bare() }

        val cx = w / 2f; val cy = h * 0.47f; val room = ROUND * d
        val r = room * spring(t - 0.22f, 0.62f, 0.62f) * (1f - 0.12f * out)
        for (i in 0 until N) {
            val j = i * 4; val side = DROPS[j]; val k = DROPS[j + 1]; val wait = DROPS[j + 2] * 0.9f; val each = DROPS[j + 3]
            val s = t - wait - 0.02f; val u = if (s > 0f) (s % each) / each else 0f
            // Las que ya no llegarían antes de que todo se retire no salen.
            if (s <= 0f || s - s % each + wait > STAY - 0.5f) { drops[j] = 0f; drops[j + 1] = 0f; drops[j + 2] = 0f; drops[j + 3] = 1f; continue }
            val q = u * u * (3f - 2f * u) * 0.55f + u * 0.45f; val low = h + 14f * d
            drops[j] = cx + side * 46f * d * sin(PI.toFloat() * min(1f, q * 1.05f)) * (1f - 0.35f * q)
            drops[j + 1] = low + (cy + room * 0.72f - low) * q
            drops[j + 2] = (5f + 10f * k) * d * min(1f, u * 5f) * (1f - max(0f, (u - 0.86f) / 0.14f))
            drops[j + 3] = (16f + 22f * k) * d
        }
        turn[0] = cos(phase[2]); turn[1] = sin(phase[2]); turn[2] = cos(phase[3]); turn[3] = sin(phase[3])
        for (s in arrayOf(glow, body)) {
            s.setFloatUniform("iDp", d); s.setFloatUniform("iShow", min(1f, t / 0.18f) * (1f - out) * sqrt(1f - out))
            s.setFloatUniform("iOrb", cx, cy, max(r, 0.01f), now.level / 100f * settle(t - 0.3f, 1.2f))
            s.setFloatUniform("iPhase", phase[0], phase[1]); s.setFloatUniform("iTurn", turn); s.setFloatUniform("iB", drops)
            s.setFloatUniform("iPort", h + 10f * d, (26f + 5f * sin(t * 5f)) * d * min(1f, t / 0.25f) * (1f - out))
            s.setFloatUniform("iHigh", 0.294f, 0.890f, 0.416f); s.setFloatUniform("iDeep", 0.024f, 0.659f, 0.212f)
        }
        // Más arriba ya no llega ni el resplandor.
        val top = max(0f, cy - (ROUND * 1.12f + 112f) * d)
        haze.setPosition(0, 0, (w / SOFT).toInt() + 1, ((h - top) / SOFT).toInt() + 1)
        haze.beginRecording().let { n -> n.scale(1f / SOFT, 1f / SOFT); n.translate(0f, -top); n.drawRect(0f, top, w + SOFT, h + SOFT, glowPaint) }
        haze.endRecording()
        c.save(); c.translate(0f, top); c.scale(SOFT, SOFT); c.drawRenderNode(haze); c.restore()
        // Lo nítido, solo donde hay algo: el círculo y, debajo, la columna de burbujas.
        val round = max(r, 0f) + 8f * d; val thin = 68f * d; val low = ceil(cy + round); val half = max(round, thin)
        c.drawRect(floor(cx - half), floor(cy - round), ceil(cx + half), low, bodyPaint)
        c.drawRect(floor(cx - thin), low, ceil(cx + thin), h, bodyPaint)

        val a = ((t - 0.45f) / 0.3f).coerceIn(0f, 1f) * (1f - (t - STAY) / 0.3f).coerceIn(0f, 1f)
        if (a > 0f) {
            val n = (now.level * settle(t - 0.3f, 1f)).roundToInt().coerceIn(0, now.level).toString()
            val nw = big.measureText(n); val x = cx - (nw + 3f * d + unit.measureText("%")) / 2f; val y = cy + 22f * d
            big.alpha = (255 * a).toInt(); unit.alpha = big.alpha; small.alpha = (225 * a).toInt()
            c.drawText(n, x, y, big); c.drawText("%", x + nw + 3f * d, y, unit)
            c.drawText(now.text, cx, cy - (ROUND + 34f) * d, small)
        }
        postInvalidateOnAnimation()
    }

    companion object {
        private const val N = 9
        /** Radio del círculo, en dp. */
        private const val ROUND = 92f
        private const val SOFT = 4f
        /** Hasta cuándo se queda y lo que dura todo, en segundos. */
        private const val STAY = 2.9f
        private const val LONG = 3.5f
        private val TURN = floatArrayOf(4.2f, -6f, 2.2f, 1.7f)
        /** Cada burbuja: cuánto se aparta a un lado, tamaño, retraso y cada cuánto sale. */
        private val DROPS = floatArrayOf(
            -0.62f, 0.50f, 0.00f, 1.50f, 0.70f, 0.36f, 0.17f, 1.70f, -0.15f, 0.85f, 0.36f, 1.55f,
            0.35f, 0.28f, 0.52f, 1.80f, -0.85f, 0.42f, 0.70f, 1.60f, 0.10f, 0.60f, 0.86f, 1.50f,
            0.88f, 0.30f, 1.02f, 1.75f, -0.40f, 0.34f, 1.20f, 1.65f, 0.50f, 0.72f, 1.36f, 1.50f,
        )
        /** Ya se vio la entrada del cable que hay puesto. null: aún no se sabe. */
        var seen: Boolean? = null
        fun wanted(ctx: Context) = ctx.getSharedPreferences(HomeSettings.FILE, Context.MODE_PRIVATE).getBoolean("lock_charge", true)

        /** El rayo de «cargando», de [s] de alto. */
        fun bolt(p: Path, x: Float, y: Float, s: Float) = p.apply {
            rewind(); moveTo(x + 0.38f * s, y); lineTo(x, y + 0.56f * s); lineTo(x + 0.27f * s, y + 0.56f * s)
            lineTo(x + 0.19f * s, y + s); lineTo(x + 0.60f * s, y + 0.40f * s); lineTo(x + 0.32f * s, y + 0.40f * s); close()
        }

        /** La forma común: el círculo, las burbujas que se funden con él y la gota del cable. */
        private const val SHAPE = """
uniform float iDp;
uniform float iShow;    // cuánto se ve todo
uniform float4 iOrb;    // centro, radio y nivel del líquido (0 a 1)
uniform float2 iPhase;  // dos olas
uniform float4 iTurn;   // coseno y seno de los dos vaivenes del contorno
uniform float4 iB[9];   // burbujas: sitio, radio y cuánto se pegan
uniform float2 iPort;   // la gota que asoma en el cable: altura y radio
uniform float3 iHigh;
uniform float3 iDeep;

float join(float a, float b, float k) { float h = max(k - abs(a - b), 0.0) / k; return min(a, b) - h * h * k * 0.25; }
float shape(float2 p) {
    float2 v = p - iOrb.xy; float l = length(v); float2 u = v / max(l, 1.0);
    // El seno del doble y del triple del ángulo, sin calcular el ángulo.
    float three = (3.0 - 4.0 * u.y * u.y) * u.y * iTurn.x + (4.0 * u.x * u.x - 3.0) * u.x * iTurn.y;
    float two = 2.0 * u.x * u.y * iTurn.z - (u.x * u.x - u.y * u.y) * iTurn.w;
    float o = l - iOrb.z - (three + 0.7 * two) * 1.3 * iDp;
    for (int i = 0; i < 9; i++) { float4 b = iB[i]; if (b.z > 0.5) o = join(o, length(p - b.xy) - b.z, b.w); }
    return join(o, length((p - float2(iOrb.x, iPort.x)) * float2(0.62, 1.0)) - iPort.y, 26.0 * iDp);
}
"""
        private const val GLOW = """
half4 main(float2 p) {
    float s = max(shape(p), 0.0);
    float g = exp(-s / (20.0 * iDp)) * 0.30 + exp(-s / (70.0 * iDp)) * 0.10;
    float far = clamp(1.0 - s / (110.0 * iDp), 0.0, 1.0); g *= far * far * (3.0 - 2.0 * far) * iShow;
    return half4(half3(min(iHigh * g, float3(g * 0.5))), half(g * 0.5));
}
"""
        private const val BODY = """
half4 main(float2 p) {
    float s = shape(p);
    if (s >= 1.0) return half4(0.0);
    float e = iDp * 0.75;
    // Redondo hacia el borde: de ahí salen el bisel, el brillo y la sombra. Más adentro es plano.
    float edge = clamp(1.0 + s / (17.0 * iDp), 0.0, 1.0);
    float2 n = edge > 0.0 ? float2(shape(p + float2(e, 0.0)) - s, shape(p + float2(0.0, e)) - s) / e : float2(0.0);
    float3 N = normalize(float3(n * edge * edge, 0.25 + sqrt(max(1.0 - edge * edge, 0.0))));
    float2 v = (p - iOrb.xy) / max(iOrb.z, 1.0);
    float in_ = smoothstep(1.06, mix(0.97, 0.80, smoothstep(0.35, 0.9, v.y)), length(v)); // dentro del círculo; abajo, sin costura con la gota
    // El líquido del círculo, a la altura de la carga.
    float f = 1.0 - 2.0 * iOrb.w + (sin(v.x * 3.4 + iPhase.x) * 0.6 + sin(v.x * 6.0 + iPhase.y) * 0.4) * 0.045;
    float wet = smoothstep(-0.012, 0.012, v.y - f);
    float deep = clamp((v.y - f) / 1.6, 0.0, 1.0);
    float3 full = mix(mix(iDeep, iHigh, 0.42), iDeep * 0.62, sqrt(deep));
    float3 air = iDeep * 0.20 + iHigh * 0.05;
    float3 drop = mix(iDeep, iHigh, 0.45 - 0.35 * N.y);
    float3 col = mix(drop, mix(air, full, wet), in_);
    col += iHigh * exp(-abs(v.y - f) * 34.0) * in_ * 0.55;
    // Bisel encendido, más por arriba.
    float rim = smoothstep(0.45, 1.0, edge);
    col += (iHigh * 0.55 + 0.22) * rim * rim * (0.55 - 0.45 * N.y);
    float3 H = normalize(float3(-0.42, -0.72, 1.0));
    float nh = max(dot(N, H), 0.0);
    col += 0.75 * smoothstep(0.965, 0.995, nh) * smoothstep(0.3, 0.7, edge) + 0.10 * pow(nh, 12.0);
    float a = clamp(0.5 - s, 0.0, 1.0) * iShow;
    return half4(half3(clamp(col, 0.0, 1.0) * a), half(a));
}
"""
    }
}
