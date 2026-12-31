package com.hwalux.launcher

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.AtomicFile
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File

/** Una única ficha privada. Texto e imagen se sustituyen juntos para no mezclar dos canciones tras un cierre. */
internal class LastSongFile(folder: File) {
    private val file = AtomicFile(File(folder, "widget-song"))
    class Entry(val pkg: String, val title: String, val artist: String, val length: Long, val position: Long,
                val updated: Long, val image: Bitmap?)

    fun clear() = file.delete()

    fun read(): Entry? = try {
        DataInputStream(file.openRead().buffered()).use { input ->
            check(input.readInt() == 1)
            val pkg = input.readUTF(); val title = input.readUTF(); val artist = input.readUTF()
            val length = input.readLong(); val position = input.readLong(); val updated = input.readLong()
            val image = if (input.readBoolean()) BitmapFactory.decodeStream(input) else null
            Entry(pkg, title, artist, length, position, updated, image)
        }
    } catch (_: Exception) { null }

    fun write(e: Entry) {
        val out = try { file.startWrite() } catch (_: Exception) { return }
        try {
            val data = DataOutputStream(out.buffered())
            data.writeInt(1)
            data.writeUTF(e.pkg); data.writeUTF(e.title.take(512)); data.writeUTF(e.artist.take(512))
            data.writeLong(e.length); data.writeLong(e.position); data.writeLong(e.updated)
            val art = e.image
            data.writeBoolean(art != null)
            if (art != null) {
                // La carátula del widget es cuadrada. No hace falta guardar el original a tamaño de pantalla.
                val small = if (art.width <= 512) art else Bitmap.createScaledBitmap(art, 512, 512, true)
                check(small.compress(Bitmap.CompressFormat.JPEG, 90, data))
            }
            data.flush()
            file.finishWrite(out)
        } catch (_: Exception) { file.failWrite(out) }
    }
}
