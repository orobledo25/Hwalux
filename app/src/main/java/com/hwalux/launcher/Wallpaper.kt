package com.hwalux.launcher

import android.app.WallpaperManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.ColorSpace
import android.graphics.ImageDecoder
import android.graphics.Paint
import android.graphics.Picture
import android.graphics.RuntimeShader
import android.net.Uri
import java.io.File
import java.io.FileOutputStream
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Fondo del escritorio: la luz inmersiva animada (por defecto), un fondo de cristal calculado en los colores de la
 * paleta, o una foto elegida de la galería. El cristal los desenfoca y refracta igual que la luz.
 *
 * Hay dos: el principal, que es el del escritorio y el que se ve detrás de las apps recientes, y el del bloqueo, que es
 * el mismo mientras no se elija otro. Los colores son comunes a los dos.
 */
object Wallpaper {
    private const val FILE = "hwalux_wallpaper"
    const val MODE_LIGHT = 0
    const val MODE_PHOTO = 1
    const val MODE_SCENE = 2
    /** Número y nombre de cada fondo de cristal. El 1 y el 2 (acanalado y seda) se retiraron: quien los tuviera vuelve a la luz de su paleta. */
    val SCENES get() = listOf(0 to L("Horizonte", "Horizon"), 3 to L("Láminas", "Sheets"), 4 to L("Órbitas", "Orbits"), 5 to L("Cintas", "Ribbons"), 6 to L("Dunas", "Dunes"))
    private fun known(i: Int) = i == 0 || i in 3..6

    private fun prefs(ctx: Context) = ctx.getSharedPreferences(FILE, Context.MODE_PRIVATE)
    private fun photoFile(ctx: Context, lock: Boolean = false) = File(ctx.filesDir, if (lock) "wallpaper_lock.jpg" else "wallpaper.jpg")

    fun mode(ctx: Context): Int = when (prefs(ctx).getInt("mode", MODE_LIGHT)) { MODE_PHOTO -> if (photoFile(ctx).exists()) MODE_PHOTO else MODE_LIGHT; MODE_SCENE -> if (known(prefs(ctx).getInt("scene", 0))) MODE_SCENE else MODE_LIGHT; else -> MODE_LIGHT }
    /** Cuál de [SCENES]. */
    fun scene(ctx: Context): Int = prefs(ctx).getInt("scene", 0).takeIf { known(it) } ?: 0
    fun setScene(ctx: Context, i: Int) = prefs(ctx).edit().putInt("scene", i).putInt("mode", MODE_SCENE).apply()
    /** La imagen del fondo, sea foto o de cristal; null con la luz. Fuera del hilo principal. */
    fun picture(ctx: Context): Bitmap? = when (mode(ctx)) { MODE_PHOTO -> loadPhoto(ctx); MODE_SCENE -> scenePicture(ctx); else -> null }
    fun setMode(ctx: Context, m: Int) = prefs(ctx).edit().putInt("mode", m).apply()
    /** Mover la foto al cambiar de página, en vez de encuadrarla en una sola pantalla. */
    fun roams(ctx: Context) = prefs(ctx).getBoolean("roam", false)
    fun setRoams(ctx: Context, on: Boolean) = prefs(ctx).edit().putBoolean("roam", on).apply()
    fun hasPhoto(ctx: Context) = photoFile(ctx).exists()
    /** Cambia con cada foto, con su encuadre y al pasar a moverla con las páginas (para recargarla). */
    fun version(ctx: Context): Long = if (mode(ctx) == MODE_SCENE) sceneKey(ctx) else prefs(ctx).getLong("ver", 0L) * 2L + (if (roams(ctx)) 1L else 0L)

    /** Todo de lo que depende un fondo de cristal, en un número que no coincide con el de ninguna foto. */
    private fun sceneKey(ctx: Context, kind: Int = scene(ctx)): Long = -1000L - ((kind * 100L + Palettes.index(ctx)) * 1000L + Palettes.levelPct(ctx)) * 2L - (if (Prefs.isDark(ctx)) 1L else 0L)
    private var made: Bitmap? = null
    private var madeKey = 0L

    // ---------------- Bloqueo ----------------

    const val FOLLOW = -1
    private fun lockRaw(ctx: Context): Int { val m = prefs(ctx).getInt("lock_mode", FOLLOW); return if (m !in MODE_LIGHT..MODE_SCENE || m == MODE_PHOTO && !photoFile(ctx, true).exists()) FOLLOW else if (m == MODE_SCENE && !known(prefs(ctx).getInt("lock_scene", 0))) MODE_LIGHT else m }
    /** El bloqueo enseña el principal, sea cual sea. */
    fun lockFollows(ctx: Context) = lockRaw(ctx) == FOLLOW
    /** Lo lleva Hwalux: con su reloj o porque se eligió un fondo para él. Si no, es cosa del teléfono. */
    fun lockOurs(ctx: Context) = prefs(ctx).getBoolean("lock_sys", false) || Edition.hasGesture(ctx) && LockActivity.wanted(ctx)
    fun lockMode(ctx: Context): Int = lockRaw(ctx).let { if (it == FOLLOW) mode(ctx) else it }
    fun lockScene(ctx: Context): Int = if (lockFollows(ctx)) scene(ctx) else prefs(ctx).getInt("lock_scene", 0).takeIf { known(it) } ?: 0
    /** A partir de aquí también es el fondo de bloqueo del teléfono. */
    private fun lockEdit(ctx: Context, mode: Int) = prefs(ctx).edit().putInt("lock_mode", mode).putBoolean("lock_sys", true)
    fun setLockScene(ctx: Context, i: Int) { lockEdit(ctx, if (i < 0) MODE_LIGHT else MODE_SCENE).putInt("lock_scene", max(0, i)).apply() }
    @Synchronized fun followMain(ctx: Context) { lockEdit(ctx, FOLLOW).commit(); photoFile(ctx, true).delete(); held = null }
    /** El bloqueo se queda con lo que enseña ahora aunque cambie el principal. Fuera del hilo principal. */
    fun detach(ctx: Context): Boolean = try {
        if (lockFollows(ctx)) {
            val p = prefs(ctx); val m = mode(ctx)
            if (m == MODE_PHOTO) photoFile(ctx).copyTo(photoFile(ctx, true), overwrite = true)
            p.edit().putInt("lock_mode", m).putInt("lock_scene", scene(ctx)).putLong("lock_ver", System.currentTimeMillis())
                .putInt("lock_frame_zoom", p.getInt("frame_zoom", 1000)).putInt("lock_frame_x", p.getInt("frame_x", 5000)).putInt("lock_frame_y", p.getInt("frame_y", 5000)).commit()
        } else true
    } catch (_: Throwable) { false }

    /** Un fondo del bloqueo a prueba, sin guardar: el del escritorio ([FOLLOW]), la luz, una foto o uno de cristal, y la paleta de los dos fondos. */
    data class LockWall(val mode: Int, val scene: Int, val palette: Int) {
        fun shows(ctx: Context) = if (mode == FOLLOW) Wallpaper.mode(ctx) else mode
    }
    fun lockWall(ctx: Context) = LockWall(lockRaw(ctx), prefs(ctx).getInt("lock_scene", 0), Palettes.index(ctx))
    /** Hay una foto propia del bloqueo a la que volver, aunque ahora enseñe otra cosa. */
    fun hasLockPhoto(ctx: Context) = photoFile(ctx, true).exists()
    /** La imagen de [w]; null con la luz. Fuera del hilo principal. */
    fun trial(ctx: Context, w: LockWall): Bitmap? = when (w.shows(ctx)) {
        MODE_SCENE -> makeScene(ctx, if (w.mode == FOLLOW) scene(ctx) else w.scene, w.palette)
        MODE_PHOTO -> loadPhoto(ctx, w.mode != FOLLOW, false)
        else -> null
    }
    /** Guarda [w] como el fondo del bloqueo. */
    fun putLock(ctx: Context, w: LockWall) {
        if (w.palette != Palettes.index(ctx)) Palettes.setIndex(ctx, w.palette)
        val now = lockWall(ctx)
        if (w.mode != now.mode || w.mode == MODE_SCENE && w.scene != now.scene) when (w.mode) {
            FOLLOW -> followMain(ctx)
            MODE_PHOTO -> lockEdit(ctx, MODE_PHOTO).commit()
            else -> setLockScene(ctx, if (w.mode == MODE_LIGHT) -1 else w.scene)
        }
        keepLock(ctx)
    }

    private const val HOLD = "lock_was"
    private fun wasFile(ctx: Context) = File(ctx.filesDir, "wallpaper_lock_was.jpg")
    /** Al encuadrar una foto se pone ya: antes se aparta lo que había, para poder cancelar. Fuera del hilo principal. */
    @Synchronized fun holdLock(ctx: Context) {
        val p = prefs(ctx); if (p.contains(HOLD)) return
        val f = photoFile(ctx, true); wasFile(ctx).delete()
        try { if (f.exists()) f.copyTo(wasFile(ctx), overwrite = true) } catch (_: Throwable) { }
        p.edit().putString(HOLD, listOf(p.getInt("lock_mode", FOLLOW), p.getInt("lock_frame_zoom", 1000), p.getInt("lock_frame_x", 5000), p.getInt("lock_frame_y", 5000),
            if (p.getBoolean("lock_sys", false)) 1 else 0, if (Depth.on(ctx)) 1 else 0).joinToString(",")).commit()
    }
    fun lockHeld(ctx: Context) = prefs(ctx).contains(HOLD)
    /** Se queda lo nuevo. */
    @Synchronized fun keepLock(ctx: Context) { if (lockHeld(ctx)) prefs(ctx).edit().remove(HOLD).commit(); wasFile(ctx).delete() }
    /** Vuelve lo que había. */
    @Synchronized fun undoLock(ctx: Context) {
        val p = prefs(ctx); val v = p.getString(HOLD, null)?.split(',')?.mapNotNull { it.toIntOrNull() } ?: return
        val f = photoFile(ctx, true); f.delete(); if (wasFile(ctx).exists()) wasFile(ctx).renameTo(f)
        val e = p.edit().remove(HOLD).putLong("lock_ver", System.currentTimeMillis())
        if (v.size == 6) { e.putInt("lock_mode", v[0]).putInt("lock_frame_zoom", v[1]).putInt("lock_frame_x", v[2]).putInt("lock_frame_y", v[3]).putBoolean("lock_sys", v[4] == 1); if (Depth.on(ctx) != (v[5] == 1)) Depth.setOn(ctx, v[5] == 1) }
        e.commit(); held = null
    }

    private var held: Bitmap? = null
    private var heldKey = 0L
    private var shared: java.lang.ref.WeakReference<Bitmap>? = null
    private var sharedKey = 0L
    /** El que tiene puesto el escritorio: si el bloqueo enseña el mismo, no hace falta otra copia. */
    @Synchronized fun share(key: Long, b: Bitmap?) { shared = b?.let { java.lang.ref.WeakReference(it) }; sharedKey = key; if (b != null && heldKey == key) held = null }
    private fun lockKey(ctx: Context): Long = if (lockMode(ctx) == MODE_SCENE) sceneKey(ctx, lockScene(ctx)) else if (lockFollows(ctx)) prefs(ctx).getLong("ver", 0L) * 2L else Long.MIN_VALUE / 2 + prefs(ctx).getLong("lock_ver", 0L)
    /** La imagen del bloqueo si ya está a mano; si no, hay que pedir [lockPicture]. */
    @Synchronized fun lockReady(ctx: Context): Bitmap? { val k = lockKey(ctx); return if (heldKey == k && held != null) held else if (sharedKey == k) shared?.get() else null }
    /** La imagen del bloqueo, sea foto o de cristal; null con la luz. Fuera del hilo principal. */
    fun lockPicture(ctx: Context): Bitmap? {
        val m = lockMode(ctx); if (m == MODE_LIGHT) { synchronized(this) { held = null }; return null }
        lockReady(ctx)?.let { return it }
        val k = lockKey(ctx)
        val b = if (m == MODE_SCENE) makeScene(ctx, lockScene(ctx)) else loadPhoto(ctx, !lockFollows(ctx), false)
        synchronized(this) { held = b; heldKey = k }
        return b
    }

    /** El último calculado sirve mientras no cambien los colores, la intensidad o el tono. */
    @Synchronized private fun scenePicture(ctx: Context): Bitmap? {
        val key = sceneKey(ctx)
        made?.let { if (madeKey == key) return it }
        return makeScene(ctx, scene(ctx))?.also { made = it; madeKey = key }
    }
    private fun makeScene(ctx: Context, kind: Int, palette: Int = Palettes.index(ctx)): Bitmap? = try {
            val b = screen(ctx)
            val s = RuntimeShader(Shaders.SCENE)
            // Horizonte es simétrico y va centrado; el resto se genera más ancho para desplazarse al cambiar de página.
            val w = if (kind == 0) b.width() else (b.width() * 1.15f).toInt(); val h = b.height()
            paintScene(s, w.toFloat(), h.toFloat(), kind, palette, Palettes.level, Prefs.isDark(ctx))
            render(s, w, h)
        } catch (_: Throwable) { null }

    /** Cada fondo de cristal tiene su día y su noche: antes eran siempre oscuros, y con el tema claro no cambiaba nada. */
    fun paintScene(s: RuntimeShader, w: Float, h: Float, kind: Int, palette: Int, level: Float, dark: Boolean) {
        s.setFloatUniform("iResolution", w, h); s.setFloatUniform("iAspect", w / h)
        s.setFloatUniform("iKind", kind.toFloat())
        s.setFloatUniform("iDark", if (dark) 1f else 0f)
        Palettes.apply(s, palette, dark, level)
    }

    fun screen(ctx: Context): android.graphics.Rect = try { ctx.getSystemService(android.view.WindowManager::class.java).maximumWindowMetrics.bounds }
        catch (_: Throwable) { ctx.resources.displayMetrics.let { android.graphics.Rect(0, 0, it.widthPixels, it.heightPixels) } }

    /** El shader solo funciona en la GPU: se dibuja allí y se copia. */
    private fun render(s: RuntimeShader, w: Int, h: Int): Bitmap {
        val pic = Picture()
        pic.beginRecording(w, h).drawPaint(Paint().apply { shader = s })
        pic.endRecording()
        return Bitmap.createBitmap(pic, w, h, Bitmap.Config.HARDWARE).copy(Bitmap.Config.ARGB_8888, false)
    }

    /**
     * Pone la foto, centrada. Se guarda entera (hasta 4096 px por lado) para poder volver a encuadrarla sin perder detalle.
     * Fuera del hilo principal.
     */
    fun importPhoto(ctx: Context, uri: Uri): Boolean = read(ctx, uri)?.let { write(it, photoFile(ctx)) && put(ctx, PhotoFrame()) } ?: false

    /**
     * En sRGB y sin "gain map" HDR: las fotos HDR de la cámara hacían que la pantalla cambiara a modo HDR y parpadeara.
     */
    fun read(ctx: Context, uri: Uri): Bitmap? = read(ImageDecoder.createSource(ctx.contentResolver, uri))
    fun stored(ctx: Context, lock: Boolean): Bitmap? = read(ImageDecoder.createSource(photoFile(ctx, lock)))
    /** La foto del bloqueo de una copia de seguridad. */
    fun importLock(ctx: Context, uri: Uri): Boolean = read(ctx, uri)?.let { write(it, photoFile(ctx, true)) && prefs(ctx).edit().putLong("lock_ver", System.currentTimeMillis()).commit() } ?: false
    fun lockPhoto(ctx: Context): File? = photoFile(ctx, true).takeIf { lockRaw(ctx) == MODE_PHOTO }
    private fun read(src: ImageDecoder.Source): Bitmap? = try {
        sdr(ImageDecoder.decodeBitmap(src) { dec, info, _ ->
            val iw = info.size.width.toFloat(); val ih = info.size.height.toFloat()
            val sc = minOf(1f, 4096f / iw, 4096f / ih)
            dec.setTargetSize((iw * sc).toInt().coerceAtLeast(1), (ih * sc).toInt().coerceAtLeast(1))
            plain(dec)
        })
    } catch (_: Throwable) { null }
    private fun plain(dec: ImageDecoder) {
        dec.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        dec.setTargetColorSpace(ColorSpace.get(ColorSpace.Named.SRGB))
    }
    private fun write(b: Bitmap, f: File): Boolean = try { FileOutputStream(f).use { out -> b.compress(Bitmap.CompressFormat.JPEG, 92, out) } } catch (_: Throwable) { false }

    // ---------------- Encuadre ----------------

    private fun newFile(ctx: Context) = File(ctx.filesDir, "wallpaper_new.jpg")
    /** La foto que se está encuadrando espera aparte: hasta aceptar, la puesta no cambia. */
    fun keepNew(ctx: Context, b: Bitmap): Boolean = write(b, newFile(ctx))
    fun dropNew(ctx: Context) { newFile(ctx).delete() }

    private fun of(lock: Boolean) = if (lock) "lock_" else ""
    fun frame(ctx: Context, lock: Boolean = false): PhotoFrame = prefs(ctx).let { val p = of(lock); PhotoFrame(it.getInt(p + "frame_zoom", 1000) / 1000f, it.getInt(p + "frame_x", 5000) / 10000f, it.getInt(p + "frame_y", 5000) / 10000f) }
    private fun put(ctx: Context, f: PhotoFrame, lock: Boolean = false): Boolean { val p = of(lock)
        return (if (lock) lockEdit(ctx, MODE_PHOTO) else prefs(ctx).edit().putInt("mode", MODE_PHOTO)).putLong(p + "ver", System.currentTimeMillis())
            .putInt(p + "frame_zoom", (f.zoom * 1000f).roundToInt()).putInt(p + "frame_x", (f.x * 10000f).roundToInt()).putInt(p + "frame_y", (f.y * 10000f).roundToInt()).commit() }

    /** Dónde se pone una foto. */
    const val MAIN = 0
    const val LOCK = 1
    const val BOTH = 2

    /** Pone la foto con ese encuadre; [fresh]: la que esperaba en [keepNew]. Deja el recorte listo para [takeReady] o para el bloqueo. */
    fun accept(ctx: Context, f: PhotoFrame, fresh: Boolean, where: Int): Boolean {
        if (where == LOCK) {
            if (fresh && !newFile(ctx).renameTo(photoFile(ctx, true))) return false
            put(ctx, f, true); return lockPicture(ctx) != null
        }
        // Solo el principal: el bloqueo conserva el que enseñaba.
        if (fresh && where == MAIN && lockOurs(ctx)) detach(ctx)
        if (where == BOTH) followMain(ctx)
        if (fresh && !newFile(ctx).renameTo(photoFile(ctx))) return false
        // Elegir qué parte se ve es para una foto quieta.
        setRoams(ctx, false); put(ctx, f)
        val b = loadPhoto(ctx)
        synchronized(this) { next = b; nextKey = version(ctx) }
        return b != null
    }
    private var next: Bitmap? = null
    private var nextKey = 0L
    /** El recorte recién hecho, una sola vez: el escritorio lo enseña sin esperar. */
    @Synchronized fun takeReady(key: Long): Bitmap? { val b = next; next = null; return if (nextKey == key) b else null }

    /** Quita el gain map HDR y fuerza ARGB_8888. */
    private fun sdr(b: Bitmap): Bitmap {
        var out = b
        if (out.config != Bitmap.Config.ARGB_8888) out = out.copy(Bitmap.Config.ARGB_8888, false) ?: b
        try { if (out.hasGainmap()) { if (!out.isMutable) out = out.copy(Bitmap.Config.ARGB_8888, true); out.gainmap = null } } catch (_: Throwable) { }
        return out
    }

    /** Dónde cae la foto del bloqueo en su imagen de pantalla: escala de la foto y recorte (en la foto ya escalada). */
    class Cut(val file: File, val sx: Float, val sy: Float, val l: Int, val t: Int, val w: Int, val h: Int)

    /** El recorte que hace [loadPhoto] con un encuadre: escala ajustada, tamaño escalado y la parte que se ve. */
    private fun geometry(iw: Float, ih: Float, sw: Int, sh: Int, at: PhotoFrame): IntArray {
        val fit = max(sw / iw, sh / ih) * at.zoom
        val sc = minOf(fit, 1f)
        val w = (iw * sc).roundToInt().coerceAtLeast(1); val h = (ih * sc).roundToInt().coerceAtLeast(1)
        val cw = (sw * sc / fit).roundToInt().coerceIn(1, w); val ch = (sh * sc / fit).roundToInt().coerceIn(1, h)
        val l = (at.x * w - cw / 2f).roundToInt().coerceIn(0, w - cw); val t = (at.y * h - ch / 2f).roundToInt().coerceIn(0, h - ch)
        return intArrayOf(w, h, l, t, cw, ch)
    }

    /** La foto que enseña el bloqueo y cómo se recorta; null si el bloqueo no tiene foto. */
    fun lockCut(ctx: Context): Cut? = try {
        val lock = !lockFollows(ctx); val f = photoFile(ctx, lock)
        if (lockMode(ctx) != MODE_PHOTO || !f.exists()) null else {
            val o = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
            android.graphics.BitmapFactory.decodeFile(f.path, o)
            if (o.outWidth <= 0 || o.outHeight <= 0) null else {
                val b = screen(ctx); val sw = minOf(b.width(), b.height()); val sh = max(b.width(), b.height())
                val g = geometry(o.outWidth.toFloat(), o.outHeight.toFloat(), sw, sh, frame(ctx, lock))
                Cut(f, g[0] / o.outWidth.toFloat(), g[1] / o.outHeight.toFloat(), g[2], g[3], g[4], g[5])
            }
        }
    } catch (_: Throwable) { null }

    /** La parte elegida, a la medida de la pantalla; si se mueve con las páginas, entera y con margen a los lados. */
    fun loadPhoto(ctx: Context, lock: Boolean = false, roam: Boolean = roams(ctx)): Bitmap? = try {
        val f = photoFile(ctx, lock); val b = screen(ctx)
        val sw = minOf(b.width(), b.height()); val sh = max(b.width(), b.height())
        val at = if (roam) null else frame(ctx, lock)
        if (!f.exists()) null else sdr(ImageDecoder.decodeBitmap(ImageDecoder.createSource(f)) { dec, info, _ ->
            val iw = info.size.width.toFloat(); val ih = info.size.height.toFloat()
            // Nunca más grande que la foto: estirarla es cosa de quien la dibuja.
            if (at == null) {
                val sc = minOf(max(sw * 1.2f / iw, sh / ih), 1f)
                dec.setTargetSize((iw * sc).roundToInt().coerceAtLeast(1), (ih * sc).roundToInt().coerceAtLeast(1))
            } else {
                // El mismo cálculo que [lockCut], para que la capa de la profundidad caiga justo encima.
                val g = geometry(iw, ih, sw, sh, at)
                dec.setTargetSize(g[0], g[1])
                dec.crop = android.graphics.Rect(g[2], g[3], g[2] + g[4], g[3] + g[5])
            }
            plain(dec)
        })
    } catch (_: Throwable) { null }

    /** Claridad media de una foto (0..1). */
    fun lightness(b: Bitmap): Float = try {
        val s = Bitmap.createScaledBitmap(b, 12, 24, true)
        var sum = 0f
        for (y in 0 until s.height) for (x in 0 until s.width) {
            val c = s.getPixel(x, y)
            sum += (0.2126f * Color.red(c) + 0.7152f * Color.green(c) + 0.0722f * Color.blue(c)) / 255f
        }
        sum / (s.width * s.height)
    } catch (_: Throwable) { 0f }

    // ---------------- El teléfono ----------------

    private fun lightKey(ctx: Context) = "L${Palettes.index(ctx)}:${Palettes.levelPct(ctx)}:${Prefs.isDark(ctx)}"
    /** Sube cuando cambia el dibujo de los fondos de cristal: el teléfono recibe el nuevo. */
    private const val SCENES_REV = "S4:"
    private fun mainSys(ctx: Context) = when (mode(ctx)) { MODE_LIGHT -> lightKey(ctx); MODE_SCENE -> SCENES_REV + version(ctx); else -> "P" + version(ctx) }
    private fun lockSys(ctx: Context) = when (lockMode(ctx)) { MODE_LIGHT -> lightKey(ctx); MODE_SCENE -> SCENES_REV + lockKey(ctx); else -> "P" + lockKey(ctx) }
    /** Solo si alguna vez se eligió un fondo en Hwalux: recién instalado, el del teléfono no se toca. */
    private fun mainStale(ctx: Context) = prefs(ctx).let { it.contains("mode") && it.getString("sys_main", null) != mainSys(ctx) }
    private fun lockStale(ctx: Context) = prefs(ctx).let { it.getBoolean("lock_sys", false) && !it.contains(HOLD) && it.getString("sys_lock", null) != lockSys(ctx) }
    /** El teléfono tiene puesto otro fondo que Hwalux. */
    fun stale(ctx: Context) = Edition.real(ctx) && (mainStale(ctx) || lockStale(ctx)) // una copia de pruebas nunca cambia el fondo del teléfono

    private val pushing = Any()
    /**
     * Pone los fondos de Hwalux (la luz, quieta) como los del teléfono: el principal es el que se ve detrás de las apps
     * recientes. Solo lo que haya cambiado; un fondo que el teléfono rechace no se vuelve a intentar. Fuera del hilo principal.
     */
    fun push(ctx: Context): Boolean = synchronized(pushing) {
        if (!Edition.real(ctx)) return true
        var ok = true
        if (mainStale(ctx)) {
            val key = mainSys(ctx)
            ok = try {
                val wm = WallpaperManager.getInstance(ctx)
                // La luz animada de Hwalux ya puesta como fondo del teléfono es mejor que una imagen suya.
                if (mode(ctx) == MODE_LIGHT && wm.wallpaperInfo?.packageName == ctx.packageName) true
                else (if (mode(ctx) == MODE_LIGHT) renderLight(ctx) else picture(ctx))?.let { wm.setBitmap(it, null, true, WallpaperManager.FLAG_SYSTEM) != 0 } ?: false
            } catch (_: Throwable) { false }
            prefs(ctx).edit().putString("sys_main", key).apply()
        }
        if (lockStale(ctx)) {
            val key = lockSys(ctx)
            val done = try { (if (lockMode(ctx) == MODE_LIGHT) renderLight(ctx) else lockPicture(ctx))?.let { applyToLock(ctx, it) } ?: false } catch (_: Throwable) { false }
            ok = ok && done
            prefs(ctx).edit().putString("sys_lock", key).apply()
        }
        ok
    }

    /** Al tamaño exacto de la pantalla, para que EMUI no lo recorte a su manera. */
    private fun applyToLock(ctx: Context, src: Bitmap): Boolean {
        val b = ctx.getSystemService(android.view.WindowManager::class.java).maximumWindowMetrics.bounds
        val out = Bitmap.createBitmap(b.width(), b.height(), Bitmap.Config.ARGB_8888)
        val k = max(b.width() / src.width.toFloat(), b.height() / src.height.toFloat())
        val dw = src.width * k; val dh = src.height * k
        android.graphics.Canvas(out).drawBitmap(src, null, android.graphics.RectF((b.width() - dw) / 2f, (b.height() - dh) / 2f, (b.width() + dw) / 2f, (b.height() + dh) / 2f), Paint(Paint.FILTER_BITMAP_FLAG))
        val wm = WallpaperManager.getInstance(ctx)
        return wm.setBitmap(out, null, true, WallpaperManager.FLAG_LOCK) != 0
    }

    /** La luz inmersiva en una imagen del tamaño de la pantalla. */
    private fun renderLight(ctx: Context): Bitmap? {
        val b = screen(ctx)
        val dark = Prefs.isDark(ctx)
        val s = RuntimeShader(Shaders.LIGHT)
        s.setFloatUniform("iResolution", b.width().toFloat(), b.height().toFloat())
        s.setFloatUniform("iTime", 0f)
        s.setFloatUniform("iTilt", 0f, 0f)
        s.setFloatUniform("iPage", 0f)
        s.setFloatUniform("iDark", if (dark) 1f else 0f)
        Palettes.apply(s, Palettes.index(ctx), dark)
        return render(s, b.width(), b.height())
    }
}
