package com.hwalux.launcher

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.os.SystemClock
import android.text.TextPaint
import android.text.TextUtils
import android.view.View
import kotlin.math.PI
import kotlin.math.sin

/**
 * Lo que va dentro de la tarjeta de música de los controles, que se mueve con lo que suena: el álbum desenfocado la llena, como en el
 * widget, y se mece despacio, la carátula late y las barras bailan; al cambiar de canción, una carátula empuja a la otra. Es una vista aparte y pequeña: al moverse solo se
 * vuelve a pintar ella y no el panel, con todo su cristal. En pausa, o sin verse, no pide ni un cuadro.
 *
 * El ritmo es propio: el de la canción solo se podría oír con permiso de micrófono, y eso no lo pide un launcher.
 */
@SuppressLint("ViewConstructor")
internal class SongFace(ctx: Context, private val d: Float, private val dark: Boolean) : View(ctx) {
    /** Sobre el cristal, oscuro o claro según el tema; sobre el álbum, siempre blanco. */
    private val plain = if (dark) Color.WHITE else 0xFF141A2E.toInt()
    private var ink = plain
    private val veil = LinearGradient(0f, 0f, 0f, Levels.HIGH * d, intArrayOf(0x24000000, 0x52000000, 0x7A000000), floatArrayOf(0f, 0.5f, 1f), Shader.TileMode.CLAMP)
    private val rim = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = d; shader = LinearGradient(0f, 0f, 0f, Levels.HIGH * d, 0x8CFFFFFF.toInt(), 0x2EFFFFFF, Shader.TileMode.CLAMP) }
    private val name = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 14f * d; color = ink; typeface = Typeface.create(Typeface.DEFAULT, 600, false) }
    private val note = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 12f * d; color = ink; typeface = Typeface.create(Typeface.DEFAULT, 400, false) }
    private val flat = Paint(Paint.ANTI_ALIAS_FLAG); private val pic = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG); private val mist = Paint(Paint.ANTI_ALIAS_FLAG)
    private val shape = Path(); private val m = Matrix()
    private val card = RectF(); private val art = RectF(); private val r = RectF()

    /** Una canción tal como se enseña; la anterior se guarda mientras se va. */
    private class Shown(val title: String, val artist: String)
    /** La carátula con sombreador propio: el de [Cover] lo mueven también la cápsula y el bloqueo. */
    private class Pic(val of: Cover?) { val shader = of?.let { BitmapShader(it.art, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply { filterMode = BitmapShader.FILTER_MODE_LINEAR } }
        val haze = of?.let { BitmapShader(it.back, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply { filterMode = BitmapShader.FILTER_MODE_LINEAR } }; var glow: Shader? = null }
    private var said: Shown? = null; private var saidWas: Shown? = null
    private var face = Pic(null); private var faceWas: Pic? = null
    private var from = ""; private var any = false; private var playing = false

    /** De 0 a 1: cuánto suena (en pausa la carátula se encoge y las barras se posan), y el paso de una canción a otra. */
    private var sound = 0f; private var word = 1f; private var turn = 1f
    private val sounding = Spring { v -> sound = v; invalidate() }
    private val wording = Spring { v -> word = v; if (v == 1f) saidWas = null; invalidate() }
    private val turning = Spring { v -> turn = v; if (v == 1f) faceWas = null; invalidate() }
    /** Hacia dónde se fue la última: con «anterior», la nueva entra por la izquierda. */
    private var way = 1f

    private val push = FloatArray(3)
    private val pushing = Array(3) { i -> Spring { v -> push[i] = v; invalidate() } }

    private var clock = 0f; private var last = 0L
    private var seen = false
    private val level = FloatArray(4)

    init {
        isClickable = false; isFocusable = false; importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        // Son movimientos lentos: a 60 Hz se ven igual y gastan la mitad.
        if (android.os.Build.VERSION.SDK_INT >= 35) requestedFrameRate = REQUESTED_FRAME_RATE_CATEGORY_NORMAL
        alpha = 0f; PowerSave.read(ctx)
    }

    override fun onMeasure(w: Int, h: Int) = setMeasuredDimension(((minOf(MeasureSpec.getSize(w), MeasureSpec.getSize(h)) - (2 * ControlDeck.SIDE + ControlDeck.GAP) * d) / 2f).toInt(), (Levels.HIGH * d).toInt())
    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) { card.set(0f, 0f, w.toFloat(), h.toFloat()); art.set(14f * d, 14f * d, 72f * d, 72f * d); pivotX = w / 2f; pivotY = h / 2f }
    override fun hasOverlappingRendering() = true

    /** Dónde y cuánto se ve ahora: sigue a su cristal, que lo dibuja el panel. */
    fun put(x: Float, y: Float, z: Float, a: Float) {
        val on = a > 0.01f
        if (translationX != x) translationX = x; if (translationY != y) translationY = y
        if (scaleX != z) { scaleX = z; scaleY = z }
        val to = if (on) a.coerceAtMost(1f) else 0f; if (alpha != to) alpha = to
        if (on != seen) { seen = on; last = 0L; if (on) invalidate() }
    }
    fun stop() { sounding.cancel(); wording.cancel(); turning.cancel(); for (s in pushing) s.cancel(); seen = false }

    fun take(t: LockTrack?) {
        val title = t?.title ?: L("Sin música", "No music"); val artist = t?.artist ?: L("Nada sonando", "Nothing playing")
        val first = !any && said == null; any = t != null
        if (way < 0f && SystemClock.uptimeMillis() - wayAt > 6000L) way = 1f
        if ("$title|$artist|$width" != from) {
            val moved = from.isNotEmpty() && !from.startsWith("$title|$artist|"); from = "$title|$artist|$width"
            val old = said; val room = width - 28f * d
            said = Shown(TextUtils.ellipsize(title, name, room, TextUtils.TruncateAt.END).toString(), TextUtils.ellipsize(artist, note, room, TextUtils.TruncateAt.END).toString())
            if (moved && seen) { saidWas = old; wording.start(0f, 1f, 0f, 0.44f, 0.82f, 0.004f) } else { wording.cancel(); saidWas = null; word = 1f }
            invalidate()
        }
        // La carátula puede llegar después que el título: entra cuando llega.
        if (t?.cover?.print != face.of?.print || (t?.cover == null) != (face.of == null)) {
            val old = face; face = Pic(t?.cover)
            if (seen && !first) { faceWas = old; turning.start(0f, 1f, 0f, 0.52f, 0.66f, 0.004f) } else { turning.cancel(); faceWas = null; turn = 1f }
            invalidate()
        }
        val go = t?.playing == true
        if (first) { sounding.cancel(); sound = if (go) 1f else 0f; playing = go }
        else if (go != playing) { playing = go; last = 0L; sounding.start(sound, if (go) 1f else 0f, sounding.speed, 0.42f, 0.42f, 0.004f) }
    }

    /** 0 anterior, 1 pausa, 2 siguiente. El dedo la hunde y al soltarla rebota. */
    fun press(i: Int) { pushing[i].start(push[i], 1f, 0f, 0.16f, 0.9f, 0.01f) }
    fun lift(i: Int) { pushing[i].start(push[i], 0f, pushing[i].speed, 0.42f, 0.32f, 0.004f) }
    /** Se pidió otra canción: la nueva entrará por ese lado. */
    fun heading(to: Float) { way = to; wayAt = SystemClock.uptimeMillis() }
    private var wayAt = 0L

    override fun onDraw(c: Canvas) {
        if (!seen) return
        val live = playing && !PowerSave.on && android.animation.ValueAnimator.areAnimatorsEnabled()
        if (live) { val now = SystemClock.uptimeMillis(); val dt = if (last == 0L) 0f else ((now - last) / 1000f).coerceAtMost(0.05f); last = now; clock += dt } else last = 0L
        val s = sound.coerceIn(0f, 1f); val tau = (2.0 * PI).toFloat(); var beat = 0f
        for (i in 0..3) { level[i] = 0.5f + 0.5f * (0.6f * sin(tau * F1[i] * clock + i * 1.7f) + 0.4f * sin(tau * F2[i] * clock + i * 3.9f)); beat += level[i] / 4f }
        val t = turn.coerceIn(0f, 1f); val slow = 0.5f + 0.5f * sin(tau * clock / 3.6f)

        // El álbum desenfocado llena la tarjeta; al cambiar de canción, uno se funde con el otro.
        val lit = if (faceWas == null) (if (face.of != null) 1f else 0f) else (if (faceWas!!.of != null) 1f - t else 0f) + (if (face.of != null) t else 0f)
        faceWas?.let { wash(c, it, if (face.of != null) 1f else 1f - t, slow) }; wash(c, face, if (faceWas != null) t else 1f, slow)
        ink = mix(plain, Color.WHITE, lit); name.color = ink; note.color = ink

        // La vieja se va hacia un lado, encogiendo, y la nueva la empuja y se posa con un poco de rebote.
        val z = (0.90f + 0.10f * sound) * (1f + 0.024f * s * beat); val far = art.width() * 0.62f
        faceWas?.let { cover(c, it, -way * far * t, z * (1f - 0.35f * t), 1f - (t * 1.7f).coerceAtMost(1f)) }
        if (faceWas != null) cover(c, face, way * far * (1f - turn), z * (0.62f + 0.38f * turn), (t * 1.7f - 0.2f).coerceIn(0f, 1f)) else cover(c, face, 0f, z, 1f)

        val w = word.coerceIn(0f, 1f); val step = 20f * d
        saidWas?.let { say(c, it, -way * step * w, 1f - (w * 2f).coerceAtMost(1f)) }
        said?.let { if (saidWas != null) say(c, it, way * step * (1f - word), (w * 1.6f - 0.4f).coerceIn(0f, 1f)) else say(c, it, 0f, 1f) }

        // Las barras, en el color de la carátula pero siempre legibles; en pausa se posan como cuatro puntos.
        if (any) {
            flat.color = mix(face.of?.tone ?: BLUE, ink, if (face.of != null) 0.62f else 0.38f); flat.alpha = (255 * (0.42f + 0.50f * s)).toInt()
            val bw = 3.4f * d; val y = art.centerY(); val x0 = card.right - 20f * d - 3 * 6.4f * d
            for (i in 0..3) { val h = bw + sound.coerceAtLeast(0f) * (TOP[i] * d - bw) * (0.22f + 0.78f * level[i]); val x = x0 + i * 6.4f * d; c.drawRoundRect(x - bw / 2f, y - h / 2f, x + bw / 2f, y + h / 2f, bw / 2f, bw / 2f, flat) }
        }

        flat.color = ink; flat.alpha = if (any) 235 else 90
        val ky = card.bottom - ControlDeck.KEYS * d; for (i in 0..2) glyph(c, i, card.centerX() + (i - 1) * 46f * d, ky)
        if (live) postInvalidateOnAnimation()
    }

    private fun wash(c: Canvas, p: Pic, a: Float, sway: Float) {
        val v = p.of ?: return; if (a <= 0f) return
        // Algo más grande que la tarjeta, para poder mecerse sin enseñar el borde.
        val k = maxOf(card.width() / v.back.width, card.height() / v.back.height) * 1.16f; val w = v.back.width * k; val h = v.back.height * k
        m.setScale(k, k); m.postTranslate((card.width() - w) * sway, (card.height() - h) * (0.35f + 0.3f * sway)); p.haze!!.setLocalMatrix(m)
        val q = 28f * d; val n = (255 * a).toInt()
        mist.shader = p.haze; mist.alpha = n; c.drawRoundRect(card, q, q, mist)
        // Más oscuro hacia abajo, donde están los textos y los botones, y un velo del color que lo domina.
        mist.shader = veil; c.drawRoundRect(card, q, q, mist)
        val g = p.glow ?: RadialGradient(card.right, card.bottom, card.height() * 0.95f, v.tone and 0xFFFFFF or (0x47 shl 24), v.tone and 0xFFFFFF, Shader.TileMode.CLAMP).also { p.glow = it }
        mist.shader = g; c.drawRoundRect(card, q, q, mist)
        rim.alpha = n; val e = d / 2f; c.drawRoundRect(card.left + e, card.top + e, card.right - e, card.bottom - e, q - e, q - e, rim)
    }
    private fun cover(c: Canvas, p: Pic, dx: Float, z: Float, a: Float) {
        if (a <= 0f) return
        c.save(); c.translate(dx, 0f); c.scale(z, z, art.centerX(), art.centerY()); val q = 14f * d; val v = p.of
        if (v != null) {
            m.setScale(art.width() / v.art.width, art.height() / v.art.height); m.postTranslate(art.left, art.top); p.shader!!.setLocalMatrix(m)
            pic.shader = p.shader; pic.alpha = (255 * a).toInt(); c.drawRoundRect(art, q, q, pic)
        } else {
            flat.color = ink; flat.alpha = (30 * a).toInt(); c.drawRoundRect(art, q, q, flat); flat.alpha = (190 * a).toInt()
            val x = art.centerX(); val y = art.centerY(); val u = art.width() / 100f
            c.drawOval(x - 22f * u, y + 8f * u, x - 2f * u, y + 23f * u, flat); c.drawOval(x + 4f * u, y + 2f * u, x + 24f * u, y + 17f * u, flat)
            shape.rewind(); shape.moveTo(x - 6f * u, y + 15f * u); shape.lineTo(x - 6f * u, y - 19f * u); shape.lineTo(x + 24f * u, y - 26f * u); shape.lineTo(x + 24f * u, y + 9f * u)
            shape.lineTo(x + 20f * u, y + 9f * u); shape.lineTo(x + 20f * u, y - 15f * u); shape.lineTo(x - 2f * u, y - 10f * u); shape.lineTo(x - 2f * u, y + 15f * u); shape.close(); c.drawPath(shape, flat)
        }
        c.restore()
    }
    private fun say(c: Canvas, s: Shown, dx: Float, a: Float) {
        if (a <= 0f) return
        name.alpha = (240 * a).toInt(); c.drawText(s.title, art.left + dx, art.bottom + 21f * d, name)
        note.alpha = ((if (ink == Color.WHITE) 205 else 160) * a).toInt(); c.drawText(s.artist, art.left + dx * 0.7f, art.bottom + 38f * d, note)
    }

    private fun wedge(x: Float, y: Float, w: Float, h: Float, to: Float) { shape.moveTo(x - to * w / 2f, y - h / 2f); shape.lineTo(x + to * w / 2f, y); shape.lineTo(x - to * w / 2f, y + h / 2f); shape.close() }
    private fun glyph(c: Canvas, i: Int, x: Float, y: Float) {
        val k = push[i]; val full = flat.alpha
        // Hundida se achata; al soltar tiembla como los demás controles, y las flechas dan un tironcito hacia su lado.
        c.save(); c.translate((i - 1) * 4f * d * k, 0f); c.scale(1f - 0.10f * k, 1f - 0.24f * k, x, y)
        if (i != 1) { val to = (i - 1).toFloat(); shape.rewind(); wedge(x - 4.6f * d, y, 9.6f * d, 12.4f * d, to); wedge(x + 4.6f * d, y, 9.6f * d, 12.4f * d, to); c.drawPath(shape, flat) }
        else {
            // De la flecha a la pausa: una encoge mientras crece la otra.
            val p = sound.coerceIn(0f, 1f); val on = (2f * p - 1f).coerceAtLeast(0f); val off = (1f - 2f * p).coerceAtLeast(0f)
            if (on > 0f) { val z = 0.5f + 0.5f * sound; flat.alpha = (full * on).toInt(); c.save(); c.scale(z, z, x, y); for (e in 0..1) { val l = x + (if (e == 0) -7f else 2f) * d; c.drawRoundRect(l, y - 9f * d, l + 5f * d, y + 9f * d, 1.6f * d, 1.6f * d, flat) }; c.restore() }
            if (off > 0f) { val z = 1f - 0.5f * sound; flat.alpha = (full * off).toInt(); c.save(); c.scale(z, z, x, y); shape.rewind(); wedge(x + 1.2f * d, y, 16.5f * d, 19f * d, 1f); c.drawPath(shape, flat); c.restore() }
            flat.alpha = full
        }
        c.restore()
    }
    private fun mix(a: Int, b: Int, k: Float): Int { fun ch(s: Int): Int { val v = a shr s and 255; return (v + ((b shr s and 255) - v) * k).toInt() }; return Color.rgb(ch(16), ch(8), ch(0)) }

    private companion object {
        const val BLUE = 0xFF4F71FF.toInt()
        val F1 = floatArrayOf(1.3f, 1.9f, 1.6f, 2.1f); val F2 = floatArrayOf(2.9f, 3.4f, 4.1f, 3.7f)
        /** Hasta dónde sube cada barra, en dp. */
        val TOP = floatArrayOf(19f, 29f, 24f, 16f)
    }
}
