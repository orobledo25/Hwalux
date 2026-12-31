package com.hwalux.launcher

import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.MediaStore
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.min

/**
 * Linterna y cámara: dos gotas de cristal abajo, una a cada lado, como en el bloqueo del teléfono.
 * Se usan manteniendo pulsado un momento, para que no se enciendan en el bolsillo. En reposo no se redibujan.
 */
internal class LockKeys(private val ctx: Context, private val d: Float, private val dark: Boolean, private val redraw: () -> Unit) {
    private val drops = Array(2) { GlassMaterial(GlassMaterial.ONE) }
    private val sheets by lazy { Array(2) { FlatGlass(d) } }
    /** Cristal plano, a juego con la hora; los dibujos van rellenos. */
    var flat = false
    private val box = RectF()
    private val glass = Paint(Paint.ANTI_ALIAS_FLAG)
    private val icon = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
    private val disc = Paint(Paint.ANTI_ALIAS_FLAG)
    private val path = Path()
    /** Centros de los dos botones, en px. */
    private val spots = FloatArray(4)
    val r get() = 25f * d
    /** Sobre un fondo muy claro, el dibujo en tinta oscura. */
    var inked = false
    // Cada gota es un resorte: el dedo la hunde, mientras se mantiene una luz la va llenando desde donde
    // se apoyó, al cumplirse da un salto de luz y al soltarla rebota hasta quedarse quieta.
    private val size = floatArrayOf(1f, 1f)
    private val sizeV = FloatArray(2)
    private val pressed = BooleanArray(2)
    private val pressAt = LongArray(2)
    private val fill = FloatArray(2)
    private val flash = FloatArray(2)
    private val touchX = FloatArray(2)
    private val touchY = FloatArray(2)
    private var lastStep = 0L
    /** La linterna encendida, con su transición. */
    var torch = false
        private set
    private var lit = 0f

    private val cams by lazy { ctx.getSystemService(CameraManager::class.java) }
    /** La cámara de atrás con flash; null si no hay. */
    private val torchId: String? by lazy {
        try { cams.cameraIdList.firstOrNull { id -> val c = cams.getCameraCharacteristics(id); c.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true && c.get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_BACK } }
        catch (_: Throwable) { null }
    }
    private val watch = object : CameraManager.TorchCallback() {
        override fun onTorchModeChanged(id: String, on: Boolean) { if (id == torchId && on != torch) { torch = on; redraw() } }
    }
    private var watching = false
    fun start() { if (!watching && torchId != null) try { cams.registerTorchCallback(watch, Handler(Looper.getMainLooper())); watching = true } catch (_: Throwable) { } }
    fun stop() {
        if (watching) try { cams.unregisterTorchCallback(watch) } catch (_: Throwable) { }
        watching = false
        pressed.fill(false); size.fill(1f); sizeV.fill(0f); fill.fill(0f); flash.fill(0f); lastStep = 0L
    }

    /** Abajo, a los lados, por encima de la barra de gestos. */
    fun place(w: Int, h: Int) {
        val side = 60f * d; val y = h - 58f * d
        spots[0] = side; spots[1] = y; spots[2] = w - side; spots[3] = y
    }

    /** Qué botón hay bajo el dedo. */
    fun at(x: Float, y: Float): Int {
        val reach = r + 10f * d
        for (i in 0..1) if (hypot(x - spots[i * 2], y - spots[i * 2 + 1]) < reach) return i
        return NONE
    }
    fun near(i: Int, x: Float, y: Float) = hypot(x - spots[i * 2], y - spots[i * 2 + 1]) < r + 34f * d

    /** El dedo se apoya ([on]) o se va; [x], [y]: dónde, para que la luz nazca ahí. */
    fun press(i: Int, on: Boolean, x: Float = spots[i * 2], y: Float = spots[i * 2 + 1]) {
        if (i !in 0..1) return
        if (on) { pressed[i] = true; pressAt[i] = SystemClock.uptimeMillis(); touchX[i] = x; touchY[i] = y; sizeV[i] -= 1.2f }
        else if (pressed[i]) { pressed[i] = false; sizeV[i] += 1.4f * (0.4f + fill[i]) }
        redraw()
    }

    /** Se cumplió la pulsación: un salto de luz. */
    fun fire(i: Int) { if (i in 0..1) { sizeV[i] += 2.6f; flash[i] = 1f; redraw() } }

    /** Un paso de las animaciones; true mientras falta camino. */
    fun step(): Boolean {
        val now = SystemClock.uptimeMillis()
        val dt = if (lastStep == 0L) 1f / 60f else ((now - lastStep) / 1000f).coerceIn(0.004f, 0.034f)
        lastStep = now
        var left = false
        for (i in 0..1) {
            val goal = if (pressed[i]) 0.9f else 1f
            val om = 6.2832f / 0.30f; val z = 0.38f
            for (s in 0 until 3) { val h = dt / 3f; sizeV[i] += (om * om * (goal - size[i]) - 2f * z * om * sizeV[i]) * h; size[i] += sizeV[i] * h }
            if (abs(goal - size[i]) > 0.002f || abs(sizeV[i]) > 0.02f) left = true else { size[i] = goal; sizeV[i] = 0f }
            if (pressed[i]) { val f = ((now - pressAt[i]) / HOLD.toFloat()).coerceIn(0f, 1f); fill[i] = f; if (f < 1f) left = true }
            else { fill[i] *= 1f - min(1f, dt * 9f); if (fill[i] > 0.003f) left = true else fill[i] = 0f }
            flash[i] *= 1f - min(1f, dt * 5f); if (flash[i] > 0.003f) left = true else flash[i] = 0f
        }
        val goal = if (torch) 1f else 0f
        lit = if (abs(goal - lit) < 0.004f) goal else { left = true; lit + (goal - lit) * 0.22f }
        if (!left) lastStep = 0L
        return left
    }

    /** Enciende o apaga. false si la cámara está ocupada o no hay flash. */
    fun toggleTorch(): Boolean {
        val id = torchId ?: return false
        return try { cams.setTorchMode(id, !torch); torch = !torch; redraw(); true } catch (_: Throwable) { false }
    }

    fun draw(c: Canvas, soft: Shader, tiltX: Float, tiltY: Float, alpha: Float) {
        if (alpha <= 0.01f) return
        for (i in 0..1) {
            val x = spots[i * 2]; val y = spots[i * 2 + 1]
            val s = r * size[i]
            val dip = ((1f - size[i]) / 0.1f).coerceIn(0f, 1f); val f = fill[i]; val fl = flash[i]
            box.set(x - s, y - s, x + s, y + s)
            if (flat) {
                val g = sheets[i]
                g.glowX = touchX[i] + (x - touchX[i]) * f; g.glowY = touchY[i] + (y - touchY[i]) * f
                g.glowR = s * (0.6f + 0.8f * f + 0.4f * fl); g.glow = (0.35f * dip + 0.8f * f + 1.1f * fl).coerceAtMost(1.6f)
                g.draw(c, box, s, soft, alpha, tiltX, tiltY, inked)
            } else {
            val g = drops[i]
            g.clear(); g.add(box, s)
            g.tint = (if (dark) 0.14f else 0.30f) + 0.10f * maxOf(dip, f); g.refractPx = s * (0.9f + 0.3f * fl); g.bezelPx = s * 0.55f; g.chroma = 0.09f + 0.05f * fl; g.shadow = 0.6f
            // La luz nace donde se apoyó el dedo y, al llenarse, ocupa toda la gota.
            g.glowX = touchX[i] + (x - touchX[i]) * f; g.glowY = touchY[i] + (y - touchY[i]) * f
            g.glowRadius = s * (0.6f + 0.8f * f + 0.4f * fl); g.glowStrength = (0.35f * dip + 0.8f * f + 1.1f * fl).coerceAtMost(1.6f)
            glass.shader = g.paintShader(soft, tiltX, tiltY); glass.alpha = (255 * alpha).toInt()
            val out = 16f * d
            c.drawRect(box.left - out, box.top - out * 0.7f, box.right + out, box.bottom + out * 1.3f, glass)
            }
            // La linterna encendida: una gota llena de luz, con el dibujo oscuro.
            val on = if (i == TORCH) lit else 0f
            if (on > 0f) { disc.color = 0xFFFFFFFF.toInt(); disc.alpha = (235 * on * alpha).toInt(); c.drawCircle(x, y, s * 0.96f, disc) }
            icon.color = mix(if (inked) 0xFF1B1F2E.toInt() else 0xFFFFFFFF.toInt(), 0xFF141A2E.toInt(), on); icon.alpha = (240 * alpha).toInt()
            icon.strokeWidth = 1.9f * d; icon.style = if (flat) Paint.Style.FILL else Paint.Style.STROKE
            val k = s / r * d
            if (flat) { if (i == TORCH) torchFull(c, x, y, k) else cameraFull(c, x, y, k) }
            else if (i == TORCH) torchIcon(c, x, y, k) else cameraIcon(c, x, y, k)
        }
    }

    /** Los mismos dibujos, rellenos: lo que en los otros es línea por dentro, aquí es un hueco. */
    private fun torchFull(c: Canvas, x: Float, y: Float, k: Float) {
        c.drawRoundRect(x - 6.7f * k, y - 10.6f * k, x + 6.7f * k, y - 7.6f * k, 1.2f * k, 1.2f * k, icon)
        path.reset(); path.fillType = Path.FillType.EVEN_ODD
        path.moveTo(x - 6.5f * k, y - 6.3f * k); path.lineTo(x + 6.5f * k, y - 6.3f * k); path.lineTo(x + 3.9f * k, y - 1.6f * k)
        path.lineTo(x + 3.9f * k, y + 9f * k); path.quadTo(x + 3.9f * k, y + 11f * k, x + 1.9f * k, y + 11f * k)
        path.lineTo(x - 1.9f * k, y + 11f * k); path.quadTo(x - 3.9f * k, y + 11f * k, x - 3.9f * k, y + 9f * k)
        path.lineTo(x - 3.9f * k, y - 1.6f * k); path.close()
        path.addRoundRect(x - 1.05f * k, y - 0.4f * k, x + 1.05f * k, y + 4.2f * k, 1.05f * k, 1.05f * k, Path.Direction.CW)
        c.drawPath(path, icon); path.fillType = Path.FillType.WINDING
    }

    private fun cameraFull(c: Canvas, x: Float, y: Float, k: Float) {
        path.reset(); path.fillType = Path.FillType.EVEN_ODD
        path.moveTo(x - 5.6f * k, y - 6.4f * k); path.lineTo(x - 3.6f * k, y - 9.2f * k); path.lineTo(x + 3.6f * k, y - 9.2f * k); path.lineTo(x + 5.6f * k, y - 6.4f * k); path.close()
        path.addRoundRect(x - 10.8f * k, y - 6.4f * k, x + 10.8f * k, y + 8.6f * k, 3.2f * k, 3.2f * k, Path.Direction.CW)
        path.addCircle(x, y + 1.1f * k, 4.8f * k, Path.Direction.CW); path.addCircle(x, y + 1.1f * k, 3.1f * k, Path.Direction.CW)
        c.drawPath(path, icon); path.fillType = Path.FillType.WINDING
    }

    private fun torchIcon(c: Canvas, x: Float, y: Float, k: Float) {
        path.reset()
        // Cabeza ancha arriba, mango abajo.
        path.moveTo(x - 6.5f * k, y - 10f * k); path.lineTo(x + 6.5f * k, y - 10f * k)
        path.lineTo(x + 6.5f * k, y - 7.5f * k); path.lineTo(x + 3.6f * k, y - 3f * k)
        path.lineTo(x + 3.6f * k, y + 9f * k); path.quadTo(x + 3.6f * k, y + 11f * k, x + 1.6f * k, y + 11f * k)
        path.lineTo(x - 1.6f * k, y + 11f * k); path.quadTo(x - 3.6f * k, y + 11f * k, x - 3.6f * k, y + 9f * k)
        path.lineTo(x - 3.6f * k, y - 3f * k); path.lineTo(x - 6.5f * k, y - 7.5f * k); path.close()
        c.drawPath(path, icon)
        c.drawLine(x, y + 1f * k, x, y + 4.5f * k, icon)
    }

    private fun cameraIcon(c: Canvas, x: Float, y: Float, k: Float) {
        path.reset()
        path.moveTo(x - 4.5f * k, y - 6f * k); path.lineTo(x - 3f * k, y - 8.5f * k); path.lineTo(x + 3f * k, y - 8.5f * k); path.lineTo(x + 4.5f * k, y - 6f * k)
        c.drawPath(path, icon)
        c.drawRoundRect(x - 10.5f * k, y - 6f * k, x + 10.5f * k, y + 8.5f * k, 3f * k, 3f * k, icon)
        c.drawCircle(x, y + 1.2f * k, 4.2f * k, icon)
    }

    private fun mix(a: Int, b: Int, t: Float): Int {
        fun ch(s: Int) = (((a shr s) and 0xFF) + (((b shr s) and 0xFF) - ((a shr s) and 0xFF)) * t).toInt() shl s
        return (0xFF shl 24) or ch(16) or ch(8) or ch(0)
    }

    companion object {
        const val NONE = -1; const val TORCH = 0; const val CAMERA = 1
        /** Lo que hay que mantener pulsado. */
        const val HOLD = 420L
        fun wanted(ctx: Context) = ctx.getSharedPreferences(HomeSettings.FILE, Context.MODE_PRIVATE).getBoolean("lock_keys", true)

        /** Con el bloqueo puesto, la cámara segura: fotos sin desbloquear, sin ver la galería. */
        fun camera(ctx: Context) {
            val locked = ctx.getSystemService(KeyguardManager::class.java).isKeyguardLocked
            val first = Intent(if (locked) MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA_SECURE else MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            first.addFlags(Intent.FLAG_ACTIVITY_NO_ANIMATION)
            val still = android.app.ActivityOptions.makeCustomAnimation(ctx, 0, 0).toBundle()
            try { ctx.startActivity(first, still) } catch (_: Throwable) {
                if (!locked) return
                try { ctx.startActivity(Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } catch (_: Throwable) { }
            }
        }
    }
}
