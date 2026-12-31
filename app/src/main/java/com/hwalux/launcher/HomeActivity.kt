package com.hwalux.launcher

import android.app.Activity
import android.app.ActivityOptions
import android.appwidget.AppWidgetHost
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProviderInfo
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Rect
import android.graphics.RectF
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import android.provider.Settings
import android.util.SizeF
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.WindowInsets
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.Toast
import android.window.OnBackInvokedDispatcher
import java.text.Collator
import java.util.Collections
import java.util.Comparator
import kotlin.math.ceil

/**
 * Hwalux Launcher: launcher con cuadrícula libre, carpetas (normales o grandes),
 * widgets y dock de cristal sobre el fondo de luz inmersiva.
 *
 * Seguridad: si se cierra por error dos veces en 2 minutos entra en "modo
 * seguro" y reenvía al launcher de Huawei hasta que se vuelva a probar desde
 * Hwalux Launcher.
 */
class HomeActivity : Activity(), HomeView.Host, AppDrawer.Host, SidePanel.Host {

    private lateinit var root: FrameLayout
    private lateinit var tilt: TiltSensor
    private lateinit var home: HomeView
    private lateinit var drawer: AppDrawer
    private lateinit var side: SidePanel
    /** Qué se está viendo, para la medida de fluidez: 0 escritorio, 1 cajón, 2 carpeta, 3 panel lateral. */
    internal fun spot(): Int = when { !::side.isInitialized || !::drawer.isInitialized || !::home.isInitialized -> 0; drawer.isOpen -> 1; side.isOpen -> 3; home.folderShown != null -> 2; else -> 0 }
    private var drawerMode = false
    private var needPage = true
    private lateinit var anchor: View
    private lateinit var widgetHost: AppWidgetHost
    private lateinit var awm: AppWidgetManager
    private var model: HomeModel? = null
    /** El reloj, como widget, arriba en la primera página. */
    val clockOnTop: Boolean get() = model?.items?.any { it is WidgetItem && it.page == 0 && it.row == 0 && it.provider.className == ClockWidget::class.java.name } == true
    private var loading = false
    /** Se pidió otra recarga mientras había una en curso (solo hilo principal). */
    private var reloadPending = false
    /** Ya se esperó a una app que se había quedado sin icono. */
    private var gaveTime = false
    private var launchedApp = false
    private var lastSpecKey = ""
    private var lastFit = ""
    private val createdAt = android.os.SystemClock.elapsedRealtime()
    private var iconsChecked = false

    // Widget en proceso de añadirse (permiso / configuración).
    private var pendingWidgetId = -1
    private var pendingProvider: ComponentName? = null

    private val packageReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            // Al actualizar una app también se avisa de que se quitó la versión vieja: esa no cuenta.
            if (intent.action == Intent.ACTION_PACKAGE_REMOVED && !intent.getBooleanExtra(Intent.EXTRA_REPLACING, false))
                intent.data?.schemeSpecificPart?.let { uninstalled.add(it) }
            reload()
        }
    }
    /** Lo desinstalado cuyo icono aún no se ha quitado del escritorio: el paquete o, si es una gemela, su [AppInfo.badge]. */
    private val uninstalled = HashSet<String>()

    /** Accesos directos fijados que cambian (uno nuevo de GBox, uno quitado): se recarga. Lo de los paquetes ya lo cuenta [packageReceiver]. */
    private val pinWatch = object : android.content.pm.LauncherApps.Callback() {
        // Las gemelas viven en otro perfil, y [packageReceiver] no se entera de lo que pasa en él.
        private fun twin(user: android.os.UserHandle?) { if (user != null && user != android.os.Process.myUserHandle() && !isDestroyed) reload() }
        // Sin apuntarla, su icono desaparecía de golpe en vez de deshacerse. Al actualizarse no se llama a esto.
        override fun onPackageRemoved(packageName: String?, user: android.os.UserHandle?) {
            if (packageName != null && user != null && user != android.os.Process.myUserHandle()) uninstalled.add(Twins.who(packageName, user))
            twin(user)
        }
        override fun onPackageAdded(packageName: String?, user: android.os.UserHandle?) = twin(user)
        override fun onPackageChanged(packageName: String?, user: android.os.UserHandle?) = twin(user)
        override fun onPackagesAvailable(packageNames: Array<out String>?, user: android.os.UserHandle?, replacing: Boolean) {}
        override fun onPackagesUnavailable(packageNames: Array<out String>?, user: android.os.UserHandle?, replacing: Boolean) {}
        override fun onShortcutsChanged(packageName: String, shortcuts: MutableList<android.content.pm.ShortcutInfo>, user: android.os.UserHandle) {
            if (user == android.os.Process.myUserHandle() && !isDestroyed) reload()
        }
    }

    /** Al borrar la última gemela, el sistema puede quitar su perfil entero sin avisar de cada app. */
    private val profileGone = object : BroadcastReceiver() { override fun onReceive(context: Context, intent: Intent) { if (!isDestroyed) reload() } }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Abierto por su nombre (el botón «Abrir» de una tienda, otra app) con el de inicio ya en marcha: vale ese, y no un segundo encima.
        if (!intent.hasCategory(Intent.CATEGORY_HOME) && Safety.isHome(this) && alive.any { it.taskId != taskId && !it.isFinishing && it.intent.hasCategory(Intent.CATEGORY_HOME) }) {
            startActivity(open(this)); finish()
            return
        }
        // Copia del fondo que dejaba el antiguo reloj de bloqueo.
        Thread { java.io.File(filesDir, "lock.png").delete() }.start()
        if (Safety.isSafeMode(this)) {
            Toast.makeText(this, L("Hwalux Launcher está en modo seguro. Ábrelo desde sus ajustes para probarlo de nuevo.", "Hwalux Launcher is in safe mode. Open it from its settings to try it again."), Toast.LENGTH_LONG).show()
            Safety.openStockLauncher(this)
            finish()
            return
        }
        Safety.install(this)
        if (savedInstanceState == null && Tour.pending(this)) Tour.open(this)

        window.setDecorFitsSystemWindows(false)
        // El teclado no mueve el escritorio: el cajón sube su buscador él mismo.
        window.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING or android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_UNCHANGED)
        window.setWindowAnimations(0)
        awm = AppWidgetManager.getInstance(this)
        widgetHost = SafeWidgetHost(applicationContext, WIDGET_HOST_ID)
        pendingWidgetId = savedInstanceState?.getInt("pw_id", -1) ?: -1
        stackTarget = savedInstanceState?.getInt("pw_stack", -1) ?: -1
        forSide = savedInstanceState?.getBoolean("pw_side") == true
        pendingProvider = savedInstanceState?.getString("pw_provider")?.let { s -> ComponentName.unflattenFromString(s) }

        tilt = TiltSensor(this)
        home = HomeView(this, tilt, this)
        home.dark = Prefs.isDark(this)
        home.applySettings(HomeSettings.load(this))

        root = FrameLayout(this)
        fast = FastRoll(this); root.addView(fast, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        root.addView(home, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        drawer = AppDrawer(this, this)
        drawer.dark = home.dark
        home.searchGlass = { r -> drawer.searchGlass(r) }
        drawer.overlay = { c -> home.drawLaunchOverDrawer(c) }
        home.drawerIcon = { app, r, anywhere -> drawer.iconRect(app, r, anywhere) }
        home.drawerList = { r -> drawer.listRect(r) }
        side = SidePanel(this, this)
        home.sideWidget = { id, r -> side.place(id, r) }
        home.sideCorner = { id -> side.cornerOf(id) }
        side.overlay = { c -> home.drawLaunchOverDrawer(c) }
        home.onWindowFrame = {
            if (NativeOpen.leaving) {
                // Ya es un icono, o se cogió otra cosa: la ventana de verdad ha terminado.
                if (!(home.closingHeld || home.held && (NativeOpen.holding || NativeOpen.returning)) || home.closingHeld && home.alive && home.liveAlpha <= 0.004f) endLive()
                else if (home.windowShape(live)) NativeOpen.follow(live, home.windowRadius, home.liveZoom)
            }
            if (side.isOpen) side.window(home.windowWidget, home.homeScale, home.windowShown)
            if (home.isLaunching != openFast) {
                openFast = home.isLaunching
                // Dejar de pedirlos recoloca la ventana, y esto acaba justo al volver de la app, con ella aún volando hacia su icono.
                RecentsGesture.quick(openFast)
                home.removeCallbacks(slowDown); if (openFast) askFast() else home.postDelayed(slowDown, 1200L)
            }
            if (drawer.launching != null) {
                if (home.windowShown) drawer.zoom = home.homeScale else drawer.launching = null
                drawer.invalidate()
            }
            RecentsGesture.frame()
            if (!home.isLaunching) RecentsGesture.coverDone()
        }
        root.addView(drawer, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        root.addView(side, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        home.onOpenStep = { t -> NativeOpen.beat(t) }
        NativeOpen.renew(this)
        drawerMode = HomeSettings.load(this).drawer
        iconShape = iconLook()
        anchor = View(this)
        root.addView(anchor, FrameLayout.LayoutParams(1, 1, Gravity.TOP or Gravity.START))
        watchBarBack(root)
        root.setOnApplyWindowInsetsListener { _, insets ->
            keepBarHidden(insets)
            // Medidas de las barras aunque otra pantalla las oculte ahora (el reloj del bloqueo esconde la de abajo):
            // si no, la cuadrícula se coloca sin ella y, al volver, el icono se mueve justo cuando llega la ventana.
            val bars = insets.getInsetsIgnoringVisibility(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
            home.insetTop = bars.top
            home.screenRadius = insets.getRoundedCorner(android.view.RoundedCorner.POSITION_TOP_LEFT)?.radius ?: 0
            home.insetBottom = bars.bottom
            barsTop = bars.top
            drawer.insetTop = if (splitWaiting) (home.height * SPLIT_FREE).toInt() else bars.top
            drawer.insetBottom = bars.bottom
            side.insetTop = bars.top; side.insetBottom = bars.bottom
            val keys = insets.getInsets(WindowInsets.Type.ime()).bottom
            drawer.keyboard(keys)
            if (namingOf != null) { if (keys > 0) nameKeys = true else if (nameKeys) root.post { endNaming() } }
            home.invalidate()
            insets
        }
        setContentView(root)
        alive.add(this); adopt()

        onBackInvokedDispatcher.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT) {
            when {
                lockAway.on -> lockAway.leave()
                namingOf != null -> endNaming()
                drawer.isOpen -> drawer.close()
                side.isOpen -> side.back()
                home.isMenuOpen -> home.dismissMenu()
                home.isFolderOpen -> home.closeFolder()
                else -> { home.stopResize(); home.goToPage(0) }
            }
        }

        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_PACKAGE_ADDED)
            addAction(Intent.ACTION_PACKAGE_REMOVED)
            addAction(Intent.ACTION_PACKAGE_CHANGED)
            addDataScheme("package")
        }
        registerReceiver(packageReceiver, filter, Context.RECEIVER_EXPORTED)
        try { getSystemService(android.content.pm.LauncherApps::class.java).registerCallback(pinWatch, android.os.Handler(mainLooper)) } catch (_: Throwable) { }
        registerReceiver(homeChanged, IntentFilter(Safety.HOME_CHANGED), Context.RECEIVER_EXPORTED)
        registerReceiver(profileGone, IntentFilter(Intent.ACTION_PROFILE_REMOVED), Context.RECEIVER_NOT_EXPORTED)
        lastSpecKey = specKey()
        // Si el proceso sigue vivo, el escritorio aparece al instante con el último modelo
        // (iconos y widgets) y se actualiza en segundo plano.
        val c = cachedModel
        if (c != null) { model = c; home.model = c; bindWidgetViews(c); drawer.setApps(c.allApps); home.refresh(); home.restorePage(lastPage); needPage = false }
        reload()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt("pw_id", pendingWidgetId)
        outState.putInt("pw_stack", stackTarget)
        outState.putBoolean("pw_side", forSide)
        pendingProvider?.let { p -> outState.putString("pw_provider", p.flattenToString()) }
    }

    private fun specKey(): String { val g = home.gridSpec; return "${g.cols}x${g.rows}x${g.clockRows}" }
    /** Lo que se está cargando viene de una copia de seguridad. */
    private var restored = false

    private fun modeKey(): Boolean = HomeSettings.load(this).drawer

    private fun reload() {
        if (loading) { reloadPending = true; return }
        loading = true
        reloadPending = false
        val revision = HomeModel.revision
        val iconPx = home.loadIconPx
        val spec = home.gridSpec
        val dm = drawerMode
        val gone = HashSet(uninstalled)
        Thread {
            val m = HomeModel(applicationContext).load(iconPx, spec, dm, gone)
            runOnUiThread { finishReload(m, revision) }
        }.start()
    }

    /** Aplica lo cargado, salvo que el escritorio haya cambiado entretanto: entonces recarga. */
    private fun finishReload(m: HomeModel, revision: Int) {
        if (isDestroyed) return
        // No interrumpir un arrastre ni un cambio de tamaño: esperar a que termine.
        if (home.isEditing) { home.postDelayed({ finishReload(m, revision) }, 300L); return }
        // Ni la ventana que se abre o vuelve a su icono: al cambiar una app de icono, este saltaba de uno a otro dentro de ella.
        if (home.held || resumedNow && home.windowShown) { home.postDelayed({ finishReload(m, revision) }, 60L); return }
        loading = false
        if (HomeModel.revision != revision) { reload(); return }
        // Una app a medio cambiar de icono: aceptar esto la quitaría del escritorio. Si de verdad se ha quedado sin él, la segunda vez se acepta.
        if (m.halfway && reloadPending) { reload(); return } // mientras se cargaba llegó otro aviso: puede que ya se sepa que se borró
        if (m.halfway && !gaveTime && model != null) { gaveTime = true; home.postDelayed({ if (!isDestroyed) reload() }, SWAP_WAIT_MS); return }
        gaveTime = false
        if (restored) { restored = false; Backup.dropUnused(widgetHost, m.widgets().flatMapTo(HashSet()) { it.allIds() }.also { it.addAll(side.ids) }) }
        val gaps = ArrayList<Reorder.Cell>()
        // Por clave y no por componente: la original y su gemela tienen el mismo, y la que se queda hacía pasar por viva a la otra.
        val kept = m.allApps.mapTo(HashSet()) { it.key }
        model?.allApps?.forEach { a -> if (a.user != null && a.key !in kept && !Twins.alive(this, a.key)) uninstalled.add(a.badge) }
        fun lost(a: AppInfo) = a.badge in uninstalled && a.key !in kept
        if (uninstalled.isNotEmpty()) {
            model?.let { old ->
                val shown = old.dock + old.items.filterIsInstance<AppItem>().map { it.app } + old.folders().flatMap { it.apps }
                for (a in shown) if (lost(a)) home.dissolve(a, true)
                if (drawer.isOpen) for (a in old.allApps) if (lost(a)) drawer.dissolve(a)
                // La carga nueva ya quitó la página que se quedó vacía: se le devuelve el hueco hasta que acabe el polvo.
                val held = HomeModel.holdPage
                val oldMax = old.items.maxOfOrNull { it.page } ?: 0; val newMax = m.items.maxOfOrNull { it.page } ?: 0
                if (held > 0 && newMax < oldMax && held <= newMax) for (it in m.items) if (it.page >= held) it.page++
                // Las casillas que dejan. En una página que se quedó vacía no hay nada que correr.
                fun left(it: HomeItem) = when (it) { is AppItem -> listOf(it.app); is FolderItem -> it.apps; is WidgetItem -> emptyList() }.let { l -> l.isNotEmpty() && l.all { a -> lost(a) } }
                for (it in old.items) if (it.spanX == 1 && it.spanY == 1 && left(it)) {
                    val page = old.items.filter { o -> o.page == it.page }.firstNotNullOfOrNull { o -> m.twin(o) }?.page ?: continue
                    gaps.add(Reorder.Cell(page, it.col, it.row))
                }
                gaps.sortByDescending { it.row * m.spec.cols + it.col }
            }
            // Con otra carga pendiente, esta pudo empezar antes de que se borrara: se olvida cuando esa llegue, o se iría sin deshacerse.
            if (!reloadPending) uninstalled.clear()
        }
        clockToWidget(m)
        cachedModel = m
        model = m
        home.model = m
        for ((old, app) in m.swaps) {
            android.util.Log.i("Hwalux", "icono cambiado por la app: ${old.substringAfterLast('.')} -> ${app.key.substringAfterLast('.')}")
            Usage.moved(this, old, app.key); home.swapped(old, app)
        }
        if (gaps.isNotEmpty()) { android.util.Log.i("Hwalux", "desinstalar: ${gaps.size} hueco(s)"); home.sliding { for (g in gaps) m.closeGap(g.page, g.col, g.row) } }
        m.save()
        bindWidgetViews(m)
        if (m.newborn) { m.newborn = false; if (drawerMode) HomeSettings.putBool(this, SUGGEST, true) }
        suggestWidgets(-1)
        drawer.setApps(m.allApps)
        home.refresh()
        if (needPage) { needPage = false; home.restorePage(lastPage) }
        // Marca para medir el arranque (logcat: "Fully drawn").
        try { reportFullyDrawn() } catch (_: Throwable) { }
        if (reloadPending) reload() else prepareInBackground(m)
    }

    /** Con el escritorio ya visible: colores de apertura y, una vez, repaso de los iconos. */
    private fun prepareInBackground(m: HomeModel) {
        val night = isNight
        val apps = ArrayList<AppInfo>(m.dock)
        for (a in m.allApps) if (!m.dock.contains(a)) apps.add(a)
        val ctx = applicationContext
        val check = !iconsChecked
        iconsChecked = true
        Thread {
            android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND)
            LaunchColors.prepare(ctx, apps, night)
            if (check && IconStore.revalidate(ctx, createdAt)) runOnUiThread { if (!isDestroyed) reload() }
        }.start()
    }

    /**
     * El reloj de la primera página pasa a ser un widget, en el mismo sitio y del mismo tamaño. Si el
     * sistema no deja ponerlo sin preguntar, se queda dibujado como antes.
     */
    private fun clockToWidget(m: HomeModel) {
        val g = home.gridSpec
        if (g.clockRows == 0 || clockTried) return
        clockTried = true
        val cn = ComponentName(this, ClockWidget::class.java)
        val id = widgetHost.allocateAppWidgetId()
        if (!try { awm.bindAppWidgetIdIfAllowed(id, cn) } catch (_: Throwable) { false }) {
            try { widgetHost.deleteAppWidgetId(id) } catch (_: Throwable) { }
            return
        }
        m.items.add(0, WidgetItem(id, cn, g.cols, g.clockRows).apply { page = 0; col = 0; row = 0 })
        HomeSettings.putBool(this, "clock", false)
        home.applySettings(HomeSettings.load(this))
        lastSpecKey = specKey()
        m.normalize(home.gridSpec)
        m.save()
    }
    private var clockTried = false

    /** Los de la segunda página al empezar: funcionan sin dar ningún permiso. */
    private val firstWidgets get() = listOf(Triple(DayWidget::class.java, 4, 2), Triple(CalendarWidget::class.java, 2, 2), Triple(BatteryWidget::class.java, 2, 2))

    /** Los pone, si Android deja sin preguntar. [first]: el primero, si la persona acaba de aceptarlo; o -1. */
    private fun suggestWidgets(first: Int) {
        val m = model ?: return; val sp = getSharedPreferences(HomeSettings.FILE, MODE_PRIVATE)
        if (first < 0 && !sp.getBoolean(SUGGEST, false)) return
        var n = 0
        for ((i, x) in firstWidgets.withIndex()) {
            val cn = ComponentName(this, x.first); val given = i == 0 && first >= 0
            val id = if (given) first else widgetHost.allocateAppWidgetId()
            val w = if (given || try { awm.bindAppWidgetIdIfAllowed(id, cn) } catch (_: Throwable) { false }) WidgetItem(id, cn, x.second.coerceAtMost(m.spec.cols), x.third) else null
            if (w == null || !m.placeFree(w, 1)) { try { widgetHost.deleteAppWidgetId(id) } catch (_: Throwable) { }; if (w == null) break else continue }
            m.items.add(w); createWidgetView(w); n++
        }
        if (n == 0) return
        sp.edit().remove(SUGGEST).apply(); m.save(); home.refresh()
        android.util.Log.i("Hwalux", "widgets sugeridos: $n")
    }

    /** Una sola vez, ya como inicio y con la bienvenida vista: Android tiene que preguntar antes de dejar poner widgets. */
    private val askWidgets = Runnable {
        val sp = getSharedPreferences(HomeSettings.FILE, MODE_PRIVATE)
        if (!resumedNow || isFinishing || home.isEditing || !sp.getBoolean(SUGGEST, false) || Tour.pending(this) || !Safety.isHome(this)) return@Runnable
        sp.edit().remove(SUGGEST).apply()
        GlassConfirm.show(this, home.dark, L("Widgets para empezar", "Widgets to start with"),
            L("«Tu día», calendario y batería en tu segunda página. Android te preguntará si Hwalux puede poner widgets: marca «Permitir siempre» para no repetirlo.\n\nSe quitan manteniéndolos pulsados.",
              "“Your day”, calendar and battery on your second page. Android will ask whether Hwalux can add widgets: tick “Always allow” so it won’t ask again.\n\nTouch and hold one to remove it."),
            L("Añadir", "Add"), false) {
            val id = widgetHost.allocateAppWidgetId(); suggested = id
            try {
                @Suppress("DEPRECATION")
                startActivityForResult(Intent(AppWidgetManager.ACTION_APPWIDGET_BIND).putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id)
                    .putExtra(AppWidgetManager.EXTRA_APPWIDGET_PROVIDER, ComponentName(this, firstWidgets[0].first)), REQ_SUGGEST)
            } catch (_: Throwable) { widgetHost.deleteAppWidgetId(id); suggested = -1 }
        }
    }
    private var suggested = -1

    /** Una vez en la vida, con el escritorio tranquilo: ver [Donate.due]. */
    private val askSupport = Runnable {
        if (!resumedNow || isFinishing || home.isEditing || drawer.isOpen || side.isOpen || !hasWindowFocus() || Tour.pending(this) || !Donate.due(this) || !Safety.isHome(this)) return@Runnable
        Donate.done(this)
        GlassConfirm.show(this, home.dark, L("Gracias por usar Hwalux", "Thanks for using Hwalux"),
            L("Ya llevas una semana con él. Hwalux es gratis, de código abierto y no tiene anuncios.\n\nSi te gusta, puedes ayudar a que siga creciendo con lo que gustes. No desbloquea nada: ya lo tienes todo.\n\nNo te lo volveré a pedir.",
              "You’ve been using it for a week. Hwalux is free, open source and has no ads.\n\nIf you like it, you can help it keep growing with any amount. It doesn’t unlock anything: you already have it all.\n\nI won’t ask again."),
            L("Apoyar", "Support"), false, other = Pair(L("Ahora no", "Not now")) { }) {
            if (!Donate.open(this, Donate.KOFI)) Notice.show(this, Donate.KOFI.removePrefix("https://"), true)
        }
    }

    /** Encendido por la persona: una vez al día, con el escritorio fuera de la vista. */
    private fun freshen() {
        val sp = getSharedPreferences(HomeSettings.FILE, MODE_PRIVATE); val now = System.currentTimeMillis()
        if (!drawerMode || !sp.getBoolean(FRESH, false) || loading || home.isEditing || now - sp.getLong("first_page_at", 0L) in 0L..DAY_MS) return
        val m = model ?: return
        sp.edit().putLong("first_page_at", now).apply()
        val n = m.freshenFirst(); android.util.Log.i("Hwalux", "primera página: $n cambio(s)")
        if (n > 0) home.refresh()
    }

    private fun bindWidgetViews(m: HomeModel) {
        val keep = HashSet<Int>()
        for (w in m.widgets()) for (id in w.allIds()) {
            keep.add(id)
            if (!home.rebindWidget(w, id)) createWidgetView(w, id)
        }
        for (id in home.widgetIds()) if (!keep.contains(id)) home.removeWidgetView(id)
    }

    override fun recreateWidget(id: Int) = rebuildWidget(id)

    private val rebuildWidget: (Int) -> Unit = { id ->
        val w = model?.widgets()?.firstOrNull { it.allIds().contains(id) }
        if (w != null && !isDestroyed) { createWidgetView(w, id); home.refresh() }
        else if (!isDestroyed && side.has(id)) side.recreate(id)
    }

    private fun createWidgetView(w: WidgetItem, id: Int = w.widgetId) {
        val info = awm.getAppWidgetInfo(id) ?: return
        try {
            val v = widgetHost.createView(applicationContext, id, info)
            home.setWidgetView(w, id, v)
        } catch (_: Throwable) {
            home.setWidgetView(w, id, WidgetGuard.errorView(this))
        }
    }

    /** Salir con «atrás» de algo que se veía sobre el bloqueo no pasa por [onNewIntent]. */
    private val stillLocked = Runnable { LockActivity.homeLocked(this) }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        // Lo trae el reloj del bloqueo al irse, no el botón de inicio: se queda como estaba.
        if (intent.getBooleanExtra(LockActivity.QUIET, false)) return
        if (LockActivity.homeLocked(this)) return
        // Llega con la app en el dedo: ni se cambia de página ni se cierra nada.
        if (home.held) return
        splitAt = 0L
        // Botón/gesto de inicio estando ya en el escritorio. Si volvemos de una app,
        // nos quedamos en la página desde la que se abrió.
        // Inicio pulsado desde otra pantalla (app, Información de la app, ajustes…): volvemos
        // a la página donde estabas. Solo si ya estabas en el escritorio va a la página 1.
        // (Estando delante, Android pausa la actividad justo antes de llamar aquí: cuenta si llegó a pararse.)
        if (launchedApp || away || RecentsGesture.browsing) return
        if (lockAway.on) { lockAway.leave(); return }
        endNaming(); addSheet?.close(); notesSheet?.close()
        val menu = home.isMenuOpen
        if (menu) home.dismissMenu()
        when {
            drawer.isOpen -> drawer.close()
            side.isOpen -> side.close()
            home.isFolderOpen -> home.closeFolder()
            !menu -> { home.stopResize(); home.goToPage(0) }
        }
    }

    /** Se vuelve de una app con el escenario por encima. */
    private var hiddenBack = false
    /** El sistema anima el cambio entre pantallas; con esa escala a 0 no hay nada que tapar. */
    private val systemMoves: Boolean get() = try {
        android.provider.Settings.Global.getFloat(contentResolver, android.provider.Settings.Global.TRANSITION_ANIMATION_SCALE, 1f) > 0f
    } catch (_: Throwable) { true }

    override fun onStart() {
        super.onStart()
        RecentsGesture.turnDone()
        // Con «atrás» es la app la que se va, y el sistema mete el escritorio de lado sin que se le pueda pedir otra cosa: se veían su
        // animación y, a la vez, la ventana volviendo a su icono. El escenario enseña solo la segunda, desde antes de que empiece la otra.
        val calm = !home.held && isHome && !RecentsGesture.openingNotice && !RecentsGesture.browsing && !LockActivity.present && systemMoves
        // Abierta desde un aviso o desde otra app: Hwalux no la lanzó, pero la vuelta es la misma.
        // También si la lanzó Hwalux pero no quedó ventana que recoger, salvo que se haya elegido la animación del sistema.
        val lost = !launchedApp || !home.windowShown && !systemOpens
        val seen = if (calm && lost && !splitOpen) RecentsGesture.appSince(leftAt) else null
        if (seen != null && model?.let { home.adopt(seen, it.allApps) } == true) { launchedApp = true; lockedAway = false }
        hiddenBack = calm && (launchedApp && home.windowShown || seen != null) && RecentsGesture.coverBack(this, !home.windowShown)
        // Al volver de una app, los widgets se actualizan después de la animación de vuelta
        // (si no, todos se redibujan a la vez justo durante la animación).
        // Al desbloquear, igual: primero la entrada del escritorio y luego los widgets.
        home.removeCallbacks(stopWidgets)
        fromLock = lockedAway && !launchedApp; lockedAway = false
        if (launchedApp || home.held) home.postDelayed(startWidgets, 480L)
        else if (fromLock) home.postDelayed(startWidgets, 1250L)
        else startWidgets.run()
        arrived = false
        if (fromLock && LockActivity.parting) arrive()
        if (launchedApp || home.held) {
            if (android.os.Build.VERSION.SDK_INT >= 34) overrideActivityTransition(OVERRIDE_TRANSITION_OPEN, 0, 0)
            @Suppress("DEPRECATION")
            overridePendingTransition(0, 0)
        }
    }

    // ---------------- Gesto de subir desde la barra (lo recoge RecentsGesture) ----------------

    val inFront: Boolean get() = resumedNow
    private var shownAt = 0L
    /** El escritorio ha estado delante en algún momento después de [t]. */
    fun shownSince(t: Long) = shownAt >= t
    /** Se acaba de abrir una app y ya crece, aunque el sistema aún no la haya puesto delante: con prisa, el dedo llega antes que ella. */
    val goingAway: Boolean get() = resumedNow && launchedApp && home.isLaunching
    private var tappedAt = 0L
    fun openedSince(t: Long) = tappedAt >= t

    /** Lo que se dibuja mientras el dedo lleva la app: el escritorio con su ventana encima; null si no se puede. */
    /** El icono de una app, como se ve en el escritorio. */
    fun iconOf(pkg: String, door: android.content.ComponentName?) = model?.allApps?.let { l -> l.firstOrNull { it.component == door } ?: l.firstOrNull { it.component.packageName == pkg } }?.icon
    fun holdApp(pkg: String?, shot: android.graphics.Bitmap, bare: Boolean): View? {
        val m = model ?: return null
        if (resumedNow || home.width == 0 || home.isMenuOpen) return null
        foldStale()
        home.hold(pkg, shot, bare, m.allApps)
        if (drawer.isOpen) drawer.launching = home.windowApp
        setApart(true)
        return root
    }
    fun dragApp(dx: Float, up: Float) = home.dragHeld(dx, up)
    fun releaseApp(vx: Float, vy: Float) = home.releaseHeld(vx, vy)
    fun cancelApp(done: Runnable) = home.cancelHeld(done)
    fun dropApp() = home.dropHeld()
    /** Hacia la vista de recientes: la ventana va a su tarjeta; luego el escritorio se desvanece y ella no. */
    fun cardApp(centered: Boolean, response: Float = 0.36f) = home.toCard(centered, response)
    /** Pide la ventana real y las recientes de EMUI, si la opción está encendida: ver [NativeOpen.peek]. */
    fun peekRecents(pkg: String, took: (Boolean) -> Unit, landed: () -> Unit, lost: () -> Unit): Boolean {
        val card = android.graphics.RectF(); val corner = home.cardPlace(card)
        return NativeOpen.peek(pkg, home.width, home.height, home.insetTop, home.insetBottom, card, corner, home.pace, took, landed, lost)
    }
    fun floatApp() = home.floatHeld()
    fun endFloat() = home.endFloat()
    val floating: Boolean get() = home.floating
    fun setApart(on: Boolean) { home.apart = on; if (drawer.isOpen) drawer.invalidate(); if (side.isOpen) side.invalidate() }
    /** Tras un buen rato fuera se vuelve al escritorio, no al cajón ni al panel. */
    private fun foldStale() {
        if (SystemClock.uptimeMillis() - leftAt <= DRAWER_KEEP_MS) return
        if (drawer.isOpen) { drawer.launching = null; drawer.close(false) }
        if (side.isOpen) side.close(false)
    }
    fun drawApart(c: android.graphics.Canvas) = home.drawApart(c)
    val deskStill: Boolean get() = home.deskStill
    /** Hacia las recientes desde el escritorio: lo que dibuja el escenario mientras llegan, y cuánto se aleja el escritorio. */
    val homeRoot: View get() = root
    fun windowHole(out: RectF) = home.windowHole(out)
    val windowRadius: Float get() = home.windowRadius
    fun windowGone() = home.windowGone()
    fun windowShape(out: RectF) = home.windowShape(out)
    /** La app crece con su última imagen, y no con un color. */
    val growing: Boolean get() = home.growing
    val growPicture: android.graphics.Bitmap? get() = home.growPicture
    /** Lo mismo cuando lo que crece es la ventana de verdad: cómo se dejó esa app, para cogerla al vuelo sin hacerle una foto. */
    val flownPicture: android.graphics.Bitmap? get() = flown?.takeIf { NativeOpen.flies && !it.isRecycled && home.midLaunch }
    private var flown: android.graphics.Bitmap? = null
    val heldPicture: android.graphics.Bitmap? get() = home.heldPicture
    val picAlpha: Float get() = home.picAlpha
    val picSharp: Float get() = home.picSharp
    val bare: Boolean get() = home.bare
    /** La hora y la batería van en blanco sobre el fondo. */
    var lightIcons = true
        private set
    val barHeight: Int get() = home.insetTop
    /** Lo que hay detrás de la barra de estado: si cambia, una imagen suya ya no vale. */
    fun barLook() = "${drawer.isOpen} ${side.isOpen} ${home.behindBar()}"
    val lifted: Float get() = home.lift
    fun liftHome(p: Float) = home.liftTo(p)
    fun dropLift() = home.liftDone()
    /** El cajón o el panel de widgets están delante del escritorio. */
    val layerOpen: Boolean get() = drawer.isOpen || side.isOpen
    fun closeLayer() { if (drawer.isOpen) drawer.close() else if (side.isOpen) side.close() }
    fun dropToHome() { if (home.held && home.windowStill) { launchedApp = false; home.playReturn() } }

    private val recentRow = Runnable { if (!drawer.isOpen) drawer.refreshRecent() }

    /**
     * EMUI puede apagar el servicio de accesibilidad al reiniciar o al actualizarse. Si estaba encendido y no lo apagó la persona,
     * se avisa una vez por arranque.
     */
    private val serviceCheck = Runnable {
        if (!resumedNow || isFinishing || Tour.pending(this) || !Edition.huawei) return@Runnable
        val sp = getSharedPreferences(HomeSettings.FILE, MODE_PRIVATE)
        if (!sp.getBoolean(RecentsGesture.EXPECTED, false) || RecentsGesture.isOn(this)) return@Runnable
        val boot = try { Settings.Global.getInt(contentResolver, Settings.Global.BOOT_COUNT) } catch (_: Throwable) { 0 }
        if (sp.getInt("service_warned", -1) == boot) return@Runnable
        sp.edit().putInt("service_warned", boot).apply()
        GlassConfirm.show(this, home.dark, L("El servicio de Hwalux se apagó", "Hwalux’s service is off"),
            L("Estaba encendido y el teléfono lo apagó, quizá al reiniciar. Sin él no funcionan el gesto de la barra, las apps recientes del cajón ni lo demás que lo usa (reloj del bloqueo, doble toque, cápsula de música).\n\nEnciéndelo en Accesibilidad → Apps instaladas → Hwalux Launcher. No lee textos ni lo que escribes.",
              "It was on and the phone turned it off, maybe on restart. Without it the bar gesture, the recent apps in the drawer and everything else that uses it (lock clock, double tap, music capsule) don’t work.\n\nTurn it on in Accessibility → Installed apps → Hwalux Launcher. It doesn’t read text or what you type."),
            L("Ir a Accesibilidad", "Go to Accessibility"), false,
            other = L("No volver a avisar", "Don’t remind me") to { sp.edit().putBoolean(RecentsGesture.EXPECTED, false).apply() }) {
            try { RecentsGesture.openSettings(this) } catch (_: Throwable) { }
        }
    }

    /** De vuelta de una app en pausa: el servicio se enciende cuando el escritorio ya está quieto. */
    private val wakeService = object : Runnable { override fun run() {
        if (!resumedNow || isDestroyed) return
        // Solo se espera a que la ventana acabe de llegar. Una carpeta abierta no cuenta: el banco puede estar dentro de ella.
        if ((home.isLaunching || home.returning) && SystemClock.uptimeMillis() - shownAt < 3000L) { home.postDelayed(this, 150L); return }
        if (Pause.auto(this@HomeActivity)) Pause.wake(this@HomeActivity) else Pause.remind(this@HomeActivity, home.dark)
    } }

    private val startWidgets = Runnable { try { widgetHost.startListening() } catch (_: Throwable) { } }

    private val stopWidgets = Runnable { try { widgetHost.stopListening() } catch (_: Throwable) { } }
    override fun onStop() {
        home.removeCallbacks(askWidgets); home.removeCallbacks(askSupport); freshen()
        away = true; entered = false; barCame = false; barComing = false; splitAt = 0L
        lockAway.drop()
        lockedAway = !getSystemService(android.os.PowerManager::class.java).isInteractive ||
            getSystemService(android.app.KeyguardManager::class.java).isKeyguardLocked
        behindLock = lockedAway || LockActivity.present
        // Al desbloquear entra el escritorio, no el panel.
        if (lockedAway && side.isOpen && !launchedApp) side.close(false)
        home.removeCallbacks(notCovered)
        if (aside) { aside = false; home.stepBack() }
        else if (leftFrom >= 0 && !launchedApp && !lockedAway) { home.openedFrom(leftFrom, windowColor(null)); launchedApp = home.windowShown }
        leftFrom = -1
        home.removeCallbacks(startWidgets); home.removeCallbacks(stopWidgets)
        // La app ya nos tapa, pero su ventana aún crece en el escenario: soltar los widgets espera a que acabe.
        if (home.isLaunching) home.postDelayed(stopWidgets, 750L) else stopWidgets.run()
        super.onStop()
    }

    private var resumedNow = false
    /** Otra pantalla nos tapó del todo desde la última vez que estuvimos delante. */
    private var away = false
    /** Nos tapó el bloqueo (no otra app), y se acaba de volver de él. */
    private var lockedAway = false
    private var behindLock = false
    /** Lo que hay justo detrás del reloj del bloqueo es el escritorio, y no una app. */
    val underLock: Boolean get() = !isFinishing && if (away) behindLock else !launchedApp
    /** El reloj del bloqueo se está desvaneciendo encima: el escritorio ya ha empezado a salir, aún sin ser lo de delante. */
    private var arrived = false
    private fun arrive() {
        arrived = true
        fast.roll(true); home.removeCallbacks(calm); home.postDelayed(calm, 1500L)
        val held = home.holdRise()
        LockActivity.homeComing()
        waitedFrom = SystemClock.uptimeMillis(); litAfter = if (waitedFrom - leftAt < 1200L) 340L else 120L
        val meet = object : Runnable {
            override fun run() {
                // Con la huella directa el panel aún se está encendiendo: que no empiece sin que se vea.
                val waited = SystemClock.uptimeMillis() - waitedFrom
                if (LockActivity.quick && waited < 400L && !(display?.state == android.view.Display.STATE_ON && waited > litAfter)) { home.postDelayed(this, 16L); return }
                // Si entretanto se abrió una app (un aviso tocado en el reloj) y ya está volviendo, la entrada y la luz
                // del desbloqueo se quedaron sin su momento: aquí cruzarían la pantalla al terminar la vuelta.
                if (held && !home.returning) enter()
                LockActivity.homeDrawn()
            }
        }
        home.viewTreeObserver.addOnPreDrawListener(object : android.view.ViewTreeObserver.OnPreDrawListener {
            override fun onPreDraw(): Boolean {
                home.viewTreeObserver.removeOnPreDrawListener(this)
                // Con el primer cuadro hecho empiezan los dos a la vez. El margen es para el sistema: al enseñar el escritorio
                // pone un momento su fondo casi blanco, y el reloj aún tiene que taparlo del todo.
                home.viewTreeObserver.registerFrameCommitCallback { home.postDelayed(meet, 40L) }
                return true
            }
        })
        home.invalidate()
    }
    private var fromLock = false
    /** Con la huella el escritorio está listo unas décimas antes de que el panel se encienda: la luz espera a que se vea. */
    private var waitedFrom = 0L
    /** Bloquear y desbloquear enseguida: el panel aún se estaba apagando y tarda más en volver (unos 370 ms frente a 90). */
    private var litAfter = 120L
    private lateinit var fast: FastRoll
    private val calm = Runnable { fast.roll(false) }
    private val whenLit = object : Runnable {
        override fun run() {
            if (!resumedNow) return
            val waited = SystemClock.uptimeMillis() - waitedFrom
            val lit = display?.state == android.view.Display.STATE_ON && waited > litAfter
            if (home.returning) return
            if (lit || waited > 400L) enter() else home.postDelayed(this, 16L)
        }
    }
    /** El escritorio nace: con la huella, desde el lector y con su luz; si no, de arriba abajo con el recorrido de siempre. */
    private fun enter() {
        val style = if (LockActivity.byTouch) getSharedPreferences(HomeSettings.FILE, MODE_PRIVATE).getInt("unlock_touch", 0) else 0
        // «Ninguna»: con la huella, el escritorio aparece ya en su sitio. El recorrido de luz tiene su propio interruptor.
        if (style == 2) { home.endRise(); if (waveOn) home.playWave(); return }
        val drop = style == 1
        val touch = drop || waveOn && LockActivity.byTouch
        home.playRise(touch, drop)
        // La Onda ya trae su luz desde el lector. La Gota no, y sin esto el recorrido no salía nunca con la huella.
        if (waveOn && (drop || !touch)) home.playWave()
    }
    private val waveOn: Boolean get() = getSharedPreferences(HomeSettings.FILE, MODE_PRIVATE).getBoolean("unlock_wave", true)

    /** Forma y origen de los iconos con los que se cargó el escritorio. */
    private var iconShape = ""
    private fun iconLook() = "${IconShaper.mode(this)}${IconVault.look(this)}${OwnIcons.look(this)}${IconPacks.lookToday(this)}"

    /** Barras del sistema: 0 integradas (transparentes), 1 translúcidas (bandera de EMUI), 2 del sistema. */
    private fun applySystemBars() {
        val ink = home.darkInk
        if (drawer.dark == ink) drawer.dark = !ink
        side.dark = !ink
        lightIcons = !ink
        SystemBars.apply(this, home.dark, !ink)
        // La barra de abajo no se ve en el escritorio, solo dentro de las apps. El sitio que ocupa se sigue respetando.
        val hide = RecentsGesture.leads(this) && getSharedPreferences(HomeSettings.FILE, MODE_PRIVATE).getBoolean("nav_hide_home", true)
        if (hide != barHidden) window.insetsController?.let { c ->
            barHidden = hide
            // Nunca «de paso» (SHOW_TRANSIENT_BARS_BY_SWIPE): al subir el dedo desde abajo, para cerrar el cajón, el sistema la enseñaba
            // unos segundos con una franja oscura detrás. Así la enseña sin fondo y avisa, y se vuelve a esconder: ver keepBarHidden.
            c.systemBarsBehavior = android.view.WindowInsetsController.BEHAVIOR_DEFAULT
            if (hide) c.hide(WindowInsets.Type.navigationBars()) else c.show(WindowInsets.Type.navigationBars())
        }
    }
    private var barHidden = false
    /** Un gesto desde el borde ha sacado la barra escondida: fuera otra vez, antes de que llegue a verse. */
    private fun keepBarHidden(i: WindowInsets) {
        if (barHidden && i.isVisible(WindowInsets.Type.navigationBars())) home.post(hideAgain)
    }
    private val hideAgain = Runnable { if (barHidden) window.insetsController?.hide(WindowInsets.Type.navigationBars()) }
    /** El servicio que lleva el gesto se encendió o se apagó: la barra se oculta o vuelve. */
    fun serviceChanged() { if (resumedNow) applySystemBars() }

    private val warmUp = object : Runnable {
        override fun run() {
            if (!resumedNow) return
            if (!home.isIdle || drawer.isOpen) { home.postDelayed(this, 700); return }
            warmed = true
            home.warmUp(); drawer.prewarm(); if (home.hasSide) side.prewarm()
            home.postDelayed(warmStage, 600)
        }
    }
    /** Lo mismo con la ventana en la que crecen las apps; el servicio puede tardar algo más en estar. */
    private val warmStage: Runnable = object : Runnable {
        override fun run() {
            if (!resumedNow || stageWarm) return
            if (!home.isIdle || drawer.isOpen || !hasWindowFocus()) { home.postDelayed(this, 700); return }
            stageWarm = RecentsGesture.warm(this@HomeActivity)
        }
    }

    override fun onResume() {
        super.onResume()
        // El que se ve es el que cuenta. Al cerrarse un segundo escritorio se quedaba sin ninguno, y desde ahí los cierres y el
        // desbloqueo los hacía EMUI, a su manera.
        if (current !== this) adopt()
        NativeOpen.renew(this)
        home.removeCallbacks(warmUp); if (!warmed) home.postDelayed(warmUp, 700)
        home.removeCallbacks(warmStage); if (warmed && !stageWarm) home.postDelayed(warmStage, 1300)
        resumedNow = true; away = false; shownAt = SystemClock.uptimeMillis()
        home.removeCallbacks(unstick); home.postDelayed(unstick, 1200L)
        home.removeCallbacks(uncover); home.postDelayed(uncover, 450L)
        home.removeCallbacks(stillLocked); home.postDelayed(stillLocked, 400L)
        wasHome = Safety.isHome(this); if (wasHome) RecentsGesture.homeShown()
        home.removeCallbacks(notCovered); leftFrom = -1
        if (aside) { aside = false; launchedApp = false }
        home.dark = Prefs.isDark(this)
        home.palette = Palettes.index(this)
        val hs = HomeSettings.load(this)
        WidgetTint.sync(this)
        home.applySettings(hs)
        // El tamaño de los iconos y los nombres también mueven los huecos.
        val fit = "${hs.iconDp} ${hs.labels} ${hs.folderLabels}"
        if (fit != lastFit) { if (lastFit.isNotEmpty()) home.regrid(); lastFit = fit }
        home.badgesOn = Badges.enabled(this)
        Badges.ensureConnected(this)
        applySystemBars()
        // 0,75 es lo normal. Rápida dura la mitad, como 0,5 en las opciones de desarrollador: con un 20 % menos no se distinguía. Suave, solo un poco más.
        val sc = when (getSharedPreferences(HomeSettings.FILE, MODE_PRIVATE).getInt("anim_speed", 1)) { 0 -> 0.87f; 2 -> 0.375f; else -> 0.75f }
        home.animScale = sc; drawer.animScale = sc; side.animScale = sc
        home.pageFx = getSharedPreferences(HomeSettings.FILE, MODE_PRIVATE).getInt("page_fx", 0)
        drawer.iconPx = home.iconPx
        drawer.cols = hs.cols
        val dp = getSharedPreferences(HomeSettings.FILE, MODE_PRIVATE)
        drawer.searchBelow = dp.getInt("drawer_search", 1) == 1
        drawer.keyboardFirst = dp.getInt("drawer_keyboard", 0) == 1
        drawer.suggest = dp.getBoolean("drawer_suggest", true)
        val besides = dp.getBoolean(SidePanel.ON, false)
        if (besides != home.hasSide) { home.hasSide = besides; if (besides) home.postDelayed({ if (resumedNow && home.hasSide && home.isIdle) side.prewarm() }, 900L) else side.release() }
        val way = HomeSettings.drawerWay(dp); home.drawerUp = way != 1; home.drawerDown = way != 0; home.hasDrawer = drawerMode
        drawer.recent = dp.getBoolean("drawer_recent", true)
        // Después de la vuelta al escritorio: rehacer la lista en plena animación daría un tirón.
        home.removeCallbacks(recentRow); home.postDelayed(recentRow, 900L)
        home.removeCallbacks(serviceCheck); home.postDelayed(serviceCheck, 2500L)
        home.removeCallbacks(wakeService); if (Pause.resting(this)) home.postDelayed(wakeService, 600L)
        val shape = iconLook()
        if (hs.drawer != drawerMode || shape != iconShape) {
            if (shape != iconShape && iconShape.isNotEmpty()) cachedModel = null
            drawerMode = hs.drawer; home.hasDrawer = hs.drawer; iconShape = shape; reload()
        }
        val sp = getSharedPreferences(HomeSettings.FILE, MODE_PRIVATE)
        if (HomeModel(this).takeRestored()) {
            sp.edit().remove("reset_layout").remove("suggest_layout").commit()
            cachedModel = null; restored = true; side.reload()
            wallVer = -2L
            lastSpecKey = specKey()
            reload()
        } else if (sp.getBoolean("reset_layout", false) || sp.getBoolean("suggest_layout", false)) {
            sp.edit().remove("reset_layout").remove("suggest_layout").commit()
            cachedModel = null
            HomeModel(this).resetLayout()
            lastSpecKey = specKey()
            reload()
        } else {
            val key = specKey()
            if (key != lastSpecKey) {
                lastSpecKey = key
                val m = model
                clockTried = false
                if (m != null) { m.normalize(home.gridSpec); m.save(); clockToWidget(m); bindWidgetViews(m); home.regrid(); home.refresh() }
            }
        }
        if (sp.getBoolean("ask_organize", false)) {
            sp.edit().remove("ask_organize").apply()
            home.post { organizeApps() }
        }
        home.paused = false
        home.palette = Palettes.index(this)
        syncWallpaper()
        checkPhotos()
        home.weather = Weather.current(this)
        if (side.isOpen) side.postDelayed({ side.refresh() }, 900L)
        // Cuando ya se ha visto la vuelta al escritorio: leer el pronóstico y rehacer el widget daba un tirón en plena animación.
        home.removeCallbacks(weatherTick); home.postDelayed(weatherTick, 1800L)
        // La primera vez, pedir la ubicación aproximada para el clima (se puede usar ciudad manual).
        val wp = getSharedPreferences(Weather.FILE, MODE_PRIVATE)
        if (!Tour.pending(this) && Weather.enabled(this) && !Weather.manual(this) && !Weather.hasPermission(this) && !wp.getBoolean("asked", false)) {
            wp.edit().putBoolean("asked", true).apply()
            requestPermissions(arrayOf(android.Manifest.permission.ACCESS_COARSE_LOCATION), REQ_LOC)
        }
        home.removeCallbacks(askWidgets); home.postDelayed(askWidgets, 1600L)
        home.removeCallbacks(askSupport); home.postDelayed(askSupport, 2600L)
        // Desde la vista de recientes la app ya no está a pantalla completa: solo se acerca el escritorio.
        val fromRecents = RecentsGesture.browsing
        RecentsGesture.homeShown(home.held)
        if (home.held) {
            // La ventana ya viene de camino, dibujada por el gesto: aquí solo se toma el relevo.
            wasLaunched = launchedApp; launchedApp = false
            takeOver()
        } else if (launchedApp || fromRecents) {
            launchedApp = false
            // Se vuelve al cajón, a su icono; tras un buen rato fuera, al escritorio.
            foldStale()
            home.playReturn(!fromRecents)
            // El relevo, como con el gesto: cuando el sistema ha terminado de meter el escritorio.
            if (hiddenBack) takeOver()
        } else if (arrived) {
            // Ya está saliendo, bajo el reloj del bloqueo.
        } else if (fromLock) { if (home.holdRise()) { fast.roll(true); home.removeCallbacks(calm); home.postDelayed(calm, 1500L); waitedFrom = SystemClock.uptimeMillis(); litAfter = if (waitedFrom - leftAt < 1200L) 340L else 120L; whenLit.run() } else home.playReturn(false) }
        fromLock = false; hiddenBack = false
        PowerSave.watch(this) { if (home.saver) tilt.stop() else tilt.start(); home.invalidate() }
        if (!home.saver) tilt.start()
        home.invalidate()
    }

    /**
     * El gesto sigue dibujando la vuelta en su ventana mientras el sistema reserva la memoria de esta, en otro
     * hilo. Pintar antes de que acabe deja parados a los dos: tras la cámara eran hasta 150 ms, en plena animación.
     */
    private fun takeOver() {
        barCurrent = false
        val tree = home.viewTreeObserver
        tree.addOnPreDrawListener(object : android.view.ViewTreeObserver.OnPreDrawListener {
            private var since = 0L
            override fun onPreDraw(): Boolean {
                val now = SystemClock.uptimeMillis()
                if (since == 0L) since = now
                // Con la app viva en el dedo, en cambio, Android no la entrega hasta que esto esté pintado.
                if (resumedNow && home.held && !NativeOpen.holding && now - since < TAKE_OVER_MS) return false
                home.viewTreeObserver.removeOnPreDrawListener(this)
                // Este dibujo se queda quieto un rato (ver waitUnder): si la ventana que vuelve pisa la barra de estado, no se puede enseñar.
                barCurrent = !(home.windowShape(under) && under.top < barHeight + 8f * resources.displayMetrics.density)
                home.viewTreeObserver.registerFrameCommitCallback { home.post { RecentsGesture.homeDrawn() } }
                waitUnder()
                return true
            }
        })
    }

    /** El sistema está devolviendo la barra de estado, y si ya lo ha hecho desde que se volvió. */
    var barComing = false
        private set
    var barCame = false
        private set
    private fun watchBarBack(v: android.view.View) = v.setWindowInsetsAnimationCallback(object : android.view.WindowInsetsAnimation.Callback(DISPATCH_MODE_CONTINUE_ON_SUBTREE) {
        private fun mine(a: android.view.WindowInsetsAnimation) = a.typeMask and WindowInsets.Type.statusBars() != 0
        override fun onPrepare(a: android.view.WindowInsetsAnimation) { if (mine(a)) barComing = true }
        override fun onProgress(i: WindowInsets, all: MutableList<android.view.WindowInsetsAnimation>) = i
        override fun onEnd(a: android.view.WindowInsetsAnimation) { if (mine(a)) { barComing = false; barCame = true; android.util.Log.i("Hwalux", "barra de estado de vuelta"); home.post { RecentsGesture.barArrived() } } }
    })

    private val live = RectF()
    val liveAlpha: Float get() = home.liveAlpha
    fun drawLiveHaze(c: android.graphics.Canvas) = home.drawLiveHaze(c)
    /** La ventana de verdad ya no hace falta: lo poco que quede lo sigue dibujando su imagen. */
    fun endLive() { home.alive = false; if (NativeOpen.holding) NativeOpen.giveBack { heldBack() } else NativeOpen.arrived() }
    /** La app se quedó: el escritorio solo pasó por detrás, y sigue recordando desde dónde se abrió. */
    fun heldBack() { if (wasLaunched) launchedApp = true; wasLaunched = false }
    private var wasLaunched = false
    val liveNow: Boolean get() = home.alive
    /** Se tapa con su imagen, sin soltarla aún. */
    fun coverLive() { home.alive = false; RecentsGesture.frame() }
    /** La ventana de [pkg] sigue viva en el dedo, si la opción está encendida: ver [NativeOpen.hold]. */
    fun holdLive(pkg: String, lost: (Boolean) -> Unit): Boolean {
        if (!isHome || resumedNow || !home.held || home.closingHeld || splitOpen || home.windowWidget >= 0 || !home.windowShape(live)) return false
        wasLaunched = false
        return NativeOpen.hold(pkg, home.width, home.height, live, home.windowRadius, {
            if (home.held && NativeOpen.holding || home.worthLive) { home.alive = true; home.invalidate(); RecentsGesture.frame() } else NativeOpen.arrived()
        }, lost)
    }
    /** Al escritorio con la ventana de [pkg] viva hasta su icono, si la opción está encendida: ver [NativeOpen.leave]. */
    fun leaveLive(pkg: String, stay: () -> Unit): Boolean {
        if (!isHome || resumedNow || !home.closingHeld || home.windowWidget >= 0 || !home.windowShape(live)) return false
        return NativeOpen.leave(pkg, taskId, home.width, home.height, live, home.windowRadius, {
            if (home.worthLive) { home.alive = true; home.invalidate(); RecentsGesture.frame() } else NativeOpen.arrived()
        }, stay)
    }

    private val under = RectF()
    /** En la franja de la barra de estado, lo que esta ventana tiene dibujado es lo de ahora, sin restos de la app que vuelve a su icono. */
    var barCurrent = true
        private set

    /**
     * El gesto sigue encima un poco más (ver OVERLAP_MS) y lo tapa todo: pintar también aquí era hacer dos escritorios por cuadro
     * en plena vuelta. Tras el primero, esta ventana espera y retoma unos cuadros antes de quedarse a la vista.
     */
    private fun waitUnder() {
        var from = SystemClock.uptimeMillis()
        waitWhile({ home.post { barCurrent = true; RecentsGesture.homeFresh() } }) {
            if (NativeOpen.holding) from = SystemClock.uptimeMillis()
            resumedNow && home.returning && RecentsGesture.onTop && (SystemClock.uptimeMillis() - from).let { it < UNDER_MS || !entered && it < ENTER_MAX_MS }
        }
    }

    /**
     * El sistema ya ha terminado de meter esta ventana. Hay teléfonos (visto en un Pura 90s Pro Max) en los que la desliza desde la
     * derecha más despacio de lo que tarda la app en volver a su icono: el gesto no se quita de encima hasta entonces.
     */
    var entered = false
        private set
    override fun onEnterAnimationComplete() {
        super.onEnterAnimationComplete()
        if (entered) return
        entered = true; home.invalidate()
        RecentsGesture.homeEntered()
    }

    /** Hacia las recientes desde aquí: el escenario ya enseña el escritorio alejándose, y esta ventana lo repetía debajo en cada cuadro. */
    fun waitForRecents() = waitWhile { RecentsGesture.homeAway && RecentsGesture.onTop }

    /** [drawn]: ya se ha vuelto a dibujar. */
    private fun waitWhile(drawn: (() -> Unit)? = null, hidden: () -> Boolean) {
        home.viewTreeObserver.addOnPreDrawListener(object : android.view.ViewTreeObserver.OnPreDrawListener {
            override fun onPreDraw(): Boolean {
                if (hidden()) return false
                home.viewTreeObserver.removeOnPreDrawListener(this)
                if (drawn != null) home.viewTreeObserver.registerFrameCommitCallback { drawn() }
                return true
            }
        })
    }

    private var wallVer = -1L

    /** Carga la foto de fondo si cambió (o vuelve a la luz inmersiva). */
    private fun syncWallpaper(done: (() -> Unit)? = null) {
        home.roam = Wallpaper.roams(this)
        home.removeCallbacks(pushWall); if (Wallpaper.stale(this)) home.postDelayed(pushWall, 1600L)
        if (Wallpaper.mode(this) == Wallpaper.MODE_LIGHT) { wallVer = -1L; home.photo = null; applySystemBars(); done?.invoke(); return }
        val v = Wallpaper.version(this)
        if (v == wallVer && home.photo != null) { done?.invoke(); return }
        wallVer = v
        val scene = Wallpaper.mode(this) == Wallpaper.MODE_SCENE
        if (!scene) Wallpaper.takeReady(v)?.let { b -> Wallpaper.share(v, b); home.made = false; home.photo = b; applySystemBars(); done?.invoke(); return }
        Thread {
            val b = Wallpaper.picture(applicationContext); Wallpaper.share(v, b)
            // Si mientras tanto se eligió otro, este ya no vale.
            runOnUiThread { if (wallVer != v) return@runOnUiThread; home.made = scene; home.photo = b; applySystemBars(); done?.invoke() }
        }.start()
    }

    private val recolor = Runnable { syncWallpaper() }

    /** El principal es también el que el teléfono enseña detrás de las apps recientes: se le da cuando ya no se mueve nada. */
    private val pushWall = object : Runnable {
        override fun run() {
            if (!resumedNow) return
            if (home.held) { home.postDelayed(this, 800L); return }
            Thread { Wallpaper.push(applicationContext) }.start()
        }
    }

    private fun chooseWallpaper(x: Float, y: Float) {
        val list = ArrayList<HomeView.MenuEntry>()
        list.add(e(1, L("Colores de la luz…", "Light colors…")))
        list.add(e(5, L("Fondos de cristal…", "Glass wallpapers…")))
        list.add(e(2, L("Elegir una foto…", "Choose a photo…")))
        if (Wallpaper.mode(this) == Wallpaper.MODE_PHOTO) list.add(e(6, L("Encuadrar la foto…", "Frame the photo…")))
        list.add(e(3, L("Fondo del bloqueo…", "Lock screen wallpaper…")))
        menu(x, y, L("Fondo de pantalla", "Wallpaper"), list) { id ->
            when (id) {
                1 -> PalettePicker.show(this, home.dark, Palettes.index(this), { home.invalidate(); applySystemBars(); home.removeCallbacks(recolor); home.postDelayed(recolor, 160L) }) { i ->
                    Palettes.setIndex(this, i); home.palette = i
                    // Un fondo de cristal se queda y toma los colores nuevos.
                    if (Wallpaper.mode(this) != Wallpaper.MODE_SCENE) Wallpaper.setMode(this, Wallpaper.MODE_LIGHT); syncWallpaper()
                }
                5 -> PalettePicker.scenes(this, home.dark) { i -> if (i < 0) Wallpaper.setMode(this, Wallpaper.MODE_LIGHT) else Wallpaper.setScene(this, i); syncWallpaper() }
                2 -> pickPhoto()
                6 -> FramingActivity.start(this, null, REQ_FRAME)
                // Con el reloj de Hwalux, directo a verlo con su fondo; si no, a los ajustes del fondo.
                3 -> startSafely(if (Edition.hasGesture(this) && LockActivity.wanted(this)) Intent(this, LockEditor::class.java).putExtra(LockEditor.WALL, true)
                    else Intent(this, HomeSettingsActivity::class.java).putExtra(HomeSettingsActivity.LOCK_WALL, true))
            }
        }
    }

    private fun pickPhoto(code: Int = REQ_PHOTO) {
        val i = Intent(Intent.ACTION_GET_CONTENT).setType("image/*").addCategory(Intent.CATEGORY_OPENABLE)
        try {
            @Suppress("DEPRECATION")
            startActivityForResult(Intent.createChooser(i, L("Elige una foto", "Choose a photo")), code)
        } catch (_: Throwable) { toast(L("No hay galería disponible", "No gallery available")) }
    }

    private val weatherTick = object : Runnable {
        override fun run() {
            home.removeCallbacks(this)
            // Sin el escritorio delante el teléfono no da la ubicación; al volver se ejecuta de nuevo.
            if (!resumedNow) return
            Weather.refreshIfNeeded(this@HomeActivity, Runnable {
                runOnUiThread { home.weather = Weather.current(this@HomeActivity); home.invalidate() }
            })
            WeatherWidget.update(this@HomeActivity)
            Updates.refreshIfNeeded(this@HomeActivity)
            home.postDelayed(this, 15 * 60 * 1000L)
        }
    }

    /** Los eventos para el widget de calendario. Si ya se negó del todo, Android no vuelve a preguntar: se abren los permisos de la app. */
    fun askCalendar() {
        val sp = getSharedPreferences(HomeSettings.FILE, MODE_PRIVATE); val what = android.Manifest.permission.READ_CALENDAR
        if (sp.getBoolean("cal_asked", false) && !shouldShowRequestPermissionRationale(what)) {
            try { startActivity(Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, android.net.Uri.fromParts("package", packageName, null))) } catch (_: Throwable) { }
            return
        }
        requestPermissions(arrayOf(what), REQ_CAL)
    }

    /** La zona para el widget de mapas. Si ya se negó del todo, igual que con el calendario. */
    fun askPlace() {
        val sp = getSharedPreferences(HomeSettings.FILE, MODE_PRIVATE); val what = android.Manifest.permission.ACCESS_COARSE_LOCATION
        if (sp.getBoolean("loc_asked", false) && !shouldShowRequestPermissionRationale(what)) {
            try { startActivity(Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, android.net.Uri.fromParts("package", packageName, null))) } catch (_: Throwable) { }
            return
        }
        requestPermissions(arrayOf(what), REQ_LOC)
    }

    private var afterPhotos: (() -> Unit)? = null
    /** Había permiso de fotos la última vez que se miró. */
    private var hadPhotos: Boolean? = null

    /** Las fotos para el widget de Galería. [then] sigue también tras un no. Negado del todo, con [insist] se abren los permisos de la app. */
    private fun askPhotos(insist: Boolean, then: () -> Unit) {
        val asked = getSharedPreferences(HomeSettings.FILE, MODE_PRIVATE).getBoolean("media_asked", false)
        if (insist && asked && !shouldShowRequestPermissionRationale(WidgetPhotos.ASK[0])) {
            try { startActivity(Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, android.net.Uri.fromParts("package", packageName, null))) } catch (_: Throwable) { }
            return
        }
        afterPhotos = then
        requestPermissions(WidgetPhotos.ASK, REQ_MEDIA)
    }

    /** El widget de Galería quiere pedir el permiso por su cuenta: se pide aquí, y luego se abre lo que buscaba. */
    fun photosForWidget(i: Intent): Boolean {
        if (!resumedNow || WidgetPhotos.allowed(this)) return false
        val next = WidgetPhotos.wanted(i) ?: return false
        askPhotos(true) { if (WidgetPhotos.allowed(this)) try { startActivity(next) } catch (_: Throwable) { toast(L("No se pudo abrir", "Couldn’t open it")) } }
        return true
    }

    /** Al dar el permiso, aquí o en los ajustes del teléfono: los de Galería ya puestos se rehacen, porque no vuelven a buscar. */
    private fun checkPhotos() {
        val now = WidgetPhotos.allowed(this)
        if (now && hadPhotos == false) for (id in try { widgetHost.appWidgetIds } catch (_: Throwable) { IntArray(0) })
            if (WidgetPhotos.isGallery(awm.getAppWidgetInfo(id)?.provider)) rebuildWidget(id)
        hadPhotos = now
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        // Cerrar la pregunta sin contestar no cuenta como un no.
        if (requestCode == REQ_CAL && grantResults.isNotEmpty()) getSharedPreferences(HomeSettings.FILE, MODE_PRIVATE).edit().putBoolean("cal_asked", true).apply()
        if (requestCode == REQ_MEDIA) {
            if (grantResults.isNotEmpty()) getSharedPreferences(HomeSettings.FILE, MODE_PRIVATE).edit().putBoolean("media_asked", true).apply()
            checkPhotos()
            if (!WidgetPhotos.allowed(this)) toast(L("Sin acceso a las fotos, este widget sale vacío. Puedes darlo en Ajustes → Sistema → Permisos", "Without access to photos, this widget stays empty. You can allow it in Settings → System → Permissions"))
            val then = afterPhotos; afterPhotos = null; then?.invoke()
        }
        if (requestCode == REQ_LOC) {
            if (grantResults.isNotEmpty()) getSharedPreferences(HomeSettings.FILE, MODE_PRIVATE).edit().putBoolean("loc_asked", true).apply()
            if (grantResults.isNotEmpty() && grantResults[0] == android.content.pm.PackageManager.PERMISSION_GRANTED) {
                getSharedPreferences(Weather.FILE, MODE_PRIVATE).edit().putLong("next", 0L).apply()
                weatherTick.run()
            } else toast(L("Sin ubicación: elige tu ciudad en Ajustes → Inicio → Clima", "No location: choose your city in Settings → Home → Weather"))
        }
    }

    /** Cuándo se salió del escritorio por última vez. */
    private var leftAt = 0L
    private val TAKE_OVER_MS = 60L
    /** Lo que se espera a una app que se ha quedado sin icono: Android avisa del cambio en torno a un segundo después. */
    private val SWAP_WAIT_MS = 1500L
    /** Menos que OVERLAP_MS: el resto es lo que tiene esta ventana para ponerse al día antes de verse. */
    private val UNDER_MS = 150L
    /** Lo más que se espera a que el sistema diga que terminó ([entered]). */
    val ENTER_MAX_MS = 650L
    private val DRAWER_KEEP_MS = 10 * 60 * 1000L

    // ---------------- Apps abiertas desde un widget ----------------

    /** Acaban de tocar un widget: lo que se abra ahora es suyo. */
    val widgetTapped: Boolean get() = resumedNow && tappedNow() >= 0
    private fun tappedNow() = if (side.isOpen) side.tapped(TAP_MS) else home.tappedWidget(TAP_MS)

    /** Se ha elegido abrir las apps con la animación del sistema. */
    private val systemOpens: Boolean get() = getSharedPreferences(HomeSettings.FILE, MODE_PRIVATE).getInt("open_anim", 0) == 1

    /**
     * Un widget quiere abrir algo: sale de él con la misma animación que un icono. False si debe abrirse sin más. [slides]: el sistema
     * meterá la app de lado aunque se le pida que no.
     */
    fun openFromWidget(pkg: String?, options: Bundle?, slides: Boolean, send: (Bundle?) -> Unit): Boolean {
        if (!widgetTapped || home.isLaunching || splitOpen || drawer.isOpen || home.isMenuOpen) return false
        if (systemOpens) return false
        // El clima nuestro abre la app del tiempo de Huawei: cuál es se sabrá al verla.
        val app = if (pkg == packageName) null else pkg
        // Sin datos, el clima abre nuestros ajustes: su mismo color de partida.
        val color = if (pkg == packageName && Weather.current(this) == null) 0xFF8CA8FA.toInt() else windowColor(app)
        val id = tappedNow()
        val go = Runnable {
            try {
                val o = Bundle(); if (options != null) o.putAll(options)
                o.putAll(ActivityOptions.makeCustomAnimation(this, 0, 0).toBundle())
                send(o)
                @Suppress("DEPRECATION")
                overridePendingTransition(0, 0)
                launchedApp = true
                home.removeCallbacks(neverOpened); home.postDelayed(neverOpened, 3000)
            } catch (t: Throwable) {
                android.util.Log.w("Hwalux", "El widget no pudo abrir", t)
                home.cancelLaunch()
                toast(L("No se pudo abrir", "Couldn’t open it"))
            }
        }
        // Como con los iconos: el crecimiento, por encima de todo. Sin el escenario se veía llegar la app con la animación del sistema.
        val early = getSharedPreferences(HomeSettings.FILE, MODE_PRIVATE).getBoolean("open_early", true) && RecentsGesture.cover(this, go, slides)
        home.playWidget(id, app, color, early, if (early) Runnable { } else go)
        return true
    }

    internal fun windowColor(pkg: String?): Int =
        model?.allApps?.firstOrNull { it.component.packageName == pkg }?.let { LaunchColors.known(it, isNight) }
            ?: if (isNight) 0xFF121316.toInt() else Color.WHITE

    /** Lo que se ve delante, según el servicio del gesto. */
    fun appInFront(pkg: String) = home.appInFront(pkg)
    /** La app que se abrió desde aquí después de [since]; null si no fue así. */
    fun opening(since: Long): String? = if (launchedApp && leftAt > since) home.windowPkg else null
    /** Para el desbloqueo: las cifras del reloj del escritorio en pantalla, y cuánto se ve mientras llega la hora del bloqueo. */
    fun clockDigits(out: android.graphics.RectF, fits: (Int, Int) -> Boolean = { _, _ -> true }) = home.clockDigits(out, fits)
    fun holdClock(a: Float) = home.holdClock(a)

    /** Widget que se tocó justo antes de que algo nos pausara, sin haberlo abierto nosotros. */
    private var leftFrom = -1
    /** Lo que se abrió no nos tapa: la ventana ya se recogió. */
    private var aside = false
    private val notCovered = Runnable {
        if (launchedApp && !resumedNow && !away && home.windowShown) { aside = true; home.stepAside() }
    }

    // ---------------- ¿Seguimos siendo el launcher? ----------------

    private var wasHome = false
    /** Es el launcher del teléfono. */
    val isHome: Boolean get() = wasHome
    private val homeChanged = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) { if (!resumedNow) leaveIfReplaced() }
    }

    /** Otro launcher ocupa nuestro lugar: este escritorio se cierra, o el sistema pasaría por los dos. */
    fun leaveIfReplaced() {
        if (!wasHome || isFinishing || Safety.isHome(this)) return
        wasHome = false
        finishAndRemoveTask()
    }

    /**
     * Última defensa: el escritorio está delante y la ventana de una app (su color o su imagen) sigue
     * llenando la pantalla, quieta. Pasara lo que pasara, se recoge, y queda anotado para buscar la causa.
     */
    /** Recién vuelto al escritorio, con la ventana de la app parada encima y sin abrirse nada: sobra. */
    private val uncover = Runnable {
        if (resumedNow && !launchedApp && !NativeOpen.holding && home.windowStill) {
            note("tapado")
            drawer.launching = null; home.playReturn()
        }
    }
    /** Lo último que se atascó, para saber luego por qué. Sin datos de la persona. */
    fun note(what: String) {
        val s = "${System.currentTimeMillis()} $what resumed=$resumedNow launched=$launchedApp aside=$aside ${home.windowState()}"
        android.util.Log.w("Hwalux", s)
        getSharedPreferences("diag", MODE_PRIVATE).edit().putString("stuck", s).apply()
    }

    private val unstick = object : Runnable {
        private var seen = 0
        override fun run() {
            if (!resumedNow) { seen = 0; return }
            seen = if (home.windowStill && !NativeOpen.holding) seen + 1 else 0
            if (seen >= 3) {
                seen = 0
                val what = "${System.currentTimeMillis()} launched=$launchedApp aside=$aside ${home.windowState()}"
                android.util.Log.w("Hwalux", "Ventana atascada: $what")
                getSharedPreferences("diag", MODE_PRIVATE).edit().putString("stuck", what).apply()
                launchedApp = false; aside = false; drawer.launching = null
                home.playReturn()
            }
            home.postDelayed(this, 1200L)
        }
    }

    /** Si la app pedida nunca llega a aparecer, no quedarse con la pantalla de su color. */
    private val neverOpened = Runnable {
        if (launchedApp && resumedNow) { launchedApp = false; home.playReturn() }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        // Con la ventana delante no hay nada encima; sin ella y aún a la vista, sí.
        home.underWindow = !hasFocus && !isFinishing
    }

    /**
     * EMUI destruye su vista de recientes al apagar la pantalla. La primera vez que se vuelve a pedir desde el escritorio, la crea y
     * ella misma se manda al fondo antes de enseñarse (medido: 44 ms, siempre); el sistema deja entonces oculto casi siempre también
     * el escritorio, que sigue «delante» sin ventana: pantalla negra, y ni Inicio la arregla. Aquí se nota porque dejamos de ser los de
     * arriba y volvemos a serlo enseguida sin pausa (medido: de 34 a 61 ms): abrir cualquier otra cosa sí nos pausa. Pedir las
     * recientes otra vez, ya creadas, las enseña bien.
     */
    private var underAt = 0L
    private var darkTries = 0
    override fun onTopResumedActivityChanged(top: Boolean) {
        super.onTopResumedActivityChanged(top)
        val now = SystemClock.uptimeMillis()
        if (!top) { underAt = now; return }
        if (!resumedNow || underAt == 0L || now - underAt > 250L) return
        underAt = 0L
        darkTries = 0; home.removeCallbacks(relight); home.postDelayed(relight, 60L)
    }
    private val relight = object : Runnable {
        override fun run() {
            if (!resumedNow || darkTries > 0 && hasWindowFocus()) return
            if (!getSystemService(android.os.PowerManager::class.java).isInteractive || getSystemService(android.app.KeyguardManager::class.java).isKeyguardLocked) return
            darkTries++
            val focus = hasWindowFocus(); val asked = RecentsGesture.openRecents()
            note("recientes otra vez=$asked foco=$focus")
            // Si se enseñan, esto queda en pausa y no se repite.
            if (darkTries < 5) home.postDelayed(this, if (asked) 900L else 250L)
        }
    }

    override fun onPause() {
        // Pulsar Inicio en el propio escritorio también quita y devuelve el mando, pero pasando por aquí, a veces en el mismo milisegundo.
        home.removeCallbacks(relight); underAt = 0L
        resumedNow = false; leftAt = SystemClock.uptimeMillis()
        notesSheet?.keep()
        lockAway.paused()
        endNaming()
        home.removeCallbacks(neverOpened); home.removeCallbacks(unstick); home.removeCallbacks(uncover)
        leftFrom = if (launchedApp) -1 else tappedNow()
        if (launchedApp) home.postDelayed(notCovered, 900L)
        lastPage = home.currentPageIndex
        home.removeCallbacks(weatherTick)
        home.paused = true
        if (!LockActivity.parting) { home.endRise(); calm.run() }
        tilt.stop(); PowerSave.unwatch(this)
        super.onPause()
    }

    private val badgeWatch = Runnable { runOnUiThread { home.invalidate() } }
    /** Este es el escritorio con el que tratan el gesto, el reloj del bloqueo, los globos y los widgets. */
    private fun adopt() { current = this; Badges.listener = badgeWatch; WidgetGuard.rebuild = rebuildWidget }

    override fun onDestroy() {
        addSheet?.close(); notesSheet?.close()
        try { unregisterReceiver(packageReceiver) } catch (_: Throwable) { }
        try { getSystemService(android.content.pm.LauncherApps::class.java).unregisterCallback(pinWatch) } catch (_: Throwable) { }
        try { unregisterReceiver(homeChanged) } catch (_: Throwable) { }
        try { unregisterReceiver(profileGone) } catch (_: Throwable) { }
        alive.remove(this)
        if (Badges.listener === badgeWatch) Badges.listener = null
        if (WidgetGuard.rebuild === rebuildWidget) WidgetGuard.rebuild = null
        if (current === this) { current = null; alive.lastOrNull()?.adopt() }
        super.onDestroy()
    }

    // ---------------- HomeView.Host ----------------

    override fun launch(app: AppInfo, bounds: RectF) = launch(app, bounds, false)

    private fun launch(app: AppInfo, bounds: RectF, fromDrawer: Boolean) {
        Unread.opened(app.badge)
        if (home.isLaunching) return
        if (splitOpen) {
            if (fromDrawer) drawer.close(false)
            openWindowed(app, WINDOW_SPLIT_LOW)
            return
        }
        Usage.record(this, app.key); tappedAt = SystemClock.uptimeMillis()
        val useSystem = getSharedPreferences(HomeSettings.FILE, MODE_PRIVATE).getInt("open_anim", 0) == 1
        // Una app de banco elegida: el servicio se apaga antes y ella espera a que Android lo confirme. El crecimiento lo dibuja el escritorio.
        if (Pause.wants(this, app.component.packageName) && Pause.rest(this)) {
            home.removeCallbacks(wakeService)
            if (fromDrawer) { if (!useSystem && drawer.isFullyOpen) drawer.launching = app else drawer.close(false) }
            val until = SystemClock.uptimeMillis() + 700L
            val go = object : Runnable { override fun run() {
                if (isDestroyed) return
                if (!Pause.quiet(this@HomeActivity) && SystemClock.uptimeMillis() < until) home.postDelayed(this, 16L) else startApp(app, bounds, useSystem)
            } }
            if (useSystem) go.run() else home.playLaunch(app, RectF(bounds), LaunchColors.known(app, isNight), fromDrawer, false, null, go)
            return
        }
        // Ya en pausa: sigue así si es otro banco, y se acaba si es cualquier otra app.
        home.removeCallbacks(wakeService)
        if (!Pause.wants(this, app.component.packageName)) Pause.wake(this)

        if (useSystem) {
            if (fromDrawer) drawer.close(false)
            startApp(app, bounds, true)
        } else {
            // EMUI ignora las animaciones personalizadas de launchers de terceros, así que
            // la dibujamos nosotros (con el fondo real de la app) y abrimos sin animación. La app
            // se pide a mitad del crecimiento: mientras arranca, la animación termina.
            if (fromDrawer) { if (drawer.isFullyOpen) drawer.launching = app else drawer.close(false) }
            // Con el servicio encendido, el crecimiento se dibuja por encima de todo y la app se pide ya: carga mientras tanto.
            val last = RecentsGesture.leftAs(app.component)
            val go = Runnable { startApp(app, bounds, false) }
            // El experimento: la ventana de verdad crece por encima de la que se dibuja aquí, con la misma curva. Si no sale, como siempre.
            if (app.shortcut == null && app.user == null && NativeOpen.open(app.component, bounds, home.width, home.height, home.fullCorner, home.pace) { ok -> if (!ok && !isDestroyed) go.run() }) {
                launchedApp = true; flown = last
                home.removeCallbacks(neverOpened); home.postDelayed(neverOpened, 3000)
                home.playLaunch(app, RectF(bounds), LaunchColors.known(app, isNight), fromDrawer, true, null, Runnable { })
                return
            }
            val early = getSharedPreferences(HomeSettings.FILE, MODE_PRIVATE).getBoolean("open_early", true) && RecentsGesture.cover(this, go)
            home.playLaunch(app, RectF(bounds), LaunchColors.known(app, isNight), fromDrawer, early, if (early) last else null, if (early) Runnable { } else go)
        }
    }

    private val isNight: Boolean get() =
        (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES

    private fun startApp(app: AppInfo, bounds: RectF, systemAnim: Boolean) {
        val r = Rect(bounds.left.toInt(), bounds.top.toInt(), bounds.right.toInt(), bounds.bottom.toInt())
        val intent = Intent(Intent.ACTION_MAIN)
            .addCategory(Intent.CATEGORY_LAUNCHER)
            .setComponent(app.component)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
        if (!systemAnim) intent.addFlags(Intent.FLAG_ACTIVITY_NO_ANIMATION)
        intent.sourceBounds = r
        val opts = if (systemAnim) ActivityOptions.makeScaleUpAnimation(home, r.left, r.top, r.width(), r.height())
            else ActivityOptions.makeCustomAnimation(this, 0, 0)
        try {
            if (app.shortcut != null) { if (!Pins.start(this, app, r, opts.toBundle())) throw IllegalStateException() }
            else if (app.user != null) Twins.start(this, app, r, opts.toBundle())
            else SideDoor.start(this, intent, opts.toBundle())
            if (!systemAnim) {
                @Suppress("DEPRECATION")
                overridePendingTransition(0, 0)
            }
            launchedApp = true
            home.removeCallbacks(neverOpened); home.postDelayed(neverOpened, 3000)
        } catch (t: Throwable) {
            home.cancelLaunch()
            Notice.show(this, SideDoor.why(t, app.label))
        }
    }

    /**
     * Hay una app en la mitad de arriba y el escritorio espera debajo la segunda. EMUI no avisa si se
     * deshace la división: se da por terminada al volver a Inicio, al taparnos o si se toca arriba.
     */
    private var splitAt = 0L
        set(v) { field = v; if (v == 0L && splitWaiting) endSplitWait() }
    private val splitOpen: Boolean get() = splitAt != 0L && SystemClock.uptimeMillis() - splitAt < 60_000L
    private var barsTop = 0
    /** El cajón ocupa la mitad libre para elegir la segunda app. */
    private var splitWaiting = false
    private fun splitWait() {
        if (splitAt == 0L || isFinishing) return
        splitWaiting = true
        endNaming(); if (home.isMenuOpen) home.dismissMenu(); if (home.isFolderOpen) home.closeFolder()
        drawer.insetTop = (home.height * SPLIT_FREE).toInt()
        drawer.banner(L("Elige la app de abajo", "Choose the bottom app"), L("Ahora no", "Not now")) { splitAt = 0L }
        drawer.open()
    }
    private fun endSplitWait() {
        splitWaiting = false
        drawer.banner(null); drawer.insetTop = barsTop
        if (drawer.isOpen) drawer.close()
    }

    /** Un toque puede abrir una app: ver [RecentsGesture.sightBar]. Si el dedo se mueve es para pasar de página, y ahí no se pide nada. */
    private val sight = Runnable { sightWait = false; if (resumedNow) RecentsGesture.sightBar(this) }
    private var sightWait = false
    private var sightX = 0f; private var sightY = 0f
    private fun watchTap(e: android.view.MotionEvent) {
        when (e.actionMasked) {
            android.view.MotionEvent.ACTION_DOWN -> { sightX = e.rawX; sightY = e.rawY; sightWait = true; home.removeCallbacks(sight); home.postDelayed(sight, 35L) }
            android.view.MotionEvent.ACTION_MOVE -> if (sightWait && kotlin.math.hypot(e.rawX - sightX, e.rawY - sightY) > 6f * resources.displayMetrics.density) { sightWait = false; home.removeCallbacks(sight) }
            android.view.MotionEvent.ACTION_UP -> if (sightWait) { home.removeCallbacks(sight); sight.run() }
            android.view.MotionEvent.ACTION_CANCEL -> { sightWait = false; home.removeCallbacks(sight) }
        }
    }

    override fun dispatchTouchEvent(e: android.view.MotionEvent): Boolean {
        watchTap(e)
        // Al volver con «atrás» el sistema aún mete esta ventana de lado, tapada por el escenario, y los toques llegan medidos desde ella: con
        // el dedo quieto parecía que iba hacia la izquierda, y deslizar una pila pasaba de página. Cuenta dónde está el dedo en la pantalla.
        val ox = e.rawX - e.x; val oy = e.rawY - e.y
        if ((ox != 0f || oy != 0f) && !isInMultiWindowMode) e.offsetLocation(ox, oy)
        if (splitAt != 0L && e.actionMasked == android.view.MotionEvent.ACTION_DOWN && e.y < home.height * 0.45f &&
            SystemClock.uptimeMillis() - splitAt > 1500L) splitAt = 0L
        // Tocar fuera del nombre termina de escribirlo, sin cerrar la carpeta ni abrir nada.
        if (e.actionMasked == android.view.MotionEvent.ACTION_DOWN) {
            val box = nameBox
            nameTouch = namingOf != null && box != null && !(e.x >= box.left && e.x <= box.right && e.y >= box.top && e.y <= box.bottom)
            if (nameTouch) endNaming()
        }
        if (nameTouch) return true
        return super.dispatchTouchEvent(e)
    }

    /** Abre la app en ventana flotante o en la mitad de arriba; las dos las gestiona EMUI. */
    private fun openWindowed(app: AppInfo, mode: Int) {
        Usage.record(this, app.key)
        splitAt = if (mode == WINDOW_SPLIT) SystemClock.uptimeMillis() else 0L
        // La de arriba ya está puesta: abajo, en vez del escritorio cortado, la lista para elegir la otra.
        if (mode == WINDOW_SPLIT) home.postDelayed({ splitWait() }, 450L)
        val intent = Intent(Intent.ACTION_MAIN)
            .addCategory(Intent.CATEGORY_LAUNCHER)
            .setComponent(app.component)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val opts = ActivityOptions.makeBasic().toBundle() ?: Bundle()
        opts.putInt("android.activity.windowingMode", mode)
        try { if (app.shortcut != null) { if (!Pins.start(this, app, null, opts)) throw IllegalStateException() } else if (app.user != null) Twins.start(this, app, null, opts) else SideDoor.start(this, intent, opts) }
        catch (t: Throwable) { Notice.show(this, SideDoor.why(t, app.label)) }
    }

    override fun stackRotated() { model?.save() }

    override fun widgetResized(widgetId: Int, wPx: Int, hPx: Int) {
        val d = resources.displayMetrics.density
        // Solo avisar al widget si su tamaño cambió de verdad (cada aviso lo hace redibujarse).
        val sp = getSharedPreferences("hwalux_widget_sizes", MODE_PRIVATE)
        val k = "w${widgetId}"
        val v = "${wPx}x$hPx"
        if (sp.getString(k, null) == v) return
        sp.edit().putString(k, v).apply()
        try {
            val sizes = ArrayList<SizeF>()
            sizes.add(SizeF(wPx / d, hPx / d))
            val opts = Bundle()
            opts.putInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, (wPx / d).toInt())
            opts.putInt(AppWidgetManager.OPTION_APPWIDGET_MAX_WIDTH, (wPx / d).toInt())
            opts.putInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, (hPx / d).toInt())
            opts.putInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT, (hPx / d).toInt())
            opts.putParcelableArrayList(AppWidgetManager.OPTION_APPWIDGET_SIZES, sizes)
            awm.updateAppWidgetOptions(widgetId, opts)
        } catch (_: Throwable) { }
    }

    private fun menu(x: Float, y: Float, title: String?, entries: List<HomeView.MenuEntry>, onPick: (Int) -> Unit) {
        home.showMenu(x, y, title, entries, onPick)
    }

    private fun e(id: Int, label: String, danger: Boolean = false, icon: Int = 0) = HomeView.MenuEntry(id, label, danger, icon)
    private fun tile(id: Int, label: String, icon: Int, danger: Boolean = false) = HomeView.MenuEntry(id, label, danger, icon, true)

    /** Accesos directos de la app (solo disponibles si somos el launcher predeterminado). */
    private fun shortcutsOf(app: AppInfo): List<android.content.pm.ShortcutInfo> {
        return try {
            val la = getSystemService(android.content.pm.LauncherApps::class.java)
            if (!la.hasShortcutHostPermission()) return emptyList()
            val q = android.content.pm.LauncherApps.ShortcutQuery()
                .setPackage(app.component.packageName)
                .setQueryFlags(android.content.pm.LauncherApps.ShortcutQuery.FLAG_MATCH_DYNAMIC or
                    android.content.pm.LauncherApps.ShortcutQuery.FLAG_MATCH_MANIFEST)
            val all = la.getShortcuts(q, app.user ?: android.os.Process.myUserHandle()) ?: return emptyList()
            val out = ArrayList<android.content.pm.ShortcutInfo>()
            for (s in all) if (s.isEnabled && (s.activity == null || s.activity == app.component)) out.add(s)
            out.sortWith(Comparator { a, b -> a.rank - b.rank })
            if (out.size > 4) out.subList(0, 4) else out
        } catch (_: Throwable) { emptyList() }
    }

    /** Los iconos de los accesos llegan aparte: pedirlos al abrir el menú retrasaba su salida. */
    private fun shortcutPics(sc: List<android.content.pm.ShortcutInfo>, own: List<HomeView.MenuEntry>) {
        val side = (24f * resources.displayMetrics.density).toInt()
        Thread {
            val la = getSystemService(android.content.pm.LauncherApps::class.java)
            val pics = sc.map { s ->
                try {
                    la.getShortcutIconDrawable(s, resources.displayMetrics.densityDpi)?.let { dr ->
                        val b = android.graphics.Bitmap.createBitmap(side, side, android.graphics.Bitmap.Config.ARGB_8888)
                        dr.setBounds(0, 0, side, side); dr.draw(android.graphics.Canvas(b)); b.prepareToDraw(); b
                    }
                } catch (_: Throwable) { null }
            }
            runOnUiThread { for (i in own.indices) own[i].pic = pics[i]; home.invalidate() }
        }.start()
    }

    override fun longPressApp(app: AppInfo, x: Float, y: Float) {
        val m = model ?: return
        val inFolder = m.folderOf(app)
        val list = ArrayList<HomeView.MenuEntry>()
        val pin = app.shortcut != null
        // Primero lo que coloca la app, luego cómo abrirla y, al final, lo que la quita.
        if (!pin) list.add(tile(5, L("Información", "Info"), G_INFO))
        if (m.isInDock(app)) list.add(tile(1, L("Quitar dock", "Off dock"), G_DOCK)) else list.add(tile(2, L("Al dock", "To dock"), G_DOCK))
        list.add(tile(3, L("Carpeta", "Folder"), G_FOLDER))
        if (inFolder != null) list.add(tile(4, L("Sacar", "Take out"), G_OUT))
        if (!pin && app.user == null && hasWidgets(app)) list.add(tile(11, "Widgets", G_WIDGET))
        if (Edition.huawei) { list.add(tile(8, L("Flotante", "Floating"), G_FLOAT)); list.add(tile(9, L("Dividir", "Split"), G_SPLIT)) }
        // Con cajón de apps, quitarla del escritorio no la desinstala.
        if (drawerMode) list.add(tile(7, L("Quitar", "Remove"), G_REMOVE, true))
        if (pin) list.add(tile(10, if (drawerMode) L("Borrar", "Delete") else L("Quitar", "Remove"), G_TRASH, true)) else if (removable(app)) list.add(tile(6, L("Desinstalar", "Uninstall"), G_TRASH, true))
        // Los accesos de la propia app, con sus iconos.
        val sc = if (pin) emptyList() else shortcutsOf(app)
        val own = sc.mapIndexed { i, s -> HomeView.MenuEntry(100 + i, (s.shortLabel ?: s.longLabel ?: "").toString(), own = true) }
        list.addAll(own)
        if (own.isNotEmpty()) shortcutPics(sc, own)
        // Solo en las de bancos y en las ya elegidas: en las demás estorbaría.
        val rests = app.component.packageName in Pause.apps(this)
        if (!pin && Pause.ready(this) && (rests || Pause.looksLikeBank(app))) list.add(e(12, if (rests) L("No pausar Hwalux aquí", "Don’t pause Hwalux here") else L("Pausar Hwalux aquí", "Pause Hwalux here"), false, G_KEY))
        menu(x, y, app.label, list) { id ->
            if (id == 10) { removePin(app); return@menu }
            if (id == 11) { pickWidget(from = app); return@menu }
            if (id == 12) {
                Pause.set(this, app.component.packageName, !rests)
                if (!rests && !Pause.auto(this) && !Pause.shortcut(this)) home.postDelayed({ if (resumedNow) Pause.guide(this, home.dark) }, 350L)
                Notice.show(this, if (rests) L("El servicio de Hwalux seguirá encendido en ${app.label}", "Hwalux’s service will stay on in ${app.label}") else L("El servicio de Hwalux se apagará al abrir ${app.label} y volverá en el escritorio", "Hwalux’s service will turn off when ${app.label} opens and come back on the home screen"))
                return@menu
            }
            if (id >= 100) {
                try { getSystemService(android.content.pm.LauncherApps::class.java).startShortcut(sc[id - 100], null, ActivityOptions.makeCustomAnimation(this, 0, 0).toBundle()) } catch (_: Throwable) { toast(L("No se pudo abrir el acceso directo", "Couldn’t open the shortcut")) }
                return@menu
            }
            when (id) {
                8 -> { openWindowed(app, WINDOW_FLOAT); return@menu }
                9 -> { openWindowed(app, WINDOW_SPLIT); return@menu }
                1 -> m.unpinFromDock(app, home.currentPageIndex)
                2 -> if (!m.pinToDock(app)) toast(L("El dock admite ${HomeModel.MAX_DOCK} apps", "The dock holds ${HomeModel.MAX_DOCK} apps"))
                3 -> chooseFolder(m, app, x, y)
                4 -> m.takeOutOfFolder(app)
                7 -> { home.dissolve(app, false); home.sliding { m.removeFromDesktop(app, close = true) } }
                5 -> if (app.user != null) Twins.info(this, app) else startSafely(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", app.component.packageName, null)))
                6 -> startSafely(Intent(Intent.ACTION_DELETE, Uri.fromParts("package", app.component.packageName, null)))
            }
            home.refresh()
        }
    }

    override fun longPressFolder(folder: FolderItem, x: Float, y: Float) {
        val m = model ?: return
        val list = ArrayList<HomeView.MenuEntry>()
        if (folder.big) list.add(tile(4, L("Abrir", "Open"), G_FOLDER))
        list.add(tile(1, L("Renombrar", "Rename"), G_EDIT))
        list.add(tile(3, L("Tamaño", "Size"), G_RESIZE))
        list.add(tile(2, L("Deshacer", "Ungroup"), G_APART, true))
        // Los dos estilos, a la vista: se elige mirando.
        if (folder.canNest) {
            list.add(HomeView.MenuEntry(5, L("Iguales", "Same size"), look = LOOK_EVEN, on = !folder.nested))
            list.add(HomeView.MenuEntry(6, L("Grandes y 4", "Large and 4"), look = LOOK_NEST, on = folder.nested))
        }
        menu(x, y, folder.name, list) { id ->
            when (id) {
                5, 6 -> { home.restyle(folder, id == 6); m.save(); return@menu }
                1 -> { renameFolder(folder); return@menu }
                2 -> m.dissolveFolder(folder)
                3 -> home.startResize(folder)
                4 -> { home.openFolder(folder); return@menu }
            }
            m.compactPages()
            home.refresh()
        }
    }

    // ---------------- Cajón ----------------

    override fun drawerDrag(dy: Float, down: Boolean) {
        if (model == null) return
        drawer.dragTo(dy / (home.height * 0.45f), down)
    }

    override fun drawerRelease(open: Boolean, velocity: Float) {
        if (!drawer.isOpen && !open) { drawer.close(false); return }
        drawer.settle(open, velocity / (home.height * 0.45f))
    }

    /** El escritorio se desenfoca y se aleja un poco detrás del cajón de cristal. */
    override fun openDrawer() { if (model != null && drawerMode) drawer.open(home.drawerDown && !home.drawerUp) }
    // ---------------- Panel de widgets ----------------

    override fun sideDrag(dx: Float) { if (model != null) side.dragTo(dx / home.width.coerceAtLeast(1)) }
    override fun sideRelease(open: Boolean, velocity: Float) { if (side.isOpen || open) side.settle(open, velocity / home.width.coerceAtLeast(1)) else side.close(false) }
    override fun openSide() { if (model != null && home.hasSide) side.open() }
    override fun sideProgress(p: Float) { home.drawerAmt = p.coerceIn(0f, 1f) }
    override fun sideMoving(on: Boolean) = drawerMoving(on)
    override fun sideView(id: Int): View {
        val info = awm.getAppWidgetInfo(id)
        return try { if (info == null) WidgetGuard.errorView(this) else widgetHost.createView(applicationContext, id, info) } catch (_: Throwable) { WidgetGuard.errorView(this) }
    }
    override fun sideAdd() = pickWidget(toSide = true)
    override fun sideRemoved(id: Int) { try { widgetHost.deleteAppWidgetId(id) } catch (_: Throwable) { } }
    override fun sideSized(id: Int, w: Int, h: Int) = widgetResized(id, w, h)
    override fun sideScale(v: View, w: Int) = home.listScale(v, w)
    override fun sideDress(v: SafeWidgetView, k: Float, corner: Float, square: Boolean, x: Float, y: Float) = home.dressAside(v, k, corner, square, x, y)
    override fun sideGlass(v: View) = home.glassAside(v)
    override val sideCell: Float get() = home.cellHeightPx
    override val sideSaver: Boolean get() = home.saver

    override fun drawerProgress(p: Float) { home.drawerAmt = p.coerceIn(0f, 1f) }

    override fun drawerGlassMoved() = home.invalidate()

    /** Sin el dedo en la pantalla el teléfono baja a 60 Hz a media animación (al cerrar con Atrás): se piden 120 a la ventana mientras dura. */
    override fun drawerMoving(on: Boolean) {
        drawerFast = on
        // Dejar de pedirlos recoloca la ventana: un poco después, y no en el último cuadro de la animación.
        home.removeCallbacks(slowDown)
        if (on) askFast() else home.postDelayed(slowDown, 250L)
    }

    private var drawerFast = false
    private val slowDown = Runnable { askFast() }
    private var openFast = false
    /** También al abrir una app: sin pedirlos, el teléfono dibujaba la apertura a 90 Hz. */
    private fun askFast() {
        val want = if (drawerFast || openFast && !RecentsGesture.quickens) 120f else 0f
        val lp = window.attributes
        if (lp.preferredRefreshRate != want) { lp.preferredRefreshRate = want; window.attributes = lp }
    }

    override fun drawerClosed() { drawerProgress(0f); if (splitWaiting) { splitWaiting = false; drawer.banner(null); drawer.insetTop = barsTop } }

    override fun drawerLaunch(app: AppInfo, screenRect: RectF) {
        launch(app, screenRect, true)
    }

    override fun drawerDragStart(app: AppInfo, rawX: Float, rawY: Float) {
        drawer.close()
        home.startExternalDrag(app, rawX, rawY)
    }

    override fun drawerDragMove(rawX: Float, rawY: Float) = home.externalDragMove(rawX, rawY)

    override fun drawerDragEnd(cancel: Boolean) = home.externalDragEnd(cancel)

    override fun drawerLongPress(app: AppInfo) {
        val m = model ?: return
        val onDesk = m.isOnDesktop(app)
        if (app.shortcut != null) {
            // Acceso directo (una app clonada, por ejemplo): no se desinstala; se quita, y la app que lo creó sigue igual.
            val o = listOf(if (onDesk) L("Ya está en el escritorio", "Already on the home screen") else L("Añadir al escritorio", "Add to home screen"), L("Quitar", "Remove"))
            GlassChoice.show(this, home.dark, app.label, o, setOf(1)) { i ->
                if (i == 0 && !onDesk) {
                    if (m.addToDesktop(app, home.currentPageIndex)) { toast(L("Añadida al escritorio", "Added to the home screen")); home.refresh() }
                    else toast(L("No hay espacio", "No room"))
                }
                if (i == 1) removePin(app)
            }
            return
        }
        val opts = ArrayList<String>()
        opts.add(if (onDesk) L("Ya está en el escritorio", "Already on the home screen") else L("Añadir al escritorio", "Add to home screen"))
        if (Edition.huawei) { opts.add(L("Ventana flotante", "Floating window")); opts.add(L("Pantalla dividida", "Split screen")) }
        opts.add(L("Información de la app", "App info"))
        val out = removable(app); if (out) opts.add(L("Desinstalar", "Uninstall"))
        GlassChoice.show(this, home.dark, app.label, opts, if (out) setOf(opts.size - 1) else emptySet()) { i ->
            when (if (i > 0 && !Edition.huawei) i + 2 else i) {
                0 -> if (!onDesk) {
                    if (m.addToDesktop(app, home.currentPageIndex)) { toast(L("Añadida al escritorio", "Added to the home screen")); home.refresh() }
                    else toast(L("No hay espacio", "No room"))
                }
                1, 2 -> { drawer.close(false); openWindowed(app, if (i == 1) WINDOW_FLOAT else WINDOW_SPLIT) }
                3 -> if (app.user != null) Twins.info(this, app) else startSafely(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", app.component.packageName, null)))
                4 -> startSafely(Intent(Intent.ACTION_DELETE, Uri.fromParts("package", app.component.packageName, null)))
            }
        }
    }

    /** Quita un acceso directo fijado: se deshace en polvo y deja de estar fijado; al recargar desaparece de todas partes. */
    private fun removePin(app: AppInfo) {
        val m = model ?: return
        if (drawer.isOpen) { drawer.dissolve(app); drawer.setApps(m.allApps.filter { it !== app }) }
        else if (m.isOnDesktop(app) || m.isInDock(app)) home.dissolve(app, true)
        home.sliding { m.removeFromDesktop(app, close = true) }
        home.refresh()
        Pins.unpin(this, app)
    }

    // ---------------- Nombre de carpeta, escrito en su sitio ----------------

    private var nameBox: android.widget.EditText? = null
    private var namingOf: FolderItem? = null
    /** El teclado ya salió: cuando se vaya, se terminó de escribir. */
    private var nameKeys = false
    /** El toque que termina de escribir no hace nada más. */
    private var nameTouch = false

    /** Se escribe sobre la propia carpeta; si está cerrada, primero se abre. */
    override fun renameFolder(folder: FolderItem) {
        if (home.folderShown === folder) { startNaming(folder); return }
        home.openFolder(folder)
        home.postDelayed({ if (resumedNow && home.folderShown === folder) startNaming(folder) }, 320L)
    }

    private fun startNaming(f: FolderItem) {
        if (namingOf != null) return
        val d = resources.displayMetrics.density
        val box = nameBox ?: android.widget.EditText(this).also { b ->
            nameBox = b
            b.isSingleLine = true; b.includeFontPadding = false; b.gravity = Gravity.CENTER
            b.inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            b.imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_DONE or android.view.inputmethod.EditorInfo.IME_FLAG_NO_EXTRACT_UI
            b.filters = arrayOf(android.text.InputFilter.LengthFilter(30))
            b.typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
            b.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, 22f * d)
            b.setTextColor(Color.WHITE); b.setHintTextColor(0x99FFFFFF.toInt()); b.hint = L("Nombre", "Name")
            b.setShadowLayer(4f * d, 0f, 1f * d, 0x80000000.toInt())
            // Una pastilla tenue, como las del cajón: se nota que se escribe sin parecer un cuadro de diálogo.
            b.background = android.graphics.drawable.GradientDrawable().apply { setColor(0x26FFFFFF); setStroke(d.toInt().coerceAtLeast(1), 0x66FFFFFF); cornerRadius = 22f * d }
            b.setPadding((20 * d).toInt(), (8 * d).toInt(), (20 * d).toInt(), (9 * d).toInt())
            b.minWidth = (120 * d).toInt()
            GlassWindow.tintInput(b, GlassUi(this, true))
            b.setOnEditorActionListener { _, _, _ -> endNaming(); true }
        }
        box.maxWidth = home.titleRoom(f).toInt()
        box.setText(f.name)
        val top = home.titleLine(f) - (box.paddingTop - box.paint.ascent())
        (box.parent as? android.view.ViewGroup)?.removeView(box)
        root.addView(box, FrameLayout.LayoutParams(android.view.ViewGroup.LayoutParams.WRAP_CONTENT, android.view.ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply { topMargin = Math.round(top) })
        namingOf = f; nameKeys = false; home.naming = true
        box.requestFocus(); box.selectAll()
        box.post { getSystemService(android.view.inputmethod.InputMethodManager::class.java).showSoftInput(box, 0) }
    }

    /** Guarda lo escrito (vacío = se queda como estaba) y el nombre vuelve a ser parte de la carpeta. */
    private fun endNaming() {
        val f = namingOf ?: return
        val box = nameBox ?: return
        namingOf = null
        getSystemService(android.view.inputmethod.InputMethodManager::class.java).hideSoftInputFromWindow(box.windowToken, 0)
        val name = box.text.toString().trim()
        if (name.isNotEmpty() && name != f.name) model?.renameFolder(f, name)
        root.removeView(box)
        home.naming = false
        home.refresh()
    }

    override fun longPressWidget(widget: WidgetItem, x: Float, y: Float) {
        val m = model ?: return
        val info = awm.getAppWidgetInfo(widget.widgetId)
        val title = info?.loadLabel(packageManager) ?: "Widget"
        val list = ArrayList<HomeView.MenuEntry>()
        list.add(tile(1, L("Tamaño", "Size"), G_RESIZE))
        list.add(tile(4, L("Apilar", "Stack"), G_WIDGET))
        if (info?.configure != null) list.add(tile(3, L("Configurar", "Configure"), G_CONFIG))
        if (info?.provider?.className == ClockWidget::class.java.name) list.add(tile(6, L("Estilo", "Style"), G_CONFIG))
        if (info?.provider?.className == PhotoWidget::class.java.name) list.add(tile(8, L("Foto", "Photo"), G_IMAGE))
        if (info?.provider?.className in WidgetTint.WEARERS) list.add(tile(7, "Color", G_THEME))
        list.add(tile(2, L("Quitar", "Remove"), G_REMOVE, true))
        if (widget.stackSize > 1) list.add(e(5, L("Quitar toda la pila (${widget.stackSize})", "Remove the whole stack (${widget.stackSize})"), true, G_TRASH))
        val sub = if (widget.stackSize > 1) L("$title · pila de ${widget.stackSize}, desliza arriba o abajo", "$title · stack of ${widget.stackSize}, swipe up or down") else title.toString()
        menu(x, y, sub, list) { id ->
            when (id) {
                1 -> home.startResize(widget)
                4 -> pickWidget(widget)
                2 -> {
                    home.dissolve(widget)
                    val old = m.removeFromStack(widget)
                    if (old >= 0) {
                        home.removeWidgetView(old)
                        try { widgetHost.deleteAppWidgetId(old) } catch (_: Throwable) { }
                    } else {
                        m.removeItem(widget)
                        home.removeWidgetView(widget.widgetId)
                        try { widgetHost.deleteAppWidgetId(widget.widgetId) } catch (_: Throwable) { }
                    }
                }
                5 -> {
                    home.dissolve(widget)
                    m.removeItem(widget)
                    for (wid in widget.allIds()) {
                        home.removeWidgetView(wid)
                        try { widgetHost.deleteAppWidgetId(wid) } catch (_: Throwable) { }
                    }
                }
                6 -> { clockStyle(); return@menu }
                7 -> { widgetColor(); return@menu }
                8 -> { photoStyle(widget.widgetId); return@menu }
                3 -> {
                    val go = {
                        try { widgetHost.startAppWidgetConfigureActivityForResult(this, widget.widgetId, 0, REQ_RECONFIG, null) }
                        catch (_: Throwable) { toast(L("Este widget no se puede configurar", "This widget can’t be configured")) }
                    }
                    if (WidgetPhotos.missing(this, info?.provider)) askPhotos(true, go) else go()
                }
            }
            home.refresh()
        }
    }

    /** Paleta de las tarjetas propias. Sin desenfocar: el cambio se ve en ellas. */
    private fun widgetColor() {
        val ui = GlassUi(this, home.dark)
        PalettePicker.sheet(this, ui, home.dark, L("Color de los widgets", "Widget color"), L("Relojes, calendario, mapa y batería", "Clocks, calendar, map and battery"), blurDp = 0f) { box ->
            box.addView(WidgetTint.picker(this, ui) { home.refresh() }, LinearLayout.LayoutParams(android.view.ViewGroup.LayoutParams.MATCH_PARENT, android.view.ViewGroup.LayoutParams.WRAP_CONTENT).apply { rightMargin = ui.px(10f) })
        }
    }

    /** Forma y foto de un widget de foto. Sin desenfocar: la forma se ve cambiar en él. */
    private fun photoStyle(id: Int) {
        val ui = GlassUi(this, home.dark)
        fun lp(top: Float) = LinearLayout.LayoutParams(android.view.ViewGroup.LayoutParams.MATCH_PARENT, android.view.ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = ui.px(top); rightMargin = ui.px(10f) }
        var sheet: android.app.Dialog? = null
        sheet = PalettePicker.sheet(this, ui, home.dark, L("Foto", "Photo"), L("La forma se adapta al tamaño del widget", "The shape adapts to the widget’s size"), blurDp = 0f) { box ->
            box.addView(ui.segmented(PhotoWidget.SHAPES, PhotoView.shapeOf(this, id)) { i -> PhotoWidget.setShape(this, id, i); home.invalidate() }, lp(0f))
            box.addView(ui.row(L("Elegir otra foto", "Choose another photo"), L("Hwalux guarda una copia reducida solo para este widget", "Hwalux keeps a smaller copy just for this widget"), null, { sheet?.dismiss(); pickFor(id) }), lp(12f))
        }
    }

    /** Toque en el widget de foto: sin foto, la pide; con ella abre la galería. En el panel no hay menú, así que ahí abre sus opciones. */
    fun photoTapped(id: Int, has: Boolean) {
        if (!has) { pickFor(id); return }
        if (model?.widgets()?.any { id in it.allIds() } != true) { photoStyle(id); return }
        try { startActivity(Intent.makeMainSelectorActivity(Intent.ACTION_MAIN, Intent.CATEGORY_APP_GALLERY).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } catch (_: Throwable) { photoStyle(id) }
    }

    private fun pickFor(id: Int) { PhotoWidget.wait(this, id); pickPhoto(REQ_SHAPED) }

    /** Forma, cristal y grosor del reloj del escritorio. La hoja no desenfoca nada: cada cambio se ve en el propio reloj. */
    private fun clockStyle() {
        val ui = GlassUi(this, home.dark)
        val look = ClockLook.load(this)
        fun put(key: String, v: Int) { HomeSettings.putInt(this, key, v); ClockLook.rev++; home.invalidate() }
        fun lp(top: Float) = LinearLayout.LayoutParams(android.view.ViewGroup.LayoutParams.MATCH_PARENT, android.view.ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = ui.px(top); rightMargin = ui.px(10f) }
        var sheet: android.app.Dialog? = null
        sheet = PalettePicker.sheet(this, ui, home.dark, L("Reloj", "Clock"), L("Cada cambio se ve al momento", "Every change shows right away"), blurDp = 0f) { box ->
            val weight = ui.between(L("Fino", "Thin"), L("Grueso", "Thick"), look.weight) { put("clock_weight", it) }
            fun shown(style: Int) { weight.visibility = if (ClockLook.weighs(style)) View.VISIBLE else View.GONE }
            shown(look.style)
            box.addView(ui.segmented(ClockLook.STYLES, look.style) { i -> put("clock_style", i); shown(i) }, lp(0f))
            box.addView(ui.segmented(LockLook.GLASSES, if (look.flat) 0 else 1) { i -> put("clock_flat", if (i == 0) 1 else 0) }, lp(8f))
            box.addView(ui.between(L("Cristal", "Glass"), L("Sólido", "Solid"), look.solid) { put("clock_solid", it) }, lp(16f))
            box.addView(ui.between(L("Esmerilado", "Frosted"), L("Claro", "Clear"), look.clear) { put("clock_clear", it) }, lp(8f))
            // Los mismos colores que el reloj del bloqueo.
            val dots = LinearLayout(this); val all = ArrayList<Swatch>()
            for (i in LockLook.COLORS.indices) {
                val s = Swatch(this, LockLook.COLORS[i], ui)
                s.contentDescription = LockLook.NAMES[i]; s.isSelected = i == look.color
                s.setOnClickListener {
                    for (o in all) o.isSelected = o === s
                    s.performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK)
                    put("clock_color", i)
                }
                all.add(s); dots.addView(s, LinearLayout.LayoutParams(0, ui.px(42f), 1f))
            }
            box.addView(dots, lp(4f))
            box.addView(weight, lp(8f))
            box.addView(ui.between(L("Pequeño", "Small"), L("Grande", "Large"), look.size) { put("clock_size", it) }, lp(8f))
            // Con la misma forma que el del bloqueo, al desbloquear la hora vuela hasta este.
            if (Edition.hasGesture(this) && LockActivity.wanted(this)) box.addView(ui.row(L("Igual que el bloqueo", "Same as the lock screen"),
                L("Forma, cristal, color y grosor del reloj del bloqueo. Con la misma forma, al desbloquear la hora vuela hasta aquí", "Shape, glass, color and thickness of the lock screen clock. With the same shape, the time flies here when you unlock"), null, {
                val l = LockLook.load(this)
                val style = when (l.style) { LockLook.TALL -> ClockLook.TALL; LockLook.DROPS -> ClockLook.DOTS; else -> look.style }
                put("clock_style", style); put("clock_solid", l.solid); put("clock_clear", l.clear); put("clock_color", l.color); put("clock_weight", l.weight); put("clock_flat", if (l.flat) 1 else 0)
                // La hoja se rehace con los valores nuevos.
                sheet?.dismiss(); home.postDelayed({ clockStyle() }, 260L)
            }), lp(12f))
        }
    }

    /** Doble toque en un hueco: pasa al reloj del bloqueo y apaga la pantalla, como el botón lateral (la huella y la cara siguen valiendo). */
    override fun doubleTapEmpty() {
        if (!RecentsGesture.tapLock(this) || !RecentsGesture.canLock) return
        home.performHapticFeedback(android.view.HapticFeedbackConstants.CONFIRM)
        lockAway.start()
    }
    private val lockAway by lazy { LockAway(this, root, home) }

    override fun longPressEmpty(x: Float, y: Float) {
        val list = ArrayList<HomeView.MenuEntry>()
        list.add(tile(7, "Widgets", G_WIDGET))
        list.add(tile(8, L("Fondos", "Wallpapers"), G_IMAGE))
        list.add(tile(1, L("Tono", "Theme"), G_THEME))
        list.add(tile(6, L("Ajustes", "Settings"), G_SETTINGS))
        list.add(e(10, L("Cambio de página", "Page transition"), false, G_PAGES))
        list.add(e(9, L("Organizar apps", "Organize apps"), false, G_FOLDER))
        list.add(e(5, L("Ajustes del teléfono", "Phone settings"), false, G_PHONE))
        menu(x, y, null, list) { id ->
            when (id) {
                7 -> pickWidget()
                8 -> chooseWallpaper(x, y)
                9 -> organizeApps()
                6 -> startSafely(Intent(this, HomeSettingsActivity::class.java))
                1 -> { chooseTone(x, y); return@menu }
                10 -> { chooseTransition(x, y); return@menu }
                5 -> startSafely(Intent(Settings.ACTION_SETTINGS))
            }
            home.invalidate()
        }
    }

    /** Cómo se pasa de una página a otra; al elegir se enseña. */
    private fun chooseTransition(x: Float, y: Float) {
        val sp = getSharedPreferences(HomeSettings.FILE, MODE_PRIVATE)
        val now = sp.getInt("page_fx", 0)
        val list = ArrayList<HomeView.MenuEntry>()
        for (fx in PagePreview.ORDER) list.add(HomeView.MenuEntry(fx, PagePreview.name(fx), false, if (now == fx) G_CHECK else -1, true, fx))
        menu(x, y, L("Cambio de página", "Page transition"), list) { id ->
            sp.edit().putInt("page_fx", id).apply()
            home.pageFx = id
            home.showTransition()
        }
    }

    /** Claro, oscuro o el que tenga el teléfono en cada momento. */
    private fun chooseTone(x: Float, y: Float) {
        val now = Prefs.darkMode(this)
        val list = ArrayList<HomeView.MenuEntry>()
        for ((i, name) in listOf(L("Según el sistema", "Follow system"), L("Claro", "Light"), L("Oscuro", "Dark")).withIndex())
            list.add(e(i, name, false, if (now == i - 1) G_CHECK else -1))
        menu(x, y, L("Tono", "Theme"), list) { id ->
            Prefs.setDarkMode(this, id - 1)
            home.dark = Prefs.isDark(this)
            // Los fondos de cristal tienen su versión clara y su versión oscura.
            syncWallpaper()
            applySystemBars(); home.invalidate()
        }
    }

    /** Primera página relevante + carpetas, respetar la primera página, o deshacer. */
    private fun organizeApps() {
        val m = model ?: return
        val opts = arrayListOf(L("Primera página con lo más relevante y el resto en carpetas", "First page with the most relevant apps and the rest in folders"), L("Conservar mi primera página y agrupar el resto", "Keep my first page and group the rest"))
        if (m.canUndoOrganize) opts.add(L("Deshacer la última organización", "Undo the last organization"))
        GlassChoice.show(this, home.dark, L("Organizar apps", "Organize apps"), opts, emptySet()) { i ->
            val now = model ?: return@show
            home.closeFolder(false)
            if (i == 2) { now.undoOrganize(); reload(); toast(L("Escritorio anterior recuperado", "Previous home screen restored")) }
            else {
                now.organize(i == 1)
                home.refresh(); home.goToPage(0)
                toast(L("Listo. Puedes deshacerlo desde este mismo menú", "Done. You can undo it from this same menu"))
            }
        }
    }

    override fun expandNotifications() {
        if (RecentsGesture.openShade()) return
        try {
            val sbm = getSystemService("statusbar")
            sbm.javaClass.getMethod("expandNotificationsPanel").invoke(sbm)
        } catch (_: Throwable) {
            // EMUI puede no permitirlo; no es crítico.
        }
    }

    // ---------------- Widgets ----------------

    private fun widgetsOf(app: AppInfo) = awm.getInstalledProvidersForPackage(app.component.packageName, android.os.Process.myUserHandle())
    /**
     * Si la app se puede desinstalar. Las del sistema no: Android solo enseñaría un aviso de que no se puede. Huawei trae además unas
     * cuantas suyas que sí se quitan (la calculadora, la brújula); van como del sistema, pero con una marca propia.
     */
    private fun removable(app: AppInfo): Boolean = if (app.user != null) false /* Android quitaría la original: la gemela se quita donde se creó. */ else try {
        val info = packageManager.getApplicationInfo(app.component.packageName, 0)
        info.flags and android.content.pm.ApplicationInfo.FLAG_SYSTEM == 0 || huaweiFlags(info) and HW_REMOVABLE != 0
    } catch (_: Throwable) { true }
    private fun huaweiFlags(info: android.content.pm.ApplicationInfo): Int {
        val v = try { info.javaClass.getField("hwFlags").getInt(info) } catch (_: Throwable) {
            try {
                val ex = Class.forName("com.huawei.android.content.pm.ApplicationInfoEx")
                ex.getMethod("getHwFlags").invoke(ex.getConstructor(info.javaClass).newInstance(info)) as Int
            } catch (_: Throwable) { return 0 }
        }
        return v
    }
    /** Preinstalada que se puede quitar, de fábrica o ya actualizada. */
    private val HW_REMOVABLE = 0x2000000 or 0x4000000

    private fun hasWidgets(app: AppInfo) = try { widgetsOf(app).isNotEmpty() } catch (_: Throwable) { false }

    /** El selector: con todos los widgets, o solo los de la app [from]. */
    private fun pickWidget(stack: WidgetItem? = null, from: AppInfo? = null, toSide: Boolean = false) {
        stackTarget = stack?.widgetId ?: -1; forSide = toSide; bud = null
        // Puede haber más de mil: la lista se pide y se prepara en segundo plano.
        val cells = Triple(home.gridSpec, home.cellWidthPx, home.cellHeightPx)
        // Con la hoja encima, el escritorio deja de animarse.
        home.paused = true
        WidgetPickerSheet(this, home.dark, from != null, { if (from != null) widgetsOf(from) else awm.installedProviders.filter { it.provider.packageName != packageName } }, { p -> spansFor(p, cells) }, { p, sx, sy -> pickedSpan = Pair(sx, sy); beginAddWidget(p) }, {
            home.paused = !resumedNow; home.invalidate()
        }, if (toSide) L("Toca uno para añadirlo al panel", "Tap one to add it to the panel") else null).show()
    }

    /** Celdas que necesita un widget (usa targetCellWidth/Height si el widget los declara). */
    private fun spansFor(p: AppWidgetProviderInfo, cells: Triple<GridSpec, Float, Float> = Triple(home.gridSpec, home.cellWidthPx, home.cellHeightPx)): Pair<Int, Int> {
        val (g, cw, ch) = cells
        if (p.targetCellWidth > 0 && p.targetCellHeight > 0) {
            return Pair(p.targetCellWidth.coerceIn(1, g.cols), p.targetCellHeight.coerceIn(1, g.rows))
        }
        if (cw <= 0f || ch <= 0f) return Pair(2, 2)
        val sx = ceil((p.minWidth + 12f * resources.displayMetrics.density) / cw).toInt().coerceIn(1, g.cols)
        val sy = ceil((p.minHeight + 12f * resources.displayMetrics.density) / ch).toInt().coerceIn(1, g.rows)
        return Pair(sx, sy)
    }

    private fun beginAddWidget(p: AppWidgetProviderInfo) {
        val id = widgetHost.allocateAppWidgetId()
        pendingWidgetId = id
        pendingProvider = p.provider
        val ok = try { awm.bindAppWidgetIdIfAllowed(id, p.provider) } catch (_: Throwable) { false }
        if (ok) configureOrFinish(id)
        else {
            val i = Intent(AppWidgetManager.ACTION_APPWIDGET_BIND)
                .putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id)
                .putExtra(AppWidgetManager.EXTRA_APPWIDGET_PROVIDER, p.provider)
            try {
                @Suppress("DEPRECATION")
                startActivityForResult(i, REQ_BIND)
            } catch (_: Throwable) {
                cancelPendingWidget(); toast(L("El sistema no permitió añadir el widget", "The system didn’t allow adding the widget"))
            }
        }
    }

    private fun configureOrFinish(id: Int) {
        // Antes de elegir la foto: el widget la busca en cuanto existe, y lo que no encuentra lo da por vacío.
        if (WidgetPhotos.missing(this, awm.getAppWidgetInfo(id)?.provider)) askPhotos(false) { configureNow(id) } else configureNow(id)
    }

    private fun configureNow(id: Int) {
        val info = awm.getAppWidgetInfo(id)
        if (info == null) { cancelPendingWidget(); toast(L("No se pudo añadir el widget", "Couldn’t add the widget")); return }
        if (info.configure != null) {
            try {
                widgetHost.startAppWidgetConfigureActivityForResult(this, id, 0, REQ_CONFIG, null)
                return
            } catch (_: Throwable) {
                // Algunos widgets no exportan su configuración; se añade igual.
            }
        }
        finishAddWidget(id)
    }

    private fun finishAddWidget(id: Int) {
        val m = model
        val info = awm.getAppWidgetInfo(id)
        if (info == null || m == null && !forSide) { cancelPendingWidget(); return }
        if (forSide) {
            forSide = false; stackTarget = -1
            val (cx, cy) = pickedSpan?.takeIf { LiveView.alsoIn(info.provider.className).isNotEmpty() } ?: spansFor(info)
            pickedSpan = null; pendingWidgetId = -1; pendingProvider = null
            // El panel tiene cuatro columnas: lo que pasa de media pantalla la ocupa entera.
            side.add(SidePanel.Entry(id, info.provider, if (cx >= 3) SidePanel.COLS else cx, cy))
            return
        }
        if (m == null) return
        // Por identificador: el escritorio puede haberse recargado mientras se elegía.
        val st = if (stackTarget >= 0) m.widgets().firstOrNull { it.allIds().contains(stackTarget) } else null
        stackTarget = -1
        if (st != null) {
            m.addToStack(st, id, info.provider)
            pendingWidgetId = -1; pendingProvider = null
            createWidgetView(st, id)
            home.refresh()
            toast(L("Añadido a la pila: desliza arriba o abajo sobre el widget", "Added to the stack: swipe up or down on the widget"))
            return
        }
        // Los nuestros se pueden elegir en varios tamaños.
        val (sx, sy) = pickedSpan?.takeIf { LiveView.alsoIn(info.provider.className).isNotEmpty() } ?: spansFor(info)
        pickedSpan = null
        val b = bud; bud = null
        val w = b?.let { home.sprouted(it.key, it.col, it.row, it.sx, it.sy, id, info.provider) } ?: m.addWidget(id, info.provider, sx, sy, home.currentPageIndex)
        pendingWidgetId = -1; pendingProvider = null
        if (w == null) {
            try { widgetHost.deleteAppWidgetId(id) } catch (_: Throwable) { }
            toast(L("No hay espacio para el widget", "No room for the widget")); return
        }
        createWidgetView(w)
        home.refresh()
        if (info.provider.className == PhotoWidget::class.java.name) home.post { pickFor(id) }
        if (w.page != home.currentPageIndex) home.goToPage(w.page)
        // Con la página llena, el icono del que salió no cabe a su lado: se dice dónde queda.
        if (b != null) (m.items.firstOrNull { it is AppItem && it.app.key == b.key } as? AppItem)?.let {
            if (it.page != w.page) toast(L("${it.app.label} pasó a la página ${it.page + 1}", "${it.app.label} moved to page ${it.page + 1}"))
        }
    }

    /** Lo que mide cada widget de la app: a esos tamaños se puede estirar su icono. */
    override fun widgetSizes(app: AppInfo): List<HomeView.Sprout> {
        if (app.shortcut != null) return emptyList()
        val out = ArrayList<HomeView.Sprout>()
        try {
            for (p in widgetsOf(app)) {
                val name = p.loadLabel(packageManager) ?: app.label
                for ((x, y) in listOf(spansFor(p)) + LiveView.alsoIn(p.provider.className))
                    if ((x > 1 || y > 1) && out.none { it.sx == x && it.sy == y }) out.add(HomeView.Sprout(x, y, name, p.provider))
            }
        } catch (_: Throwable) { }
        return out
    }
    override fun noRoom() = toast(L("No hay espacio para el widget", "No room for the widget"))

    /** Dónde va el widget que sale de estirar un icono; se guarda por si el sistema pregunta antes de ponerlo. */
    private class Bud(val key: String, val col: Int, val row: Int, val sx: Int, val sy: Int)
    private var bud: Bud? = null
    override fun sprout(item: AppItem, to: HomeView.Sprout) {
        val p = try { widgetsOf(item.app).firstOrNull { it.provider == to.provider } } catch (_: Throwable) { null } ?: return
        stackTarget = -1; forSide = false; pickedSpan = Pair(to.sx, to.sy)
        bud = Bud(item.app.key, item.col, item.row, to.sx, to.sy)
        beginAddWidget(p)
    }

    private var stackTarget = -1
    /** El que se está eligiendo va al panel de la izquierda. */
    private var forSide = false
    /** El tamaño elegido en el selector, si el widget ofrece más de uno. */
    private var pickedSpan: Pair<Int, Int>? = null

    private fun cancelPendingWidget() {
        stackTarget = -1; forSide = false; bud = null
        if (pendingWidgetId >= 0) try { widgetHost.deleteAppWidgetId(pendingWidgetId) } catch (_: Throwable) { }
        pendingWidgetId = -1; pendingProvider = null
    }

    @Deprecated("Activity result clásico; suficiente para el flujo de widgets")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        @Suppress("DEPRECATION")
        super.onActivityResult(requestCode, resultCode, data)
        when (requestCode) {
            REQ_BIND -> if (resultCode == RESULT_OK && pendingWidgetId >= 0) configureOrFinish(pendingWidgetId) else cancelPendingWidget()
            REQ_SUGGEST -> { val id = suggested; suggested = -1; if (id >= 0) { if (resultCode == RESULT_OK) suggestWidgets(id) else widgetHost.deleteAppWidgetId(id) } }
            REQ_CONFIG -> if (resultCode == RESULT_OK && pendingWidgetId >= 0) finishAddWidget(pendingWidgetId) else cancelPendingWidget()
            REQ_RECONFIG -> home.invalidate()
            REQ_PHOTO -> {
                val uri = data?.data
                if (resultCode == RESULT_OK && uri != null) FramingActivity.start(this, uri, REQ_FRAME)
            }
            REQ_SHAPED -> {
                val uri = data?.data; val id = PhotoWidget.waiting(this)
                PhotoWidget.wait(this, -1)
                if (resultCode == RESULT_OK && uri != null && id >= 0) Thread {
                    val ok = PhotoWidget.save(applicationContext, id, uri)
                    runOnUiThread { if (ok) PhotoView.reload(id) else toast(L("No se pudo usar esa imagen", "Couldn’t use that image")) }
                }.start()
            }
            REQ_FRAME -> if (resultCode == RESULT_OK) {
                syncWallpaper()
                // El del bloqueo no se ve desde aquí: se dice cuándo está.
                if ((data?.getIntExtra(FramingActivity.WHERE, 0) ?: 0) != Wallpaper.MAIN) Notice.busy(this, L("Poniendo el fondo del bloqueo…", "Setting the lock screen wallpaper…"))?.let { done ->
                    home.postDelayed({ Thread { val ok = Wallpaper.push(applicationContext); runOnUiThread { done(if (ok) L("Fondo puesto", "Wallpaper set") else L("El teléfono no permitió cambiar el suyo", "The phone didn’t allow changing its own"), ok) } }.start() }, 400L)
                }
            } else if (resultCode == RESULT_FIRST_USER) toast(L("No se pudo usar esa imagen", "Couldn’t use that image"))
        }
    }

    // ---------------- Utilidades ----------------

    override fun dismissMenus() {
        home.dismissMenu()
    }

    // ---------------- Notas ----------------

    private var notesSheet: NotesSheet? = null
    /** La nota [id], o una nueva. */
    fun openNotes(id: Long?) {
        if (notesSheet != null || !resumedNow) return
        home.paused = true
        val s = NotesSheet(this) { notesSheet = null; home.paused = !resumedNow; home.invalidate() }
        notesSheet = s
        s.show(id?.let { Notes.get(this, it) })
    }

    private var addSheet: AppPickerSheet? = null
    override fun addToFolder(folder: FolderItem) {
        val m = model ?: return
        if (addSheet != null) return
        val have = folder.apps.mapTo(HashSet()) { it.key }
        home.paused = true // con la hoja encima, el escritorio deja de animarse
        val s = AppPickerSheet(this, home.dark, L("Añadir a ${folder.name}", "Add to ${folder.name}"), m.allApps.filter { it.key !in have }, { keys ->
            // Entretanto puede haberse recargado todo: la carpeta y las apps de ahora.
            val now = model; val f = home.folderShown
            if (now != null && f != null) {
                val byKey = now.allApps.associateBy { it.key }
                now.addToFolder(keys.mapNotNull { byKey[it] }, f)
                home.refresh(); home.showFolderEnd()
            }
        }, { addSheet = null; home.paused = !resumedNow; home.invalidate() })
        addSheet = s
        s.show()
    }

    private fun chooseFolder(m: HomeModel, app: AppInfo, x: Float, y: Float) {
        val folders = m.folders()
        val title = L("Mover ${app.label} a", "Move ${app.label} to")
        val pick = { i: Int ->
            if (i > 0) { m.moveToFolder(app, folders[i - 1]); home.refresh() }
            else GlassDialog.askText(this, home.dark, L("Nueva carpeta", "New folder"), L("Carpeta", "Folder"), L("Nombre", "Name"), L("Crear", "Create")) { name -> m.newFolder(app, name); home.refresh() }
        }
        val names = listOf(L("Nueva carpeta…", "New folder…")) + folders.map { it.name }
        // El menú no se desplaza: con muchas carpetas, una lista que sí.
        if (folders.size > 7) GlassChoice.show(this, home.dark, title, names, emptySet(), pick)
        else menu(x, y, title, names.mapIndexed { i, n -> e(i, n) }, pick)
    }

    private fun startSafely(intent: Intent) {
        try { startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } catch (_: Throwable) { toast(L("No disponible en este teléfono", "Not available on this phone")) }
    }

    private fun toast(msg: String) = Notice.show(this, msg)

    companion object {
        /** El escritorio vivo, para el servicio del gesto (mismo proceso, hilo principal). */
        var current: HomeActivity? = null
            private set
        private val alive = ArrayList<HomeActivity>()
        /**
         * Para ir al escritorio desde dentro. Siendo el de inicio, como lo pide el sistema: por su nombre, Android no reconoce el que ya
         * está en marcha y crea otro en una tarea aparte.
         */
        fun open(ctx: Context): Intent = (if (Safety.isHome(ctx)) Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME).setPackage(ctx.packageName)
            else Intent(ctx, HomeActivity::class.java)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        const val WIDGET_HOST_ID = 0x4847
        /** Lo que tarda como mucho un widget en abrir algo desde que se toca. */
        private const val TAP_MS = 1000L
        /** Modos de ventana de EMUI: flotante y mitad de arriba de la pantalla dividida. */
        private const val WINDOW_FLOAT = 102
        private const val WINDOW_SPLIT = 100
        private const val WINDOW_SPLIT_LOW = 101
        /** Dónde empieza la mitad libre en la pantalla dividida de EMUI, contando su barra. */
        private const val SPLIT_FREE = 0.535f
        @Volatile private var cachedModel: HomeModel? = null
        private var lastPage = 0
        /** Los efectos ya se prepararon: basta una vez mientras el launcher siga vivo. */
        private var warmed = false
        private var stageWarm = false
        /** Apps de muestra para Ajustes: las sueltas del escritorio y, detrás, el resto. */
        fun sampleApps(n: Int): List<AppInfo> {
            val m = cachedModel ?: return emptyList()
            return (m.items.filterIsInstance<AppItem>().sortedBy { it.page * 100 + it.row * 10 + it.col }.map { it.app } + m.dock + m.allApps).distinct().take(n)
        }
        private const val REQ_BIND = 41
        private const val REQ_SUGGEST = 4117
        /** Falta poner los widgets del principio. */
        private const val SUGGEST = "suggest_widgets"
        const val FRESH = "first_page_fresh"
        private const val DAY_MS = 20 * 3_600_000L
        private const val REQ_CONFIG = 42
        private const val REQ_RECONFIG = 43
        private const val REQ_LOC = 44
        private const val REQ_CAL = 45
        private const val REQ_MEDIA = 47
        private const val REQ_PHOTO = 45
        private const val REQ_FRAME = 46
        private const val REQ_SHAPED = 48
    }
}
