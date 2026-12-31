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
    fun news(now: Set<String>, old: Set<String>?, gone: Set<String> = emptySet(), alive: Boolean = true) = TwinChoice.news(now, old, gone) { alive }.let { it.fresh to it.seen }
    val fb = "com.facebook@128"; val wa = "com.whatsapp@128"
    // La primera vez solo se apuntan: actualizar Hwalux no llena el escritorio de gemelas que ya estaban.
    check(news(setOf(fb), null) == (emptySet<String>() to setOf(fb)))
    // Recién creada; en la carga siguiente ya no es nueva.
    check(news(setOf(fb), emptySet()) == (setOf(fb) to setOf(fb)))
    check(news(setOf(fb), setOf(fb)) == (emptySet<String>() to setOf(fb)))
    check(news(setOf(fb, wa), setOf(fb)) == (setOf(wa) to setOf(fb, wa)))
    // Borrada y vuelta a crear, también si las dos cosas pasan entre dos cargas.
    check(news(emptySet(), setOf(fb), setOf(fb)) == (emptySet<String>() to emptySet<String>()))
    check(news(setOf(fb), setOf(fb), setOf(fb)) == (setOf(fb) to setOf(fb)))
    // Falta porque su perfil aún arranca: sigue apuntada. Sin perfil, se olvida.
    check(news(emptySet(), setOf(fb)) == (emptySet<String>() to setOf(fb)))
    check(news(emptySet(), setOf(fb), alive = false) == (emptySet<String>() to emptySet<String>()))
    println("TwinChoice OK")
}
