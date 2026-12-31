package com.hwalux.launcher

/** El widget elige por reproductor. Una sesión de vídeo no debe ocupar el sitio de una canción en pausa. */
internal object MusicChoice {
    const val GBOX = "com.gbox.android"

    fun defaultOn(pkg: String, audio: Boolean, video: Boolean): Boolean {
        // Netflix dentro de GBox publica una sesión de GBox con una etiqueta genérica.
        if (pkg == GBOX || video) return false
        return audio || pkg.split('.').any { it in players }
    }

    private val players = setOf("music", "musicplayer", "spotify", "deezer", "tidal", "soundcloud",
        "poweramp", "maxmpz", "musicolet", "phonograph", "aimp", "audioplayer", "mp3", "ytmusic")

    data class Session<T>(val source: T, val pkg: String, val playing: Boolean, val updated: Long)

    /** Recibe solo sesiones permitidas, en el orden de Android. Al desaparecer la última, no rescatar otra más antigua. */
    fun <T> pick(sessions: List<Session<T>>, last: String?, lastUpdate: Long): T? {
        sessions.firstOrNull { it.playing }?.let { return it.source }
        val recent = sessions.maxByOrNull { it.updated } ?: return null
        if (last == null || recent.updated > lastUpdate) return recent.source
        return sessions.firstOrNull { it.pkg == last }?.source
    }
}
