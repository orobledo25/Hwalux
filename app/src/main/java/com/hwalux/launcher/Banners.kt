package com.hwalux.launcher

import android.app.ActivityOptions
import android.app.KeyguardManager
import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.content.res.Configuration
import android.graphics.PixelFormat
import android.graphics.Region
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import android.service.notification.NotificationListenerService.Ranking
import android.service.notification.StatusBarNotification
import android.view.Gravity
import android.view.WindowManager
import android.view.WindowManager.LayoutParams

/** Solo en el hilo principal. La ventana existe únicamente durante el aviso, nunca en reposo. */
internal object Banners {
    private const val KEY = "heads_up_notifications_enabled"
    // Fuera de los ajustes exportables: una copia de otro teléfono no autoriza cambiar este.
    private fun control(c: Context): BannerSwitch {
        val p = c.getSharedPreferences("hwalux_banners", Context.MODE_PRIVATE)
        return BannerSwitch({ p.getString("state", null) }, { p.edit().putString("state", it).commit() },
            { Settings.Global.getString(c.contentResolver, KEY) },
            { try { Settings.Global.putString(c.contentResolver, KEY, it) } catch (_: SecurityException) { false } })
    }

    fun wanted(c: Context) = control(c).wanted
    fun pending(c: Context) = control(c).pending
    private fun ready(c: Context) = RecentsGesture.available && Badges.connected && StatusIcons.canWrite(c) && Safety.isHome(c)

    fun set(c: Context, on: Boolean): Boolean {
        if (!on) hide()
        val s = control(c)
        return try { if (on) ready(c) && s.enable() else s.disable() } catch (_: RuntimeException) { false }
    }

    /** Al pausar Accesibilidad o perder el lector se devuelve el ajuste mientras falta cualquiera de los dos. */
    fun sync(c: Context, leaving: Boolean = false) {
        val s = control(c)
        try {
            if (s.pending) s.disable()
            else if (s.wanted) {
                if (leaving || !ready(c)) { hide(); s.disable(pause = true) }
                else s.enable()
            }
        } catch (_: RuntimeException) { hide() }
    }

    private var current: GlassBanner? = null
    private var next: String? = null
    private var turn = 0

    fun hide(key: String? = null) {
        if (key == null || key == next) { next = null; turn++ }
        val v = current ?: return
        if (key != null && key != v.notice.key) return
        current = null
        try { v.context.getSystemService(WindowManager::class.java).removeViewImmediate(v) } catch (_: RuntimeException) { }
    }

    private fun safe(s: RecentsGesture) = !LockActivity.present && !LockNotices.shading && !s.bannerBusy &&
        s.resources.configuration.orientation == Configuration.ORIENTATION_PORTRAIT &&
        s.getSystemService(PowerManager::class.java).isInteractive &&
        !s.getSystemService(KeyguardManager::class.java).isKeyguardLocked &&
        s.getSystemService(NotificationManager::class.java).currentInterruptionFilter == NotificationManager.INTERRUPTION_FILTER_ALL

    // No convertir en interrupciones los resúmenes, la música, los progresos ni las actualizaciones silenciosas.
    private fun eligible(s: BadgeService, n: StatusBarNotification): Boolean {
        val x = n.notification ?: return false
        if (n.packageName == s.packageName || n.isOngoing || !n.isClearable || x.fullScreenIntent != null ||
            x.category == Notification.CATEGORY_CALL || x.category == Notification.CATEGORY_ALARM ||
            x.category == Notification.CATEGORY_TRANSPORT || x.extras?.containsKey(Notification.EXTRA_MEDIA_SESSION) == true ||
            x.flags and Notification.FLAG_GROUP_SUMMARY != 0 || x.visibility == Notification.VISIBILITY_SECRET ||
            n.isGroup && x.groupAlertBehavior == Notification.GROUP_ALERT_SUMMARY) return false
        val r = Ranking()
        return s.currentRanking?.getRanking(n.key, r) == true && r.importance >= NotificationManager.IMPORTANCE_HIGH &&
            !r.isSuspended && r.matchesInterruptionFilter() &&
            r.suppressedVisualEffects and NotificationManager.Policy.SUPPRESSED_EFFECT_PEEK == 0
    }

    fun posted(service: BadgeService, n: StatusBarNotification) {
        val s = RecentsGesture.bannerHost ?: return
        try {
            val switch = control(service)
            if (!switch.active) return
            if (!eligible(service, n) || !safe(s) || !switch.check()) { hide(n.key); return }
            if (n.notification.flags and Notification.FLAG_ONLY_ALERT_ONCE != 0 &&
                (n.key in BarIcons.keys || n.key == next || n.key == current?.notice?.key)) return
            val ticket = ++turn
            next = n.key
            // Si se quitó el aviso o se apagó la pantalla mientras se buscaba el icono, la respuesta ya no vale.
            LockNotices.banner(service, n) { a ->
                if (turn != ticket) return@banner
                next = null
                if (a == null || RecentsGesture.bannerHost !== s || !safe(s) || !switch.active) return@banner
                val old = current?.notice
                if (old?.key == a.key && old.title == a.title && old.text == a.text) return@banner
                show(s, a)
            }
        } catch (_: RuntimeException) { hide(n.key) }
    }

    private fun show(s: RecentsGesture, a: LockAlert) {
        hide()
        try {
            val wm = s.getSystemService(WindowManager::class.java)
            val v = GlassBanner(s, a, { if (current === it) hide(it.notice.key) }, { open(s, it) })
            val flags = LayoutParams.FLAG_NOT_FOCUSABLE or LayoutParams.FLAG_NOT_TOUCH_MODAL or
                LayoutParams.FLAG_LAYOUT_IN_SCREEN or LayoutParams.FLAG_HARDWARE_ACCELERATED or LayoutParams.FLAG_SECURE
            val p = LayoutParams(LayoutParams.MATCH_PARENT, v.high, LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                flags, PixelFormat.TRANSLUCENT).apply {
                gravity = Gravity.TOP
                fitInsetsTypes = 0
                layoutInDisplayCutoutMode = LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
                setTitle("Hwalux banner")
            }
            wm.addView(v, p)
            current = v
            // La franja sigue recibiendo el gesto del panel y la cápsula sigue recibiendo sus toques.
            v.post {
                if (current === v) {
                    val gap = v.margin.toInt()
                    try { v.rootSurfaceControl?.setTouchableRegion(Region(gap, v.edge.toInt(), v.width - gap, v.end.toInt())) }
                    catch (_: RuntimeException) { }
                }
            }
        } catch (_: RuntimeException) {
            // Si el teléfono rechaza la ventana, no dejarlo sin banners.
            set(s, false)
        }
    }

    private fun open(s: RecentsGesture, a: LockAlert) {
        val go = a.open ?: return
        if (current?.notice !== a || !safe(s)) return
        try {
            val o = ActivityOptions.makeBasic()
            if (Build.VERSION.SDK_INT >= 34) o.setPendingIntentBackgroundActivityStartMode(ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED)
            go.send(s, 0, null, null, null, null, o.toBundle())
            LockNotices.opened(a)
        } catch (_: Exception) { }
    }
}
