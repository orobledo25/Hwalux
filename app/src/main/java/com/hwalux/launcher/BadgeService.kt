package com.hwalux.launcher

import android.app.Notification
import android.content.ComponentName
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification

/**
 * Cuenta las notificaciones por app para los globos del escritorio y, si está encendido el reloj del
 * bloqueo, prepara sus tarjetas ([LockNotices]). Todo en memoria: no se guarda ni se envía nada.
 */
class BadgeService : NotificationListenerService() {

    override fun onListenerConnected() { Badges.connected = true; LockNotices.service = this; Banners.sync(this); reading = false; read(); LockMusic.retry(this)
        try { BarIcons.record(null); activeNotifications?.forEach { Clocks.put(it); if (BarIcons.isRecording(it)) BarIcons.record(it.key, BarIcons.stopOf(it)) } } catch (_: Throwable) { } }
    override fun onListenerDisconnected() { Badges.connected = false; Banners.sync(this); Clocks.clear(); LockNotices.service = null; LockActivity.silent(null); main.removeCallbacks(later); waiting = false; counted = emptySet(); BarIcons.live(emptyList()); BarIcons.record(null); BarIcons.update(0 to emptySet()); Badges.update(HashMap()) }

    private val main = Handler(Looper.getMainLooper())
    /** Los avisos que cuentan, según la última lectura. */
    private var counted: Set<String> = emptySet()
    private var waiting = false
    private var reading = false
    private val later = Runnable { waiting = false; read() }

    /**
     * Cambió un aviso. Leerlos todos es caro y algunas apps los reescriben varias veces por segundo: los cambios seguidos se
     * leen una vez, y más despacio con la pantalla apagada. Los fijos (descargas, navegación, música) no cuentan en ningún sitio.
     */
    private fun changed(sbn: StatusBarNotification?, gone: Boolean) {
        if (waiting) return
        // Con el panel abierto se ven también los fijos: al pausar un temporizador, su tarjeta tiene que decirlo.
        val seen = LockNotices.shading
        if (!seen && !reading && sbn != null && sbn.key !in counted) {
            if (sbn.key in BarIcons.keys) { if (!gone) return } else if (gone || sbn.isOngoing && !BarIcons.shows(sbn)) return
        }
        waiting = true
        val lit = try { getSystemService(android.os.PowerManager::class.java).isInteractive } catch (_: Throwable) { true }
        main.postDelayed(later, if (!lit) 1000L else if (seen && sbn?.isOngoing == true) 300L else 120L)
    }
    /** Cambió lo que se conserva sin que cambiara ningún aviso. */
    fun recount() { main.post { if (!waiting) { waiting = true; main.postDelayed(later, 120L) } } }
    /** Al volver a mirar la pantalla: lo que estuviera esperando, ya. */
    fun flush() { if (waiting) { main.removeCallbacks(later); later.run() } }
    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        // Una llamada entrante no debe quedar escondida detrás del reloj del bloqueo.
        val n = sbn?.notification
        if (n != null && n.category == Notification.CATEGORY_CALL && n.fullScreenIntent != null) LockActivity.calling(sbn.key, n.fullScreenIntent)
        if (sbn != null) { BarIcons.live(sbn.key, BarIcons.isLive(sbn)); if (BarIcons.isRecording(sbn)) BarIcons.record(sbn.key, BarIcons.stopOf(sbn)); Clocks.put(sbn) }
        if (sbn != null) Banners.posted(this, sbn)
        changed(sbn, false)
    }
    override fun onNotificationRemoved(sbn: StatusBarNotification?) {
        if (sbn != null) {
            Banners.hide(sbn.key)
            LockActivity.silent(sbn.key); BarIcons.live(sbn.key, false); if (sbn.key == BarIcons.recording) BarIcons.record(null); Clocks.drop(sbn.key)
            val n = sbn.notification
            if (n != null && (LockNotices.isOngoingCall(n) || n.category == Notification.CATEGORY_ALARM)) LockActivity.over(this, sbn.packageName)
        }
        changed(sbn, true)
    }
    override fun onNotificationRemoved(sbn: StatusBarNotification?, ranks: RankingMap?, reason: Int) {
        if (sbn != null) when (reason) {
            // La persona limpió el aviso, pero no abrió la app: sus mensajes siguen ahí.
            REASON_CANCEL, REASON_CANCEL_ALL, REASON_LISTENER_CANCEL, REASON_LISTENER_CANCEL_ALL -> Unread.swept(sbn.key, sbn.groupKey)
            // Cayó con el resumen de su grupo: cuenta igual si fue la persona quien quitó el resumen.
            REASON_GROUP_SUMMARY_CANCELED -> Unread.withGroup(sbn.key, sbn.groupKey)
            REASON_CLICK -> Unread.opened(Twins.who(sbn.packageName, sbn.user))
        }
        super.onNotificationRemoved(sbn, ranks, reason)
    }

    /** El teléfono puede esconder de la barra los iconos de los avisos silenciosos: entonces no ocupan sitio. */
    private fun quiet() = try { getSystemService(android.app.NotificationManager::class.java).shouldHideSilentStatusBarIcons() } catch (_: Throwable) { false }
    override fun onSilentStatusBarIconsVisibilityChanged(hide: Boolean) { recount() }

    private fun read() {
        // Una lectura a la vez: lo que cambie mientras tanto se vuelve a leer después.
        if (reading) { if (!waiting) { waiting = true; main.postDelayed(later, 120L) }; return }
        reading = true
        LockNotices.refresh { list ->
            val counts = HashMap<String, Int>(); val keys = HashSet<String>(); val live = HashMap<String, Unread.One>()
            val bar = list?.let { BarIcons.read(it, try { currentRanking } catch (_: Throwable) { null }, quiet()) }
            val going = list?.filter { BarIcons.isLive(it) }?.map { it.key }
            for (sbn in list.orEmpty()) {
                val n = sbn.notification ?: continue
                if (sbn.isOngoing) continue
                keys.add(sbn.key)
                if ((n.flags and Notification.FLAG_GROUP_SUMMARY) != 0) continue
                val add = if (n.number > 0) n.number else 1
                val who = Twins.who(sbn.packageName, sbn.user)
                counts[who] = (counts[who] ?: 0) + add
                live[sbn.key] = Unread.One(who, add, Unread.isMessage(n))
            }
            main.post { reading = false; if (list != null && Badges.connected) { counted = keys; Badges.update(if (Unread.on(this)) Unread.join(counts, live) else counts); bar?.let { BarIcons.update(it) }; going?.let { BarIcons.live(it) } } }
        }
    }
}

/**
 * Los iconos de avisos que el sistema enseña junto al reloj, contados como los pinta: uno por grupo. Android no dice cuántos hay
 * ni dónde acaban; la cápsula de música lo necesita para no taparlos. Solo se cuentan: no se lee lo que dicen.
 */
object BarIcons {
    var count = 0
        private set
    /** Los avisos con icono, para no volver a leerlos todos cada vez que uno fijo (una descarga) se reescribe. */
    var keys: Set<String> = emptySet()
        private set
    var listener: Runnable? = null

    /** Los avisos fijos del sistema y los de la música no llevan icono en la barra. */
    fun shows(n: StatusBarNotification): Boolean {
        val x = n.notification ?: return false
        if (x.category == Notification.CATEGORY_TRANSPORT || x.extras?.containsKey(Notification.EXTRA_MEDIA_SESSION) == true) return false
        return !n.isOngoing || !(n.packageName == "android" || SYSTEM.any { n.packageName.startsWith(it) })
    }
    /**
     * Llamadas del teléfono y avisos «en vivo»: el teléfono los enseña como una píldora en la barra de estado, que se puede tocar. Mientras haya uno,
     * el panel de Hwalux deja libre la barra ([liveListener]).
     */
    private val going = HashSet<String>()
    val live: Boolean get() = going.isNotEmpty()
    var liveListener: Runnable? = null
    fun isLive(n: StatusBarNotification): Boolean {
        val x = n.notification ?: return false
        // Una reunión de Meet o una llamada de WhatsApp no llevan la píldora del teléfono: contarlas dejaba sin panel hasta que se colgaba.
        if (LockNotices.isOngoingCall(x)) return LockNotices.byPhone(n.packageName)
        return n.isOngoing && (x.category == Notification.CATEGORY_CALL || x.flags and PROMOTED != 0)
    }
    /** Notification.FLAG_PROMOTED_ONGOING, de Android 16. */
    private const val PROMOTED = 0x00040000
    fun live(key: String, on: Boolean) { val was = live; if (on) going.add(key) else going.remove(key); if (was != live) liveListener?.run() }
    fun live(all: List<String>) { val was = live; going.clear(); going.addAll(all); if (was != live) liveListener?.run() }

    /**
     * Se está grabando la pantalla: Huawei pone a la izquierda su contador, con el botón de detener, y empuja el reloj hasta la cámara. La
     * cápsula se recoge, y la franja del panel, que está encima, pulsa ese botón por él. Es el aviso del grabador, o null.
     */
    var recording: String? = null
        private set
    fun isRecording(n: StatusBarNotification) = n.isOngoing && try { n.notification?.extras?.getString("notification.live.event") == "SCREEN_RECORDING" } catch (_: Throwable) { false }
    /** El «Detener» del propio aviso: el de la píldora o, si no viene, el último de sus botones. */
    var stopRecording: android.app.PendingIntent? = null
        private set
    fun stopOf(n: StatusBarNotification): android.app.PendingIntent? = try {
        val x = n.notification
        x.extras?.getBundle("notification.live.capsule")?.getParcelable("notification.live.capsuleIconAction", Notification.Action::class.java)?.actionIntent
            ?: x.actions?.takeIf { it.size == 3 }?.last()?.actionIntent
    } catch (_: Throwable) { null }
    fun record(key: String?, stop: android.app.PendingIntent? = null) { stopRecording = stop; if (key != recording) { recording = key; listener?.run(); liveListener?.run() } }

    private val SYSTEM = arrayOf("com.android.", "com.huawei.", "com.hihonor.")

    fun read(all: Array<StatusBarNotification>, ranks: NotificationListenerService.RankingMap?, quiet: Boolean): Pair<Int, Set<String>> {
        val rank = NotificationListenerService.Ranking(); val groups = HashSet<String>(); val keys = HashSet<String>()
        for (n in all) {
            if (!shows(n)) continue
            if (ranks != null && ranks.getRanking(n.key, rank) && (rank.importance <= (if (quiet) android.app.NotificationManager.IMPORTANCE_LOW else android.app.NotificationManager.IMPORTANCE_MIN) || rank.isSuspended ||
                // «No molestar» puede quitar los iconos de la barra sin quitar los avisos.
                rank.suppressedVisualEffects and android.app.NotificationManager.Policy.SUPPRESSED_EFFECT_STATUS_BAR != 0)) continue
            keys.add(n.key); groups.add(n.groupKey)
        }
        return groups.size to keys
    }
    fun update(now: Pair<Int, Set<String>>) { keys = now.second; if (now.first != count) { count = now.first; listener?.run() } }
}

/**
 * Los mensajes que la persona limpió del panel sin abrir la app: el globo los sigue contando hasta que la abra. Android no dice a un
 * launcher cuántos quedan sin leer dentro de ella; esto es lo más cerca que se puede estar. Solo un número por aviso, y solo en memoria.
 */
object Unread {
    class One(val pkg: String, val count: Int, val message: Boolean)
    /** Lo que había en la última lectura: al quitar un aviso, el sistema ya no entrega todos sus datos. */
    private var live: Map<String, One> = emptyMap()
    private val kept = HashMap<String, One>()
    /** Avisos que cayeron con su grupo, a la espera de saber quién quitó el resumen; y grupos que quitó la persona. */
    private val fallen = HashMap<String, Pair<String, Long>>()
    private val sweptGroups = HashMap<String, Long>()
    private const val TOGETHER_MS = 1500L

    fun on(ctx: Context) = ctx.getSharedPreferences(HomeSettings.FILE, Context.MODE_PRIVATE).getBoolean("badges_keep", true)

    /** Mensajes, correo, llamadas perdidas y redes. Lo demás (descargas, ofertas, sistema) se da por visto al limpiarlo. */
    fun isMessage(n: Notification): Boolean = when (n.category) {
        Notification.CATEGORY_MESSAGE, Notification.CATEGORY_EMAIL, Notification.CATEGORY_MISSED_CALL, Notification.CATEGORY_SOCIAL -> true
        else -> n.extras?.getString(Notification.EXTRA_TEMPLATE)?.endsWith("MessagingStyle") == true
    }

    @Synchronized fun swept(key: String, group: String) {
        val now = SystemClock.uptimeMillis()
        sweptGroups.values.removeAll { now - it > TOGETHER_MS }; sweptGroups[group] = now
        keep(key)
        val i = fallen.iterator()
        while (i.hasNext()) { val e = i.next(); if (now - e.value.second > TOGETHER_MS) i.remove() else if (e.value.first == group) { keep(e.key); i.remove() } }
    }
    @Synchronized fun withGroup(key: String, group: String) {
        val now = SystemClock.uptimeMillis()
        if (now - (sweptGroups[group] ?: -TOGETHER_MS) < TOGETHER_MS) keep(key) else fallen[key] = group to now
    }
    private fun keep(key: String) { val o = live[key] ?: return; if (o.message) kept[key] = One(o.pkg, maxOf(o.count, kept[key]?.count ?: 0), true) }

    /** Se abrió [pkg]: lo que tuviera pendiente ya está a la vista. */
    fun opened(pkg: String) {
        val some = synchronized(this) { fallen.clear(); kept.values.removeAll { it.pkg == pkg } }
        if (some) LockNotices.service?.recount()
    }

    /** Los avisos de ahora más los limpiados. Si el mismo aviso vuelve, no se cuenta dos veces: suele traer también lo anterior. */
    @Synchronized fun join(counts: Map<String, Int>, now: Map<String, One>): Map<String, Int> {
        live = now
        if (kept.isEmpty()) return counts
        val out = HashMap(counts)
        for ((k, o) in kept) out[o.pkg] = (out[o.pkg] ?: 0) + (o.count - (now[k]?.count ?: 0)).coerceAtLeast(0)
        return out
    }
    @Synchronized fun forget() { kept.clear(); fallen.clear(); sweptGroups.clear() }
}

/** Conteos actuales y aviso al escritorio. */
object Badges {
    @Volatile var counts: Map<String, Int> = HashMap()
        private set
    var listener: Runnable? = null
    @Volatile var connected = false
    private var askedAt = 0L

    /**
     * Tras actualizar la app, EMUI no vuelve a conectar el servicio por su cuenta. Se le da un
     * momento y, si sigue suelto, se pide soltarlo y conectarlo: pedir solo la conexión no
     * hace nada mientras el sistema no lo tenga por desconectado. El permiso no cambia.
     */
    fun ensureConnected(ctx: Context) {
        LockNotices.service?.flush()
        LockMusic.retry(ctx)
        RecentsGesture.shadeChanged(ctx)
        val now = SystemClock.elapsedRealtime()
        if (connected || askedAt != 0L && now - askedAt < 10_000L || !enabled(ctx) && !LockNotices.wanted(ctx) && !Shade.wanted(ctx) && !Banners.wanted(ctx) || !hasAccess(ctx)) return
        askedAt = now
        val app = ctx.applicationContext
        Handler(Looper.getMainLooper()).postDelayed({
            if (!connected) try {
                val me = ComponentName(app, BadgeService::class.java)
                if (Build.VERSION.SDK_INT >= 34) NotificationListenerService.requestUnbind(me)
                NotificationListenerService.requestRebind(me)
            } catch (_: Throwable) { }
        }, 2500)
    }

    fun update(c: Map<String, Int>) {
        // Muchas apps reescriben su aviso sin cambiar nada (descargas, música): sin globos nuevos, el escritorio ni se entera.
        if (counts == c) return
        counts = c
        listener?.run()
    }

    fun of(pkg: String): Int = counts[pkg] ?: 0

    /** La pantalla del teléfono donde se concede el acceso: la de esta app o, si no la hay, la lista de todas. */
    fun openAccess(ctx: Context) {
        val one = android.content.Intent(Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS)
            .putExtra(Settings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME, ComponentName(ctx, BadgeService::class.java).flattenToString())
        for (i in arrayOf(one, android.content.Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))) {
            if (ctx !is android.app.Activity) i.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
            try { ctx.startActivity(i); return } catch (_: Throwable) { }
        }
    }

    fun hasAccess(ctx: Context): Boolean {
        val flat = Settings.Secure.getString(ctx.contentResolver, "enabled_notification_listeners") ?: return false
        val me = ComponentName(ctx, BadgeService::class.java).flattenToString()
        return flat.contains(me)
    }

    fun enabled(ctx: Context) = ctx.getSharedPreferences(HomeSettings.FILE, Context.MODE_PRIVATE).getBoolean("badges", true)
}
