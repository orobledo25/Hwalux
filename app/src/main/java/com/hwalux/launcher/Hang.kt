package com.hwalux.launcher

import android.view.animation.AnimationUtils

/**
 * Lo que cuelga del dedo al jalar el panel. Lo de arriba va con él; lo de abajo lo sigue con su propio peso, así que se queda un poco atrás,
 * se separa al jalar y, al soltar, llega después y rebota. Un solo muelle para todo el panel: cada pieza toma más o menos de él según lo
 * abajo que esté. Quieto no pide cuadros.
 */
internal class Hang(private val d: Float) {
    private var tail = 0f
    private var head = 0f
    private var speed = 0f
    private var last = 0L
    var moving = false; private set

    /** Donde ya está, sin moverse. */
    fun rest(at: Float) { tail = at; head = at; speed = 0f; last = 0L; moving = false }

    /** Un cuadro más, con lo de arriba en [to]. */
    fun step(to: Float) {
        head = to
        val now = AnimationUtils.currentAnimationTimeMillis()
        // Tras estar quieto no cuenta el tiempo parado: saltaría de golpe.
        var left = if (last == 0L) 0.008f else ((now - last) / 1000f).coerceIn(0f, 0.034f)
        last = now
        while (left > 0f) {
            val dt = minOf(left, 0.004f); left -= dt
            speed += (STIFF * (head - tail) - DRAG * speed) * dt; tail += speed * dt
        }
        if (tail > MOST) { tail = MOST; if (speed > 0f) speed = 0f }
        moving = kotlin.math.abs(head - tail) > 0.0008f || kotlin.math.abs(speed) > 0.01f
        if (!moving) { tail = head; speed = 0f; last = 0L }
    }

    /** Cuánto se aparta de su sitio lo que va a [down] (0 arriba, 1 abajo del todo), además de lo que ya se mueve el panel entero. */
    fun off(down: Float): Float {
        val q = down.coerceIn(0f, 1f); val g = head + (tail - head) * kotlin.math.sqrt(q)
        return ((g - 1f) * (SLIDE + FOLD * q) - (head - 1f) * SLIDE) * d
    }

    companion object {
        /** Lo que baja el panel entero, en dp. */
        const val SLIDE = 44f
        private const val STIFF = 341.5f // 0,34 s
        private const val DRAG = 20.3f // 0,55: rebota una vez y se para
        /** Lo que se recoge lo de más abajo con el panel cerrado, en dp. Con más, a medio jalar se encimaban las piezas. */
        private const val FOLD = 155f
        private const val MOST = 1.06f
    }
}
