package com.hwalux.launcher

import android.content.Context
import android.os.Handler
import android.os.Looper
import org.json.JSONArray
import org.json.JSONObject

/**
 * Las notas de Hwalux. Se guardan solo en el teléfono, en un archivo propio, y entran en la copia de seguridad de Hwalux. Un renglón
 * de lista empieza por [OPEN] o [DONE]: así una nota es solo texto. Todo se usa desde el hilo principal.
 */
internal object Notes {
    const val FILE = "hwalux_notes"
    const val KEY = "all"
    const val OPEN = "☐ "
    const val DONE = "☑ "

    class Note(val id: Long, val text: String, val at: Long, val pin: Boolean, val color: Int) {
        /** El primer renglón con algo, sin la casilla. */
        val title: String get() = text.lineSequence().map { it.removePrefix(OPEN).removePrefix(DONE).trim() }.firstOrNull { it.isNotEmpty() } ?: ""
        fun with(text: String = this.text, pin: Boolean = this.pin, color: Int = this.color, at: Long = this.at) = Note(id, text, at, pin, color)
    }

    private var list: List<Note>? = null
    private val watchers = LinkedHashSet<Runnable>()

    /** Las fijadas primero; luego, la última que se tocó. */
    fun all(ctx: Context): List<Note> = list ?: parse(prefs(ctx).getString(KEY, null)).also { list = it }
    fun get(ctx: Context, id: Long) = all(ctx).firstOrNull { it.id == id }
    fun fresh(): Note { val now = System.currentTimeMillis(); return Note(now, "", now, false, 0) }

    fun save(ctx: Context, n: Note) = store(ctx, all(ctx).filter { it.id != n.id } + n)
    fun drop(ctx: Context, id: Long) = store(ctx, all(ctx).filter { it.id != id })
    /** Marca o desmarca el renglón [line]. No cambia el orden de las notas. */
    fun tick(ctx: Context, id: Long, line: Int) {
        val n = get(ctx, id) ?: return; val rows = n.text.split('\n').toMutableList(); val r = rows.getOrNull(line) ?: return
        rows[line] = when { r.startsWith(OPEN) -> DONE + r.removePrefix(OPEN); r.startsWith(DONE) -> OPEN + r.removePrefix(DONE); else -> return }
        save(ctx, n.with(text = rows.joinToString("\n")))
    }

    fun watch(r: Runnable, on: Boolean) { if (on) watchers.add(r) else watchers.remove(r) }

    private fun prefs(ctx: Context) = ctx.getSharedPreferences(FILE, Context.MODE_PRIVATE)
    private fun store(ctx: Context, l: List<Note>) {
        val s = sorted(l); list = s
        prefs(ctx).edit().putString(KEY, write(s)).apply()
        for (r in watchers.toList()) r.run()
    }
    private fun sorted(l: List<Note>) = l.sortedWith(compareByDescending<Note> { it.pin }.thenByDescending { it.at })

    private fun write(l: List<Note>) = JSONArray().apply { for (n in l) put(JSONObject().put("id", n.id).put("text", n.text).put("at", n.at).put("pin", n.pin).put("color", n.color)) }.toString()
    private fun parse(s: String?): List<Note> = try {
        val a = JSONArray(s ?: "[]")
        sorted((0 until a.length()).mapNotNull { a.optJSONObject(it) }.map { Note(it.getLong("id"), it.optString("text"), it.optLong("at"), it.optBoolean("pin"), it.optInt("color").coerceIn(0, COLORS - 1)) }.filter { it.text.isNotBlank() })
    } catch (_: Throwable) { emptyList() }

    /** Lo de una copia se suma a lo que haya: de la misma nota, vale la más reciente. Desde cualquier hilo. */
    fun merge(ctx: Context, saved: String?): Boolean {
        val old = parse(prefs(ctx).getString(KEY, null)).associateBy { it.id }.toMutableMap()
        for (n in parse(saved)) if ((old[n.id]?.at ?: -1L) < n.at) old[n.id] = n
        val ok = prefs(ctx).edit().putString(KEY, write(sorted(old.values.toList()))).commit()
        Handler(Looper.getMainLooper()).post { list = null; for (r in watchers.toList()) r.run() }
        return ok
    }

    // ---- Colores del papel: amarillo, blanco, azul, violeta, verde y rosa. ----
    const val COLORS = 6
    private val DAY = arrayOf(intArrayOf(0xFFFFF6CF.toInt(), 0xFFFFEDAA.toInt()), intArrayOf(0xFFFFFFFF.toInt(), 0xFFF5F6FC.toInt()), intArrayOf(0xFFE7F1FF.toInt(), 0xFFD3E4FF.toInt()),
        intArrayOf(0xFFF0EAFF.toInt(), 0xFFE1D7FF.toInt()), intArrayOf(0xFFE4F8EA.toInt(), 0xFFCFF0DA.toInt()), intArrayOf(0xFFFFEBF1.toInt(), 0xFFFFD9E5.toInt()))
    private val NIGHT = arrayOf(intArrayOf(0xFF39331F.toInt(), 0xFF2B2616.toInt()), intArrayOf(0xFF20222E.toInt(), 0xFF161821.toInt()), intArrayOf(0xFF1E2C47.toInt(), 0xFF162036.toInt()),
        intArrayOf(0xFF2D2650.toInt(), 0xFF201B3B.toInt()), intArrayOf(0xFF1D3828.toInt(), 0xFF15291D.toInt()), intArrayOf(0xFF43243A.toInt(), 0xFF311A2A.toInt()))
    private val MARK = intArrayOf(0xFFE0A100.toInt(), 0xFF5A63F0.toInt(), 0xFF2F7DF6.toInt(), 0xFF7B4DF5.toInt(), 0xFF1FA557.toInt(), 0xFFE0487F.toInt())
    private val MARK_NIGHT = intArrayOf(0xFFFFCF4A.toInt(), 0xFF97A0FF.toInt(), 0xFF7DB2FF.toInt(), 0xFFB79BFF.toInt(), 0xFF5FDB90.toInt(), 0xFFFF8DB4.toInt())
    /** De arriba abajo. */
    fun sheet(color: Int, night: Boolean): IntArray = (if (night) NIGHT else DAY)[color]
    /** El color vivo de cada papel: casillas y botones. */
    fun mark(color: Int, night: Boolean): Int = (if (night) MARK_NIGHT else MARK)[color]
    fun name(color: Int) = arrayOf(L("Amarillo", "Yellow"), L("Blanco", "White"), L("Azul", "Blue"), L("Violeta", "Violet"), L("Verde", "Green"), L("Rosa", "Pink"))[color]

    fun sample(): List<Note> { val t = System.currentTimeMillis(); return listOf(
        Note(1L, L("Compras\n${OPEN}Café en grano\n${DONE}Pan integral\n${OPEN}Fruta para el fin de semana\n${DONE}Leche", "Shopping\n${OPEN}Coffee beans\n${DONE}Whole-wheat bread\n${OPEN}Fruit for the weekend\n${DONE}Milk"), t, true, 0),
        Note(2L, L("Plan de viaje\nMirador al atardecer y cena junto al río", "Trip plan\nViewpoint at sunset, dinner by the river"), t - 1, false, 2),
        Note(3L, L("Libros por leer\n${OPEN}Una novela corta\n${DONE}Cuentos\n${OPEN}Poesía", "Books to read\n${OPEN}A short novel\n${DONE}Tales\n${OPEN}Poetry"), t - 2, false, 3), Note(4L, L("Regalo de Ana", "Ana’s present"), t - 3, false, 5)) }
}
