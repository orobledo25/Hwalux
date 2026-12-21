package com.hwalux.launcher

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Profundidad del bloqueo: la persona (o la mascota) de la foto queda delante de la hora, como en iOS.
 * El recorte lo hace Hwalux en el teléfono, sin internet, con el modelo de segmentación de MediaPipe
 * (selfie_multiclass_256x256, Apache 2.0, con los pesos en int8) sobre LiteRT. Se hace una vez por foto y encuadre
 * y se guarda; luego dibujarlo es poner una imagen encima. Como en iOS, si la persona tapa demasiado la hora,
 * la profundidad no se pone: la hora se ve entera. La edición de tienda no lleva ni el modelo ni el motor.
 */
object Depth {
    const val OK = 0; const val NO_PHOTO = 1; const val NO_ONE = 2; const val NO_MODEL = 3; const val FAILED = 4; const val TOO_MUCH = 5
    /** Si la persona tapa más que esto de la hora, no se pone delante: no se leería. */
    const val LIMIT = 0.4f
    // En la raíz de assets: aapt2 en Windows guarda las subcarpetas con «\» y Android no las encontraría.
    private const val MODEL = "depth-segmenter.tflite"
    private const val N = 256

    // Otros nombres que los de la 1.0.83, cuyo recorte se elegía a mano y guardaba otras cosas.
    private fun prefs(ctx: Context) = ctx.getSharedPreferences("hwalux_depth_auto", Context.MODE_PRIVATE)
    private fun file(ctx: Context) = File(ctx.filesDir, "depth_person.png")
    /** Qué foto y qué parte de ella: si cambia la foto o el encuadre, el recorte se rehace. */
    private fun stamp(c: Wallpaper.Cut) = "${c.file.lastModified()}|${c.file.length()}|${c.l}|${c.t}|${c.w}|${c.h}|${c.sx}|${c.sy}"

    /** Esta edición lleva el modelo (la de tienda no). */
    fun available(ctx: Context) = try { ctx.assets.list("")?.contains(MODEL) == true } catch (_: Throwable) { false }
    fun on(ctx: Context) = prefs(ctx).getBoolean("on", false)
    fun setOn(ctx: Context, v: Boolean) { prefs(ctx).edit().putBoolean("on", v).apply(); forget() }
    /** Hay recorte hecho para la foto y el encuadre de ahora (aunque no saliera nadie). */
    fun has(ctx: Context): Boolean { val c = Wallpaper.lockCut(ctx) ?: return false; return prefs(ctx).getString("stamp", null) == stamp(c) }
    /** Con lo último que se midió: hay persona, pero tapa demasiado la hora. Sin cuentas, para los Ajustes. */
    fun hides(ctx: Context) = has(ctx) && !prefs(ctx).getBoolean("empty", false) && prefs(ctx).getFloat("cover", 0f) > LIMIT

    /** La hora en reposo, en partes de la pantalla (de 0 a 1), con el estilo y el tamaño de ahora. */
    fun clockArea(ctx: Context, look: LockLook = LockLook.load(ctx)): RectF {
        val s = Wallpaper.screen(ctx); val w = min(s.width(), s.height()).toFloat(); val h = max(s.width(), s.height()).toFloat()
        val r = LockLook.rest(look, w, h, ctx.resources.displayMetrics.density)
        return RectF(r.left / w, r.top / h, r.right / w, r.bottom / h)
    }

    /** Qué parte de [area] tapa [cut], puesto en ([x], [y]) de una imagen de [w]×[h] que llena la pantalla. */
    private fun cover(cut: Bitmap, x: Int, y: Int, w: Int, h: Int, area: RectF): Float {
        var hit = 0
        for (j in 0 until 24) for (i in 0 until 48) {
            val px = ((area.left + area.width() * (i + 0.5f) / 48f) * w).toInt() - x
            val py = ((area.top + area.height() * (j + 0.5f) / 24f) * h).toInt() - y
            if (px in 0 until cut.width && py in 0 until cut.height && cut.getPixel(px, py) ushr 24 >= 128) hit++
        }
        return hit / (48f * 24f)
    }

    private var held: Bitmap? = null
    private var heldKey = ""
    @Synchronized private fun forget() { held = null; heldKey = "" }

    /**
     * La capa de delante, a la medida de la imagen del bloqueo; null si no hay, está apagada, en la foto no sale nadie
     * o la persona tapa demasiado la hora. Si la foto o el encuadre cambiaron, primero rehace el recorte. Fuera del hilo principal.
     */
    fun front(ctx: Context, /** Un reloj a prueba, sin guardar. */ trial: LockLook? = null): Bitmap? {
        try {
            val c = Wallpaper.lockCut(ctx)
            if (!on(ctx) || c == null) return null
            if (prefs(ctx).getString("stamp", null) != stamp(c) && available(ctx)) make(ctx)
            val p = prefs(ctx)
            if (p.getString("stamp", null) != stamp(c) || p.getBoolean("empty", false) || !file(ctx).exists()) return null
            // El estilo y el tamaño de la hora pueden haber cambiado: lo que tapa se mide cada vez.
            val area = clockArea(ctx, trial ?: LockLook.load(ctx))
            val key = "${stamp(c)}|${p.getLong("made", 0L)}|$area"
            synchronized(this) { if (key == heldKey) return held }
            val cut = BitmapFactory.decodeFile(file(ctx).path) ?: return null
            val x = p.getInt("x", 0); val y = p.getInt("y", 0)
            val cv = cover(cut, x, y, c.w, c.h, area)
            if (trial == null) p.edit().putFloat("cover", cv).apply()
            val out = if (cv > LIMIT) null else Bitmap.createBitmap(c.w, c.h, Bitmap.Config.ARGB_8888).also {
                Canvas(it).drawBitmap(cut, x.toFloat(), y.toFloat(), Paint(Paint.FILTER_BITMAP_FLAG))
                it.prepareToDraw()
            }
            synchronized(this) { held = out; heldKey = key }
            return out
        } catch (_: Throwable) { return null }
    }

    private val making = Any()

    /** Recorta a la persona de la parte de la foto que enseña el bloqueo. Menos de un segundo, fuera del hilo principal. */
    fun make(ctx: Context): Int = synchronized(making) {
        try {
            val c = Wallpaper.lockCut(ctx)
            if (c == null) NO_PHOTO else if (!available(ctx)) NO_MODEL else {
                val key = stamp(c)
                File(ctx.filesDir, "depth_front.png").delete()
                val p = prefs(ctx)
                if (p.getString("stamp", null) == key && (p.getBoolean("empty", false) || file(ctx).exists())) {
                    if (p.getBoolean("empty", false)) NO_ONE else {
                        val cut = BitmapFactory.decodeFile(file(ctx).path)
                        val cv = if (cut == null) 0f else cover(cut, p.getInt("x", 0), p.getInt("y", 0), c.w, c.h, clockArea(ctx))
                        p.edit().putFloat("cover", cv).apply()
                        if (cv > LIMIT) TOO_MUCH else OK
                    }
                } else {
                    val shot = region(c)
                    val m = if (shot == null) null else mask(ctx, shot)
                    val cut = if (shot == null || m == null) null else cutOut(shot, m)
                    when {
                        shot == null || m == null -> FAILED
                        cut == null -> { p.edit().putString("stamp", key).putBoolean("empty", true).apply(); file(ctx).delete(); forget(); NO_ONE }
                        else -> {
                            FileOutputStream(file(ctx)).use { cut.first.compress(Bitmap.CompressFormat.PNG, 100, it) }
                            val cv = cover(cut.first, cut.second, cut.third, c.w, c.h, clockArea(ctx))
                            p.edit().putString("stamp", key).putBoolean("empty", false).putInt("x", cut.second).putInt("y", cut.third)
                                .putFloat("cover", cv).putLong("made", System.currentTimeMillis()).apply()
                            forget(); if (cv > LIMIT) TOO_MUCH else OK
                        }
                    }
                }
            }
        } catch (_: Throwable) { FAILED }
    }

    /** La parte que se ve de la foto, a la medida de la pantalla: de aquí sale el color nítido de la persona. */
    private fun region(c: Wallpaper.Cut): Bitmap? {
        val l = (c.l / c.sx).roundToInt(); val t = (c.t / c.sy).roundToInt()
        val r = ((c.l + c.w) / c.sx).roundToInt(); val b = ((c.t + c.h) / c.sy).roundToInt()
        val dec = BitmapRegionDecoder.newInstance(c.file.path) ?: return null
        try {
            val box = Rect(max(0, l), max(0, t), min(dec.width, r), min(dec.height, b))
            if (box.width() < 8 || box.height() < 8) return null
            val o = BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.ARGB_8888; inSampleSize = 1 }
            while (box.width() / (o.inSampleSize * 2) >= c.w) o.inSampleSize *= 2
            val raw = dec.decodeRegion(box, o) ?: return null
            return if (raw.width == c.w && raw.height == c.h) raw else Bitmap.createScaledBitmap(raw, c.w, c.h, true)
        } finally { dec.recycle() }
    }

    /** A [w]×[h] sin perder detalle: a mitades primero, porque reducir mucho de golpe deja dientes. */
    private fun shrink(b: Bitmap?, w: Int, h: Int): Bitmap? {
        var s = b ?: return null
        while (s.width > w * 2 || s.height > h * 2) s = Bitmap.createScaledBitmap(s, max(w, s.width / 2), max(h, s.height / 2), true)
        return if (s.width == w && s.height == h) s else Bitmap.createScaledBitmap(s, w, h, true)
    }

    /** Probabilidad de que cada punto (en [N]×[N]) sea persona, pelo, ropa o mascota: todo menos el fondo. */
    private fun segment(ctx: Context, small: Bitmap?): FloatArray? {
        if (small == null) return null
        val bytes = ctx.assets.open(MODEL).use { it.readBytes() }
        val model = ByteBuffer.allocateDirect(bytes.size).order(ByteOrder.nativeOrder()).put(bytes); model.rewind()
        val px = IntArray(N * N); small.getPixels(px, 0, N, 0, 0, N, N)
        val input = ByteBuffer.allocateDirect(N * N * 3 * 4).order(ByteOrder.nativeOrder())
        for (p in px) { input.putFloat((p shr 16 and 255) / 127.5f - 1f); input.putFloat((p shr 8 and 255) / 127.5f - 1f); input.putFloat((p and 255) / 127.5f - 1f) }
        input.rewind()
        val output = ByteBuffer.allocateDirect(N * N * 6 * 4).order(ByteOrder.nativeOrder())
        val run = org.tensorflow.lite.Interpreter(model, org.tensorflow.lite.Interpreter.Options().setNumThreads(4))
        try { run.run(input, output) } finally { run.close() }
        output.rewind()
        val f = output.asFloatBuffer(); val fg = FloatArray(N * N); val v = FloatArray(6)
        for (i in 0 until N * N) {
            var m = -Float.MAX_VALUE
            for (k in 0 until 6) { v[k] = f.get(); if (v[k] > m) m = v[k] }
            var sum = 0f; for (k in 0 until 6) sum += kotlin.math.exp(v[k] - m)
            fg[i] = 1f - kotlin.math.exp(v[0] - m) / sum
        }
        return fg
    }

    /** Dónde está la persona en una imagen: de 0 a 255 por punto, en [w]×[h] (como mucho 1024 de lado). */
    class Mask(val a: ByteArray, val w: Int, val h: Int) {
        /** Lo que hay en ([x], [y]), en partes de la imagen (de 0 a 1); 0 fuera de ella. */
        fun at(x: Float, y: Float): Int {
            val i = (x * w).toInt(); val j = (y * h).toInt()
            return if (i in 0 until w && j in 0 until h) a[j * w + i].toInt() and 255 else 0
        }
        /** Qué parte de la imagen ocupa la persona. */
        val part: Float by lazy { var n = 0; for (v in a) if (v.toInt() and 255 >= 128) n++; n / a.size.toFloat() }
        /** La máscara como imagen: solo transparencia, para recortar con ella al dibujar. */
        fun bitmap(): Bitmap = Bitmap.createBitmap(IntArray(w * h) { (a[it].toInt() and 255) shl 24 }, w, h, Bitmap.Config.ARGB_8888)
    }

    /**
     * Dónde está la persona en [photo] (en memoria, no de hardware). La máscara del modelo es pequeña: se amplía,
     * se ajusta a los bordes de verdad de la foto con un filtro guiado y se aprieta un poco hacia dentro para que no
     * quede halo del fondo sobre la hora. Tarda menos de un segundo: fuera del hilo principal.
     */
    fun mask(ctx: Context, photo: Bitmap): Mask? = try {
        val fg = segment(ctx, shrink(photo, N, N))
        if (fg == null) null else {
            val k = min(1f, 1024f / max(photo.width, photo.height))
            val gw = max(8, (photo.width * k).roundToInt()); val gh = max(8, (photo.height * k).roundToInt())
            val guide = shrink(photo, gw, gh)
            if (guide == null) null else {
                val gp = IntArray(gw * gh); guide.getPixels(gp, 0, gw, 0, 0, gw, gh)
                val gray = FloatArray(gw * gh) { val p = gp[it]; ((p shr 16 and 255) * 0.299f + (p shr 8 and 255) * 0.587f + (p and 255) * 0.114f) / 255f }
                val q = guided(gray, upscale(fg, N, N, gw, gh), gw, gh, max(2, (max(gw, gh) / 256f).roundToInt()), 1e-4f)
                Mask(ByteArray(gw * gh) { (((q[it] - 0.6f) * 2.5f + 0.5f).coerceIn(0f, 1f) * 255f).roundToInt().toByte() }, gw, gh)
            }
        }
    } catch (_: Throwable) { null }

    /** Una copia de [photo] de 1024 de lado como mucho, que basta para [mask]: para no guardar la foto entera mientras tanto. */
    fun small(photo: Bitmap): Bitmap? = try {
        val k = min(1f, 1024f / max(photo.width, photo.height))
        shrink(photo, max(8, (photo.width * k).roundToInt()), max(8, (photo.height * k).roundToInt()))
    } catch (_: Throwable) { null }

    /** La persona sobre transparente, recortada a lo que ocupa, y dónde va. null si en la foto no sale nadie. */
    private fun cutOut(shot: Bitmap, m: Mask): Triple<Bitmap, Int, Int>? {
        if (m.part < 0.004f) return null
        val w = shot.width; val h = shot.height
        // La transparencia, ampliada a la medida de la foto; el color, el de la foto tal cual.
        val alpha = IntArray(w * h); Bitmap.createScaledBitmap(m.bitmap(), w, h, true).getPixels(alpha, 0, w, 0, 0, w, h)
        val px = IntArray(w * h); shot.getPixels(px, 0, w, 0, 0, w, h)
        var l = w; var t = h; var r = -1; var b = -1
        for (y in 0 until h) for (x in 0 until w) {
            val i = y * w + x; val a = alpha[i] ushr 24
            if (a < 4) { px[i] = 0; continue }
            px[i] = (a shl 24) or (px[i] and 0xFFFFFF)
            if (x < l) l = x; if (x > r) r = x; if (y < t) t = y; if (y > b) b = y
        }
        if (r < l || b < t) return null
        val cw = r - l + 1; val ch = b - t + 1
        val out = Bitmap.createBitmap(cw, ch, Bitmap.Config.ARGB_8888)
        out.setPixels(px, t * w + l, w, 0, 0, cw, ch)
        return Triple(out, l, t)
    }

    /** Ampliación bilineal, con los puntos en sus centros como al reducir la foto. */
    private fun upscale(src: FloatArray, sw: Int, sh: Int, w: Int, h: Int): FloatArray {
        val out = FloatArray(w * h)
        for (y in 0 until h) {
            val fy = ((y + 0.5f) * sh / h - 0.5f).coerceIn(0f, sh - 1f); val y0 = fy.toInt(); val y1 = min(sh - 1, y0 + 1); val ty = fy - y0
            for (x in 0 until w) {
                val fx = ((x + 0.5f) * sw / w - 0.5f).coerceIn(0f, sw - 1f); val x0 = fx.toInt(); val x1 = min(sw - 1, x0 + 1); val tx = fx - x0
                val a = src[y0 * sw + x0] + (src[y0 * sw + x1] - src[y0 * sw + x0]) * tx
                val b = src[y1 * sw + x0] + (src[y1 * sw + x1] - src[y1 * sw + x0]) * tx
                out[y * w + x] = a + (b - a) * ty
            }
        }
        return out
    }

    /** Media en una caja de lado 2[r]+1 (más pequeña en los bordes), en dos pasadas con suma corrida. */
    private fun box(src: FloatArray, w: Int, h: Int, r: Int): FloatArray {
        val tmp = FloatArray(w * h); val out = FloatArray(w * h)
        for (y in 0 until h) {
            val o = y * w; var s = 0f
            for (x in 0..min(r, w - 1)) s += src[o + x]
            for (x in 0 until w) {
                val lo = x - r; val hi = x + r
                tmp[o + x] = s / (min(w - 1, hi) - max(0, lo) + 1)
                if (hi + 1 < w) s += src[o + hi + 1]
                if (lo >= 0) s -= src[o + lo]
            }
        }
        for (x in 0 until w) {
            var s = 0f
            for (y in 0..min(r, h - 1)) s += tmp[y * w + x]
            for (y in 0 until h) {
                val lo = y - r; val hi = y + r
                out[y * w + x] = s / (min(h - 1, hi) - max(0, lo) + 1)
                if (hi + 1 < h) s += tmp[(hi + 1) * w + x]
                if (lo >= 0) s -= tmp[lo * w + x]
            }
        }
        return out
    }

    /** Filtro guiado (He, Sun y Tang): la máscara [p] sigue los bordes de la imagen en grises [g]. */
    private fun guided(g: FloatArray, p: FloatArray, w: Int, h: Int, r: Int, eps: Float): FloatArray {
        val n = w * h
        val mI = box(g, w, h, r); val mp = box(p, w, h, r)
        val ip = FloatArray(n) { g[it] * p[it] }; val ii = FloatArray(n) { g[it] * g[it] }
        val mIp = box(ip, w, h, r); val mII = box(ii, w, h, r)
        val a = FloatArray(n); val b = FloatArray(n)
        for (i in 0 until n) {
            val cov = mIp[i] - mI[i] * mp[i]; val v = mII[i] - mI[i] * mI[i]
            a[i] = cov / (v + eps); b[i] = mp[i] - a[i] * mI[i]
        }
        val ma = box(a, w, h, r); val mb = box(b, w, h, r)
        return FloatArray(n) { (ma[it] * g[it] + mb[it]).coerceIn(0f, 1f) }
    }
}
