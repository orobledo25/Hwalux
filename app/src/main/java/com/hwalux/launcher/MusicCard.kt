package com.hwalux.launcher

import android.graphics.Bitmap
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.CornerPathEffect
import android.graphics.LinearGradient
import android.os.SystemClock
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.graphics.Typeface
import android.text.TextPaint
import android.text.TextUtils
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/** Las tarjetas del bloqueo en el cristal de Hwalux: el canto dobla el fondo y coge la luz según se inclina el teléfono. */
internal class CardGlass(private val d: Float, private val dark: Boolean, /** Más cristal y menos lámina, para los paneles: el velo, más fino, y el canto, más grueso. */ private val rich: Boolean = false) {
    private val g = GlassMaterial(GlassMaterial.ONE)
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    fun draw(c: Canvas, box: RectF, r: Float, soft: Shader, alpha: Float, tiltX: Float, tiltY: Float, /** De 0 a 1: sobre el álbum, claro en los dos temas, porque el fondo ya es oscuro. */ over: Float = 0f) {
        g.clear(); g.add(box, r)
        // El blanco justo para leer encima, con la tinta clara o la oscura.
        if (rich) { g.tint = if (dark) 0.09f else 0.27f; g.refractPx = 38f * d; g.bezelPx = min(20f * d, min(box.width(), box.height()) * 0.34f); g.chroma = 0.06f; g.shadow = 0.6f }
        else { g.tint = if (dark) 0.15f else 0.40f; g.refractPx = 20f * d; g.bezelPx = 13f * d; g.chroma = 0.09f; g.shadow = 0.45f }
        if (over > 0f) g.tint += (0.12f - g.tint) * over
        p.shader = g.paintShader(soft, tiltX, tiltY); p.alpha = (255 * alpha).toInt()
        c.drawRect(box.left - ROOM * d, box.top - ROOM * d, box.right + ROOM * d, box.bottom + ROOM * d, p)
    }
    private var trio: GlassMaterial? = null
    /** Prepara el cristal de los botones antes del primer gesto: hacerlo a mitad del dedo sería un tropiezo. */
    fun warm() { if (trio == null) trio = GlassMaterial(GlassMaterial.THREE) }
    /** La tarjeta y los botones que salen de ella, en un solo cristal: hasta [merge] px de distancia siguen unidos por un cuello. */
    fun drops(c: Canvas, box: RectF, r: Float, one: RectF, two: RectF, merge: Float, soft: Shader, tiltX: Float, tiltY: Float) {
        val m = trio ?: GlassMaterial(GlassMaterial.THREE).also { trio = it }
        m.clear(); m.add(box, r); var right = box.right
        for (b in arrayOf(one, two)) if (!b.isEmpty) { m.add(b, min(b.width(), b.height()) / 2f); right = max(right, b.right) }
        if (rich) { m.tint = if (dark) 0.09f else 0.27f; m.refractPx = 38f * d; m.bezelPx = 20f * d; m.chroma = 0.06f; m.shadow = 0.6f }
        else { m.tint = if (dark) 0.15f else 0.40f; m.refractPx = 20f * d; m.bezelPx = 13f * d; m.chroma = 0.09f; m.shadow = 0.45f }
        m.mergePx = merge
        p.shader = m.paintShader(soft, tiltX, tiltY); p.alpha = 255
        c.drawRect(box.left - ROOM * d, box.top - ROOM * d, right + ROOM * d, box.bottom + ROOM * d, p)
    }
    /** Lo que ocupa la sombra alrededor, en dp. */
    companion object { const val ROOM = 14f }
}

/**
 * La tarjeta de música debajo del reloj del bloqueo. Al tocarla, la carátula crece hasta ser un álbum y su color llena la
 * pantalla; es la misma tarjeta todo el tiempo: cada pieza viaja de un sitio al otro, y su cristal se vuelve la lámina que
 * reúne título, avance y botones.
 */
internal class MusicCard(private val d: Float, private val dark: Boolean, private val rich: Boolean = false, private val redraw: () -> Unit) {
    private val ink = if (dark) Color.WHITE else 0xFF141A2E.toInt()
    private val glass = Paint(Paint.ANTI_ALIAS_FLAG)
    private val pane = CardGlass(d, dark, rich)
    private val flat = Paint(Paint.ANTI_ALIAS_FLAG)
    private val picture = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val wash = Paint(Paint.DITHER_FLAG or Paint.FILTER_BITMAP_FLAG)
    private fun text(size: Float, weight: Int) = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { textSize = size * d; typeface = Typeface.create(Typeface.DEFAULT, weight, false) }
    private val title = text(15f, 600)
    private val artist = text(13.5f, 400)
    private val small = text(12f, 400).apply { fontFeatureSettings = "tnum" }
    private val icon = Paint(Paint.ANTI_ALIAS_FLAG)
    private val box = RectF(); private val art = RectF(); private val bar = RectF()
    private val shape = Path(); private val m = Matrix()

    private var track: LockTrack? = null
    private var gone = true
    private var cover: Cover? = null
    private var before: Cover? = null
    /** Paso de una carátula a otra. */
    private var mix = 1f
    /** 0 a 1: si hay tarjeta. */
    var room = 0f
        private set
    /** 0: tarjeta; 1: álbum a toda la pantalla. */
    var open = 0f
        private set
    private val grow = Spring { v -> open = v; redraw() }
    /** 0: píldora abajo, entre la linterna y la cámara; 1: tarjeta debajo del reloj. */
    var up = 0f
        private set
    private val lift = Spring { v -> up = v; redraw() }
    /** La tarjeta está arriba o va hacia allí. */
    val raised: Boolean get() = if (lift.isRunning) lift.target > 0.5f else up > 0.5f
    fun raise(on: Boolean) = lift.start(up, if (on) 1f else 0f, 0f, 0.42f, 0.86f, 0.001f)
    /** Con la linterna y la cámara abajo: el álbum se sube para dejarles sitio. */
    var tight = false
    /** 1 sonando, 0 en pausa. */
    private var sound = 1f
    private var pressed = NONE
    private var push = 0f
    private var pushed = NONE
    /** Al arrastrar el progreso: dónde va el dedo, de 0 a 1. */
    private var finger = -1f
    private var knob = 0f
    /** Ahorro de energía: sin brillo que recorra el avance. */
    var calm = false
    // El avance, como en la cápsula: relleno en el color de la carátula, un brillo que lo recorre de vez en cuando
    // y una perla al final; al saltar de punto se desliza. Los botones: un reflejo arriba y luz teñida abajo.
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val sheen = Paint(Paint.ANTI_ALIAS_FLAG).apply { shader = LinearGradient(0f, 0f, 1f, 0f, intArrayOf(0x00FFFFFF, 0x80FFFFFF.toInt(), 0x00FFFFFF), null, Shader.TileMode.CLAMP) }
    private val gleam = Paint(Paint.ANTI_ALIAS_FLAG).apply { shader = LinearGradient(0f, 0f, 0f, 1f, 0x52FFFFFF, 0x00FFFFFF, Shader.TileMode.CLAMP) }
    private val caustic = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }
    private val halo = Paint(Paint.ANTI_ALIAS_FLAG)
    private val lm = Matrix()
    private val oval = RectF()
    private var fillFrom = 0; private var fillTo = 0
    /** Lo que enseña el avance (0..1) y de qué canción; -1 si aún nada. */
    private var shownPart = -1f
    private var shownOf: LockTrack? = null
    private var partMs = 0L
    /** Aún se desliza el avance o pasa el brillo: hacen falta cuadros. */
    var busy = false
        private set
    /** Los dos colores de la carátula: con ellos se tiñen el avance, el halo y la luz de los botones. */
    private val hue: Int get() = cover?.tone ?: 0xFF6E6BFF.toInt()
    private val hue2: Int get() = cover?.tone2 ?: Color.WHITE
    private fun towards(a: Int, b: Int, k: Float): Int {
        fun ch(s: Int) = ((a shr s and 255) + ((b shr s and 255) - (a shr s and 255)) * k).toInt()
        return Color.argb(255, ch(16), ch(8), ch(0))
    }
    /** Cuánto lleva el brillo de esta pasada (0..1), o -1 si ahora no pasa: uno cada [SHEEN_EVERY] ms mientras suena. */
    private fun sheenAt(t: LockTrack): Float {
        if (!t.playing || calm) return -1f
        val x = (SystemClock.uptimeMillis() % SHEEN_EVERY) / SHEEN_RUN
        return if (x < 1f) x else -1f
    }

    // ---- Quitarla con el dedo (solo en el panel) ----
    /** Cuánto se ha apartado de su sitio. */
    private var aside = 0f
    private var grip = 0f
    /** Lo que hay que hacer cuando haya salido del todo, y a qué distancia. */
    private var onOut: (() -> Unit)? = null
    private var limit = 0f
    private val tug = Spring { v -> aside = v; if (abs(v) >= limit) leave(); redraw() }
    private fun leave() { val o = onOut; onOut = null; o?.invoke() }
    private var trail: Glitter? = null
    private val moved = RuntimeShader("uniform shader s; uniform float x; half4 main(float2 p) { return s.eval(p + float2(x, 0.0)); }")
    fun grab() { tug.cancel(); onOut = null; grip = aside }
    fun drag(dx: Float) { aside = grip + dx; redraw() }
    /** Al soltar: se va si iba lejos o deprisa, como los demás avisos; si no, vuelve. [out]: ya salió. */
    fun release(w: Int, v: Float, up: Boolean, out: () -> Unit) {
        if (!up || !(abs(aside) > w * 0.35f || abs(v) > 900f * d && v * aside > 0f)) { tug.start(aside, 0f, if (up) v else 0f, 0.38f, 0.58f, 0.5f); return }
        val way = if (aside > 0f) 1f else -1f
        if (!android.animation.ValueAnimator.areAnimatorsEnabled()) { aside = way * w * 1.1f; out(); redraw(); return }
        trail = Glitter(14f * d, w - 14f * d, box.top, box.bottom, aside, d)
        onOut = out; limit = w * 1.03f
        tug.start(aside, way * w * 1.35f, v, 0.46f, 1f, 2f) { leave() }
    }

    private val k get() = open.coerceIn(0f, 1f)
    /** El color del álbum lo tapa todo: la luz de detrás no hace falta. */
    val covers: Boolean get() = open >= 0.999f && mix >= 1f && cover != null
    val song: LockTrack? get() = if (gone) null else track
    /** Milisegundos hasta que cambie el segundo, o 0 si nada avanza. */
    fun ticks(): Long {
        // Solo con la tarjeta o el álbum, que enseñan el progreso; la píldora no lo tiene y su movimiento va aparte.
        if (up <= 0.001f && open <= 0.001f) return 0L
        val t = song ?: return 0L
        if (!t.playing || t.length <= 0) return 0L
        // Despierta también para la próxima pasada del brillo.
        val second = 1010L - t.now() % 1000L
        return if (calm) second else min(second, (SHEEN_EVERY - SystemClock.uptimeMillis() % SHEEN_EVERY).coerceAtLeast(1L))
    }

    /** Al encender la pantalla: todo en su sitio, sin animación. */
    fun reset(t: LockTrack?, wide: Boolean) {
        grow.cancel(); lift.cancel(); tug.cancel(); aside = 0f; trail = null; onOut = null; track = t; gone = t == null; cover = t?.cover; before = null; mix = 1f
        room = if (gone) 0f else 1f; open = if (wide && !gone) 1f else 0f; up = open; sound = if (t?.playing != false) 1f else 0f
        pressed = NONE; push = 0f; finger = -1f; knob = 0f
    }

    fun take(t: LockTrack?) {
        if (t == null) { if (!gone) { gone = true; finger = -1f; if (spreading) spread(false) }; return }
        // Vuelve a sonar algo después de un silencio: tal como lo había dejado.
        if (gone) { gone = false; tug.cancel(); aside = 0f; onOut = null }
        if (t === track) return
        if (t.cover !== cover) { if (room > 0f) { before = cover; mix = 0f }; cover = t.cover }
        track = t
    }

    val spreading: Boolean get() = if (grow.isRunning) grow.target > 0.5f else open > 0.5f
    /** Abrir el álbum también deja la tarjeta arriba: al cerrarlo vuelve a ella. */
    fun spread(on: Boolean) {
        // Desde la píldora, la tarjeta sube a la vez que se abre: antes aparecía arriba de golpe.
        if (on && up < 1f && !(lift.isRunning && lift.target > 0.5f)) raise(true)
        grow.start(open, if (on) 1f else 0f, 0f, 0.46f, 0.86f, 0.0008f)
    }

    /** Un paso de lo que cambia solo; devuelve si aún queda camino. */
    fun step(): Boolean {
        var left = grow.isRunning || lift.isRunning || tug.isRunning || trail != null
        fun go(a: Float, b: Float, speed: Float = 0.16f): Float { if (abs(b - a) < 0.004f) return b; left = true; return a + (b - a) * speed }
        room = go(room, if (gone) 0f else 1f); mix = go(mix, 1f, 0.11f); sound = go(sound, if (track?.playing == true) 1f else 0f, 0.18f)
        push = go(push, if (pressed != NONE) 1f else 0f, 0.3f); knob = go(knob, if (finger >= 0f) 1f else 0f, 0.22f)
        if (mix >= 1f) before = null
        return left
    }

    private val blend = RuntimeShader("uniform shader light; uniform shader was; uniform shader now; uniform float2 k; half4 main(float2 p) { return mix(light.eval(p), mix(was.eval(p), now.eval(p), k.y), k.x); }")

    /** El color del álbum por encima de la luz. */
    fun backdrop(c: Canvas) {
        if (k <= 0f) return
        val now = cover; val was = before
        if (was != null && mix < 1f) wash(c, was, k * if (now == null) 1f - mix else 1f)
        if (now != null) wash(c, now, k * if (was == null) 1f else mix) else { flat.color = Color.argb((46 * k).toInt(), 0, 0, 0); c.drawPaint(flat) }
    }
    private fun wash(c: Canvas, v: Cover, a: Float) { fit(v); wash.shader = v.backShader; wash.alpha = (255 * a).toInt(); c.drawPaint(wash) }
    private fun fit(v: Cover) { m.setScale(LockMusic.SCALE.toFloat(), LockMusic.SCALE.toFloat()); v.backShader.setLocalMatrix(m) }

    /** Lo que ve el cristal detrás: la luz, el álbum o el paso entre los dos. */
    fun behind(light: Shader): Shader {
        // También con la tarjeta cerrada: así el efecto ya está preparado cuando se abre y no da un tirón la primera vez.
        val now = cover ?: return light
        val was = before ?: now
        fit(now); if (was !== now) fit(was)
        blend.setInputShader("light", light); blend.setInputShader("was", was.backShader); blend.setInputShader("now", now.backShader)
        blend.setFloatUniform("k", k, mix)
        return blend
    }

    private fun mid(a: Float, b: Float) = a + (b - a) * open
    /** Cuánto se funde ahora la carátula con el fondo. */
    private var veil = 0f
    private val melt = RuntimeShader("uniform shader art; uniform float2 top; uniform float2 low; uniform float k; half4 main(float2 p) { float a = smoothstep(top.x, top.y, p.y) * (1.0 - smoothstep(low.x, low.y, p.y)); return art.eval(p) * half(mix(1.0, a, k)); }")
    private val at0 = RectF()
    /** Las barritas del álbum, en su propia vista. */
    var pulse: DockBeat? = null
    /** El color de la carátula, que pasa de uno a otro con ella; con él se enciende el fondo del panel. */
    val glow: Int get() { val was = before; return if (was != null && mix < 1f) towards(was.tone, hue, mix) else hue }
    /** El centro de la carátula. */
    val heartX: Float get() = art.centerX()
    val heartY: Float get() = art.centerY()
    /** De la tinta de la tarjeta al blanco del álbum. */
    private fun tone(alpha: Int): Int {
        fun ch(s: Int) = ((ink shr s and 255) + (255 - (ink shr s and 255)) * k).toInt()
        return Color.argb(alpha, ch(16), ch(8), ch(0))
    }

    /** [y]: dónde va la tarjeta cuando es tarjeta. */
    fun draw(c: Canvas, w: Int, h: Int, y: Float, seen: Float, soft: Shader, tiltX: Float, tiltY: Float, fade: Float = 1f, /** Hasta dónde llegan arriba el reloj y la fecha: la carátula empieza a verse debajo. */ foot: Float = 0f) {
        // Si no llega a dibujarse nada se mueve: al ocultarse a mitad de un brillo, el bloqueo seguía pidiendo cuadros sin parar.
        busy = false
        trail?.let { g -> val now = android.view.animation.AnimationUtils.currentAnimationTimeMillis(); g.passed(aside, y, now); if (!g.draw(c, now) && !tug.isRunning) trail = null }
        val t = track ?: return
        if (abs(aside) >= w) return // ya fuera: su hueco se cierra solo
        // Sube desde la píldora: aparece cuando ya va por la mitad del camino.
        val a = (room * seen * ((up - 0.2f) / 0.8f).coerceIn(0f, 1f)).coerceIn(0f, 1f)
        if (a * fade <= 0f) return
        val drop = (1f - up) * 90f * d
        // Recogida, la capa es solo del tamaño de la tarjeta.
        val under = if (k <= 0f) y + (HIGH + CardGlass.ROOM + 26f) * d + drop else h.toFloat(); val top0 = if (k <= 0f) y - CardGlass.ROOM * d else 0f
        val layer = if (a * fade < 0.999f) c.saveLayerAlpha(0f, top0, w.toFloat(), under, (255 * a * fade).toInt()) else c.save()
        c.translate(aside, (1f - a) * 26f * d + drop)
        // Se mueve la tarjeta, no lo que se ve a través de su cristal.
        val soft = if (aside == 0f) soft else moved.also { it.setInputShader("s", soft); it.setFloatUniform("x", aside) }

        // Dónde acaba cada cosa con el álbum abierto. En el bloqueo la carátula llega a los bordes y se funde con su propio color;
        // en el panel, o en una pantalla ancha, va entera.
        val melts = !rich && w < h * 0.62f
        val base = h - (if (rich) 0.13f * h else (if (tight) 128f else 112f) * d)
        val at1: Float; val s1: Float; val sheet: Float
        if (melts) { s1 = w * 1.08f; sheet = base - SHEET * d; at1 = sheet + 10f * d - s1 }
        else { at1 = max(h * 0.245f, foot + 14f * d); s1 = min(w - 80f * d, base - (SHEET + 22f) * d - at1).coerceAtLeast(90f * d); sheet = at1 + s1 + 22f * d }
        val left1 = (w - s1) / 2f; val half1 = min(w / 2f - 16f * d, 230f * d)

        // El cristal: la tarjeta se vuelve la lámina de abajo.
        box.set(mid(14f * d, w / 2f - half1), mid(y, sheet), mid(w - 14f * d, w / 2f + half1), mid(y + HIGH * d, sheet + SHEET * d))
        pane.draw(c, box, mid(24f, 28f) * d, soft, 1f, tiltX, tiltY, k)

        // La carátula. En pausa, el álbum se recoge un poco.
        val s0 = 90f * d
        val size = mid(s0, s1); val x = mid(28f * d, left1); val top = mid(y + 14f * d, at1)
        art.set(x, top, x + size, top + size)
        // La que llega a los bordes se recoge menos: no puede enseñar el suyo.
        val shrink = size * (if (melts) 0.014f * (1f - sound) + 0.006f * (if (pushed == COVER) push else 0f) else 0.05f * (1f - sound) + 0.012f * (if (pushed == COVER) push else 0f)) * k
        art.inset(shrink, shrink); art.offset(tiltX * 5f * d * k, tiltY * 4f * d * k)
        val round = mid(14f, if (melts) 0f else 22f).coerceAtLeast(1f) * d
        val low = 0.22f * (1f - k)
        if (low > 0.01f) shadow(c, low)
        veil = if (melts) k else 0f
        if (veil > 0f) { val from = max(foot, at1); melt.setFloatUniform("top", from, from + h * 0.13f); melt.setFloatUniform("low", sheet - 92f * d, sheet + 6f * d); melt.setFloatUniform("k", veil) }
        val now = cover; val was = before
        if (now == null || was == null && mix < 1f) blank(c, round)
        if (was != null && mix < 1f) picture(c, was, round, if (now == null) 1f - mix else 1f)
        if (now != null) picture(c, now, round, mix)

        // Título y artista.
        val tx0 = 28f * d + s0 + 14f * d
        val in1 = w / 2f - half1 + 20f * d
        val tx = mid(tx0, in1); val wide = mid(w - 30f * d - tx0, 2f * half1 - 40f * d)
        val names = wide - 42f * d * k
        // A mitad de camino la carátula les pasa por encima: se apagan y vuelven ya en su sitio.
        val clear = max(1f - 3f * k, (k - 0.6f) / 0.35f).coerceIn(0f, 1f)
        line(c, t.title, title, (255 * clear).toInt(), tx, mid(y + 34f * d, sheet + 36f * d), mid(1f, 1.34f), names)
        line(c, t.artist, artist, (190 * clear).toInt(), tx, mid(y + 53f * d, sheet + 57f * d), mid(1f, 1.06f), names)
        // Las barritas de lo que suena, a la altura del título, en el color de la carátula.
        val shownBars = ((k - 0.55f) / 0.45f).coerceIn(0f, 1f); val bars = pulse
        val bx = tx + wide - (4f * DockBeat.STEP + 1.7f) * d; val barY = sheet + 40f * d; val barInk = towards(hue, Color.WHITE, 0.3f)
        if (bars != null) {
            if (shownBars > 0.01f) { at0.set(bx, barY - 12f * d, bx + 1f, barY + 12f * d); bars.show(frame, outer * a * fade * shownBars, at0, null, t.playing, sound, bx, barY, barInk) } else bars.hide()
        } else if (shownBars > 0f) for (i in 0..4) {
            flat.color = barInk; flat.alpha = (255 * shownBars).toInt(); val hh = DockBeat.TALL[i] * d * (0.3f + 0.6f * sound) / 2f; val xx = bx + i * DockBeat.STEP * d
            c.drawRoundRect(xx - 1.7f * d, barY - hh, xx + 1.7f * d, barY + hh, 1.7f * d, 1.7f * d, flat)
        }

        // Progreso.
        val by = mid(y + 67f * d, sheet + 82f * d)
        bar.set(tx, by, tx + wide, by)
        if (t.length > 0) {
            val real = if (finger >= 0f) finger else (t.now() / t.length.toFloat()).coerceIn(0f, 1f)
            // Lo que se ve persigue a lo real: al saltar de punto (o al cambiar de canción a mitad) se desliza.
            val ms = SystemClock.uptimeMillis(); val dt = if (partMs == 0L) 0f else min(0.1f, (ms - partMs) / 1000f); partMs = ms
            if (shownPart < 0f || shownOf?.title != t.title || finger >= 0f) shownPart = real
            else if (abs(real - shownPart) > 0.0015f) { shownPart += (real - shownPart) * (1f - kotlin.math.exp(-dt / 0.09f)); busy = true }
            else shownPart = real
            shownOf = t
            val part = shownPart
            val th = mid(3.5f, 4f + 3f * knob) * d
            flat.color = tone(56); c.drawRoundRect(tx, by - th / 2f, tx + wide, by + th / 2f, th / 2f, th / 2f, flat)
            val end = tx + max(th, wide * part)
            // De un color de la carátula al otro; en la tarjeta clara, algo más hacia la tinta para que se lea.
            val to = towards(hue2, tone(235), 0.25f); val from = towards(hue, tone(235), 0.08f + 0.22f * (1f - k) * (if (dark) 0f else 1f))
            if (from != fillFrom || to != fillTo) { fillFrom = from; fillTo = to; fill.shader = LinearGradient(0f, 0f, 1f, 0f, from, to, Shader.TileMode.CLAMP) }
            lm.setScale(max(wide, 1f), 1f); lm.postTranslate(tx, 0f); fill.shader?.setLocalMatrix(lm)
            c.drawRoundRect(tx, by - th / 2f, end, by + th / 2f, th / 2f, th / 2f, fill)
            // De vez en cuando un brillo recorre lo ya escuchado; entre pasadas no se pide ningún cuadro.
            val run = sheenAt(t)
            if (run >= 0f && end > tx + th) {
                busy = true
                val span = SHEEN * d
                lm.setScale(span, 1f); lm.postTranslate(tx - span + (end - tx + span) * run, 0f); sheen.shader?.setLocalMatrix(lm)
                c.save(); c.clipRect(tx, by - th, end, by + th)
                c.drawRoundRect(tx, by - th / 2f, end, by + th / 2f, th / 2f, th / 2f, sheen); c.restore()
            }
            // La perla del final, con un halo del color de la carátula que se enciende al pasar el brillo.
            val glow = if (run >= 0f) kotlin.math.sin(run * Math.PI.toFloat()) else 0f
            halo.color = towards(hue, Color.WHITE, 0.15f); halo.alpha = ((0x30 + 0x40 * glow) * (1f - 0.5f * k)).toInt()
            c.drawCircle(end, by, th * (1.7f + 0.5f * glow), halo)
            flat.color = tone(245); c.drawCircle(end, by, th * mid(0.95f, 1.12f), flat)
            if (k > 0.3f) {
                small.color = tone((170 * (k - 0.3f) / 0.7f).toInt())
                val at = (part * t.length).toLong(); val end = "-" + clock(t.length - at)
                c.drawText(clock(at), tx, by + 20f * d, small); c.drawText(end, tx + wide - small.measureText(end), by + 20f * d, small)
            }
        }

        // Anterior, pausa y siguiente.
        val cy = mid(y + 93f * d, sheet + 141f * d); val cx = mid(tx0 + (w - 30f * d - tx0) / 2f, w / 2f); val gap = mid(60f, min(95f, half1 / d * 0.5f)) * d; val ic = mid(14.5f, 30f) * d
        // En la tarjeta son gotas; en la lámina, solo el dibujo: ya están sobre su cristal.
        val drop0 = (1f - 2.2f * k).coerceIn(0f, 1f)
        if (drop0 > 0f) {
            val r = mid(15.5f, 24f) * d; val big = mid(17.5f, 28f) * d
            val keys = if (drop0 < 1f) c.saveLayerAlpha(cx - gap - r * 2f, cy - big * 2f, cx + gap + r * 2f, cy + big * 2.2f, (255 * drop0).toInt()) else c.save()
            disc(c, PREVIOUS, cx - gap, cy, r, soft, tiltX, tiltY); disc(c, PLAY, cx, cy, big, soft, tiltX, tiltY); disc(c, NEXT, cx + gap, cy, r, soft, tiltX, tiltY)
            shine(c, PREVIOUS, cx - gap, cy, r); shine(c, PLAY, cx, cy, big); shine(c, NEXT, cx + gap, cy, r)
            c.restoreToCount(keys)
        }
        // Bajo el dedo, una luz redonda.
        if (k > 0f && push > 0f && pushed in PREVIOUS..NEXT) { flat.color = Color.WHITE; flat.alpha = (38 * push * k).toInt(); c.drawCircle(cx + (pushed - PLAY) * gap, cy, (27f + 5f * push) * d, flat) }
        icon.color = tone(240); icon.pathEffect = CornerPathEffect(ic * 0.10f)
        skip(c, cx - gap, cy, ic, -1f, PREVIOUS); skip(c, cx + gap, cy, ic, 1f, NEXT); play(c, cx, cy, mid(17f, 41f) * d)
        spot(PREVIOUS, cx - gap, cy); spot(PLAY, cx, cy); spot(NEXT, cx + gap, cy); reach = gap * 0.48f
        c.restoreToCount(layer)
    }

    private val dockPane = CardGlass(d, dark)
    private val dockSheet by lazy { FlatGlass(d) }
    /** La píldora, en cristal plano, a juego con la hora del bloqueo; y si sobre ese fondo se escribe en tinta oscura. */
    var plain = false; var plainInk = false
    private fun dockTone(alpha: Int) = if (!plain) tone(alpha) else if (plainInk) Color.argb(alpha, 27, 31, 46) else Color.argb(alpha, 255, 255, 255)
    private val dockBox = RectF(); private val thumb = RectF()
    private val dockTitle = text(13f, 600)
    private val dockArtist = text(11.5f, 400)

    /** Lo que se mueve en la píldora (carátula y barras), en su propia vista; null: se pinta aquí, quieto. */
    var beat: DockBeat? = null
    /** Dónde está el lienzo de [dock] dentro de la vista, y su transparencia de fuera. */
    val frame = Matrix()
    var outer = 1f

    /** La píldora de abajo: carátula redonda, título, artista y tres barras que bajan en pausa. [left] y [right]: el hueco entre los botones. */
    fun dock(c: Canvas, left: Float, right: Float, cy: Float, seen: Float, soft: Shader, tiltX: Float, tiltY: Float) {
        val t = track
        val a = (room * seen * (1f - up * 1.8f)).coerceIn(0f, 1f)
        if (t == null || a <= 0.01f) { dockBox.setEmpty(); beat?.hide(); return }
        val p = if (pushed == DOCK) push else 0f
        val sq = 1f - 0.04f * p
        val half = 25f * d * sq; val hw = (right - left) / 2f * sq; val cx = (left + right) / 2f; val y = cy - up * 40f * d
        dockBox.set(cx - hw, y - half, cx + hw, y + half)
        val layer = c.saveLayerAlpha(dockBox.left - 20f * d, dockBox.top - 20f * d, dockBox.right + 20f * d, dockBox.bottom + 24f * d, (255 * a).toInt())
        if (plain) dockSheet.draw(c, dockBox, half, soft, 1f, tiltX, tiltY, plainInk) else dockPane.draw(c, dockBox, half, soft, 1f, tiltX, tiltY)
        val s = dockBox.height() - 14f * d
        thumb.set(dockBox.left + 7f * d, dockBox.top + 7f * d, dockBox.left + 7f * d + s, dockBox.top + 7f * d + s)
        val now = cover
        val b = beat
        if (now != null && b == null) {
            m.setScale(thumb.width() / now.art.width, thumb.height() / now.art.height); m.postTranslate(thumb.left, thumb.top); now.artShader.setLocalMatrix(m)
            picture.shader = now.artShader; picture.alpha = 255; c.drawOval(thumb, picture)
        } else if (now == null) { flat.color = dockTone(40); c.drawOval(thumb, flat) }
        val tx = thumb.right + 10f * d; val room2 = dockBox.right - 34f * d - tx; val ty = dockBox.centerY()
        dockTitle.color = dockTone(255); dockArtist.color = dockTone(195)
        val name = fits.get(t.title, dockTitle, room2)
        if (t.artist.isEmpty()) c.drawText(name, tx, ty + 4.5f * d, dockTitle)
        else {
            c.drawText(name, tx, ty - 2.5f * d, dockTitle)
            c.drawText(fits.get(t.artist, dockArtist, room2), tx, ty + 12.5f * d, dockArtist)
        }
        val bx = dockBox.right - 25f * d
        if (b != null) b.show(frame, outer * a, thumb, now, t.playing, sound, bx, ty, dockTone(215))
        else {
            flat.color = dockTone(215)
            val bw = 2.6f * d
            for (i in 0..2) {
                val hgt = (if (i == 1) 14f else 9f) * d * (0.35f + 0.65f * sound); val x = bx + i * 4.6f * d
                c.drawRoundRect(x - bw / 2f, ty - hgt / 2f, x + bw / 2f, ty + hgt / 2f, bw / 2f, bw / 2f, flat)
            }
        }
        c.restoreToCount(layer)
    }

    private val spots = FloatArray(6)
    private var reach = 0f
    private fun spot(i: Int, x: Float, y: Float) { spots[i * 2] = x; spots[i * 2 + 1] = y }

    private fun clock(ms: Long): String { val s = ms / 1000; return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60) else "%d:%02d".format(s / 60, s % 60) }

    /** Título y artista ya recortados, en la tarjeta y en la píldora. */
    private val fits = TextFit(6)
    private fun line(c: Canvas, s: String, p: TextPaint, alpha: Int, x: Float, y: Float, scale: Float, wide: Float) {
        if (s.isEmpty()) return
        p.color = tone(alpha)
        c.save(); c.translate(x, y); c.scale(scale, scale)
        c.drawText(fits.get(s, p, wide / scale), 0f, 0f, p)
        c.restore()
    }

    private fun picture(c: Canvas, v: Cover, r: Float, a: Float) {
        m.setScale(art.width() / v.art.width, art.height() / v.art.height); m.postTranslate(art.left, art.top); v.artShader.setLocalMatrix(m)
        if (veil > 0f) { melt.setInputShader("art", v.artShader); picture.shader = melt } else picture.shader = v.artShader
        picture.alpha = (255 * a).toInt(); if (veil >= 1f) c.drawRect(art, picture) else c.drawRoundRect(art, r, r, picture)
    }

    /** Sin imagen: una nota sobre cristal. */
    private fun blank(c: Canvas, r: Float) {
        flat.color = tone(34); c.drawRoundRect(art, r, r, flat)
        val u = art.width() / 100f; val x = art.centerX(); val y = art.centerY()
        shape.reset()
        shape.addOval(x - 22f * u, y + 8f * u, x - 2f * u, y + 23f * u, Path.Direction.CW); shape.addOval(x + 4f * u, y + 2f * u, x + 24f * u, y + 17f * u, Path.Direction.CW)
        val stems = Path()
        stems.moveTo(x - 6f * u, y + 15f * u); stems.lineTo(x - 6f * u, y - 19f * u); stems.lineTo(x + 24f * u, y - 26f * u); stems.lineTo(x + 24f * u, y + 9f * u)
        stems.lineTo(x + 20f * u, y + 9f * u); stems.lineTo(x + 20f * u, y - 15f * u); stems.lineTo(x - 2f * u, y - 10f * u); stems.lineTo(x - 2f * u, y + 15f * u); stems.close()
        shape.op(stems, Path.Op.UNION)
        flat.color = tone(150); c.drawPath(shape, flat)
    }

    private val shade: Bitmap by lazy {
        Bitmap.createBitmap(128, 128, Bitmap.Config.ARGB_8888).also { Canvas(it).drawRoundRect(32f, 32f, 96f, 96f, 7f, 7f, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.BLACK; maskFilter = BlurMaskFilter(11f, BlurMaskFilter.Blur.NORMAL) }) }
    }
    private val shadeAt = RectF()
    private fun shadow(c: Canvas, a: Float) {
        val half = art.width() / 2f
        shadeAt.set(art); shadeAt.inset(-half, -half); shadeAt.offset(0f, art.height() * 0.05f)
        wash.shader = null; wash.alpha = (255 * a).toInt(); c.drawBitmap(shade, null, shadeAt, wash)
    }

    private fun press(i: Int) = if (pushed == i) 1f - 0.12f * push else 1f

    private val drops = Array(3) { GlassMaterial(GlassMaterial.ONE) }
    private val dropBox = RectF()
    /** El botón: una gota del mismo cristal que el resto. Bajo el dedo se hincha y se enciende. */
    private fun disc(c: Canvas, i: Int, x: Float, y: Float, r: Float, soft: Shader, tiltX: Float, tiltY: Float) {
        val on = if (pushed == i) push else 0f; val s = r * (1f + 0.07f * on); val g = drops[i]
        dropBox.set(x - s, y - s, x + s, y + s)
        g.clear(); g.add(dropBox, s)
        // Sobre el álbum, claro en los dos temas: el fondo ya es oscuro.
        g.tint = mid(if (dark) 0.14f else 0.34f, 0.15f); g.refractPx = r * 0.9f; g.bezelPx = r * 0.55f; g.chroma = 0.09f; g.shadow = mid(0.25f, 0.8f).coerceAtLeast(0f)
        g.glowX = x; g.glowY = y; g.glowRadius = r * 1.3f; g.glowStrength = 0.9f * on
        glass.shader = g.paintShader(soft, tiltX, tiltY); glass.alpha = 255
        val out = 16f * d
        c.drawRect(dropBox.left - out, dropBox.top - out * 0.7f, dropBox.right + out, dropBox.bottom + out * 1.3f, glass)
    }

    /**
     * Lo que la cápsula tiene encima del cristal: el de en medio lleva el color de la carátula, un reflejo de media luna
     * arriba y, abajo, la luz que atraviesa la gota teñida por la carátula. Al apretar, el reflejo se apaga un poco.
     */
    private fun shine(c: Canvas, i: Int, x: Float, y: Float, r: Float) {
        val on = if (pushed == i) push else 0f; val s = r * (1f + 0.07f * on)
        if (i == PLAY) { flat.color = hue; flat.alpha = (0x40 + 0x18 * on).toInt(); c.drawCircle(x, y, s, flat) }
        oval.set(x - s * 0.6f, y - s * 0.9f, x + s * 0.6f, y - s * 0.22f)
        lm.setScale(1f, oval.height()); lm.postTranslate(0f, oval.top); gleam.shader?.setLocalMatrix(lm)
        gleam.alpha = (255 * (1f - 0.4f * on)).toInt(); c.drawOval(oval, gleam)
        caustic.strokeWidth = max(1.2f * d, s * 0.06f); caustic.color = towards(hue2, Color.WHITE, 0.25f); caustic.alpha = 0x66
        val inset = s * 0.13f; oval.set(x - s + inset, y - s + inset, x + s - inset, y + s - inset)
        c.drawArc(oval, 40f, 100f, false, caustic)
    }

    private fun triangle(x: Float, y: Float, w: Float, h: Float, to: Float) { shape.moveTo(x - to * w / 2f, y - h / 2f); shape.lineTo(x + to * w / 2f, y); shape.lineTo(x - to * w / 2f, y + h / 2f); shape.close() }

    private fun skip(c: Canvas, x: Float, y: Float, size: Float, to: Float, i: Int) {
        val s = size * press(i)
        shape.reset(); triangle(x - s * 0.24f, y, s * 0.50f, s * 0.66f, to); triangle(x + s * 0.24f, y, s * 0.50f, s * 0.66f, to)
        c.drawPath(shape, icon)
    }

    /** Los dos dibujos se cruzan: uno se encoge mientras el otro crece. */
    private fun play(c: Canvas, x: Float, y: Float, size: Float) {
        val alpha = icon.alpha; val s = size * press(PLAY)
        if (sound < 1f) {
            val z = s * (0.6f + 0.4f * (1f - sound)); icon.alpha = (alpha * (1f - sound)).toInt()
            shape.reset(); triangle(x + z * 0.05f, y, z * 0.72f, z * 0.84f, 1f); c.drawPath(shape, icon)
        }
        if (sound > 0f) {
            val z = s * (0.6f + 0.4f * sound); val b = z * 0.22f; val r = z * 0.06f; icon.alpha = (alpha * sound).toInt(); icon.pathEffect = null
            c.drawRoundRect(x - z * 0.30f, y - z * 0.38f, x - z * 0.30f + b, y + z * 0.38f, r, r, icon)
            c.drawRoundRect(x + z * 0.30f - b, y - z * 0.38f, x + z * 0.30f, y + z * 0.38f, r, r, icon)
        }
        icon.alpha = alpha
    }

    /** Qué hay bajo el dedo. */
    fun at(x: Float, y: Float): Int {
        val t = song
        if (t == null || room < 0.5f) return NONE
        if (up < 0.5f) return if (!dockBox.isEmpty && x > dockBox.left - 6f * d && x < dockBox.right + 6f * d && y > dockBox.top - 12f * d && y < dockBox.bottom + 12f * d) DOCK else NONE
        for (i in PREVIOUS..NEXT) if (hypot(x - spots[i * 2], y - spots[i * 2 + 1]) < reach) return i
        if (open < 0.5f) return if (box.contains(x, y)) COVER else NONE
        if (t.seeks && t.length > 0 && abs(y - bar.top) < 20f * d && x > bar.left - 12f * d && x < bar.right + 12f * d) return BAR
        if (y <= art.bottom) return COVER
        return if (y < bar.top) TITLE else NONE
    }
    fun press(part: Int, on: Boolean) { pressed = if (on) part else NONE; if (on) { pushed = part; push = max(push, 0.5f) }; redraw() }
    fun scrub(x: Float) { finger = ((x - bar.left) / max(1f, bar.width())).coerceIn(0f, 1f); redraw() }
    /** Soltar el progreso: devuelve el momento elegido, o -1. */
    fun drop(): Long { val t = track; val f = finger; finger = -1f; redraw(); return if (t == null || f < 0f) -1L else (f * t.length).toLong() }

    companion object {
        /** Cada cuánto pasa el brillo por el avance mientras suena, cuánto tarda y cuánto mide (dp). */
        const val SHEEN_EVERY = 5000L
        const val SHEEN_RUN = 1100f
        const val SHEEN = 56f
        const val HIGH = 118f
        /** Alto de la lámina del álbum. */
        const val SHEET = 187f
        const val NONE = -1; const val PREVIOUS = 0; const val PLAY = 1; const val NEXT = 2; const val COVER = 3; const val BAR = 4; const val TITLE = 5; const val DOCK = 6
    }
}

/**
 * Lo que se mueve en la píldora mientras suena: la carátula gira despacio, como un disco, y late un poco con las tres
 * barras, que bailan. Es una vista aparte y baja: al moverse solo se vuelve a pintar ella, no el reloj con su luz.
 * El ritmo es propio: el de la canción solo se podría oír con permiso de micrófono, y eso no lo pide un launcher.
 */
internal class DockBeat(ctx: android.content.Context, private val d: Float, /** Las del álbum: cinco, algo mayores y sin carátula. */ private val five: Boolean = false) : android.view.View(ctx) {
    private val at = Matrix()
    private var fade = 0f
    private val thumb = RectF()
    private var cover: Cover? = null
    private var art: android.graphics.BitmapShader? = null
    private var playing = false
    private var sound = 0f
    private var bx = 0f
    private var by = 0f
    private var ink = 0
    private var shown = false
    /** Solo se mueve con la pantalla encendida y sin ahorro de batería; si no, se queda quieta donde estaba. */
    var live = false
        set(v) { if (field != v) { field = v; last = 0L; invalidate() } }
    /** Vuelta de la carátula, en grados, y tiempo del baile, en segundos. */
    private var turn = 0f
    private var clock = 0f
    private var last = 0L
    private val pic = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val bar = Paint(Paint.ANTI_ALIAS_FLAG)
    private val m = Matrix()
    private val box = RectF()
    private val lv = FloatArray(if (five) 5 else 3)

    init {
        isClickable = false; isFocusable = false
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        // Barras pequeñas y una vuelta lenta: a 60 Hz se ven igual y gastan la mitad.
        if (android.os.Build.VERSION.SDK_INT >= 35) requestedFrameRate = REQUESTED_FRAME_RATE_CATEGORY_NORMAL
    }

    /** Alto de la vista: la píldora entera cabe con margen. */
    val tall: Int get() = ((if (five) 28f else 72f) * d).toInt()

    fun show(frame: Matrix, alpha: Float, thumb: RectF, cover: Cover?, playing: Boolean, sound: Float, bx: Float, by: Float, ink: Int) {
        val changed = !shown || alpha != fade || at != frame || this.thumb != thumb || cover !== this.cover || playing != this.playing ||
            sound != this.sound || bx != this.bx || by != this.by || ink != this.ink
        if (!changed) return
        if (cover !== this.cover) {
            this.cover = cover
            art = cover?.let { android.graphics.BitmapShader(it.art, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply { filterMode = android.graphics.BitmapShader.FILTER_MODE_LINEAR } }
        }
        if (playing && !this.playing) last = 0L
        shown = true; at.set(frame); fade = alpha; this.thumb.set(thumb)
        this.playing = playing; this.sound = sound; this.bx = bx; this.by = by; this.ink = ink
        // La vista va donde está la píldora; así lo que se repinta es solo esa franja.
        box.set(thumb); at.mapRect(box)
        val top = kotlin.math.floor(box.centerY() - tall / 2f)
        if (translationY != top) translationY = top
        invalidate()
    }

    fun hide() { if (shown) { shown = false; invalidate() } }

    /** De 0 a 1: cómo va cada barra. Dos ondas que no coinciden nunca del todo, cada barra a su paso. */
    private fun level(i: Int): Float {
        val f1 = F1[i]; val f2 = F2[i]; val ph = i * 1.7f
        val tau = (2.0 * Math.PI).toFloat()
        val n = 0.6f * kotlin.math.sin(tau * f1 * clock + ph) + 0.4f * kotlin.math.sin(tau * f2 * clock + ph * 2.3f)
        return 0.5f + 0.5f * n
    }

    override fun onDraw(c: Canvas) {
        if (!shown || fade <= 0.01f) return
        val moving = live && playing
        if (moving) {
            val now = android.os.SystemClock.uptimeMillis()
            val dt = if (last == 0L) 0f else ((now - last) / 1000f).coerceAtMost(0.05f)
            last = now; clock += dt; turn = (turn + dt * 360f / SPIN_S * sound) % 360f
        }
        for (i in lv.indices) lv[i] = level(i)
        val beat = (lv[0] + lv[1] + lv[2]) / 3f
        c.save()
        c.translate(0f, -translationY)
        c.concat(at)
        val sh = art; val cv = cover
        if (sh != null && cv != null) {
            // Late con las barras, muy poco: se nota que va con algo, no que salte.
            val k = 1f + 0.03f * sound * beat
            val cx = thumb.centerX(); val cy = thumb.centerY()
            m.setScale(thumb.width() / cv.art.width, thumb.height() / cv.art.height); m.postTranslate(thumb.left, thumb.top)
            m.postRotate(turn, cx, cy)
            sh.setLocalMatrix(m)
            pic.shader = sh; pic.alpha = (255 * fade).toInt()
            c.save(); c.scale(k, k, cx, cy); c.drawOval(thumb, pic); c.restore()
        }
        bar.color = ink; bar.alpha = (Color.alpha(ink) * fade).toInt()
        val bw = (if (five) 3.4f else 2.6f) * d; val step = (if (five) STEP else 4.6f) * d
        for (i in lv.indices) {
            val hgt = (if (five) TALL[i] else if (i == 1) 14f else 9f) * d * (0.35f + 0.65f * sound * (0.3f + 0.7f * lv[i])); val x = bx + i * step
            c.drawRoundRect(x - bw / 2f, by - hgt / 2f, x + bw / 2f, by + hgt / 2f, bw / 2f, bw / 2f, bar)
        }
        c.restore()
        // EMUI no siempre hace caso a los 60 Hz pedidos y subía a 120 solo por estas barritas: a unos 30 se ven igual.
        if (moving) { if (five) postInvalidateDelayed(32L) else postInvalidateOnAnimation() }
    }

    companion object {
        /** Paso entre las barras del álbum y alto de cada una, en dp. */
        const val STEP = 6.2f
        val TALL = floatArrayOf(11f, 19f, 14f, 21f, 12f)
        private const val SPIN_S = 14f
        private val F1 = floatArrayOf(1.9f, 2.6f, 2.2f, 2.4f, 1.7f)
        private val F2 = floatArrayOf(3.7f, 4.4f, 5.1f, 3.9f, 4.7f)
    }
}

/**
 * El fondo del panel con el álbum abierto: los colores de lo de detrás sin sus formas (los iconos dejaban manchas) y un
 * resplandor del color de la carátula alrededor de ella.
 */
internal class AlbumLight {
    private val over = RuntimeShader(CODE); private val inside = RuntimeShader(CODE)
    private val paint = Paint(Paint.DITHER_FLAG)
    private var from: Shader? = null
    private var calm: Shader? = null

    /** Lo de detrás en unos pocos puntos y vuelto a suavizar. Se hace una vez por fondo. */
    private fun calm(soft: Shader, w: Int, h: Int): Shader {
        calm?.let { if (from === soft) return it }
        val tw = 48; val th = tw * h / w
        val b = Bitmap.createBitmap(tw * 2, th * 2, Bitmap.Config.ARGB_8888)
        Canvas(b).apply { scale(tw * 2f / w, th * 2f / h); drawPaint(Paint(Paint.FILTER_BITMAP_FLAG).apply { shader = soft }) }
        var s = b; for (k in intArrayOf(24, 12, 5)) s = Bitmap.createScaledBitmap(s, k, max(2, k * h / w), true)
        val out = Bitmap.createBitmap(tw, th, Bitmap.Config.ARGB_8888); val c = Canvas(out)
        val p = Paint(Paint.FILTER_BITMAP_FLAG or Paint.DITHER_FLAG).apply { colorFilter = android.graphics.ColorMatrixColorFilter(android.graphics.ColorMatrix().apply { setSaturation(1.25f) }) }
        c.drawBitmap(s, null, RectF(0f, 0f, tw.toFloat(), th.toFloat()), p)
        repeat(2) { LockMusic.soften(out, 7) }
        // Encima se escribe en blanco: con un fondo claro, la sombra justa.
        c.drawColor((255 * (0.42f * Wallpaper.lightness(out)).coerceIn(0f, 0.5f)).toInt() shl 24)
        val m = Matrix().apply { setScale(w / tw.toFloat(), h / th.toFloat()) }
        return android.graphics.BitmapShader(out, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply { filterMode = android.graphics.BitmapShader.FILTER_MODE_LINEAR; setLocalMatrix(m) }.also { calm = it; from = soft }
    }

    private fun set(s: RuntimeShader, below: Shader, calm: Shader, w: Int, h: Int, card: MusicCard, k: Float) {
        s.setInputShader("below", below); s.setInputShader("calm", calm)
        s.setFloatUniform("at", card.heartX, card.heartY, w * 0.60f, h * 0.33f); s.setColorUniform("hue", card.glow); s.setFloatUniform("k", k)
    }

    /** Pinta el fondo con fuerza [a] y devuelve lo que ve el cristal de encima. */
    fun draw(c: Canvas, w: Int, h: Int, soft: Shader, lens: Shader, card: MusicCard, a: Float): Shader {
        if (a <= 0f) return lens
        return try {
            val q = calm(soft, w, h)
            set(over, soft, q, w, h, card, 1f); paint.shader = over; paint.alpha = (255 * a).toInt(); c.drawPaint(paint)
            set(inside, lens, q, w, h, card, a); inside
        } catch (_: Throwable) { lens }
    }

    private companion object {
        const val CODE = "uniform shader below; uniform shader calm; uniform float4 at; layout(color) uniform half4 hue; uniform float k; half4 main(float2 p) { float g = clamp(1.0 - length((p - at.xy) / at.zw), 0.0, 1.0); g = g * g * (3.0 - 2.0 * g); half3 b = mix(calm.eval(p).rgb, hue.rgb, half(0.58 * g)); return half4(mix(below.eval(p).rgb, b, half(k)), 1.0); }"
    }
}
