package com.hwalux.launcher

// Sin Android ni teléfono. Se compila junto con BannerSwitch.kt y se ejecuta en la JVM.
fun main() {
    var state: String? = null
    var system: String? = "1"
    var writable = true
    var storage = true
    var writes = 0
    fun control() = BannerSwitch({ state }, { if (storage) state = it; storage }, { system }, {
        writes++
        if (writable) system = it
        writable
    })
    val s = control()
    check(!s.wanted && !s.pending && s.disable() && writes == 0)
    for (before in listOf("0", "1", null)) {
        system = before
        writes = 0
        check(s.enable() && s.active && system == "0")
        check(control().enable() && s.check())
        check(s.disable(pause = true) && !s.active && s.wanted && system == before)
        check(s.enable() && system == "0")
        check(control().disable() && system == before && !s.wanted)
        check(writes == if (before == "0") 0 else 4)
    }
    system = "1"
    storage = false
    check(!s.enable() && system == "1")
    storage = true
    writable = false
    check(!s.enable() && !s.wanted && system == "1")
    writable = true
    check(s.enable())
    writable = false
    check(!s.disable() && s.pending && !s.wanted && !s.enable())
    writable = true
    check(control().disable() && system == "1" && state == null)
    check(s.enable())
    system = "1"
    check(!s.check() && !s.wanted && system == "1")
    check(s.enable() && s.disable(true) && s.disable() && !s.wanted)
    println("BannerSwitch OK")
}
