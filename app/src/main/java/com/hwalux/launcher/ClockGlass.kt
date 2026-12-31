package com.hwalux.launcher

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.graphics.Typeface
import android.os.Handler
import android.os.Looper
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * La hora, la fecha y la temperatura con letras de cristal luminoso: dejan ver el fondo doblado por
 * su relieve, con el borde encendido del lado de la luz. El relieve se calcula una vez por minuto,
 * fuera del hilo principal; en cada cuadro solo se pinta un rectángulo con un shader ligero.
 */
class ClockGlass(private val d: Float, private val onReady: () -> Unit) {
    /** Un trozo de la línea de la fecha; [x] es su izquierda respecto al centro del reloj. */
    data class Part(val text: String, val x: Float)
    /** Todo lo que decide la forma de las letras. El origen es el centro de la base de la hora. */
    data class Spec(val clock: String, val clockSize: Float, val parts: List<Part>, val dateSize: Float, val gap: Float, val iconX: Float, val narrow: Float = 1f, val stem: Float = 0f, val lead: Float = LEADING, val cells: Numerals.Cells? = null)

    /** Relieve ya calculado: normal en rojo y verde; en azul, la letra (hasta 0,5) y su profundidad desde el contorno. */
    private class Relief(val spec: Spec, val map: BitmapShader, val halo: Bitmap, val left: Float, val top: Float, val w: Int, val h: Int, val split: Float, val tall: Float,
        /** Con los renglones sueltos: la sombra del de abajo ([halo] es entonces la del de arriba) y dónde se separan. */ val low: Bitmap? = null, val seam: Int = 0)

    private val puffy by lazy { RuntimeShader(GLASS_HEAD + GLASS_TEXT) }
    private val sheet by lazy { RuntimeShader(GLASS_HEAD + FLAT_TEXT) }
    private val paint = Paint()
    /** Lámina plana en vez de cifras infladas. El relieve calculado es el mismo: solo cambia cómo se pinta. */
    var flat = false
    private val haloPaint = Paint(Paint.FILTER_BITMAP_FLAG)
    /** Hay profundidad (la persona de la foto delante): la sombra se marca más. */
    var deep = false
    private val matrix = Matrix()
    private val dst = RectF()
    private val main = Handler(Looper.getMainLooper())
    private var cur: Relief? = null
    private var building: Spec? = null
    /** Lo que se está enseñando y si hay otro relieve en camino. */
    val shown: Spec? get() = cur?.spec
    val busy: Boolean get() = building != null

    /**
     * Dibuja las letras con el origen en ([cx], [base]) y devuelve lo que se ve ahora: al cambiar el
     * minuto o el tamaño, lo anterior sigue hasta que lo nuevo está listo (unas centésimas). La
     * primera vez no hay nada que enseñar y devuelve null, salvo con [now].
     */
    fun draw(c: Canvas, spec: Spec, clock: Paint, date: Paint, cx: Float, base: Float, soft: Shader, atX: Float, atY: Float, tiltX: Float, tiltY: Float, dark: Boolean, ink: Boolean, now: Boolean, tint: FloatArray? = null, solid: Float = 0f, sharp: Shader? = null, sharpK: Float = 0f, clear: Float = 0f, veil: Float = 0f, /** 0: entero; 1: solo el renglón de arriba; 2: solo el de abajo, cada uno con su sombra. */ part: Int = 0): Spec? {
        if (cur?.spec != spec) {
            val ready = latest?.takeIf { it.spec == spec }
            if (ready != null) { cur = ready; building = null }
            else if (now) cur = build(spec, clock, date)
            else if (building != spec) {
                building = spec
                val ck = Paint(clock); val dt = Paint(date)
                Thread {
                    val r = build(spec, ck, dt)
                    main.post { if (building == spec) { building = null; cur = r; latest = r; onReady() } }
                }.start()
            }
        }
        val r = cur ?: return null
        val shader = if (flat) sheet else puffy; paint.shader = shader
        // Una lámina apenas despega del fondo: con la sombra entera parecería gruesa.
        val airy = if (flat) 0.27f else 1f
        val x = cx + r.left; val y = base + r.top

        // Sombra suave que despega las letras: cae lejos de la luz y se desplaza al inclinar el teléfono, como si flotaran sobre el fondo.
        val lx = -0.55f + tiltX * 1.3f; val ly = -0.85f - tiltY * 0.9f
        val l = max(hypot(lx, ly), 0.001f)
        // Con la persona de la foto delante, la hora flota más: la sombra cae más lejos y se separa más al inclinar.
        val far = (if (ink) 3f else 6f + 4f * min(1f, hypot(tiltX, tiltY))) * d * (if (deep) 1.7f else 1f)
        val grow = 3f * d
        haloPaint.color = Color.BLACK
        haloPaint.alpha = ((if (ink) 22 else if (dark) 90 else 80) * (if (deep) 1.35f else 1f) * airy).toInt()
        dst.set(x - grow, y - grow, x + r.w + grow, y + r.h + grow)
        dst.offset(-lx / l * far, -ly / l * far + 2f * d)
        if (part != 2) c.drawBitmap(r.halo, null, dst, haloPaint)
        if (part != 1) r.low?.let { c.drawBitmap(it, null, dst, haloPaint) }
        // Encima, el resplandor.
        haloPaint.color = Color.WHITE
        haloPaint.alpha = ((if (ink) 150 else if (dark) 80 else 70) * (1f - 0.85f * solid) * (1f - 0.55f * clear) * airy).toInt()
        dst.set(x, y - 1f * d, x + r.w, y + r.h - 1f * d)
        if (part != 2) c.drawBitmap(r.halo, null, dst, haloPaint)
        if (part != 1) r.low?.let { c.drawBitmap(it, null, dst, haloPaint) }

        matrix.setTranslate(x, y)
        r.map.setLocalMatrix(matrix)
        shader.setInputShader("soft", soft)
        shader.setInputShader("sharp", sharp ?: soft)
        shader.setFloatUniform("iSharp", if (sharp != null) sharpK else 0f)
        shader.setFloatUniform("iClear", clear)
        shader.setFloatUniform("iVeil", veil)
        shader.setInputShader("relief", r.map)
        shader.setFloatUniform("iAt", atX, atY)
        shader.setFloatUniform("iRefract", 40f * d)
        shader.setFloatUniform("iSplit", base + r.split)
        shader.setFloatUniform("iSpan", base - r.tall, r.tall)
        shader.setFloatUniform("iInk", if (ink) 1f else 0f)
        shader.setFloatUniform("iDark", if (dark) 1f else 0f)
        shader.setFloatUniform("iLight", lx / l, ly / l)
        shader.setFloatUniform("iSpace", if (GlassMaterial.space) 1f else 0f, tiltX, tiltY, 0f)
        shader.setFloatUniform("iFrom", atX, atY)
        shader.setFloatUniform("iDp", GlassMaterial.DP)
        if (tint != null) shader.setFloatUniform("iTint", tint) else shader.setFloatUniform("iTint", 1f, 1f, 1f, 0f)
        shader.setFloatUniform("iSolid", solid)
        val m = PAD * d - 2f * d
        c.drawRect(x + m, if (part == 2) y + r.seam else y + m, x + r.w - m, if (part == 1) y + r.seam else y + r.h - m, paint)
        return r.spec
    }

    private fun build(s: Spec, clockPaint: Paint, datePaint: Paint): Relief {
        val ck = Paint(clockPaint).apply { clearShadowLayer(); color = Color.WHITE; textAlign = Paint.Align.LEFT; textSize = s.clockSize; textScaleX = s.narrow; typeface = HEAVY }
        if (s.stem > 0f) rounded(ck, s.stem)
        val dt = Paint(datePaint).apply { clearShadowLayer(); color = Color.WHITE; textAlign = Paint.Align.LEFT }
        val pad = (PAD * d).roundToInt()
        val lines = s.clock.split('\n')
        val own = s.cells // cifras propias de Hwalux, en dos columnas iguales
        val cw = if (own != null) Numerals.width(lines[0], own) - s.stem else lines.maxOf { ck.measureText(it) }
        val above = if (own != null) (lines.size - 1) * (own.h + own.gapY) else (lines.size - 1) * s.lead * s.clockSize
        val out = s.stem / 2f // el contorno asoma por fuera de la letra
        var lo = -cw / 2f - out; var hi = cw / 2f + out
        for (p in s.parts) { lo = min(lo, p.x); hi = max(hi, p.x + dt.measureText(p.text)) }
        val left = kotlin.math.floor(lo) - pad
        val rise = kotlin.math.ceil(if (own != null) above + own.h else s.clockSize * 0.80f + above + out) + pad
        val w = (hi - left).toInt() + pad + 1
        val h = (rise + s.gap + s.dateSize * 0.4f).toInt() + pad
        val split = s.gap - s.dateSize * 1.05f
        val cut = (rise + split).toInt()

        val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val bc = Canvas(b)
        if (own != null) {
            if (own.block || own.sleek) ck.style = Paint.Style.FILL else { ck.style = Paint.Style.STROKE; ck.strokeWidth = own.stem }
            bc.drawPath(Numerals.path(lines, own, -Numerals.width(lines[0], own) / 2f - left, rise - above - own.h), ck)
        } else if (s.stem <= 0f) for (i in lines.indices) bc.drawText(lines[i], -ck.measureText(lines[i]) / 2f - left, rise - (lines.size - 1 - i) * s.lead * s.clockSize, ck)
        else {
            val path = android.graphics.Path(); val one = android.graphics.Path(); val box = RectF()
            // Cuánto se aparta del centro un contorno por la separación entre cifras: se mide en una hora simétrica.
            ck.getTextPath("00:00", 0, 5, 0f, 0f, path); path.computeBounds(box, true)
            val fix = ck.measureText("00:00") / 2f - box.centerX()
            for (i in lines.indices) {
                ck.style = Paint.Style.FILL
                ck.getTextPath(lines[i], 0, lines[i].length, fix - ck.measureText(lines[i]) / 2f - left, rise - (lines.size - 1 - i) * s.lead * s.clockSize, path)
                // Relleno y contorno por separado: juntos se restan donde se solapan (los cruces del 4).
                bc.drawPath(path, ck)
                // Los dos puntos son más pequeños que el trazo, y su contorno dejaría un anillo dentro: bolas macizas.
                val pm = android.graphics.PathMeasure(path, true)
                do {
                    one.reset(); pm.getSegment(0f, pm.length, one, true); one.computeBounds(box, true)
                    val r = max(box.width(), box.height()) / 2f
                    if (r > 0f && r < s.clockSize * 0.12f) bc.drawCircle(box.centerX(), box.centerY(), r + out, ck)
                } while (pm.nextContour())
                ck.style = Paint.Style.STROKE
                bc.drawPath(path, ck)
            }
        }
        for (p in s.parts) bc.drawText(p.text, p.x - left, rise + s.gap, dt)
        val px = IntArray(w * h)
        b.getPixels(px, 0, w, 0, 0, w, h)
        var cov = FloatArray(px.size) { (px[it] ushr 24) / 255f }
        val sleek = own?.sleek == true
        if (own != null && (own.block || sleek)) {
            // Las esquinas de las macizas se redondean a la vez, por dentro y por fuera: desenfocar un poco y volver a cortar.
            val corner = if (sleek) min(CORNER * d, own.stem * 0.07f) else CORNER * d
            val soft = blur(cov, w, 0, h, corner); val k = corner * 2.5066f
            for (i in soft.indices) soft[i] = ((soft[i] - 0.5f) * k + 0.5f).coerceIn(0f, 1f)
            cov = soft
        }

        // Cúpula: el desenfoque de la letra hace de altura, y su pendiente, de normal.
        // Las macizas son una lámina: cara lisa y bisel estrecho.
        val round = if (own?.block == true) 6.5f * d else if (sleek) s.stem * 0.28f else if (s.stem > 0f) s.stem * 0.32f else s.clockSize * 0.032f
        // El filo, a la vez en otro hilo: es la otra mitad del trabajo.
        var rim = cov
        val side = Thread { rim = blur(cov, w, 0, h, 1.1f * d) }.also { it.start() }
        val big = blur(cov, w, 0, cut, round)
        val small = blur(cov, w, cut, h, s.dateSize * 0.045f)
        side.join()
        val edge = rim
        for (y in 0 until h) {
            val src = if (y < cut) big else small
            val y0 = if (y < cut) 0 else cut; val y1 = if (y < cut) cut else h
            val sigma = if (y < cut) round else s.dateSize * 0.045f
            val k = sigma * 2.5066f
            for (x in 0 until w) {
                val i = y * w + x
                if (cov[i] <= 0f) { px[i] = FLAT; continue }
                val gx = (src[i + (if (x < w - 1) 1 else 0) - y0 * w] - src[i - (if (x > 0) 1 else 0) - y0 * w]) / 2f
                val gy = (src[i + (if (y < y1 - 1) w else 0) - y0 * w] - src[i - (if (y > y0) w else 0) - y0 * w]) / 2f
                px[i] = (0xFF shl 24) or (enc(-gx * k) shl 16) or (enc(-gy * k) shl 8) or ((cov[i] + if (cov[i] >= 1f) ((edge[i] - 0.5f) * 2f).coerceIn(0f, 1f) else 0f) * 127.5f + 0.5f).toInt()
            }
        }
        b.setPixels(px, 0, w, 0, 0, w, h)
        // Con mipmaps: al encogerse (el reloj del bloqueo con el álbum abierto) el relieve se promedia en vez de saltar de píxel en píxel.
        b.setHasMipMap(true)
        val map = BitmapShader(b, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply { setMaxAnisotropy(4) }

        // Halo: a un cuarto de tamaño, que es todo lo que necesita algo tan suave.
        val q = 4; val hw = (w + q - 1) / q; val hh = (h + q - 1) / q
        fun shade(from: Int, to: Int): Bitmap {
            val lowRes = FloatArray(hw * hh)
            for (y in from until to) for (x in 0 until w) lowRes[y / q * hw + x / q] += cov[y * w + x] / (q * q)
            val halo = blur(lowRes, hw, 0, hh, 7f * d / q)
            val hb = Bitmap.createBitmap(hw, hh, Bitmap.Config.ARGB_8888)
            hb.setPixels(IntArray(halo.size) { ((halo[it].coerceIn(0f, 1f) * 255f + 0.5f).toInt() shl 24) or 0xFFFFFF }, 0, hw, 0, 0, hw, hh)
            return hb.extractAlpha()
        }
        // En «Bloque» alguien puede quedar entre los dos renglones: cada uno lleva su sombra, o la de las horas le caería encima cortada.
        val seam = if (own?.block == true && lines.size == 2) (rise - own.h - own.gapY / 2f).roundToInt() else 0
        return Relief(s, map, shade(0, if (seam > 0) seam else h), left, -rise, w, h, split, above + (own?.h ?: (s.clockSize * 0.72f)), if (seam > 0) shade(seam, h) else null, seam)
    }

    private fun enc(v: Float) = (v.coerceIn(-1f, 1f) * 127f + 128f).roundToInt()

    /** Desenfoque casi gaussiano (tres cajas) de las filas [from]..[to] de una imagen de ancho [w]. */
    private fun blur(src: FloatArray, w: Int, from: Int, to: Int, sigma: Float): FloatArray {
        val h = to - from
        var a = src.copyOfRange(from * w, to * w); var b = FloatArray(a.size)
        val r = max(1, ((sqrt(4f * sigma * sigma + 1f) - 1f) / 2f).roundToInt()); val n = 1f / (2 * r + 1)
        for (pass in 0 until 3) {
            for (y in 0 until h) box(a, b, y * w, 1, w, r, n)
            columns(b, a, w, h, r, n)
        }
        return a
    }

    /** Lo mismo en vertical, pero avanzando por filas enteras: saltar de fila en cada píxel era casi todo el tiempo. */
    private fun columns(a: FloatArray, b: FloatArray, w: Int, h: Int, r: Int, n: Float) {
        val sum = FloatArray(w)
        for (y in 0..min(r, h - 1)) { val at = y * w; for (x in 0 until w) sum[x] += a[at + x] }
        for (y in 0 until h) {
            val at = y * w
            for (x in 0 until w) b[at + x] = sum[x] * n
            if (y + r + 1 < h) { val i = (y + r + 1) * w; for (x in 0 until w) sum[x] += a[i + x] }
            if (y - r >= 0) { val i = (y - r) * w; for (x in 0 until w) sum[x] -= a[i + x] }
        }
    }

    private fun box(a: FloatArray, b: FloatArray, at: Int, step: Int, len: Int, r: Int, n: Float) {
        var sum = 0f
        for (i in 0..min(r, len - 1)) sum += a[at + i * step]
        for (i in 0 until len) {
            b[at + i * step] = sum * n
            if (i + r + 1 < len) sum += a[at + (i + r + 1) * step]
            if (i - r >= 0) sum -= a[at + (i - r) * step]
        }
    }

    companion object {
        /** Las últimas letras hechas: al volver a crear el escritorio aparecen desde el primer cuadro. */
        private var latest: Relief? = null

        /**
         * Cifras redondeadas: un trazo muy fino engordado con un contorno de puntas y esquinas redondas.
         * Al estirarlas, el grosor sigue igual en vertical y en horizontal.
         */
        fun rounded(p: Paint, stem: Float) {
            p.typeface = THIN; p.style = Paint.Style.FILL_AND_STROKE; p.strokeWidth = stem
            p.strokeJoin = Paint.Join.ROUND; p.strokeCap = Paint.Cap.ROUND
            // El contorno engorda hacia fuera: sin separarlas, las cifras se tocarían.
            p.letterSpacing = stem / p.textSize * 0.72f
        }
        private val THIN: Typeface = Typeface.create(Typeface.DEFAULT, 200, false)

        /** Distancia entre renglones de la hora apilada, en tamaños de letra. */
        const val LEADING = 0.84f
        /** Trazo más grueso que el de las letras lisas: hace falta cuerpo para ver el fondo dentro. */
        val HEAVY: Typeface = Typeface.create(Typeface.DEFAULT, 900, false)
        /** Margen para el halo, en dp. */
        private const val PAD = 24f
        private const val CORNER = 1.7f
        private const val FLAT = (0xFF shl 24) or (128 shl 16) or (128 shl 8)

        /** Lo que comparten los dos cristales. */
        private const val GLASS_HEAD = """
uniform shader soft;
uniform shader relief;
uniform float2 iAt; // del lienzo a la pantalla, que es donde está el fondo
uniform float iRefract;
uniform float iSplit;
uniform float2 iSpan;
uniform float2 iLight;
uniform float iInk;
uniform float iDark;
uniform float4 iTint; // color del cristal y cuánto tiñe
uniform float iSolid; // 0: cristal; 1: color liso
uniform shader sharp; // la foto sin desenfocar
uniform float iSharp; // cuánto se ve nítida a través
uniform float iClear; // 0: esmerilado; 1: transparente
uniform float iVeil; // el velo oscuro que lleva la foto encima
${Shaders.STARS}
"""

        /**
         * Cristal plano: una lámina que deja pasar el fondo casi recto, difuminado y algo más claro. El canto es un filo fino, y una sola
         * franja de luz de celeste a lila cruza toda la hora y se mueve al inclinar.
         */
        private const val FLAT_TEXT = """
half4 main(float2 p) {
    half4 m = relief.eval(p);
    if (m.b < 0.004) return half4(0.0);
    half cov = min(m.b * 2.0, 1.0);
    float deep = max(m.b * 2.0 - 1.0, 0.0);
    float2 n = (float2(m.rg) - 128.0 / 255.0) * 2.0;
    float ln = length(n);
    float2 dir = n / max(ln, 0.05);
    float fine = step(iSplit, p.y); // la fecha
    float k = 1.0 - fine;
    float rim = (1.0 - smoothstep(0.05, 0.95, deep)) * k;
    float2 q = p + iAt + dir * rim * iDp * 7.0;
    half3 bg = soft.eval(q).rgb;
    // De partida (0,6) es esmerilado del todo; a partir de ahí la foto se va viendo nítida, y por debajo se vuelve lechoso.
    float open = smoothstep(0.62, 1.0, iClear);
    if (iSharp > 0.0 && open > 0.0) bg = mix(bg, sharp.eval(q).rgb * half(1.0 - iVeil), half(open * 0.9 * k));
    float milk = 1.0 - smoothstep(0.0, 0.6, iClear);
    half lum = dot(bg, half3(0.2126, 0.7152, 0.0722));
    half3 vivid = clamp(mix(half3(lum), bg, 1.12), half3(0.0), half3(1.0));
    half3 c = vivid * half(1.16 - 0.08 * open) + half3(0.085, 0.088, 0.105) * half(1.0 - 0.6 * open);
    c = mix(c, half3(0.93, 0.94, 0.98), half(0.34 * milk));
    // Sobre lo oscuro, sin brillos que la dibujen, la hora se perdía: ahí la lámina coge más luz.
    c += half3(0.15, 0.16, 0.20) * half(k * (1.0 - smoothstep(0.08, 0.42, float(lum))) * (1.0 - 0.5 * open));
    // Sobre un fondo casi blanco no se puede aclarar más: se ahúma con el tono de la marca.
    half pale = half(max(smoothstep(0.70, 0.88, float(lum)), 0.9 * iInk));
    c = mix(c, vivid * half3(0.56, 0.59, 0.77), pale * 0.76);
    c = mix(c, mix(half3(1.0), half3(0.07, 0.09, 0.18), half(iInk)), half(0.88 * fine));
    if (iSpace.x > 0.5) {
        float calm = k * smoothstep(0.30, 0.75, deep);
        if (calm > 0.0) c += (stars(p, 17.0 * iDp, 0.12, 5.0) * 0.55 + stars(p, 46.0 * iDp, 0.09, 37.0) * 0.85) * half(calm);
    }
    c = mix(c, half3(iTint.rgb), half(iTint.a * k));

    float2 u = (p - float2(0.0, iSpan.x + iSpan.y * 0.5)) / iSpan.y;
    float a = dot(u, float2(0.80, 0.60)) + 0.16 - iSpace.y * 0.9 - iSpace.z * 0.5;
    float glow = exp(-a * a * 16.0) * k;
    half3 hue = mix(half3(0.66, 0.84, 1.0), half3(0.84, 0.74, 1.0), half(smoothstep(-0.22, 0.22, a)));
    c += hue * half(glow * mix(0.17, 0.12, float(pale)));
    float face = dot(dir, iLight) * smoothstep(0.02, 0.10, ln);
    float hit = pow(max(face, 0.0), 1.6);
    float back = pow(max(-face, 0.0), 2.4);
    c += mix(hue, half3(1.0), 0.45) * half(rim * (0.10 + 0.50 * hit + 0.18 * back + 0.16 * glow));
    // Un resto de grosor en el lado de la sombra.
    c *= half(1.0 - 0.07 * k * smoothstep(0.1, 0.8, ln) * max(-face, 0.0) * (1.0 - rim));
    c = mix(clamp(c, half3(0.0), half3(1.0)), half3(iTint.rgb), half(iSolid * k));
    return half4(c * cov, cov);
}
"""

        private const val GLASS_TEXT = """
half4 main(float2 p) {
    half4 m = relief.eval(p);
    if (m.b < 0.004) return half4(0.0);
    half cov = min(m.b * 2.0, 1.0);
    float deep = max(m.b * 2.0 - 1.0, 0.0);
    float2 n = (float2(m.rg) - 128.0 / 255.0) * 2.0;
    float edge = min(length(n), 1.0);
    float3 N = normalize(float3(n, 0.10 + sqrt(1.0 - edge * edge)));
    float fine = step(iSplit, p.y); // la fecha: trazo fino, más llena para leerse bien

    // El fondo a través del relieve. Sin separar los colores en el bisel: hacía de prisma y dejaba filos amarillos y rosas.
    float2 off = n * iRefract * mix(1.0, 0.1, fine);
    half3 bg = soft.eval(p + iAt + off).rgb;
    if (iSharp > 0.0) {
        // Cristal claro: la foto se ve tal cual, solo torcida por el relieve.
        half3 sh = sharp.eval(p + iAt + off).rgb;
        bg = mix(bg, sh * half(1.0 - iVeil), half(iSharp * 0.85 * (1.0 - fine)));
    }

    half lum = dot(bg, half3(0.2126, 0.7152, 0.0722));
    half3 vivid = clamp(mix(half3(lum), bg, 1.35), half3(0.0), half3(1.0));
    // Los reflejos son luz casi blanca, con solo un resto del color del fondo.
    half3 sheen = mix(half3(dot(vivid, half3(0.2126, 0.7152, 0.0722))), vivid, 0.22);
    // El tono del fondo a toda luz y algo aclarado: el esmerilado se tiñe del fondo en vez de volverse lechoso.
    half top = max(max(vivid.r, vivid.g), vivid.b);
    half3 pale = mix(vivid / max(top, 0.22), half3(1.0), 0.32);
    float v = clamp((p.y - iSpan.x) / iSpan.y, 0.0, 1.0);

    // En las espaciales, menos blanco: las estrellas necesitan algo menos claro detrás.
    // Claro: cristal encendido por dentro, más arriba que abajo. Sobre fondos casi blancos, ahumado.
    float body = (mix(0.42, 0.20, v) + mix(0.09, 0.04, iDark)) * (1.0 - 0.45 * iSpace.x) * (1.0 - 0.80 * iClear);
    half3 lit = mix(vivid, mix(pale, half3(1.0), half(fine)), half(mix(body * 1.05, 0.90, fine)));
    half3 smoke = mix(vivid * 0.50, half3(0.07, 0.09, 0.18), half(mix(mix(0.62, 0.36, v), 0.80, fine)));
    half3 c = mix(lit, smoke, half(iInk));
    half3 rimCol = half3(1.0);
    if (iSpace.x > 0.5) {
        // Letras espaciales: una nebulosa de cian a violeta por dentro y unas pocas estrellas.
        float2 u = (p + iFrom) / iDp * 0.015 + iSpace.yz * 0.15;
        float w = 0.5 + 0.5 * sin(u.x * 1.4 + 1.7 * sin(u.y * 1.2) + v * 1.6);
        half3 neb = mix(half3(0.42, 0.70, 1.0), half3(0.66, 0.46, 1.0), half(w));
        c = mix(c, mix(neb, vivid * neb * 1.25, half(0.35 + 0.35 * iDark)), half((1.0 - fine) * 0.15));
        float calm = (1.0 - fine) * smoothstep(0.30, 0.75, deep);
        if (calm > 0.0) {
            c += (stars(p, 17.0 * iDp, 0.12, 5.0) * 0.55 + stars(p, 46.0 * iDp, 0.09, 37.0) * 0.85) * half(calm);
        }
        rimCol = mix(half3(0.86, 0.98, 1.06), half3(1.06, 0.92, 1.04), half(0.5 + 0.5 * n.x));
    }

    c = mix(c, half3(iTint.rgb), half(iTint.a * (1.0 - fine)));

    float face = dot(n / max(length(n), 0.06), iLight) * smoothstep(0.02, 0.12, length(n));
    float spec = pow(max(face, 0.0), 2.5);
    float back = pow(max(-face, 0.0), 2.5);
    float k = 1.0 - fine;
    // Filo de luz en el contorno y, hacia dentro, el brillo que deja el bisel.
    float line = 1.0 - smoothstep(0.05, 0.75, deep);
    c += rimCol * half(k * line * (0.22 + 0.55 * spec + 0.30 * back) * mix(1.0, 0.75, iInk));

    // Cifra inflada: el costado refleja el entorno (la luz del fondo, vista del revés y casi sin color).
    float fres = pow(1.0 - N.z, 1.6) * k;
    half3 env = soft.eval(p + iAt - n * iRefract * 4.5).rgb;
    env = mix(half3(dot(env, half3(0.2126, 0.7152, 0.0722))), env, 0.22);
    half3 sky = mix(env, mix(pale, half3(1.0), 0.80), half(0.55 * (1.0 - 0.45 * iClear) * smoothstep(0.25, -0.75, N.y)));
    c = mix(c, sky, half(0.72 * fres));
    // Lado en sombra: da volumen sin ensuciar el color.
    c *= half(1.0 - k * 0.26 * smoothstep(0.15, 0.95, dot(N.xy, -iLight)) * (1.0 - line));
    // La luz que atraviesa el cristal se junta en el lado contrario.
    float through = smoothstep(0.35, 0.80, dot(N.xy, -iLight)) * (1.0 - smoothstep(0.80, 1.0, dot(N.xy, -iLight)));
    c += sheen * half(k * 0.40 * through);
    // Brillo nítido de una ventana alargada y, alrededor, uno ancho; los dos siguen la inclinación.
    float3 H = normalize(float3(iLight * 0.85, 1.0));
    float nh = max(dot(N, H), 0.0);
    c += half3(k * (0.80 * smoothstep(0.972, 0.992, nh) + 0.22 * pow(nh, 14.0)) * mix(1.0, 0.7, iInk));
    c = mix(clamp(c, half3(0.0), half3(1.0)), half3(iTint.rgb), half(iSolid * (1.0 - fine)));
    return half4(c * cov, cov);
}
"""
    }
}
