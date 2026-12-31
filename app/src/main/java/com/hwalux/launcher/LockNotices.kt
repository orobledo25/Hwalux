package com.hwalux.launcher

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.telecom.TelecomManager
import android.text.TextPaint
import android.text.TextUtils
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.min

/**
 * Lo que un aviso trae además de su renglón, para desplegarlo en el panel: sus mensajes (quién y qué; quién vacío si habla la otra
 * persona de un chat de dos), sus botones y, si se puede contestar desde aquí, con cuál. [face]: la foto de quien escribe.
 */
class More(val lines: List<Pair<String, String>>, val acts: List<Notification.Action>, val reply: Notification.Action?, val face: Drawable?, val canReply: Boolean = reply != null) {
    internal var sheet: android.text.StaticLayout? = null
}

/** Los avisos de una app en el bloqueo: se enseña el último. [items]: cada uno por separado, si se pueden leer. */
class LockAlert(val key: String, val pkg: String, val app: String, val icon: Drawable?, val title: String, val text: String, val time: Long, val count: Int,
             val open: PendingIntent?, val openKey: String?, val clear: List<String>, val items: List<LockAlert> = emptyList(), val more: More? = null,
             val tick: Ticking? = null) {
    /** Lo ya medido para dibujarla: los textos recortados y «hace cuánto», que solo cambia cada minuto. */
    internal val fit = TextFit(3)
    private var agoMin = -1L
    private var agoText = ""
    internal var agoWide = 0f
        private set
    internal fun ago(p: Paint): String {
        val m = (System.currentTimeMillis() - time) / 60000L
        if (m != agoMin) {
            agoMin = m
            agoText = when { m < 1 -> L("ahora", "now"); m < 60 -> "$m min"; m < 1440 -> "${m / 60} h"; else -> "${m / 1440} d" }
            agoWide = p.measureText(agoText)
        }
        return agoText
    }
    /** El mismo grupo sin [gone], mientras el sistema manda la lista nueva. */
    fun without(gone: LockAlert): LockAlert? {
        val left = items.filter { it.key != gone.key }; val n = left.firstOrNull() ?: return null
        return LockAlert(key, pkg, app, icon, n.title, n.text, n.time, left.size, n.open, n.openKey, left.flatMap { it.clear }, if (left.size > 1) left else emptyList(), if (left.size > 1) null else n.more, n.tick)
    }
}

/**
 * Avisos para el reloj del bloqueo, agrupados por app. Solo se preparan con esa pantalla encendida y solo en memoria.
 * Se respeta lo que el teléfono tenga puesto: si oculta el contenido en el bloqueo, aquí ni se lee.
 */
object LockNotices {
    @Volatile var list: List<LockAlert> = emptyList()
        private set
    var listener: Runnable? = null
    var service: BadgeService? = null
    /**
     * Lo que enseña el panel de avisos: con su contenido y también los fijos. Va aparte de [list], que respeta lo que el teléfono oculte en
     * el bloqueo, para que nunca se mezclen. Solo existe mientras el panel está abierto: [open] y [shut].
     */
    @Volatile var shade: List<LockAlert> = emptyList()
        private set
    var shadeListener: Runnable? = null
    @Volatile var shading = false
        private set
    fun open() { if (!shading) { Banners.hide(); shading = true; refresh() } }
    fun shut() { shading = false; shade = emptyList(); shadeSeen = null; shadeListener = null }
    private val work = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private val icons = HashMap<String, Drawable?>()

    /** Un solo aviso, en el mismo hilo que el panel para compartir su caché de iconos. */
    internal fun banner(ctx: Context, n: StatusBarNotification, ready: (LockAlert?) -> Unit) {
        work.execute {
            val a = try {
                val x = n.notification
                val pkg = n.packageName
                val pm = ctx.packageManager
                val app = try { pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString() } catch (_: Exception) { pkg }
                val icon = icons.getOrPut(pkg) { try { pm.getApplicationIcon(pkg) } catch (_: Exception) { null } }
                fun line(key: String) = x.extras?.getCharSequence(key)?.take(300)?.toString()?.trim().orEmpty()
                LockAlert(n.key, pkg, app, icon, line(Notification.EXTRA_TITLE).ifEmpty { app },
                    line(Notification.EXTRA_TEXT).ifEmpty { L("Nuevo aviso", "New notification") }, n.postTime, 1,
                    x.contentIntent, n.key.takeIf { x.flags and Notification.FLAG_AUTO_CANCEL != 0 }, emptyList())
            } catch (_: Exception) { null }
            main.post { ready(a) }
        }
    }

    /**
     * En Huawei las llamadas las avisa la app de Contactos, que es también la del teléfono: con su icono parecían de un contacto.
     * Los avisos de llamada llevan el icono y el nombre de «Teléfono», los de su marcador.
     */
    private var phone: Pair<String, Drawable>? = null
    private fun phoneFace(ctx: Context): Pair<String, Drawable>? = phone ?: try {
        val pm = ctx.packageManager
        val dial = Intent(Intent.ACTION_DIAL, Uri.parse("tel:"))
        val by = ctx.getSystemService(TelecomManager::class.java)?.defaultDialerPackage
        val act = (by?.let { pm.resolveActivity(Intent(dial).setPackage(it), 0) } ?: pm.resolveActivity(dial, 0))?.activityInfo
        act?.let { it.loadLabel(pm).toString() to it.loadIcon(pm) }?.also { phone = it }
    } catch (_: Throwable) { null }
    /** Una llamada del teléfono, entrante o perdida. Las de otras apps (WhatsApp) conservan su icono. */
    private fun isCall(ctx: Context, n: StatusBarNotification): Boolean {
        if (n.packageName !in PHONE && n.packageName != ctx.getSystemService(TelecomManager::class.java)?.defaultDialerPackage) return false
        val x = n.notification
        if (x.category == Notification.CATEGORY_CALL || x.category == Notification.CATEGORY_MISSED_CALL) return true
        val id = x.channelId?.lowercase()?.filter { it.isLetter() } ?: return false
        return "missedcall" in id || "incomingcall" in id
    }
    private val PHONE = setOf("com.huawei.contacts", "com.android.contacts", "com.android.incallui", "com.android.phone", "com.android.server.telecom")

    /**
     * El aviso de una llamada en curso. No todas lo dicen: el de Meet no lleva categoría, y solo se le reconoce por ser fijo y por el
     * nombre de su canal.
     */
    fun isOngoingCall(n: Notification): Boolean {
        if (n.category == Notification.CATEGORY_CALL || n.extras?.getString(Notification.EXTRA_TEMPLATE)?.endsWith("CallStyle") == true) return true
        if (n.flags and Notification.FLAG_ONGOING_EVENT == 0) return false
        val id = n.channelId?.lowercase() ?: return false
        return "call" in id || "voip" in id || "conference" in id || "meeting" in id
    }
    /** Las apps con una llamada en curso, según sus avisos. */
    fun callers(): Set<String> = try {
        service?.activeNotifications?.filter { it.notification?.let(::isOngoingCall) == true }?.mapTo(HashSet()) { it.packageName } ?: emptySet()
    } catch (_: Throwable) { emptySet() }

    /** La lleva el teléfono y no una app de internet. */
    fun byPhone(pkg: String) = pkg in PHONE || try { pkg == service?.getSystemService(TelecomManager::class.java)?.defaultDialerPackage } catch (_: Throwable) { false }
    /** Adónde lleva la marca que Android pone en la barra por una llamada de internet. Solo la llevan los avisos con su forma de llamada. */
    fun callBack(): android.app.PendingIntent? = try {
        service?.activeNotifications?.firstOrNull { val n = it.notification; n != null && it.isOngoing && n.contentIntent != null && !byPhone(it.packageName) &&
            (n.category == Notification.CATEGORY_CALL || n.extras?.getString(Notification.EXTRA_TEMPLATE)?.endsWith("CallStyle") == true) }?.notification?.contentIntent
    } catch (_: Throwable) { null }

    /** Hay una alarma o una llamada pidiendo la pantalla entera. */
    fun urgent(): Boolean = try {
        service?.activeNotifications?.any { val n = it.notification; n?.fullScreenIntent != null && (n.category == Notification.CATEGORY_ALARM || n.category == Notification.CATEGORY_CALL) } ?: false
    } catch (_: Throwable) { false }

    fun wanted(ctx: Context) = LockActivity.wanted(ctx) && ctx.getSharedPreferences(HomeSettings.FILE, Context.MODE_PRIVATE).getBoolean("lock_notices", true)

    private fun setting(ctx: Context, key: String, other: Int) = try { Settings.Secure.getInt(ctx.contentResolver, key, other) } catch (_: Throwable) { other }

    /** Lee los avisos del sistema fuera del hilo principal. [also]: quien más los necesite (los globos), para no leerlos dos veces. */
    fun refresh(also: ((Array<StatusBarNotification>?) -> Unit)? = null) {
        val s = service ?: run { also?.invoke(null); return }
        work.execute {
            // Si se quita algo mientras se lee, lo leído ya no vale: traía de vuelta lo que se acababa de quitar.
            val turn = turns
            val now = (try { s.activeNotifications } catch (_: Throwable) { null })
            also?.invoke(now)
            if (!wanted(s)) { if (list.isNotEmpty()) publish(emptyList()) }
            else if (now != null) {
                val ranks = try { s.currentRanking } catch (_: Throwable) { null }
                publish(try { build(s, unwiped(now), ranks, false) } catch (_: Throwable) { emptyList() }, turn)
            }
            if (shading && now != null) {
                val ranks = try { s.currentRanking } catch (_: Throwable) { null }
                val l = try { build(s, unwiped(now), ranks, true) } catch (_: Throwable) { emptyList() }; val seen = look(l)
                main.post { if (turn != turns) refresh() else if (shading) { shade = l; if (seen != shadeSeen) { shadeSeen = seen; shadeListener?.run() } } }
            }
        }
    }

    /** Lo que se ve de la última lista avisada: si la nueva se ve igual, se cambia en silencio y el reloj no se despierta. */
    private var shown: Any? = null
    private var shadeSeen: Any? = null
    private fun look(l: List<LockAlert>): Any = l.map { a ->
        listOf(a.key, a.app, a.title, a.text, a.time, a.count, a.icon != null, a.items.map { listOf(it.key, it.title, it.text, it.time, it.more?.lines, it.more?.canReply, it.tick?.mark, it.more?.acts?.map { b -> "${b.title}" }) }, a.more?.lines, a.more?.canReply, a.tick?.mark, a.more?.acts?.map { b -> "${b.title}" })
    }
    private fun publish(l: List<LockAlert>, turn: Int = turns) {
        val seen = look(l)
        // La lista nueva entra siempre (trae los PendingIntent al día); solo se avisa si algo de lo que se ve cambió.
        main.post { if (turn != turns) refresh() else { list = l; if (seen != shown) { shown = seen; listener?.run() } } }
    }

    private fun build(ctx: Context, all: Array<StatusBarNotification>, ranks: NotificationListenerService.RankingMap?, panel: Boolean): List<LockAlert> {
        if (!panel && setting(ctx, "lock_screen_show_notifications", 1) == 0) return emptyList()
        val open = panel || setting(ctx, "lock_screen_allow_private_notifications", 0) == 1
        val rank = NotificationListenerService.Ranking()
        val groups = LinkedHashMap<String, ArrayList<Pair<StatusBarNotification, Boolean>>>()
        val whole = if (panel) all.filter { it.notification?.let { x -> x.flags and Notification.FLAG_GROUP_SUMMARY == 0 } == true }.mapTo(HashSet()) { it.groupKey } else emptySet<String>()
        // Dentro de cada app, los fijos (USB, descargas, apps en marcha) van detrás: así un mensaje no queda tapado por el aviso de una copia.
        for (n in if (panel) all.sortedWith(compareByDescending<StatusBarNotification> { it.isClearable }.thenByDescending { it.postTime }) else all.sortedByDescending { it.postTime }) {
            val x = n.notification ?: continue
            // El resumen de un grupo sobra si sus avisos están; algunas apps solo mandan el resumen, y entonces es lo que hay que enseñar.
            if (x.flags and Notification.FLAG_GROUP_SUMMARY != 0 && !(panel && n.groupKey !in whole)) continue
            if (!panel && n.isOngoing || n.packageName == ctx.packageName) continue
            // La música tiene su propia tarjeta. EMUI pone además un aviso suyo con lo mismo que suena, sin decir que es de música.
            if (n.packageName == "com.huawei.mediacontroller") continue
            if (x.category == Notification.CATEGORY_TRANSPORT || x.extras?.containsKey(Notification.EXTRA_MEDIA_SESSION) == true) continue
            var sees = x.visibility
            if (ranks != null && ranks.getRanking(n.key, rank)) {
                if (rank.importance <= (if (panel) NotificationManager.IMPORTANCE_NONE else NotificationManager.IMPORTANCE_MIN) || rank.isSuspended) continue
                val channel = rank.channel?.lockscreenVisibility ?: NO_OVERRIDE
                if (channel != NO_OVERRIDE) sees = minOf(sees, channel)
            }
            if (!panel && sees == Notification.VISIBILITY_SECRET) continue
            groups.getOrPut(n.packageName) { ArrayList() }.add(n to (open || sees == Notification.VISIBILITY_PUBLIC))
        }
        val pm = ctx.packageManager
        val out = groups.map { (pkg, l) ->
            val name = try { pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString() } catch (_: Throwable) { pkg }
            val icon = icons.getOrPut(pkg) { try { pm.getApplicationIcon(pkg) } catch (_: Throwable) { null } }
            val many = if (l.size == 1) L("1 aviso nuevo", "1 new notification") else L("${l.size} avisos nuevos", "${l.size} new notifications")
            fun one(p: Pair<StatusBarNotification, Boolean>, key: String, count: Int, clear: List<String>, items: List<LockAlert>): LockAlert {
                val (n, reads) = p; val x = n.notification
                val face = if (isCall(ctx, n)) phoneFace(ctx) else null
                val name = face?.first ?: name; val icon = face?.second ?: icon
                val title = if (reads) x.extras?.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim().orEmpty() else ""
                val text = if (reads) x.extras?.getCharSequence(Notification.EXTRA_TEXT)?.toString()?.trim().orEmpty() else ""
                val tick = if (panel && reads) Ticking.of(n) else null
                return LockAlert(key, pkg, name, icon, (if (tick != null) Ticking.name(title) else title.ifEmpty { name }), text.ifEmpty { if (count == l.size) many else L("1 aviso nuevo", "1 new notification") }, n.postTime, count, x.contentIntent,
                    n.key.takeIf { x.flags and Notification.FLAG_AUTO_CANCEL != 0 }, clear, items, if (panel && reads && items.isEmpty()) more(ctx, n) else null, tick)
            }
            // Con el contenido oculto, desplegarlos solo repetiría el nombre de la app.
            val items = if (l.size > 1 && l.any { it.second }) l.map { one(it, it.first.key, 1, if (it.first.isClearable) listOf(it.first.key) else emptyList(), emptyList()) } else emptyList()
            one(l[0], pkg, l.size, l.filter { it.first.isClearable }.map { it.first.key }, items)
        }
        if (!panel) return out
        // Las apps que solo tienen avisos fijos, arriba. Entre ellas no manda la hora: una descarga avisa a cada momento y bailarían de sitio.
        val (fixed, free) = out.partition { it.clear.isEmpty() }
        return fixed.sortedWith(compareByDescending<LockAlert> { it.tick != null }.thenBy { it.pkg == "android" }.thenBy { it.pkg }) + free
    }

    private val faces = object : LinkedHashMap<String, Drawable?>(16, 0.75f, true) { override fun removeEldestEntry(e: MutableMap.MutableEntry<String, Drawable?>?) = size > 40 }

    /** Lo que hay para desplegar en ese aviso. */
    private fun more(ctx: Context, n: StatusBarNotification): More? {
        val x = n.notification; val e = x.extras ?: return null
        fun tidy(t: CharSequence?) = t?.toString()?.trim().orEmpty()
        val lines = ArrayList<Pair<String, String>>()
        @Suppress("DEPRECATION") val said = try { e.getParcelableArray(Notification.EXTRA_MESSAGES)?.let { Notification.MessagingStyle.Message.getMessagesFromBundleArray(it) } } catch (_: Throwable) { null }.orEmpty()
        val many = e.getBoolean(Notification.EXTRA_IS_GROUP_CONVERSATION)
        for (m in said.takeLast(8)) {
            val who = m.senderPerson?.name?.toString()
            val t = tidy(m.text).ifEmpty { if (m.dataMimeType?.startsWith("image/") == true) L("Imagen", "Image") else "" }
            if (t.isNotEmpty()) lines.add((if (who == null) L("Tú", "You") else if (many) who else "") to t)
        }
        if (lines.isEmpty()) e.getCharSequenceArray(Notification.EXTRA_TEXT_LINES)?.takeLast(8)?.forEach { t -> tidy(t).takeIf { it.isNotEmpty() }?.let { lines.add("" to it) } }
        if (lines.isEmpty()) tidy(e.getCharSequence(Notification.EXTRA_BIG_TEXT) ?: e.getCharSequence(Notification.EXTRA_TEXT)).takeIf { it.isNotEmpty() }?.let { lines.add("" to it.take(1200)) }
        val acts = x.actions.orEmpty().filter { it.actionIntent != null && !it.title.isNullOrBlank() && !it.isContextual }
        val reply = acts.firstOrNull { a -> a.remoteInputs?.any { it.allowFreeFormInput } == true }
        val face = if (said.isEmpty()) null else faces.getOrPut(n.key + n.postTime) { try { x.getLargeIcon()?.loadDrawable(ctx) } catch (_: Throwable) { null } }
        return if (lines.isEmpty() && acts.isEmpty()) null else More(lines, acts.filter { it !== reply && it.remoteInputs.isNullOrEmpty() }.take(if (reply != null) 2 else 3), reply, face)
    }

    /** Manda [text] como respuesta a [n]. Devuelve si la app la recibió. */
    fun answer(ctx: Context, n: LockAlert, text: String): Boolean {
        val a = n.more?.reply ?: return false; val inputs = a.remoteInputs ?: return false
        return try {
            val into = Intent().addFlags(Intent.FLAG_RECEIVER_FOREGROUND)
            val said = android.os.Bundle().apply { for (r in inputs) if (r.allowFreeFormInput) putCharSequence(r.resultKey, text) }
            android.app.RemoteInput.addResultsToIntent(inputs, into, said)
            android.app.RemoteInput.setResultsSource(into, android.app.RemoteInput.SOURCE_FREE_FORM_INPUT)
            a.actionIntent.send(ctx, 0, into); true
        } catch (_: Throwable) { false }
    }
    /** La misma lista con lo que se acaba de contestar, mientras la app manda su aviso al día. */
    fun echoed(all: List<LockAlert>, key: String, text: String): List<LockAlert> = all.map { g ->
        fun plus(a: LockAlert) = LockAlert(a.key, a.pkg, a.app, a.icon, a.title, L("Tú: ", "You: ") + text, a.time, a.count, a.open, a.openKey, a.clear, a.items,
            a.more?.let { More((it.lines + (L("Tú", "You") to text)).takeLast(8), it.acts, it.reply, it.face, it.canReply) }, a.tick)
        if (g.items.isEmpty()) { if (g.key == key) plus(g) else g }
        else if (g.items.none { it.key == key }) g
        else LockAlert(g.key, g.pkg, g.app, g.icon, g.title, g.text, g.time, g.count, g.open, g.openKey, g.clear, g.items.map { if (it.key == key) plus(it) else it }, null, g.tick)
    }
    fun echo(key: String, text: String) { shade = echoed(shade, key, text) }

    /** Para la muestra del editor: nada de nadie. */
    fun sample(ctx: Context, chat: Boolean = false): List<LockAlert> {
        val now = System.currentTimeMillis(); val icon = try { ctx.packageManager.getApplicationIcon(ctx.packageName) } catch (_: Throwable) { null }
        fun one(title: String, text: String, ago: Int, vararg more: String): LockAlert {
            val parts = if (more.isEmpty()) emptyList() else (listOf(text) + more).mapIndexed { i, t -> LockAlert("$title/$i", "", title, icon, "$title ${i + 1}", t, now - (ago + 7 * i) * 60000L, 1, null, null, listOf("$i"), more = if (chat) More(listOf("" to t, "" to L("¿Nos vemos a las seis en el sitio de siempre?", "Shall we meet at six in the usual place?")), emptyList(), null, null, true) else null) }
            return LockAlert(title, "", title, icon, title, text, now - ago * 60000L, 1 + more.size, null, null, listOf(title), parts, if (chat && more.isEmpty()) More(listOf("" to text, "" to L("Un segundo mensaje, para ver cómo se despliega", "A second message, to see how it unfolds"), L("Tú", "You") to L("Una respuesta tuya", "A reply of yours")), emptyList(), null, null, true) else null)
        }
        return listOf(one(L("Mensaje de ejemplo", "Sample message"), L("Así se ven los avisos debajo del reloj", "This is how notifications look under the clock"), 0), one(L("Correo", "Mail"), L("Desliza hacia abajo para verlos todos", "Swipe down to see them all"), 12, L("Toca el grupo para desplegarlo", "Tap the group to expand it"), L("Y otra vez para recogerlo", "And again to collapse it")),
            one(L("Recordatorio", "Reminder"), L("Toca un aviso para desbloquear y abrirlo", "Tap a notification to unlock and open it"), 95, L("Deslízalo a un lado para quitarlo", "Swipe it aside to dismiss it")), one(L("Calendario", "Calendar"), L("Un evento de ejemplo", "A sample event"), 130), one(L("Descargas", "Downloads"), L("Archivo de ejemplo listo", "Sample file ready"), 180), one(L("Notas", "Notes"), L("Una nota de ejemplo", "A sample note"), 260, L("Otra nota de ejemplo", "Another sample note")))
    }

    /** La lista sin esos avisos, sueltos o dentro de su grupo. */
    fun without(all: List<LockAlert>, gone: List<LockAlert>): List<LockAlert> = all.mapNotNull { g ->
        if (gone.any { it.key == g.key }) null else gone.filter { n -> g.items.any { it.key == n.key } }.fold(g as LockAlert?) { a, n -> a?.without(n) } }

    fun dismiss(gone: List<LockAlert>) {
        list = without(list, gone); shade = without(shade, gone)
        val keys = gone.flatMap { it.clear }; if (keys.isEmpty()) return
        turns++
        val at = System.currentTimeMillis()
        synchronized(wiped) { for (k in keys) wiped[k] = Wiped(at) }
        work.execute { wipe(keys, at) }
        main.postDelayed({ refresh() }, WIPED_MS + 100L)
    }

    /** Lo que la persona quitó hace nada: cuándo, y qué decía. */
    private class Wiped(val at: Long, val whenAt: Long = -1L, val words: String? = null) { var again = false }
    private val wiped = HashMap<String, Wiped>()
    /** Cuántas veces se ha quitado algo. */
    @Volatile private var turns = 0
    private const val WIPED_MS = 3000L
    private fun words(n: Notification) = "${n.extras?.getCharSequence(Notification.EXTRA_TITLE)}\n${n.extras?.getCharSequence(Notification.EXTRA_TEXT)}"

    /**
     * Quita esos avisos de una vez y, si con ellos se acaba un grupo, también su resumen. De uno en uno, la app volvía a poner los que
     * quedaban al ver caer el primero; y el resumen, sin sus avisos, salía como uno nuevo.
     */
    private fun wipe(keys: List<String>, at: Long) {
        val s = service ?: return; val go = LinkedHashSet<String>()
        try {
            val all = s.activeNotifications.orEmpty(); val mine = keys.toHashSet()
            val groups = all.filter { it.key in mine }.mapTo(HashSet()) { it.groupKey }
            for (n in all) {
                val x = n.notification ?: continue
                if (x.flags and Notification.FLAG_GROUP_SUMMARY != 0 && n.groupKey in groups && n.isClearable &&
                    all.none { it.groupKey == n.groupKey && it.key !in mine && it.key != n.key && (it.notification?.flags ?: 0) and Notification.FLAG_GROUP_SUMMARY == 0 }) go.add(n.key)
            }
            synchronized(wiped) { for (n in all) if (n.key in mine || n.key in go) wiped[n.key] = Wiped(at, n.notification.`when`, words(n.notification)) }
        } catch (_: Throwable) { }
        go.addAll(keys)
        try { s.cancelNotifications(go.toTypedArray()) } catch (_: Throwable) { }; android.util.Log.i("Hwalux", "avisos: quito ${keys.size} y ${go.size - keys.size} resumen(es)")
    }

    /** Sin lo recién quitado, que el sistema aún puede tener. Si la app vuelve a poner lo mismo, se quita otra vez; si dice algo nuevo, se enseña. */
    private fun unwiped(all: Array<StatusBarNotification>): Array<StatusBarNotification> = synchronized(wiped) {
        val now = System.currentTimeMillis()
        wiped.values.removeAll { now - it.at > WIPED_MS }
        if (wiped.isEmpty()) return all
        val back = ArrayList<String>()
        val left = all.filter { n ->
            val w = wiped[n.key] ?: return@filter true
            val x = n.notification
            if (n.postTime <= w.at) false
            else if (w.words != null && x != null && x.`when` <= w.whenAt && words(x) == w.words) { if (!w.again) { w.again = true; back.add(n.key) }; false }
            else true
        }
        if (back.isNotEmpty()) android.util.Log.i("Hwalux", "avisos: la app volvió a poner ${back.size}")
        if (back.isNotEmpty()) try { service?.cancelNotifications(back.toTypedArray()) } catch (_: Throwable) { }
        left.toTypedArray()
    }
    /** Al abrirlo desde aquí, como hace el sistema, se retira el que lo pide. */
    fun opened(n: LockAlert) { n.openKey?.let { try { service?.cancelNotification(it) } catch (_: Throwable) { } } }

    private const val NO_OVERRIDE = NotificationListenerService.Ranking.VISIBILITY_NO_OVERRIDE
}

/**
 * Las tarjetas de cristal debajo del reloj: las dibuja y sabe cuál se toca. Sirve para las pocas que caben de entrada y
 * para la lista completa: cada tarjeta viaja de un sitio al otro, y un grupo se despliega desde la suya.
 */
/**
 * Textos recortados con «…» que se recuerdan mientras no cambien el texto, el tamaño de letra ni el sitio: recortar mide
 * letra a letra y antes se hacía en cada cuadro. Guarda [n] a la vez; el que más tiempo lleva deja su hueco.
 */
internal class TextFit(n: Int) {
    private val src = arrayOfNulls<String>(n)
    private val size = FloatArray(n)
    private val room = FloatArray(n)
    private val out = arrayOfNulls<String>(n)
    private var next = 0
    fun get(s: String, p: TextPaint, w: Float): String {
        for (i in src.indices) if (src[i] === s && size[i] == p.textSize && room[i] == w) return out[i]!!
        val r = TextUtils.ellipsize(s.replace('\n', ' '), p, w, TextUtils.TruncateAt.END).toString()
        val i = next; next = (next + 1) % src.size
        src[i] = s; size[i] = p.textSize; room[i] = w; out[i] = r
        return r
    }
}

internal class NoticeCards(private val d: Float, private val dark: Boolean, private val drop: (List<LockAlert>) -> Unit, private val panel: Boolean = false, private val redraw: () -> Unit) {
    /** Cuánto se aparta de su sitio lo que está a esa altura mientras se jala el panel; null con todo quieto. */
    var hang: ((Float) -> Float)? = null
    // ---- Solo en el panel de avisos: los botones que asoman al deslizar un poco. El remolino de «Borrar todo» es de los dos ----
    /** La tarjeta que enseña sus botones, y cuánto se ha apartado. */
    private var bareKey: String? = null
    private var bare = 0f
    private val baring = Spring { v -> bare = v; redraw() }
    private var grip = 0f
    private val gear = RectF(); private val bin = RectF()
    private val lines = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 1.7f * d; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
    private var whirl: Whirl? = null
    private var loose = false
    private var paper: Shader? = null
    /** Terminó «Borrar todo». */
    var swept: (() -> Unit)? = null
    private fun room(n: LockAlert) = (if (n.clear.isEmpty()) 58f else 112f) * d

    private val ink = if (dark) Color.WHITE else 0xFF141A2E.toInt()
    private val pane = CardGlass(d, dark, panel).also { if (panel) it.warm() }
    private fun text(size: Float, weight: Int, alpha: Int) = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { textSize = size * d; color = ink; this.alpha = alpha; typeface = Typeface.create(Typeface.DEFAULT, weight, false) }
    private val title = text(15f, 600, 255)
    private val body = text(13.5f, 400, 190)
    private val small = text(12f, 400, 150)
    /** El tiempo de un temporizador: cifras de ancho fijo, para que no baile al correr. */
    private val count = text(18f, 600, 255).apply { fontFeatureSettings = "tnum" }
    private val run = text(13f, 600, 215).apply { fontFeatureSettings = "tnum" }
    private var beat = Long.MAX_VALUE
    /** Lo que falta para que cambie algún tiempo de los que se ven; 0 si no hay ninguno. */
    fun ticks(): Long = if (beat == Long.MAX_VALUE) 0L else beat
    private val rest = text(12.5f, 400, 190).apply { color = Color.WHITE; alpha = 190; textAlign = Paint.Align.CENTER }
    private val head = text(14f, 600, 255).apply { color = Color.WHITE; setShadowLayer(4f * d, 0f, 0.5f * d, 0x2E000000) }
    /** Lo que va sobre el fondo y no sobre una tarjeta, en tinta oscura: solo con un fondo muy claro. */
    var inked = false
        set(v) { if (v == field) return; field = v; head.color = over; rest.color = over; if (v) head.setShadowLayer(3f * d, 0f, 0f, 0x73FFFFFF) else head.setShadowLayer(4f * d, 0f, 0.5f * d, 0x2E000000) }
    private val over get() = if (inked) 0xFF1B1F2E.toInt() else Color.WHITE
    private val thick = head.typeface; private val thin = Typeface.create(Typeface.DEFAULT, 400, false)
    private val pill = text(13f, 600, 235)
    private val lip = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = if (dark) 0x2EFFFFFF else 0x59FFFFFF }
    private val arrow = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = ink; alpha = 150; style = Paint.Style.STROKE; strokeWidth = 1.6f * d; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
    private val box = RectF()
    private val round = android.graphics.Path()

    /** Un sitio de la columna: una tarjeta o el nombre de un grupo desplegado. [y] va hacia [goal] y [a] hacia 1, o hacia 0 si ya no está. */
    private class Slot(val key: String, var n: LockAlert, val isHead: Boolean) { var y = 0f; var a = 0f; var goal = 0f; var here = false; var order = 0; var h = 0f; var tall = 0f
        /** Ya tuvo su hueco. Una recién llegada espera a que las demás se aparten. */
        var placed = false; var since = 0L }
    private val slots = LinkedHashMap<String, Slot>()
    private val spots = ArrayList<Pair<RectF, Slot>>()
    private val unfolded = HashSet<String>()
    private var last = 0L

    /** La que se arrastra de lado, y cuánto. */
    var held: LockAlert? = null
    private var slide = 0f
    private val back = Spring { v -> slide = v; redraw() }
    /** Borrando todo: segundos desde que empezó, o -1. */
    private var sweep = -1f
    private val sweeping = Timeline { t, end -> if (end) { sweep = -1f; val all = leaving; leaving = emptyList(); slots.values.removeAll { it.n.clear.isNotEmpty() }; drop(all) } else sweep = t; redraw() }
    private var leaving: List<LockAlert> = emptyList()
    private val wipe = RectF()

    /** Lo que sueltan las tarjetas al salir lanzadas. */
    private val trails = ArrayList<Glitter>()
    private val lively: Boolean get() = android.animation.ValueAnimator.areAnimatorsEnabled()
    /** Una tarjeta lanzada fuera con el dedo. Cada una lleva su vuelo: se puede quitar otra sin esperar a que esta termine. */
    private class Thrown(val n: LockAlert) { var x = 0f; var out = false; var trail: Glitter? = null; var go: Spring? = null }
    private val thrown = ArrayList<Thrown>()
    private val frame = FrameTime()
    /** Ya salieron: su hueco sigue un instante, para que la de abajo no suba por encima del destello. */
    private val ghosts = HashSet<String>()
    /** «Borrar todo» en marcha: las tarjetas ya salieron, pero siguen en la lista hasta que acaba. */
    private var wiping = false
    /** Turno de cada tarjeta en «Borrar todo»: salen lanzadas como al quitar una sola, una tras otra y con aire entre ellas. */
    private class Turn(val key: String, val start: Long) { var done = false; var trail: Glitter? = null }
    private val turns = ArrayList<Turn>()
    private var wipeGo: List<LockAlert> = emptyList()
    /** Por si una deja de verse antes de su turno: no se queda esperando para siempre. */
    private val wipeGuard = Runnable { for (t in turns) if (!t.done) { t.done = true; ghosts.add(t.key) }; wipeEnd() }
    /** El tamaño de la vista en el último cuadro: hasta ahí llega una copia de la pantalla. */
    private var seenW = 0f
    private var seenH = 0f
    private val later = Handler(Looper.getMainLooper())

    /** Lo que mide toda la columna, en px. */
    var tall = 0f
        private set
    /** Aún hay algo de camino a su sitio. */
    var moving = false
        private set

    fun reset() { wide.clear(); taps.clear(); slots.clear(); bareKey = null; bare = 0f; baring.cancel(); whirl = null; later.removeCallbacks(freed); unfolded.clear(); held = null; slide = 0f; back.cancel(); sweeping.cancel(); sweep = -1f; last = 0L; leaving = emptyList(); trails.clear(); for (t in thrown) t.go?.cancel(); thrown.clear(); ghosts.clear(); wiping = false; turns.clear(); wipeGo = emptyList(); later.removeCallbacksAndMessages(null) }
    fun fold() { unfolded.clear() }

    /** Un botón que se acaba de soltar de la tarjeta tiembla un momento, como una gota. */
    private inner class Bead { var joined = false; var shake = 0f; val rock = Spring { v -> shake = v; redraw() } }
    private val beads = arrayOf(Bead(), Bead())
    private val shifted = RectF()
    /**
     * Ajustes y quitar, en redondo: nacen del canto de la tarjeta según se aparta, unidos a ella por un cuello que se estira y se rompe. Los
     * fijos solo tienen ajustes. Pinta también el cristal de la tarjeta, que es el mismo. [stay]: 1, o menos si la tarjeta sale lanzada.
     */
    private fun buttons(c: Canvas, n: LockAlert, w: Int, dx: Float, soft: Shader, tiltX: Float, tiltY: Float, stay: Float) {
        val cy = box.centerY(); val edge = box.right + dx; val lone = n.clear.isEmpty(); val open = (-dx / room(n)).coerceIn(0f, 1f)
        // Lo que aguanta el cuello: mucho al empezar, y nada cuando ya están en su sitio.
        val u = ((open - 0.7f) / 0.3f).coerceIn(0f, 1f); val hold = (24f - 16f * u * u * (3f - 2f * u)) * d
        for (i in 0..1) {
            val b = if (i == 0) (if (lone) gear else bin) else (if (lone) bin else gear); val e = beads[i]
            b.setEmpty()
            if (i == 1 && lone) continue
            val cx = w - (38f + 54f * i) * d; val far = cx - edge
            val q = ((far + 10f * d) / (34f * d)).coerceIn(0f, 1f); val h = 22f * d * (0.3f + 0.7f * q * q * (3f - 2f * q)) * stay
            if (far <= -10f * d || h < 2f * d) { e.joined = false; e.rock.cancel(); e.shake = 0f; continue }
            val joined = far - h < hold / 2f
            if (e.joined && !joined && lively) e.rock.start(1f, 0f, 0f, 0.4f, 0.32f, 0.02f)
            e.joined = joined
            val sx = h * (1f + 0.1f * e.shake); val sy = h * (1f - 0.1f * e.shake)
            b.set(cx - sx, cy - sy, cx + sx, cy + sy)
        }
        shifted.set(box); shifted.offset(dx, 0f)
        pane.drops(c, shifted, 22f * d, if (lone) gear else bin, if (lone) bin else gear, hold, soft, tiltX, tiltY)
        for (b in arrayOf(bin, gear)) {
            if (b.isEmpty) continue
            // El dibujo aparece cuando la gota ya tiene cuerpo fuera de la tarjeta.
            val k = ((b.centerX() - edge - 5f * d) / (19f * d)).coerceIn(0f, 1f) * stay; if (k <= 0f) continue
            lines.color = if (b === bin) (if (dark) 0xFFFF8A80.toInt() else 0xFFD93025.toInt()) else ink
            lines.alpha = (235 * k).toInt()
            c.save(); c.translate(b.centerX(), cy); c.scale(b.width() / (44f * d), b.height() / (44f * d))
            if (b === bin) {
                c.drawLine(-7f * d, -5.5f * d, 7f * d, -5.5f * d, lines); c.drawLine(-2.4f * d, -8f * d, 2.4f * d, -8f * d, lines)
                round.reset(); round.moveTo(-5.4f * d, -5.5f * d); round.lineTo(-4.4f * d, 7.6f * d); round.lineTo(4.4f * d, 7.6f * d); round.lineTo(5.4f * d, -5.5f * d); c.drawPath(round, lines)
                c.drawLine(-1.8f * d, -1.8f * d, -1.5f * d, 4f * d, lines); c.drawLine(1.8f * d, -1.8f * d, 1.5f * d, 4f * d, lines)
            } else {
                c.drawCircle(0f, 0f, 5.9f * d, lines); c.drawCircle(0f, 0f, 2.3f * d, lines); lines.strokeWidth = 3.1f * d; lines.strokeCap = Paint.Cap.BUTT
                for (o in 0 until 8) { c.drawLine(0f, -6.3f * d, 0f, -8.5f * d, lines); c.rotate(45f) }
                lines.strokeWidth = 1.7f * d; lines.strokeCap = Paint.Cap.ROUND
            }
            c.restore()
        }
    }
    /** El botón de ese punto: 1 ajustes, 2 quitar, 0 ninguno. */
    fun button(x: Float, y: Float) = if (bareKey == null || held != null) 0 else if (!gear.isEmpty && gear.contains(x, y)) 1 else if (!bin.isEmpty && bin.contains(x, y)) 2 else 0
    /** La tarjeta con los botones a la vista. */
    val bared: LockAlert? get() = bareKey?.let { k -> slots.values.firstOrNull { !it.isHead && it.n.key == k }?.n }
    fun shut() { if (bareKey != null) baring.start(bare, 0f, 0f, 0.34f, 0.9f, 0.5f) { bareKey = null; bare = 0f } }
    /** El botón de quitar: sale lanzada desde donde está. */
    fun toss(w: Int) { val n = bared ?: return; baring.cancel(); held = n; slide = bare; bareKey = null; bare = 0f; release(w, -1500f * d) }

    /** Las tarjetas que se ven, pasadas a una imagen de una vez, se hacen polvo. */
    private fun whirlAway(seen: List<Pair<RectF, Slot>>, go: List<LockAlert>): Boolean {
        // Android 13 no tiene mallas en la gráfica: ahí las tarjetas salen lanzadas, una tras otra.
        if (android.os.Build.VERSION.SDK_INT < 34) return false
        val soft = paper ?: return false
        val margin = 4f * d
        val area = RectF(0f, seen.minOf { it.first.top } - margin, seenW, min(seen.maxOf { it.first.bottom } + (LIP + 4f) * d, seenH))
        if (area.height() < 20f * d) return false
        val image = try {
            val p = android.graphics.Picture(); val c = p.beginRecording((area.width() * SHOT).toInt(), (area.height() * SHOT).toInt())
            c.scale(SHOT, SHOT); c.translate(-area.left, -area.top)
            for ((r, s) in seen) { box.set(r); if (s.isHead) heading(c, s.n) else { pane.draw(c, box, 22f * d, soft, 1f, 0f, 0f); card(c, s.n, s.n.items.size > 1 && !s.key.startsWith("i/"), s) } }
            p.endRecording()
            android.graphics.Bitmap.createBitmap(p, p.width, p.height, android.graphics.Bitmap.Config.HARDWARE)
        } catch (_: Throwable) { return false }
        try { whirl = Whirl(image, area, seen.map { RectF(it.first).apply { bottom = min(bottom, seenH) } }.filter { it.height() > 0f }, seenW, d) } catch (t: Throwable) { android.util.Log.w("HwaluxPanel", "Sin remolino", t); return false }
        for (s in seen) ghosts.add(s.second.n.key)
        wipeGo = go; wiping = true; loose = false; frame.reset(); last = 0L
        later.postDelayed(freed, 1900L); redraw()
        return true
    }
    private val freed: Runnable = Runnable { free() }
    private fun free() {
        if (!wiping || turns.isNotEmpty()) return
        later.removeCallbacks(freed); wiping = false
        val go = wipeGo; wipeGo = emptyList()
        for (n in go) { ghosts.remove(n.key); for (i in n.items) ghosts.remove(i.key) }
        slots.values.removeAll { it.n.clear.isNotEmpty() }
        drop(go); swept?.invoke(); redraw()
    }

    private fun place(key: String, n: LockAlert, y: Float, born: Float, isHead: Boolean, order: Int) {
        val fresh = slots.isEmpty() || settled.not()
        val s = slots.getOrPut(key) { Slot(key, n, isHead).also { it.y = if (fresh) y else born; it.a = if (fresh) 1f else 0f; it.placed = fresh; it.since = SystemClock.uptimeMillis() } }
        s.n = n; s.goal = y; s.here = true; s.order = order; s.tall = high(key, n); if (s.h == 0f) s.h = s.tall
    }
    /** Ya se dibujó algo antes: lo que llegue desde ahora entra con su animación. */
    private var settled = false

    /** Un aviso suelto o un grupo plegado. Las de un grupo que se abre o se cierra salen unas de detrás de otras a propósito. */
    private fun plain(s: Slot) = !s.isHead && !s.key.startsWith("i/") && slots["h/" + s.key] == null
    /** Se fue con el dedo o con «Borrar todo»: ya no se ve, aunque su hueco siga. */
    private fun gone(s: Slot) = s.n.key in ghosts || s.n.key == held?.key || thrown.any { it.n.key == s.n.key }

    /**
     * Un aviso que se renueva salta de sitio y se cruzaba con los demás, texto sobre texto. En vez de viajar, se apaga donde estaba y
     * aparece en el nuevo. De cada cruce salta uno solo: el que adelanta a más.
     */
    private fun hop(was: Map<String, Int>) {
        // Mientras solo se desplazan las tarjetas, ningún par puede cruzarse si conserva sus índices.
        if (slots.values.all { !it.here || was[it.key] == it.order }) return
        val left = slots.values.filter { it.here && it.placed && plain(it) && !gone(it) && it.key in was }.toMutableList()
        while (left.size > 1) {
            fun crossed(s: Slot) = left.count { it !== s && (was[it.key]!! < was[s.key]!!) != (it.order < s.order) }
            val s = left.minWithOrNull(compareBy({ -crossed(it) }, { it.order })) ?: return
            if (crossed(s) == 0) return
            left.remove(s)
            slots["x/" + s.key] = Slot("x/" + s.key, s.n, false).also { it.y = s.y; it.goal = s.y; it.a = s.a; it.h = s.h; it.tall = s.h; it.order = s.order; it.placed = true }
            s.y = s.goal; s.a = 0f; s.placed = false; s.since = SystemClock.uptimeMillis()
        }
    }
    /** Lo más que espera una recién llegada a que le hagan hueco. */
    private val WAIT_MS = 450L
    /** Lo más que se han pisado dos tarjetas a la vista, en px. Para el registro. */
    var clash = 0f
    private fun gauge() {
        val l = slots.values.filter { plain(it) && !gone(it) && it.a > 0.2f }
        for (i in l.indices) for (j in i + 1 until l.size) { val a = l[i]; val b = l[j]; val o = min(a.y + a.h, b.y + b.h) - maxOf(a.y, b.y); if (o > clash) clash = o }
    }

    /** Reparte los sitios. Devuelve cuántas apps no cupieron. */
    private fun arrange(all: List<LockAlert>, fit: Int, list: Boolean): Int {
        val was = HashMap<String, Int>(); for (s in slots.values) { if (s.here) was[s.key] = s.order; s.here = false }
        settled = slots.isNotEmpty()
        val shown = if (!list && all.size > fit) all.take(fit) else all
        var y = 0f; var i = 0
        for (g in shown) {
            val at = slots[g.key]?.y ?: y
            if (list && g.key in unfolded && g.items.size > 1) {
                place("h/" + g.key, g, y, at, true, i++); y += HEAD * d
                for (n in g.items) { place("i/" + n.key, n, y, at, false, i++); y += high("i/" + n.key, n) + GAP * d }
                y += 4f * d
            } else {
                // Al plegarse vuelve a donde estaba su nombre.
                place(g.key, g, y, slots["h/" + g.key]?.y ?: (y + 22f * d), false, i++)
                y += high(g.key, g) + (GAP + if (g.count > 1) LIP else 0f) * d
            }
        }
        tall = y
        if (settled) hop(was)
        return all.size - shown.size
    }

    /**
     * [from]: dónde empieza la columna, ya desplazada. [to]: hasta dónde caben de entrada; [bottom]: hasta dónde se ve la lista.
     * [seen]: 0 a 1, según aparecen. [list]: todas, con sus grupos; [full]: cuánto se ha abierto, de 0 a 1.
     * [edge]: por encima de ahí cada tarjeta se desvanece, para no cruzar el reloj.
     */
    fun draw(c: Canvas, all: List<LockAlert>, w: Int, from: Float, to: Float, bottom: Float, seen: Float, soft: Shader, tiltX: Float, tiltY: Float, list: Boolean, full: Float, edge: Float) {
        spots.clear(); taps.clear(); moving = false; beat = Long.MAX_VALUE; paper = soft; gear.setEmpty(); bin.setEmpty(); seenW = w.toFloat(); seenH = bottom
        // Sin avisos la lista se desvanece enseguida, pero el destello de los últimos termina de apagarse.
        val clock = frame.at(android.view.animation.AnimationUtils.currentAnimationTimeMillis() * 1_000_000L) / 1_000_000L
        if (seen <= 0f) { last = 0L; drawTrails(c, clock); drawDust(c, clock); return }
        val high = HIGH * d; val side = 14f * d
        val fit = ((to - from + GAP * d) / (high + GAP * d)).toInt().coerceAtLeast(1)
        val more = arrange(all, fit, list)
        val now = SystemClock.uptimeMillis()
        val k = if (last == 0L) 0f else 1f - exp(-min(now - last, 34L) / 70f)
        last = now
        // Primero se va la que se va, luego se mueven las demás y al final entra la nueva: nunca dos en el mismo sitio.
        val going = slots.values.filter { !it.here && it.a > 0.25f && plain(it) && !gone(it) }
        for (s in slots.values) if (!s.placed && s.here) s.placed = !plain(s) || now - s.since > WAIT_MS ||
            slots.values.none { o -> o !== s && o.placed && !gone(o) && o.a > 0.25f && min(o.y + o.h, s.goal + s.tall) - maxOf(o.y, s.goal) > 6f * d }
        val it = slots.values.iterator()
        while (it.hasNext()) {
            val s = it.next(); val to1 = if (s.here && s.placed) 1f else 0f
            val held = s.here && s.placed && plain(s) && going.any { o -> min(o.y + o.h, maxOf(s.y, s.goal) + s.h) - maxOf(o.y, min(s.y, s.goal)) > 6f * d }
            if (!held) s.y += (s.goal - s.y) * k
            s.a += (to1 - s.a) * min(1f, k * if (!s.here && plain(s)) 2.4f else 1.25f)
            if (!s.placed) moving = true
            if (abs(s.goal - s.y) < 0.4f) s.y = s.goal else moving = true
            s.h += (s.tall - s.h) * k; if (abs(s.tall - s.h) < 0.4f) s.h = s.tall else moving = true
            if (abs(to1 - s.a) < 0.01f) { s.a = to1; if (!s.here) it.remove() } else moving = true
        }
        if (panel && moving) gauge()
        val many = min(slots.size, 6)
        // De abajo arriba: las de un grupo salen por detrás de la primera.
        val drawn = slots.values.sortedByDescending { s -> s.order }
        for (s in drawn) {
            val n = s.n
            // Cada una llega un poco después que la de arriba.
            val come = ((seen * (1f + 0.18f * many)) - 0.18f * min(s.order, 5)).coerceIn(0f, 1f)
            // En píxeles enteros: Android redondea cada texto por su lado, y a medio píxel las letras bailaban respecto a su icono y su cristal.
            val y = kotlin.math.round(from + s.y + (1f - come) * 26f * d + (hang?.invoke(from + s.y) ?: 0f)); val end = y + kotlin.math.round(if (s.isHead) HEAD * d else s.h)
            if (come <= 0f || s.a <= 0f || end < -20f * d || y > bottom + 20f * d) continue
            if (if (s.isHead) wiping && n.clear.isNotEmpty() else n.key in ghosts) continue
            var dx = if (s.isHead) 0f else if (n.key == held?.key) slide else if (n.key == bareKey) bare else 0f
            if (sweep >= 0f && n.clear.isNotEmpty()) { val q = ((sweep - 0.035f * min(s.order, 9)) / 0.30f).coerceIn(0f, 1f); dx = w * 1.05f * q * q * (3f - 2f * q) }
            var trail: Glitter? = null
            val flight = if (s.isHead) null else thrown.firstOrNull { it.n.key == n.key }
            if (flight != null) {
                dx = flight.x; moving = true
                trail = flight.trail ?: Glitter(side, w - side, y, end, dx, d).also { flight.trail = it; trails.add(it) }
            }
            val turn = if (wiping && !s.isHead) turns.firstOrNull { it.key == n.key } else null
            if (turn != null) {
                moving = true
                val x = (clock - turn.start) / SLIDE_MS
                // Hacia la izquierda, como se suelen quitar con el pulgar: arranca suave y sale cada vez más deprisa.
                if (x > 0f) {
                    dx = -w * 1.06f * x * x * (1.7f - 0.7f * x)
                    trail = turn.trail ?: Glitter(side, w - side, y, end, 0f, d).also { turn.trail = it; trails.add(it) }
                }
                if (x >= 1f) { turn.done = true; ghosts.add(turn.key); wipeEnd(); continue }
            }
            trail?.passed(dx, y, clock)
            box.set(side, y, w - side, end)
            if (s.here) spots.add(RectF(box) to s)
            // Se apaga solo un poco: se tiene que ver cómo sale.
            val far = (abs(dx) / w).coerceIn(0f, 1f)
            val a = come * s.a * (1f - 0.45f * far * far) * under(y, edge, if (s.isHead) d * 0.35f else d)
            if (a <= 0f) continue
            val room = CardGlass.ROOM * d
            val layer = if (a < 0.999f) c.saveLayerAlpha(0f, y - room, w.toFloat(), end + room, (255 * a).toInt()) else c.save()
            // Los botones y la tarjeta son un mismo cristal. Al salir lanzada, los que asomaban se encogen en vez de desaparecer.
            val drops = panel && dx < 0f && turn == null && !s.isHead
            if (drops) buttons(c, n, w, dx, soft, tiltX, tiltY, if (flight == null) 1f else (1f - (-dx - room(n)) / (w * 0.3f)).coerceIn(0f, 1f))
            c.translate(dx, 0f)
            if (s.isHead) heading(c, n) else {
                if (n.count > 1) { c.save(); c.clipRect(0f, box.bottom - 2f * d, w.toFloat(), box.bottom + LIP * d + d)
                    c.drawRoundRect(box.left + 16f * d, box.bottom - 30f * d, box.right - 16f * d, box.bottom + LIP * d, 18f * d, 18f * d, lip); c.restore() }
                if (!drops) pane.draw(c, box, 22f * d, soft, 1f, tiltX, tiltY)
                card(c, n, list && n.items.size > 1, s)
            }
            c.restoreToCount(layer)
        }
        drawTrails(c, clock)
        drawDust(c, clock)
        if (more > 0 && full < 1f) {
            rest.alpha = (190 * seen.coerceIn(0f, 1f) * (1f - full)).toInt()
            c.drawText((if (more == 1) L("y 1 app más", "and 1 more app") else L("y $more apps más", "and $more more apps")) + L(" · desliza hacia abajo", " · swipe down"), w / 2f, from + tall + 12f * d, rest)
        }
    }

    /** En el bloqueo la lista se cierra al soltarse el polvo: sigue volando sobre el reloj, que vuelve a crecer. */
    private fun drawDust(c: Canvas, clock: Long) {
        whirl?.let { if (it.draw(c, clock)) moving = true else whirl = null; if (!loose && it.age >= Whirl.LOOSE) { loose = true; later.post(freed) } }
    }

    private fun drawTrails(c: Canvas, clock: Long) {
        if (trails.isEmpty()) return
        val it2 = trails.iterator()
        while (it2.hasNext()) if (it2.next().draw(c, clock)) moving = true else it2.remove()
    }

    /** Lo que queda de algo que sube por encima de [edge]. */
    fun under(y: Float, edge: Float, d: Float) = (1f - (edge - y) / (52f * d)).coerceIn(0f, 1f)

    /** Sobre la lista: cuántos hay y, opcionalmente, «Borrar todo». [y]: el centro del renglón. */
    fun top(c: Canvas, all: List<LockAlert>, w: Int, y: Float, seen: Float, soft: Shader, tiltX: Float, tiltY: Float, date: String = "", brief: String = "", showClear: Boolean = true) {
        val alpha = seen.coerceIn(0f, 1f)
        wipe.setEmpty()
        if (alpha <= 0f || all.isEmpty()) return
        val n = all.sumOf { it.count }
        head.alpha = (235 * alpha).toInt(); val count = if (n == 1) L("1 aviso", "1 notification") else L("$n avisos", "$n notifications")
        c.drawText(count, 22f * d, y + 5f * d, head)
        // En el panel, la fecha al lado; abreviada solo si no cabe antes de «Borrar todo» o del borde derecho.
        if (date.isNotEmpty()) {
            val x = 22f * d + head.measureText(count) + 9f * d
            val rightLimit = if (showClear) w - 14f * d - pill.measureText(L("Borrar todo", "Clear all")) - 28f * d - 8f * d else w - 22f * d
            val room = rightLimit - x
            head.typeface = thin; head.alpha = (190 * alpha).toInt()
            c.drawText(if (head.measureText(date) <= room) date else brief, x, y + 5f * d, head); head.typeface = thick
        }
        if (!showClear || all.none { it.clear.isNotEmpty() } || sweep >= 0f || wiping) return
        val wide = pill.measureText(L("Borrar todo", "Clear all")) + 28f * d
        wipe.set(w - 14f * d - wide, y - 16f * d, w - 14f * d, y + 16f * d)
        pane.draw(c, wipe, 16f * d, soft, alpha, tiltX, tiltY)
        pill.alpha = (235 * alpha).toInt(); c.drawText(L("Borrar todo", "Clear all"), wipe.left + 14f * d, y + 4.5f * d, pill)
    }

    /** El nombre de la app sobre su grupo desplegado. */
    private fun heading(c: Canvas, n: LockAlert) {
        val y = box.centerY() + 4f * d
        c.drawText(n.fit.get(n.app, head.apply { alpha = 235 }, box.width() - 110f * d), box.left + 8f * d, y, head)
        small.color = over; small.alpha = 210
        val less = L("Mostrar menos", "Show less"); c.drawText(less, box.right - 8f * d - small.measureText(less), y, small)
        small.color = ink; small.alpha = 150
    }

    // ---- Desplegar un aviso ----
    private val wide = HashSet<String>()
    /** Lo que se puede tocar en las tarjetas desplegadas: -2 su flecha, -1 responder, y desde 0 sus botones. */
    private class Tap(val box: RectF, val slot: Slot, val what: Int)
    private val taps = ArrayList<Tap>()
    private val long = text(13.5f, 400, 215)
    private val key = Paint(Paint.ANTI_ALIAS_FLAG)

    /** Hasta donde empieza la flecha: el primer renglón pasaba por debajo de ella. */
    private fun textWide() = seenW - 28f * d - (13f + 38f + 12f + 15f + 14f) * d
    private fun sheet(m: More): android.text.StaticLayout = m.sheet ?: run {
        val t = android.text.SpannableStringBuilder()
        m.lines.forEachIndexed { i, (who, what) ->
            if (i > 0) t.append("\n")
            val at = t.length
            if (who.isNotEmpty()) { t.append(who).append("  "); t.setSpan(android.text.style.StyleSpan(Typeface.BOLD), at, at + who.length, 0) }
            t.append(what)
        }
        android.text.StaticLayout.Builder.obtain(t, 0, t.length, long, textWide().toInt().coerceAtLeast(1)).setMaxLines(14).setEllipsize(TextUtils.TruncateAt.END).setLineSpacing(2.5f * d, 1f).build().also { m.sheet = it }
    }
    /** Hay más que su renglón: varios mensajes, un texto que no cabe o botones. */
    private fun folds(n: LockAlert): Boolean { val m = n.more ?: return false; return panel && seenW > 0f && n.items.size < 2 && (m.canReply || m.acts.isNotEmpty() || m.lines.size > 1 || sheet(m).lineCount > 1) }
    private fun buttons(m: More) = m.canReply || m.acts.isNotEmpty()
    private fun high(k: String, n: LockAlert): Float {
        if (k !in wide || !folds(n)) return HIGH * d
        val m = n.more!!
        return maxOf(HIGH * d, (HIGH / 2f + 3f + 13f) * d + sheet(m).height + if (buttons(m)) 44f * d else 0f)
    }
    /** Un toque en una tarjeta desplegable. Devuelve el aviso y el botón, o nada; la flecha la resuelve aquí. */
    fun press(x: Float, y: Float): Pair<LockAlert, Int>? {
        val t = taps.firstOrNull { it.box.contains(x, y) } ?: return null
        if (t.what == -2) { if (!wide.remove(t.slot.key)) wide.add(t.slot.key); redraw() }
        return t.slot.n to t.what
    }

    private fun card(c: Canvas, n: LockAlert, opens: Boolean, s: Slot) {
        val pad = 13f * d; val icon = 38f * d; val cy = box.top + HIGH * d / 2f
        val folds = !opens && folds(n)
        // Cuánto se ha desplegado, de 0 a 1.
        val p = if (!folds || s.h <= HIGH * d + 0.5f) 0f else { val full = if (s.tall > HIGH * d) s.tall else (HIGH / 2f + 16f) * d + sheet(n.more!!).height + if (buttons(n.more)) 44f * d else 0f; ((s.h - HIGH * d) / (full - HIGH * d).coerceAtLeast(1f)).coerceIn(0f, 1f) }
        val face = n.more?.face
        (face ?: n.icon)?.let { val x = (box.left + pad).toInt(); val y = (cy - icon / 2f).toInt(); it.setBounds(x, y, x + icon.toInt(), y + icon.toInt())
            val r = if (face != null) icon / 2f else 10f * d
            round.reset(); round.addRoundRect(x.toFloat(), y.toFloat(), x + icon, y + icon, r, r, android.graphics.Path.Direction.CW)
            c.save(); c.clipPath(round); it.draw(c); c.restore() }
        // Con la foto de quien escribe, la app va en pequeño en su esquina.
        if (face != null) n.icon?.let { val z = 17f * d; val x = box.left + pad + icon - z + 3f * d; val y = cy + icon / 2f - z + 3f * d
            it.setBounds(x.toInt(), y.toInt(), (x + z).toInt(), (y + z).toInt()); round.reset(); round.addRoundRect(x, y, x + z, y + z, 5f * d, 5f * d, android.graphics.Path.Direction.CW)
            c.save(); c.clipPath(round); it.draw(c); c.restore() }
        val x = box.left + pad + icon + 12f * d; val end = box.right - pad - 2f * d
        val tick = n.tick
        if (tick != null) {
            tick.next().let { if (it > 0L && it < beat) beat = it }
            val t = tick.text()
            // Sin nombre, el tiempo es el título; con él, va donde los demás dicen hace cuánto llegaron.
            if (n.title.isEmpty()) c.drawText(t, x, cy - 4f * d, count)
            else { val wt = run.measureText(t); c.drawText(t, end - wt, cy - 5f * d, run); c.drawText(n.fit.get(n.title, title, end - wt - 10f * d - x), x, cy - 5f * d, title) }
        } else {
            val ago = n.ago(small); val wAgo = n.agoWide
            c.drawText(ago, end - wAgo, cy - 5f * d, small)
            c.drawText(n.fit.get(n.title, title, end - wAgo - 10f * d - x), x, cy - 5f * d, title)
        }
        val badge = if (opens) "${n.count}" else if (n.count > 1 && !n.text.startsWith("${n.count} ")) "+${n.count - 1}" else if (folds && n.more!!.lines.size > 1) "${n.more.lines.size}" else ""
        val turn = if (opens || folds) 14f * d else 0f
        val wBadge = if (badge.isEmpty() && turn == 0f) 0f else small.measureText(badge) + 8f * d + turn
        // Desplegada, los mensajes ya se ven: la cuenta se va, que si no, cae encima del primero.
        val fold = (1f - p / 0.3f).coerceIn(0f, 1f)
        if (badge.isNotEmpty() && fold > 0f) { val was = small.alpha; small.alpha = (was * fold).toInt(); c.drawText(badge, end - wBadge + 8f * d, cy + 15f * d, small); small.alpha = was }
        if (turn > 0f) { val ax = end - 4f * d; val ay = cy + 11f * d; val q = 2f * d * (1f - 2f * p); round.reset(); round.moveTo(ax - 4f * d, ay - q); round.lineTo(ax, ay + q); round.lineTo(ax + 4f * d, ay - q); c.drawPath(round, arrow) }
        if (folds) taps.add(Tap(RectF(end - 62f * d, box.top, box.right, box.top + HIGH * d), s, -2))
        // El texto corto y el completo comparten letra, sitio y renglón. Si empiezan igual, el primero no se toca y solo aparecen los demás;
        // si no, uno se va antes de que llegue el otro. Cruzados y con unos píxeles de diferencia, parecía que el texto temblaba.
        val same = p > 0f && n.more!!.let { m -> m.lines.firstOrNull()?.let { (who, what) -> who.isEmpty() && n.text.isNotEmpty() && what.take(12) == n.text.take(12) } == true }
        if (p <= 0f || !same && fold > 0f) { val was = body.alpha; body.alpha = (was * fold).toInt(); c.drawText(n.fit.get(n.text, body, end - wBadge - x), x, cy + 15f * d, body); body.alpha = was }
        if (p <= 0f) return
        val m = n.more ?: return; val lay = sheet(m)
        c.save(); round.reset(); round.addRoundRect(box, 22f * d, 22f * d, android.graphics.Path.Direction.CW); c.clipPath(round)
        c.translate(x, cy + 15f * d - lay.getLineBaseline(0))
        val first = lay.getLineBottom(0).toFloat(); val wide = lay.width + 4f * d; val come = ((p - 0.25f) / 0.6f).coerceIn(0f, 1f)
        if (same) { c.save(); c.clipRect(-4f * d, -4f * d, wide, first); long.alpha = (190 + 25 * p).toInt(); lay.draw(c); c.restore() }
        if (come > 0f) { c.clipRect(-4f * d, if (same) first else -4f * d, wide, lay.height + 4f * d); long.alpha = (215 * come).toInt(); lay.draw(c) }
        c.restore()
        if (!buttons(m)) return
        var bx = x; val top = box.bottom - 44f * d
        fun pill(t: String, what: Int, main: Boolean) {
            val room = end - bx; if (room < 60f * d) return
            val s1 = TextUtils.ellipsize(t, pill, room - 26f * d, TextUtils.TruncateAt.END).toString(); val wdt = pill.measureText(s1) + 26f * d
            val r = RectF(bx, top, bx + wdt, top + 32f * d)
            key.color = if (main) 0xF2FFFFFF.toInt() else if (dark) 0x2EFFFFFF else 0x80FFFFFF.toInt(); key.alpha = (key.alpha * p).toInt()
            c.drawRoundRect(r, 16f * d, 16f * d, key)
            pill.color = if (main) 0xFF3F49D8.toInt() else ink; pill.alpha = (240 * p).toInt(); c.drawText(s1, r.left + 13f * d, r.centerY() + 4.6f * d, pill); pill.color = ink
            if (p > 0.6f) taps.add(0, Tap(r, s, what)); bx = r.right + 8f * d
        }
        if (m.canReply) pill(L("Responder", "Reply"), -1, true)
        m.acts.forEachIndexed { i, a -> pill(a.title.toString(), i, false) }
    }

    /** La tarjeta de ese punto; el nombre de un grupo no cuenta. */
    fun at(x: Float, y: Float): LockAlert? = if (sweep >= 0f || wiping) null else spots.firstOrNull { !it.second.isHead && it.first.contains(x, y) && thrown.none { t -> t.n.key == it.second.n.key } }?.second?.n
    /** Dónde está ahora esa tarjeta, para que crezca desde ahí. */
    fun rectOf(n: LockAlert): RectF? = spots.firstOrNull { !it.second.isHead && it.second.n === n }?.let { RectF(it.first).apply { if (n.key == bareKey) offset(bare, 0f) } }
    /** Dónde está «Borrar todo», para señalarlo en la presentación. */
    val wipeSpot: RectF get() = wipe
    /** True mientras corre la animación de borrado de todos los avisos. */
    val clearing: Boolean get() = sweep >= 0f || wiping
    fun wipes(x: Float, y: Float) = !wipe.isEmpty && wipe.contains(x, y)

    /** Un toque en la lista: abre o recoge un grupo. Devuelve si lo hizo. */
    fun unfold(x: Float, y: Float): Boolean {
        val s = spots.firstOrNull { it.first.contains(x, y) }?.second ?: return false
        if (s.isHead) unfolded.remove(s.n.key) else if (s.n.items.size > 1) unfolded.add(s.n.key) else return false
        redraw(); return true
    }

    fun wipeAll(all: List<LockAlert>) {
        val go = all.filter { it.clear.isNotEmpty() }
        if (go.isEmpty() || sweep >= 0f || wiping) return
        // Las que se ven hacen, una tras otra y de arriba abajo, lo mismo que al quitar una sola; las demás se van al final.
        val seen = spots.filter { !it.second.isHead && it.second.n.clear.isNotEmpty() && thrown.none { t -> t.n.key == it.second.n.key } }.sortedBy { it.first.top }
        if (panel) { bareKey = null; bare = 0f; baring.cancel() }
        if (lively && seen.isNotEmpty() && whirlAway(spots.filter { it.second.n.clear.isNotEmpty() }.map { RectF(it.first) to it.second }.sortedBy { it.first.top }, go)) return
        if (lively && seen.isNotEmpty()) {
            val t0 = android.view.animation.AnimationUtils.currentAnimationTimeMillis()
            frame.reset(); turns.clear(); seen.forEachIndexed { i, s -> turns.add(Turn(s.second.n.key, t0 + TURN_MS * i)) }
            wipeGo = go; wiping = true
            later.postDelayed(wipeGuard, TURN_MS * seen.size + SLIDE_MS.toLong() + 900L)
            redraw(); return
        }
        leaving = go; sweep = 0f; sweeping.start(0.68f, 1f)
    }

    /** Cuando sale la última se quitan todas. */
    private fun wipeEnd() {
        if (!wiping || turns.any { !it.done }) return
        later.removeCallbacks(wipeGuard)
        later.postDelayed({
            if (!wiping) return@postDelayed
            wiping = false
            for (t in turns) ghosts.remove(t.key)
            turns.clear()
            slots.values.removeAll { it.n.clear.isNotEmpty() }
            val go = wipeGo; wipeGo = emptyList()
            drop(go); redraw()
        }, 140L)
    }

    fun drag(dx: Float) {
        val n = held ?: return
        back.cancel()
        // Se vuelve a coger la que ya enseñaba sus botones: sigue desde donde estaba.
        if (bareKey == n.key) { grip = bare; baring.cancel(); bareKey = null; bare = 0f }
        val x = grip + dx
        slide = if (n.clear.isNotEmpty()) x else if (panel && x < 0f) { val o = room(n); if (x > -o) x else -o + (x + o) * 0.15f } else x * 0.15f
        redraw()
    }
    /** Al soltar: se va si iba lejos o deprisa; si no, vuelve. */
    fun release(w: Int, v: Float) {
        val n = held ?: return
        grip = 0f
        val flung = v < -900f * d || slide < -w * 0.55f
        if (panel && slide < 0f && !(flung && n.clear.isNotEmpty())) {
            val o = room(n)
            if (slide < -o * 0.45f && v < 300f * d) {
                bareKey = n.key; bare = slide; held = null; slide = 0f
                baring.start(bare, -o, v.coerceIn(-900f * d, 0f), 0.36f, 0.78f, 0.5f) { bare = -o }
            } else back.start(slide, 0f, v, 0.38f, 0.58f, 0.5f) { held = null; slide = 0f }
            return
        }
        val go = n.clear.isNotEmpty() && (abs(slide) > w * 0.35f || abs(v) > 900f * d && v * slide > 0f)
        if (go) {
            back.cancel()
            // Sigue con la velocidad del dedo hasta salir del todo. Apunta más allá del borde: si no, frenaría justo al llegar.
            val t = Thrown(n); t.x = slide; val way = if (slide > 0f) 1f else -1f
            held = null; slide = 0f; thrown.add(t)
            val fly = Spring { x -> t.x = x; if (abs(x) >= w * 1.03f) left(t); redraw() }
            t.go = fly
            if (lively) fly.start(t.x, way * w * 1.35f, v, 0.46f, 1f, 2f) else left(t)
        }
        // Si no se va, vuelve a su sitio con un rebote de cristal.
        else back.start(slide, 0f, v, 0.38f, 0.58f, 0.5f) { held = null; slide = 0f }
    }

    /** Ya no se ve: su hueco se cierra en un momento. */
    private fun left(t: Thrown) {
        if (t.out) return
        t.out = true; t.go?.cancel(); ghosts.add(t.n.key); thrown.remove(t)
        later.postDelayed({ val k = t.n.key; ghosts.remove(k); slots.remove(k); slots.remove("i/" + k); drop(listOf(t.n)); redraw() }, if (lively) 110L else 0L)
    }

    companion object { const val TURN_MS = 120L; const val SLIDE_MS = 340f; const val HIGH = 64f; const val GAP = 8f; const val HEAD = 30f; const val LIP = 5f; private const val SHOT = 0.6f }
}

/**
 * El destello que una tarjeta deja tras de sí al salir lanzada: motas de luz que se sueltan de su borde de atrás según pasa, la
 * siguen un instante y se apagan donde quedaron. Nada que copiar de la pantalla: son puntos.
 */
internal class Glitter(private val x0: Float, private val x1: Float, y0: Float, private val y1: Float, from: Float, private val d: Float) {
    private val high = y1 - y0
    private val fx = FloatArray(N); private val fy = FloatArray(N)
    private val born = LongArray(N); private val life = FloatArray(N)
    private val vx = FloatArray(N); private val vy = FloatArray(N)
    private var edge = from
    private var top = y0
    private var way = 0f
    /** Puntos por brillo y grosor, para dibujarlos en pocas órdenes. */
    private val pts = Array(LEVELS * 2) { FloatArray(N * 2) }
    private val n = IntArray(LEVELS * 2)
    private val dot = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeCap = Paint.Cap.ROUND; style = Paint.Style.STROKE; blendMode = android.graphics.BlendMode.PLUS }
    private var begun = 0L
    private var lastBorn = 0L

    init {
        val r = kotlin.random.Random(System.nanoTime())
        for (i in 0 until N) {
            // Repartidas por donde pasa el borde de atrás, más juntas hacia el centro del alto.
            fx[i] = r.nextFloat(); fy[i] = 0.5f + (r.nextFloat() + r.nextFloat() - 1f) * 0.46f
            life[i] = 0.30f + 0.42f * r.nextFloat() * r.nextFloat() + 0.10f
            vx[i] = (46f + 130f * r.nextFloat()) * d; vy[i] = (r.nextFloat() - 0.62f) * 26f * d
        }
    }

    /** La tarjeta va por [dx]: se sueltan las motas que su borde de atrás acaba de dejar al descubierto. */
    fun passed(dx: Float, y: Float, clock: Long) {
        top = y; if (begun == 0L) begun = clock
        if (way == 0f) { if (abs(dx - edge) < 0.5f) return; way = if (dx > edge) 1f else -1f }
        val wide = x1 - x0
        // Hacia la derecha, el borde de atrás es el izquierdo.
        val a = if (way > 0f) edge / wide else -edge / wide; val b = if (way > 0f) dx / wide else -dx / wide
        for (i in 0 until N) if (born[i] == 0L && fx[i] >= a && fx[i] < b) { born[i] = clock; lastBorn = clock }
        edge = dx
    }

    /** Devuelve si aún queda algo. */
    fun draw(c: Canvas, clock: Long): Boolean {
        n.fill(0); var alive = false
        val wide = x1 - x0
        for (i in 0 until N) {
            if (born[i] == 0L) continue
            val t = (clock - born[i]) / 1000f; val q = t / life[i]
            if (q >= 1f || q < 0f) continue
            alive = true
            // Sigue a la tarjeta un instante y el aire la frena; se enciende de golpe y se apaga despacio.
            val go = (1f - exp(-5f * t)) / 5f
            val x = (if (way > 0f) x0 + fx[i] * wide else x1 - fx[i] * wide) + way * vx[i] * go
            val y = top + fy[i] * high + vy[i] * go
            val a = min(q / 0.10f, 1f) * (1f - q) * (1f - q)
            if (i < STARS) star(c, x, y, a)
            val l = (a * LEVELS).toInt().coerceIn(0, LEVELS - 1) + if (i % 3 == 0) LEVELS else 0
            pts[l][n[l]] = x; pts[l][n[l] + 1] = y; n[l] += 2
        }
        for (l in n.indices) if (n[l] > 0) {
            val thick = l >= LEVELS
            dot.color = if (thick) 0xFFD6DEFF.toInt() else Color.WHITE
            dot.alpha = (205f * (l % LEVELS + 0.6f) / LEVELS).toInt(); dot.strokeWidth = (if (thick) 1.9f else 1.15f) * d
            c.drawPoints(pts[l], 0, n[l], dot)
        }
        // Un momento sin motas al empezar no es el final.
        return alive || clock - maxOf(begun, lastBorn) < 500L
    }
    /** Unas pocas brillan más: una chispa fina. */
    private fun star(c: Canvas, x: Float, y: Float, a: Float) {
        val len = (1.2f + 2.2f * a) * d
        dot.color = Color.WHITE; dot.alpha = (210 * a).toInt(); dot.strokeWidth = 0.7f * d
        c.drawLine(x - len, y, x + len, y, dot); c.drawLine(x, y - len, x, y + len, dot)
    }

    private companion object { const val N = 90; const val LEVELS = 6; const val STARS = 6 }
}
