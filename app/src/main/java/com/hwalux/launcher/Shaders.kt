package com.hwalux.launcher

/**
 * Shaders AGSL de Hwalux.
 *
 * LIGHT: fondo de "luz inmersiva" procedural (manchas de color suaves que se
 * mueven despacio, con parallax por inclinación y por página del launcher).
 *
 * GLASS: material de cristal aplicado como RenderEffect sobre el fondo ya
 * desenfocado. Une las tarjetas con un smooth-min (se funden como líquido al
 * acercarlas), refracta en el bisel, añade aberración cromática, tinte,
 * borde iluminado que sigue a la luz (giroscopio) y sombra suave.
 */
object Shaders {

    const val LIGHT = """
uniform float2 iResolution;
uniform float iTime;
uniform float2 iTilt;
uniform float iPage;
uniform float iDark;
// Recorrido al desbloquear: cuánto está desplazada la luz, altura de la franja y su brillo (todo 0 = en reposo).
uniform float3 iWave;
uniform float iLevel; // intensidad de la luz (1 = normal); los colores ya la llevan aplicada
// Paleta (ya resuelta para claro/oscuro): fondo y 5 manchas de luz.
uniform float3 iBg;
uniform float3 iC1;
uniform float3 iC2;
uniform float3 iC3;
uniform float3 iC4;
uniform float3 iC5;

float hash(float2 p) {
    return fract(sin(dot(p, float2(12.9898, 78.233))) * 43758.5453);
}

half3 blob(half3 col, float2 uv, float2 c, float r, half3 tint, float k) {
    float2 d = uv - c;
    float w = exp(-dot(d, d) / (r * r));
    return mix(col, tint, half(w * k));
}

half4 main(float2 fragCoord) {
    float aspect = iResolution.x / iResolution.y;
    float2 uv = fragCoord / iResolution.y;
    uv.y += iWave.x;
    float t = iTime * 0.12;
    float2 par = float2(iTilt.x * 0.05 - iPage * 0.16, iTilt.y * 0.04);
    half dk = half(iDark);

    half3 col    = half3(iBg);
    half3 blue   = half3(iC1);
    half3 violet = half3(iC2);
    half3 teal   = half3(iC3);
    half3 peach  = half3(iC4);
    half3 pink   = half3(iC5);

    col = blob(col, uv + par * 1.0, float2(aspect * (0.25 + 0.14 * sin(t * 1.1)), 0.20 + 0.08 * cos(t * 0.9)), 0.36, blue, 0.90);
    col = blob(col, uv + par * 0.6, float2(aspect * (0.85 + 0.12 * cos(t * 0.8)), 0.42 + 0.10 * sin(t * 1.3)), 0.30, violet, 0.85);
    col = blob(col, uv + par * 1.4, float2(aspect * (0.40 + 0.18 * sin(t * 0.7 + 2.0)), 0.68 + 0.08 * sin(t * 1.1)), 0.34, teal, 0.80);
    col = blob(col, uv + par * 0.8, float2(aspect * (0.90 + 0.08 * sin(t * 1.5 + 1.0)), 0.88 + 0.06 * cos(t)), 0.28, peach, 0.80);
    col = blob(col, uv + par * 1.2, float2(aspect * (0.10 + 0.10 * cos(t * 1.2 + 3.0)), 0.98), 0.26, pink, 0.70);

    // Barrido de luz diagonal que se desplaza al inclinar el teléfono.
    float2 dir = normalize(float2(0.55, 1.0));
    float band = dot(uv, dir) - (0.55 + iTilt.x * 0.35 + iTilt.y * 0.15);
    float sweep = exp(-band * band * 18.0);
    col += half3(sweep * iLevel * mix(0.10, 0.06, iDark));

    // Franja de luz que cruza la pantalla al desbloquear: se ensancha y se aclara a mitad de camino.
    if (iWave.z > 0.0) {
        float ex = fragCoord.x / iResolution.x - 0.5;
        float wy = fragCoord.y / iResolution.y - iWave.y - 0.16 * ex * ex;
        float wr = 0.08 + 0.14 * iWave.z;
        // De azul a violeta y a melocotón según baja, más encendidos que la propia luz.
        half3 c = iWave.y < 0.5 ? mix(blue, violet, half(iWave.y * 2.0)) : mix(violet, peach, half(iWave.y * 2.0 - 1.0));
        half3 lit = mix(c + (half3(1.0) - c) * 0.45, c * 1.30 + 0.10, dk);
        col = mix(col, lit, half(exp(-wy * wy / (wr * wr)) * iWave.z * 0.85));
    }

    // Grano mínimo para evitar bandas en los degradados.
    col += half3((hash(fragCoord) - 0.5) * (2.0 / 255.0));
    return half4(clamp(col, half3(0.0), half3(1.0)), 1.0);
}
"""

    /**
     * Fondos de cristal quietos, en los colores de la paleta elegida: un horizonte de luz y láminas de vidrio con el canto encendido. Se calculan una vez
     * y se guardan como imagen; en reposo no cuestan nada.
     */
    const val SCENE = """
uniform float2 iResolution;
uniform float iAspect; // ancho entre alto de lo que se ve
uniform float iKind;
uniform float iLevel;
uniform float iDark; // 1: de noche, láminas oscuras con el canto encendido; 0: de día, vidrio lechoso por el que entra el color
uniform float3 iBg;
uniform float3 iC1;
uniform float3 iC2;
uniform float3 iC3;
uniform float3 iC4;
uniform float3 iC5;

float3 hash3(float2 p) {
    float3 q = fract(float3(p.xyx) * float3(0.1031, 0.1030, 0.0973));
    q += dot(q, q.yzx + 33.33);
    return fract((q.xxy + q.yzz) * q.zyx);
}
// El vidrio es casi el mismo en todas: el color lo pone la luz.
float3 glass(float lift) {
    // Las paletas hondas (Petróleo, Estelar, Magma) llevan poco blanco: con más, el rojo de la lava se volvía salmón.
    if (iDark < 0.5) { return mix(mix(iBg, (iC1 + iC2 + iC5) / 3.0, 0.16), float3(1.0), (0.10 + 0.22 * lift) * mix(0.28, 1.0, smoothstep(0.50, 0.78, dot(iBg, float3(0.2126, 0.7152, 0.0722))))); }
    return iBg * 0.70 + (iC1 + iC2) * (0.045 + 0.035 * lift) + 0.026 + 0.020 * lift;
}
// Un arco de luz visto a través de láminas de cristal, casi a oscuras.
float3 horizon(float2 p) {
    float a = iAspect; float n = 7.0;
    float u = p.x / a * n; float i = floor(u); float f = fract(u) - 0.5;
    // Cada lámina encoge un poco lo que hay detrás: el arco da un salto mínimo en cada junta.
    float x = ((i + 0.5) / n + f / n * 0.80 - 0.5) * a;
    float r = 0.275; float dy = max(p.y - (0.4515 - r), -0.02);
    float d = length(float2(x, dy)) - r;
    float sx = x / (a * 0.60);
    float side = exp(-sx * sx) * smoothstep(-0.02, 0.20, p.y);
    float band = d < 0.0 ? d / 0.105 : d / 0.040;
    float ins = exp(-band * band);
    float halo = exp(-max(d, 0.0) / 0.085) * exp(-max(-d - 0.05, 0.0) / 0.16);
    float k = clamp(x / a + 0.5, 0.0, 1.0);
    float3 tone = mix(mix(iC1, iC3, smoothstep(0.0, 0.5, k)), iC2, smoothstep(0.45, 1.0, k));
    float cx = x / (a * 0.26);
    float3 core = mix(tone, iC4, exp(-cx * cx) * 0.55);
    // Los cantos interiores cogen la luz de forma simétrica cerca del arco, sin iluminar los bordes exteriores de la pantalla.
    float ey = (p.y - 0.38) / 0.26; float right = (f + 0.5) / n * a; float left = (0.5 - f) / n * a;
    float inL = i > 0.5 ? 1.0 : 0.0; float inR = i < n - 1.5 ? 1.0 : 0.0;
    float edge = (inL * (exp(-right / 0.0012) * 0.65 + exp(-right / 0.010) * 0.22) + inR * (exp(-left / 0.0012) * 0.65 + exp(-left / 0.010) * 0.22)) * exp(-ey * ey);
    float hd = d / 0.0042; float h1 = x / (a * 0.20); float h2 = x / (a * 0.30);
    float hot = exp(-hd * hd - h1 * h1) + 0.35 * exp(-abs(d) / 0.018 - h2 * h2);
    if (iDark < 0.5) {
        // De día el arco es color, no luz: sobre lo claro, sumar luz solo lo borraría.
        float3 day = mix(glass(0.4), mix(iC5, iC2, k), 0.10 + 0.16 * smoothstep(0.55, 1.1, p.y));
        day = mix(day, tone, halo * side * 0.50);
        // El centro se aclara: mezclado con el cuarto color, como de noche, dos tonos opuestos daban un verde sucio.
        day = mix(day, mix(tone, mix(tone / max(max(tone.r, tone.g), max(tone.b, 0.001)), float3(1.0), 0.40), exp(-cx * cx) * 0.75), clamp(ins * side * 0.90, 0.0, 1.0));
        day = mix(day, float3(1.0), clamp(hot * 0.80, 0.0, 1.0));
        float seam = inL * (exp(-right / 0.010) * 0.08 + exp(-right / 0.0025) * 0.08) + inR * (exp(-left / 0.010) * 0.08 + exp(-left / 0.0025) * 0.08);
        day *= 1.0 - seam * (1.0 - tone * 0.5);
        return mix(day, float3(1.0), clamp(edge * 0.55, 0.0, 0.8));
    }
    float l1 = p.x / a / 0.45; float l2 = (p.x / a - 1.0) / 0.45; float m1 = (p.y - 0.86) / 0.22; float m2 = (p.y - 0.78) / 0.24;
    // Abajo no se apaga del todo: queda algo de luz y de color en las esquinas.
    float low = (p.y - 1.02) / 0.30;
    float3 col = iBg * mix(0.75, 0.36, smoothstep(0.35, 0.95, p.y)) + iC5 * 0.32 * (exp(-l1 * l1 - m1 * m1) + exp(-l2 * l2 - m2 * m2)) + mix(iC1, iC3, 0.5) * 0.09 * exp(-low * low);
    col += tone * halo * side * 0.42;
    col = mix(col, clamp(core * 1.35 + 0.06, 0.0, 1.0), ins * side * 0.92);
    col += mix(core, float3(1.0), 0.55) * hot * 0.75;
    col += mix(tone * 1.2, float3(1.0), 0.25) * edge * 0.75;
    return col;
}
// ---- Luces dentro del cristal: láminas oscuras, una sobre otra, con el canto encendido solo a trechos.
float box(float2 p, float2 c, float2 b, float r) {
    float2 q = abs(p - c) - b + r;
    return length(max(q, 0.0)) + min(max(q.x, q.y), 0.0) - r;
}
float bell(float x, float w) { float v = x / w; return exp(-v * v); }
float3 glow(float3 c) { float m = max(max(c.r, c.g), max(c.b, 0.001)); return mix(c / m, float3(1.0), 0.30); }
// La lámina [d] < 0 tapa lo que tiene debajo y le da sombra; [k], cuánta luz lleva su canto en este punto.
float3 sheet(float3 col, float d, float3 tone, float k, float lift) {
    float out1 = max(d, 0.0);
    if (iDark < 0.5) {
        // De día la sombra va teñida del color de la lámina y el color entra por el canto y se deshace hacia dentro.
        float3 shade = mix(tone, iBg, 0.20) * 0.68;
        col = mix(col, shade, exp(-out1 / 0.030) * (0.20 + 0.16 * k) + exp(-out1 / 0.006) * (0.08 + 0.10 * k));
        float3 milk = mix(glass(lift), tone, 0.07);
        milk = mix(milk, tone, clamp((exp(d / 0.120) * 0.52 + exp(d / 0.024) * 0.34) * k, 0.0, 0.92));
        col = mix(col, milk, smoothstep(0.0006, -0.0006, d));
        return mix(col, float3(1.0), bell(d + 0.0008, 0.00120) * (0.34 + 0.62 * min(k, 1.0)));
    }
    float3 lit = glow(tone);
    // Donde el canto está apagado, sombra; donde está encendido, su luz cae también sobre la de abajo.
    col *= 1.0 - 0.45 * exp(-out1 / 0.028) * (1.0 - 0.75 * min(k, 1.0));
    col += lit * (exp(-out1 / 0.034) * 0.10 + exp(-out1 / 0.007) * 0.12) * k;
    float3 body = glass(lift) + tone * 0.055;
    body += lit * (exp(d / 0.075) * 0.17 + exp(d / 0.016) * 0.20) * k;
    col = mix(col, body, smoothstep(0.0006, -0.0006, d));
    col += mix(lit, float3(1.0), 0.60) * bell(d, 0.00105) * (0.07 + 0.95 * k);
    return col;
}
float power() { return 0.45 + 0.55 * iLevel; }
float3 base(float2 p) { return iDark < 0.5 ? mix(glass(0.0), iC2, 0.12) : glass(0.0) * 0.80; }

// Láminas: hojas de esquinas muy redondas que entran por un lado y por el otro.
float3 sheets(float2 p) {
    float a = iAspect; float3 col = base(p); float g = power();
    col = sheet(col, box(p, float2(a * 0.30, 0.62), float2(a * 0.62, 0.52), 0.17), iC2, g * bell(p.x - a * 0.55, 0.24), 0.5);
    col = sheet(col, box(p, float2(a * 0.86, 0.80), float2(a * 0.66, 0.52), 0.19), iC1, g * bell(p.x - a * 0.62, 0.20), 0.7);
    col = sheet(col, box(p, float2(a * 0.16, 0.98), float2(a * 0.62, 0.52), 0.17), iC3, g * bell(p.x - a * 0.34, 0.22), 0.5);
    col = sheet(col, box(p, float2(a * 0.88, 1.17), float2(a * 0.62, 0.52), 0.19), iC5, g * bell(p.x - a * 0.72, 0.20), 0.6);
    col = sheet(col, box(p, float2(a * 0.22, 1.34), float2(a * 0.60, 0.52), 0.15), iC4, g * bell(p.x - a * 0.30, 0.20), 0.4);
    return col;
}
// Órbitas: discos cada vez más pequeños sobre una esquina, y la luz recorre cada canto en un sitio distinto.
float3 orbits(float2 p) {
    float a = iAspect; float3 col = base(p); float g = power();
    float2 c = float2(a * 1.02, 0.84); float2 v = p - c; float r = length(v); float t = atan(-v.x, -v.y);
    col = sheet(col, r - 0.80, iC2, g * bell(t - 0.30, 0.30), 0.3);
    col = sheet(col, r - 0.63, iC1, g * bell(t - 0.72, 0.34), 0.5);
    col = sheet(col, r - 0.47, iC3, g * bell(t - 0.22, 0.38), 0.6);
    col = sheet(col, r - 0.32, iC5, g * bell(t - 0.95, 0.44), 0.7);
    col = sheet(col, r - 0.18, iC4, g * bell(t - 0.40, 0.60), 0.9);
    return col;
}
// Cintas: el canto corre recto y se dobla hacia abajo por un lado y hacia arriba por el otro.
float ribbon(float2 p, float y, float r, float flip) {
    float x = flip > 0.5 ? iAspect - p.x : p.x; float e = iAspect - r;
    if (x < r) { return p.y < y + r ? length(float2(x - r, p.y - y - r)) - r : -x; }
    if (x > e) { return p.y > y - r ? r - length(float2(x - e, p.y - y + r)) : iAspect - x; }
    return y - p.y;
}
float3 ribbons(float2 p) {
    float a = iAspect; float3 col = base(p); float g = power();
    col = sheet(col, ribbon(p, 0.17, a * 0.44, 0.0), iC2, g * bell(p.x - a * 0.46, 0.17), 0.3);
    col = sheet(col, ribbon(p, 0.33, a * 0.34, 1.0), iC1, g * bell(p.x - a * 0.58, 0.19), 0.6);
    col = sheet(col, ribbon(p, 0.52, a * 0.40, 0.0), iC3, g * bell(p.x - a * 0.52, 0.18), 0.4);
    col = sheet(col, ribbon(p, 0.70, a * 0.30, 1.0), iC5, g * bell(p.x - a * 0.42, 0.20), 0.7);
    col = sheet(col, ribbon(p, 0.88, a * 0.42, 0.0), iC4, g * bell(p.x - a * 0.54, 0.17), 0.4);
    return col;
}
// Dunas: olas largas, encendidas solo en la cresta.
float dune(float2 p, float y, float h, float w, float f) {
    float u = p.x / iAspect * w + f; float s = cos(u) * h * w / iAspect;
    return (y + sin(u) * h - p.y) / sqrt(1.0 + s * s);
}
float crest(float2 p, float w, float f, float at) { return bell(p.x / iAspect * w + f - at, 0.95); }
float3 dunes(float2 p) {
    float3 col = base(p); float g = power();
    col = sheet(col, dune(p, 0.25, 0.060, 3.6, 3.0), iC2, g * crest(p, 3.6, 3.0, 4.71), 0.4);
    col = sheet(col, dune(p, 0.42, 0.075, 3.1, 4.9), iC1, g * crest(p, 3.1, 4.9, 4.90), 0.6);
    col = sheet(col, dune(p, 0.58, 0.070, 3.8, 2.2), iC3, g * crest(p, 3.8, 2.2, 4.71), 0.6);
    col = sheet(col, dune(p, 0.75, 0.065, 3.2, 3.9), iC5, g * crest(p, 3.2, 3.9, 4.71), 0.7);
    col = sheet(col, dune(p, 0.90, 0.055, 3.5, 2.6), iC4, g * crest(p, 3.5, 2.6, 4.71), 0.6);
    return col;
}
float3 scene(float2 p) { return iKind < 0.5 ? horizon(p) : iKind < 3.5 ? sheets(p) : iKind < 4.5 ? orbits(p) : iKind < 5.5 ? ribbons(p) : dunes(p); }

half4 main(float2 fragCoord) {
    float2 p = fragCoord / iResolution.y;
    // Cuatro muestras por punto: los cantos y las juntas acaban de golpe y sin esto harían escalones.
    float e = 0.25 / iResolution.y;
    float3 col = (clamp(scene(p + float2(-e, -e)), 0.0, 1.0) + clamp(scene(p + float2(e, -e)), 0.0, 1.0)
        + clamp(scene(p + float2(-e, e)), 0.0, 1.0) + clamp(scene(p + float2(e, e)), 0.0, 1.0)) * 0.25;
    col += (hash3(fragCoord + 11.0).x - 0.5) * (2.0 / 255.0);
    return half4(half3(clamp(col, 0.0, 1.0)), 1.0);
}
"""

    /** Aclara lo oscuro sin color (letras negras o grises) y deja los colores como están. */
    const val INK = """
uniform shader content;
half4 main(float2 p) {
    half4 c = content.eval(p);
    if (c.a <= 0.0) return c;
    half3 s = c.rgb / c.a;
    half hi = max(s.r, max(s.g, s.b)); half lo = min(s.r, min(s.g, s.b));
    half gray = 1.0 - smoothstep(0.10, 0.28, hi - lo);
    half3 o = mix(s, 0.3 + 0.7 * max(s, 1.0 - s), gray);
    return half4(o * c.a, c.a);
}
"""

    /** Las estrellas del cristal espacial; las usan el cristal y las letras del reloj. */
    const val STARS = """
uniform float4 iSpace;  // cristal espacial: x 1 si lo es, yz inclinación, w fase de los destellos
uniform float2 iFrom;   // esquina de la capa en pantalla: las estrellas no se mueven con la capa
uniform float iDp;

float3 rnd(float2 p) {
    float3 q = fract(float3(p.xyx) * float3(0.1031, 0.1030, 0.0973));
    q += dot(q, q.yzx + 33.33);
    return fract((q.xxy + q.yzz) * q.zyx);
}

// Una capa de estrellas: como mucho una por celda. Las más vivas llevan cuatro puntas.
half3 stars(float2 p, float cell, float far, float seed) {
    float2 q = (p + iFrom) / cell + iSpace.yz * far;
    float2 id = floor(q);
    float3 k = rnd(id * 1.7 + seed + 19.0);
    if (k.x < 0.50) {
        return half3(0.0);
    }
    float3 h = rnd(id + seed);
    float2 v = (fract(q) - 0.22 - 0.56 * h.xy) * cell / iDp;
    float big = h.z * h.z * h.z;
    float s = 0.42 + 0.55 * big;
    float r2 = dot(v, v);
    // Casi todo el cristal queda lejos de una estrella: ahí se acaba aquí.
    float fade = 1.0 - r2 / (34.0 + 190.0 * big);
    if (fade <= 0.0) {
        return half3(0.0);
    }
    // Cada una destella a su tiempo, con la inclinación del teléfono y muy despacio por su cuenta.
    float tw = 0.5 + 0.5 * sin(k.y * 6.283 + iSpace.w * (0.5 + k.z) + dot(iSpace.yz, k.zy * 14.0 - 4.0));
    float lit = 0.22 + 0.78 * tw * tw;
    float core = exp(-r2 / (s * s));
    float halo = 0.16 * exp(-r2 / (9.0 + 20.0 * big));
    float2 a = abs(v);
    float arm = 1.6 + 3.4 * tw * big;
    float cross = smoothstep(0.35, 0.95, big) * tw * tw * 0.8 * (exp(-a.x / arm - a.y * a.y * 9.0) + exp(-a.y / arm - a.x * a.x * 9.0));
    half3 hue = mix(half3(0.88, 0.94, 1.0), half3(1.0, 0.94, 0.90), half(k.y));
    return hue * half((core + halo * (0.4 + big) + cross) * lit * min(fade * 1.6, 1.0));
}
"""

    const val GLASS = """
uniform shader content;
uniform float4 iRect0;
uniform float4 iRect1;
uniform float4 iRect2;
uniform float4 iRect3;
uniform float4 iRect4;
uniform float4 iRect5;
uniform float4 iRect6;
uniform float4 iRect7;
uniform float4 iRadA;
uniform float4 iRadB;
uniform float iMerge;
uniform float iRefract;
uniform float iBezel;
uniform float iTint;
uniform float iDim;     // 0..1: oscurece el fondo y aviva sus colores (paneles sobre un escritorio oscurecido)
uniform float iChroma;
uniform float iDark;
uniform float iShadow;
uniform float2 iLight;
uniform float4 iGlow;   // xy: punto de luz, z: radio, w: intensidad
uniform float iBulge;   // px: cuánto se estira el cristal hacia el punto (liquid glass)
uniform float4 iDrop;   // onda de algo que entró en el cristal: xy centro, z radio del anillo, w fuerza
uniform float iDropW;   // ancho del anillo, px
$STARS
float sdRR(float2 p, float4 r, float rad) {
    float2 c = (r.xy + r.zw) * 0.5;
    float2 b = (r.zw - r.xy) * 0.5;
    float2 q = abs(p - c) - b + rad;
    return min(max(q.x, q.y), 0.0) + length(max(q, float2(0.0))) - rad;
}

float smin(float a, float b, float k) {
    if (k < 0.5) {
        return min(a, b);
    }
    float h = clamp(0.5 + 0.5 * (b - a) / k, 0.0, 1.0);
    return mix(b, a, h) - k * h * (1.0 - h);
}

float scene(float2 p) {
    float d = sdRR(p, iRect0, iRadA.x);
    d = smin(d, sdRR(p, iRect1, iRadA.y), iMerge);
    d = smin(d, sdRR(p, iRect2, iRadA.z), iMerge);
    d = smin(d, sdRR(p, iRect3, iRadA.w), iMerge);
    d = smin(d, sdRR(p, iRect4, iRadB.x), iMerge);
    d = smin(d, sdRR(p, iRect5, iRadB.y), iMerge);
    d = smin(d, sdRR(p, iRect6, iRadB.z), iMerge);
    d = smin(d, sdRR(p, iRect7, iRadB.w), iMerge);
    // Liquid glass: el borde se estira hacia el dedo o el icono cercano.
    if (iBulge > 0.0 && iGlow.w > 0.001) {
        float2 gv = p - iGlow.xy;
        float r = iGlow.z * 0.55;
        d -= iBulge * min(iGlow.w, 1.0) * exp(-dot(gv, gv) / (r * r));
    }
    return d;
}

half4 main(float2 p) {
    float d = scene(p);

    // Sombra suave desplazada hacia abajo.
    float sh = 0.0;
    // Dentro del cristal (d < -0.8) la sombra queda tapada: no se calcula.
    if (iShadow > 0.0 && d < 60.0 && d > -0.8) {
        float ds = scene(p - float2(0.0, 14.0));
        sh = 1.0 - smoothstep(-12.0, 42.0, ds);
        sh = sh * sh * mix(0.14, 0.32, iDark) * iShadow;
    }

    float inside = 1.0 - smoothstep(-0.8, 0.8, d);
    if (inside <= 0.0) {
        return half4(0.0, 0.0, 0.0, half(sh));
    }

    // La normal solo influye en el bisel y en la línea del borde (2.2 px). En el interior
    // plano todos los términos que la usan valen 0: nos ahorramos 4 evaluaciones de la escena.
    float2 n = float2(0.0);
    if (d > -max(iBezel, 2.2)) {
        float e = 1.0;
        n = float2(scene(p + float2(e, 0.0)) - scene(p - float2(e, 0.0)),
                   scene(p + float2(0.0, e)) - scene(p - float2(0.0, e)));
        n = n / max(length(n), 0.0001);
    }

    // Perfil del bisel: 0 en el interior plano, 1 en el borde.
    float edge = clamp(1.0 + d / iBezel, 0.0, 1.0);
    float bend = 1.0 - sqrt(max(1.0 - edge * edge, 0.0));
    float2 off = -n * iRefract * bend;
    // Lente bajo el dedo: magnifica un poco el fondo cerca del punto de luz.
    if (iGlow.w > 0.001) {
        float2 gv = p - iGlow.xy;
        float lg = min(iGlow.w, 1.2) * exp(-dot(gv, gv) / (iGlow.z * iGlow.z));
        off -= gv * 0.18 * lg;
    }
    // Onda en la superficie: dobla el fondo a su paso y la pendiente del anillo coge la luz.
    float ring = 0.0; float slope = 0.0;
    if (iDrop.w > 0.001) {
        float2 dv = p - iDrop.xy;
        float r = length(dv);
        float2 dir = dv / max(r, 1.0);
        float q = (r - iDrop.z) / iDropW; float q2 = q + 2.1;
        float e1 = exp(-q * q); float e2 = 0.45 * exp(-q2 * q2);
        ring = iDrop.w * (e1 + e2);
        slope = iDrop.w * 2.33 * (q * e1 + q2 * e2) * dot(dir, iLight);
        off += dir * iRefract * 1.3 * iDrop.w * (e1 - e2);
    }

    half3 c = half3(content.eval(p + off * (1.0 + iChroma)).r,
                    content.eval(p + off).g,
                    content.eval(p + off * (1.0 - iChroma)).b);

    if (iDim > 0.0) {
        half lum = dot(c, half3(0.2126, 0.7152, 0.0722));
        c = max(mix(half3(lum), c, half(1.0 + iDim)), half3(0.0)) * half(1.0 - iDim);
    }

    // Tinte esmerilado (blanco en claro, ahumado en oscuro).
    half3 tintCol = mix(half3(1.0), half3(0.06, 0.07, 0.11), half(iDark));
    c = mix(c, tintCol, half(iTint));

    half3 rimCol = half3(1.0);
    if (iSpace.x > 0.5) {
        // Cristal espacial: sin color propio, un poco más oscuro para que se vean sus dos capas de estrellas.
        c = c * half(mix(0.97, 0.87, iDark)) + half3(0.0, 0.0, 0.006);
        float calm = smoothstep(2.0, 9.0, -d / iDp);
        c += (stars(p, 30.0 * iDp, 0.12, 3.0) * 0.42 + stars(p, 104.0 * iDp, 0.09, 71.0) * 0.80) * half(calm);
        rimCol = mix(half3(0.86, 0.98, 1.06), half3(1.06, 0.92, 1.04), half(0.5 + 0.5 * n.x));
    }

    // Borde iluminado: fuerte del lado que mira a la luz, tenue del opuesto.
    float facing = dot(n, iLight);
    float spec = pow(max(facing, 0.0), 2.5);
    float back = pow(max(-facing, 0.0), 2.5) * 0.45;
    float rimLine = 1.0 - smoothstep(0.0, 2.2, -d);
    float rim = rimLine * (0.22 + 0.78 * (spec + back));
    float glow = edge * edge * (0.05 + 0.20 * spec);
    c += rimCol * half(rim * mix(0.85, 0.65, iDark) + glow);
    // Un destello que corre por el borde con la luz.
    if (iSpace.x > 0.5) {
        c += half3(rimLine * pow(max(facing, 0.0), 40.0) * 0.6);
    }

    // Luz inmersiva local: un punto de luz (p. ej. el icono arrastrado) que
    // ilumina el interior y enciende el borde más cercano.
    if (iGlow.w > 0.001) {
        float2 gv = p - iGlow.xy;
        float g = iGlow.w * exp(-dot(gv, gv) / (iGlow.z * iGlow.z));
        float2 toLight = -gv / max(length(gv), 0.0001);
        float face = max(dot(n, toLight), 0.0);
        half3 lightCol = mix(half3(0.80, 0.92, 1.0), half3(0.55, 0.75, 1.0), half(iDark));
        c += lightCol * half(g * 0.45);
        c += half3(rimLine * g * (0.6 + 1.4 * face));
        c += half3(edge * edge * g * 0.35 * face);
    }

    c += half3(0.13 * ring + 0.50 * slope);

    c = clamp(c, half3(0.0), half3(1.0));
    half a = half(inside);
    half4 glass = half4(c * a, a);
    return glass + half4(0.0, 0.0, 0.0, half(sh)) * (1.0 - a);
}
"""

    /** GLASS para una sola superficie: misma imagen, una distancia por punto en lugar de ocho. */
    val GLASS_ONE: String by lazy {
        val sb = StringBuilder()
        for (line in GLASS.lineSequence()) if (!line.startsWith("    d = smin(d, sdRR(")) sb.append(line).append('\n')
        sb.toString()
    }

    /** GLASS para dos superficies que se funden: la carpeta que se abre y el icono del que sale. */
    val GLASS_TWO: String by lazy {
        val sb = StringBuilder()
        for (line in GLASS.lineSequence()) if (!line.startsWith("    d = smin(d, sdRR(") || "iRect1" in line) sb.append(line).append('\n')
        sb.toString()
    }

    /** GLASS para tres: un aviso y los dos botones que se desprenden de él. */
    val GLASS_THREE: String by lazy {
        val sb = StringBuilder()
        for (line in GLASS.lineSequence()) if (!line.startsWith("    d = smin(d, sdRR(") || "iRect1" in line || "iRect2" in line) sb.append(line).append('\n')
        sb.toString()
    }

    /**
     * GLASS para superficies iguales colocadas en cuadrícula (las carpetas de una página): cada
     * punto solo mide la de su celda, así que cuesta lo mismo con 2 que con 35.
     */
    val GLASS_GRID: String by lazy {
        GLASS_ONE.replace("uniform float4 iRadA;", """uniform float4 iGrid;   // xy: esquina de la celda 0, zw: tamaño de celda
uniform float2 iCells;  // columnas, filas
uniform float2 iHalf;   // medio ancho y alto de la superficie
uniform float4 iRowsA;  // por fila, un bit por columna ocupada
uniform float4 iRowsB;
uniform float4 iRadA;""").replace("    float d = sdRR(p, iRect0, iRadA.x);", """    float2 g = clamp(floor((p - iGrid.xy) / iGrid.zw), float2(0.0), iCells - 1.0);
    float2 gc = iGrid.xy + (g + 0.5) * iGrid.zw;
    float d = sdRR(p, float4(gc - iHalf, gc + iHalf), iRadA.x);""").replace("    float d = scene(p);", """    float2 cell = clamp(floor((p - iGrid.xy) / iGrid.zw), float2(0.0), iCells - 1.0);
    float row = dot(iRowsA, max(1.0 - abs(float4(0.0, 1.0, 2.0, 3.0) - cell.y), float4(0.0))) +
                dot(iRowsB, max(1.0 - abs(float4(4.0, 5.0, 6.0, 7.0) - cell.y), float4(0.0)));
    if (mod(floor(row / exp2(cell.x) + 0.01), 2.0) < 0.5) {
        return half4(0.0);
    }
    float d = scene(p);""")
    }
}
