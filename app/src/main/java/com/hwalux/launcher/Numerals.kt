package com.hwalux.launcher

import android.graphics.Path
import android.graphics.RectF
import kotlin.math.max
import kotlin.math.min

/**
 * Cifras propias de Hwalux para el reloj grande: altas, de trazo uniforme y puntas redondas. Son el recorrido central
 * del trazo, que se engorda al pintarlo. Todas ocupan lo mismo, así que las columnas no se mueven al cambiar la hora.
 */
object Numerals {
    /** Medidas en px: cada cifra por fuera, la separación entre columnas y renglones, y el grosor del trazo. */
    data class Cells(val w: Float, val h: Float, val gapX: Float, val gapY: Float, val stem: Float, val dots: Boolean = false, /** Macizas: figuras para rellenar, no un trazo. */ val block: Boolean = false,
        /** Cuánto se llenan los hombros y qué alto tienen las curvas: con más de lo primero y menos de lo segundo, más cuadradas. */
        val bend: Float = K, val tall: Float = TALL,
        /** Como en un texto: el 1 va sin base y ocupa solo lo suyo. */
        val slim: Boolean = false,
        /** Esbeltas: altas y estrechas, de lados rectos y puntas cortadas. Son figuras para rellenar, como las macizas ([block]). */ val sleek: Boolean = false)
    private fun adv(ch: Char, s: Cells) = if (ch == ':') s.stem * (if (s.sleek) DOT else 1f) else if (s.slim && ch == '1') s.stem + (s.w - s.stem) * 0.5f else s.w

    /** Lo que mide un renglón por fuera. Los dos puntos ocupan solo su grosor. */
    fun width(row: String, s: Cells): Float {
        var w = -s.gapX
        for (ch in row) w += adv(ch, s) + s.gapX
        return w
    }

    /** Los dos puntos de las esbeltas, algo más anchos que el trazo. */
    const val DOT = 1.15f
    /** Altura de las curvas respecto al ancho. */
    private const val TALL = 0.55f
    /** Cuánto se abomban las curvas: 0,5523 es una elipse; con más, los hombros se llenan y la cifra es más cuadrada. */
    private const val K = 0.70f

    /** [rows]: los renglones de la hora, con cifras o dos puntos. La esquina de arriba a la izquierda es ([x], [y]). */
    fun path(rows: List<String>, s: Cells, x: Float, y: Float): Path {
        val all = Path(); val one = Path(); val box = RectF()
        if (s.sleek) {
            all.fillType = Path.FillType.EVEN_ODD
            for (r in rows.indices) {
                var at = x; val top = y + r * (s.h + s.gapY)
                for (ch in rows[r]) {
                    val wide = adv(ch, s)
                    if (ch == ':') for (k in floatArrayOf(0.285f, 0.717f)) all.addCircle(at + wide / 2f, top + s.h * k, wide / 2f, Path.Direction.CW)
                    else {
                        // Con todas las columnas iguales, el 1 va en medio de la suya.
                        val own = if (ch == '1') s.stem + (s.w - s.stem) * 0.5f else s.w
                        all.addPath(sleek(ch, own, s.h, s.stem), at + (wide - own) / 2f, top)
                    }
                    at += wide + s.gapX
                }
            }
            return all
        }
        if (s.block) {
            // Los huecos de dentro son contornos sueltos: se ven por cruzarse con el de fuera.
            all.fillType = Path.FillType.EVEN_ODD
            for (r in rows.indices) for ((i, ch) in rows[r].withIndex()) {
                val p = solid(ch, s.w, s.h, s.stem); p.computeBounds(box, true)
                all.addPath(p, x + i * (s.w + s.gapX) + s.w / 2f - box.centerX(), y + r * (s.h + s.gapY))
            }
            return all
        }
        for (r in rows.indices) {
            var at = x
            for (ch in rows[r]) {
                val left = at + s.stem / 2f; val top = y + r * (s.h + s.gapY) + s.stem / 2f
                if (ch == ':') {
                    all.dot(left, top + (s.h - s.stem) * 0.34f); all.dot(left, top + (s.h - s.stem) * 0.66f)
                    at += s.stem + s.gapX
                    continue
                }
                at += adv(ch, s) + s.gapX
                if (s.dots) { matrix(all, ch, left, top, s.w - s.stem, s.h - s.stem); continue }
                val w = s.w - s.stem
                one.reset()
                digit(one, ch, left, top, w, s.h - s.stem, s.stem > s.w * 0.3f, s)
                // Centrada por lo que se ve, no por su hueco: el 1 queda en medio de su columna.
                one.computeBounds(box, true)
                one.offset(left + (adv(ch, s) - s.stem) / 2f - box.centerX(), 0f)
                all.addPath(one)
            }
        }
        return all
    }

    /**
     * Las cifras de los widgets, algo más cuadradas que las del reloj de cristal. Se escriben como un texto: [x] y la línea de
     * base [y], a un tamaño de letra [size]; [weight], el grosor respecto a la altura. Devuelve lo que ocupa.
     */
    fun write(c: android.graphics.Canvas, p: android.graphics.Paint, text: String, x: Float, y: Float, size: Float, weight: Float = 0.105f, align: Int = 0): Float {
        val h = size * 0.715f; val stem = h * weight
        val s = Cells(h * 0.60f, h, h * 0.135f, 0f, stem, bend = SQUARE, tall = SQUARE_TALL, slim = true)
        val w = width(text, s)
        p.style = android.graphics.Paint.Style.STROKE; p.strokeCap = android.graphics.Paint.Cap.ROUND; p.strokeJoin = android.graphics.Paint.Join.ROUND; p.strokeWidth = stem
        c.drawPath(path(listOf(text), s, x - w * align / 2f, y - h), p)
        return w
    }
    const val SQUARE = 0.84f; const val SQUARE_TALL = 0.43f

    /** Una caja de lados rectos y cabeza y pie curvos; [k]: cuánto se abomba la curva. */
    private fun pill(x: Float, y: Float, r: Float, b: Float, rx: Float, ry: Float, k: Float = 0.72f) = Path().apply {
        val n = 1f - k
        moveTo(x, y + ry); cubicTo(x, y + ry * n, x + rx * n, y, x + rx, y); lineTo(r - rx, y)
        cubicTo(r - rx * n, y, r, y + ry * n, r, y + ry); lineTo(r, b - ry)
        cubicTo(r, b - ry * n, r - rx * n, b, r - rx, b); lineTo(x + rx, b)
        cubicTo(x + rx * n, b, x, b - ry * n, x, b - ry); close()
    }
    private fun slab(l: Float, t: Float, r: Float, b: Float) = Path().apply { addRect(l, t, r, b, Path.Direction.CW) }

    /**
     * Cifras macizas, de cartel: casi todo es trazo ([s]) y dentro solo queda una ranura de puntas redondas. Las puntas van
     * cortadas rectas y los costados son rectos. Todas miden [w]×[h], salvo el 1, más estrecho.
     */
    private fun solid(c: Char, w: Float, h: Float, s: Float): Path {
        val a = w - 2f * s; val t = s * 0.87f; val rx = w / 2f; val ry = min(w * 0.56f, h * 0.25f); val p = Path()
        fun Path.add(o: Path) = op(o, Path.Op.UNION)
        fun Path.cut(o: Path) = op(o, Path.Op.DIFFERENCE)
        fun slot(top: Float, bottom: Float) = pill(s, top, s + a, bottom, a / 2f, a / 2f, K)
        when (c) {
            '0' -> { p.set(pill(0f, 0f, w, h, rx, ry)); p.cut(slot(t, h - t)) }
            '1' -> {
                val l = 0.30f * w; val r = l + s * 1.06f; val f = 0.04f * w; val y = 0.262f * h
                p.moveTo(l + 0.10f * w, 0f); p.lineTo(r, 0f); p.lineTo(r, h); p.lineTo(l, h); p.lineTo(l, y); p.lineTo(f, y); p.lineTo(f, y - t * 0.78f)
                p.cubicTo(l * 0.75f, y - t * 0.80f, l + 0.06f * w, 0.06f * h, l + 0.10f * w, 0f); p.close()
            }
            '2' -> {
                val r = w - s; val end = 0.348f * h; val b = h - t; val q = a / 2f; val x1 = s + 0.10f * w + q
                p.moveTo(0f, end); p.lineTo(0f, ry); p.cubicTo(0f, ry * 0.4f, rx * 0.4f, 0f, rx, 0f); p.cubicTo(w - rx * 0.4f, 0f, w, ry * 0.4f, w, ry)
                p.lineTo(w, 0.215f * h); p.cubicTo(w, 0.34f * h, 0.8f * w + (0.8f * w - x1) * 0.45f, 0.545f * h - (b - 0.545f * h) * 0.45f, 0.8f * w, 0.545f * h)
                p.lineTo(x1, b); p.lineTo(w, b); p.lineTo(w, h); p.lineTo(0f, h); p.lineTo(0f, 0.862f * h)
                p.lineTo(r * 0.8f, 0.455f * h); p.cubicTo(r * 0.96f, 0.3736f * h, r, 0.32f * h, r, 0.25f * h); p.lineTo(r, t + q)
                p.cubicTo(r, t + q * (1f - K), r - q * (1f - K), t, r - q, t); p.cubicTo(s + q * (1f - K), t, s, t + q * (1f - K), s, t + q); p.lineTo(s, end); p.close()
            }
            '3', '8' -> {
                val m = 0.474f * h; val lap = 0.026f * h; val i = 0.015f * w; val q = min(ry, 0.235f * h); val bar = t * 0.40f
                p.set(pill(i, 0f, w - i, m + lap, rx - i, q)); p.add(pill(0f, m - lap, w, h, rx, q))
                p.cut(slot(t, m - bar)); p.cut(slot(m + bar, h - t))
                if (c == '3') {
                    p.cut(slab(-1f, min(0.30f * h, m - bar - a), rx, m - bar)); p.cut(slab(-1f, m + bar, rx, max(0.69f * h, m + bar + a)))
                    p.cut(slab(-1f, m - 2f * bar, 0.30f * w, m + 2f * bar))
                }
            }
            '4' -> {
                val r = 0.86f * w; val l = r - s * 0.96f; val y0 = 0.80f * h - t * 0.45f; val y1 = y0 + t * 0.92f
                p.moveTo(l - 0.02f * w, 0f); p.lineTo(r, 0f); p.lineTo(r, y0); p.lineTo(w, y0); p.lineTo(w, y1); p.lineTo(r, y1); p.lineTo(r, h)
                p.lineTo(l, h); p.lineTo(l, y1); p.lineTo(0f, y1); p.lineTo(0f, y0 - 0.01f * h); p.close()
                p.cut(Path().apply { moveTo(l, 0.36f * h); lineTo(l, y0); lineTo(s * 0.80f, y0); close() })
            }
            '5' -> {
                val x = 0.03f * w; val m = 0.352f * h; val top = m + t * 0.95f
                p.set(slab(x, 0f, 0.95f * w, t)); p.add(slab(x, 0f, x + s * 0.95f, 0.50f * h)); p.add(pill(0f, m, w, h, rx, ry))
                p.cut(slot(top, h - t)); p.cut(slab(-1f, top, s + a / 2f, 0.685f * h))
            }
            '6', '9' -> {
                val m = 0.350f * h
                p.moveTo(0.315f * w, 0f); p.lineTo(0.775f * w, 0f); p.lineTo(0.47f * w, m + 0.03f * h); p.lineTo(0.5f * w, 0.7f * h); p.lineTo(0f, 0.7f * h)
                p.lineTo(0f, 0.46f * h); p.cubicTo(0f, 0.385f * h, 0.014f * w, 0.315f * h, 0.10f * w, 0.225f * h); p.close()
                p.add(pill(0f, m, w, h, rx, ry)); p.cut(slot(m + t * 0.98f, h - t))
                if (c == '9') p.transform(android.graphics.Matrix().apply { setRotate(180f, w / 2f, h / 2f) })
            }
            '7' -> {
                val l = 0.62f * w
                p.moveTo(0f, 0f); p.lineTo(w, 0f); p.lineTo(w, t * 0.92f); p.cubicTo(0.90f * w, 0.36f * h, 0.64f * w, 0.60f * h, l, h); p.lineTo(l - s * 1.02f, h)
                p.cubicTo(0.18f * w, 0.66f * h, 0.36f * w, 0.36f * h, 0.50f * w, t); p.lineTo(0f, t); p.close()
            }
        }
        return p
    }

    /**
     * Cifras esbeltas: el trazo ([s]) es el mismo en todo el recorrido, los lados son rectos, las curvas casi redondas y las puntas van
     * cortadas. Aguantan estirarse mucho a lo alto: las curvas no se estiran con ellas. Miden [w]×[h]; al 1 le llega ya su ancho.
     */
    private fun sleek(c: Char, w: Float, h: Float, s: Float): Path {
        val a = w - 2f * s; val t = 0.9f * s; val rx = w / 2f; val ry = min(w * 0.53f, h * 0.25f); val p = Path()
        fun Path.add(o: Path) = op(o, Path.Op.UNION)
        fun Path.cut(o: Path) = op(o, Path.Op.DIFFERENCE)
        /** Un aro alargado entre dos alturas. */
        fun ring(l: Float, top: Float, r: Float, b: Float): Path {
            val q = min(ry, (b - top) / 2f); val rs = (r - l) / 2f - s
            return pill(l, top, r, b, (r - l) / 2f, q, ROUND).apply { cut(pill(l + s, top + t, r - s, b - t, rs, min(max(q - t, a * 0.34f), (b - top) / 2f - t), ROUND)) }
        }
        val half = s + a * 0.3f // hasta dónde se abre un aro para dejar un gancho
        when (c) {
            '0' -> p.set(ring(0f, 0f, w, h))
            '1' -> {
                val l = w - s; val f = l * 0.75f
                p.moveTo(l, 0f); p.lineTo(w, 0f); p.lineTo(w, h); p.lineTo(l, h); p.lineTo(l, t * 1.12f); p.lineTo(0f, t * 1.12f + f); p.lineTo(0f, f); p.close()
            }
            '2' -> {
                val r = w - s; val e = 0.272f * h; val q = max(ry - t, a * 0.34f); val n = 1f - ROUND; val v = a / 2f
                p.moveTo(0f, e); p.lineTo(0f, ry); p.cubicTo(0f, ry * n, rx * n, 0f, rx, 0f); p.cubicTo(w - rx * n, 0f, w, ry * n, w, ry)
                p.lineTo(w, 0.27f * h); p.cubicTo(w, 0.36f * h, 0.95f * w, 0.42f * h, 0.87f * w, 0.485f * h)
                p.lineTo(s * 1.12f, h - t); p.lineTo(w, h - t); p.lineTo(w, h); p.lineTo(0f, h); p.lineTo(0f, h - t * 1.05f)
                p.lineTo(r - 0.10f * w, 0.445f * h); p.cubicTo(r - 0.03f * w, 0.395f * h, r, 0.345f * h, r, 0.27f * h); p.lineTo(r, t + q)
                p.cubicTo(r, t + q * n, r - v * n, t, rx, t); p.cubicTo(s + v * n, t, s, t + q * n, s, t + q); p.lineTo(s, e); p.close()
            }
            '3', '8' -> {
                val m = 0.478f * h; val i = (if (c == '8') 0.03f else 0.015f) * w
                val up = ring(i, 0f, w - i, m + t / 2f); val low = ring(0f, m - t / 2f, w, h)
                if (c == '3') {
                    val x = 0.36f * w; val mid = slab(-1f, m - t, x, m + t)
                    up.cut(slab(-1f, 0.255f * h, half, m - t / 2f)); up.cut(mid)
                    low.cut(slab(-1f, m + t / 2f, half, 0.735f * h)); low.cut(mid)
                    p.add(slab(x, m - t / 2f, rx, m + t / 2f))
                }
                p.add(up); p.add(low)
            }
            '4' -> {
                val r = 0.86f * w; val l = r - s; val y0 = 0.725f * h; val y1 = y0 + t; val k = 0.475f * w / y0
                p.moveTo(0.475f * w, 0f); p.lineTo(r, 0f); p.lineTo(r, y0); p.lineTo(w, y0); p.lineTo(w, y1); p.lineTo(r, y1); p.lineTo(r, h)
                p.lineTo(l, h); p.lineTo(l, y1); p.lineTo(0f, y1); p.lineTo(0f, y0); p.close()
                // El hueco, en paralelo a la diagonal, para que esta sea igual de gruesa.
                val x = s * kotlin.math.sqrt(1f + k * k)
                if (x < l) p.cut(Path().apply { moveTo(l, y0 - (l - x) / k); lineTo(l, y0); lineTo(x, y0); close() })
            }
            '5' -> {
                val m = 0.365f * h; val e = 0.48f * h; val x = 0.015f * w
                p.set(ring(0f, m, w, h)); p.cut(slab(-1f, e, half, 0.728f * h))
                p.add(slab(x, 0f, 0.95f * w, t)); p.add(slab(x, 0f, x + s * 0.97f, e))
            }
            '6', '9' -> {
                p.set(ring(0f, 0f, w, h)); p.cut(slab(-1f, -1f, w - s * 0.98f, 0.725f * h)); p.add(ring(0f, 0f, w, 0.645f * h))
                if (c == '6') p.transform(android.graphics.Matrix().apply { setRotate(180f, w / 2f, h / 2f) })
            }
            '7' -> {
                val x = 0.17f * w
                p.moveTo(0f, 0f); p.lineTo(w, 0f); p.lineTo(w, t * 1.05f); p.lineTo(x + s * 1.03f, h); p.lineTo(x, h); p.lineTo(w - s * 1.09f, t); p.lineTo(0f, t); p.close()
            }
        }
        return p
    }
    private const val ROUND = 0.62f

    /** Un punto: un trazo sin largo, que al engordarlo con puntas redondas queda en círculo. */
    private fun Path.dot(x: Float, y: Float) { moveTo(x, y); lineTo(x + 0.01f, y) }

    private fun matrix(p: Path, c: Char, x: Float, y: Float, w: Float, h: Float) {
        val rows = DOTS[c - '0'].split(' ')
        for (j in rows.indices) for (i in 0 until 5) if (rows[j][i] == '#') p.dot(x + w * i / 4f, y + h * j / (rows.size - 1f))
    }

    /** Cifras de puntos, de cinco por nueve. */
    private val DOTS = listOf(
        ".###. #...# #...# #...# #...# #...# #...# #...# .###.",
        "..#.. .##.. #.#.. ..#.. ..#.. ..#.. ..#.. ..#.. #####",
        ".###. #...# ....# ....# ...#. ..#.. .#... #.... #####",
        ".###. #...# ....# ....# ..##. ....# ....# #...# .###.",
        "...#. ..##. ..##. .#.#. .#.#. #..#. ##### ...#. ...#.",
        "##### #.... #.... ####. ....# ....# ....# #...# .###.",
        ".###. #...# #.... #.... ####. #...# #...# #...# .###.",
        "##### ....# ....# ...#. ...#. ..#.. ..#.. .#... .#...",
        ".###. #...# #...# #...# .###. #...# #...# #...# .###.",
        ".###. #...# #...# #...# .#### ....# ....# #...# .###.",
    )

    /** Cuartos de elipse seguidos, en el sentido del reloj. [from]: 0 izquierda, 1 arriba, 2 derecha, 3 abajo. */
    private fun Path.arc(cx: Float, cy: Float, rx: Float, ry: Float, from: Int, count: Int, k: Float) {
        for (n in from until from + count) when (n % 4) {
            0 -> cubicTo(cx - rx, cy - ry * k, cx - rx * k, cy - ry, cx, cy - ry)
            1 -> cubicTo(cx + rx * k, cy - ry, cx + rx, cy - ry * k, cx + rx, cy)
            2 -> cubicTo(cx + rx, cy + ry * k, cx + rx * k, cy + ry, cx, cy + ry)
            else -> cubicTo(cx - rx * k, cy + ry, cx - rx, cy + ry * k, cx - rx, cy)
        }
    }

    /**
     * Punta de un gancho: el cuarto que sube desde abajo hacia la izquierda, cortado en [t] de su largo para que no llegue
     * a tocar el trazo de al lado. Con [up], el de arriba: entra desde la punta y acaba en lo alto de la curva.
     */
    private fun Path.hook(cx: Float, cy: Float, rx: Float, ry: Float, t: Float, up: Boolean, k: Float) {
        val s = if (up) -1f else 1f
        fun mix(a: Float, b: Float) = a + (b - a) * t
        val ax = mix(0f, -k); val bx = mix(-k, -1f); val qx = mix(ax, bx); val ex = mix(qx, mix(bx, -1f))
        val by = mix(1f, k); val cy3 = mix(k, 0f); val qy = mix(1f, by); val ey = mix(qy, mix(by, cy3))
        if (up) { moveTo(cx + ex * rx, cy + s * ey * ry); cubicTo(cx + qx * rx, cy + s * qy * ry, cx + ax * rx, cy + s * ry, cx, cy + s * ry) }
        else cubicTo(cx + ax * rx, cy + s * ry, cx + qx * rx, cy + s * qy * ry, cx + ex * rx, cy + s * ey * ry)
    }

    private fun Path.loop(x: Float, y: Float, w: Float, h: Float, s: Cells) {
        val k = s.bend
        val rx = w / 2f; val ry = min(w * s.tall, h / 2f)
        moveTo(x, y + ry); arc(x + rx, y + ry, rx, ry, 0, 2, k)
        lineTo(x + w, y + h - ry); arc(x + rx, y + h - ry, rx, ry, 2, 2, k)
        close()
    }

    private fun digit(p: Path, c: Char, x: Float, y: Float, w: Float, h: Float, fat: Boolean, s: Cells) {
        val k = s.bend
        val r = w / 2f; val ry = min(w * s.tall, h / 4f); val b = y + h; val tip = if (fat) 0.62f else 0.75f
        when (c) {
            '0' -> p.loop(x, y, w, h, s)
            '1' -> {
                // Con base a todo lo ancho: sus bordes caen donde los de las demás cifras y la columna no baila.
                p.moveTo(x + 0.04f * w, y + 0.19f * h)
                p.cubicTo(x + 0.24f * w, y + 0.165f * h, x + 0.42f * w, y + 0.09f * h, x + r, y)
                p.lineTo(x + r, b)
                if (!s.slim) { p.moveTo(x, b); p.lineTo(x + w, b) }
            }
            '2' -> {
                val t = y + ry; val d = b - t
                p.moveTo(x, t + 0.02f * h); p.lineTo(x, t); p.arc(x + r, t, r, ry, 0, 2, k)
                p.cubicTo(x + w, t + d * 0.40f, x, t + d * 0.52f, x, b)
                p.lineTo(x + w, b)
            }
            '3' -> {
                val m = y + 0.475f * h; val a = r * 0.96f; val q = min(ry, (m - y) / 2f)
                p.hook(x + r, y + q, a, q, tip, true, k); p.arc(x + r, y + q, a, q, 1, 1, k)
                p.lineTo(x + r + a, m - q); p.arc(x + r, m - q, a, q, 2, 1, k)
                p.lineTo(x + 0.36f * w, m)
                p.moveTo(x + r, m); p.arc(x + r, m + ry, r, ry, 1, 1, k)
                p.lineTo(x + w, b - ry); p.arc(x + r, b - ry, r, ry, 2, 1, k); p.hook(x + r, b - ry, r, ry, tip, false, k)
            }
            '4' -> {
                // Con trazo grueso, los dos palos más separados para que no se empasten.
                val top = if (fat) 0.40f else 0.50f; val leg = if (fat) 0.86f else 0.74f
                p.moveTo(x + top * w, y); p.lineTo(x, y + 0.70f * h); p.lineTo(x + w, y + 0.70f * h)
                p.moveTo(x + leg * w, y + (if (fat) 0.40f else 0.42f) * h); p.lineTo(x + leg * w, b)
            }
            '5' -> {
                val m = y + 0.385f * h; val q = min(w * s.tall, (b - m) / 2f)
                p.moveTo(x + 0.93f * w, y); p.lineTo(x + 0.09f * w, y); p.lineTo(x + 0.05f * w, y + (if (fat) 0.40f else 0.43f) * h)
                p.cubicTo(x + 0.16f * w, m + 0.012f * h, x + 0.30f * w, m, x + r, m); p.arc(x + r, m + q, r, q, 1, 1, k)
                p.lineTo(x + w, b - q); p.arc(x + r, b - q, r, q, 2, 1, k); p.hook(x + r, b - q, r, q, tip, false, k)
            }
            '6', '9' -> {
                // El lomo baja en una sola curva desde la punta, abierta, hasta tocar el ojo por la izquierda.
                val o = if (fat) 0.41f else 0.38f; val j = o * h + min(w * s.tall, (1f - o) * h / 2f)
                p.loop(x, y + o * h, w, (1f - o) * h, s)
                p.moveTo(x + 0.86f * w, y); p.cubicTo(x + 0.52f * w, y + 0.045f * h, x, y + j - 0.36f * h, x, y + j)
                if (c == '9') p.transform(android.graphics.Matrix().apply { setRotate(180f, x + r, y + h / 2f) })
            }
            '7' -> {
                p.moveTo(x, y); p.lineTo(x + w, y)
                p.cubicTo(x + 0.80f * w, y + 0.30f * h, x + 0.36f * w, y + 0.55f * h, x + 0.30f * w, b)
            }
            '8' -> {
                val m = 0.47f * h; val i = 0.05f * w
                p.loop(x + i, y, w - 2f * i, m, s); p.loop(x, y + m, w, h - m, s)
            }
        }
    }
}
