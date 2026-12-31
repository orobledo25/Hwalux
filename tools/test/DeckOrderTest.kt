package com.hwalux.launcher

// Sin Android ni teléfono. Se compila junto con DeckOrder.kt y se ejecuta en la JVM.
fun main() {
    val all = listOf("A", "B", "C", "D", "E"); val born = listOf("A", "B", "C")
    fun read(s: String?) = DeckOrder.read(s, all, born, 4)
    check(read(null) == born)
    check(read("") == emptyList<String>())
    check(read("C,A") == listOf("C", "A"))
    // De otro teléfono: lo que aquí no hay se salta, y lo repetido cuenta una vez.
    check(read("C,MANDO,C, A") == listOf("C", "A"))
    check(read("X,Y") == born)
    check(read("E,D,C,B,A") == listOf("E", "D", "C", "B"))
    check(DeckOrder.put(born, "C", 0, 4) == listOf("C", "A", "B"))
    check(DeckOrder.put(born, "A", 99, 4) == listOf("B", "C", "A"))
    check(DeckOrder.put(born, "D", 1, 4) == listOf("A", "D", "B", "C"))
    // Lleno: de fuera no entra ninguno, pero los de dentro se siguen moviendo.
    val full = listOf("A", "B", "C", "D")
    check(DeckOrder.put(full, "E", 0, 4) == full)
    check(DeckOrder.put(full, "D", 0, 4) == listOf("D", "A", "B", "C"))
    println("DeckOrder OK")
}
