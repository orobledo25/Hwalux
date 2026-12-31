package com.hwalux.launcher

// Las sesiones simuladas no abren reproductores ni necesitan acceso a los avisos.
fun main() {
    val spotify = "com.spotify.music"
    val netflix = "com.netflix.mediaclient"
    val gbox = "com.gbox.android"
    for (pkg in listOf(spotify, "com.google.android.apps.youtube.music", "com.apple.android.music", "com.huawei.music"))
        check(MusicChoice.defaultOn(pkg, false, false))
    check(MusicChoice.defaultOn("local.player", true, false))
    check(!MusicChoice.defaultOn("com.openai.chatgpt", false, false))
    check(!MusicChoice.defaultOn(gbox, true, false))
    check(!MusicChoice.defaultOn(netflix, false, true))
    check(!MusicChoice.defaultOn("com.crunchyroll.crunchyroid", true, true))
    check(!MusicChoice.defaultOn("com.crunchyroll.crunchyroid", false, false))
    check(!MusicChoice.defaultOn("com.google.android.youtube", false, true))
    val song = MusicChoice.Session("a", spotify, false, 100L)
    val other = MusicChoice.Session("b", "com.huawei.music", false, 20L)
    val film = MusicChoice.Session("movie", gbox, true, 200L)
    val allowed = listOf(film, song, other).filter { MusicChoice.defaultOn(it.pkg, false, false) }
    check(MusicChoice.pick(allowed, null, 0) == "a")
    check(MusicChoice.pick(allowed, spotify, 100) == "a")
    check(MusicChoice.pick(listOf(other), spotify, 100) == null)
    check(MusicChoice.pick(listOf(song, other.copy(playing = true)), spotify, 100) == "b")
    check(MusicChoice.pick(listOf(song, other.copy(updated = 200)), spotify, 100) == "b")
    check(MusicChoice.pick(emptyList<MusicChoice.Session<String>>(), spotify, 100) == null)
    println("MusicChoice OK")
}
