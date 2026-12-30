package com.hwalux.launcher

import android.content.Context
import android.graphics.RuntimeShader

/**
 * Paletas de la luz inmersiva. Colores propios de Hwalux, pensados con la
 * estética de las interfaces actuales (degradados suaves, tonos vivos en oscuro).
 * Cada color tiene versión clara y oscura: {r,g,b claro, r,g,b oscuro}.
 */
object Palettes {
    class Palette(private val es: String, internal val en: String, val bg: FloatArray, val c: Array<FloatArray>) { val name: String get() = L(es, en) }

    private fun p(es: String, en: String, bg: FloatArray, vararg c: FloatArray) = Palette(es, en, bg, arrayOf(*c))
    private fun f(vararg v: Float) = v

    val all: List<Palette> = listOf(
        p("Aurora", "Aurora", f(0.78f, 0.84f, 0.96f, 0.02f, 0.03f, 0.08f),
            f(0.30f, 0.50f, 1.00f, 0.10f, 0.28f, 0.95f), f(0.68f, 0.45f, 1.00f, 0.42f, 0.16f, 0.85f),
            f(0.25f, 0.85f, 0.85f, 0.00f, 0.50f, 0.58f), f(1.00f, 0.66f, 0.50f, 0.85f, 0.32f, 0.22f),
            f(1.00f, 0.52f, 0.78f, 0.70f, 0.14f, 0.48f)),
        p("Amanecer", "Sunrise", f(0.98f, 0.90f, 0.86f, 0.08f, 0.03f, 0.04f),
            f(1.00f, 0.45f, 0.40f, 0.75f, 0.18f, 0.20f), f(1.00f, 0.70f, 0.40f, 0.80f, 0.38f, 0.10f),
            f(1.00f, 0.86f, 0.50f, 0.70f, 0.52f, 0.12f), f(1.00f, 0.55f, 0.70f, 0.65f, 0.15f, 0.38f),
            f(0.80f, 0.62f, 1.00f, 0.40f, 0.22f, 0.70f)),
        p("Océano", "Ocean", f(0.80f, 0.90f, 0.98f, 0.01f, 0.04f, 0.10f),
            f(0.20f, 0.55f, 1.00f, 0.05f, 0.25f, 0.80f), f(0.30f, 0.85f, 1.00f, 0.00f, 0.45f, 0.70f),
            f(0.45f, 0.45f, 1.00f, 0.18f, 0.16f, 0.65f), f(0.45f, 0.95f, 0.80f, 0.00f, 0.50f, 0.42f),
            f(0.65f, 0.80f, 1.00f, 0.15f, 0.30f, 0.60f)),
        p("Lavanda", "Lavender", f(0.93f, 0.88f, 0.99f, 0.05f, 0.02f, 0.09f),
            f(0.62f, 0.42f, 1.00f, 0.38f, 0.14f, 0.80f), f(1.00f, 0.60f, 0.85f, 0.70f, 0.18f, 0.52f),
            f(0.50f, 0.62f, 1.00f, 0.20f, 0.26f, 0.78f), f(1.00f, 0.78f, 0.70f, 0.70f, 0.35f, 0.30f),
            f(0.80f, 0.50f, 0.95f, 0.50f, 0.10f, 0.60f)),
        p("Bosque", "Forest", f(0.88f, 0.96f, 0.90f, 0.01f, 0.06f, 0.04f),
            f(0.30f, 0.85f, 0.55f, 0.02f, 0.48f, 0.25f), f(0.20f, 0.75f, 0.80f, 0.00f, 0.40f, 0.45f),
            f(0.75f, 0.95f, 0.45f, 0.35f, 0.55f, 0.05f), f(0.55f, 0.85f, 1.00f, 0.10f, 0.35f, 0.55f),
            f(1.00f, 0.92f, 0.55f, 0.55f, 0.45f, 0.10f)),
        p("Atardecer", "Sunset", f(0.98f, 0.86f, 0.90f, 0.04f, 0.02f, 0.08f),
            f(0.95f, 0.35f, 0.70f, 0.60f, 0.08f, 0.45f), f(1.00f, 0.55f, 0.30f, 0.80f, 0.28f, 0.10f),
            f(0.35f, 0.40f, 0.95f, 0.10f, 0.12f, 0.50f), f(0.70f, 0.40f, 1.00f, 0.38f, 0.12f, 0.75f),
            f(1.00f, 0.80f, 0.45f, 0.70f, 0.45f, 0.10f)),
        p("Grafito", "Graphite", f(0.90f, 0.91f, 0.93f, 0.03f, 0.03f, 0.04f),
            f(0.75f, 0.78f, 0.85f, 0.14f, 0.15f, 0.20f), f(0.62f, 0.68f, 0.80f, 0.10f, 0.14f, 0.24f),
            f(0.85f, 0.82f, 0.80f, 0.20f, 0.17f, 0.16f), f(0.70f, 0.75f, 0.95f, 0.12f, 0.16f, 0.35f),
            f(0.95f, 0.95f, 0.97f, 0.25f, 0.26f, 0.30f)),
        // Al final, para no cambiar la que ya tenga elegida cada uno.
        // Todo de la familia del oro: oro, ámbar, oro rosa, champán y cobre.
        p("Dorado", "Gold", f(0.98f, 0.94f, 0.85f, 0.06f, 0.04f, 0.03f),
            f(1.00f, 0.80f, 0.35f, 0.80f, 0.56f, 0.08f), f(1.00f, 0.60f, 0.28f, 0.82f, 0.36f, 0.06f),
            f(1.00f, 0.70f, 0.60f, 0.72f, 0.34f, 0.24f), f(1.00f, 0.90f, 0.62f, 0.66f, 0.52f, 0.20f),
            f(0.92f, 0.56f, 0.30f, 0.58f, 0.28f, 0.08f)),
        // Brasa: rojo y coral con su fuego (ámbar dorado) y la parte fría del fuego (magenta y violeta).
        p("Brasa", "Ember", f(0.98f, 0.88f, 0.86f, 0.08f, 0.02f, 0.03f),
            f(1.00f, 0.32f, 0.32f, 0.74f, 0.05f, 0.10f), f(1.00f, 0.72f, 0.30f, 0.82f, 0.44f, 0.04f),
            f(1.00f, 0.40f, 0.72f, 0.68f, 0.06f, 0.42f), f(0.62f, 0.40f, 1.00f, 0.32f, 0.10f, 0.66f),
            f(1.00f, 0.56f, 0.44f, 0.82f, 0.24f, 0.14f)),
        // Petróleo: la única de tonos medios también en tema claro, para quien ve demasiado luminosas las demás. Lo justo de honda para
        // que el blanco del escritorio destaque sin que los textos oscuros de Ajustes dejen de leerse (los dos, 3:1 o más).
        p("Petróleo", "Petrol", f(0.36f, 0.50f, 0.56f, 0.01f, 0.04f, 0.05f),
            f(0.10f, 0.44f, 0.54f, 0.02f, 0.30f, 0.38f), f(0.24f, 0.36f, 0.56f, 0.08f, 0.16f, 0.42f),
            f(0.24f, 0.58f, 0.52f, 0.02f, 0.40f, 0.34f), f(0.76f, 0.56f, 0.44f, 0.52f, 0.30f, 0.16f),
            f(0.46f, 0.40f, 0.60f, 0.24f, 0.16f, 0.40f)),
        // Estelar: un cielo de noche con aurora. Azul real, luz de hielo y un velo violeta; sin turquesa ni naranja, para no repetir Aurora.
        p("Estelar", "Stellar", f(0.32f, 0.43f, 0.85f, 0.01f, 0.02f, 0.11f),
            f(0.74f, 0.44f, 0.88f, 0.50f, 0.09f, 0.66f), f(0.14f, 0.30f, 0.88f, 0.03f, 0.16f, 0.84f),
            f(0.72f, 0.82f, 1.00f, 0.46f, 0.60f, 0.98f), f(0.22f, 0.24f, 0.74f, 0.08f, 0.07f, 0.46f),
            f(0.18f, 0.42f, 0.94f, 0.02f, 0.24f, 0.92f)),
        // Solar: el dorado blanquecino. En claro, arena y marfil con los nombres en tinta oscura; en oscuro, un sol pálido sobre la noche,
        // que con más oro no se distinguía de Dorado.
        p("Solar", "Solar", f(0.94f, 0.89f, 0.80f, 0.03f, 0.035f, 0.055f),
            f(1.00f, 0.84f, 0.54f, 0.82f, 0.70f, 0.44f), f(1.00f, 0.95f, 0.84f, 0.62f, 0.55f, 0.42f),
            f(0.95f, 0.77f, 0.50f, 0.10f, 0.11f, 0.16f), f(0.98f, 0.90f, 0.72f, 0.34f, 0.24f, 0.12f),
            f(0.92f, 0.80f, 0.68f, 0.08f, 0.09f, 0.13f)),
        // Magma: roca al rojo y lava. Solo rojos y naranjas, sin el magenta ni el violeta de Brasa, y honda también en claro.
        p("Magma", "Magma", f(0.90f, 0.36f, 0.27f, 0.05f, 0.012f, 0.012f),
            f(0.80f, 0.13f, 0.11f, 0.74f, 0.05f, 0.03f), f(1.00f, 0.48f, 0.17f, 0.94f, 0.30f, 0.02f),
            f(0.72f, 0.12f, 0.14f, 0.36f, 0.02f, 0.04f), f(1.00f, 0.66f, 0.28f, 0.98f, 0.56f, 0.10f),
            f(0.95f, 0.28f, 0.16f, 0.62f, 0.10f, 0.03f)),
        // Esmeralda: verde de joya con un reflejo de oro. Honda, para no repetir el verde claro de Bosque.
        p("Esmeralda", "Emerald", f(0.14f, 0.46f, 0.36f, 0.005f, 0.045f, 0.035f),
            f(0.10f, 0.54f, 0.39f, 0.00f, 0.36f, 0.22f), f(0.08f, 0.41f, 0.37f, 0.00f, 0.17f, 0.15f),
            f(0.36f, 0.74f, 0.52f, 0.14f, 0.60f, 0.38f), f(0.86f, 0.74f, 0.42f, 0.62f, 0.48f, 0.16f),
            f(0.10f, 0.45f, 0.43f, 0.01f, 0.25f, 0.24f)),
        // Bronce: cacao, cuero y champán. Tonos medios también en claro, sin el rojo de Magma ni la luz de Solar.
        p("Bronce", "Bronze", f(0.54f, 0.40f, 0.32f, 0.045f, 0.028f, 0.02f),
            f(0.52f, 0.34f, 0.25f, 0.27f, 0.14f, 0.08f), f(0.74f, 0.54f, 0.40f, 0.52f, 0.33f, 0.20f),
            f(0.45f, 0.31f, 0.26f, 0.13f, 0.07f, 0.05f), f(0.86f, 0.72f, 0.58f, 0.62f, 0.46f, 0.32f),
            f(0.60f, 0.37f, 0.28f, 0.36f, 0.18f, 0.12f)),
    )

    /**
     * El orden en que se enseñan: cada una junto a las que más se le parecen, medido con las dos versiones de cada color. Lo que se
     * guarda es el puesto en [all], que no cambia: nadie pierde la que tiene puesta.
     */
    val shown: List<Int> by lazy {
        val order = listOf("Stellar", "Ocean", "Aurora", "Lavender", "Sunset", "Ember", "Magma", "Bronze", "Solar", "Graphite", "Forest", "Emerald", "Petrol")
        val at = all.indices.associateBy { all[it].en }
        // Una paleta nueva que falte en la lista sale al final, en vez de no salir.
        val known = order.mapNotNull { at[it] }
        known + (all.indices - known.toSet() - RETIRED.keys)
    }

    /**
     * Retiradas por parecerse demasiado a otra: Amanecer a Brasa y Dorado a Solar. Siguen en [all] para no mover el puesto de las demás, y
     * quien las tuviera pasa a su pareja.
     */
    private val RETIRED = mapOf(1 to 8, 7 to 11)

    /** Claridad media de la paleta [i] en tema claro (0..1), con la intensidad elegida. */
    fun lightness(i: Int): Float {
        val c = colors(i, false, level)
        fun l(k: Int) = 0.2126f * c[k] + 0.7152f * c[k + 1] + 0.0722f * c[k + 2]
        var sum = 0f
        for (k in 1..5) sum += l(k * 3)
        return l(0) * 0.3f + sum / 5 * 0.7f
    }

    const val MAX_LEVEL = 150

    /** Intensidad de la luz: 0 deja solo el color de fondo, 1 es la paleta tal cual, 1,5 la aviva. */
    @Volatile var level = 1f
        private set

    fun levelPct(ctx: Context): Int = prefs(ctx).getInt("light_level", 100).coerceIn(0, MAX_LEVEL)

    fun setLevelPct(ctx: Context, pct: Int) {
        prefs(ctx).edit().putInt("light_level", pct).apply()
        level = pct.coerceIn(0, MAX_LEVEL) / 100f
    }

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("hwalux_wallpaper", Context.MODE_PRIVATE)

    /** Paleta elegida. Todo el que pinta la luz pasa por aquí antes: de paso carga la intensidad. */
    fun index(ctx: Context): Int {
        level = levelPct(ctx) / 100f
        return prefs(ctx).getInt("palette", 0).coerceIn(0, all.size - 1).let { RETIRED[it] ?: it }
    }

    /** Fondo y las 5 manchas (r, g, b seguidos), más cerca o más lejos del fondo según [lvl]. */
    fun colors(idx: Int, dark: Boolean, lvl: Float): FloatArray {
        val pal = all[idx.coerceIn(0, all.size - 1)]
        val o = if (dark) 3 else 0
        val out = FloatArray(18)
        for (k in 0 until 3) {
            val bg = pal.bg[o + k]
            out[k] = bg
            for (i in 0 until 5) out[3 + i * 3 + k] = (bg + (pal.c[i][o + k] - bg) * lvl).coerceIn(0f, 1f)
        }
        return out
    }

    fun setIndex(ctx: Context, i: Int) =
        prefs(ctx).edit().putInt("palette", i).apply()

    /**
     * Dos tonos para controles activos del panel, partículas y grabación. Por defecto usa el azul EMUI;
     * si la persona activa «Usar color de la luz en el panel», extrae los dos tonos principales de su paleta
     * ajustando la luminosidad para que los iconos blancos conserven contraste incluso en Solar o Grafito.
     */
    fun panelColors(ctx: Context): IntArray {
        if (!Shade.lightTint(ctx)) return intArrayOf(0xFF0A59F7.toInt(), 0xFF2470FF.toInt())
        val pal = all[index(ctx).coerceIn(0, all.size - 1)]
        fun fit(c: FloatArray): Int {
            var r = c[0] * 0.72f + c[3] * 0.28f
            var g = c[1] * 0.72f + c[4] * 0.28f
            var b = c[2] * 0.72f + c[5] * 0.28f
            val lum = 0.2126f * r + 0.7152f * g + 0.0722f * b
            if (lum > 0.45f) {
                val k = 0.45f / lum
                r *= k; g *= k; b *= k
            } else if (lum < 0.19f) {
                val k = ((0.19f - lum) / (1f - lum)).coerceIn(0f, 0.55f)
                r += (1f - r) * k; g += (1f - g) * k; b += (1f - b) * k
            }
            return android.graphics.Color.rgb((r.coerceIn(0f, 1f) * 255f + 0.5f).toInt(),
                (g.coerceIn(0f, 1f) * 255f + 0.5f).toInt(), (b.coerceIn(0f, 1f) * 255f + 0.5f).toInt())
        }
        return intArrayOf(fit(pal.c[0]), fit(pal.c[1]))
    }

    /** Aclara un color hacia blanco en proporción [k] (0..1), útil para halos y partículas sobre fondo oscuro. */
    fun lighten(color: Int, k: Float): Int {
        val t = k.coerceIn(0f, 1f)
        fun ch(shift: Int): Int { val v = color ushr shift and 255; return (v + (255 - v) * t + 0.5f).toInt().coerceIn(0, 255) }
        return android.graphics.Color.rgb(ch(16), ch(8), ch(0))
    }

    fun apply(shader: RuntimeShader, idx: Int, dark: Boolean, lvl: Float = level) {
        val c = colors(idx, dark, lvl)
        shader.setFloatUniform("iLevel", lvl)
        for (i in NAMES.indices) shader.setFloatUniform(NAMES[i], c[i * 3], c[i * 3 + 1], c[i * 3 + 2])
    }

    private val NAMES = arrayOf("iBg", "iC1", "iC2", "iC3", "iC4", "iC5")
}
