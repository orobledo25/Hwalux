package com.hwalux.launcher

import java.util.IdentityHashMap
import kotlin.math.abs

/**
 * Reacomodo del escritorio: calcula a dónde se aparta cada elemento para dejar sitio al que
 * se sostiene. No cambia nada; el escritorio lo enseña mientras se arrastra y lo aplica al soltar.
 */
object Reorder {

    class Cell(val page: Int, val col: Int, val row: Int)

    /**
     * Movimientos para poner un elemento de [sx]×[sy] en [at], o null si no hay forma.
     * [items] no incluye el que se sostiene; [origin] es el sitio del que salió, si salió de la cuadrícula.
     */
    fun plan(items: List<HomeItem>, spec: GridSpec, at: Cell, sx: Int, sy: Int, origin: Cell?): IdentityHashMap<HomeItem, Cell>? {
        val page = at.page
        val first = spec.firstRow(page)
        if (at.col < 0 || at.row < first || at.col + sx > spec.cols || at.row + sy > spec.rows) return null
        val moves = IdentityHashMap<HomeItem, Cell>()
        val here = items.filter { it.page == page }
        val hit = here.filter { over(it.col, it.row, it.spanX, it.spanY, at.col, at.row, sx, sy) }
        if (hit.isEmpty()) return moves

        // Una app sobre otra: la fila corre hacia el hueco más cercano, en orden de lectura.
        if (sx == 1 && sy == 1 && hit[0].spanX == 1 && hit[0].spanY == 1) {
            val n = spec.cols * spec.rows
            val who = arrayOfNulls<HomeItem>(n); val fixed = BooleanArray(n)
            for (it in here) for (y in it.row until it.row + it.spanY) for (x in it.col until it.col + it.spanX) {
                val k = y * spec.cols + x
                if (k < n) { who[k] = it; if (it.spanX > 1 || it.spanY > 1) fixed[k] = true }
            }
            val line = (first * spec.cols until n).filter { !fixed[it] }
            val t = line.indexOf(at.row * spec.cols + at.col)
            var up = t; while (up < line.size && who[line[up]] != null) up++
            var down = t; while (down >= 0 && who[line[down]] != null) down--
            if (up < line.size || down >= 0) {
                // El hueco que dejó el que se sostiene cuenta la mitad: mejor cerrarlo que abrir otro.
                val home = if (origin != null && origin.page == page) origin.row * spec.cols + origin.col else -1
                fun far(i: Int) = abs(i - t) * if (line[i] == home) 1 else 2
                val fwd = up < line.size && (down < 0 || far(up) <= far(down))
                if (fwd) for (i in t until up) moves[who[line[i]]!!] = cell(page, line[i + 1], spec)
                else for (i in down + 1..t) moves[who[line[i]]!!] = cell(page, line[i - 1], spec)
                return moves
            }
            // Página llena: la última pasa a una página siguiente y las demás corren un lugar.
            val last = line.size - 1
            moves[who[line[last]]!!] = nextPages(items, spec, page, moves)
            for (i in t until last) moves[who[line[i]]!!] = cell(page, line[i + 1], spec)
            return moves
        }

        // Elementos de varias casillas: cada uno al hueco más cercano; primero los grandes.
        val busy = Array(spec.rows) { BooleanArray(spec.cols) }
        fun mark(c: Int, r: Int, w: Int, h: Int, v: Boolean) {
            for (y in r until r + h) for (x in c until c + w) if (y in 0 until spec.rows && x in 0 until spec.cols) busy[y][x] = v
        }
        fun free(c: Int, r: Int, w: Int, h: Int): Boolean {
            for (y in r until r + h) for (x in c until c + w) if (busy[y][x]) return false
            return true
        }
        // Las apps y carpetas de una casilla ceden el paso a los grandes.
        val big = here.filter { it.spanX > 1 || it.spanY > 1 }
        for (b in big) if (b !in hit) mark(b.col, b.row, b.spanX, b.spanY, true)
        mark(at.col, at.row, sx, sy, true)
        val small = here.filter { it.spanX == 1 && it.spanY == 1 }
        for (b in hit.filter { it in big }.sortedByDescending { it.spanX * it.spanY }) {
            var best: Cell? = null; var bestCost = Float.MAX_VALUE
            for (r in first..spec.rows - b.spanY) for (c in 0..spec.cols - b.spanX) {
                if (!free(c, r, b.spanX, b.spanY)) continue
                val pushed = small.count { over(it.col, it.row, 1, 1, c, r, b.spanX, b.spanY) }
                val cost = dist(c, r, b.col, b.row) + pushed * 0.6f
                if (cost < bestCost) { bestCost = cost; best = Cell(page, c, r) }
            }
            if (best == null && origin != null && origin.page != page) {
                // Intercambio entre páginas: el grande ocupa el sitio que dejó libre el otro.
                val o = origin
                val fits = o.col + b.spanX <= spec.cols && o.row + b.spanY <= spec.rows && o.row >= spec.firstRow(o.page) &&
                    items.none { it.page == o.page && over(it.col, it.row, it.spanX, it.spanY, o.col, o.row, b.spanX, b.spanY) } &&
                    moves.values.none { it.page == o.page }
                if (fits) { moves[b] = o; continue }
            }
            if (best == null) return null
            moves[b] = best
            mark(best.col, best.row, b.spanX, b.spanY, true)
        }
        val pushed = small.filter { !free(it.col, it.row, 1, 1) }
        for (s in small) if (s !in pushed) mark(s.col, s.row, 1, 1, true)
        val away = ArrayList<HomeItem>()
        for (s in pushed) {
            var best: Cell? = null; var bestD = Float.MAX_VALUE
            for (r in first until spec.rows) for (c in 0 until spec.cols) if (!busy[r][c]) {
                val k = dist(c, r, s.col, s.row)
                if (k < bestD) { bestD = k; best = Cell(page, c, r) }
            }
            if (best == null) { away.add(s); continue }
            moves[s] = best
            mark(best.col, best.row, 1, 1, true)
        }
        for (s in away) moves[s] = nextPages(items, spec, page, moves)
        return moves
    }

    private fun cell(page: Int, k: Int, spec: GridSpec) = Cell(page, k % spec.cols, k / spec.cols)

    private fun dist(c: Int, r: Int, c2: Int, r2: Int): Float {
        val x = (c - c2).toFloat(); val y = (r - r2).toFloat()
        return Math.sqrt((x * x + y * y).toDouble()).toFloat()
    }

    private fun over(c: Int, r: Int, w: Int, h: Int, c2: Int, r2: Int, w2: Int, h2: Int) =
        c < c2 + w2 && c2 < c + w && r < r2 + h2 && r2 < r + h

    /** Primera casilla libre en las páginas siguientes a [page], contando lo ya movido. */
    private fun nextPages(items: List<HomeItem>, spec: GridSpec, page: Int, moves: Map<HomeItem, Cell>): Cell {
        var p = page + 1
        while (true) {
            for (r in spec.firstRow(p) until spec.rows) for (c in 0 until spec.cols)
                if (items.none { it.page == p && over(it.col, it.row, it.spanX, it.spanY, c, r, 1, 1) } &&
                    moves.none { (k, v) -> v.page == p && over(v.col, v.row, k.spanX, k.spanY, c, r, 1, 1) }) return Cell(p, c, r)
            p++
        }
    }
}
