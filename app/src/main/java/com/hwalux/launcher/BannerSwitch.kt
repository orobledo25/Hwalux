package com.hwalux.launcher

/** Guarda el valor anterior antes de tocar el ajuste global. Si falla la devolución se puede reintentar. */
internal class BannerSwitch(
    private val load: () -> String?,
    private val save: (String?) -> Boolean,
    private val read: () -> String?,
    private val write: (String?) -> Boolean
) {
    val wanted get() = load() == PAUSED || active
    val active get() = load()?.startsWith(ON) == true
    val pending get() = load()?.startsWith(RESTORE) == true

    /** Solo desde la confirmación o al volver de una pausa ya autorizada. */
    fun enable(): Boolean {
        if (pending) return false
        if (active) return check()
        val previous = read()
        if (previous != null && previous != "1" && previous != "0") return false
        if (!save(ON + previous.orEmpty())) return false
        if (previous == "0" || write("0") && read() == "0") return true
        disable()
        return false
    }

    /** Si otra app o el usuario ha vuelto a encenderlos, respetar su decisión. */
    fun check(): Boolean {
        if (!active) return false
        if (read() == "0") return true
        save(null)
        return false
    }

    fun disable(pause: Boolean = false): Boolean {
        val state = load() ?: return true
        if (state == PAUSED) return pause || save(null)
        val previous = state.substringAfter(':').ifEmpty { null }
        if (read() != "0") return save(null)
        if (previous != "0") {
            // También ante una pérdida de permiso debe quedar claro que no se deben volver a activar.
            if (!save(RESTORE + previous.orEmpty())) return false
            if (!write(previous) || read() != previous) return false
        }
        return save(if (pause && state.startsWith(ON)) PAUSED else null)
    }

    private companion object {
        const val PAUSED = "paused"
        const val ON = "on:"
        const val RESTORE = "restore:"
    }
}
