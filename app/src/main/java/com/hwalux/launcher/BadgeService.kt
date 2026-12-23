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

    override fun onListenerConnected() { Badges.connected = true; LockNotices.service = this; reading = false; read(); LockMusic.retry(this) }
    override fun onListenerDisconnected() { Badges.connected = false; LockNotices.service = null; LockActivity.silent(null); main.removeCallbacks(later); waiting = false; counted = emptySet(); Badges.update(HashMap()) }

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
        if (!reading && sbn != null && sbn.key !in counted) {
            if (sbn.key in BarIcons.keys) { if (!gone) return } else if (gone || sbn.isOngoing && !BarIcons.shows(sbn)) return
        }
        waiting = true
        val lit = try { getSystemService(android.os.PowerManager::class.java).isInteractive } catch (_: Throwable) { true }
        main.postDelayed(later, if (lit) 120L else 1000L)
    }
    /** Al volver a mirar la pantalla: lo que estuviera esperando, ya. */
    fun flush() { if (waiting) { main.removeCallbacks(later); later.run() } }
    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        // Una llamada entrante no debe quedar escondida detrás del reloj del bloqueo.
        val n = sbn?.notification
        if (n != null && n.category == Notification.CATEGORY_CALL && n.fullScreenIntent != null) LockActivity.calling(sbn.key, n.fullScreenIntent)
        changed(sbn, false)
    }
    override fun onNotificationRemoved(sbn: StatusBarNotification?) { if (sbn != null) LockActivity.silent(sbn.key); changed(sbn, true) }

    private fun read() {
        // Una lectura a la vez: lo que cambie mientras tanto se vuelve a leer después.
        if (reading) { if (!waiting) { waiting = true; main.postDelayed(later, 120L) }; return }
        reading = true
        LockNotices.refresh { list ->
            val counts = HashMap<String, Int>(); val keys = HashSet<String>()
            val bar = list?.let { BarIcons.read(it, try { currentRanking } catch (_: Throwable) { null }) }
            for (sbn in list.orEmpty()) {
                val n = sbn.notification ?: continue
                if (sbn.isOngoing) continue
                keys.add(sbn.key)
                if ((n.flags and Notification.FLAG_GROUP_SUMMARY) != 0) continue
                val add = if (n.number > 0) n.number else 1
                counts[sbn.packageName] = (counts[sbn.packageName] ?: 0) + add
            }
            main.post { reading = false; if (list != null && Badges.connected) { counted = keys; Badges.update(counts); bar?.let { BarIcons.update(it) } } }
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
    private val SYSTEM = arrayOf("com.android.", "com.huawei.", "com.hihonor.")

    fun read(all: Array<StatusBarNotification>, ranks: NotificationListenerService.RankingMap?): Pair<Int, Set<String>> {
        val rank = NotificationListenerService.Ranking(); val groups = HashSet<String>(); val keys = HashSet<String>()
        for (n in all) {
            if (!shows(n)) continue
            if (ranks != null && ranks.getRanking(n.key, rank) && (rank.importance <= android.app.NotificationManager.IMPORTANCE_MIN || rank.isSuspended)) continue
            keys.add(n.key); groups.add(n.groupKey)
        }
        return groups.size to keys
    }
    fun update(now: Pair<Int, Set<String>>) { keys = now.second; if (now.first != count) { count = now.first; listener?.run() } }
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
        val now = SystemClock.elapsedRealtime()
        if (connected || askedAt != 0L && now - askedAt < 10_000L || !enabled(ctx) && !LockNotices.wanted(ctx) || !hasAccess(ctx)) return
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
