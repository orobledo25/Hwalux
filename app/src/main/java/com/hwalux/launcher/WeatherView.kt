package com.hwalux.launcher

import android.content.Context
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RenderNode
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.graphics.Typeface
import android.os.SystemClock
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * El clima con su propio cielo: de día, al atardecer o de noche según la altura real del sol, y con las nubes, la lluvia, la nieve, la
 * niebla o la tormenta que haya. Con frío, el cielo y el sol palidecen y se escarcha el borde. Se mueve unos segundos al llegar a él y se para poco a poco; quieto es una imagen y no gasta nada.
 */
class WeatherView(ctx: Context) : LiveView(ctx) {
    private fun text(weight: Int) = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Typeface.create(Typeface.DEFAULT, weight, false) }
    private val big = text(300); private val title = text(500); private val body = text(400)
    private val shader = RuntimeShader(SKY)
    private val fill = Paint().apply { this.shader = this@WeatherView.shader }
    private val sky = RenderNode("hg-sky")
    private val label = RenderNode("hg-weather")
    /** La escarcha va aparte: no se mueve, así que el cielo puede hacerlo sin volver a calcularla. */
    private val ice = RenderNode("hg-ice")
    private val frost by lazy { RuntimeShader(FROST) }
    private val rime by lazy { Paint().apply { shader = frost } }

    private var data: Weather.Outlook? = null
    private var place = ""
    private var note = ""

    init {
        setOnClickListener {
            try { context.startActivity(WeatherWidget.open(context, data != null)) } catch (_: Throwable) { }
        }
    }

    /** En las muestras, la altura del sol la pone quien las hace. */
    internal var fixedSun: Float? = null

    fun show(o: Weather.Outlook?, place: String, note: String) {
        val turned = o?.now?.symbol != data?.now?.symbol
        data = o; this.place = place; this.note = note
        contentDescription = if (o == null) "$place, $note" else "$place, ${Weather.degrees(o.now.tempC)}, ${Weather.describe(o.now.symbol)}"
        wroteW = 0 // lo de antes se queda hasta que se dibuje lo nuevo
        if (turned && isAttachedToWindow) greet(true) else invalidate()
    }

    override fun onAttachedToWindow() { super.onAttachedToWindow(); WeatherWidget.watch(this); greet(false) }
    override fun onDetachedFromWindow() { super.onDetachedFromWindow(); WeatherWidget.unwatch(this); removeCallbacks(start) }

    // ---------------- Cuándo se mueve ----------------

    /** Segundos que le quedan de movimiento, los que lleva, y por dónde va el cielo. */
    private var left = 0f
    private var age = 0f
    private var time = (System.nanoTime() / 1_000_000L % 200_000L) / 1000f
    private var greeted = 0L
    private var partly = false
    private val start = Runnable { if (left <= 0f) age = 0f; left = MOVE_S; greeted = SystemClock.uptimeMillis(); invalidate() }

    /** Al llegar a él. Espera a que acabe la animación que lo trae y no se repite enseguida. */
    private fun greet(now: Boolean) {
        if (!now && greeted != 0L && SystemClock.uptimeMillis() - greeted < AGAIN_MS) return
        removeCallbacks(start); postDelayed(start, 600L)
    }

    override fun onWindowFocusChanged(has: Boolean) { super.onWindowFocusChanged(has); if (has) greet(false) else removeCallbacks(start) }

    override fun moved() {
        val edge = atX < -1f || atX + width > resources.displayMetrics.widthPixels + 1f
        if (partly && !edge) greet(false)
        partly = edge
    }

    override val ambient: Boolean get() = left > 0f
    override fun step(dt: Float): Boolean {
        if (left <= 0f) return false
        left -= dt; age += dt
        // Arranca y se para sin tirones.
        val a = min(age / 0.7f, 1f); val b = (left / 2.4f).coerceIn(0f, 1f)
        time += dt * a * a * (3f - 2f * a) * b * b * (3f - 2f * b)
        sky.discardDisplayList()
        return false
    }

    // ---------------- Dibujo ----------------

    private var wroteW = 0; private var wroteH = 0; private var wroteAt = 0L; private var wroteCorner = 0f

    override fun paint(c: Canvas, soft: Shader) {
        val w = width.toFloat(); val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        val now = System.currentTimeMillis(); val cold = chill()
        // El color del cielo sigue a la hora aunque no llegue un pronóstico nuevo.
        val stale = wroteW != width || wroteH != height || wroteCorner != corner || now - wroteAt !in 0L..600_000L
        if (!c.isHardwareAccelerated) { tune(w, h, now); c.drawRect(0f, 0f, w, h, fill); if (cold > 0f) { freeze(w, h); c.drawRect(0f, 0f, w, h, rime) }; write(c, w, h); return }
        if (stale || !sky.hasDisplayList()) {
            tune(w, h, now)
            sky.setPosition(0, 0, width, height); sky.setUseCompositingLayer(true, null)
            val r = sky.beginRecording(); try { r.drawRect(0f, 0f, w, h, fill) } finally { sky.endRecording() }
        }
        if (cold <= 0f) { if (ice.hasDisplayList()) ice.discardDisplayList() }
        else if (stale || !ice.hasDisplayList()) {
            freeze(w, h)
            ice.setPosition(0, 0, width, height); ice.setUseCompositingLayer(true, null)
            val r = ice.beginRecording(); try { r.drawRect(0f, 0f, w, h, rime) } finally { ice.endRecording() }
        }
        if (stale || !label.hasDisplayList()) {
            label.setPosition(0, 0, width, height); label.setUseCompositingLayer(true, null)
            val r = label.beginRecording(); try { write(r, w, h) } finally { label.endRecording() }
        }
        if (stale) { wroteW = width; wroteH = height; wroteAt = now; wroteCorner = corner }
        c.drawRenderNode(sky)
        if (cold > 0f) c.drawRenderNode(ice)
        label.translationX = atX.roundToInt() - atX; label.translationY = atY.roundToInt() - atY
        c.drawRenderNode(label)
    }

    private fun mix(a: Int, b: Int, k: Float): Int {
        val t = k.coerceIn(0f, 1f)
        fun ch(s: Int) = (((a shr s) and 255) + (((b shr s) and 255) - ((a shr s) and 255)) * t).roundToInt()
        return Color.rgb(ch(16), ch(8), ch(0))
    }
    private fun color(name: String, c: Int) = shader.setFloatUniform(name, Color.red(c) / 255f, Color.green(c) / 255f, Color.blue(c) / 255f)

    /** Cuánto se nota el frío: nada a [MILD]° o más, del todo a [BITTER]° o menos. */
    private fun chill(): Float {
        val k = ((MILD - (data ?: return 0f).now.tempC) / (MILD - BITTER)).coerceIn(0f, 1f)
        return k * k * (3f - 2f * k)
    }

    /** Pasa el frío a la escarcha, que deja más limpio el sitio de los textos de abajo. */
    private fun freeze(w: Float, h: Float) {
        val wide = wide(w, h); val u = d * (if (wide) min(h / (150f * d), w / (318f * d)) else min(w, h) / (150f * d))
        frost.setFloatUniform("iSize", w, h)
        frost.setFloatUniform("iDp", d)
        frost.setFloatUniform("iCorner", corner)
        frost.setFloatUniform("iCold", chill())
        frost.setFloatUniform("iCalm", h - (if (wide) 64f else 52f) * u)
    }

    /** Pasa el pronóstico al cielo. */
    private fun tune(w: Float, h: Float, now: Long) {
        val o = data
        val symbol = o?.now?.symbol ?: "clearsky"
        val s = symbol.substringBefore('_')
        val sun = (fixedSun ?: Weather.sunAt(context, now)).let { if (it.isNaN()) (if (symbol.endsWith("_night")) -20f else 40f) else it }
        val force = when { s.startsWith("light") -> 0.4f; s.startsWith("heavy") -> 1f; else -> 0.7f }
        val storm = "thunder" in s; val sleet = "sleet" in s
        val rain = if ("rain" in s || sleet) force * (if (sleet) 0.6f else 1f) else 0f
        val snow = if ("snow" in s || sleet) force * (if (sleet) 0.6f else 1f) else 0f
        val showers = "showers" in s
        val clouds = when { storm || rain > 0f || snow > 0f -> if (showers) 0.72f else 0.92f; s == "cloudy" -> 0.86f; s == "partlycloudy" -> 0.52f; s == "fair" -> 0.36f; s == "fog" -> 0.5f; else -> 0f }
        val grey = when { storm -> 1f; rain > 0f || snow > 0f -> if (showers) 0.7f else 0.92f; s == "cloudy" -> 0.78f; s == "fog" -> 0.85f; s == "partlycloudy" -> 0.2f; else -> 0f }
        // 0 de noche, 1 con el sol ya alto; el color del ocaso, solo cerca del horizonte.
        val day = ((sun + 7f) / 17f).coerceIn(0f, 1f)
        val dusk = exp(-(sun - 0.5f) * (sun - 0.5f) / 26f)
        var top = mix(0xFF0A1036.toInt(), 0xFF2470E4.toInt(), day); var low = mix(0xFF2C3A88.toInt(), 0xFF69B0F7.toInt(), day)
        val cold = chill()
        top = mix(top, mix(0xFF101A46.toInt(), 0xFF4F83C4.toInt(), day), cold * 0.85f); low = mix(low, mix(0xFF5C78B8.toInt(), 0xFF9CC3E8.toInt(), day), cold * 0.85f)
        top = mix(top, 0xFF3D4396.toInt(), dusk * 0.8f); low = mix(low, 0xFFE58A68.toInt(), dusk * 0.85f)
        val gTop: Int; val gLow: Int
        when {
            storm -> { gTop = 0xFF27304F.toInt(); gLow = 0xFF55607F.toInt() }
            snow > 0f -> { gTop = 0xFF5F7EA3.toInt(); gLow = 0xFF9DB3CC.toInt() }
            rain > 0f -> { gTop = 0xFF3B5474.toInt(); gLow = 0xFF6B859F.toInt() }
            s == "fog" -> { gTop = 0xFF74859A.toInt(); gLow = 0xFF9EABB9.toInt() }
            else -> { gTop = 0xFF4F6F96.toInt(); gLow = 0xFF87A0BB.toInt() }
        }
        val dim = 1f - day
        // Con el cielo cerrado, el sol y la luna no se ven.
        val open = 1f - ((grey - 0.2f) / 0.4f).coerceIn(0f, 1f)
        top = mix(top, mix(gTop, 0xFF0E1530.toInt(), dim * 0.78f), grey); low = mix(low, mix(gLow, 0xFF27325A.toInt(), dim * 0.78f), grey)
        shader.setFloatUniform("iSize", w, h)
        shader.setFloatUniform("iDp", d)
        shader.setFloatUniform("iCorner", corner)
        shader.setFloatUniform("iTime", time)
        color("iTop", top); color("iLow", low)
        val side = min(w, h)
        val sunny = ((sun + 3f) / 5f).coerceIn(0f, 1f) * open
        val orbX = if (wide(w, h)) w * 0.425f else w - side * 0.23f
        shader.setFloatUniform("iOrb", orbX, seat(w, h, orbX, side, sunny > 0f || sun < -2f && open > 0f), side)
        shader.setFloatUniform("iSun", sunny)
        color("iWarm", mix(mix(0xFFFFCF45.toInt(), 0xFFFFF0C4.toInt(), cold * 0.75f), 0xFFFFB066.toInt(), dusk))
        shader.setFloatUniform("iCold", cold * open)
        shader.setFloatUniform("iMoon", if (sun < -2f) (1f - day) * open else 0f)
        shader.setFloatUniform("iStars", ((-sun - 3f) / 7f).coerceIn(0f, 1f) * (1f - clouds * 0.9f))
        shader.setFloatUniform("iCloud", clouds)
        color("iLit", mix(mix(0xFFFFFFFF.toInt(), 0xFFFFC9A8.toInt(), dusk * 0.7f), 0xFF5E6B9C.toInt(), dim * 0.86f).let { mix(it, low, grey * 0.45f) })
        shader.setFloatUniform("iRain", rain)
        shader.setFloatUniform("iSnow", snow)
        shader.setFloatUniform("iFog", if (s == "fog") 1f else 0f)
        // Dos relámpagos tenues mientras se mueve; parado, ninguno.
        fun flash(at: Float) = (age - at).let { if (left <= 0f || it < 0f) 0f else exp(-it * 7f) * (0.75f + 0.25f * kotlin.math.cos(it * 40f)) }
        shader.setFloatUniform("iFlash", if (storm) 0.34f * (flash(1.3f) + 0.7f * flash(3.2f)) else 0f)
    }

    private fun wide(w: Float, h: Float) = w > h * 1.35f

    /** Hasta dónde puede llegar el nombre del sitio. */
    private var nameRoom = 0f
    /**
     * A qué altura van el sol o la luna. Arriba, en su esquina; si el nombre del sitio es largo y llegaría hasta ellos, bajan al hueco
     * que queda junto a los grados. Y si tampoco caben ahí (muchos grados bajo cero), se quedan arriba y es el nombre el que se encoge.
     */
    private fun seat(w: Float, h: Float, orbX: Float, side: Float, seen: Boolean): Float {
        val wide = wide(w, h); val u = scaleOf(w, h); val x = 18f * u
        val top = side * 0.23f
        nameRoom = if (wide) w * 0.5f - x else w - 2f * x
        if (!seen) return top
        val edge = orbX - side * 0.1f - 5f * u
        title.textSize = 15f * u
        if (x + min(title.measureText(place), nameRoom) <= edge) return top
        big.textSize = (if (wide) 46f else 50f) * u
        val temp = data?.let { Weather.degrees(it.now.tempC) } ?: "--°"
        if (x - 2f * u + big.measureText(temp) <= edge) return (if (wide) 59f else 63f) * u
        nameRoom = edge - x
        return top
    }
    private fun scaleOf(w: Float, h: Float) = d * (if (wide(w, h)) min(h / (150f * d), w / (318f * d)) else min(w, h) / (150f * d))

    /** Escribe [s]; si no cabe en [room], con la letra algo menor, y si ni así, recortado. */
    private fun put(c: Canvas, p: Paint, s: String, x: Float, y: Float, room: Float) {
        val was = p.textSize; val need = p.measureText(s)
        var t = s
        if (need > room && need > 0f) {
            p.textSize = was * max(room / need, SMALLEST)
            if (p.measureText(s) > room + 0.5f) t = s.take(p.breakText(s, true, room - p.measureText("…"), null)).trimEnd() + "…"
        }
        c.drawText(t, x, y, p); p.textSize = was
    }

    private fun write(c: Canvas, w: Float, h: Float) {
        // Siempre blanco: va sobre su propio cielo, no sobre el fondo.
        for (p in arrayOf(big, title, body)) { p.color = Color.WHITE; p.textAlign = Paint.Align.LEFT; p.setShadowLayer(5f * d, 0f, d, 0x4D000000) }
        val wide = wide(w, h)
        val u = d * (if (wide) min(h / (150f * d), w / (318f * d)) else min(w, h) / (150f * d))
        val x = 18f * u; val o = data
        title.textSize = 15f * u; body.textSize = 13f * u
        val range = if (o?.hi != null && o.lo != null) L("Máx. ", "H ") + Weather.degrees(o.hi) + L("  Mín. ", "  L ") + Weather.degrees(o.lo) else null
        val temp = if (o == null) "--°" else Weather.degrees(o.now.tempC)
        val state = if (o == null) note else Weather.describe(o.now.symbol)
        if (!wide) {
            put(c, title, place, x, 31f * u, nameRoom)
            big.textSize = 50f * u
            c.drawText(temp, x - 2f * u, 80f * u, big)
            // Abajo del todo, para que en uno más alto quede cielo a la vista.
            val end = h - 19f * u
            if (range != null) { put(c, body, range, x, end, w - 2f * x); put(c, title.also { it.textSize = 13f * u }, state, x, end - 18f * u, w - 2f * x) }
            else put(c, title.also { it.textSize = 13f * u }, state, x, end, w - 2f * x)
            return
        }
        val half = w * 0.5f
        put(c, title, place, x, 31f * u, nameRoom)
        big.textSize = 46f * u
        c.drawText(temp, x - 2f * u, 75f * u, big)
        title.textAlign = Paint.Align.RIGHT; body.textAlign = Paint.Align.RIGHT
        title.textSize = 13.5f * u
        put(c, title, state, w - x, 31f * u, half - x)
        if (range != null) put(c, body, range, w - x, 50f * u, half - x)
        val next = o?.next.orEmpty()
        if (next.isEmpty()) return
        val step = (w - 2f * 8f * u) / next.size
        body.textAlign = Paint.Align.CENTER; title.textAlign = Paint.Align.CENTER
        val hour = SimpleDateFormat(if (android.text.format.DateFormat.is24HourFormat(context)) "HH" else "h a", Locale.getDefault())
        for ((i, n) in next.withIndex()) {
            val cx = 8f * u + step * (i + 0.5f)
            body.textSize = 11f * u; body.alpha = 215
            put(c, body, hour.format(Date(n.at)).replace(".", "").replace("\u00a0", " "), cx, h - 50f * u, step - 2f * u)
            body.alpha = 255
            WeatherIcon.draw(c, n.symbol, cx, h - 35f * u, 21f * u)
            title.textSize = 13f * u
            c.drawText(Weather.degrees(n.tempC), cx + 1.5f * u, h - 13f * u, title)
        }
    }

    private companion object {
        /** Lo que se mueve cada vez, y cuánto tarda en volver a hacerlo. */
        const val MOVE_S = 7f
        /** Lo más que se encoge una letra para que quepa. */
        const val SMALLEST = 0.74f
        const val AGAIN_MS = 45_000L
        /** Los grados en que empieza a notarse el frío y en los que ya no va a más. */
        const val MILD = 5f
        const val BITTER = -8f
        const val NOISE = """
// Al final va y vuelve en lugar de saltar de 1 a 0: ahí la GPU redondeaba distinto a cada lado de una celda y se veía una grieta en las nubes.
float hash(float2 p) { p = fract(p * float2(0.1031, 0.1137)); p += dot(p, p.yx + 33.33); return abs(fract((p.x + p.y) * p.x * 0.713) * 2.0 - 1.0); }
float noise(float2 p) {
    float2 i = floor(p); float2 f = fract(p); f = f * f * (3.0 - 2.0 * f);
    return mix(mix(hash(i), hash(i + float2(1.0, 0.0)), f.x), mix(hash(i + float2(0.0, 1.0)), hash(i + float2(1.0, 1.0)), f.x), f.y);
}
float fbm(float2 p) {
    float v = 0.0; float a = 0.5;
    for (int i = 0; i < 4; i++) { v += a * noise(p); p = float2(p.x * 1.62 - p.y * 1.18, p.x * 1.18 + p.y * 1.62) + 7.3; a *= 0.5; }
    return v;
}
float rr(float2 p, float2 c, float2 b, float r) {
    float2 q = abs(p - c) - b + r;
    return min(max(q.x, q.y), 0.0) + length(max(q, float2(0.0))) - r;
}
"""
        const val SKY = NOISE + """
uniform float2 iSize;
uniform float iDp;
uniform float iCorner;
uniform float iTime;
uniform float3 iTop;
uniform float3 iLow;
uniform float3 iOrb;     // sitio del sol o de la luna, y el lado menor
uniform float iSun;
uniform float3 iWarm;     // su color: amarillo en lo alto, anaranjado al ponerse
uniform float iMoon;
uniform float iStars;
uniform float iCloud;
uniform float3 iLit;     // color de las nubes a la luz
uniform float iRain;
uniform float iSnow;
uniform float iFog;
uniform float iFlash;
uniform float iCold;

half4 main(float2 p) {
    float2 c = iSize * 0.5;
    float sd = rr(p, c, c, iCorner);
    float body = 1.0 - smoothstep(-0.9, 0.1, sd);
    if (body <= 0.0) return half4(0.0);
    float dp = iDp; float2 u = p / iOrb.z;
    float y = p.y / iSize.y;
    float3 col = mix(iTop, iLow, smoothstep(0.0, 1.0, y));

    if (iStars > 0.0) {
        float2 g = p / (13.0 * dp); float2 id = floor(g); float k = hash(id + 3.7);
        float2 at = float2(hash(id + 11.3), hash(id + 23.9)) * 0.7 + 0.15;
        float r = length(fract(g) - at) * 13.0;
        float tw = 0.62 + 0.38 * sin(iTime * (0.9 + k * 1.7) + k * 40.0);
        col += float3(0.85, 0.9, 1.0) * iStars * step(0.62, k) * tw * (0.35 + 0.65 * k) * (1.0 - smoothstep(0.35, 1.15, r)) * (1.0 - 0.6 * y);
    }
    float2 o = (p - iOrb.xy) / iOrb.z; float l = length(o);
    if (iSun > 0.0) {
        float breath = 1.0 + 0.05 * sin(iTime * 1.1);
        col += iWarm * float3(1.0, 0.88, 0.62) * iSun * (0.30 * exp(-l * 5.6 / breath) + 0.07 * exp(-l * 1.9));
        col = mix(col, iWarm * (1.03 - 0.9 * l), iSun * (1.0 - smoothstep(0.088, 0.100, l)));
        // Con mucho frío, el halo que hacen los cristales de hielo del aire.
        float ring = (l - 0.155) / 0.011;
        col += float3(exp(-ring * ring) * max(iCold - 0.8, 0.0) * 0.5 * iSun);
    }
    if (iMoon > 0.0) {
        float disc = 1.0 - smoothstep(0.079, 0.087, l);
        float cut = smoothstep(0.070, 0.086, length(o - float2(0.036, -0.026)));
        col += float3(0.55, 0.62, 0.95) * iMoon * 0.30 * exp(-l * 6.0);
        col = mix(col, float3(0.97, 0.95, 0.86), iMoon * disc * cut);
    }
    if (iCold > 0.6) {
        float cell = 27.0 * dp; float2 id = floor(p / cell); float k = hash(id + float2(71.3, 13.9));
        float2 g = abs(p - (id + 0.2 + 0.6 * float2(hash(id + 4.4), hash(id + 17.7))) * cell);
        float tw = 0.55 + 0.45 * sin(iTime * (1.1 + k) + k * 50.0);
        col += float3(step(0.72, k) * tw * (iCold - 0.5) * 1.3 * exp(-g.x * g.y / (0.4 * dp)) * exp(-(g.x + g.y) / (1.3 * dp)));
    }
    if (iCloud > 0.0) {
        float2 q = float2(u.x * 1.5 + iTime * 0.035, u.y * 2.5);
        float n = fbm(q + 0.35 * fbm(q * 1.4 - iTime * 0.02));
        float lift = fbm(q + float2(0.10, -0.16));
        // Más nubes arriba; abajo se abren para que se lean los textos.
        float need = mix(0.66, 0.30, iCloud) + 0.10 * y;
        float a = smoothstep(need, need + 0.24, n);
        float lit = clamp(0.62 + 2.2 * (n - lift), 0.25, 1.0);
        float3 shade = mix(mix(iTop, iLow, 0.45), iLit, lit);
        col = mix(col, shade, a * mix(0.80, 0.62, iCloud * y));
    }
    if (iFog > 0.0) {
        float f = 0.0;
        for (int i = 0; i < 3; i++) { float k = float(i); f += smoothstep(0.35, 0.8, noise(float2(u.x * (1.1 + 0.4 * k) + iTime * (0.05 + 0.02 * k) * (1.0 - 2.0 * mod(k, 2.0)), u.y * 5.0 + k * 9.0))); }
        col = mix(col, float3(0.86, 0.89, 0.93) * (0.35 + 0.65 * dot(iLow, float3(0.33))) * 1.15, 0.20 * f * iFog);
    }
    if (iRain > 0.0) {
        for (int i = 0; i < 3; i++) {
            float k = float(i); float z = 1.0 - 0.24 * k;
            float2 q = float2(p.x + p.y * 0.13, p.y) / (dp * z);
            float w = 11.0; float cx = floor(q.x / w); float h = hash(float2(cx, 5.0 + k * 17.0));
            float len = 74.0; float v = q.y / len - iTime * (2.5 + 0.7 * h) + h * 9.0;
            float on = step(1.0 - iRain * 0.62, hash(float2(cx + k * 31.0, floor(v))));
            float fy = fract(v); float fx = abs(fract(q.x / w) - 0.25 - 0.5 * h) * w;
            float drop = (1.0 - smoothstep(0.35, 0.95, fx)) * smoothstep(0.62, 0.90, fy) * (1.0 - smoothstep(0.95, 1.0, fy));
            col += float3(0.78, 0.87, 1.0) * drop * on * (0.29 - 0.07 * k);
        }
    }
    if (iSnow > 0.0) {
        for (int i = 0; i < 3; i++) {
            float k = float(i); float cell = (24.0 - 5.0 * k) * dp;
            float2 q = p + float2(sin(iTime * 0.7 + k * 2.0 + p.y / (46.0 * dp)) * 5.0 * dp, -iTime * (21.0 - 5.0 * k) * dp);
            float2 id = floor(q / cell); float h = hash(id + k * 19.0);
            float2 at = (float2(hash(id + 4.1 + k), hash(id + 8.7 + k)) * 0.6 + 0.2) * cell;
            float r = (1.0 + 1.3 * h) * (1.0 - 0.18 * k) * dp;
            float e = length(q - id * cell - at);
            col = mix(col, float3(1.0), step(1.0 - iSnow * 0.8, hash(id + 41.0 + k)) * (0.90 - 0.2 * k) * (1.0 - smoothstep(r * 0.45, r * 1.15, e)));
        }
    }
    col += float3(0.80, 0.85, 1.0) * iFlash * (1.0 - 0.6 * y);

    // Sigue siendo cristal: un canto fino con luz arriba a la izquierda y algo menos abajo.
    float2 n = normalize(p - c + 0.01);
    float face = dot(n, float2(-0.55, -0.84));
    col += float3(exp(-sd * sd / (1.3 * dp * dp)) * (0.10 + 0.34 * max(face, 0.0) + 0.16 * max(-face, 0.0)));
    // Un grano invisible, para que el degradado no haga franjas.
    col += (hash(p + 0.5) - 0.5) / 170.0;
    float a = body * 0.95;
    return half4(half3(clamp(col, float3(0.0), float3(1.0))) * half(a), half(a));
}
"""
        const val FROST = NOISE + """
uniform float2 iSize;
uniform float iDp;
uniform float iCorner;
uniform float iCold;
uniform float iCalm;      // desde qué altura hay textos

// Cada celda es una pluma de hielo: un nervio y sus barbas inclinadas.
float feather(float2 p, float f) {
    float2 i = floor(p); float best = 9.0; float2 g = float2(0.0); float turn = 0.0;
    for (int m = -1; m <= 1; m++) {
        for (int n = -1; n <= 1; n++) {
            float2 id = i + float2(float(m), float(n));
            float2 v = p - id - float2(hash(id + float2(3.1, 7.7)), hash(id + float2(11.3, 1.9)));
            float e = length(v);
            if (e < best) { best = e; g = v; turn = hash(id + float2(5.3, 2.9)) * 6.2832; }
        }
    }
    float2 k = float2(cos(turn), sin(turn));
    float along = dot(g, k); float off = abs(g.y * k.x - g.x * k.y);
    float barb = smoothstep(0.55, 1.0, abs(fract((along - off * 1.5) * f) - 0.5) * 2.0) * exp(-off * 2.6);
    return max(exp(-off * off / 0.0012), barb * 0.75) * (1.0 - smoothstep(0.45, 0.95, best));
}
half4 main(float2 p) {
    float2 c = iSize * 0.5;
    float sd = rr(p, c, c, iCorner);
    float body = 1.0 - smoothstep(-0.9, 0.1, sd);
    if (body <= 0.0) return half4(0.0);
    float side = min(iSize.x, iSize.y); float2 u = p / side;
    // Nace en el borde y avanza con el frío, sobre todo por las esquinas de abajo.
    float2 far = float2(min(p.x, iSize.x - p.x), iSize.y - p.y) / side;
    float reach = 0.03 + 0.17 * iCold + 0.16 * iCold * max(1.0 - length(far) / 0.62, 0.0);
    float grow = 1.0 + sd / side / reach + (fbm(u * 7.0) - 0.47) * 1.5;
    if (grow <= 0.0) return half4(0.0);
    float warp = (fbm(u * 4.0 + float2(3.0, 0.0)) - 0.4) * 0.35;
    float ice = 0.24 + 0.50 * feather(u * 6.5 + float2(warp, -warp), 7.0) + 0.26 * feather(u * 14.0 + float2(5.0 + warp, 9.0), 5.0);
    float calm = smoothstep(iCalm - 10.0 * iDp, iCalm, p.y) * smoothstep(9.0 * iDp, 17.0 * iDp, -sd);
    float a = min(smoothstep(0.0, 0.95, grow) * ice, 0.78) * min(iCold * 1.4, 1.0) * (1.0 - 0.6 * calm) * body * 0.95;
    return half4(half3(0.93, 0.97, 1.0) * half(a), half(a));
}
"""
    }
}
