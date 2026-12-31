package com.hwalux.launcher

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.ColorSpace
import android.graphics.ImageDecoder
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PathMeasure
import android.graphics.Shader
import android.graphics.Typeface
import android.net.Uri
import android.widget.RemoteViews
import java.io.File
import java.io.FileOutputStream
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** Una foto elegida, recortada con una forma. Se guarda una copia reducida: así no hace falta permiso para ver las demás. */
class PhotoWidget : AppWidgetProvider() {
    override fun onUpdate(ctx: Context, awm: AppWidgetManager, ids: IntArray) {
        // En otros launchers solo abre Hwalux: la foto se elige en su escritorio.
        val v = RemoteViews(ctx.packageName, ctx.resources.getIdentifier("photo_widget", "layout", "com.hwalux.launcher"))
        v.setOnClickPendingIntent(ctx.resources.getIdentifier("ph_root", "id", "com.hwalux.launcher"),
            PendingIntent.getActivity(ctx, 14, HomeActivity.open(ctx), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE))
        awm.updateAppWidget(ids, v)
    }

    /** Al quitarlo, su copia de la foto se va con él. */
    override fun onDeleted(ctx: Context, ids: IntArray) {
        val e = prefs(ctx).edit()
        for (id in ids) { file(ctx, id).delete(); e.remove("shape_$id") }
        e.apply()
    }

    companion object {
        const val ARCH = 0; const val PILL = 1; const val FLOWER = 2; const val STONE = 3
        val SHAPES: List<String> get() = listOf(L("Arco", "Arch"), L("Cápsula", "Pill"), L("Flor", "Flower"), L("Piedra", "Pebble"))
        private const val SIDE = 1600f

        private fun prefs(ctx: Context) = ctx.getSharedPreferences("hwalux_photos", Context.MODE_PRIVATE)
        fun file(ctx: Context, id: Int) = File(ctx.filesDir, "foto-widget-$id.jpg")

        /** La elegida, o -1: la que mejor le va a su tamaño. */
        fun shape(ctx: Context, id: Int) = prefs(ctx).getInt("shape_$id", -1)
        fun setShape(ctx: Context, id: Int, v: Int) { prefs(ctx).edit().putInt("shape_$id", v).apply(); PhotoView.reload(id) }
        fun suits(w: Float, h: Float) = if (h > w * 1.15f) ARCH else if (w > h * 1.15f) PILL else FLOWER

        /** Para quién es la foto que se está eligiendo. Guardado: mientras se elige, Android puede cerrar el launcher. */
        fun waiting(ctx: Context) = prefs(ctx).getInt("waiting", -1)
        fun wait(ctx: Context, id: Int) { prefs(ctx).edit().putInt("waiting", id).commit() }

        /** Guarda una copia reducida de [uri]. Fuera del hilo principal. */
        fun save(ctx: Context, id: Int, uri: Uri): Boolean {
            val part = File(ctx.filesDir, "foto-widget-$id.tmp")
            return try {
                val b = decode(ImageDecoder.createSource(ctx.contentResolver, uri)) { w, h -> min(1f, SIDE / max(w, h)) }
                // Primero aparte: si falla a medias, se queda la que había.
                FileOutputStream(part).use { b.compress(Bitmap.CompressFormat.JPEG, 92, it) } && part.renameTo(file(ctx, id))
            } catch (_: Throwable) { false } finally { part.delete() }
        }

        /** La de [id], justo para cubrir [w] × [h]. */
        fun load(ctx: Context, id: Int, w: Int, h: Int): Bitmap? = try {
            val f = file(ctx, id)
            if (!f.exists()) null else decode(ImageDecoder.createSource(f)) { iw, ih -> min(1f, max(w / iw, h / ih)) }.let { it.copy(Bitmap.Config.HARDWARE, false) ?: it }
        } catch (_: Throwable) { null }

        private fun decode(src: ImageDecoder.Source, scale: (Float, Float) -> Float): Bitmap {
            val b = ImageDecoder.decodeBitmap(src) { dec, info, _ ->
                val w = info.size.width.toFloat(); val h = info.size.height.toFloat(); val k = scale(w, h)
                dec.setTargetSize((w * k).roundToInt().coerceAtLeast(1), (h * k).roundToInt().coerceAtLeast(1))
                dec.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                dec.setTargetColorSpace(ColorSpace.get(ColorSpace.Named.SRGB))
            }
            // Una foto HDR pondría toda la pantalla en ese modo, y parpadea.
            try { if (b.hasGainmap()) { val m = if (b.isMutable) b else b.copy(Bitmap.Config.ARGB_8888, true); m.gainmap = null; return m } } catch (_: Throwable) { }
            return b
        }

        /** El contorno de la forma en [w] × [h]. Todas se adaptan: en alto, en ancho o en cuadrado. */
        fun outline(shape: Int, w: Float, h: Float, corner: Float, out: Path) {
            out.reset()
            when (shape) {
                ARCH -> {
                    val c = min(corner, min(w, h) / 2f); val r = min(w / 2f, h - c)
                    out.addRoundRect(0f, 0f, w, h, floatArrayOf(r, r, r, r, c, c, c, c), Path.Direction.CW)
                }
                PILL -> { val r = min(w, h) / 2f; out.addRoundRect(0f, 0f, w, h, r, r, Path.Direction.CW) }
                FLOWER -> {
                    // Pétalos iguales repartidos por el borde de una cápsula: al alargarla salen más, no se estiran.
                    val a = min(w, h) * 0.032f; val r = min(w, h) / 2f - a
                    val base = Path().apply { addRoundRect(a, a, w - a, h - a, r, r, Path.Direction.CW) }
                    val m = PathMeasure(base, true); val len = m.length
                    val petals = max(6, (len / (min(w, h) * 0.345f)).roundToInt()); val n = petals * 14
                    val p = FloatArray(2); val t = FloatArray(2)
                    for (i in 0 until n) {
                        if (!m.getPosTan(len * i / n, p, t)) continue
                        val o = a * cos(2.0 * PI * petals * i / n).toFloat()
                        val x = p[0] + t[1] * o; val y = p[1] - t[0] * o
                        if (i == 0) out.moveTo(x, y) else out.lineTo(x, y)
                    }
                    out.close()
                }
                // Cada esquina con su propia curva: parece un canto rodado.
                else -> out.addRoundRect(0f, 0f, w, h, floatArrayOf(w * 0.62f, h * 0.56f, w * 0.38f, h * 0.36f, w * 0.60f, h * 0.64f, w * 0.40f, h * 0.44f), Path.Direction.CW)
            }
        }
    }
}

/** Quieta: solo se dibuja al cambiar la foto, la forma o el tamaño. */
class PhotoView(ctx: Context) : LiveView(ctx) {
    /** El widget al que pertenece; -1 en las muestras. */
    var owner = -1
        set(v) { if (field != v) { field = v; load() } }
    private var photo: Bitmap? = null
    private var has = false
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val rim = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; color = 0x38FFFFFF }
    private val mark = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND; color = 0xFFFFFFFF.toInt() }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Typeface.create(Typeface.DEFAULT, 600, false); color = 0xFFFFFFFF.toInt(); textAlign = Paint.Align.CENTER }
    private val path = Path(); private val glyph = Path(); private val fit = Matrix()

    init { setOnClickListener { if (owner >= 0) HomeActivity.current?.photoTapped(owner, has) } }

    override fun onAttachedToWindow() { super.onAttachedToWindow(); SHOWN.add(this) }
    override fun onDetachedFromWindow() { super.onDetachedFromWindow(); SHOWN.remove(this) }
    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) { super.onSizeChanged(w, h, ow, oh); shaped = false; load() }

    private var turn = 0
    private fun load() {
        val w = width; val h = height; val who = owner
        if (who < 0) return
        shaped = false
        has = PhotoWidget.file(context, who).exists()
        contentDescription = if (has) L("Foto", "Photo") else L("Foto: toca para elegirla", "Photo: tap to choose it")
        invalidate()
        if (w <= 0 || h <= 0) return
        val mine = ++turn; val app = context.applicationContext
        Thread {
            val b = PhotoWidget.load(app, who, w, h)
            // Con otra petición detrás, esta ya no vale.
            post { if (mine == turn) { photo = b; has = b != null; shaped = false; invalidate() } }
        }.start()
    }

    override fun step(dt: Float) = false

    private var shaped = false; private var shapedCorner = 0f
    override fun paint(c: Canvas, soft: Shader) {
        val w = width.toFloat(); val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        if (!shaped || shapedCorner != corner) { shaped = true; shapedCorner = corner; shape(w, h) }
        c.drawPath(path, fill)
        // Medio trazo queda fuera: el filo sigue la forma por dentro.
        rim.strokeWidth = 1.6f * d
        c.save(); c.clipPath(path); c.drawPath(path, rim); c.restore()
        if (!has) invite(c, w, h)
    }

    private fun shape(w: Float, h: Float) {
        val s = if (owner >= 0) PhotoWidget.shape(context, owner) else -1
        PhotoWidget.outline(if (s < 0) PhotoWidget.suits(w, h) else s, w, h, corner, path)
        val b = photo
        fill.shader = if (b == null) LinearGradient(0f, 0f, w, h, intArrayOf(0xFF5B8CFF.toInt(), 0xFF7A6BFF.toInt(), 0xFFA66BFF.toInt()), null, Shader.TileMode.CLAMP)
            else BitmapShader(b, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).also {
                val k = max(w / b.width, h / b.height)
                fit.setScale(k, k)
                // Lo que sobra se quita más por abajo: las caras suelen estar arriba.
                fit.postTranslate((w - b.width * k) / 2f, (h - b.height * k) * 0.38f)
                it.setLocalMatrix(fit)
            }
    }

    /** Todavía sin foto: qué es y qué hacer. */
    private fun invite(c: Canvas, w: Float, h: Float) {
        val u = min(w, h) / 150f; val x = w / 2f; val y = h / 2f - 11f * u
        mark.strokeWidth = 3.4f * u
        c.drawRoundRect(x - 23f * u, y - 18f * u, x + 23f * u, y + 18f * u, 7f * u, 7f * u, mark)
        glyph.reset(); glyph.moveTo(x - 21f * u, y + 11f * u); glyph.lineTo(x - 7f * u, y - 3f * u); glyph.lineTo(x + 4f * u, y + 8f * u); glyph.lineTo(x + 11f * u, y + 1f * u); glyph.lineTo(x + 21f * u, y + 10f * u)
        c.drawPath(glyph, mark)
        c.drawCircle(x + 9f * u, y - 8f * u, 3f * u, mark)
        text.textSize = 14.5f * u
        c.drawText(L("Elegir foto", "Choose photo"), x, y + 41f * u, text)
    }

    companion object {
        /** Los que hay puestos ahora, en el escritorio o en el panel. */
        private val SHOWN = LinkedHashSet<PhotoView>()
        /** La forma que se ve en [id]: la elegida o la de su tamaño. */
        fun shapeOf(ctx: Context, id: Int): Int {
            val s = PhotoWidget.shape(ctx, id); if (s >= 0) return s
            val v = SHOWN.firstOrNull { it.owner == id } ?: return PhotoWidget.FLOWER
            return PhotoWidget.suits(v.width.toFloat(), v.height.toFloat())
        }
        fun reload(id: Int) { for (v in SHOWN.toList()) if (v.owner == id) v.load() }
    }
}
