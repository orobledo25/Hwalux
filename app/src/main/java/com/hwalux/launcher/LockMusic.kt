package com.hwalux.launcher

import android.app.Notification
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.BitmapShader
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.BitmapDrawable
import android.media.MediaMetadata
import android.media.session.MediaController
import android.view.KeyEvent
import android.media.session.MediaSession
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import java.util.concurrent.Executors
import kotlin.math.max
import kotlin.math.min

/** Una carátula y su color: ella misma muy desenfocada, para llenar la pantalla. */
/** [print]: huella de la imagen (no es un color). [tone] y [tone2]: el color que domina la carátula y otro que lo acompaña. */
internal class Cover(val art: Bitmap, val back: Bitmap, val print: Int, val tone: Int, val tone2: Int) {
    private fun shader(b: Bitmap) = BitmapShader(b, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply { filterMode = BitmapShader.FILTER_MODE_LINEAR }
    val artShader = shader(art)
    val backShader = shader(back)
}

/** Lo que suena, tal como se enseña. */
internal class LockTrack(val title: String, val artist: String, val cover: Cover?, val length: Long, val playing: Boolean,
                         private val position: Long, private val at: Long, private val speed: Float, val seeks: Boolean, val open: PendingIntent?) {
    fun now(): Long {
        val p = if (playing) position + ((SystemClock.elapsedRealtime() - at) * speed).toLong() else position
        return if (length > 0) p.coerceIn(0L, length) else max(0L, p)
    }
    fun with(playing: Boolean = this.playing, position: Long = now()) = LockTrack(title, artist, cover, length, playing, position, SystemClock.elapsedRealtime(), speed, seeks, open)
}

/**
 * Una escucha de las sesiones para bloqueo, cápsula, panel y escritorio. Solo el widget puede guardar
 * la última canción, en el teléfono y fuera de las copias de seguridad.
 */
internal object LockMusic {
    var track: LockTrack? = null
        private set
    /** Si la persona lo dejó con el álbum a toda la pantalla. */
    var wide = false
    var listener: Runnable? = null
    /** La cápsula de música: escucha aunque el reloj del bloqueo no esté, y mientras ella esté no se deja de escuchar. */
    var island: Runnable? = null
    /** El panel de avisos, mientras está abierto. */
    var shade: Runnable? = null
    /** Los widgets del escritorio que están a la vista: mientras haya alguno, se escucha. */
    private val desks = LinkedHashSet<Runnable>()
    fun desk(ctx: Context, r: Runnable, on: Boolean) {
        if (on) {
            desks.add(r)
            if (sessions == null) start(ctx)
            else if (placed != true) { placed = true; prepareSong(ctx.applicationContext); choose() }
        }
        else { desks.remove(r); if (listener == null) stop() }
    }
    private fun tell() { listener?.run(); island?.run(); shade?.run() }
    private fun tellDesks() { island?.run(); for (r in desks.toList()) r.run() }

    // La cápsula y el widget comparten el reproductor musical. El panel conserva la sesión general.
    private var liveSong: LockTrack? = null
    val islandSong: LockTrack? get() = liveSong?.takeIf { it === song && player != null }
    val songApp: String? get() = player?.packageName
    private var player: MediaController? = null
    private var songId = 0
    private var songTime = 0L
    @Volatile var song: LockTrack? = null
        private set
    fun lastApp(ctx: Context): String? = (saved ?: ctx.getSharedPreferences(HomeSettings.FILE, Context.MODE_PRIVATE)
        .getString(LAST, null))?.takeIf { shownOnDesk(ctx, it) }

    /** Nunca repartir la tecla por el sistema: con una peli delante, la recibiría el vídeo. */
    fun deskButton(shown: LockTrack?, button: Int): Boolean {
        val c = player ?: return false
        if (shown == null || shown !== song || c.packageName != saved || heard[c.sessionToken]?.first !== c) return false
        val key = when (button) {
            0 -> KeyEvent.KEYCODE_MEDIA_PREVIOUS
            2 -> KeyEvent.KEYCODE_MEDIA_NEXT
            else -> if (playing(state(c))) KeyEvent.KEYCODE_MEDIA_PAUSE else KeyEvent.KEYCODE_MEDIA_PLAY
        }
        return try {
            if (!direct(c, key)) ask(c, key)
            true
        } catch (_: RuntimeException) { false }
    }

    fun deskOpen(shown: LockTrack?): PendingIntent? = player?.takeIf { shown != null && shown === song && it.packageName == saved }?.sessionActivity

    private var placed: Boolean? = null
    private var restored = false
    private var restoring = false
    private var revision = 0
    private const val KEEP = "widget_keep_song"
    fun keepSong(ctx: Context) = ctx.getSharedPreferences(HomeSettings.FILE, Context.MODE_PRIVATE).getBoolean(KEEP, true)

    fun keepSong(ctx: Context, on: Boolean) {
        HomeSettings.putBool(ctx, KEEP, on)
        if (on) song?.let { storeSong(ctx.applicationContext, it) }
        else { clearFile(ctx); choose() }
    }

    fun widgetRemoved(ctx: Context) {
        placed = false
        if (island == null) { player = null; songId++; song = null; saved = null; songTime = 0L }
        ctx.getSharedPreferences(HomeSettings.FILE, Context.MODE_PRIVATE).edit().remove(LAST).apply()
        clearFile(ctx)
    }

    private fun clearFile(ctx: Context) {
        revision++; restoring = false
        val c = ctx.applicationContext
        work.execute { LastSongFile(c.noBackupFilesDir).clear() }
    }

    private fun prepareSong(ctx: Context) {
        if (desks.isNotEmpty()) placed = true
        if (placed == null) placed = MusicWidget.placed(ctx)
        if (placed != true || restored || !keepSong(ctx)) return
        restored = true; restoring = true
        val version = revision
        work.execute {
            val e = LastSongFile(ctx.noBackupFilesDir).read()
            val art = try { e?.image?.let { cover(ctx, it, null) } } catch (_: Exception) { null }
            main.post {
                if (version != revision) return@post
                restoring = false
                if (e != null && shownOnDesk(ctx, e.pkg) && Badges.hasAccess(ctx)) {
                    saved = e.pkg
                    // La fecha del archivo también vale tras un reinicio, cuando elapsedRealtime vuelve a cero.
                    songTime = (e.updated - System.currentTimeMillis() + SystemClock.elapsedRealtime()).coerceIn(0L, SystemClock.elapsedRealtime())
                    song = LockTrack(e.title, e.artist, art, e.length, false, e.position, 0L, 0f, false, null)
                    tellDesks()
                }
                choose()
            }
        }
    }

    private fun storeSong(ctx: Context, t: LockTrack) {
        val pkg = saved ?: return
        if (placed != true || !keepSong(ctx)) return
        val e = LastSongFile.Entry(pkg, t.title, t.artist, t.length, t.now(),
            System.currentTimeMillis() - SystemClock.elapsedRealtime() + songTime, t.cover?.art)
        // La compresión comparte la cola de las carátulas. Nunca se escribe en cada avance del reloj.
        work.execute { LastSongFile(ctx.noBackupFilesDir).write(e) }
    }
    /**
     * La app cuya tarjeta se quitó del panel de avisos con el dedo. La música sigue como estaba y sus mandos siguen en los controles, el
     * bloqueo y la cápsula; la tarjeta vuelve al darle a reproducir otra vez o si suena otra app.
     */
    private var tuckedApp: String? = null
    private var ran = false
    val tucked: Boolean get() = tuckedApp != null && tuckedApp == now?.packageName
    fun tuck() { tuckedApp = now?.packageName }

    /** La app de lo que suena. */
    val playingApp: String? get() = now?.packageName

    private class Info(val title: String, val artist: String, val cover: Cover?, val length: Long, val hasTitle: Boolean)
    private val main = Handler(Looper.getMainLooper())
    private val work = Executors.newSingleThreadExecutor()
    private val heard = HashMap<MediaSession.Token, Pair<MediaController, MediaController.Callback>>()
    private var order: List<MediaSession.Token> = emptyList()
    private var sessions: MediaSessionManager? = null
    private var app: Context? = null
    private var now: MediaController? = null
    private var info: Info? = null
    private var asked = 0
    /** Ya se esperó por la imagen de esta canción. */
    private var waited = false
    /** Al encender se vuelve a leer todo: con la pantalla apagada no se escuchaba. */
    private var fresh = false
    private val changed = MediaSessionManager.OnActiveSessionsChangedListener { l -> listen(l ?: emptyList()) }
    private val again = Runnable { read() }

    fun wanted(ctx: Context) = ctx.getSharedPreferences(HomeSettings.FILE, Context.MODE_PRIVATE).getBoolean("lock_music", true)

    // ---- Qué apps salen en el bloqueo: solo música; las de video (series, películas) se quedan fuera. La cápsula muestra todo. ----
    private val kinds = HashMap<String, Boolean>()
    private var lockApp: String? = null
    private var lockOk = true

    /** Una app de video: por su categoría en Android o por ser una de las conocidas. */
    fun video(ctx: Context, pkg: String): Boolean = kinds.getOrPut(pkg) {
        pkg in VIDEO || try { ctx.packageManager.getApplicationInfo(pkg, 0).category == android.content.pm.ApplicationInfo.CATEGORY_VIDEO } catch (_: Throwable) { false }
    }

    /** Si [pkg] sale en el bloqueo: lo elegido en Ajustes → Música y, si no se eligió nada, que no sea de video. */
    fun shownOnLock(ctx: Context, pkg: String): Boolean {
        val sp = ctx.getSharedPreferences(HomeSettings.FILE, Context.MODE_PRIVATE)
        if (pkg in (sp.getStringSet(LOCK_OFF, null) ?: emptySet())) return false
        if (pkg in (sp.getStringSet(LOCK_ON, null) ?: emptySet())) return true
        return !video(ctx, pkg)
    }

    /** Lo que suena, si puede salir en el bloqueo (se mira solo cuando cambia de app). */
    fun lockTrack(ctx: Context): LockTrack? {
        val t = track ?: return null
        val pkg = now?.packageName ?: return t
        if (pkg != lockApp) { lockApp = pkg; lockOk = shownOnLock(ctx, pkg) }
        return if (lockOk) t else null
    }

    /** Cambió la lista en Ajustes: se vuelve a mirar. */
    fun rulesChanged() { lockApp = null; listener?.run() }

    private val defaults = HashMap<String, Boolean>()
    fun deskDefault(ctx: Context, pkg: String) = defaults.getOrPut(pkg) {
        val audio = try { ctx.packageManager.getApplicationInfo(pkg, 0).category == android.content.pm.ApplicationInfo.CATEGORY_AUDIO }
            catch (_: Exception) { false }
        MusicChoice.defaultOn(pkg, audio, video(ctx, pkg))
    }
    private fun deskKey(pkg: String) = "music_widget_app_$pkg"
    fun shownOnDesk(ctx: Context, pkg: String) =
        ctx.getSharedPreferences(HomeSettings.FILE, Context.MODE_PRIVATE).getBoolean(deskKey(pkg), deskDefault(ctx, pkg))

    fun setDesk(ctx: Context, pkg: String, on: Boolean) {
        val edit = ctx.getSharedPreferences(HomeSettings.FILE, Context.MODE_PRIVATE).edit()
        if (on == deskDefault(ctx, pkg)) edit.remove(deskKey(pkg)) else edit.putBoolean(deskKey(pkg), on)
        if (!on && lastApp(ctx) == pkg) {
            edit.remove(LAST); saved = null; song = null; songTime = 0L
            clearFile(ctx)
        }
        edit.apply()
        choose()
        tellDesks()
    }

    /** Las apps que han sonado alguna vez, para poder elegir en Ajustes. */
    fun seen(ctx: Context): Set<String> = ctx.getSharedPreferences(HomeSettings.FILE, Context.MODE_PRIVATE).getStringSet(SEEN, null) ?: emptySet()

    private fun remember(list: List<MediaController>) {
        val ctx = app ?: return
        val old = seen(ctx)
        val add = list.map { it.packageName }.filter { it !in old && it != ctx.packageName }
        if (add.isNotEmpty()) ctx.getSharedPreferences(HomeSettings.FILE, Context.MODE_PRIVATE).edit().putStringSet(SEEN, HashSet(old + add)).apply()
    }

    fun start(ctx: Context) {
        if (!(wanted(ctx) || island != null || shade != null || desks.isNotEmpty()) || !Badges.hasAccess(ctx)) { halt(); forget(); return }
        val c = ctx.applicationContext; app = c
        prepareSong(c)
        // Si ya estamos escuchando sesiones activas, evitamos desmontar y volver a registrar listeners Binder al abrir el panel.
        if (sessions != null) { choose(); return }
        val me = ComponentName(c, BadgeService::class.java)
        try {
            val s = c.getSystemService(MediaSessionManager::class.java)
            s.addOnActiveSessionsChangedListener(changed, me, main); sessions = s
            listen(s.getActiveSessions(me))
        } catch (_: Throwable) { halt(); forget() }
    }

    /**
     * El acceso a las notificaciones llegó después de encender la cápsula o de poner el widget: al empezar no se pudo escuchar
     * y nadie lo volvía a intentar, así que no salían hasta apagarlos y encenderlos. Si ya se escucha, no hace nada.
     */
    fun retry(ctx: Context) { if (sessions == null && (island != null || desks.isNotEmpty() || listener != null) && Badges.hasAccess(ctx)) { start(ctx); tell() } }

    /** Deja de escuchar, salvo que la cápsula o un widget sigan a la vista. */
    fun stop() { if (island == null && shade == null && desks.isEmpty()) halt() }

    private fun halt() {
        liveSong = null
        main.removeCallbacks(again)
        songId++; player = null
        if (song?.playing == true) { song = song?.with(playing = false); tellDesks() }
        sessions?.let { try { it.removeOnActiveSessionsChangedListener(changed) } catch (_: Throwable) { } }
        sessions = null
        for ((c, cb) in heard.values) c.unregisterCallback(cb)
        heard.clear()
    }

    private fun forget() { now = null; info = null; hoped = null; asked++; if (track != null) { track = null; tell() } }

    private fun listen(list: List<MediaController>) {
        if (sessions == null) return
        val live = list.associateBy { it.sessionToken }
        for (t in heard.keys.toList()) if (t !in live) heard.remove(t)?.let { (c, cb) -> c.unregisterCallback(cb) }
        for ((t, c) in live) if (t !in heard) {
            val cb = object : MediaController.Callback() {
                override fun onMetadataChanged(m: MediaMetadata?) {
                    if (now?.sessionToken == t) { stamp++; read() }
                    else if (player === c) readSong(c)
                    else choose()
                }
                override fun onPlaybackStateChanged(s: PlaybackState?) { if (now?.sessionToken == t) stamp++; choose() }
                override fun onSessionDestroyed() { heard.remove(t); choose() }
            }
            c.registerCallback(cb, main); heard[t] = c to cb
        }
        order = list.map { it.sessionToken }
        remember(list)
        fresh = true
        choose()
    }

    private fun state(c: MediaController) = try { c.playbackState } catch (_: Throwable) { null }
    private fun playing(s: PlaybackState?) = when (s?.state) {
        PlaybackState.STATE_PLAYING, PlaybackState.STATE_BUFFERING, PlaybackState.STATE_CONNECTING, PlaybackState.STATE_FAST_FORWARDING, PlaybackState.STATE_REWINDING,
        PlaybackState.STATE_SKIPPING_TO_NEXT, PlaybackState.STATE_SKIPPING_TO_PREVIOUS, PlaybackState.STATE_SKIPPING_TO_QUEUE_ITEM -> true
        else -> false
    }

    /** Lo que suena; si no suena nada, lo que se haya pausado hace poco. */
    private fun choose() {
        if (sessions == null) return
        val all = order.mapNotNull { heard[it]?.first }
        // Una sola consulta Binder de playbackState por sesión en todo este ciclo (general + widget/cápsula).
        val states = Array<PlaybackState?>(all.size) { i -> state(all[i]) }
        val ago = SystemClock.elapsedRealtime() - RECENT_MS
        var c: MediaController? = null
        for (i in all.indices) if (playing(states[i])) { c = all[i]; break }
        if (c == null) for (i in all.indices) { val s = states[i]; if (s?.state == PlaybackState.STATE_PAUSED && s.lastPositionUpdateTime > ago) { c = all[i]; break } }
        if (c == null && !fresh) for (i in all.indices) if (all[i].sessionToken == now?.sessionToken && states[i]?.state == PlaybackState.STATE_PAUSED) { c = all[i]; break }
        chooseSong(all, c, states)
        val runs = c != null && playing(states[all.indexOf(c)])
        if (c != null && c.packageName != tuckedApp || runs && !ran) tuckedApp = null
        ran = runs
        if (c == null) { fresh = false; forget(); return }
        val same = c === now
        now = c
        if (!same) { info = null; hoped = null }
        publish()
        if (!same || fresh || info == null) read()
        fresh = false
    }

    private fun chooseSong(all: List<MediaController>, general: MediaController?, states: Array<PlaybackState?>) {
        if ((placed != true && island == null) || restoring) return
        val ctx = app ?: return
        val candidates = ArrayList<MusicChoice.Session<MediaController>>(all.size)
        for (i in all.indices) {
            val c = all[i]
            if (!shownOnDesk(ctx, c.packageName)) continue
            val s = states[i] ?: continue
            val live = playing(s)
            if (!live && s.state != PlaybackState.STATE_PAUSED) continue
            candidates.add(MusicChoice.Session(c, c.packageName, live, s.lastPositionUpdateTime))
        }
        val c = MusicChoice.pick(candidates, saved, songTime)
        val changed = c !== player
        if (changed) { player = c; liveSong = null; songId++ }
        if (changed) {
            // Al cambiar de sesión la cápsula debe soltar la anterior antes de cargar la portada.
            if (song?.playing == true) song = song?.with(playing = false)
            island?.run()
            tellDesks()
        } else if (c == null) {
            if (song?.playing == true) { song = song?.with(playing = false); tellDesks() }
        }
        // Si también está en la cápsula, publish comparte la carátula ya preparada.
        if (c != null && c !== general && (changed || fresh || c === now || song?.playing == true)) readSong(c)
    }

    private fun readSong(c: MediaController) {
        val ctx = app ?: return
        val id = ++songId; val old = song?.cover
        work.execute {
            val i = try { load(ctx, c, old) } catch (_: Exception) { null }
            main.post {
                if (id == songId && player === c && c !== now && i != null) {
                    val s = state(c)
                    publishSong(c, i, s)
                }
            }
        }
    }

    private fun publishSong(c: MediaController, i: Info, s: PlaybackState?) {
        if (player !== c) return
        // Algunas apps vacían los metadatos al pausar. Mantener la ficha sin dejar avanzar el reloj.
        if (!i.hasTitle) {
            if (!playing(s) && song?.playing == true) { song = song?.with(playing = false); liveSong = song; tellDesks() }
            return
        }
        val ctx = app ?: return
        val old = song
        val on = playing(s)
        val same = c.packageName == saved && old != null && old.title == i.title && old.artist == i.artist
        val cover = i.cover ?: old?.cover?.takeIf { same }
        val t = LockTrack(i.title, i.artist, cover, i.length, on, max(0L, s?.position ?: 0L),
            s?.lastPositionUpdateTime?.takeIf { it > 0 } ?: SystemClock.elapsedRealtime(),
            if (s?.state == PlaybackState.STATE_PLAYING) s.playbackSpeed else 0f, false, null)
        songTime = s?.lastPositionUpdateTime ?: 0L
        if (liveSong === old && same && old != null && old.cover === cover && old.playing == on && old.length == t.length &&
            kotlin.math.abs(old.now() - t.now()) < 1500L) return
        song = t; liveSong = t
        if (c.packageName != saved) {
            saved = c.packageName
            if (placed == true) ctx.getSharedPreferences(HomeSettings.FILE, Context.MODE_PRIVATE).edit().putString(LAST, saved).apply()
        }
        if (!same || old == null || old.cover !== cover || old.playing != on) storeSong(ctx, t)
        tellDesks()
    }

    private fun read() {
        main.removeCallbacks(again)
        val c = now ?: return; val ctx = app ?: return; val id = ++asked; val old = info?.cover
        work.execute {
            val i = try { load(ctx, c, old) } catch (_: Throwable) { null }
            main.post {
                if (id != asked || now !== c || i == null) return@post
                // El título llega antes que la imagen: se espera un momento con la anterior en vez de quedarse sin ella.
                if (i.cover == null && old != null && !waited) { waited = true; info = Info(i.title, i.artist, old, i.length, false); main.postDelayed(again, 700L) }
                else { waited = false; info = i }
                publish()
            }
        }
    }

    private fun load(ctx: Context, c: MediaController, old: Cover?): Info {
        val m = c.metadata
        fun word(vararg keys: String): String { for (k in keys) m?.getText(k)?.toString()?.trim()?.let { if (it.isNotEmpty()) return it }; return "" }
        val pm = ctx.packageManager
        val from = try { pm.getApplicationLabel(pm.getApplicationInfo(c.packageName, 0)).toString() } catch (_: Throwable) { "" }
        val title = word(MediaMetadata.METADATA_KEY_TITLE, MediaMetadata.METADATA_KEY_DISPLAY_TITLE)
        val artist = word(MediaMetadata.METADATA_KEY_ARTIST, MediaMetadata.METADATA_KEY_ALBUM_ARTIST, MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE, MediaMetadata.METADATA_KEY_ALBUM).ifEmpty { if (title.isEmpty() || title == from) "" else from }
        val art = m?.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART) ?: m?.getBitmap(MediaMetadata.METADATA_KEY_ART) ?: m?.getBitmap(MediaMetadata.METADATA_KEY_DISPLAY_ICON) ?: fromNotice(ctx, c)
        val cover = if (art == null || min(art.width, art.height) < MIN_PX) null else cover(ctx, art, old)
        return Info(title.ifEmpty { from }, artist, cover, m?.getLong(MediaMetadata.METADATA_KEY_DURATION) ?: 0L, title.isNotEmpty())
    }

    /** Algunas apps solo ponen la imagen en su aviso. */
    private fun fromNotice(ctx: Context, c: MediaController): Bitmap? {
        val n = LockNotices.service?.activeNotifications?.firstOrNull { it.packageName == c.packageName && it.notification?.extras?.containsKey(Notification.EXTRA_MEDIA_SESSION) == true } ?: return null
        return (n.notification.getLargeIcon()?.loadDrawable(ctx) as? BitmapDrawable)?.bitmap
    }

    private fun publish() {
        val i = info ?: return; val c = now ?: return; val s = state(c)
        val can = s?.actions ?: 0L
        learn()
        val real = playing(s); val hope = hoped
        if (hope != null && (real == hope || SystemClock.elapsedRealtime() > hopedTill)) hoped = null
        val on = hoped ?: real
        val old = track
        val t = LockTrack(i.title, i.artist, i.cover, i.length, on, max(0L, s?.position ?: 0L),
            s?.lastPositionUpdateTime?.takeIf { it > 0 } ?: SystemClock.elapsedRealtime(), if (on && s?.state == PlaybackState.STATE_PLAYING) s.playbackSpeed else 0f,
            can and PlaybackState.ACTION_SEEK_TO != 0L, c.sessionActivity)
        track = t
        publishSong(c, i, s)
        // La app repite su estado a menudo sin que cambie nada visible: entonces no se despierta el reloj (se lee en el siguiente cuadro).
        if (old != null && old.title == t.title && old.artist == t.artist && old.cover === t.cover && old.length == t.length &&
            old.playing == t.playing && old.seeks == t.seeks && kotlin.math.abs(old.now() - t.now()) < 1500L) return
        tell()
    }

    // Se enseña al momento; si la app contesta otra cosa, manda ella.
    fun toggle() {
        val t = track ?: return; val c = now ?: return; val want = !t.playing
        hoped = want; hopedTill = SystemClock.elapsedRealtime() + NUDGE_MS + RECHECK_MS
        track = t.with(playing = want); tell()
        order(c, if (want) KeyEvent.KEYCODE_MEDIA_PLAY else KeyEvent.KEYCODE_MEDIA_PAUSE) { playing(state(c)) == want }
    }
    fun next() { val c = now ?: return; val s = stamp; order(c, KeyEvent.KEYCODE_MEDIA_NEXT) { stamp != s } }
    fun previous() { val c = now ?: return; val s = stamp; order(c, KeyEvent.KEYCODE_MEDIA_PREVIOUS) { stamp != s } }

    /**
     * Algunas apps (las hechas con media3, como Apple Music) no hacen caso a las órdenes de un mando que no conocen y
     * las tiran sin decir nada. Si al rato no hubo respuesta, la orden se repite como una tecla de auriculares, pero dada
     * en mano a esa app: el sistema solo la reparte a la app que tenga apuntada, y a veces (tras reiniciar) no tiene
     * ninguna o es otra, y la tecla se perdía. A la que solo oye las teclas se le habla así desde el principio, sin esperar.
     * Si nada sirve, la tarjeta vuelve a enseñar lo que de verdad pasa.
     */
    private var stamp = 0
    /** Las que solo oyen las teclas. Se recuerdan de una vez para otra; Apple Music ya se sabe. */
    private var deaf: Set<String>? = null
    private fun isDeaf(pkg: String): Boolean {
        val l = deaf ?: (setOf("com.apple.android.music") + (app?.getSharedPreferences(HomeSettings.FILE, Context.MODE_PRIVATE)?.getStringSet(DEAF, null) ?: emptySet())).also { deaf = it }
        return pkg in l
    }
    /** La tecla sirvió donde la orden no: se apunta en cuanto contesta, sin esperar, que el toque siguiente puede venir enseguida. */
    private fun learn() {
        val p = tried ?: return; if (!answered()) return
        tried = null; if (isDeaf(p)) return
        val l = HashSet(deaf ?: emptySet()).also { it.add(p) }; deaf = l
        app?.getSharedPreferences(HomeSettings.FILE, Context.MODE_PRIVATE)?.edit()?.putStringSet(DEAF, l)?.apply()
    }
    /** Lo que se acaba de pedir (sonar o no) y hasta cuándo se da por hecho: la app repite antes su estado viejo y el botón parpadeaba. */
    private var hoped: Boolean? = null
    private var hopedTill = 0L
    private var byKey = false
    private val nudge = Runnable {
        val c = asking ?: return@Runnable; asking = null
        if (now?.sessionToken == c.sessionToken && !answered()) { if (byKey) ask(c, keyAsked) else { key(c, keyAsked); tried = c.packageName } }
        main.postDelayed(recheck, RECHECK_MS)
    }
    private val recheck = Runnable {
        val ok = answered(); learn(); tried = null; hoped = null
        if (!ok) android.util.Log.i("Hwalux", "música: ${now?.packageName} no contestó a la orden $keyAsked")
        publish()
    }
    private var asking: MediaController? = null
    private var tried: String? = null
    private var keyAsked = 0
    private var answered: () -> Boolean = { true }
    private fun order(c: MediaController, key: Int, done: () -> Boolean) {
        main.removeCallbacks(nudge); main.removeCallbacks(recheck)
        learn()
        asking = c; keyAsked = key; answered = done; tried = null; byKey = isDeaf(c.packageName)
        if (byKey) key(c, key) else ask(c, key)
        main.postDelayed(nudge, NUDGE_MS)
    }
    private fun ask(c: MediaController, key: Int) {
        val t = c.transportControls
        when (key) {
            KeyEvent.KEYCODE_MEDIA_PLAY -> t.play(); KeyEvent.KEYCODE_MEDIA_PAUSE -> t.pause()
            KeyEvent.KEYCODE_MEDIA_NEXT -> t.skipToNext(); KeyEvent.KEYCODE_MEDIA_PREVIOUS -> t.skipToPrevious()
        }
    }
    /** La tecla, directa a esa app; si no la admite, por el reparto del sistema. */
    private fun key(c: MediaController, key: Int) {
        val given = direct(c, key)
        android.util.Log.i("Hwalux", "música: tecla $key a ${c.packageName} entregada=$given")
        if (!given) press(key)
    }
    private fun direct(c: MediaController, key: Int) = try {
        c.dispatchMediaButtonEvent(KeyEvent(KeyEvent.ACTION_DOWN, key)).also { c.dispatchMediaButtonEvent(KeyEvent(KeyEvent.ACTION_UP, key)) }
    } catch (_: Throwable) { false }
    private fun press(key: Int) {
        val a = app?.getSystemService(android.media.AudioManager::class.java) ?: return
        try { a.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, key)); a.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, key)) } catch (_: Throwable) { }
    }
    fun seek(ms: Long) { val t = track ?: return; now?.transportControls?.seekTo(ms); track = t.with(position = ms); tell() }

    /** Para la muestra del editor: una carátula con los colores de Hwalux. */
    fun sample(ctx: Context, title: String = L("Canción de ejemplo", "Sample song"), artist: String = L("Así se ve lo que suena", "This is how what’s playing looks")): LockTrack {
        val n = 420; val b = Bitmap.createBitmap(n, n, Bitmap.Config.ARGB_8888); val c = Canvas(b); val p = Paint(Paint.ANTI_ALIAS_FLAG or Paint.DITHER_FLAG)
        p.shader = LinearGradient(0f, 0f, n.toFloat(), n.toFloat(), intArrayOf(0xFF2E5BFF.toInt(), 0xFF8A5CF6.toInt(), 0xFFFF9FD6.toInt()), null, Shader.TileMode.CLAMP); c.drawPaint(p)
        p.shader = RadialGradient(n * 0.34f, n * 0.30f, n * 0.62f, 0xB3FFFFFF.toInt(), 0x00FFFFFF, Shader.TileMode.CLAMP); c.drawCircle(n * 0.52f, n * 0.54f, n * 0.30f, p)
        return LockTrack(title, artist, cover(ctx, b, null), 214_000L, true, 72_000L, SystemClock.elapsedRealtime(), 1f, true, null)
    }

    /**
     * Lo que miden las franjas negras de arriba y abajo. YouTube mete la miniatura, que es ancha, en un cuadrado con ellas, y con el álbum
     * a toda la pantalla se veía un corte en seco. Solo cuentan si son iguales, acaban de golpe y dejan una imagen ancha: un disco de
     * portada negra se queda como es.
     */
    private fun bars(b: Bitmap): Int {
        val w = b.width; val h = b.height; val row = IntArray(w); val most = (h * 0.3f).toInt()
        fun lit(y: Int): Float { b.getPixels(row, 0, w, 0, y, w, 1); return row.count { max(it shr 16 and 255, max(it shr 8 and 255, it and 255)) > 26 } / w.toFloat() }
        var top = 0; while (top < most && lit(top) < 0.01f) top++
        if (top < h * 0.04f || top >= most) return 0
        var low = 0; while (low < most && lit(h - 1 - low) < 0.01f) low++
        if (low >= most || kotlin.math.abs(top - low) > h * 0.03f) return 0
        // Un par de filas más: al comprimir la imagen, el borde queda sucio.
        val cut = max(top, low) + 2
        if (max(lit(cut + 1), lit(h - cut - 2)) < 0.35f || w / (h - 2f * cut) !in 1.25f..2.6f) return 0
        return cut
    }

    private fun cover(ctx: Context, from: Bitmap, old: Cover?): Cover {
        val src = if (from.config == Bitmap.Config.HARDWARE) from.copy(Bitmap.Config.ARGB_8888, false) else from
        val high = src.height - 2 * bars(src); val side = min(src.width, high); val size = min(side, MAX_PX)
        val px = IntArray(144); Bitmap.createScaledBitmap(src, 12, 12, true).getPixels(px, 0, 12, 0, 0, 12, 12)
        val print = px.contentHashCode()
        // Otra canción del mismo disco: no cambia nada en pantalla.
        if (old != null && old.print == print && old.art.width >= size) return old
        val art = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val p = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG or Paint.DITHER_FLAG)
        val x = (src.width - side) / 2; val y = (src.height - side) / 2
        Canvas(art).drawBitmap(src, Rect(x, y, x + side, y + side), Rect(0, 0, size, size), p)
        art.prepareToDraw()
        val b = ctx.getSystemService(android.view.WindowManager::class.java).maximumWindowMetrics.bounds
        val two = tones(px)
        return Cover(art, back(art, b.width() / SCALE + 1, b.height() / SCALE + 1, p), print, two[0], two[1])
    }

    /**
     * Los colores de la carátula para los efectos: el tono que más pesa (por saturación y luz, en 12 franjas de color) y
     * el segundo, si hay otro bastante distinto; si no, un vecino del primero. Vivos, para leerse sobre el cristal.
     * Una carátula casi gris da un plateado.
     */
    private fun tones(px: IntArray): IntArray {
        val hsv = FloatArray(3)
        val w = FloatArray(12); val r = FloatArray(12); val g = FloatArray(12); val b = FloatArray(12)
        for (c in px) {
            android.graphics.Color.colorToHSV(c, hsv)
            if (hsv[2] < 0.12f) continue
            val k = hsv[1] * hsv[1] * (0.25f + hsv[2]); val i = (hsv[0] / 30f).toInt().coerceIn(0, 11)
            w[i] += k; r[i] += (c shr 16 and 255) * k; g[i] += (c shr 8 and 255) * k; b[i] += (c and 255) * k
        }
        var top = 0; for (i in 1..11) if (w[i] > w[top]) top = i
        if (w[top] < 0.6f) return intArrayOf(0xFFC4CCDD.toInt(), 0xFFF2F4F8.toInt())
        var next = -1
        for (i in 0..11) { val far = kotlin.math.abs(i - top).let { min(it, 12 - it) }; if (far >= 2 && w[i] > 0.18f * w[top] && (next < 0 || w[i] > w[next])) next = i }
        fun vivid(i: Int): Int {
            android.graphics.Color.colorToHSV(android.graphics.Color.rgb((r[i] / w[i]).toInt(), (g[i] / w[i]).toInt(), (b[i] / w[i]).toInt()), hsv)
            hsv[1] = hsv[1].coerceIn(0.45f, 0.85f); hsv[2] = max(hsv[2], 0.85f)
            return android.graphics.Color.HSVToColor(hsv)
        }
        val a = vivid(top)
        val z = if (next >= 0) vivid(next) else { android.graphics.Color.colorToHSV(a, hsv); hsv[0] = (hsv[0] + 28f) % 360f; hsv[1] *= 0.7f; hsv[2] = 1f; android.graphics.Color.HSVToColor(hsv) }
        return intArrayOf(a, z)
    }

    /** Muy pequeña y muy desenfocada, algo más viva, con luz arriba y la sombra justa para leer encima en blanco. */
    private fun back(art: Bitmap, w: Int, h: Int, p: Paint): Bitmap {
        val soft = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val tiny = Bitmap.createScaledBitmap(Bitmap.createScaledBitmap(art, 96, 96, true), 24, 24, true)
        Canvas(soft).drawBitmap(tiny, null, RectF((w - h) / 2f, 0f, (w + h) / 2f, h.toFloat()), p)
        repeat(3) { soften(soft, 9) }
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888); val c = Canvas(out)
        p.colorFilter = ColorMatrixColorFilter(ColorMatrix().apply { setSaturation(1.5f) }); c.drawBitmap(soft, 0f, 0f, p); p.colorFilter = null
        val shade = 0.16f + 0.42f * Wallpaper.lightness(soft)
        fun black(a: Float) = (a.coerceIn(0f, 1f) * 255).toInt() shl 24
        p.shader = LinearGradient(0f, 0f, 0f, h.toFloat(), intArrayOf(black(shade), black(shade * 0.55f), black(shade + 0.10f)), floatArrayOf(0f, 0.5f, 1f), Shader.TileMode.CLAMP); c.drawPaint(p)
        p.shader = RadialGradient(w * 0.18f, h * 0.04f, h * 0.5f, 0x33FFFFFF, 0x00FFFFFF, Shader.TileMode.CLAMP); c.drawPaint(p)
        p.shader = null
        return out
    }

    /** Desenfoque de caja en las dos direcciones; repetido tres veces parece gaussiano. */
    internal fun soften(b: Bitmap, r: Int) {
        val w = b.width; val h = b.height; val a = IntArray(w * h); val o = IntArray(w * h)
        b.getPixels(a, 0, w, 0, 0, w, h)
        pass(a, o, w, h, 1, w, r); pass(o, a, h, w, w, 1, r)
        b.setPixels(a, 0, w, 0, 0, w, h)
    }

    /** [n] píxeles por línea, separados [step]; [lines] líneas, separadas [jump]. */
    private fun pass(src: IntArray, dst: IntArray, n: Int, lines: Int, step: Int, jump: Int, r: Int) {
        val count = 2 * r + 1
        for (l in 0 until lines) {
            val base = l * jump
            var sr = 0; var sg = 0; var sb = 0
            for (k in -r..r) { val c = src[base + k.coerceIn(0, n - 1) * step]; sr += c shr 16 and 255; sg += c shr 8 and 255; sb += c and 255 }
            for (i in 0 until n) {
                dst[base + i * step] = (255 shl 24) or (sr / count shl 16) or (sg / count shl 8) or (sb / count)
                val add = src[base + min(i + r + 1, n - 1) * step]; val sub = src[base + (i - r).coerceAtLeast(0) * step]
                sr += (add shr 16 and 255) - (sub shr 16 and 255); sg += (add shr 8 and 255) - (sub shr 8 and 255); sb += (add and 255) - (sub and 255)
            }
        }
    }

    const val SCALE = 16
    private const val MIN_PX = 96
    private const val MAX_PX = 1000
    private const val RECENT_MS = 10 * 60_000L
    const val LOCK_ON = "lock_music_on"
    const val LOCK_OFF = "lock_music_off"
    private const val SEEN = "music_seen"
    private const val LAST = "music_last"
    private const val DEAF = "music_keys_only"
    private var saved: String? = null
    /** Apps de series, películas y video que no siempre lo declaran en Android. */
    private val VIDEO = setOf("com.crunchyroll.crunchyroid", "com.netflix.mediaclient", "com.disney.disneyplus", "com.amazon.avod.thirdpartyclient",
        "com.hbo.hbonow", "com.wbd.stream", "tv.twitch.android.app", "com.google.android.youtube", "com.google.android.apps.youtube.kids",
        "com.huawei.himovie", "com.mxtech.videoplayer.ad", "org.videolan.vlc", "com.vix.android", "com.plexapp.android", "com.apple.atve.androidtv.appletv",
        "com.paramountplus.android", "com.pluto.tv", "tv.pluto.android", "com.star.plus")
    private const val NUDGE_MS = 700L
    private const val RECHECK_MS = 1200L
}
