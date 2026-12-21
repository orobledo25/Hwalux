package com.hwalux.launcher

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.drawable.Drawable
import android.os.SystemClock
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.util.Arrays
import java.util.concurrent.Callable
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

/**
 * Iconos ya dibujados, en memoria y en disco (caché de la app).
 *
 * La clave incluye la ruta de instalación del paquete, que cambia con cada actualización, además
 * del tamaño, la forma, el idioma y el modo oscuro: al instalar o actualizar una app solo se
 * dibuja la suya. Lo que no se nota en la clave (un tema de iconos nuevo, por ejemplo) lo corrige
 * [revalidate], que vuelve a dibujar en segundo plano y avisa si algo cambió.
 */
object IconStore {

    /** Una app por resolver. [render] da el nombre y el dibujo reales (lento: abre sus recursos). */
    class Request(val key: String, val render: () -> Pair<String, Drawable>)

    class Entry(val label: String, val icon: Bitmap, val hash: Int, val checkedAt: Long)

    private val mem = ConcurrentHashMap<String, Entry>()
    @Volatile private var last: List<Request> = emptyList()
    @Volatile private var lastPx = 0
    @Volatile private var lastShape = 0

    private fun dir(ctx: Context) = File(ctx.cacheDir, "icons")
    private fun fileOf(ctx: Context, key: String): File {
        val md = java.security.MessageDigest.getInstance("SHA-1").digest(key.toByteArray())
        val sb = StringBuilder()
        for (b in md) sb.append(Character.forDigit((b.toInt() shr 4) and 15, 16)).append(Character.forDigit(b.toInt() and 15, 16))
        return File(dir(ctx), sb.toString())
    }

    /** Entradas en el mismo orden que [reqs]; null si una app no se pudo leer. */
    fun loadAll(ctx: Context, reqs: List<Request>, px: Int, shape: Int): List<Entry?> {
        dir(ctx).mkdirs()
        val pool = Executors.newFixedThreadPool(4)
        val out = ArrayList<Entry?>(reqs.size)
        try {
            val jobs = reqs.map { r ->
                pool.submit(Callable<Entry?> {
                    mem[r.key] ?: (read(ctx, r.key) ?: draw(ctx, r, px, shape))?.also { e -> mem[r.key] = e }
                })
            }
            for (j in jobs) out.add(try { j.get() } catch (_: Throwable) { null })
        } finally { pool.shutdown() }
        last = reqs; lastPx = px; lastShape = shape
        val keys = HashSet<String>()
        for (r in reqs) keys.add(r.key)
        mem.keys.retainAll(keys)
        return out
    }

    /**
     * Vuelve a dibujar los iconos que no se hayan dibujado desde [since] y borra del disco los
     * que sobran. Devuelve true si alguno cambió. Llamar en segundo plano.
     */
    fun revalidate(ctx: Context, since: Long): Boolean {
        val reqs = last; val px = lastPx; val shape = lastShape
        var changed = false
        val files = HashSet<String>()
        for (r in reqs) {
            files.add(fileOf(ctx, r.key).name)
            val old = mem[r.key] ?: continue
            if (old.checkedAt >= since) continue
            val (label, icon) = try { render(r, px, shape) } catch (_: Throwable) { continue }
            val h = hash(icon)
            if (h == old.hash && label == old.label) {
                mem.replace(r.key, old, Entry(old.label, old.icon, h, SystemClock.elapsedRealtime()))
            } else {
                val e = Entry(label, icon, h, SystemClock.elapsedRealtime())
                if (mem.replace(r.key, old, e)) { write(ctx, r.key, e); changed = true }
            }
        }
        if (reqs.isNotEmpty() && reqs === last) dir(ctx).listFiles()?.forEach { f -> if (!files.contains(f.name)) f.delete() }
        return changed
    }

    private fun render(r: Request, px: Int, shape: Int): Pair<String, Bitmap> {
        val (label, d) = r.render()
        return Pair(label, IconShaper.render(d, px, shape))
    }

    private fun draw(ctx: Context, r: Request, px: Int, shape: Int): Entry? = try {
        val (label, icon) = render(r, px, shape)
        val e = Entry(label, icon, hash(icon), SystemClock.elapsedRealtime())
        write(ctx, r.key, e)
        e
    } catch (_: Throwable) { null }

    /** Huella de los píxeles originales (el PNG puede variar ±1 por la transparencia). */
    private fun hash(b: Bitmap): Int {
        val a = ByteArray(b.byteCount)
        b.copyPixelsToBuffer(ByteBuffer.wrap(a))
        return Arrays.hashCode(a)
    }

    private fun read(ctx: Context, key: String): Entry? {
        val f = fileOf(ctx, key)
        if (!f.exists()) return null
        return try {
            DataInputStream(BufferedInputStream(FileInputStream(f), 1 shl 16)).use { s ->
                if (s.readUTF() != key) return null
                val label = s.readUTF(); val h = s.readInt()
                val b = BitmapFactory.decodeStream(s) ?: return null
                Entry(label, b, h, 0L)
            }
        } catch (_: Throwable) { null }
    }

    /** Escribe aparte y renombra: un corte a medias nunca deja un icono roto. */
    private fun write(ctx: Context, key: String, e: Entry) {
        val f = fileOf(ctx, key)
        val tmp = File(f.path + ".${Thread.currentThread().id}.tmp")
        try {
            DataOutputStream(BufferedOutputStream(FileOutputStream(tmp), 1 shl 16)).use { s ->
                s.writeUTF(key); s.writeUTF(e.label); s.writeInt(e.hash)
                e.icon.compress(Bitmap.CompressFormat.PNG, 100, s)
            }
            if (!tmp.renameTo(f)) tmp.delete()
        } catch (_: Throwable) { tmp.delete() }
    }
}
