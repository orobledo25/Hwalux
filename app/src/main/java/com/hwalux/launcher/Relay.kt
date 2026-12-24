package com.hwalux.launcher

import android.content.ComponentName
import android.os.SystemClock

/**
 * Apps que se abren con un icono y enseñan la pantalla de otra. Gemini, por ejemplo: su entrada se cierra al instante y lo que se
 * ve es de la app de Google. Aquí se recuerda de qué icono salió cada pantalla, para que al cerrarla vuelva a él y no al de la otra.
 *
 * Se aprende solo: si lo primero que se ve tras abrir una app desde aquí es de otra, esa pantalla hace de ella. Solo en memoria.
 */
internal object Relay {
    /** Lo que puede tardar en verse la primera pantalla de una app que arranca de cero. */
    private const val WAIT_MS = 6000L
    /** La primera pantalla puede ser otro relevo: las que la siguen enseguida cuentan igual. */
    private const val CHAIN_MS = 2500L
    /** Abriendo y cerrando deprisa, el aviso de la app anterior llega cuando ya se ha abierto la siguiente. */
    private const val LATE_MS = 4000L

    /** Pantalla («paquete/clase») → el icono que la abrió. */
    private val icons = HashMap<String, ComponentName>()
    private val lately = HashMap<String, Long>()
    private var launched: ComponentName? = null
    private var launchedAt = 0L
    private var first = false
    /** Lo que hay delante sigue siendo lo que se abrió desde aquí. */
    private var direct = false
    private var chainUntil = 0L
    private var left = false
    private var front: String? = null
    private var shown: ComponentName? = null

    /** Se abre una app desde su icono; null si es desde un widget, que ya sabe adónde volver. */
    fun opened(icon: ComponentName?) {
        val now = SystemClock.uptimeMillis()
        launched = icon; launchedAt = now; first = icon != null; direct = icon != null; chainUntil = 0L; left = true; shown = null
        if (icon != null) { lately.values.removeAll { now - it > LATE_MS }; lately[icon.packageName] = now }
    }

    /** Se ha pasado por el escritorio o por las recientes: lo próximo que se vea puede ser otra cosa. */
    fun away() {
        if (first && SystemClock.uptimeMillis() - launchedAt < WAIT_MS) return // el aviso de antes de abrirla
        first = false; direct = false; chainUntil = 0L; left = true
    }

    /** Se ve la pantalla [cls] de [pkg]. */
    fun screen(pkg: String, cls: String) {
        val now = SystemClock.uptimeMillis(); val key = "$pkg/$cls"; val app = launched
        if (direct && app != null) {
            if (pkg == app.packageName) {
                // Enseña lo suyo: lo que se viera antes (un candado, un aviso) no hacía de ella.
                if (shown != null) icons.values.removeAll { it == app }
                icons.remove(key); first = false; chainUntil = 0L; left = false; shown = null; front = pkg
                return
            }
            if (first && now - launchedAt < WAIT_MS) {
                if (icons[key] != app && now - (lately[pkg] ?: 0L) < LATE_MS && lately.containsKey(pkg)) return
                first = false; chainUntil = now + CHAIN_MS; left = false
                icons[key] = app; shown = app; front = pkg
                return
            }
            if (shown == app && pkg == front) { if (now < chainUntil) icons[key] = app; return }
        }
        first = false; direct = false
        shown = icons[key] ?: if (front == pkg && !left) shown else null
        front = pkg; left = false
    }

    /** El icono del que salió lo que se ve de [pkg], si no es suyo. */
    fun of(pkg: String?): ComponentName? = if (pkg != null && pkg == front) shown else null
}
