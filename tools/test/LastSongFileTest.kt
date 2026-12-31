package com.hwalux.launcher

import android.graphics.Bitmap
import java.io.File

// Cada fase se ejecuta en un proceso distinto, siempre en un directorio temporal de prueba.
fun main(args: Array<String>) {
    val directory = File(args[0])
    check(directory.name == "hwalux-song-check" && directory.isDirectory)
    val store = LastSongFile(directory)
    when (args[1]) {
        "save" -> {
            check(store.read() == null)
            val b = Bitmap.createBitmap(720, 720, Bitmap.Config.ARGB_8888)
            b.eraseColor(0xFF5658DA.toInt())
            store.write(LastSongFile.Entry("app.a", "🎵 Uno", "Prueba", 180000, 12345, 60000, b))
        }
        "replace" -> {
            val e = checkNotNull(store.read())
            check(e.title == "🎵 Uno" && e.artist == "Prueba" && e.pkg == "app.a")
            check(e.position == 12345L && e.length == 180000L && e.updated == 60000L)
            check(e.image?.width == 512 && e.image.height == 512)
            store.write(LastSongFile.Entry("app.b", "Dos", "", 40000, 0, 70000, null))
        }
        "clear" -> {
            val e = checkNotNull(store.read())
            check(e.pkg == "app.b" && e.title == "Dos" && e.image == null)
            check(directory.listFiles()?.size == 1)
            store.clear()
            check(store.read() == null && directory.listFiles()?.isEmpty() == true)
        }
        else -> error("Falta la fase de prueba")
    }
    println("LastSongFile " + args[1] + " OK")
}
