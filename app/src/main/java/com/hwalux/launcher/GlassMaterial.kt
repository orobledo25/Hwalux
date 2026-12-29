package com.hwalux.launcher

import android.graphics.RectF
import android.graphics.RenderEffect
import android.graphics.RuntimeShader
import android.graphics.Shader
import kotlin.math.hypot
import kotlin.math.max

/**
 * Envoltorio del shader GLASS: hasta 8 superficies (rectángulos redondeados)
 * por pasada. Genera el RenderEffect (desenfoque nativo + shader) listo para
 * aplicarse a un RenderNode que contiene lo que hay detrás del cristal.
 *
 * [kind]: MANY (hasta 8), ONE (una; más barata), TWO (dos que se funden) o GRID (iguales en cuadrícula, ver [setGrid]).
 */
class GlassMaterial(private val kind: Int = MANY) {
    val shader = RuntimeShader(when (kind) { ONE -> Shaders.GLASS_ONE; TWO -> Shaders.GLASS_TWO; THREE -> Shaders.GLASS_THREE; GRID -> Shaders.GLASS_GRID; else -> Shaders.GLASS })

    var refractPx = 40f
    var bezelPx = 40f
    var tint = 0.18f
    var dim = 0f
    var chroma = 0.10f
    var dark = false
    var mergePx = 0f
    var shadow = 1f
    var glowX = 0f
    var glowY = 0f
    var glowRadius = 100f
    var glowStrength = 0f
    var bulgePx = 0f
    /** Onda que recorre el cristal: centro, radio del anillo, ancho y fuerza. */
    var dropX = 0f
    var dropY = 0f
    var dropR = 0f
    var dropW = 1f
    var dropStrength = 0f

    /** Esquina de la capa en pantalla: la luz y la onda se dan en coordenadas de pantalla. */
    var shiftX = 0f
    var shiftY = 0f

    /** Fase de los destellos del cristal espacial (segundos). */
    var phase = 0f
    /** La capa se dibuja a esta escala de la pantalla: los bordes, que se dan en dp, se ajustan a ella. */
    var scale = 1f

    /** Dónde está en pantalla la capa, para que las estrellas no salten con ella cuando cambia de sitio. */
    var fromX = 0f
    var fromY = 0f

    private val rects = FloatArray(MAX * 4)
    private val radii = FloatArray(MAX)
    private var count = 0

    fun clear() { count = 0 }

    /** Añade una superficie; devuelve false si ya no hay sitio. */
    fun add(r: RectF, radius: Float): Boolean {
        if (count >= (when (kind) { MANY -> MAX; TWO -> 2; THREE -> 3; else -> 1 })) return false
        rects[count * 4] = r.left; rects[count * 4 + 1] = r.top
        rects[count * 4 + 2] = r.right; rects[count * 4 + 3] = r.bottom
        radii[count] = radius
        count++
        return true
    }

    // Cuadrícula: x, y de la celda 0; ancho y alto de celda; columnas, filas; medio ancho y alto; 8 filas de bits.
    private val grid = FloatArray(16)

    /** Superficies iguales de [halfW]×[halfH] centradas en sus celdas. [rows]: un bit por columna ocupada. */
    fun setGrid(left: Float, top: Float, cellW: Float, cellH: Float, cols: Int, halfW: Float, halfH: Float, radius: Float, rows: IntArray) {
        grid[0] = left; grid[1] = top; grid[2] = cellW; grid[3] = cellH
        grid[4] = cols.toFloat(); grid[5] = rows.size.toFloat(); grid[6] = halfW; grid[7] = halfH
        for (i in 0 until 8) grid[8 + i] = if (i < rows.size) rows[i].toFloat() else 0f
        radii[0] = radius; count = 1
    }

    val isEmpty: Boolean get() = count == 0

    private var keyNow = FloatArray(KEY_MAX)
    private var lastKey = FloatArray(KEY_MAX)
    private var lastLen = -1
    private fun same(a: FloatArray, b: FloatArray, n: Int): Boolean { for (i in 0 until n) if (a[i] != b[i]) return false; return true }
    private var lastEffect: RenderEffect? = null
    private var blurCachePx = -1f
    private var blurCache: RenderEffect? = null

    /**
     * Si nada cambió desde el cuadro anterior se reutiliza el mismo efecto: crear uno nuevo
     * obliga al hilo de render a reconstruir todo el filtro (cuadros lentos en EMUI).
     */
    fun effect(blurPx: Float, tiltX: Float, tiltY: Float): RenderEffect {
        val tx = Math.round(tiltX * 200f) / 200f; val ty = Math.round(tiltY * 200f) / 200f
        val bq = Math.round(blurPx * 2f) / 2f
        // Dos claves que se turnan: antes se creaba una nueva en cada cuadro.
        val key = keyNow
        var k = 0
        for (i in 0 until count) { key[k++] = rects[i * 4]; key[k++] = rects[i * 4 + 1]; key[k++] = rects[i * 4 + 2]; key[k++] = rects[i * 4 + 3]; key[k++] = radii[i] }
        key[k++] = mergePx; key[k++] = refractPx; key[k++] = bezelPx; key[k++] = tint; key[k++] = dim; key[k++] = chroma
        key[k++] = if (dark) 1f else 0f; key[k++] = shadow
        // Sin brillo (el sombreador no lo mira por debajo de 0.001) su sitio no cuenta: el buscador, al deslizarse, cambiaba
        // shiftY en cada cuadro y rehacía el efecto entero aunque no tuviera brillo.
        if (glowStrength > 0.001f) { key[k++] = glowX - shiftX; key[k++] = glowY - shiftY; key[k++] = glowRadius }
        else { key[k++] = 0f; key[k++] = 0f; key[k++] = 0f }
        key[k++] = glowStrength; key[k++] = bulgePx; key[k++] = tx; key[k++] = ty; key[k++] = bq; key[k++] = count.toFloat()
        if (dropStrength > 0f) { key[k++] = dropX - shiftX; key[k++] = dropY - shiftY; key[k++] = dropR; key[k++] = dropW; key[k++] = dropStrength }
        else { key[k++] = 0f; key[k++] = 0f; key[k++] = 0f; key[k++] = 0f; key[k++] = 0f }
        key[k++] = if (space) 1f else 0f; key[k++] = if (space) phase else 0f; key[k++] = if (space) fromX else 0f; key[k++] = if (space) fromY else 0f
        if (kind == GRID) for (v in grid) key[k++] = v
        val le = lastEffect
        if (le != null && k == lastLen && same(key, lastKey, k)) return le
        keyNow = lastKey; lastKey = key; lastLen = k
        val e = build(bq, tx, ty)
        lastEffect = e
        return e
    }

    /** Para pintar el cristal directo en un Canvas: [content] es el fondo ya desenfocado. */
    fun paintShader(content: Shader, tiltX: Float, tiltY: Float): Shader {
        setUniforms(tiltX, tiltY)
        shader.setInputShader("content", content)
        return shader
    }

    private fun setUniforms(tiltX: Float, tiltY: Float) {
        // Cada clase solo mira sus superficies: la de una o la cuadrícula, iRect0; la de dos, las dos primeras.
        val used = when (kind) { MANY -> MAX; TWO -> 2; THREE -> 3; else -> 1 }
        for (i in 0 until used) {
            val name = RECT_NAMES[i]
            if (i < count) {
                shader.setFloatUniform(name, rects[i * 4], rects[i * 4 + 1], rects[i * 4 + 2], rects[i * 4 + 3])
            } else {
                shader.setFloatUniform(name, -20000f, -20000f, -19999f, -19999f)
            }
        }
        if (kind == GRID) {
            shader.setFloatUniform("iGrid", grid[0], grid[1], grid[2], grid[3])
            shader.setFloatUniform("iCells", grid[4], grid[5])
            shader.setFloatUniform("iHalf", grid[6], grid[7])
            shader.setFloatUniform("iRowsA", grid[8], grid[9], grid[10], grid[11])
            shader.setFloatUniform("iRowsB", grid[12], grid[13], grid[14], grid[15])
        }
        shader.setFloatUniform("iRadA", r(0), r(1), r(2), r(3))
        shader.setFloatUniform("iRadB", r(4), r(5), r(6), r(7))
        shader.setFloatUniform("iMerge", mergePx)
        shader.setFloatUniform("iRefract", refractPx)
        shader.setFloatUniform("iBezel", max(bezelPx, 1f))
        shader.setFloatUniform("iTint", if (dark) tint * 1.6f else tint)
        shader.setFloatUniform("iChroma", chroma)
        shader.setFloatUniform("iDim", dim)
        shader.setFloatUniform("iDark", if (dark) 1f else 0f)
        shader.setFloatUniform("iShadow", shadow)
        shader.setFloatUniform("iGlow", glowX - shiftX, glowY - shiftY, max(glowRadius, 1f), glowStrength)
        shader.setFloatUniform("iBulge", bulgePx)
        shader.setFloatUniform("iDrop", dropX - shiftX, dropY - shiftY, dropR, dropStrength)
        shader.setFloatUniform("iDropW", max(dropW, 1f))
        shader.setFloatUniform("iSpace", if (space) 1f else 0f, tiltX, tiltY, phase)
        shader.setFloatUniform("iFrom", fromX, fromY)
        shader.setFloatUniform("iDp", DP * scale)
        val lx = -0.55f + tiltX * 1.3f
        val ly = -0.85f - tiltY * 0.9f
        val ll = max(hypot(lx, ly), 0.001f)
        shader.setFloatUniform("iLight", lx / ll, ly / ll)
    }

    private fun build(blurPx: Float, tiltX: Float, tiltY: Float): RenderEffect {
        setUniforms(tiltX, tiltY)
        val glass = RenderEffect.createRuntimeShaderEffect(shader, "content")
        return if (blurPx > 0.5f) {
            if (blurCachePx != blurPx || blurCache == null) {
                blurCache = RenderEffect.createBlurEffect(blurPx, blurPx, Shader.TileMode.CLAMP); blurCachePx = blurPx
            }
            RenderEffect.createChainEffect(glass, blurCache!!)
        } else glass
    }

    private fun r(i: Int) = if (i < count) radii[i] else 0f

    companion object {
        /** Estilo del cristal en toda la app: luminoso o espacial (pref "glass_style"). */
        @Volatile var space = false
        val DP = android.content.res.Resources.getSystem().displayMetrics.density
        const val MAX = 8; const val MANY = 0; const val ONE = 1; const val GRID = 2; const val TWO = 3; const val THREE = 4
        private const val KEY_MAX = MAX * 5 + 26 + 16
        private val RECT_NAMES = Array(MAX) { "iRect$it" }
    }
}
