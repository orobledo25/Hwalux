package com.hwalux.launcher

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.BlendMode
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Mesh
import android.graphics.MeshSpecification
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.annotation.TargetApi
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

/**
 * «Borrar todo»: las tarjetas se deshacen en polvo de sus propios colores, que gira como una galaxia ladeada (las de
 * dentro, más deprisa) y se abre mientras se apaga. Antes se juntaba en una columna estrecha que subía recta.
 * El polvo lo mueve entero la tarjeta gráfica ([VERTEX]): así caben decenas de miles de motas finas y redondas, y en cada cuadro solo
 * se le da la hora. Con la malla de siempre, calculada aquí, no cabían tantas y se veían los cuadraditos.
 * [image]: las tarjetas ya dibujadas, que ocupan [area]; [cards]: dónde está cada una; [w]: ancho de la pantalla.
 */
@TargetApi(34)
internal class Whirl(image: Bitmap, area: RectF, cards: List<RectF>, w: Float, private val d: Float) {
    private val cell = max(1.2f * d, sqrt(cards.sumOf { (it.width() * it.height()).toDouble() }.toFloat() / MAX))
    private val mid = w / 2f; private val wide = w * 0.52f
    private val heart = area.centerY()
    private val dust = ArrayList<Mesh>()
    private val paint = Paint().apply { shader = BitmapShader(image, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply { filterMode = BitmapShader.FILTER_MODE_LINEAR } }

    // Las pocas que brillan se calculan aquí: motas de luz, y las primeras son estrellas con su estela.
    private val hx = FloatArray(SPARKS); private val hy = FloatArray(SPARKS)
    private val born = FloatArray(SPARKS); private val life = FloatArray(SPARKS)
    private val turn = FloatArray(SPARKS); private val near = FloatArray(SPARKS); private val pull = FloatArray(SPARKS); private val flare = FloatArray(SPARKS); private val sway = FloatArray(SPARKS); private val rise = FloatArray(SPARKS)
    private val spark = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; strokeCap = Paint.Cap.ROUND; blendMode = BlendMode.PLUS }
    private val pts = Array(LEVELS) { FloatArray(SPARKS * 2) }
    private val used = IntArray(LEVELS)
    private val tails = Array(LEVELS) { FloatArray(STARS * TAIL * 2) }
    private val trail = IntArray(LEVELS)
    private var began = 0L

    /** Cuándo empieza a soltarse lo que está en [u] (0 a 1, a lo ancho) de la tarjeta [k]. Una se deshace por la izquierda y la siguiente por la derecha. */
    private fun starts(k: Int, u: Float) = 0.035f * min(k, 5) + 0.22f * (if (k % 2 == 0) u else 1f - u)

    init {
        // Cada mota son cuatro esquinas de seis números: su sitio, la esquina, cuándo sale y su número.
        val v = FloatArray(BATCH * 24); var n = 0; var id = 0
        val bounds = RectF(-w, area.top - 900f * d, w * 2f, area.bottom + 200f * d)
        val spec = MeshSpecification.make(
            arrayOf(MeshSpecification.Attribute(MeshSpecification.TYPE_FLOAT2, 0, "home"), MeshSpecification.Attribute(MeshSpecification.TYPE_FLOAT4, 8, "more")), 24,
            arrayOf(MeshSpecification.Varying(MeshSpecification.TYPE_FLOAT2, "position"), MeshSpecification.Varying(MeshSpecification.TYPE_FLOAT2, "tex"), MeshSpecification.Varying(MeshSpecification.TYPE_FLOAT3, "spot")),
            VERTEX, FRAGMENT)
        fun flush() {
            if (n == 0) return
            val vb = ByteBuffer.allocateDirect(n * 96).order(ByteOrder.nativeOrder()); vb.asFloatBuffer().put(v, 0, n * 24)
            val ix = ShortArray(n * 6)
            for (i in 0 until n) { val a = i * 4; val o = i * 6
                ix[o] = a.toShort(); ix[o + 1] = (a + 1).toShort(); ix[o + 2] = (a + 2).toShort(); ix[o + 3] = a.toShort(); ix[o + 4] = (a + 2).toShort(); ix[o + 5] = (a + 3).toShort() }
            val ib = ByteBuffer.allocateDirect(n * 12).order(ByteOrder.nativeOrder()).asShortBuffer(); ib.put(ix); ib.rewind()
            dust.add(Mesh(spec, Mesh.TRIANGLES, vb, n * 4, ib, bounds).apply {
                setFloatUniform("size", cell, d); setFloatUniform("axis", mid, wide, heart)
                setFloatUniform("area", area.left, area.top, image.width / area.width(), image.height / area.height())
            })
            n = 0
        }
        cards.forEachIndexed { k, r ->
            val nx = max(1, (r.width() / cell).toInt()); val ny = max(1, (r.height() / cell).toInt()); val cw = r.width() / nx; val ch = r.height() / ny
            for (y in 0 until ny) for (x in 0 until nx) {
                val px = r.left + (x + 0.5f) * cw; val py = r.top + (y + 0.5f) * ch; val s = starts(k, (x + 0.5f) / nx); id++
                for (q in 0..3) { val o = n * 24 + q * 6; v[o] = px; v[o + 1] = py; v[o + 2] = if (q == 1 || q == 2) 1f else -1f; v[o + 3] = if (q >= 2) 1f else -1f; v[o + 4] = s; v[o + 5] = (id % 4096).toFloat() }
                if (++n == BATCH) flush()
            }
        }
        flush()
        val rnd = Random(id + area.top.toInt())
        for (i in 0 until SPARKS) {
            val k = rnd.nextInt(cards.size); val r = cards[k]; val u = rnd.nextFloat()
            hx[i] = r.left + u * r.width(); hy[i] = r.top + rnd.nextFloat() * r.height()
            born[i] = starts(k, u) + 0.10f * rnd.nextFloat(); life[i] = 0.74f + 0.24f * rnd.nextFloat()
            turn[i] = asin(((hx[i] - mid) / wide).coerceIn(-1f, 1f)); near[i] = rnd.nextFloat(); pull[i] = 0.66f + 0.24f * rnd.nextFloat(); flare[i] = rnd.nextFloat()
            sway[i] = rnd.nextFloat() * 2f * PI.toFloat(); rise[i] = (14f + 50f * rnd.nextFloat()) * d
        }
    }

    /** Segundos desde que empezó, según el último cuadro. */
    var age = 0f
        private set

    private var px = 0f; private var py = 0f
    /** Dónde está la mota de luz [i] cuando lleva [q] de su vida, de 0 a 1. El mismo camino que hace el polvo en [VERTEX]. */
    private fun path(i: Int, q: Float) {
        val s = q * q * (3f - 2f * q); val n = ease(q / 0.62f); val f = ease((q - 0.42f) / 0.58f)
        val angle = turn[i] + (2.9f + 3.3f * near[i]) * s
        val r = wide * (1f - (0.30f + 0.56f * near[i]) * n + (0.10f + 0.26f * flare[i]) * f) * (1f - 0.16f * flare[i] * n)
        val x = r * sin(angle)
        px = mid + x + 12f * d * q * sin(sway[i] + 4f * q) + 14f * d * f
        py = hy[i] + (heart - hy[i]) * pull[i] * s + (0.44f * r * cos(angle) - 0.24f * x) * s - rise[i] * s + 8f * d * q * cos(sway[i] * 2f + 3f * q)
    }

    private fun ease(x: Float): Float { val k = x.coerceIn(0f, 1f); return k * k * (3f - 2f * k) }

    /** Devuelve si aún queda algo. */
    fun draw(c: Canvas, clock: Long): Boolean {
        if (began == 0L) began = clock
        val t = (clock - began) / 1000f; age = t
        if (t > SPAN) return false
        for (m in dust) { m.setFloatUniform("t", t); c.drawMesh(m, BlendMode.MODULATE, paint) }
        used.fill(0)
        for (i in STARS until SPARKS) {
            val q = (t - born[i]) / life[i]; if (q <= 0f || q >= 1f) continue
            val a = sin(PI.toFloat() * min(q * 1.25f, 1f)); val l = (a * LEVELS).toInt().coerceIn(0, LEVELS - 1)
            path(i, q); pts[l][used[l]] = px; pts[l][used[l] + 1] = py; used[l] += 2
        }
        for (l in 0 until LEVELS) if (used[l] > 0) {
            spark.alpha = (190f * (l + 0.6f) / LEVELS).toInt(); spark.strokeWidth = (0.8f + 0.6f * l / LEVELS) * d
            c.drawPoints(pts[l], 0, used[l], spark)
        }
        stars(c, t)
        return true
    }

    /** La estela: unas cuantas son estrellas que parpadean, y cada una va dejando por donde pasó puntos de luz que se apagan poco a poco. */
    private fun stars(c: Canvas, t: Float) {
        trail.fill(0)
        for (i in 0 until STARS) {
            val q = (t - born[i]) / (life[i] * 1.12f)
            if (q <= 0.02f || q >= 1.25f) continue
            for (j in 1..TAIL) {
                val b = q - 0.034f * j; if (b <= 0f || b >= 1f) continue
                val a = (1f - j / (TAIL + 1f)) * min((1.25f - q) / 0.45f, 1f) * (0.65f + 0.35f * sin(sway[i] * 7f + j))
                if (a <= 0.03f) continue
                path(i, b); val l = (a * LEVELS).toInt().coerceIn(0, LEVELS - 1); val p = tails[l]
                p[trail[l]] = px; p[trail[l] + 1] = py + 26f * d * (q - b) * (q - b); trail[l] += 2
            }
            if (q >= 1f) continue
            val a = sin(PI.toFloat() * min(q * 1.15f, 1f)) * (0.55f + 0.45f * sin(sway[i] + 22f * q))
            if (a <= 0.05f) continue
            path(i, q); val len = (1.6f + (if (i % 5 == 0) 5.2f else 2.8f) * a) * d
            spark.color = if (i % 3 == 0) 0xFFCBD6FF.toInt() else Color.WHITE
            spark.alpha = (60 * a).toInt(); c.drawCircle(px, py, len * 0.55f, spark)
            spark.alpha = (235 * a).toInt(); spark.strokeWidth = 0.85f * d
            c.drawLine(px - len, py, px + len, py, spark); c.drawLine(px, py - len, px, py + len, spark)
        }
        for (l in 0 until LEVELS) if (trail[l] > 0) {
            spark.color = if (l < LEVELS / 2) 0xFFB9C6FF.toInt() else Color.WHITE
            spark.alpha = (200f * (l + 0.5f) / LEVELS).toInt(); spark.strokeWidth = (0.9f + 1.1f * l / LEVELS) * d
            c.drawPoints(tails[l], 0, trail[l], spark)
        }
        spark.color = Color.WHITE
    }

    companion object {
        /** Motas como mucho, y las que caben en cada malla (sus índices no pasan de 65535, a cuatro por mota). */
        const val MAX = 46000f
        const val BATCH = 16000
        const val SPARKS = 420; const val LEVELS = 5; const val STARS = 84; const val TAIL = 9
        const val SPAN = 1.62f
        /** Cuando ya casi todo es polvo: la lista se da por vacía y el panel puede irse. */
        const val LOOSE = 1.02f

        private const val VERTEX = """
            uniform float t;
            uniform float2 size;
            uniform float3 axis;
            uniform float4 area;
            float rnd(float2 p, float s) { return fract(sin(dot(p, float2(12.9898, 4.1414)) + s * 7.77) * 4375.5453); }
            Varyings main(const in Attributes a) {
                Varyings v;
                float cell = size.x; float d = size.y;
                float2 seed = float2(a.more.w * 0.37, fract(a.home.y * 0.0137) * 9.0 + fract(a.home.x * 0.0171) * 5.0);
                float q = clamp((t - a.more.z - 0.10 * rnd(seed, 1.0)) / (0.74 + 0.24 * rnd(seed, 2.0)), 0.0, 1.0);
                float sway = 6.2832 * rnd(seed, 3.0);
                float2 p = a.home; float k = 1.0;
                if (q > 0.0) {
                    float s = q * q * (3.0 - 2.0 * q); float n = smoothstep(0.0, 0.62, q); float f = smoothstep(0.42, 1.0, q);
                    float near = rnd(seed, 4.0); float flare = rnd(seed, 8.0);
                    float ang = asin(clamp((a.home.x - axis.x) / axis.y, -1.0, 1.0)) + (2.9 + 3.3 * near) * s;
                    float r = axis.y * (1.0 - (0.30 + 0.56 * near) * n + (0.10 + 0.26 * flare) * f) * (1.0 - 0.16 * flare * n);
                    float x = r * sin(ang);
                    float off = min(q * 5.0, 1.0) * d * 4.2;
                    p.x = axis.x + x + off * sin(sway * 3.0) + 12.0 * d * q * sin(sway + 4.0 * q) + 14.0 * d * f;
                    p.y = a.home.y + (axis.z - a.home.y) * (0.66 + 0.24 * rnd(seed, 7.0)) * s + (0.44 * r * cos(ang) - 0.24 * x) * s
                        + off * cos(sway * 5.0) - (14.0 + 50.0 * rnd(seed, 5.0)) * d * s + 8.0 * d * q * cos(sway * 2.0 + 3.0 * q);
                    k = (1.0 - 0.30 * min(q * 6.0, 1.0)) * (1.0 - q * q * q) * (0.86 + 0.22 * cos(ang)) * (0.75 + 0.5 * rnd(seed, 6.0));
                }
                float2 edge = a.more.xy * cell * 0.52;
                v.position = p + edge * k;
                v.tex = (a.home + edge - area.xy) * area.zw;
                v.spot = float3(a.more.xy, min(q * 14.0, 1.0));
                return v;
            }"""
        /** Entera mientras forma parte de la tarjeta; redonda en cuanto se suelta. */
        private const val FRAGMENT = """
            float2 main(const in Varyings v, out half4 color) {
                float m = mix(1.0, 1.0 - smoothstep(0.62, 1.0, length(v.spot.xy)), v.spot.z);
                color = half4(half(m));
                return v.tex;
            }"""
    }
}
