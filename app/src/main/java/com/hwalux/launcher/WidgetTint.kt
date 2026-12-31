package com.hwalux.launcher

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/**
 * El color de las tarjetas propias que llevan uno (relojes, calendario, mapa y batería): una pareja para los degradados y un tono para
 * las letras, de día y de noche. Sale del fondo del escritorio o de una de las paletas. Lo que tiene color propio no cambia: el cielo
 * del clima, la carátula de la música, el papel de las notas ni el verde y el rojo de la batería.
 */
object WidgetTint {
    /** [a] y [b], el degradado; [ink], las letras sobre la tarjeta. */
    class Tone(val a: Int, val b: Int, val ink: Int)
    class Pair(val day: Tone, val night: Tone)

    const val KEY = "widget_tint"
    private const val PHOTO = "widget_tint_photo"

    private val HWALUX = Pair(Tone(0xFF4F8BFF.toInt(), 0xFF6B45F5.toInt(), 0xFF4A55E8.toInt()), Tone(0xFF7FB0FF.toInt(), 0xFF9A7CFF.toInt(), 0xFF97A0FF.toInt()))
    private val GRAPHITE = make(222f, 0.16f, 232f, 0.20f)
    val NAMES get() = listOf(L("Del fondo", "Wallpaper"), "Hwalux", L("Océano", "Ocean"), L("Bosque", "Forest"), L("Lavanda", "Lavender"), L("Atardecer", "Sunset"), L("Dorado", "Gold"), L("Grafito", "Graphite"))
    private val SET = listOf(HWALUX, HWALUX, make(202f, 0.86f, 178f, 0.80f), make(158f, 0.66f, 186f, 0.70f), make(268f, 0.80f, 312f, 0.62f), make(26f, 0.90f, 326f, 0.66f), make(41f, 0.82f, 24f, 0.78f), GRAPHITE)

    @Volatile var now = HWALUX; private set
    /** El de los menús: el color que más se ve en el fondo, que no siempre es el primero de la paleta. */
    @Volatile private var lead = HWALUX
    /** Sube cuando cambia: cada tarjeta se rehace al notarlo. */
    @Volatile var rev = 0; private set
    private var key = ""

    private fun prefs(ctx: Context) = ctx.getSharedPreferences(HomeSettings.FILE, Context.MODE_PRIVATE)
    fun index(ctx: Context) = prefs(ctx).getInt(KEY, 0).coerceIn(0, SET.size - 1)

    /** El líquido de la batería: con una paleta rojiza parecería que se acaba, así que ahí se queda el de siempre. */
    val liquid: Tone get() = if (reddish) HWALUX.day else now.day
    private val reddish: Boolean get() = red(now)
    private fun red(p: Pair): Boolean { val h = FloatArray(3); Color.colorToHSV(p.day.a, h); return h[1] > 0.3f && (h[0] < 17f || h[0] > 338f) }

    /** El de los menús del escritorio y la luz de lo elegido. Nunca rojo: ahí parecería un aviso. */
    fun menu(dark: Boolean): Int = (if (red(lead)) HWALUX else lead).let { if (dark) it.night.ink else it.day.ink }

    /** Vuelve a mirar el ajuste y el fondo. */
    fun sync(ctx: Context) {
        val i = index(ctx); val photo = Wallpaper.mode(ctx) == Wallpaper.MODE_PHOTO
        val k = if (i > 0) "$i" else if (photo) "f" + prefs(ctx).getString(PHOTO, "") else "p${Palettes.index(ctx)}"
        if (k == key) return
        key = k; now = of(ctx, i); lead = if (i > 0 || photo) now else lead(Palettes.index(ctx)); rev++
    }

    private fun of(ctx: Context, i: Int): Pair = when {
        i > 0 -> SET[i]
        Wallpaper.mode(ctx) == Wallpaper.MODE_PHOTO -> prefs(ctx).getString(PHOTO, null)?.split(',')?.mapNotNull { it.toFloatOrNull() }?.takeIf { it.size == 3 }
            ?.let { if (it[2] < 0.12f) GRAPHITE else make(it[0], it[2], it[1], it[2]) } ?: HWALUX
        else -> light(Palettes.index(ctx))
    }

    /** Los dos primeros colores de la luz; la de siempre lleva los de la marca. */
    private fun light(i: Int): Pair {
        if (i == 0) return HWALUX
        val c = Palettes.all[i].c; val h = FloatArray(3); val g = FloatArray(3)
        Color.colorToHSV(Color.rgb(c[0][0], c[0][1], c[0][2]), h); Color.colorToHSV(Color.rgb(c[1][0], c[1][1], c[1][2]), g)
        return if (h[1] < 0.2f) GRAPHITE else make(h[0], h[1].coerceIn(0.45f, 0.85f), g[0], g[1].coerceIn(0.45f, 0.85f))
    }

    /**
     * De los dos primeros, el que se parece al fondo de la paleta. Estelar es azul con un velo violeta, y el violeta va primero: los menús
     * salían morados encima de un escritorio azul. En las demás coincide con el primero.
     */
    private fun lead(i: Int): Pair {
        if (i == 0) return HWALUX
        val p = Palettes.all[i]; val h = FloatArray(3)
        fun hue(v: FloatArray): Float { Color.colorToHSV(Color.rgb(v[0], v[1], v[2]), h); return h[0] }
        fun apart(a: Float, b: Float) = abs((a - b + 540f) % 360f - 180f)
        val bg = hue(p.bg); val one = hue(p.c[0]); val grey = h[1] < 0.2f; val two = hue(p.c[1]); val sat = h[1]
        return if (grey || apart(two, bg) >= apart(one, bg)) light(i) else make(two, sat.coerceIn(0.45f, 0.70f), one, 0.45f)
    }

    /** Los dos tonos que más pesan en la foto, contando más los vivos. Se guardan: al arrancar, las tarjetas llegan antes que la foto. */
    fun photo(ctx: Context, b: Bitmap?) {
        if (b != null) try {
            val s = Bitmap.createScaledBitmap(b, 20, 40, true); val bins = FloatArray(24); val h = FloatArray(3); var vivid = 0f
            for (y in 0 until s.height) for (x in 0 until s.width) {
                Color.colorToHSV(s.getPixel(x, y), h)
                if (h[1] > 0.16f && h[2] > 0.14f) { val w = h[1] * h[2]; bins[(h[0] / 15f).toInt().coerceIn(0, 23)] += w; vivid += w }
            }
            // Con los vecinos: un verde repartido en dos tramos pesa como uno solo.
            val soft = FloatArray(24) { bins[it] + 0.5f * (bins[(it + 1) % 24] + bins[(it + 23) % 24]) }
            fun apart(i: Int, j: Int) = abs(i - j).let { min(it, 24 - it) }
            val one = soft.indices.maxByOrNull { soft[it] } ?: 0
            val two = soft.indices.filter { apart(it, one) in 2..6 }.maxByOrNull { soft[it] }?.takeIf { soft[it] > soft[one] * 0.3f }
            val a = one * 15f + 7.5f; val c = two?.let { it * 15f + 7.5f } ?: ((a + 24f) % 360f)
            val sat = (vivid / (s.width * s.height) * 2.6f).let { if (it < 0.10f) 0f else it.coerceIn(0.42f, 0.80f) }
            val t = "$a,$c,$sat"
            if (prefs(ctx).getString(PHOTO, null) != t) prefs(ctx).edit().putString(PHOTO, t).apply()
        } catch (_: Throwable) { }
        sync(ctx)
    }

    // ---------------- Colores ----------------

    private fun make(h1: Float, s1: Float, h2: Float, s2: Float): Pair {
        val mid = h1 + (((h2 - h1 + 540f) % 360f) - 180f) * 0.12f
        return Pair(
            // Encima va letra blanca (la banda del calendario): el claro no pasa de ahí.
            Tone(fit(h1, s1, 0.62f, Color.WHITE, 3.1f, false), fit(h2, s2, 0.54f, Color.WHITE, 4.2f, false), fit(mid, s1, 0.50f, Color.WHITE, 4.8f, false)),
            Tone(fit(h1, s1 * 0.95f, 0.70f, NIGHT, 6.5f, true), fit(h2, s2 * 0.95f, 0.66f, NIGHT, 5f, true), fit(mid, s1 * 0.95f, 0.72f, NIGHT, 7f, true)))
    }
    private const val NIGHT = 0xFF1B1D28.toInt()

    /** El tono, más oscuro (o más claro, con [up]) hasta que se lea sobre [on]. */
    private fun fit(h: Float, s: Float, l0: Float, on: Int, need: Float, up: Boolean): Int {
        var l = l0; var c = hsl(h, s, l)
        while (contrast(c, on) < need && l in 0.08f..0.94f) { l += if (up) 0.01f else -0.01f; c = hsl(h, s, l) }
        return c
    }
    private fun hsl(h: Float, s: Float, l: Float): Int {
        val hh = (h % 360f + 360f) % 360f; val a = s * min(l, 1f - l)
        fun f(n: Float): Float { val k = (n + hh / 30f) % 12f; return l - a * max(-1f, min(min(k - 3f, 9f - k), 1f)) }
        return Color.rgb(f(0f), f(8f), f(4f))
    }
    private fun lum(c: Int): Float {
        fun g(v: Int): Float { val x = v / 255f; return if (x <= 0.03928f) x / 12.92f else ((x + 0.055f) / 1.055f).pow(2.4f) }
        return 0.2126f * g(Color.red(c)) + 0.7152f * g(Color.green(c)) + 0.0722f * g(Color.blue(c))
    }
    private fun contrast(a: Int, b: Int): Float { val x = lum(a); val y = lum(b); return (max(x, y) + 0.05f) / (min(x, y) + 0.05f) }

    fun blend(from: Int, to: Int, k: Float): Int {
        fun m(a: Int, b: Int) = (a + (b - a) * k).toInt()
        return Color.rgb(m(Color.red(from), Color.red(to)), m(Color.green(from), Color.green(to)), m(Color.blue(from), Color.blue(to)))
    }

    // ---------------- Elegirla ----------------

    /** Las que llevan color: en su menú sale «Color». */
    val WEARERS = setOf(CalendarWidget::class.java.name, BatteryWidget::class.java.name, DialWidget::class.java.name, DigitsWidget::class.java.name, MapWidget::class.java.name)

    /** Las paletas en dos filas, con su nombre. [onPick] tras guardar la elegida. */
    fun picker(ctx: Context, ui: GlassUi, onPick: () -> Unit): View {
        val box = LinearLayout(ctx); box.orientation = LinearLayout.VERTICAL
        val all = ArrayList<Swatch>(); val names = NAMES; val cur = index(ctx)
        for (r in 0 until 2) {
            val row = LinearLayout(ctx)
            for (i in r * 4 until r * 4 + 4) {
                val col = LinearLayout(ctx); col.orientation = LinearLayout.VERTICAL; col.gravity = Gravity.CENTER_HORIZONTAL
                val tone = of(ctx, i).let { if (ui.dark) it.night else it.day }
                val s = Swatch(ctx, tone.a, ui, tone.b); s.isSelected = i == cur; all.add(s)
                s.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                col.addView(s, LinearLayout.LayoutParams(MATCH_PARENT, ui.px(40f)))
                col.addView(TextView(ctx).apply { text = names[i]; textSize = 12f; setTextColor(ui.text); gravity = Gravity.CENTER; maxLines = 1 })
                col.contentDescription = names[i]
                col.setOnClickListener {
                    for (o in all) o.isSelected = o === s
                    col.performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK)
                    HomeSettings.putInt(ctx, KEY, i); sync(ctx); onPick()
                }
                row.addView(col, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            }
            box.addView(row, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = if (r > 0) ui.px(10f) else 0 })
        }
        return box
    }
}
