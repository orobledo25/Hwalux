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
}
