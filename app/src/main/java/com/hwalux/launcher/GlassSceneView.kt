package com.hwalux.launcher

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.RenderEffect
import android.graphics.RenderNode
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.graphics.Typeface
import android.os.Build
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * Escena del laboratorio: fondo (luz procedural o foto) + tarjetas de cristal
 * arrastrables. El cristal muestrea el fondo real con RenderNode + RenderEffect
 * (desenfoque nativo encadenado con el shader AGSL de refracción).
 */
class GlassSceneView(context: Context, private val tilt: TiltSensor) : View(context) {

    // Parámetros ajustables desde el panel.
    var blurDp = 18f
    var refractDp = 22f
    var tint = 0.18f
    var chroma = 0.10f
    var dark = false
    var photo: Bitmap? = null

    private val density = resources.displayMetrics.density
    private val startTime = SystemClock.elapsedRealtime()

    private val bgNode = RenderNode("background")
    private val glassNode = RenderNode("glass")

    private var lightShader: RuntimeShader? = null
    private var glass: GlassMaterial? = null
    private var shaderError: String? = null
    private val bgPaint = Paint()
    private val photoPaint = Paint(Paint.FILTER_BITMAP_FLAG)

    private val cards = Array(4) { RectF() }
    private val radii = FloatArray(4)
    private var laidOut = false

    private var dragIndex = -1
    private var dragDx = 0f
    private var dragDy = 0f

    private var fpsFrames = 0
    private var fpsWindowStart = SystemClock.elapsedRealtime()
    private var fps = 0f

    private val clockFormat = SimpleDateFormat("HH:mm", Locale.getDefault())
    private val dateFormat = Lang.longDate()

    private val bigText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create("sans-serif-light", Typeface.NORMAL)
        textSize = 64f * density
    }
    private val midText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        textSize = 15f * density
    }
    private val smallText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create("sans-serif", Typeface.NORMAL)
        textSize = 12f * density
    }
    private val iconPaint = Paint(Paint.ANTI_ALIAS_FLAG)

    private val iconColors = intArrayOf(
        0xFF3D7BFF.toInt(), 0xFF2CC28A.toInt(), 0xFFFF8A3D.toInt(), 0xFFB45CFF.toInt(),
    )

    init {
        try {
            lightShader = RuntimeShader(Shaders.LIGHT)
            glass = GlassMaterial()
        } catch (t: Throwable) {
            shaderError = t.message ?: t.toString()
        }
        bgPaint.shader = lightShader
    }

    val capabilityReport: String
        get() = buildString {
            append("API ${Build.VERSION.SDK_INT} · ")
            append(if (shaderError == null) "AGSL OK" else "AGSL ERROR")
            append(" · ")
            append(if (isHardwareAccelerated) "GPU" else L("SIN GPU", "NO GPU"))
            append(" · ")
            append(if (tilt.available) "sensor OK" else L("sin sensor", "no sensor"))
        }

    fun resetLayout() {
        laidOut = false
        invalidate()
    }

    private fun layoutCards(w: Int, h: Int) {
        val m = 16f * density
        val top = 110f * density
        cards[0].set(m, top, w - m, top + 170f * density)
        val sq = (w - 3 * m) / 2f
        val row = cards[0].bottom + m
        cards[1].set(m, row, m + sq, row + sq)
        cards[2].set(2 * m + sq, row, w - m, row + sq)
        val dockH = 84f * density
        val dockTop = h - dockH - 150f * density
        cards[3].set(m + 8f * density, dockTop, w - m - 8f * density, dockTop + dockH)
        radii[0] = 34f * density
        radii[1] = 30f * density
        radii[2] = 30f * density
        radii[3] = dockH / 2f
        laidOut = true
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        laidOut = false
    }

    override fun onDraw(canvas: Canvas) {
        val w = width
        val h = height
        if (w == 0 || h == 0) return
        if (!laidOut) layoutCards(w, h)
        tilt.advance()

        val err = shaderError
        if (err != null || !canvas.isHardwareAccelerated) {
            canvas.drawColor(Color.BLACK)
            smallText.color = Color.WHITE
            val msg = err ?: L("El lienzo no usa aceleración por hardware", "The canvas isn’t hardware accelerated")
            var y = 120f * density
            var i = 0
            while (i < msg.length) {
                val end = min(i + 48, msg.length)
                canvas.drawText(msg, i, end, 16f * density, y, smallText)
                y += 18f * density
                i = end
            }
            return
        }

        val t = (SystemClock.elapsedRealtime() - startTime) / 1000f
        val darkF = if (dark) 1f else 0f

        // 1) Fondo en su propio RenderNode para poder muestrearlo.
        bgNode.setPosition(0, 0, w, h)
        val bc = bgNode.beginRecording(w, h)
        val bmp = photo
        if (bmp != null) {
            val s = max(w / bmp.width.toFloat(), h / bmp.height.toFloat())
            val dw = bmp.width * s
            val dh = bmp.height * s
            val dst = RectF((w - dw) / 2f, (h - dh) / 2f, (w + dw) / 2f, (h + dh) / 2f)
            // Parallax ligero también con foto.
            dst.offset(tilt.x * 18f * density, tilt.y * 12f * density)
            dst.inset(-24f * density, -24f * density)
            bc.drawBitmap(bmp, null, dst, photoPaint)
        } else {
            val ls = lightShader!!
            ls.setFloatUniform("iResolution", w.toFloat(), h.toFloat())
            ls.setFloatUniform("iTime", t)
            ls.setFloatUniform("iTilt", tilt.x, tilt.y)
            ls.setFloatUniform("iPage", 0f)
            ls.setFloatUniform("iDark", darkF)
            Palettes.apply(ls, Palettes.index(context), darkF > 0.5f)
            bc.drawPaint(bgPaint)
        }
        bgNode.endRecording()
        canvas.drawRenderNode(bgNode)

        // 2) Capa de cristal: el mismo fondo, desenfocado y pasado por el shader.
        val gm = glass!!
        gm.clear()
        for (i in cards.indices) gm.add(cards[i], radii[i])
        gm.mergePx = 12f * density
        gm.refractPx = refractDp * density
        gm.bezelPx = 18f * density
        gm.tint = tint
        gm.chroma = chroma
        gm.dark = dark
        val effect = gm.effect(blurDp * density, tilt.x, tilt.y)

        glassNode.setPosition(0, 0, w, h)
        glassNode.setRenderEffect(effect)
        val gc = glassNode.beginRecording(w, h)
        gc.drawRenderNode(bgNode)
        glassNode.endRecording()
        canvas.drawRenderNode(glassNode)

        // 3) Contenido de las tarjetas.
        drawContent(canvas)

        // FPS y capacidades.
        fpsFrames++
        val now = SystemClock.elapsedRealtime()
        if (now - fpsWindowStart >= 1000) {
            fps = fpsFrames * 1000f / (now - fpsWindowStart)
            fpsFrames = 0
            fpsWindowStart = now
        }
        smallText.color = if (dark || photo != null) 0xCCFFFFFF.toInt() else 0xAA1B2340.toInt()
        smallText.setShadowLayer(if (photo != null) 4f else 0f, 0f, 1f, 0x66000000)
        canvas.drawText("${"%.0f".format(fps)} fps · $capabilityReport", 16f * density, 70f * density, smallText)
        smallText.clearShadowLayer()

        postInvalidateOnAnimation()
    }

    private fun drawContent(canvas: Canvas) {
        val fg = if (dark || photo != null) Color.WHITE else 0xFF141A2E.toInt()
        val fgSoft = if (dark || photo != null) 0xCCFFFFFF.toInt() else 0xAA141A2E.toInt()
        val d = density
        val now = Date()

        // Tarjeta principal: reloj.
        val c0 = cards[0]
        bigText.color = fg
        midText.color = fgSoft
        canvas.drawText(clockFormat.format(now), c0.left + 22 * d, c0.top + 82 * d, bigText)
        canvas.drawText(dateFormat.format(now), c0.left + 24 * d, c0.top + 112 * d, midText)
        smallText.color = fgSoft
        canvas.drawText(L("Arrastra las tarjetas · júntalas para fundirlas", "Drag the cards · bring them together to merge them"), c0.left + 24 * d, c0.bottom - 22 * d, smallText)

        // Carpeta de cristal con 4 iconos.
        val c1 = cards[1]
        val pad = 22 * d
        val cell = min((c1.width() - pad * 2 - 14 * d) / 2f, (c1.height() - pad * 2 - 44 * d) / 2f)
        for (i in 0 until 4) {
            val cx = c1.left + pad + (i % 2) * (cell + 14 * d)
            val cy = c1.top + pad + (i / 2) * (cell + 14 * d)
            iconPaint.color = iconColors[i]
            canvas.drawRoundRect(cx, cy, cx + cell, cy + cell, cell * 0.28f, cell * 0.28f, iconPaint)
        }
        midText.color = fg
        canvas.drawText(L("Carpeta", "Folder"), c1.left + pad, c1.bottom - 16 * d, midText)

        // Tarjeta de servicio.
        val c2 = cards[2]
        midText.color = fg
        canvas.drawText(L("Luz inmersiva", "Immersive light"), c2.left + 20 * d, c2.top + 36 * d, midText)
        smallText.color = fgSoft
        canvas.drawText(L("Inclina el teléfono", "Tilt the phone"), c2.left + 20 * d, c2.top + 58 * d, smallText)
        canvas.drawText("x ${"%.2f".format(tilt.x)}  y ${"%.2f".format(tilt.y)}", c2.left + 20 * d, c2.bottom - 22 * d, smallText)

        // Dock con 4 iconos.
        val c3 = cards[3]
        val n = 4
        val icon = c3.height() - 26 * d
        val gap = (c3.width() - n * icon) / (n + 1)
        for (i in 0 until n) {
            val x = c3.left + gap + i * (icon + gap)
            iconPaint.color = iconColors[(i + 2) % 4]
            canvas.drawRoundRect(x, c3.top + 13 * d, x + icon, c3.bottom - 13 * d, icon * 0.3f, icon * 0.3f, iconPaint)
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                dragIndex = -1
                for (i in cards.indices.reversed()) {
                    if (cards[i].contains(event.x, event.y)) {
                        dragIndex = i
                        dragDx = event.x - cards[i].left
                        dragDy = event.y - cards[i].top
                        break
                    }
                }
                return dragIndex >= 0
            }
            MotionEvent.ACTION_MOVE -> {
                if (dragIndex >= 0) {
                    val r = cards[dragIndex]
                    r.offsetTo(event.x - dragDx, event.y - dragDy)
                    return true
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                val was = dragIndex >= 0
                dragIndex = -1
                return was
            }
        }
        return super.onTouchEvent(event)
    }
}
