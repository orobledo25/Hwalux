package com.hwalux.launcher

/**
 * Qué entradas de una app gemela se enseñan. Las apps que dejan elegir su icono (Facebook, Messenger) declaran una entrada por cada uno y
 * apagan todas menos la que se usa. De la original Android solo da la encendida, pero de la gemela EMUI las da todas, y no hay forma de
 * preguntar cuál lo está en otro perfil: salían diez Facebook. Sin Android aquí dentro, para poder probarlo en el ordenador.
 */
internal object TwinChoice {
    /**
     * [own] son las entradas de la original; [on], si la app la trae encendida de fábrica. Primero las que cumplen las dos cosas; si no hay,
     * las de fábrica (la original pudo cambiar de icono y la gemela no); luego las de la original, y si nada encaja, una cualquiera.
     */
    fun <T> keep(all: List<T>, own: Set<String>, name: (T) -> String, on: (T) -> Boolean): List<T> {
        if (all.size < 2) return all
        val born = all.filter(on)
        return born.filter { name(it) in own }.ifEmpty { born }.ifEmpty { all.filter { name(it) in own } }.ifEmpty { all.take(1) }
    }

    /** Las gemelas recién creadas ([fresh]) y las que hay que apuntar como ya vistas ([seen]). */
    class News(val fresh: Set<String>, val seen: Set<String>)

    /**
     * [now]: las que hay; [old]: las ya vistas, o null si nunca se apuntaron (entonces ninguna es nueva: ya estaban). [gone]: las que se han
     * borrado desde entonces; si vuelven, son nuevas otra vez. Una que falta sin haberse borrado sigue apuntada mientras exista su perfil
     * ([alive]): al encender el teléfono tarda en salir, y volvería al escritorio aunque la persona la hubiera quitado de ahí.
     */
    fun news(now: Set<String>, old: Set<String>?, gone: Set<String>, alive: (String) -> Boolean): News {
        val known = old.orEmpty() - gone
        return News(if (old == null) emptySet() else now - known, now + known.filter { it in now || alive(it) })
    }
}
