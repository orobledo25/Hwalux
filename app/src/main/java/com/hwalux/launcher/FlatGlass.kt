package com.hwalux.launcher

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.RuntimeShader
import android.graphics.Shader
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * Un botón o una píldora de cristal plano, a juego con la hora del bloqueo: toma el color de lo que tiene detrás, sin velo blanco ni
 * sombra, con un filo fino y la luz de Hwalux. Cada superficie lleva el suyo: dos en un mismo cuadro no pueden compartir los valores.
 */
internal class FlatGlass(private val d: Float) {
    private val shader = RuntimeShader(SHEET)
    private val paint = Paint()
    /** La luz que nace donde se apoya el dedo. */
    var glowX = 0f; var glowY = 0f; var glowR = 1f; var glow = 0f

    /** [inked]: lo de encima va en tinta oscura, así que aquí se aclara en vez de ahumar. */
    fun draw(c: Canvas, box: RectF, r: Float, soft: Shader, alpha: Float, tiltX: Float, tiltY: Float, inked: Boolean = false) {
        val lx = -0.55f + tiltX * 1.3f; val ly = -0.85f - tiltY * 0.9f; val l = max(hypot(lx, ly), 0.001f)
        shader.setInputShader("soft", soft)
        shader.setFloatUniform("iBox", box.centerX(), box.centerY(), box.width() / 2f, box.height() / 2f)
        shader.setFloatUniform("iR", min(r, min(box.width(), box.height()) / 2f))
        shader.setFloatUniform("iLight", lx / l, ly / l)
        shader.setFloatUniform("iTilt", tiltX, tiltY)
        shader.setFloatUniform("iGlow", glowX, glowY, max(glowR, 1f), glow)
        shader.setFloatUniform("iInk", if (inked) 1f else 0f)
        shader.setFloatUniform("iDp", d)
        paint.shader = shader; paint.alpha = (255 * alpha.coerceIn(0f, 1f)).toInt()
        c.drawRect(box.left - 1f, box.top - 1f, box.right + 1f, box.bottom + 1f, paint)
    }

    private companion object {
        const val SHEET = """
uniform shader soft;
uniform float4 iBox;
uniform float iR;
uniform float2 iLight;
uniform float2 iTilt;
uniform float4 iGlow;
uniform float iInk;
uniform float iDp;
half4 main(float2 p) {
    float2 v = p - iBox.xy;
    float2 e = abs(v) - iBox.zw + iR;
    float s = length(max(e, 0.0)) + min(max(e.x, e.y), 0.0) - iR;
    half cov = half(clamp(0.5 - s, 0.0, 1.0));
    if (cov <= 0.0) return half4(0.0);
    float2 g = max(e, 0.0) * sign(v);
    float2 dir = length(g) < 0.01 ? float2(0.0, v.y < 0.0 ? -1.0 : 1.0) : normalize(g);
    float rim = 1.0 - smoothstep(0.3 * iDp, 1.5 * iDp, -s);
    float bend = 1.0 - smoothstep(0.0, 9.0 * iDp, -s);
    half3 bg = soft.eval(p + dir * bend * bend * 12.0 * iDp).rgb;
    half lum = dot(bg, half3(0.2126, 0.7152, 0.0722));
    half3 vivid = clamp(mix(half3(lum), bg, 1.15), half3(0.0), half3(1.0));
    half3 c = vivid * 1.12 + half3(0.055, 0.058, 0.075);
    // El dibujo de encima es blanco: cuanto más claro el fondo, más se ahúma.
    half pale = half(smoothstep(0.42, 0.80, float(lum)) * (1.0 - iInk));
    c = mix(c, vivid * half3(0.60, 0.63, 0.78), pale * 0.85);
    c = mix(c, half3(1.0), half(0.45 * iInk));
    float2 u = v / max(iBox.z, iBox.w);
    float a = dot(u, float2(0.8, 0.6)) + 0.55 - iTilt.x * 1.6 - iTilt.y;
    half3 hue = mix(half3(0.66, 0.84, 1.0), half3(0.84, 0.74, 1.0), half(smoothstep(-0.6, 0.6, a)));
    c += hue * half(0.10 * exp(-a * a * 5.0));
    if (iGlow.w > 0.0) {
        float2 t = (p - iGlow.xy) / iGlow.z;
        c += hue * half(0.55 * iGlow.w * exp(-dot(t, t) * 1.6));
    }
    float face = dot(dir, iLight);
    c += mix(hue, half3(1.0), 0.45) * half(rim * (0.12 + 0.46 * pow(max(face, 0.0), 1.6) + 0.20 * pow(max(-face, 0.0), 2.4)));
    c = clamp(c, half3(0.0), half3(1.0));
    return half4(c * cov, cov);
}
"""
    }
}
