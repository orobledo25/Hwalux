package com.hwalux.launcher

/** La lista de botones guardada, leída con cuidado: puede venir de otra versión o de otro teléfono. Sin Android, para probarlo en el ordenador. */
internal object DeckOrder {
    /** [offered]: los que hay en este teléfono. [born]: los de serie, si no se ha elegido nada. Vacío es una elección válida. */
    fun read(saved: String?, offered: List<String>, born: List<String>, max: Int): List<String> {
        if (saved == null) return born
        val all = saved.split(',').map { it.trim() }.filter { it.isNotEmpty() }
        val good = all.filter { it in offered }.distinct().take(max)
        // Ninguno se reconoce: es una lista de otra parte, no un panel vacío.
        return if (good.isEmpty() && all.isNotEmpty()) born else good
    }

    /** [who] pasa al puesto [at], venga de la lista o de fuera. La misma lista si no cabe. */
    fun <T> put(list: List<T>, who: T, at: Int, max: Int): List<T> {
        val rest = list - who
        if (rest.size >= max) return list
        return rest.toMutableList().apply { add(at.coerceIn(0, rest.size), who) }
    }
}
