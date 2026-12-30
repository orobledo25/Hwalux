package com.hwalux.launcher

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.database.ContentObserver
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.MediaStore
import android.util.Log
import android.util.Size

/**
 * Las capturas de pantalla hechas con el panel abierto. El sistema las anima en una ventana que queda por debajo de la nuestra, y una
 * ventana de accesibilidad no puede bajar de sitio: parecía que no se había hecho nada. Así que se enseña aquí. Se sabe de ellas porque
 * aparece una imagen nueva en la carpeta de capturas; sin el permiso de fotos no se entera, y no se lee ninguna otra.
 */
internal class Snap(private val ctx: Context, private val d: Float, private val redraw: () -> Unit) {
    private val main = Handler(Looper.getMainLooper())
    private var since = 0L; private var last = -1L; private var on = false
    private val retry1 = Runnable { if (on) Ears.run { look() } }
    private val retry2 = Runnable { if (on) Ears.run { look() } }
    private val retry3 = Runnable { if (on) Ears.run { look() } }
    private val watch = object : ContentObserver(main) {
        override fun onChange(self: Boolean) { ping() }
        override fun onChange(self: Boolean, uri: Uri?) { ping() }
    }
    /** EMUI suele avisar mientras todavía guarda el PNG o con IS_PENDING=1: reintentar unos ms después captura la imagen fiable. */
    private fun ping() {
        if (!on) return
        Ears.run { look() }
        main.removeCallbacks(retry1); main.removeCallbacks(retry2); main.removeCallbacks(retry3)
        main.postDelayed(retry1, 220L)
        main.postDelayed(retry2, 550L)
        main.postDelayed(retry3, 1100L)
    }

    fun start() {
        if (on || ctx.checkSelfPermission(Manifest.permission.READ_MEDIA_IMAGES) != PackageManager.PERMISSION_GRANTED) return
        on = true; since = System.currentTimeMillis() / 1000L - 2L
        try { ctx.contentResolver.registerContentObserver(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, true, watch) } catch (_: Throwable) { on = false }
    }
    fun stop() {
        go.cancel(); flash.cancel(); main.removeCallbacks(leave)
        main.removeCallbacks(retry1); main.removeCallbacks(retry2); main.removeCallbacks(retry3)
        shader = null; uri = null
        if (on) { on = false; ctx.contentResolver.unregisterContentObserver(watch) }
    }
    private fun look() {
        val t0 = SystemClock.uptimeMillis()
        val all = MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        val sel = "(${MediaStore.Images.Media.DATE_ADDED} >= ? OR ${MediaStore.Images.Media.DATE_MODIFIED} >= ?) AND (${MediaStore.Images.Media.RELATIVE_PATH} LIKE ? OR ${MediaStore.Images.Media.DISPLAY_NAME} LIKE ?)"
        val args = arrayOf(since.toString(), since.toString(), "%Screenshots%", "Screenshot%")
        val id = ctx.contentResolver.query(all, arrayOf(MediaStore.Images.Media._ID), sel, args, "${MediaStore.Images.Media._ID} DESC")
            ?.use { if (it.moveToFirst()) it.getLong(0) else -1L } ?: -1L
        if (id < 0L || id == last) return
        val u = ContentUris.withAppendedId(all, id)
        val b = decode(u) ?: return
        last = id
        main.removeCallbacks(retry1); main.removeCallbacks(retry2); main.removeCallbacks(retry3)
        Log.i(Shade.TAG, "captura nueva, su imagen en ${SystemClock.uptimeMillis() - t0} ms")
        main.post { if (on) show(b, u) }
    }
    private fun decode(u: Uri): Bitmap? {
        try { return ctx.contentResolver.loadThumbnail(u, Size((150 * d).toInt(), (330 * d).toInt()), null) } catch (_: Throwable) { }
        // Si MediaProvider aún no generó miniatura para el PNG recién guardado, leemos una copia reducida directo del stream.
        return try {
            val opts = BitmapFactory.Options().apply { inSampleSize = 4 }
            ctx.contentResolver.openInputStream(u)?.use { BitmapFactory.decodeStream(it, null, opts) }
        } catch (_: Throwable) { null }
    }

    // ---------------- La animación ----------------

    private var shader: BitmapShader? = null; private var wide = 0f; private var high = 0f
    var uri: Uri? = null; private set
    /** De la pantalla entera (0) a su esquina (1), y fuera por la izquierda (2). */
    private var p = 0f; private var white = 0f
    private val go = Spring { v -> p = v; redraw() }; private val flash = Spring { v -> white = v; redraw() }
    private val leave = Runnable { go.start(p, 2f, 0f, 0.42f, 1f, 0.004f) { shader = null; uri = null; redraw() } }
    val box = RectF()

    private fun show(b: Bitmap, u: Uri) {
        shader = BitmapShader(b, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply { filterMode = BitmapShader.FILTER_MODE_LINEAR }; wide = b.width.toFloat(); high = b.height.toFloat(); uri = u
        main.removeCallbacks(leave); flash.start(0.8f, 0f, 0f, 0.40f, 1f, 0.004f); go.start(0f, 1f, 0f, 0.46f, 0.84f, 0.002f); main.postDelayed(leave, REST)
    }
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val rim = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; setShadowLayer(14f * d, 0f, 4f * d, 0x50000000) }
    private val m = Matrix()

    fun draw(c: Canvas, w: Int, h: Int) {
        val s = shader ?: return
        val k = p.coerceAtMost(1.05f); val away = (p - 1f).coerceIn(0f, 1f).let { if (p > 1.05f || !go.isRunning || go.target == 2f) it else 0f }
        val tw = 92f * d; val th = tw * high / wide.coerceAtLeast(1f); val l = 18f * d; val t = h - 34f * d - th
        box.set(l * k, t * k, w + (l + tw - w) * k, h + (t + th - h) * k); box.offset(-away * (tw + 40f * d), 0f)
        val q = 16f * d * k.coerceIn(0f, 1f); val edge = 3f * d * k.coerceIn(0f, 1f)
        c.drawRoundRect(box.left - edge, box.top - edge, box.right + edge, box.bottom + edge, q + edge, q + edge, rim)
        m.setScale(box.width() / wide, box.height() / high); m.postTranslate(box.left, box.top); s.setLocalMatrix(m); paint.shader = s
        c.drawRoundRect(box, q, q, paint)
        if (white > 0f) c.drawColor((255 * white).toInt().coerceIn(0, 255) shl 24 or 0xFFFFFF)
    }
    /** El dedo la toca: se abre. */
    fun hit(x: Float, y: Float) = shader != null && p >= 0.9f && box.contains(x, y)
    private companion object { const val REST = 2600L }
}
