package com.hwalux.launcher

// Sin Android ni teléfono. Se compila junto con TwinChoice.kt y se ejecuta en la JVM.
fun main() {
    fun keep(own: Set<String>, vararg all: Pair<String, Boolean>) = TwinChoice.keep(all.toList(), own, { it.first }, { it.second }).map { it.first }
    // Lo que se vio: la gemela llega con todos sus iconos y la original solo con el que usa.
    check(keep(setOf("Login"), "Azul" to false, "Login" to true, "Neon" to false) == listOf("Login"))
    // La original cambió de icono; la gemela sigue con el de fábrica.
    check(keep(setOf("Neon"), "Azul" to false, "Login" to true, "Neon" to false) == listOf("Login"))
    // Dos entradas de verdad, como Teléfono y Contactos: se quedan las dos.
    check(keep(setOf("Dial", "People"), "Dial" to true, "People" to true) == listOf("Dial", "People"))
    // La app no está fuera de la gemela.
    check(keep(emptySet(), "Azul" to false, "Login" to true) == listOf("Login"))
    // Ninguna viene encendida de fábrica.
    check(keep(setOf("Neon"), "Azul" to false, "Neon" to false) == listOf("Neon"))
    check(keep(emptySet(), "Azul" to false, "Neon" to false) == listOf("Azul"))
    // Con una sola no hay nada que elegir, aunque esté apagada de fábrica: es la que la gemela usa.
    check(keep(setOf("Login"), "Neon" to false) == listOf("Neon"))
    check(keep(setOf("Login")).isEmpty())
    println("TwinChoice OK")
}
