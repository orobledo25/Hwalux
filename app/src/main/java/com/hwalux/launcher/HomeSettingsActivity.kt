package com.hwalux.launcher

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowInsets
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast

/**
 * Ajustes de Hwalux Launcher con estilo propio: tarjetas de cristal real sobre la
 * luz inmersiva, interruptores, deslizadores y controles segmentados tipo HarmonyOS.
 * Los cambios se aplican al volver al escritorio.
 */
class HomeSettingsActivity : Activity() {

    private lateinit var ui: GlassUi
    private lateinit var backdrop: GlassBackdrop
    private lateinit var list: LinearLayout
    private var page: String = FIRST
    private var backCb: android.window.OnBackInvokedCallback? = null

    private class PageDef(val id: String, val title: String)
    private class TabDef(val title: String, val glyph: Int, val pages: List<PageDef>)

    /** Las pestañas de la barra flotante y, dentro de cada una, sus fichas. La edición de tienda no tiene bloqueo ni música. */
    private val TABS by lazy {
        val full = Edition.hasGesture(this)
        val alerts = PageDef("globos", L("Avisos", "Notifications"))
        listOf(
            TabDef(L("Inicio", "Home"), G_HOME, listOfNotNull(PageDef(FIRST, L("Escritorio", "Home screen")), PageDef("cajon", L("Cajón de apps", "App drawer")), PageDef("clima", L("Clima", "Weather")), if (Edition.hasGesture(this)) PageDef("capsula", L("Cápsula", "Capsule")) else null)),
            TabDef(L("Aspecto", "Look"), G_THEME, listOf(PageDef("fondo", L("Fondo", "Wallpaper")), PageDef("colores", L("Colores", "Colors")), PageDef("cristal", L("Cristal", "Glass")), PageDef("anim", L("Animaciones", "Animations")))),
            if (full) TabDef(L("Bloqueo", "Lock"), G_LOCK, listOf(PageDef("reloj", L("Pantalla", "Screen")), PageDef("musica", L("Música", "Music")), alerts)) else TabDef(alerts.title, G_INFO, listOf(alerts)),
            TabDef(L("Gestos", "Gestures"), G_SWIPE, listOf(PageDef("gestos", L("Gestos", "Gestures")), PageDef("barra", L("Barras del sistema", "System bars")))),
            TabDef(L("Sistema", "System"), G_SETTINGS, listOfNotNull(PageDef("sistema", L("General", "General")), PageDef("permisos", L("Permisos", "Permissions")), if (Shizu.offered(this)) PageDef("shizuku", "Shizuku") else null, PageDef("fluidez", L("Fluidez", "Smoothness")))),
        )
    }
    private fun known(p: String?) = p != null && TABS.any { t -> t.pages.any { it.id == p } }
    private fun tabOf(p: String) = TABS.indexOfFirst { t -> t.pages.any { it.id == p } }.coerceAtLeast(0)

    private var stage: FloatStage? = null
    private var bar: FloatBar? = null
    private var insets = android.graphics.Insets.NONE
    private var scroller: ScrollView? = null
    /** Dónde iba la página; se conserva si se rehace la misma. */
    private var keepY = 0
    /** Por dónde iba cada página y qué ficha tenía abierta cada pestaña: al volver, se sigue ahí. */
    private val seen = HashMap<String, Int>()
    private val open = HashMap<Int, String>()
    private fun goPage(p: String, y: Int = -1) {
        val old = page; scroller?.let { seen[old] = it.scrollY }
        keepY = if (y >= 0) y else seen[p] ?: 0
        page = p; open[tabOf(p)] = p
        // Hacia el lado de la pestaña o la ficha a la que se va.
        val order = TABS.flatMap { it.pages }.map { it.id }
        way = if (p == old) 0 else if (order.indexOf(p) > order.indexOf(old)) 1 else -1
        build()
        val cb = backCb
        if (p != FIRST && cb == null) {
            val n = android.window.OnBackInvokedCallback { goPage(FIRST, 0) }
            onBackInvokedDispatcher.registerOnBackInvokedCallback(android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT, n)
            backCb = n
        } else if (p == FIRST && cb != null) {
            onBackInvokedDispatcher.unregisterOnBackInvokedCallback(cb); backCb = null
        }
    }
    /** Tocada la pestaña en la que ya se está: arriba del todo. */
    private fun goTab(i: Int) { if (i == tabOf(page)) scroller?.smoothScrollTo(0, 0) else goPage(open[i] ?: TABS[i].pages[0].id) }

    private var way = 0
    private var shown = 1f
    /** La página nueva entra un poco desde su lado. El cristal de sus tarjetas la sigue. */
    private val enter = Spring { v -> shown = v; scroller?.let { it.translationX = (1f - v) * way * 26f * ui.d; it.alpha = v.coerceIn(0f, 1f) }; backdrop.invalidate(); stage?.invalidate() }

    /** Lo de arriba: el nombre de la pestaña (en Inicio, el de Hwalux) y sus fichas. */
    private fun header() {
        val i = tabOf(page); val tab = TABS[i]
        list.addView(if (i == 0) ui.brandTitle() else ui.largeTitle(tab.title))
        if (tab.pages.size > 1) list.addView(ui.chips(tab.pages.map { it.title }, tab.pages.indexOfFirst { it.id == page }) { k -> goPage(tab.pages[k].id, 0) })
        // Si algo encendido no puede funcionar, se dice arriba del todo.
        val lacks = if (page == FIRST) lacking() else emptyList()
        if (lacks.isNotEmpty()) {
            list.addView(spacer(14f))
            val r = ui.row(if (lacks.size == 1) L("Falta un permiso", "One permission is missing") else L("Faltan ${lacks.size} permisos", "${lacks.size} permissions are missing"), lacks.joinToString(" · "), null, { goPage("permisos", 0) }, ui.accent)
            r.addView(ui.iconBadge(G_INFO, 0xFFFF9500.toInt()), 0)
            card(r)
        }
        if (page == FIRST) { Updates.waiting(this)?.let { v ->
            list.addView(spacer(14f))
            val r = ui.row(L("Hay una versión nueva", "A new version is out"), L("Hwalux $v. Toca para ver qué trae", "Hwalux $v. Tap to see what’s new"), null, { Updates.show(this, ui.dark) })
            r.addView(ui.iconBadge(G_INFO, 0xFF5B6CFF.toInt()), 0)
            card(r)
        }; Updates.seen(this) }
    }
    /** Sin insistir: nada depende de aportar. */
    private fun project() {
        if (!Donate.offered(this)) return
        section(L("Apoyar a Hwalux", "Support Hwalux"))
        // Ko-fi primero: no pide cuenta. GitHub Sponsors sí, y muchos de los que usan Hwalux no la tienen.
        val coffee = ui.row(L("Invítame un café", "Buy me a coffee"), L("En Ko-fi, con tarjeta o PayPal y sin crear una cuenta", "On Ko-fi, by card or PayPal, no account needed"), null, { support(Donate.KOFI) })
        coffee.addView(ui.iconBadge(G_HEART, 0xFFE0559A.toInt()), 0)
        val hub = ui.row("GitHub Sponsors", L("Si ya tienes cuenta de GitHub", "If you already have a GitHub account"), null, { support(Donate.GITHUB) })
        hub.addView(ui.iconBadge(G_HEART, 0xFF6E6BFF.toInt()), 0)
        card(coffee, hub)
    }
    private fun support(page: String) {
        Donate.done(this)
        try { open(Intent(Intent.ACTION_VIEW, android.net.Uri.parse(page))) } catch (_: Throwable) { Notice.show(this, page.removePrefix("https://")) }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt("y", scroller?.scrollY ?: 0); outState.putString("page", page); outState.putBoolean(LOCK_WALL, wallLock)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.setDecorFitsSystemWindows(false)
        // Valor de partida: si no, con el permiso ya dado onResume recreaba la pantalla sin fin.
        badgeAccess = Badges.hasAccess(this)
        recentsGesture = RecentsGesture.isOn(this)
        // Una página que ya no existe (de antes de ordenar los ajustes) vuelve al menú.
        val saved = savedInstanceState?.getString("page")?.takeIf { known(it) }
        wallLock = savedInstanceState?.getBoolean(LOCK_WALL) ?: intent.getBooleanExtra(LOCK_WALL, false)
        if (saved != null) { page = saved; goPage(saved, savedInstanceState.getInt("y")) } else if (wallLock && savedInstanceState == null) goPage("fondo") else asked(intent)?.let { goPage(it) } ?: build()
        if (savedInstanceState == null && Tour.pending(this)) Tour.open(this)
    }

    /** Abrirlos de nuevo (icono o menú del escritorio) empieza siempre por el menú principal. */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        // Al volver por el icono, Android cierra lo que hubiera encima: también la bienvenida a medias.
        if (intent.action == Intent.ACTION_MAIN && Tour.pending(this)) Tour.open(this)
        wallLock = intent.getBooleanExtra(LOCK_WALL, false)
        if (wallLock) goPage("fondo", 0) else goPage(asked(intent) ?: FIRST, 0)
    }

    /** Saliste con Inicio o a otra app; no cuando se apaga la pantalla ni al elegir una foto o dar un permiso. */
    private var left = false
    private var openedOther = false
    override fun onUserLeaveHint() { super.onUserLeaveHint(); left = !openedOther }
    @Suppress("DEPRECATION")
    override fun startActivityForResult(intent: Intent, requestCode: Int, options: Bundle?) {
        openedOther = true
        super.startActivityForResult(intent, requestCode, options)
    }
    override fun onStop() {
        super.onStop()
        if (left) { seen.clear(); open.clear(); if (page != FIRST) goPage(FIRST, 0); backdrop.paused = true }
        left = false
    }

    companion object {
        /** Tras el servicio, pedir también el acceso a notificaciones. Aquí porque la pantalla se rehace al volver. */
        private var accessNext = false
        private const val REQ_SAVE = 21; private const val REQ_OPEN = 22; private const val REQ_BIND = 23; private const val REQ_FRAME = 24
        /** Abrir directamente el fondo del bloqueo. */
        const val LOCK_WALL = "lock_wall"
        /** Abrir directamente una página. */
        const val PAGE = "page"
        private const val FIRST = "escritorio"
    }

    private fun asked(i: Intent?) = i?.getStringExtra(PAGE)?.takeIf { known(it) }

    /** En «Fondo de pantalla»: se enseña el del bloqueo, no el principal. */
    private var wallLock = false

    private var badgeAccess = false
    private var recentsGesture = false
    private var askedRecents = false

    /** Solo se puede encender en Accesibilidad: explicar qué hace y llevar allí. */
    private fun askService(title: String, about: String, onCancel: () -> Unit = {}, onGo: () -> Unit = {}) {
        GlassConfirm.show(this, ui.dark, title,
            L("Para que funcione, actívalo en Accesibilidad → Apps instaladas → Hwalux Launcher.\n\n$about No lee textos ni lo que escribes.", "To make it work, turn it on in Accessibility → Installed apps → Hwalux Launcher.\n\n$about It doesn’t read text or what you type."),
            L("Ir a Accesibilidad", "Go to Accessibility"), false, onCancel = { onCancel(); build() }) {
            onGo()
            askedRecents = true
            try { RecentsGesture.openSettings(this) } catch (_: Throwable) { build() }
        }
    }

    /** Sin él no se sabe qué suena: la cápsula y la música del bloqueo quedaban encendidas sin salir nunca. */
    private val forNotices get() = L("Para contar y enseñar los avisos,", "To count and show notifications,")
    private fun askAccess(why: String = L("Para saber qué suena,", "To know what’s playing,")) {
        if (Badges.hasAccess(this)) return
        GlassConfirm.show(this, ui.dark, L("Falta un permiso", "One permission is missing"),
            L("$why Android pide el acceso a notificaciones, que es distinto del permiso normal de notificaciones. Actívalo para Hwalux Launcher.\n\nSi sale en gris: ajustes del teléfono → Aplicaciones → Hwalux Launcher → menú de arriba a la derecha → «Permitir ajustes restringidos».",
              "$why Android asks for notification access, which is different from the normal notification permission. Turn it on for Hwalux Launcher.\n\nIf it’s grayed out: phone settings → Apps → Hwalux Launcher → menu at the top right → “Allow restricted settings”."),
            L("Activar", "Turn on"), false) { Badges.openAccess(this) }
    }
    /** Lo que falta se ve como algo que se puede tocar. */
    private fun LinearLayout.missing(yes: Boolean) = apply { if (yes) ((getChildAt(0) as? LinearLayout)?.getChildAt(1) as? TextView)?.setTextColor(ui.accentText) }

    /** Lo que se enseñó con Hwalux de predeterminado, o sin serlo. */
    private var served = true
    override fun onResume() {
        super.onResume(); Shizu.changed = Runnable { if (!isDestroyed && (page == "permisos" || page == "barra" || page == "shizuku")) goPage(page) }; left = false; openedOther = false; backdrop.paused = false; backdrop.invalidate()
        SystemBars.apply(this, ui.dark)
        Updates.refreshIfNeeded(this, Runnable { if (!isDestroyed && page == FIRST && Updates.waiting(this) != null && (scroller?.scrollY ?: 0) == 0) goPage(FIRST, 0) })
        // En el editor del bloqueo se puede cambiar el color de la luz.
        Palettes.index(this).let { if (it != backdrop.palette) { backdrop.palette = it; backdrop.invalidate() } }
        // De vuelta de usar el escritorio con la medida en marcha: se termina y se enseña.
        if (::ui.isInitialized && Fluency.back(this)) goPage("fluidez", 0)
        else if (::ui.isInitialized && (askedRecents || Safety.serves(this) != served || Badges.hasAccess(this) != badgeAccess || RecentsGesture.isOn(this) != recentsGesture)) {
            askedRecents = false; recreate()
        }
        // Se vuelve de encender el servicio para la cápsula: queda el otro permiso.
        else if (::ui.isInitialized && accessNext) { accessNext = false; if ((page == "musica" || page == "capsula") && recentsGesture) askAccess() else if (page == "globos" && recentsGesture) askAccess(L("Para leer los avisos,", "To read your notifications,")) }
        else if (::ui.isInitialized && (backFromPhone || page == "permisos" || page == "barra" || page == "shizuku" && NativeOpen.wanted(this))) { backFromPhone = false; if (page == "shizuku") NativeOpen.renew(this, true); goPage(page) }
        else if (::ui.isInitialized) Notice.next?.let { t -> Notice.next = null; Notice.show(this, t) }
    }
    override fun onPause() {
        backdrop.paused = true; Shizu.changed = null
        // Se va sin esperar: se termina igual, sin aviso.
        if (waitingPush) { window.decorView.removeCallbacks(pushLock); waitingPush = false; Thread { Wallpaper.push(applicationContext) }.start() }
        super.onPause()
    }

    private fun build() {
        val dark = Prefs.isDark(this)
        ui = GlassUi(this, dark)
        val s = HomeSettings.load(this)
        val sp = getSharedPreferences(HomeSettings.FILE, MODE_PRIVATE)

        // El fondo y la barra se quedan al cambiar de página: la luz no salta y la gota sigue su camino.
        val kept = stage
        val root = kept ?: FloatStage(this)
        if (kept == null) {
            backdrop = GlassBackdrop(this, dark)
            root.addView(backdrop, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        } else { backdrop.forget(); backdrop.dark = dark; backdrop.palette = Palettes.index(this); scroller?.let { root.removeView(it) } }
        // Al entrar se funde pieza a pieza, sin una capa aparte del tamaño de la pantalla.
        // Arriba, lo que sube se desvanece antes de llegar a la hora y los iconos del teléfono: el título los pisaba. Abajo, poco a poco
        // detrás de la barra, para que no asome por debajo de ella. El largo es uno para los dos lados; el de arriba usa solo una parte.
        val scroll = object : ScrollView(this) {
            override fun hasOverlappingRendering() = false
            override fun getTopFadingEdgeStrength() = (scrollY / ui.px(20f).toFloat()).coerceIn(0f, 1f) * 20f / FADE
        }
        scroll.isVerticalScrollBarEnabled = false
        scroll.isVerticalFadingEdgeEnabled = true; scroll.setFadingEdgeLength(ui.px(FADE))
        var turned = 0
        scroll.setOnScrollChangeListener { v, _, y, _, was ->
            backdrop.invalidate(); root.invalidate()
            // Al bajar se encoge y al subir vuelve; los movimientos pequeños no cuentan.
            if ((y > was) != (turned > 0)) turned = 0
            turned += y - was
            val end = (v as ScrollView).getChildAt(0).height - (v.height - v.paddingTop)
            if (y <= ui.px(8f) || turned < -ui.px(14f)) bar?.shrink(false) else if (turned > ui.px(14f) && y < end) bar?.shrink(true)
        }
        root.addView(scroll, 1, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        scroller = scroll
        list = object : LinearLayout(this) { override fun hasOverlappingRendering() = false }
        list.orientation = LinearLayout.VERTICAL
        scroll.addView(list, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        if (kept == null) {
            stage = root
            val b = FloatBar(this, dark, TABS.map { FloatBar.Tab(it.title, it.glyph) }) { i -> goTab(i) }
            bar = b; root.bar = b
            root.addView(b, FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL))
            root.setOnApplyWindowInsetsListener { _, w -> insets = w.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout()); seat(); w }
        }
        seat()
        header()

        if (page == "escritorio") {
        // Diseño
        section(L("Diseño del escritorio", "Home screen layout"))
        card(
            ui.row("Apps", if (s.drawer) L("Desliza en el escritorio para abrir el cajón", "Swipe on the home screen to open the drawer") else L("Todas en el escritorio; desliza para buscar", "All on the home screen; swipe to search"), null).apply { tag = "nodiv" },
            sized(ui.segmented(listOf(L("Todas en el escritorio", "All on the home screen"), L("Cajón de apps", "App drawer")), if (s.drawer) 1 else 0) { i -> HomeSettings.putBool(this, "drawer_mode", i == 1) }, -1f),
            spacer(10f),
            ui.dividerView(),
            *(if (!s.drawer) emptyArray() else arrayOf<View>(ui.row(L("Mantener delante las que más uso", "Keep my most used up front"), L("Una vez al día, las que abras mucho ocupan en la primera página el sitio de las que casi no abres. Las demás siguen en el cajón", "Once a day, the apps you open a lot take the place of the ones you hardly open on the first page. The rest stay in the drawer"),
                ui.switchView(sp.getBoolean(HomeActivity.FRESH, false)) { v -> HomeSettings.putBool(this, HomeActivity.FRESH, v) }), ui.dividerView())),
            ui.row(L("Organizar apps", "Organize apps"), L("Lo más relevante en la primera página y el resto en carpetas por categoría. Se puede deshacer", "The most relevant on the first page and the rest in folders by category. It can be undone"), null, {
                getSharedPreferences(HomeSettings.FILE, MODE_PRIVATE).edit().putBoolean("ask_organize", true).commit()
                startActivity(HomeActivity.open(this))
            }),
            ui.dividerView(),
            ui.row(L("Empezar con apps sugeridas", "Start with suggested apps"), L("Escritorio limpio con apps del sistema y populares, y unos widgets; las demás en el cajón", "A clean home screen with system and popular apps, plus a few widgets; the rest in the drawer"), null, {
                GlassConfirm.show(this, ui.dark, L("¿Escritorio con apps sugeridas?", "Home screen with suggested apps?"),
                    L("Se activa el cajón de apps y el escritorio se reemplaza por unas apps sugeridas. Pierdes el orden, las carpetas y los widgets actuales. Las apps no se desinstalan.", "The app drawer turns on and the home screen is replaced by a few suggested apps. You lose the current order, folders and widgets. Apps are not uninstalled."),
                    L("Continuar", "Continue"), false) {
                    HomeSettings.putBool(this, "drawer_mode", true)
                    getSharedPreferences(HomeSettings.FILE, MODE_PRIVATE).edit().putBoolean("suggest_layout", true).commit()
                    Notice.show(this, L("Se aplicará al volver al escritorio", "It will apply when you go back to the home screen"))
                }
            }),
        )

        }
        if (page == "cajon") {
        // Cajón
        section(L("Cajón de apps", "App drawer"))
        card(
            ui.row(L("Buscador y categorías", "Search and categories"), null, sized(ui.segmented(listOf(L("Arriba", "Top"), L("Abajo", "Bottom")), sp.getInt("drawer_search", 1).coerceIn(0, 1)) { i -> HomeSettings.putInt(this, "drawer_search", i) }, 180f)),
            ui.row(L("Teclado", "Keyboard"), L("Cuándo sale al abrir el cajón", "When it shows up on opening the drawer"), sized(ui.segmented(listOf(L("Al tocar", "On tap"), L("Siempre", "Always")), sp.getInt("drawer_keyboard", 0).coerceIn(0, 1)) { i -> HomeSettings.putInt(this, "drawer_keyboard", i) }, 180f)),
            ui.row(L("Añadir apps nuevas al escritorio", "Add new apps to the home screen"), L("Las que instales desde ahora también se ponen en el primer hueco libre. Siempre están en el cajón", "Apps you install from now on also go to the first free spot. They are always in the drawer"), ui.switchView(sp.getBoolean("drawer_new", true)) { v -> HomeSettings.putBool(this, "drawer_new", v) }), ui.dividerView(),
            ui.row(L("Apps sugeridas", "Suggested apps"), L("Una fila con las que más abres. Se calcula solo en tu teléfono", "A row with the ones you open most. Worked out only on your phone"), ui.switchView(sp.getBoolean("drawer_suggest", true)) { v -> HomeSettings.putBool(this, "drawer_suggest", v) }),
            *(if (!Edition.huawei || !Edition.hasGesture(this)) emptyArray() else arrayOf<View>(ui.row(L("Apps recientes", "Recent apps"), if (!service) noService else L("Una fila con las últimas que usaste. La sabe el servicio de accesibilidad de Hwalux, solo en memoria", "A row with the last ones you used. Hwalux’s accessibility service knows them, only in memory"), ui.switchView(service && sp.getBoolean("drawer_recent", true)) { v -> HomeSettings.putBool(this, "drawer_recent", v); if (v && !service) recentService() }, if (service) null else ({ recentService() })).missing(!service))),
        )

        }
        if (page == "escritorio") {
        // Iconos
        section(L("Iconos", "Icons"))
        val kept = IconVault.saved(this)
        card(
            ui.row(L("Dibujo", "Artwork"), when (IconVault.source(this)) {
                IconVault.SAVED -> L("Los que guardaste, aunque cambies de tema", "The ones you saved, even if you change themes")
                IconVault.ORIGINAL -> L("Los de cada app, sin el tema", "Each app’s own, without the theme")
                else -> L("Los del tema que tenga el teléfono", "The ones from the phone’s current theme")
            }, null).apply { tag = "nodiv" },
            sized(ui.segmented(listOf(L("Del tema", "Theme"), L("Guardados", "Saved"), L("Originales", "Original")), IconVault.source(this)) { i ->
                if (i == IconVault.SAVED && kept == null) keepIcons() else { HomeSettings.putInt(this, "icon_source", i); list.postDelayed({ if (!isFinishing) goPage("escritorio") }, 260) }
            }, -1f),
            spacer(10f),
            ui.dividerView(),
            packRow(),
            *(if (!OwnIcons.any(this)) emptyArray() else arrayOf<View>(ui.dividerView(), ui.row(L("Iconos propios", "Own icons"), L("En las apps que tienen uno. Las demás siguen con el de arriba", "In the apps that have one. The rest keep the choice above"),
                ui.switchView(OwnIcons.on(this)) { v -> HomeSettings.putBool(this, "own_icons", v); list.postDelayed({ if (!isFinishing) goPage("escritorio") }, 260) }))),
            ui.dividerView(),
            ui.row(L("Guardar los del tema actual", "Save the current theme’s icons"), if (kept == null) L("Se copian a Hwalux para conservarlos aunque cambies o borres el tema. No salen de tu teléfono", "They’re copied into Hwalux to keep them even if you change or delete the theme. They never leave your phone")
                else L("${kept.count} guardados el ${java.text.DateFormat.getDateInstance(java.text.DateFormat.LONG).format(java.util.Date(kept.at))}. Toca para sustituirlos por los de ahora", "${kept.count} saved on ${java.text.DateFormat.getDateInstance(java.text.DateFormat.LONG).format(java.util.Date(kept.at))}. Tap to replace them with the current ones"), null, {
                if (kept == null) keepIcons() else GlassConfirm.show(this, ui.dark, L("¿Sustituir los iconos guardados?", "Replace the saved icons?"),
                    L("Se guardan los que pone ahora el tema del teléfono y se pierden los ${kept.count} de antes.", "The ones from the phone’s current theme are saved and the previous ${kept.count} are lost."), L("Sustituir", "Replace"), true) { keepIcons() }
            }),
        )

        }
        if (page == "escritorio") {
        // Cuadrícula
        section(L("Cuadrícula", "Grid"))
        val icons = IconPreview(this, HomeActivity.sampleApps(12), dark, s)
        list.addView(icons, LinearLayout.LayoutParams(MATCH_PARENT, ui.px(116f)).apply { bottomMargin = ui.px(10f) })
        // Solo tiene sentido con los nombres de apps ocultos.
        val folderNames = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(ui.dividerView())
            addView(ui.row(L("Mostrar nombres de carpetas", "Show folder names"), L("Aunque los nombres de apps estén ocultos", "Even when app names are hidden"),
                ui.switchView(sp.getBoolean("folder_labels", false)) { v -> HomeSettings.putBool(this@HomeSettingsActivity, "folder_labels", v); icons.folderLabels = v }))
            visibility = if (s.labels) View.GONE else View.VISIBLE
        }
        card(
            ui.row(L("Columnas", "Columns"), null, sized(ui.segmented(listOf("4", "5"), s.cols - 4) { i -> HomeSettings.putInt(this, "cols", 4 + i); icons.columns = 4 + i }, 120f)),
            ui.row(L("Filas", "Rows"), null, sized(ui.segmented(listOf("5", "6", "7"), s.rows - 5) { i -> HomeSettings.putInt(this, "rows", 5 + i) }, 160f)),
            sliderRow(L("Tamaño de iconos", "Icon size"), 44, 64, s.iconDp, " dp") { v -> HomeSettings.putInt(this, "icon_dp", v); icons.iconDp = v },
            ui.row(L("Forma de iconos", "Icon shape"), null, sized(ui.segmented(listOf("Original", L("Uniforme", "Uniform")), IconShaper.mode(this)) { i ->
                getSharedPreferences(HomeSettings.FILE, MODE_PRIVATE).edit().putInt("icon_shape", i).apply()
                icons.shape(i)
            }, 200f)),
            ui.row(L("Nombres de apps", "App names"), null, ui.switchView(s.labels) { v ->
                HomeSettings.putBool(this, "labels", v)
                icons.labels = v; icons.folderLabels = v || sp.getBoolean("folder_labels", false)
                folderNames.visibility = if (v) View.GONE else View.VISIBLE
            }).apply { tag = "nodiv" },
            folderNames,
            if (s.clock) ui.row(L("Reloj en la primera página", "Clock on the first page"), L("Hora grande centrada con la fecha", "Large centered time with the date"), ui.switchView(true) { v -> HomeSettings.putBool(this, "clock", v) })
            else ui.row(L("Poner el reloj", "Add the clock"), L("Arriba en la primera página. También está entre los widgets, para apilarlo o darle otro tamaño", "At the top of the first page. It’s also among the widgets, to stack it or resize it"), null, {
                HomeSettings.putBool(this, "clock", true)
                Notice.show(this, L("Reloj puesto: vuelve al escritorio", "Clock added: go back to the home screen"))
            }),
        )

        }
        served = Safety.serves(this)
        // Encender algo aquí y que no salga parecería un fallo.
        if (!served && Edition.hasGesture(this) && page in setOf("reloj", "musica", "capsula", "globos")) card(
            ui.row(L("Hwalux no es tu launcher predeterminado", "Hwalux isn’t your default launcher"), L("El bloqueo, los paneles y la cápsula esperan hasta que lo elijas. Tus ajustes se conservan", "The lock screen, panels and capsule wait until you choose it. Your settings are kept"), ui.chevron(), { open(Intent(Settings.ACTION_HOME_SETTINGS)) }))
        if (page == "reloj" && Edition.hasGesture(this)) {
        // Pantalla de bloqueo
        section(L("Pantalla de bloqueo", "Lock screen"))
        recentsGesture = RecentsGesture.isOn(this)
        card(
            ui.row(L("Reloj a pantalla completa (experimental)", "Full-screen clock (experimental)"), (if (Edition.huawei) "" else L("Sin comprobar en tu marca de teléfono. ", "Not tested on your phone brand. ")) + L("Delante del bloqueo del teléfono. Desliza hacia arriba para desbloquear", "In front of the phone’s lock screen. Swipe up to unlock"),
                ui.switchView(recentsGesture && LockActivity.wanted(this)) { on ->
                    HomeSettings.putBool(this, "lock_clock", on)
                    if (on && !RecentsGesture.isOn(this)) askService(L("Reloj a pantalla completa", "Full-screen clock"),
                        L("Android solo deja poner una pantalla delante del bloqueo, sin tocarla antes, a un servicio de accesibilidad. Para esto no toma imágenes.", "Android only lets an accessibility service put a screen in front of the lock screen without a tap first. It doesn’t take images for this."),
                        onCancel = { HomeSettings.putBool(this, "lock_clock", false) }, onGo = { HomeSettings.putBool(this, "recents_gesture", false) })
                    else if (!on && !RecentsGesture.gestureOn(this)) RecentsGesture.turnOff(this)
                }),
            ui.row(L("Personalizar", "Customize"), L("El reloj y el fondo, viéndolos juntos", "The clock and the wallpaper, seen together"), ui.chevron(), { startActivity(Intent(this, LockEditor::class.java)) }),
            ui.row(L("Al desbloquear, la hora va al escritorio", "On unlock, the time flies to the home screen"),
                L("Se encoge hasta el reloj del escritorio, si está en la página que se abre y tiene la misma forma (Esbelto o Gotas). En el reloj del escritorio, «Igual que el bloqueo» la copia", "It shrinks into the home screen clock, if it’s on the page that opens and has the same shape (Slim or Drops). On the home screen clock, “Same as the lock screen” copies it"),
                ui.switchView(sp.getBoolean("lock_fly", true)) { on -> HomeSettings.putBool(this, "lock_fly", on) }),
            sliderRow(L("Duración del vuelo", "Flight duration"), 300, 900, sp.getInt("lock_fly_ms", LockActivity.FLY_MS), " ms", 20) { v -> HomeSettings.putInt(this, "lock_fly_ms", v) },
            ui.row(L("Al entrar con la huella", "When you unlock by fingerprint"),
                L("Onda: la luz sale del lector y el escritorio nace con ella. Gota: solo se abulta el borde, como una gota de cristal bajo el dedo. Ninguna: el escritorio aparece ya en su sitio", "Wave: light spreads from the sensor and the home screen rises with it. Drop: only the edge swells, like a glass drop under your finger. None: the home screen is simply there"),
                sized(ui.segmented(listOf(L("Onda", "Wave"), L("Gota", "Drop"), L("Ninguna", "None")), sp.getInt("unlock_touch", 0).coerceIn(0, 2)) { i -> HomeSettings.putInt(this, "unlock_touch", i) }, 196f)),
            ui.row(L("Avisos en el bloqueo", "Notifications on the lock screen"), if (Badges.hasAccess(this)) L("Debajo del reloj. Si el teléfono oculta su contenido, aquí también", "Under the clock. If the phone hides their content, so does this") else noAccess,
                ui.switchView(sp.getBoolean("lock_notices", true)) { on -> HomeSettings.putBool(this, "lock_notices", on); if (on) askAccess(forNotices) }, if (Badges.hasAccess(this)) null else ({ Badges.openAccess(this) })).missing(!Badges.hasAccess(this)),
            ui.row(L("Linterna y cámara", "Flashlight and camera"), L("Dos botones abajo, a los lados. Mantén pulsado para usarlos; la cámara no desbloquea el teléfono", "Two buttons in the bottom corners. Hold to use them; the camera doesn’t unlock the phone"),
                ui.switchView(sp.getBoolean("lock_keys", true)) { on -> HomeSettings.putBool(this, "lock_keys", on) }),
            ui.row(L("Iconos de estado de Hwalux", "Hwalux status icons"), L("Cobertura, Wi‑Fi y batería con el dibujo de Hwalux, en lugar de la barra del teléfono. Solo en esta pantalla", "Signal, Wi‑Fi and battery drawn by Hwalux instead of the phone’s status bar. Only on this screen"),
                ui.switchView(sp.getBoolean(LockActivity.MARKS, true)) { on -> HomeSettings.putBool(this, LockActivity.MARKS, on) }),
            ui.row(L("Animación al cargar", "Charging animation"), L("Al enchufar el teléfono bloqueado, suben burbujas desde el cable hasta un círculo con el porcentaje. Dura unos 3 segundos", "When you plug in the locked phone, bubbles rise from the cable into a circle with the percentage. Lasts about 3 seconds"),
                ui.switchView(sp.getBoolean("lock_charge", true)) { on -> HomeSettings.putBool(this, "lock_charge", on) }),
        )

        }
        if (page == "capsula" && Edition.hasGesture(this)) {
        section(L("Cápsula de la cámara", "Camera capsule"))
        val access = Badges.hasAccess(this)
        val needs = noAccess
        val give: (() -> Unit)? = if (access) null else ({ Badges.openAccess(this) })
        card(
            ui.row(L("Cápsula sobre la cámara", "Capsule over the camera"), if (access) L("Un halo alrededor de la cámara con lo que está en marcha, encima de cualquier app. Tócalo para ver sus controles; desliza hacia abajo para abrir los avisos", "A glow around the camera with whatever is going on, over any app. Tap it to see its controls; swipe down to open your notifications") else needs,
                ui.switchView(recentsGesture && RecentsGesture.islandOn(this)) { on ->
                    HomeSettings.putBool(this, "music_island", on)
                    if (on && !RecentsGesture.isOn(this)) askService(L("Cápsula de música", "Music capsule"),
                        L("Android solo deja poner algo encima de todas las apps, sin pedir otro permiso, a un servicio de accesibilidad. Para esto no toma imágenes.", "Android only lets an accessibility service put something on top of every app without asking for another permission. It doesn’t take images for this."),
                        onCancel = { HomeSettings.putBool(this, "music_island", false) }, onGo = { HomeSettings.putBool(this, "recents_gesture", false); accessNext = true })
                    else { RecentsGesture.islandChanged(this); if (!on && !RecentsGesture.gestureOn(this)) RecentsGesture.turnOff(this); if (on) askAccess() }
                }, give).missing(!access),
        )
        section(L("Banners de cristal", "Glass banners"))
        val preview = ui.row(L("Probar un aviso", "Preview a banner"),
            L("Sale de la cámara. Desliza hacia arriba para ocultarlo. La prueba no cambia los avisos del teléfono.",
              "It opens from the camera. Swipe up to hide it. This preview leaves phone notifications unchanged."), ui.chevron(), {
            root.findViewWithTag<GlassBanner>("banner_demo")?.let { root.removeView(it) }
            val demo = LockAlert("demo", packageName, "Hwalux", applicationInfo.loadIcon(packageManager),
                L("Mensaje de ejemplo", "Sample message"), L("¿Nos vemos a las seis?", "Shall we meet at six?"),
                System.currentTimeMillis(), 1, null, null, emptyList())
            val v = GlassBanner(this, demo, { root.removeView(it) }, {})
            v.tag = "banner_demo"
            root.addView(v, FrameLayout.LayoutParams(MATCH_PARENT, v.high))
        })
        if (StatusIcons.offered(this)) card(bannerRow(), preview) else card(preview)
        section(L("Qué enseña", "What it shows"))
        card(
            ui.row(L("Música", "Music"), L("Siempre que suene algo", "Whenever something plays"), null),
            ui.row(L("Temporizador", "Timer"), L("El tiempo que queda, junto a la cámara, y sus botones al tocarla. Si también sale la píldora del teléfono, apaga ahí la info actualizada del reloj", "The time left, next to the camera, and its buttons when you tap it. If your phone’s own pill shows too, turn off live info for the clock there"),
                ui.switchView(sp.getBoolean("island_clock", true)) { on -> HomeSettings.putBool(this, "island_clock", on); Clocks.listener?.run() }),
            ui.row(L("Descargas", "Downloads"), L("Lo que lleva cada descarga. Con música, espera en la burbuja de al lado", "How far each download has got. With music playing, it waits in the bubble next to it"),
                ui.switchView(sp.getBoolean("island_load", true)) { on -> HomeSettings.putBool(this, "island_load", on); Clocks.listener?.run() }),
            ui.row(L("Rutas", "Directions"), L("Los metros hasta el próximo giro cuando sales de la app de mapas. Petal Maps no los publica: ahí solo avisa de que hay una ruta", "How far the next turn is once you leave the maps app. Petal Maps doesn’t share it, so there it only shows that a route is on"),
                ui.switchView(sp.getBoolean("island_route", true)) { on -> HomeSettings.putBool(this, "island_route", on); Clocks.listener?.run() }),
        )
        section(L("Forma y tamaño", "Shape and size"))
        card(
            ui.row(L("Forma de la cápsula", "Capsule shape"), L("Ancha: la carátula a un lado de la cámara y las barras al otro.", "Wide: the cover on one side of the camera and the bars on the other."),
                null).apply { tag = "nodiv" },
            // El control va debajo, a todo lo ancho: al lado dejaba la explicación en una columna estrecha.
            sized(ui.segmented(listOf(L("Solo la cámara", "Camera only"), L("Ancha", "Wide")), if (sp.getBoolean("island_wide", true)) 1 else 0) { i ->
                HomeSettings.putBool(this, "island_wide", i == 1); RecentsGesture.islandRestyle(this)
            }, -1f),
            ui.row(L("Encoger si no cabe", "Shrink when it doesn’t fit"), L("La cápsula ancha se queda en el halo de la cámara cuando los iconos de avisos llegan hasta ella, y se abre al quitarlos", "The wide capsule becomes just the glow around the camera when notification icons reach it, and opens again once they’re gone"),
                ui.switchView(sp.getBoolean("island_fit", true)) { on -> HomeSettings.putBool(this, "island_fit", on); RecentsGesture.islandPlace() }),
            *(if (!NativeOpen.offered || !Shizu.offered(this)) emptyArray() else arrayOf<View>(ui.row(L("Hacer sitio arriba", "Make room at the top"), L("Ocultar iconos de la barra de estado mientras está la cápsula. Está en Sistema → Shizuku", "Hide status bar icons while the capsule is there. It’s in System → Shizuku"), ui.chevron(), { goPage("shizuku") }))),
            spacer(10f),
            ui.dividerView(),
            sliderRow(L("Posición (− sube, + baja)", "Position (− up, + down)"), -8, 8, sp.getInt("island_y", 0), " dp") { v -> HomeSettings.putInt(this, "island_y", v); RecentsGesture.islandPlace() },
            sliderRow(L("Tamaño", "Size"), -6, 6, sp.getInt("island_size", 0), " dp") { v -> HomeSettings.putInt(this, "island_size", v); RecentsGesture.islandPlace() },
        )
        }
        if (page == "musica" && Edition.hasGesture(this)) {
        // Música
        section(L("Música", "Music"))
        val access = Badges.hasAccess(this)
        val needs = noAccess
        val give: (() -> Unit)? = if (access) null else ({ Badges.openAccess(this) })
        card(
            ui.row(L("Música en el bloqueo", "Music on the lock screen"), if (access) L("Lo que suena, con sus controles. Toca la tarjeta para ver el álbum a pantalla completa", "What’s playing, with its controls. Tap the card to see the album full screen") else needs,
                ui.switchView(sp.getBoolean("lock_music", true)) { on -> HomeSettings.putBool(this, "lock_music", on); if (on) askAccess() }, give).missing(!access),
            ui.row(L("Cápsula de la cámara", "Camera capsule"), L("La música, los temporizadores, las descargas y las rutas, junto a la cámara", "Music, timers, downloads and directions, next to the camera"), ui.chevron(), { goPage("capsula") }),
        )
        val heard = LockMusic.seen(this).mapNotNull { p -> try { p to packageManager.getApplicationLabel(packageManager.getApplicationInfo(p, 0)).toString() } catch (_: Throwable) { null } }.sortedBy { it.second.lowercase() }
        section(L("Apps de música del widget y la cápsula", "Widget and capsule music apps"))
        card(ui.row(L("Recordar la última canción", "Remember the last song"),
            L("Guarda solo la última canción y su carátula en este teléfono, incluso tras reiniciarlo. Al apagarlo se borra la copia.",
              "Keeps just the last song and its artwork on this phone, even after a restart. Turn it off to delete the copy."),
            ui.switchView(LockMusic.keepSong(this)) { on -> LockMusic.keepSong(this, on) }))
        card(ui.row(L("Solo música por defecto", "Music by default"),
            L("Elige los reproductores de música para ambos. El widget conserva la última canción en pausa al ver videos.",
              "Choose music players for both. The widget keeps your last song paused while you watch videos."), null),
            *heard.map { (p, label) ->
                val note = if (p == MusicChoice.GBOX)
                    L("Incluye Netflix y otras apps que se reproducen dentro de GBox.", "Includes Netflix and other apps playing through GBox.") else null
                ui.row(label, note, ui.switchView(LockMusic.shownOnDesk(this, p)) { on -> LockMusic.setDesk(this, p, on) })
            }.toTypedArray())
        section(L("Apps en el bloqueo", "Apps on the lock screen"))
        if (heard.isEmpty()) card(ui.row(L("Aún no ha sonado nada", "Nothing has played yet"), L("Aquí aparecerán las apps que reproduzcan algo, para elegir cuáles salen en el bloqueo. Las de video (series y películas) no salen de entrada", "Apps that play something will show up here, so you can choose which ones appear on the lock screen. Video apps (shows and movies) are left out by default"), null))
        else card(*heard.map { (p, label) ->
            val video = LockMusic.video(this, p)
            ui.row(label, if (video) L("App de video: de entrada no sale", "Video app: left out by default") else null, ui.switchView(LockMusic.shownOnLock(this, p)) { on ->
                val f = getSharedPreferences(HomeSettings.FILE, MODE_PRIVATE)
                val yes = HashSet(f.getStringSet(LockMusic.LOCK_ON, null) ?: emptySet()); val no = HashSet(f.getStringSet(LockMusic.LOCK_OFF, null) ?: emptySet())
                yes.remove(p); no.remove(p)
                // Solo se guarda lo que va en contra de lo de entrada.
                if (on && video) yes.add(p) else if (!on && !video) no.add(p)
                f.edit().putStringSet(LockMusic.LOCK_ON, yes).putStringSet(LockMusic.LOCK_OFF, no).apply()
                LockMusic.rulesChanged()
            })
        }.toTypedArray())

        }
        if (page == "clima") {
        // Clima
        section(L("Clima", "Weather"))
        val credit = TextView(this)
        // La licencia de Open-Meteo pide un enlace, no solo el nombre: los dos se pueden tocar.
        fun credits(): CharSequence {
            val t = android.text.SpannableString(Weather.credit(this) + L(". Ubicación aproximada (~1 km); se usa para pedir el tiempo. ", ". Approximate location (~1 km); used to get the weather. ") + Cities.ATTRIBUTION + L(". Mapa: ", ". Map: ") + MapData.CREDIT + ".")
            fun link(what: String, url: String) { val i = t.indexOf(what); if (i >= 0) t.setSpan(android.text.style.URLSpan(url), i, i + what.length, 0) }
            if (Weather.open(this)) { link("Open-Meteo.com", "https://open-meteo.com/"); link("CC BY 4.0", "https://creativecommons.org/licenses/by/4.0/") }
            return t
        }
        credit.text = credits(); credit.setLinkTextColor(ui.accentText)
        credit.movementMethod = android.text.method.LinkMovementMethod.getInstance()
        // En automático muestra la zona detectada y al tocarla se vuelve a ubicar; si no, la ciudad elegida.
        val place = ui.row(L("Zona", "Area"), " ", null, { if (Weather.manual(this)) askCity() else locateAgain() })
        val texts = place.getChildAt(0) as LinearLayout
        placeTitle = texts.getChildAt(0) as TextView; placeSub = texts.getChildAt(1) as TextView
        showPlace()
        if (Weather.enabled(this) && !Weather.manual(this) && Weather.hasPermission(this)) {
            if (Weather.zoneName(this) == null) locateAgain() else Weather.refreshIfNeeded(this, weatherDone)
        }
        card(
            ui.row(L("Mostrar clima", "Show weather"), L("Icono y temperatura junto a la fecha", "Icon and temperature next to the date"), ui.switchView(Weather.enabled(this)) { v ->
                Weather.setEnabled(this, v)
                if (v && !Weather.manual(this) && !Weather.hasPermission(this)) askLocation()
            }),
            ui.row(L("Ubicación", "Location"), null, sized(ui.segmented(listOf(L("Automática", "Automatic"), L("Ciudad", "City")), if (Weather.manual(this)) 1 else 0) { i ->
                Weather.setManual(this, i == 1)
                showPlace()
                if (i == 0) { if (Weather.hasPermission(this)) locateAgain() else askLocation() }
                else if (Weather.cityName(this) == null) askCity()
            }, 200f)),
            place,
            ui.row(L("Fuente del clima", "Weather source"), L("Si las mañanas frías salen con grados de más, prueba Open-Meteo. Recibe tu zona aproximada en lugar de MET Norway",
                "If cold mornings read too warm, try Open-Meteo. It gets your approximate area instead of MET Norway"), null).apply { tag = "nodiv" },
            sized(ui.segmented(listOf("MET Norway", "Open-Meteo"), if (Weather.open(this)) 1 else 0) { i ->
                Weather.setOpen(this, i == 1); credit.text = credits()
                Weather.refreshIfNeeded(this, weatherDone)
            }, -1f),
            credit.apply {
                textSize = 12f; setTextColor(ui.text2); setPadding(0, ui.px(10f), 0, ui.px(12f))
            },
        )

        }
        if (page == "globos" && Edition.hasGesture(this)) {
        recentsGesture = RecentsGesture.isOn(this)
        section(L("Panel de avisos (experimental)", "Notification panel (experimental)"))
        card(
            ui.row(L("Usar el panel de Hwalux", "Use Hwalux’s panel"),
                L("Desliza hacia abajo desde la izquierda de la cámara: tus avisos en cristal, con respuesta, música, brillo y volumen. Aún está en pruebas: puede fallar, y el panel del sistema sigue a un toque",
                  "Swipe down from the left of the camera: your notifications on glass, with replies, music, brightness and volume. It’s still being tested and may fail; the system panel is one tap away"),
                ui.switchView(recentsGesture && Badges.hasAccess(this) && Shade.wanted(this)) { on ->
                    HomeSettings.putBool(this, Shade.ON, on)
                    if (on && !RecentsGesture.isOn(this)) askService(L("Panel de avisos", "Notification panel"),
                        L("Android solo deja poner un panel encima de todas las apps a un servicio de accesibilidad. Al abrirlo toma una imagen de la pantalla para desenfocarla detrás; se queda en memoria y se descarta.",
                          "Android only lets an accessibility service put a panel on top of every app. When it opens it takes an image of the screen to blur behind it; that stays in memory and is discarded."),
                        onCancel = { HomeSettings.putBool(this, Shade.ON, false) }, onGo = { HomeSettings.putBool(this, "recents_gesture", false); accessNext = true })
                    else { RecentsGesture.shadeChanged(this); if (!on && !RecentsGesture.gestureOn(this)) RecentsGesture.turnOff(this); if (on) askAccess(L("Para leer los avisos,", "To read your notifications,")) }
                }),
            ui.row(L("Controles al bajar por la derecha", "Controls from the right side"),
                L("Opcional, con el panel de arriba encendido: Wi‑Fi, Bluetooth, linterna, brillo y demás, con el cristal de Hwalux. Los del teléfono quedan a un toque, abajo; al apagarlo vuelven a salir ellos. Algunos los cambia el teléfono en su propia ventana",
                  "Optional, with the panel above turned on: Wi‑Fi, Bluetooth, torch, brightness and more, on Hwalux glass. The phone’s own stay one tap away, at the bottom; turn this off and they come back. The phone changes some of them in its own window"),
                ui.switchView(Shade.rights(this)) { on -> HomeSettings.putBool(this, Shade.RIGHT, on); RecentsGesture.shadeChanged(this) }),
            ui.row(L("Botones del panel de controles", "Control panel buttons"), L("Elige cuáles salen y en qué orden", "Choose which ones show and in what order"),
                ui.valueText(L("Editar", "Edit")), { DeckEditor.show(this, ui.dark) }),
            ui.row(L("Panel con el teléfono de lado", "Panel in landscape"),
                L("Avisos y controles a la vez. Se abre deslizando desde el borde de arriba, también sobre un video; en los juegos no sale",
                  "Notifications and controls together. Swipe down from the top edge, over a video too; it stays out of games"),
                ui.switchView(Shade.sideways(this)) { on -> HomeSettings.putBool(this, Shade.SIDEWAYS, on); RecentsGesture.shadeChanged(this) }),
            ui.row(L("Usar color de la luz en el panel", "Use light color in panel"),
                L("Tiñe los controles activos, las partículas y el indicador de grabación con la paleta de luz elegida en lugar del azul clásico",
                  "Tints active controls, slider particles and the recording indicator with your chosen light palette instead of classic blue"),
                ui.switchView(Shade.lightTint(this)) { on -> HomeSettings.putBool(this, Shade.LIGHT_TINT, on); RecentsGesture.shadeChanged(this) }),
            ui.row(if (Edition.huawei) L("Botón de Huawei en el panel", "Huawei button in panel") else L("Botón del sistema en el panel", "System button in panel"),
                L("Acceso rápido al panel del teléfono abajo a la derecha en Controles. Si lo apagas, la barra queda centrada sola",
                  "Quick shortcut to the phone’s panel at the bottom right of Controls. Turn it off for a centered bar"),
                ui.switchView(Shade.sysButton(this)) { on -> HomeSettings.putBool(this, Shade.SYS_BTN, on); RecentsGesture.shadeChanged(this) }),
            ui.row(L("Volumen con los botones laterales", "Volume with the side buttons"),
                L("Al pulsarlos sale la barra de cristal a su lado, en vez del control del teléfono. En una llamada mueven el volumen de la llamada. Con alarmas, la cámara abierta o el teléfono bloqueado sigue el del teléfono",
                  "Pressing them shows the glass bar next to them instead of the phone’s own control. During a call they change the call volume. With alarms, the camera open or the phone locked, the phone’s own control stays"),
                ui.switchView(recentsGesture && VolumeKeys.wanted(this)) { on ->
                    HomeSettings.putBool(this, VolumeKeys.ON, on)
                    if (on && !RecentsGesture.isOn(this)) askService(L("Volumen con los botones laterales", "Volume with the side buttons"),
                        L("Android solo entrega los botones de volumen a un servicio de accesibilidad. Hwalux solo mira esos dos: cualquier otra tecla sigue su camino sin leerse.",
                          "Android only hands the volume buttons to an accessibility service. Hwalux only looks at those two: any other key goes on its way unread."),
                        onCancel = { HomeSettings.putBool(this, VolumeKeys.ON, false) }, onGo = { HomeSettings.putBool(this, "recents_gesture", false); accessNext = true })
                    else { RecentsGesture.volumeChanged(this); if (!on && !RecentsGesture.gestureOn(this)) RecentsGesture.turnOff(this) }
                }),
            ui.row(L("Cambiar el brillo desde el panel", "Change brightness from the panel"), L("Android pide un permiso aparte: modificar ajustes del sistema. Solo se usa para el brillo y el giro", "Android asks for a separate permission: modify system settings. It’s only used for brightness and rotation"),
                ui.valueText(if (Settings.System.canWrite(this)) L("Activo", "On") else L("Activar", "Turn on")), { backFromPhone = true; open(Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS, android.net.Uri.fromParts("package", packageName, null))) }),
        )
        }
        if (page == "globos") {
        // Globos de notificación
        section(L("Globos de notificación", "Notification badges"))
        badgeAccess = Badges.hasAccess(this)
        card(
            ui.row(L("Mostrar globos", "Show badges"), L("Número de avisos sobre iconos, carpetas y dock", "Notification count on icons, folders and dock"), ui.switchView(Badges.enabled(this)) { v -> HomeSettings.putBool(this, "badges", v); if (v) askAccess(forNotices) }),
            ui.row(L("Conservar los mensajes sin abrir", "Keep unopened messages"), L("Si limpias los avisos, el número de mensajes, correo y llamadas perdidas sigue hasta que abras la app", "If you clear notifications, the number for messages, email and missed calls stays until you open the app"),
                ui.switchView(Unread.on(this)) { v -> HomeSettings.putBool(this, "badges_keep", v); if (!v) Unread.forget(); LockNotices.service?.recount() }),
            ui.row(L("Acceso a notificaciones", "Notification access"), if (badgeAccess) (if (Edition.hasGesture(this)) L("Concedido. Se cuentan y, si usas el reloj del bloqueo, se enseñan ahí", "Granted. They’re counted and, if you use the lock clock, shown there") else L("Concedido. Solo se cuentan", "Granted. They’re only counted")) else L("Necesario para contar los avisos. Toca para concederlo", "Needed to count notifications. Tap to grant it"), null, { Badges.openAccess(this) }, if (badgeAccess) ui.text else ui.accent),
        )

        }
        if (page == "fondo") {
        // Fondo de pantalla
        section(L("Fondo de pantalla", "Wallpaper"))
        val glassy = ArrayList<PaletteSwatch>(); val lockGlassy = ArrayList<PaletteSwatch>()
        val sides = ArrayList<View>()
        list.addView(ui.segmented(listOf(L("Principal", "Home"), L("Bloqueo", "Lock")), if (wallLock) 1 else 0) { i -> wallLock = i == 1; for (k in sides.indices) sides[k].visibility = if (k == i) View.VISIBLE else View.GONE; backdrop.invalidate() },
            LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = ui.px(10f) })
        // El color de la luz lo comparten los dos fondos, y solo se enseña donde hay luz o cristal: sobre una foto no hace nada.
        fun colors(): List<View> = listOf(
            ui.dividerView(),
            ui.row(L("Color de la luz", "Light color"), L("Tiñe la luz y los fondos de cristal, aquí y en el otro fondo", "Tints the light and the glass wallpapers, here and on the other wallpaper"), null).apply { tag = "nodiv" },
            PalettePicker.row(this, ui, Palettes.index(this)) { i ->
                Palettes.setIndex(this, i)
                for (g in glassy + lockGlassy) g.index = i
                backdrop.palette = i; backdrop.invalidate()
            }.apply { tag = "nodiv" },
            spacer(6f).apply { tag = "nodiv" },
            sliderRow(L("Intensidad de la luz", "Light intensity"), 0, Palettes.MAX_LEVEL, Palettes.levelPct(this), " %", 5) { v ->
                Palettes.setLevelPct(this, v); backdrop.invalidate()
            },
            ui.row(L("Recorrido de luz al desbloquear", "Light sweep on unlock"), L("El color cruza la pantalla y se asienta (con Luz inmersiva)", "The color crosses the screen and settles (with Immersive light)"), ui.switchView(sp.getBoolean("unlock_wave", true)) { v -> HomeSettings.putBool(this, "unlock_wave", v) }),
        )

        // Principal: las miniaturas, y debajo solo lo que vale para lo elegido (la foto o el color de la luz).
        val photo = Wallpaper.mode(this) == Wallpaper.MODE_PHOTO
        val home = ArrayList<View>()
        home += ui.row(L("Escritorio y apps recientes", "Home screen and recent apps"), L("La luz sola se mueve; los demás quedan quietos", "The light alone moves; the others stay still"), null).apply { tag = "nodiv" }
        home += PalettePicker.sceneRow(this, ui, glassy) { i -> if (i < 0) Wallpaper.setMode(this, Wallpaper.MODE_LIGHT) else Wallpaper.setScene(this, i); if (photo) lookAgain() }.apply { tag = "nodiv" }
        home += spacer(10f)
        if (photo) {
            home += ui.row(L("Tu foto", "Your photo"), L("Puesta en el escritorio. Toca para elegir otra", "On the home screen. Tap to choose another"), null, { pickPhoto() })
            home += ui.row(L("Encuadrar la foto", "Frame the photo"), L("Arrástrala y acércala para elegir qué parte se ve", "Drag and zoom it to choose which part shows"), null, { FramingActivity.start(this, null, REQ_FRAME) })
            home += ui.row(L("Mover la foto con las páginas", "Move the photo with the pages"), L("Apagado: quieta y con tu encuadre", "Off: still, with your framing"), ui.switchView(Wallpaper.roams(this)) { v -> Wallpaper.setRoams(this, v) })
        } else {
            if (Wallpaper.hasPhoto(this)) home += ui.row(L("Volver a tu foto", "Back to your photo"), L("La última que elegiste", "The last one you chose"), null, {
                Wallpaper.setMode(this, Wallpaper.MODE_PHOTO); for (g in glassy) g.chosen = false
                Notice.show(this, L("Foto puesta en el escritorio", "Photo set on the home screen")); lookAgain()
            })
            home += ui.row(L("Elegir foto de la galería", "Choose a photo from the gallery"), L("El cristal la desenfoca y refracta", "The glass blurs and refracts it"), null, { pickPhoto() })
            home += colors()
        }
        sides.add(card(*home.toTypedArray()))

        // Bloqueo: o el mismo que el principal, o uno propio; con el propio aparecen sus miniaturas y su foto.
        val ours = Wallpaper.lockOurs(this); val same = ours && Wallpaper.lockFollows(this)
        val clock = Edition.hasGesture(this) && LockActivity.wanted(this)
        val lock = ArrayList<View>()
        lock += ui.row(L("Fondo del bloqueo", "Lock screen wallpaper"), if (clock) L("En el reloj a pantalla completa y en el bloqueo del teléfono", "On the full-screen clock and the phone’s lock screen") else L("El de la pantalla de bloqueo del teléfono", "The phone’s lock screen wallpaper"), null).apply { tag = "nodiv" }
        if (clock) lock += ui.row(L("Elegirlo con el reloj a la vista", "Choose it with the clock in view"), L("Se ve el bloqueo entero mientras cambias el fondo", "You see the whole lock screen while you change the wallpaper"), ui.chevron(),
            { backFromPhone = true; startActivity(Intent(this, LockEditor::class.java).putExtra(LockEditor.WALL, true)) })
        lock += sized(ui.segmented(listOf(L("Igual que el principal", "Same as home"), L("Propio", "Its own")), if (same) 0 else 1) { i ->
            if (i == 0 && !same) { Wallpaper.followMain(this); lockChanged() }
            else if (i == 1 && same) Thread { Wallpaper.detach(applicationContext); runOnUiThread { lockChanged() } }.start()
        }, -1f)
        lock += spacer(10f)
        if (!same) {
            val lockShot = Wallpaper.lockPhoto(this) != null
            lock += ui.dividerView()
            lock += spacer(10f)
            lock += PalettePicker.sceneRow(this, ui, lockGlassy, if (ours && !lockShot) PalettePicker.chosen(Wallpaper.lockMode(this), Wallpaper.lockScene(this)) else -2) { i -> Wallpaper.setLockScene(this, i); lockChanged() }.apply { tag = "nodiv" }
            lock += spacer(10f)
            if (lockShot) {
                lock += ui.row(L("Tu foto", "Your photo"), L("Puesta en el bloqueo. Toca para elegir otra", "On the lock screen. Tap to choose another"), null, { pickPhoto() })
                lock += ui.row(L("Encuadrar la foto", "Frame the photo"), L("Arrástrala y acércala para elegir qué parte se ve", "Drag and zoom it to choose which part shows"), null, { FramingActivity.start(this, null, REQ_FRAME, Wallpaper.LOCK) })
            } else {
                lock += ui.row(L("Elegir foto de la galería", "Choose a photo from the gallery"), L("La encuadras antes de ponerla", "You frame it before it’s set"), null, { pickPhoto() })
                lock += colors()
            }
        }
        // Profundidad: la persona de la foto delante de la hora. Hwalux la recorta en el teléfono (no en la edición de tienda).
        if (clock && Wallpaper.lockMode(this) == Wallpaper.MODE_PHOTO && Depth.available(this)) {
            lock += ui.dividerView()
            // Como en iOS: si la persona tapa demasiado la hora, no se pone y se dice; al encuadrar se ve en vivo.
            val why = if (Depth.on(this) && Depth.hides(this)) L("Ahora sin profundidad: la persona tapa la hora. En «Encuadrar la foto» ves en vivo dónde dejarla", "No depth right now: the person covers the time. In “Frame the photo” you see live where to place it")
                else L("La persona o la mascota de tu foto queda delante de la hora. Se recorta en el teléfono: la foto no sale de él. Al encuadrar se ve cómo queda", "The person or pet in your photo stays in front of the time. It’s cut out on the phone: the photo never leaves it. Framing shows how it looks")
            lock += ui.row(L("Profundidad", "Depth"), why, ui.switchView(Depth.on(this)) { v -> depth(v) })
        }
        // Ocupa el sitio de la otra, que se esconde: sin el hueco entre tarjetas.
        sides.add(card(*lock.toTypedArray()))
        (sides[1].layoutParams as LinearLayout.LayoutParams).topMargin = 0
        sides[if (wallLock) 0 else 1].visibility = View.GONE

        }
        if (page == "colores") {
        // Tono
        section(L("Tono", "Theme"))
        val mode = Prefs.darkMode(this)
        card(
            ui.row(L("Tono", "Theme"), L("Sistema: el que tenga el teléfono", "System: whatever the phone uses"), sized(ui.segmented(listOf(L("Sistema", "System"), L("Claro", "Light"), L("Oscuro", "Dark")), when (mode) { 0 -> 1; 1 -> 2; else -> 0 }) { i ->
                Prefs.setDarkMode(this, when (i) { 1 -> 0; 2 -> 1; else -> -1 })
                recreate()
            }, 220f)),
        )

        }
        if (page == "colores") {
        section(L("Widgets", "Widgets"))
        card(
            ui.row(L("Color de los widgets", "Widget color"), L("Relojes, calendario, mapa y batería de Hwalux", "Hwalux clocks, calendar, map and battery"), null).apply { tag = "nodiv" },
            sized(WidgetTint.picker(this, ui) { }, -1f),
            spacer(12f),
        )

        }
        if (page == "cristal") {
        // Cristal
        section(L("Cristal", "Glass"))
        val preview = GlassPreview(this, dark).apply {
            blurDp = s.blurDp.toFloat(); refractDp = s.refractDp.toFloat(); tintPct = s.tintPct.toFloat()
            layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, ui.px(170f)).apply { topMargin = ui.px(12f); bottomMargin = ui.px(6f) }
        }
        card(
            preview.apply { tag = "nodiv" },
            sized(ui.segmented(listOf(L("Luminoso", "Luminous"), L("Espacial", "Space")), if (GlassMaterial.space) 1 else 0) { i ->
                HomeSettings.putInt(this, "glass_style", i); GlassMaterial.space = i == 1; preview.invalidate()
            }, -1f),
            sliderRow(L("Desenfoque", "Blur"), 0, 40, s.blurDp, " dp") { v -> HomeSettings.putInt(this, "blur_dp", v); preview.blurDp = v.toFloat() },
            sliderRow(L("Refracción del borde", "Edge refraction"), -30, 40, s.refractDp, " dp") { v -> HomeSettings.putInt(this, "refract_dp", v); preview.refractDp = v.toFloat() },
            sliderRow(L("Tinte del cristal", "Glass tint"), 0, 60, s.tintPct, " %") { v -> HomeSettings.putInt(this, "tint_pct", v); preview.tintPct = v.toFloat() },
            ui.row(L("Restablecer valores por defecto", "Restore defaults"), L("Desenfoque 16 dp, refracción 14 dp, tinte 14 %", "Blur 16 dp, refraction 14 dp, tint 14 %"), null, {
                getSharedPreferences(HomeSettings.FILE, MODE_PRIVATE).edit().remove("blur_dp").remove("refract_dp").remove("tint_pct").apply()
                recreate()
            }, ui.accent),
        )

        }
        if (page == "cristal") {
        // Dock y widgets
        section(L("Dock y widgets", "Dock and widgets"))
        card(
            ui.row(L("Fondo del dock", "Dock background"), L("Repisa: un canto de luz con el reflejo de los iconos. Horizonte: el cristal sube desde el borde, sin marco", "Shelf: an edge of light that mirrors the icons. Horizon: glass rising from the edge, frameless"), null).apply { tag = "nodiv" },
            sized(ui.segmented(listOf(L("Ninguno", "None"), L("Cristal", "Glass"), L("Repisa", "Shelf"), L("Horizonte", "Horizon")), if (s.dockGlass) s.dockStyle + 1 else 0) { i ->
                if (i > 0) HomeSettings.putInt(this, "dock_style", i - 1)
                HomeSettings.putBool(this, "dock_glass", i > 0)
            }, -1f),
            ui.row(L("Fondo de cristal de los widgets", "Glass behind widgets"), L("Tarjeta de cristal detrás de cada widget", "A glass card behind each widget"), ui.switchView(s.widgetGlass) { v -> HomeSettings.putBool(this, "widget_glass", v) }),
        )

        }
        if (page == "gestos" && Edition.hasGesture(this)) {
        // Gestos
        section(L("Con el servicio de Hwalux", "With the Hwalux service"))
        recentsGesture = RecentsGesture.isOn(this)
        val gesture = if (!Edition.huawei) emptyArray() else arrayOf<View>(
            ui.row(L("Gesto natural desde la barra (experimental)", "Natural gesture from the bar (experimental)"), if (RecentsGesture.buttons(this)) L("En pausa: el teléfono usa botones. Vuelve solo al poner la navegación por gestos", "Paused: the phone uses buttons. It comes back by itself when gesture navigation is on")
                else L("La app sigue al dedo: suelta para ir al inicio, detente para ver las recientes", "The app follows your finger: let go to go home, pause to see recent apps"),
                ui.switchView(recentsGesture && RecentsGesture.gestureOn(this)) { on ->
                    HomeSettings.putBool(this, "recents_gesture", on)
                    if (on && !RecentsGesture.isOn(this)) askService(L("Gesto natural desde la barra", "Natural gesture from the bar"),
                        L("Al deslizar desde la barra toma una imagen de la app para animarla. Conserva en memoria las de las últimas 4 apps, media hora como mucho, para enseñarlas al cambiar entre ellas o volver a abrirlas. Nunca se escriben en el teléfono ni se envían.", "When you swipe from the bar it takes an image of the app to animate it. It keeps those of the last 4 apps in memory, for half an hour at most, to show them when you switch between apps. They are never written to the phone or sent."))
                    else if (!on) RecentsGesture.turnOff(this)
                }))
        card(*gesture,
            ui.row(L("Doble toque para bloquear", "Double tap to lock"), L("Dos toques en un hueco vacío del escritorio. Con el reloj a pantalla completa, aparece él antes de apagarse", "Two taps on an empty spot of the home screen. With the full-screen clock, it shows up before the screen turns off"),
                ui.switchView(recentsGesture && RecentsGesture.tapLock(this)) { on ->
                    HomeSettings.putBool(this, "tap_lock", on)
                    if (on && !RecentsGesture.isOn(this)) askService(L("Doble toque para bloquear", "Double tap to lock"),
                        L("Android solo deja apagar la pantalla a un servicio de accesibilidad. Para esto no toma imágenes.", "Android only lets an accessibility service turn the screen off. It doesn’t take images for this."),
                        // El servicio estaba apagado: encenderlo para esto no debe traer también el gesto de la barra.
                        onCancel = { HomeSettings.putBool(this, "tap_lock", false) }, onGo = { HomeSettings.putBool(this, "recents_gesture", false) })
                    else if (!on && !RecentsGesture.gestureOn(this)) RecentsGesture.turnOff(this)
                }),
            ui.row(L("Botón para girar", "Rotate button"), L("Con el giro bloqueado, al poner el teléfono de lado sale un botón unos segundos. Tócalo y gira solo esa vez: el bloqueo sigue puesto, y al salir de la app vuelve a como estaba", "With rotation locked, turning the phone sideways shows a button for a few seconds. Tap it to rotate just this once: the lock stays on, and leaving the app puts everything back"),
                ui.switchView(recentsGesture && TurnButton.wanted(this)) { on ->
                    HomeSettings.putBool(this, TurnButton.ON, on)
                    if (on && !RecentsGesture.isOn(this)) askService(L("Botón para girar", "Rotate button"),
                        L("Android solo deja poner un botón encima de las demás apps a un servicio de accesibilidad. Para esto no toma imágenes.", "Android only lets an accessibility service put a button on top of other apps. It doesn’t take images for this."),
                        onCancel = { HomeSettings.putBool(this, TurnButton.ON, false) }, onGo = { HomeSettings.putBool(this, "recents_gesture", false) })
                    else { RecentsGesture.turnChanged(this); if (!on && !RecentsGesture.gestureOn(this)) RecentsGesture.turnOff(this) }
                }),
            *(if (!Edition.huawei) emptyArray() else arrayOf<View>(ui.row(L("Que EMUI no lo cierre", "Keep EMUI from closing it"),
                L("Si el gesto deja de funcionar al rato: en Inicio de aplicaciones, Hwalux Launcher en «Gestionar manualmente» con todo encendido", "If the gesture stops working after a while: in App launch, set Hwalux Launcher to “Manage manually” with everything on"),
                null, { RecentsGesture.openLaunchManager(this) }))),
        )

        }
        if (page == "gestos") {
        section(L("En el escritorio", "On the home screen"))
        card(
            ui.row(L("Abrir el cajón deslizando", "Swipe to open the drawer"), L("Con «Arriba», hacia abajo se abren los avisos", "With “Up”, swiping down opens notifications"), null).apply { tag = "nodiv" },
            sized(ui.segmented(listOf(L("Arriba", "Up"), L("Abajo", "Down"), L("Ambos", "Both")), HomeSettings.drawerWay(getSharedPreferences(HomeSettings.FILE, MODE_PRIVATE))) { i ->
                getSharedPreferences(HomeSettings.FILE, MODE_PRIVATE).edit().putInt("drawer_swipe", i).apply()
            }, -1f),
            spacer(10f),
            ui.dividerView(),
            ui.row(L("Panel de widgets", "Widget panel"), L("Desliza a la derecha en la primera página para abrirlo. Tú eliges qué widgets lleva", "Swipe right on the first page to open it. You choose which widgets it has"),
                ui.switchView(sp.getBoolean(SidePanel.ON, false)) { v -> HomeSettings.putBool(this, SidePanel.ON, v) }),
            ui.row(L("Mantener presionado", "Press and hold"), L("Lo que tardan en salir las opciones", "How long until the options show up"), null).apply { tag = "nodiv" },
            sized(ui.segmented(listOf(L("Corto", "Short"), L("Medio", "Medium"), L("Largo", "Long")), sp.getInt("hold", 1).coerceIn(0, 2)) { i -> HomeSettings.putInt(this, "hold", i) }, -1f),
            spacer(12f),
        )

        }
        if (page == "barra") {
        // Barras del sistema
        section(L("Barra de navegación", "Navigation bar"))
        card(
            ui.row(L("Estilo", "Style"), L("Integrada: transparente. Si el sistema la pinta blanca, prueba Translúcida", "Integrated: transparent. If the system paints it white, try Translucent"), null).apply { tag = "nodiv" },
            sized(ui.segmented(listOf(L("Integrada", "Integrated"), L("Translúcida", "Translucent"), L("Sistema", "System")), sp.getInt("nav_style", 0).coerceIn(0, 2)) { i -> HomeSettings.putInt(this, "nav_style", i) }, -1f),
            *(if (!Edition.huawei || !Edition.hasGesture(this)) emptyArray() else {
                val led = RecentsGesture.isOn(this) && RecentsGesture.gestureOn(this)
                arrayOf<View>(spacer(10f), ui.dividerView(), ui.row(L("Ocultar la barra en el escritorio", "Hide the bar on the home screen"),
                    if (led) L("Solo se ve dentro de las apps", "It only shows inside apps") else L("Necesita el gesto natural desde la barra. Toca aquí para encenderlo", "Needs the natural gesture from the bar. Tap here to turn it on"),
                    ui.switchView(led && sp.getBoolean("nav_hide_home", true)) { v -> HomeSettings.putBool(this, "nav_hide_home", v); if (v && !led) barGesture() },
                    if (led) null else ({ barGesture() })).missing(!led))
            }),
            spacer(10f),
        )
        if (Edition.hasGesture(this) && StatusIcons.offered(this)) {
            // Iconos del sistema que no se quieren ver arriba ni en el panel de avisos.
            section(L("Ocultar en la barra de estado", "Hide in the status bar"))
            fun copy(cmd: String) {
                getSystemService(android.content.ClipboardManager::class.java)?.setPrimaryClip(android.content.ClipData.newPlainText("Hwalux", cmd))
                Notice.show(this, L("Comando copiado", "Command copied"))
            }
            if (!StatusIcons.canWrite(this)) card(
                ui.row(L("Hace falta un permiso", "A permission is needed"), L("Para ocultar NFC, Bluetooth, vibración y otros, también en el panel de avisos. Android solo deja darlo una vez, desde la depuración. Se conserva al reiniciar o actualizar Hwalux", "To hide NFC, Bluetooth, vibrate and others, also in the notification panel. Android only lets it be given once, through debugging. It stays after restarting or updating Hwalux"), null),
                *(if (!Shizu.offered(this)) emptyArray() else arrayOf<View>(shizukuRow())),
                ui.row(L("Desde una computadora", "From a computer"), L("Con la depuración USB activa y el teléfono conectado, ejecuta el comando con adb. Toca para copiarlo", "With USB debugging on and the phone connected, run the command with adb. Tap to copy it"), ui.chevron(), { copy(StatusIcons.GRANT) }),
            )
            else {
                val off = StatusIcons.hidden(this)
                card(*StatusIcons.ALL.map { (slot, name) ->
                    ui.row(name, null, ui.switchView(slot in off) { on -> if (!StatusIcons.set(this, slot, on)) Notice.show(this, L("No se pudo cambiar", "Couldn’t change it")) })
                }.toTypedArray())
            }
        }

        }
        if (page == "permisos") permissions(sp)
        if (page == "shizuku") shizuku(sp)
        if (page == "anim") {
        // Animaciones
        section(L("Animaciones", "Animations"))
        val openAnim = sp.getInt("open_anim", 0).coerceIn(0, 1)
        card(
            ui.row(L("Abrir apps", "Opening apps"), L("Hwalux crece desde el icono con el color de la app", "Hwalux grows from the icon with the app’s color"), null).apply { tag = "nodiv" },
            sized(ui.segmented(listOf("Hwalux", L("Sistema", "System")), openAnim) { i -> HomeSettings.putInt(this, "open_anim", i) }, -1f),
            spacer(10f),
            ui.dividerView(),
            *(if (!Edition.hasGesture(this)) emptyArray() else arrayOf<View>(ui.row(L("Cargar la app al tocar", "Load the app on tap"), if (!service) noService else L("Se abre antes: carga mientras su ventana crece", "Opens sooner: it loads while its window grows"),
                ui.switchView(service && sp.getBoolean("open_early", true)) { v -> HomeSettings.putBool(this, "open_early", v); if (v && !service) earlyService() }, if (service) null else ({ earlyService() })).missing(!service), ui.dividerView())),
            ui.row(L("Velocidad", "Speed"), L("Apps, carpetas, menús y cajón. Rápida dura la mitad", "Apps, folders, menus and drawer. Fast takes half the time"), null).apply { tag = "nodiv" },
            sized(ui.segmented(listOf(L("Suave", "Gentle"), "Normal", L("Rápida", "Fast")), sp.getInt("anim_speed", 1).coerceIn(0, 2)) { i -> HomeSettings.putInt(this, "anim_speed", i) }, -1f),
            spacer(10f),
            ui.dividerView(),
            ui.row(L("Cambio de página", "Page transition"), L("Toca la que más te guste", "Tap the one you like best"), null).apply { tag = "nodiv" },
            sized(FxPicker(this, Prefs.isDark(this), ui.accent, sp.getInt("page_fx", 0).coerceIn(0, 2)) { i -> HomeSettings.putInt(this, "page_fx", i) }, -1f),
            spacer(10f),
        )
        if (NativeOpen.offered && Shizu.offered(this)) {
            section(L("Con Shizuku", "With Shizuku"))
            card(ui.row(L("La ventana real y las recientes de EMUI", "The real window and EMUI recents"), L("Animaciones con la propia app en vez de una imagen. Están en Sistema → Shizuku", "Animations with the app itself instead of a picture. They’re in System → Shizuku"), ui.chevron(), { goPage("shizuku") }))
        }

        }
        if (page == "sistema") {
        // Sistema
        section(L("Sistema", "System"))
        card(
            ui.row(L("Ir al escritorio Hwalux", "Go to the Hwalux home screen"), if (Safety.isSafeMode(this)) L("Está en modo seguro: tócalo para reactivarlo", "It’s in safe mode: tap to turn it back on") else L("Abre el launcher", "Opens the launcher"), null, {
                Safety.clearSafeMode(this)
                open(HomeActivity.open(this))
            }),
            ui.row(L("Elegir launcher predeterminado", "Choose default launcher"), null, null, { open(Intent(Settings.ACTION_HOME_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }),
            ui.row(L("Volver al launcher del teléfono", "Back to the phone’s launcher"), null, null, { Safety.openStockLauncher(this) }),
        )
        section(L("Batería", "Battery"))
        card(
            ui.row(L("Ahorro de batería", "Battery saver"), L("La luz se queda quieta y no sigue la inclinación. Se activa solo con el ahorro de energía del teléfono", "The light stays still and doesn’t follow the tilt. Turns on by itself with the phone’s power saving"), ui.switchView(s.saver) { v -> HomeSettings.putBool(this, "saver", v) }),
        )

        }
        if (page == "sistema") {
        // Copia de seguridad
        section(L("Copia de seguridad", "Backup"))
        card(
            ui.row(L("Guardar una copia", "Save a backup"), L("Escritorio, widgets, notas, ajustes y fondo, en un archivo", "Home screen, widgets, notes, settings and wallpaper, in one file"), null, { saveBackup() }),
            ui.row(L("Restaurar una copia", "Restore a backup"), L("Sustituye el escritorio actual", "Replaces the current home screen"), null, { pickBackup() }),
        )

        }
        if (page == "sistema") {
        // Restablecer
        section(L("Restablecer", "Reset"))
        card(
            ui.row(L("Restablecer estos ajustes", "Reset these settings"), L("Vuelven a como venían. El escritorio no cambia", "They go back to how they came. The home screen doesn’t change"), null, {
                GlassConfirm.show(this, ui.dark, L("¿Restablecer los ajustes?", "Reset the settings?"), L("Todas las opciones de Hwalux vuelven a como venían. Tus apps, carpetas y widgets se quedan donde están.", "Every Hwalux option goes back to how it came. Your apps, folders and widgets stay where they are."),
                    L("Restablecer", "Reset"), true) { HomeSettings.reset(this); recreate() }
            }, ui.accent),
            ui.row(L("Restablecer el diseño del escritorio", "Reset the home screen layout"), L("Orden, carpetas, widgets y dock", "Order, folders, widgets and dock"), null, {
                GlassConfirm.show(this, ui.dark, L("¿Restablecer el escritorio?", "Reset the home screen?"),
                    L("Se pierden el orden, las carpetas, los widgets y el dock. Las apps no se desinstalan.", "The order, folders, widgets and dock are lost. Apps are not uninstalled."),
                    L("Restablecer", "Reset"), true) {
                    sp.edit().putBoolean("reset_layout", true).commit()
                    Notice.show(this, L("Se aplicará al volver al escritorio", "It will apply when you go back to the home screen"))
                }
            }, ui.danger),
        )

        }
        if (page == "sistema") {
        if (Updates.offered(this)) {
        section(L("Versiones nuevas", "New versions"))
        card(ui.row(L("Avisar de versiones nuevas", "Tell me about new versions"), L("Pregunta a GitHub una vez al día como mucho. No descarga nada por su cuenta", "Asks GitHub once a day at most. It never downloads anything by itself"),
            ui.switchView(Updates.on(this)) { on -> Updates.set(this, on) }))
        }
        section(L("Información", "About"))
        card(ui.row(L("Ver la presentación", "See the introduction"), L("Lo que hace Hwalux, en menos de un minuto", "What Hwalux does, in under a minute"), null, { Tour.open(this) }),
            ui.row(L("Privacidad", "Privacy"), L("Qué datos usa la app y qué sale del teléfono", "What data the app uses and what leaves the phone"), null, { Privacy.show(this, ui.dark) }))

        }
        if (page == "fluidez") fluency()
        if (page == "sistema") project()
        if (page == "sistema" && Edition.hasLab(this)) {
        // Avanzado
        section(L("Avanzado", "Advanced"))
        card(
            ui.row(L("Laboratorio de cristal", "Glass lab"), L("Pruebas del material y del fondo animado", "Tests of the material and the live wallpaper"), null, { open(Intent(this, MainActivity::class.java)) }),
        )

        }
        list.addView(TextView(this).apply {
            setTextColor(ui.text2); textSize = 12f
            text = "Hwalux Launcher ${packageManager.getPackageInfo(packageName, 0).versionName}"
            gravity = Gravity.CENTER
            setPadding(0, ui.px(20f), 0, 0)
        })
        if (kept == null) setContentView(root)
        bar?.let { b -> val i = tabOf(page); if (b.chosen != i) b.choose(i, kept != null); b.shrink(false) }
        if (kept != null && way != 0) { scroll.alpha = 0f; scroll.translationX = way * 26f * ui.d; scroll.postOnAnimation { enter.start(0f, 1f, 0f, 0.26f, 1f, 0.003f) } }
        val y = keepY; keepY = 0
        if (y > 0) scroll.viewTreeObserver.addOnPreDrawListener(object : android.view.ViewTreeObserver.OnPreDrawListener {
            override fun onPreDraw(): Boolean { scroll.viewTreeObserver.removeOnPreDrawListener(this); scroll.scrollTo(0, y); return true }
        })
    }

    // ---------------- Composición ----------------

    private fun seat() {
        val pad = ui.px(16f)
        scroller?.setPadding(0, insets.top, 0, 0)
        list.setPadding(pad + insets.left, ui.px(14f), pad + insets.right, insets.bottom + ui.px(FloatBar.TAKES))
        (bar?.layoutParams as? FrameLayout.LayoutParams)?.let { p -> val m = (insets.bottom + ui.px(12f - FloatBar.ROOM)).coerceAtLeast(0); if (p.bottomMargin != m) { p.bottomMargin = m; bar?.requestLayout() } }
    }


    private fun section(t: String) = list.addView(ui.section(t))

    private fun card(vararg rows: View): View {
        val c = ui.card()
        for (i in rows.indices) {
            // Una línea ya puesta a mano (una View sin más) no lleva otra al lado.
            if (i > 0 && rows[i - 1] !is Spacer && rows[i] !is Spacer && rows[i - 1].tag != "nodiv" &&
                rows[i - 1].javaClass != View::class.java && rows[i].javaClass != View::class.java) c.addView(ui.dividerView())
            c.addView(rows[i])
        }
        // Dos tarjetas seguidas, sin título en medio, quedaban pegadas y con los bordes uno sobre otro.
        val next = list.getChildAt(list.childCount - 1)?.tag == CARD
        c.tag = CARD
        list.addView(c, ui.lp().apply { if (next) topMargin = ui.px(12f) })
        backdrop.register(c)
        return c
    }

    /** Ajusta el ancho de un control; -1 = ancho completo. */
    private fun sized(v: View, widthDp: Float): View {
        v.layoutParams = LinearLayout.LayoutParams(if (widthDp < 0) MATCH_PARENT else ui.px(widthDp), WRAP_CONTENT)
        return v
    }

    private class Spacer(ctx: android.content.Context) : View(ctx)
    private val CARD = "card"
    /** Lo que ocupa el desvanecido de abajo, en dp: la barra y algo más. */
    private val FADE = 124f

    private fun spacer(dp: Float): View = Spacer(this).apply { layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, ui.px(dp)) }

    private fun sliderRow(name: String, minV: Int, maxV: Int, value: Int, unit: String, step: Int = 1, onChange: (Int) -> Unit) =
        ui.sliderRow(name, minV, maxV, value, unit, step, onChange)

    /** El del bloqueo no se ve desde aquí: se le da al teléfono cuando ya no se toca nada y se dice cuándo está. */
    private var waitingPush = false
    private val pushLock: Runnable = object : Runnable {
        override fun run() {
            val done = Notice.busy(this@HomeSettingsActivity, L("Poniendo el fondo del bloqueo…", "Setting the lock screen wallpaper…"))
            if (done == null) { window.decorView.postDelayed(this, 600L); return }
            waitingPush = false
            Thread {
                val ok = Wallpaper.push(applicationContext)
                runOnUiThread { done(if (ok) L("Fondo del bloqueo puesto", "Lock screen wallpaper set") else L("El teléfono no permitió cambiar el suyo", "The phone didn’t allow changing its own"), ok) }
            }.start()
        }
    }
    /** La página se rehace donde estaba, cuando el interruptor o la miniatura ya se han movido. */
    private fun lookAgain() {
        if (isFinishing || isDestroyed) return
        list.postDelayed({
            if (!isFinishing && page == "fondo") {
                val y = (list.parent as ScrollView).scrollY
                goPage("fondo")
                (list.parent as ScrollView).let { s -> s.post { s.scrollTo(0, y) } }
            }
        }, 260L)
    }
    private fun lockChanged() {
        if (isFinishing || isDestroyed) return
        // Con otra foto u otro encuadre, la persona se recorta de nuevo ya, antes de que se vea el bloqueo.
        if (Depth.on(this)) { val app = applicationContext; Thread { Depth.make(app) }.start() }
        lookAgain()
        waitingPush = true; window.decorView.removeCallbacks(pushLock); window.decorView.postDelayed(pushLock, 900L)
    }

    /** Enciende la profundidad recortando ya a la persona, para saber si en la foto sale alguien; si no, se queda apagada. */
    private fun depth(on: Boolean) {
        Depth.setOn(this, on)
        if (!on) { lockChanged(); return }
        Notice.show(this, L("Recortando a la persona…", "Cutting out the person…"))
        val app = applicationContext
        Thread {
            val r = Depth.make(app)
            runOnUiThread {
                if (r != Depth.OK && r != Depth.TOO_MUCH) Depth.setOn(app, false)
                if (isFinishing || isDestroyed) return@runOnUiThread
                Notice.show(this, when (r) {
                    Depth.OK -> L("Listo: la persona queda delante de la hora", "Done: the person stays in front of the time")
                    Depth.TOO_MUCH -> L("La persona tapa la hora: encuadra la foto para dejarle sitio", "The person covers the time: frame the photo to make room")
                    Depth.NO_ONE -> L("No encontré a una persona ni a una mascota en la parte que se ve de la foto", "Couldn’t find a person or pet in the visible part of the photo")
                    Depth.NO_PHOTO -> L("El bloqueo no tiene una foto puesta", "The lock screen has no photo set")
                    else -> L("No se pudo recortar la foto", "Couldn’t cut out the photo")
                })
                lockChanged()
            }
        }.start()
    }

    private fun pickPhoto() {
        val i = Intent(Intent.ACTION_GET_CONTENT).setType("image/*").addCategory(Intent.CATEGORY_OPENABLE)
        try {
            @Suppress("DEPRECATION")
            startActivityForResult(Intent.createChooser(i, L("Elige una foto", "Choose a photo")), 9)
        } catch (_: Throwable) { Notice.show(this, L("No hay galería disponible", "No gallery available")) }
    }

    private var keeping = false
    private fun keepIcons() {
        if (keeping) return
        keeping = true
        Notice.show(this, L("Guardando tus iconos…", "Saving your icons…"))
        val app = applicationContext
        Thread {
            val n = IconVault.save(app)
            runOnUiThread {
                keeping = false
                if (n > 0) HomeSettings.putInt(app, "icon_source", IconVault.SAVED)
                if (isFinishing || isDestroyed) return@runOnUiThread
                Notice.show(this, if (n > 0) L("$n iconos guardados", "$n icons saved") else L("No se pudieron guardar los iconos", "Couldn’t save the icons"))
                if (page == "escritorio") goPage("escritorio")
            }
        }.start()
    }

    /** La muestra no requiere permisos. Solo se sustituye el aviso del sistema con confirmación expresa. */
    private fun bannerRow(): View {
        val title = L("Usar banners de Hwalux", "Use Hwalux banners")
        val restore = Banners.pending(this)
        val enabled = Banners.wanted(this)
        val writable = StatusIcons.canWrite(this)
        val description = when {
            restore -> L("Falta restaurar los banners del teléfono. Toca para reintentar.", "Phone banners still need restoring. Tap to retry.")
            !writable -> L("Necesita el permiso para modificar la barra de estado. Toca para ver cómo darlo.", "This needs the status bar permission. Tap for instructions.")
            !Safety.isHome(this) -> L("Elige Hwalux como inicio predeterminado.", "Set Hwalux as your default home app.")
            else -> L("Avisos importantes en vertical y con el teléfono desbloqueado. Toca para abrir o desliza para ocultar.",
                      "Important notifications in portrait while unlocked. Tap to open or swipe to hide.")
        }
        fun change(on: Boolean) {
            val ok = Banners.set(this, on)
            goPage(page)
            if (!ok) Notice.show(this, if (Banners.pending(this))
                L("Devuelve el permiso de la barra de estado y vuelve a intentarlo", "Restore the status bar permission and try again")
                else L("Comprueba el acceso a avisos, Accesibilidad y el inicio predeterminado", "Check notification access, Accessibility and your default home app"))
        }
        if (!writable && !enabled) return ui.row(title, description, ui.chevron(), { goPage("barra") })
        if (restore) return ui.row(L("Restaurar banners", "Restore banners"), description, ui.chevron(), { change(false) })
        return ui.row(title, description, ui.switchView(enabled) { on ->
            when {
                !on -> change(false)
                !Badges.hasAccess(this) -> { goPage(page); askAccess(forNotices) }
                !RecentsGesture.isOn(this) -> {
                    goPage(page)
                    askService(title, L("Hwalux usa este servicio para mostrar el banner sobre otras apps.", "Hwalux uses this service to display banners over other apps."))
                }
                !Badges.connected -> {
                    Badges.ensureConnected(this); goPage(page)
                    Notice.show(this, L("Espera a que se conecten los avisos y vuelve a intentarlo", "Wait for notification access to connect and try again"))
                }
                else -> GlassConfirm.show(this, ui.dark, L("¿Sustituir los banners de EMUI?", "Replace EMUI banners?"),
                    L("Hwalux apagará los banners de EMUI para todas las apps. Los avisos seguirán en el panel. No verás banners en horizontal, durante el bloqueo ni con No molestar.\n\nAl desactivar esta opción se recuperará el ajuste anterior. Apágala antes de desinstalar Hwalux.",
                      "Hwalux will turn off EMUI banners for all apps. Notifications stay in the panel. Banners won’t appear in landscape, while locked or in Do Not Disturb.\n\nTurning this off restores the previous setting. Turn it off before uninstalling Hwalux."),
                    L("Sustituir", "Replace"), false, onCancel = { goPage(page) }) { change(true) }
            }
        })
    }

    // ---------------- Apps de bancos ----------------

    /** Apps en las que el servicio se apaga solo: ver [Pause]. */
    /** Recién elegido un banco y sin nada preparado para volver: se enseña ahora, no cuando Hwalux ya está apagado. */
    private fun offerKeys() { if (!Pause.auto(this) && !Pause.shortcut(this)) Pause.guide(this, ui.dark) }

    /** Los pasos para que se encienda solo. Con Shizuku en marcha basta un toque; si no, el comando y la guía completa. */
    private fun aloneGuide() {
        val title = L("Que se encienda solo", "Turn on by itself")
        if (Shizu.offered(this) && Shizu.running) {
            GlassConfirm.show(this, ui.dark, title, L("Shizuku está encendido y puede dar el permiso ahora mismo.\n\n1. Toca «Dar el permiso».\n2. Acepta cuando Shizuku te pregunte.\n\nSe da una sola vez. Después puedes apagar Shizuku o desinstalarlo: Hwalux conserva el permiso.",
                "Shizuku is running and can give the permission right now.\n\n1. Tap “Give permission”.\n2. Accept when Shizuku asks.\n\nIt’s given only once. Afterwards you can turn Shizuku off or uninstall it: Hwalux keeps the permission."),
                L("Dar el permiso", "Give permission"), false) { useShizuku("permisos") }
            return
        }
        GlassConfirm.show(this, ui.dark, title, L("Hace falta una computadora, una sola vez:\n\n1. Enciende la depuración USB en el teléfono y conéctalo con el cable.\n2. Ejecuta en la computadora el comando de Hwalux.\n3. Vuelve aquí: verás «Listo».\n\nNo tienes que instalar Shizuku. Si ya lo usas, enciéndelo y vuelve a tocar aquí: dará el permiso sin escribir el comando.",
            "You need a computer, just once:\n\n1. Turn on USB debugging on the phone and connect it with the cable.\n2. Run Hwalux’s command on the computer.\n3. Come back here: you’ll see “Ready”.\n\nYou don’t have to install Shizuku. If you already use it, start it and tap here again: it will give the permission without typing the command."),
            L("Ver la guía", "See the guide"), false, other = L("Copiar el comando", "Copy the command") to {
                getSystemService(android.content.ClipboardManager::class.java)?.setPrimaryClip(android.content.ClipData.newPlainText("Hwalux", StatusIcons.GRANT))
                Notice.show(this, L("Comando copiado", "Command copied"))
            }) { backFromPhone = true; open(Intent(Intent.ACTION_VIEW, android.net.Uri.parse(L("https://github.com/orobledo25/Hwalux/blob/main/docs/BANCOS.md#automatico", "https://github.com/orobledo25/Hwalux/blob/main/docs/BANKS.md")))) }
    }

    private fun fluency() {
        section(L("Medir", "Measure"))
        card(ui.row(L("Medir la fluidez", "Measure smoothness"), L("Cuenta los cuadros que llegan tarde en el escritorio, el cajón, las carpetas y el bloqueo. No mide el panel de avisos, la cápsula ni el volumen",
            "Counts late frames on the home screen, drawer, folders and lock screen. It doesn’t measure the notification panel, the capsule or the volume bar"), null, {
            GlassConfirm.show(this, ui.dark, L("Medir la fluidez", "Measure smoothness"),
                L("Irás al escritorio. Úsalo como siempre durante medio minuto: cambia de página, abre el cajón y una carpeta, entra y sal de una app.\n\nPara ver el resultado, vuelve a los ajustes de Hwalux. Si no vuelves, la medida se para sola a los 3 minutos.",
                  "You’ll go to the home screen. Use it as usual for half a minute: change pages, open the drawer and a folder, open and close an app.\n\nTo see the result, come back to the Hwalux settings. If you don’t, it stops by itself after 3 minutes."),
                L("Empezar", "Start"), false) { Fluency.start(this); open(HomeActivity.open(this)) }
        }, ui.accent))
        val rows = Fluency.last(this); val report = Fluency.lastReport(this)
        if (rows.isEmpty() || report == null) return
        section(L("Último resultado", "Last result"))
        card(*rows.map { (t, s) -> ui.row(t, s, null) }.toTypedArray())
        section(L("Informe", "Report"))
        card(ui.row(L("Esto es todo lo que lleva", "This is all it contains"), report, null),
            ui.row(L("Compartir el informe", "Share the report"), L("Se queda en tu teléfono hasta que tú lo envíes", "It stays on your phone until you send it"), null, {
                open(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, report), L("Compartir el informe", "Share the report")))
            }),
            ui.row(L("Copiarlo", "Copy it"), null, null, {
                getSystemService(android.content.ClipboardManager::class.java)?.setPrimaryClip(android.content.ClipData.newPlainText("Hwalux", report))
                Notice.show(this, L("Informe copiado", "Report copied"))
            }))
    }

    private fun pauseCard() {
        val alone = Pause.auto(this)
        section(L("Apps de bancos", "Banking apps"))
        val about = ui.row(L("Hwalux se apaga al abrirlas", "Hwalux turns off when they open"),
            L("Algunas no se abren si hay un servicio de accesibilidad encendido. Elige las tuyas y Hwalux apagará el suyo. Mientras tanto no hay gesto propio, reloj del bloqueo ni cápsula",
              "Some won’t open while an accessibility service is on. Choose yours and Hwalux will turn its own off. Meanwhile there is no custom gesture, lock clock or capsule"), null)
        val all = Pause.choices(this); val on = Pause.apps(this)
        val shown = all.filter { (pkg, name) -> pkg in on || Pause.looksLikeBank(pkg, name) }
        card(about, *shown.map { (pkg, name) -> ui.row(name, null, ui.switchView(pkg in on) { v -> Pause.set(this, pkg, v); if (v) offerKeys() }) }.toTypedArray(),
            ui.row(L("Elegir otra app", "Choose another app"), null, ui.chevron(), {
                val rest = all.filter { it !in shown }
                GlassChoice.show(this, ui.dark, L("Elegir otra app", "Choose another app"), rest.map { it.second }, emptySet()) { i -> Pause.set(this, rest[i].first, true); goPage("permisos"); offerKeys() }
            }),
            // Hay apps que no abren con Shizuku en el teléfono, aunque esté apagado: la pausa no puede hacer nada ahí.
            *(if (!Shizu.installed(this)) emptyArray() else arrayOf<View>(ui.row(L("¿Alguna sigue sin abrir?", "Does one still not open?"), L("Puede ser por Shizuku: hay apps que no lo aceptan en el teléfono, ni apagado. Hwalux conserva sus permisos si lo desinstalas",
                "It may be Shizuku: some apps don’t accept it on the phone, even when it is off. Hwalux keeps its permissions if you uninstall it"), null))))
        // Las dos maneras, una al lado de la otra: la que no pide nada va primero.
        section(L("Cómo se vuelve a encender", "How it turns back on"))
        if (alone) card(ui.row(L("Automático, al volver al escritorio", "Automatic, when you go back home"), L("Listo. No tienes que tocar nada ni tener Shizuku encendido", "Ready. You don’t have to do anything or keep Shizuku running"), null))
        else card(
            ui.row(L("Con los dos botones de volumen", "With both volume buttons"),
                if (Pause.shortcut(this)) L("Listo. Al salir del banco, mantén los dos unos 3 segundos", "Ready. After leaving the bank, hold both for about 3 seconds")
                else L("Sin computadora ni Shizuku. Se prepara una vez: toca para ver los pasos", "No computer, no Shizuku. You set it up once: tap to see the steps"), ui.chevron(), { Pause.guide(this, ui.dark) }).missing(!Pause.shortcut(this)),
            *(if (!StatusIcons.offered(this)) emptyArray() else arrayOf<View>(ui.row(L("Automático, sin tocar nada", "Automatic, hands-free"),
                L("Opcional. Necesita un permiso que se da una vez, con una computadora o con Shizuku. Toca para ver los pasos", "Optional. Needs a permission given once, with a computer or with Shizuku. Tap to see the steps"), ui.chevron(), { aloneGuide() }))))
    }

    // ---------------- Copia de seguridad ----------------

    private fun saveBackup() = GlassConfirm.show(this, ui.dark, L("Guardar una copia", "Save a backup"),
        L("El archivo contiene la lista de tus apps en el escritorio, los nombres de tus carpetas, la ciudad si la escribiste a mano y tu foto de fondo. Guárdalo donde solo tú puedas verlo.", "The file contains the list of your apps on the home screen, your folder names, the city if you typed it by hand and your wallpaper photo. Keep it where only you can see it."),
        L("Elegir dónde", "Choose where"), false) {
        val i = Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("application/octet-stream")
            .putExtra(Intent.EXTRA_TITLE, Backup.fileName())
        try { @Suppress("DEPRECATION") startActivityForResult(i, REQ_SAVE) } catch (_: Throwable) { Notice.show(this, L("No hay dónde guardarla", "Nowhere to save it")) }
    }

    private fun pickBackup() {
        val i = Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*")
        try { @Suppress("DEPRECATION") startActivityForResult(i, REQ_OPEN) } catch (_: Throwable) { Notice.show(this, L("No se pueden abrir archivos", "Files can’t be opened")) }
    }

    private var plan: Backup.Plan? = null
    /** Widget de la copia → widget de ahora. */
    private val newIds = HashMap<Int, Int>()
    private val waiting = java.util.ArrayDeque<Pair<Int, android.content.ComponentName>>()
    private var binding = -1
    private var lost = 0
    private val widgetHost by lazy { android.appwidget.AppWidgetHost(applicationContext, HomeActivity.WIDGET_HOST_ID) }
    private val awm by lazy { android.appwidget.AppWidgetManager.getInstance(this) }

    /** Paquete de iconos: el elegido va por encima de «Dibujo» en las apps que trae. */
    private fun packRow(): View {
        val packs = IconPacks.installed(this); val now = IconPacks.chosen(this)
        val sub = when {
            now != null -> L("${packs.firstOrNull { it.pkg == now }?.label ?: now}. Las apps que no trae siguen con el dibujo de arriba", "${packs.firstOrNull { it.pkg == now }?.label ?: now}. Apps it doesn’t include keep the artwork above")
            packs.isEmpty() -> L("Instala uno desde tu tienda de apps y podrás elegirlo aquí", "Install one from your app store and you can choose it here")
            packs.size == 1 -> L("Ninguno. Toca para elegir el que tienes instalado", "None. Tap to choose the one you have installed")
            else -> L("Ninguno. Toca para elegir entre los ${packs.size} que tienes instalados", "None. Tap to choose from the ${packs.size} you have installed")
        }
        val title = L("Paquete de iconos", "Icon pack")
        if (packs.isEmpty() && now == null) return ui.row(title, sub, null)
        return ui.row(title, sub, ui.chevron(), {
            GlassChoice.show(this, ui.dark, title, listOf(L("Ninguno", "None")) + packs.map { it.label }, emptySet()) { i ->
                val app = applicationContext
                IconPacks.choose(app, if (i == 0) null else packs[i - 1].pkg)
                // Se lee ya, para que al volver al escritorio esté listo.
                Thread { IconPacks.warm(app); runOnUiThread { if (!isFinishing) goPage("escritorio") } }.start()
            }
        })
    }

    private fun readBackup(uri: android.net.Uri) = Thread {
        val p = try { Backup.read(applicationContext, uri) } catch (_: Throwable) { null }
        runOnUiThread {
            if (isFinishing || isDestroyed) return@runOnUiThread
            if (p == null) { Notice.show(this, L("Ese archivo no es una copia de Hwalux, o está dañado", "That file isn’t a Hwalux backup, or it’s damaged")); return@runOnUiThread }
            val day = java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.LONG, java.text.DateFormat.SHORT).format(java.util.Date(p.at))
            GlassConfirm.show(this, ui.dark, L("¿Restaurar esta copia?", "Restore this backup?"),
                L("Es del $day. Sustituye el orden, las carpetas, los widgets, el dock, los ajustes y el fondo de ahora. El sistema puede pedirte permiso para los widgets.", "It’s from $day. It replaces the current order, folders, widgets, dock, settings and wallpaper. The system may ask your permission for the widgets."),
                L("Restaurar", "Restore"), true) {
                plan = p; newIds.clear(); waiting.clear(); waiting.addAll(p.widgets); lost = 0
                nextWidget()
            }
        }
    }.start()

    /** Uno a uno: el que sigue vivo se queda; los demás se vuelven a crear, con permiso del sistema si lo pide. */
    private fun nextWidget() {
        while (true) {
            val (old, cn) = waiting.poll() ?: break
            if (Backup.alive(awm, widgetHost, old, cn)) { newIds[old] = old; continue }
            if (awm.installedProviders.none { it.provider == cn }) { lost++; continue }
            val id = widgetHost.allocateAppWidgetId()
            if (try { awm.bindAppWidgetIdIfAllowed(id, cn) } catch (_: Throwable) { false }) { newIds[old] = id; continue }
            binding = id; newIds[old] = id
            val i = Intent(android.appwidget.AppWidgetManager.ACTION_APPWIDGET_BIND)
                .putExtra(android.appwidget.AppWidgetManager.EXTRA_APPWIDGET_ID, id)
                .putExtra(android.appwidget.AppWidgetManager.EXTRA_APPWIDGET_PROVIDER, cn)
            try { @Suppress("DEPRECATION") startActivityForResult(i, REQ_BIND); return } catch (_: Throwable) { widgetBound(false) }
        }
        finishRestore()
    }

    private fun widgetBound(ok: Boolean) {
        if (!ok) {
            try { widgetHost.deleteAppWidgetId(binding) } catch (_: Throwable) { }
            newIds.values.remove(binding); lost++
        }
        binding = -1
    }

    private fun finishRestore() {
        val p = plan ?: return
        plan = null
        val ids = HashMap(newIds); val out = lost
        Thread {
            val ok = Backup.apply(applicationContext, p, ids)
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                if (!ok) { Notice.show(this, L("No se pudo restaurar la copia", "Couldn’t restore the backup")); return@runOnUiThread }
                build()
                Notice.show(this, if (out == 0) L("Copia restaurada: vuelve al escritorio", "Backup restored: go back to the home screen") else L("Copia restaurada. Widgets que faltan: $out", "Backup restored. Missing widgets: $out"), true)
            }
        }.start()
    }

    @Deprecated("Resultado clásico; suficiente aquí")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        @Suppress("DEPRECATION")
        super.onActivityResult(requestCode, resultCode, data)
        val uri = data?.data
        if (requestCode == REQ_BIND) {
            if (plan != null && binding >= 0) { widgetBound(resultCode == RESULT_OK); nextWidget() }
            return
        }
        if (requestCode == REQ_OPEN && resultCode == RESULT_OK && uri != null) { readBackup(uri); return }
        if (requestCode == REQ_SAVE && resultCode == RESULT_OK && uri != null) {
            Thread {
                val ok = Backup.write(applicationContext, uri)
                runOnUiThread { Notice.show(this, if (ok) L("Copia guardada y comprobada", "Backup saved and verified") else L("No se pudo guardar la copia", "Couldn’t save the backup")) }
            }.start()
            return
        }
        if (requestCode == 9 && resultCode == RESULT_OK && uri != null) {
            FramingActivity.start(this, uri, REQ_FRAME, if (wallLock) Wallpaper.LOCK else Wallpaper.MAIN)
            return
        }
        if (requestCode == REQ_FRAME) {
            // La pantalla se rehace para enseñar el cambio: el aviso se da en la nueva.
            if (resultCode == RESULT_OK) {
                val where = data?.getIntExtra(FramingActivity.WHERE, 0) ?: 0
                if (where == Wallpaper.MAIN) { Notice.next = L("Foto puesta en el escritorio", "Photo set on the home screen"); recreate() }
                else { wallLock = where == Wallpaper.LOCK; lockChanged() }
            }
            else if (resultCode == RESULT_FIRST_USER) Notice.show(this, L("No se pudo usar esa imagen", "Couldn’t use that image"))
        }
    }

    private fun askLocation() = askNormal(android.Manifest.permission.ACCESS_COARSE_LOCATION, "loc_asked", 7)

    /** Un permiso de los que Android pregunta. Negado del todo ya no vuelve a preguntar: entonces se abren los permisos de la app. */
    private fun askNormal(what: String, mark: String, code: Int, all: Array<String> = arrayOf(what)) {
        if (getSharedPreferences(HomeSettings.FILE, MODE_PRIVATE).getBoolean(mark, false) && !shouldShowRequestPermissionRationale(what)) appInfo()
        else requestPermissions(all, code)
    }

    private fun appInfo() { backFromPhone = true; open(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, android.net.Uri.fromParts("package", packageName, null))) }

    /** Se fue a los ajustes del teléfono a dar un permiso: al volver se repinta. */
    private var backFromPhone = false

    private val service get() = RecentsGesture.isOn(this)
    private val noService get() = L("Falta el servicio de accesibilidad. Toca aquí para activarlo", "The accessibility service is missing. Tap here to turn it on")
    private val noAccess get() = L("Falta el acceso a notificaciones. Toca aquí para activarlo", "Notification access is missing. Tap here to turn it on")

    private fun earlyService() = askService(L("Cargar la app al tocar", "Load the app on tap"),
        L("La ventana que crece se dibuja por encima de la app mientras carga, y Android solo se lo permite a un servicio de accesibilidad.", "The growing window is drawn above the app while it loads, and Android only allows that to an accessibility service."))
    private fun recentService() = askService(L("Apps recientes", "Recent apps"),
        L("Solo un servicio de accesibilidad sabe qué app acabas de usar. Se queda en memoria y no sale del teléfono.", "Only an accessibility service knows which app you just used. It stays in memory and never leaves the phone."))
    private fun barGesture() {
        HomeSettings.putBool(this, "recents_gesture", true)
        if (service) goPage(page) else askService(L("Gesto natural desde la barra", "Natural gesture from the bar"),
            L("Al deslizar desde la barra toma una imagen de la app para animarla. Conserva en memoria las de las últimas 4 apps, media hora como mucho. Nunca se escriben en el teléfono ni se envían.", "When you swipe from the bar it takes an image of the app to animate it. It keeps those of the last 4 apps in memory, half an hour at most. They’re never written to the phone or sent anywhere."))
    }

    /** Lo que tiene encendido y no puede funcionar por falta de un permiso. */
    private fun lacking(): List<String> {
        val sp = getSharedPreferences(HomeSettings.FILE, MODE_PRIVATE); val out = ArrayList<String>()
        if (!Edition.hasGesture(this)) return out
        val island = RecentsGesture.islandOn(this) || sp.getBoolean(Shade.ON, false); val clock = LockActivity.wanted(this)
        if (!service && (island || clock || VolumeKeys.wanted(this) || RecentsGesture.tapLock(this) || sp.getBoolean(RecentsGesture.EXPECTED, false))) out.add(L("Accesibilidad", "Accessibility"))
        if (!Badges.hasAccess(this) && (island || clock && (sp.getBoolean("lock_notices", true) || sp.getBoolean("lock_music", true)))) out.add(L("Acceso a notificaciones", "Notification access"))
        return out
    }

    // ---------------- Permisos ----------------

    private fun permissions(sp: android.content.SharedPreferences) {
        fun state(title: String, about: String, on: Boolean, go: () -> Unit) = ui.row(title, about,
            ui.valueText(if (on) L("Activo", "On") else L("Activar", "Turn on")).apply { if (on) setTextColor(ui.text2) }, { backFromPhone = true; go() })
        val full = Edition.hasGesture(this)
        section(L("Lo principal", "The essentials"))
        card(
            state(L("Launcher predeterminado", "Default launcher"), L("Para que Inicio abra Hwalux", "So that Home opens Hwalux"), Safety.isHome(this)) { open(Intent(Settings.ACTION_HOME_SETTINGS)) },
            *(if (!full) emptyArray() else arrayOf<View>(state(L("Accesibilidad", "Accessibility"), L("Gestos, doble toque, reloj del bloqueo, cápsula de música y abrir apps antes", "Gestures, double tap, lock screen clock, music capsule and opening apps sooner"), service) {
                try { RecentsGesture.openSettings(this) } catch (_: Throwable) { appInfo() } })),
            state(L("Acceso a notificaciones", "Notification access"), if (full) L("Globos, avisos en el bloqueo y música", "Badges, notifications on the lock screen and music") else L("Globos sobre los iconos", "Badges on the icons"), Badges.hasAccess(this)) { Badges.openAccess(this) },
        )
        section(L("Para algunos widgets", "For some widgets"))
        card(
            state(L("Ubicación aproximada", "Approximate location"), L("Clima y mapa. También puedes elegir tu ciudad", "Weather and map. You can also choose your city"), Weather.hasPermission(this)) { if (Weather.hasPermission(this)) appInfo() else askLocation() },
            state(L("Calendario", "Calendar"), L("Los próximos eventos en el widget", "The next events on the widget"), Agenda.allowed(this)) { if (Agenda.allowed(this)) appInfo() else askNormal(android.Manifest.permission.READ_CALENDAR, "cal_asked", 8) },
            *(if (!WidgetPhotos.installed(this)) emptyArray() else arrayOf<View>(state(L("Fotos", "Photos"), L("Solo para el widget de Galería de Huawei, que las busca desde Hwalux", "Only for Huawei’s Gallery widget, which looks for them from Hwalux"), WidgetPhotos.allowed(this)) {
                if (WidgetPhotos.allowed(this)) appInfo() else askNormal(WidgetPhotos.ASK[0], "media_asked", 9, WidgetPhotos.ASK) })),
        )
        if (full && StatusIcons.offered(this)) {
            section(L("Opcionales", "Optional"))
            val icons = StatusIcons.canWrite(this)
            card(
                state(L("Ocultar iconos de arriba", "Hide icons at the top"), L("Se da una sola vez, con Shizuku o una computadora", "Given just once, with Shizuku or a computer"), icons) { goPage("barra") },
                *(if (!Shizu.offered(this)) emptyArray() else arrayOf<View>(ui.row("Shizuku", L("Todo lo que lo usa, por partes", "Everything that uses it, by area"), ui.chevron(), { goPage("shizuku") }))),
            )
        }
        if (full && Pause.ready(this)) pauseCard()
        section(L("Si algo no funciona", "If something doesn’t work"))
        card(
            *(if (!Edition.huawei || !full) emptyArray() else arrayOf<View>(ui.row(L("Que EMUI no lo cierre", "Keep EMUI from closing it"), L("En Inicio de aplicaciones, Hwalux Launcher en «Gestionar manualmente» con todo encendido", "In App launch, set Hwalux Launcher to “Manage manually” with everything on"), null, { RecentsGesture.openLaunchManager(this) }))),
            ui.row(L("Un permiso sale en gris", "A permission is grayed out"), L("En la información de la app, menú de arriba → «Permitir ajustes restringidos». Toca para abrirla", "In the app info, top menu → “Allow restricted settings”. Tap to open it"), null, { appInfo() }),
        )
    }

    /** Todo lo que usa Shizuku, junto y por partes, con lo que pasa en cada una si no está. */
    private fun shizuku(sp: android.content.SharedPreferences) {
        section("Shizuku")
        val (now, go) = when {
            !Shizu.installed(this) -> L("No la tienes instalada", "You don’t have it installed") to null
            !Shizu.running -> L("Instalada, pero apagada. Toca para abrirla y pulsa «Iniciar». Hay que hacerlo cada vez que se reinicia el teléfono", "Installed, but off. Tap to open it and press “Start”. It has to be done each time the phone restarts") to { openShizuku() }
            !Shizu.allowed() -> L("Encendida, pero falta autorizar a Hwalux. Toca para hacerlo", "Running, but Hwalux isn’t allowed yet. Tap to allow it") to { Shizu.ask { if (!isDestroyed) goPage(page) } }
            else -> L("Conectada", "Connected") to null
        }
        card(ui.row(L("Estado", "Status"), now, null, go).missing(go != null),
            ui.row(L("Qué es", "What it is"), L("Una app aparte y opcional que da permisos que Android reserva al sistema. Sin ella Hwalux funciona igual: solo cambia lo de esta página", "A separate, optional app that gives permissions Android keeps for the system. Hwalux works the same without it: only what’s on this page changes"), null))
        if (NativeOpen.offered) {
            section(L("Animaciones de las apps", "App animations"))
            fun real(key: String, title: String, off: String, works: String) = NativeOpen.on(this, key).let { on -> ui.row(title, when {
                !on -> off
                NativeOpen.refused -> L("Este teléfono no lo permite: se usa la animación normal", "This phone doesn’t allow it: the usual animation is used")
                NativeOpen.ready -> works
                !Shizu.running -> L("Shizuku está apagado: se usa la animación normal. Toca para abrirlo", "Shizuku is off: the usual animation is used. Tap to open it")
                !Shizu.allowed() -> L("Falta autorizar a Hwalux en Shizuku: se usa la animación normal. Toca para hacerlo", "Hwalux isn’t allowed in Shizuku yet: the usual animation is used. Tap to allow it")
                else -> L("Preparándose…", "Getting ready…")
            }, ui.switchView(on) { v -> nativeOpen(key, v) }, if (!on || NativeOpen.ready || NativeOpen.refused) null else if (!Shizu.running) ({ openShizuku() }) else ({ nativeOpen(key, true) })).missing(on && !NativeOpen.ready) }
            card(real(NativeOpen.KEY, L("Abrir y cerrar con la ventana real", "Open and close with the real window"),
                L("La propia app crece desde su icono y vuelve a él, y no una imitación. Necesita Shizuku encendido", "The app itself grows from its icon and returns to it, instead of a picture. Needs Shizuku running"),
                L("Funcionando", "Working")),
            real(NativeOpen.RECENTS, L("Recientes de EMUI en el dedo", "EMUI recents under your finger"),
                L("Al frenar el dedo aparecen las recientes de EMUI con la app de verdad. Necesita Shizuku encendido", "As your finger slows down, EMUI’s recents come in with the real app. Needs Shizuku running"),
                L("Funcionando", "Working")),
            real(NativeOpen.HOLD, L("La app sigue viva en el dedo", "The app stays live under your finger"),
                L("Un video no se para mientras subes el dedo, y si te arrepientes la app sigue como estaba. Necesita Shizuku encendido", "A video keeps playing while you swipe up, and if you change your mind the app carries on. Needs Shizuku running"),
                if (NativeOpen.known) L("Funcionando", "Working") else if (NativeOpen.stranger) L("Este teléfono no lo permite: se usa el cierre normal", "This phone doesn’t allow it: the usual closing is used") else L("Preparándose…", "Getting ready…")))
        }
        section(L("Iconos de la barra de estado", "Status bar icons"))
        val can = StatusIcons.canWrite(this)
        card(ui.row(L("Ocultar siempre los que elijas", "Always hide the ones you choose"), if (can) L("Permiso dado: para esto ya no hace falta Shizuku", "Permission given: Shizuku is no longer needed for this") else L("Se da el permiso una sola vez y se conserva aunque la apagues", "The permission is given once and stays even if you turn it off"), ui.chevron(), { goPage("barra") }).missing(!can))
        // Quitarlos solo mientras está la cápsula lo hace el mismo ayudante.
        if (NativeOpen.offered) list.addView(spacer(14f))
        if (NativeOpen.offered) card(ui.row(L("Ocultar iconos de avisos", "Hide notification icons"), L("Dejan la barra de estado mientras está la cápsula y vuelven solos. Necesita Shizuku", "They leave the status bar while the capsule is there and come back on their own. Needs Shizuku"),
                clearSwitch(NativeOpen.ICONS)),
            ui.row(L("Ocultar iconos del sistema", "Hide system icons"), L("Lo mismo con el wifi, la señal y la batería. La hora se queda", "The same for Wi‑Fi, signal and battery. The clock stays"),
                clearSwitch(NativeOpen.SYSTEM)),
            ui.row(L("Cuándo ocultarlos", "When to hide them"), L("Con cualquier cápsula, o solo si hay dos cosas a la vez", "With any capsule, or only with two things at once"), null).apply { tag = "nodiv" },
            sized(ui.segmented(listOf(L("Con cualquiera", "With any"), L("Solo con dos", "Only with two")), if (sp.getBoolean("island_clear_any", false)) 0 else 1) { i ->
                HomeSettings.putBool(this, "island_clear_any", i == 0); Clocks.listener?.run()
            }, -1f), spacer(10f))
        section(L("Controles del panel", "Panel controls"))
        card(ui.row(L("Con Shizuku, de un toque", "With Shizuku, one tap"), L("Wi‑Fi, Bluetooth, datos, avión, NFC, ubicación y oscuro. Sin él, Wi‑Fi, datos y NFC abren una ventana encima, Bluetooth pregunta antes y los demás abren Ajustes", "Wi‑Fi, Bluetooth, data, airplane, NFC, location and dark. Without it, Wi‑Fi, data and NFC open a window on top, Bluetooth asks first and the rest open Settings"), null),
            ui.row(L("No la necesitan", "Don’t need it"), L("Linterna, sonido, giro, No molestar, música, brillo y volumen", "Torch, sound, rotation, Focus, music, brightness and volume"), null),
            ui.row(L("Controles al bajar por la derecha", "Controls from the right side"), null, ui.chevron(), { goPage("globos") }))
        if (Edition.huawei) {
            section(L("Apps de bancos", "Banking apps"))
            card(ui.row(L("Apagar el servicio al abrirlas", "Turn the service off when they open"), if (can) L("Listo: Hwalux se apaga y se enciende solo, aunque Shizuku esté apagado", "Ready: Hwalux turns off and back on by itself, even with Shizuku off") else L("Con el permiso, Hwalux vuelve a encenderse solo. Sin él, lo enciendes tú con los dos botones de volumen", "With the permission, Hwalux turns back on by itself. Without it, you turn it on with both volume buttons"), ui.chevron(), { goPage("permisos") }))
        }
    }

    /** Shizuku, según cómo esté: sin instalar, apagado, sin autorizar o listo. */
    private fun shizukuRow(): View {
        val done = StatusIcons.canWrite(this)
        val (sub, go) = when {
            done -> L("Hwalux ya tiene lo que necesita. Puede estar apagado", "Hwalux already has what it needs. It can stay off") to null
            !Shizu.installed(this) -> L("Opcional. Una app aparte que también da este permiso. En Huawei se enciende con una computadora. No la tienes instalada", "Optional. A separate app that can also give this permission. On Huawei it needs a computer to start. You don’t have it installed") to null
            !Shizu.running -> L("Está instalado pero apagado. Toca para abrirlo y pulsa «Iniciar»", "Installed but off. Tap to open it and press “Start”") to { backFromPhone = true; if (!Shizu.open(this)) Notice.show(this, L("No se pudo abrir Shizuku", "Couldn’t open Shizuku")) }
            else -> L("Conectado. Toca para dar el permiso de los iconos de arriba", "Connected. Tap to give the permission for the icons at the top") to { useShizuku() }
        }
        return ui.row(L("Con Shizuku", "With Shizuku"), sub, null, go).missing(go != null)
    }

    private fun clearSwitch(key: String) = ui.switchView(NativeOpen.clears(this, key)) { on -> HomeSettings.putBool(this, key, on); NativeOpen.renew(this, true); BarIcons.listener?.run() }
    private fun openShizuku() { backFromPhone = true; if (!Shizu.open(this)) Notice.show(this, L("No se pudo abrir Shizuku", "Couldn’t open Shizuku"), true) }
    private fun nativeOpen(key: String, on: Boolean) {
        fun set(v: Boolean) { HomeSettings.putBool(this, key, v); NativeOpen.renew(this, true); goPage(page) }
        when {
            !on -> set(false)
            !Shizu.installed(this) -> { goPage(page); Notice.show(this, L("Necesita la app Shizuku, y no la tienes instalada", "It needs the Shizuku app, and you don’t have it installed"), true) }
            // Queda pedido: empieza solo en cuanto Shizuku se encienda.
            !Shizu.running -> { set(true); openShizuku() }
            else -> Shizu.ask { yes ->
                if (isDestroyed) return@ask
                set(yes)
                if (!yes) Notice.show(this, L("Shizuku no dio permiso a Hwalux", "Shizuku didn’t allow Hwalux"), true)
            }
        }
    }

    /** [then]: la página que se enseña con el permiso dado. */
    private fun useShizuku(then: String = "barra") = Shizu.ask { yes ->
        if (isDestroyed) return@ask
        if (!yes) { Notice.show(this, L("Shizuku no dio permiso a Hwalux", "Shizuku didn’t allow Hwalux"), true); return@ask }
        Shizu.grantIcons(this) { ok ->
            if (isDestroyed) return@grantIcons
            // El mensaje, después: rehacer la página lo taparía.
            goPage(if (ok) then else page)
            Notice.show(this, if (ok && then == "permisos") L("Listo: Hwalux se encenderá solo al salir del banco", "Done: Hwalux will turn back on by itself after the bank") else if (ok) L("Listo: ya puedes elegir qué iconos ocultar", "Done: now you can choose which icons to hide") else L("No se pudo dar el permiso", "Couldn’t give the permission"), !ok)
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        // Cerrar la pregunta sin contestar no cuenta como un no.
        if (grantResults.isNotEmpty() && requestCode in 7..9) HomeSettings.putBool(this, when (requestCode) { 7 -> "loc_asked"; 8 -> "cal_asked"; else -> "media_asked" }, true)
        if (requestCode == 8 || page == "permisos") { goPage(page); return }
        if (requestCode == 7 && (grantResults.isEmpty() || grantResults[0] != android.content.pm.PackageManager.PERMISSION_GRANTED)) {
            Notice.show(this, L("Sin permiso de ubicación. Puedes elegir tu ciudad.", "No location permission. You can choose your city."), true)
        } else if (requestCode == 7) locateAgain()
    }

    private fun askCity() {
        CityPicker.show(this, ui.dark) { c ->
            Weather.setCity(this, if (c.region.isEmpty()) c.name else "${c.name}, ${c.region}", c.lat, c.lon)
            showPlace()
            Weather.refreshIfNeeded(this, weatherDone)
        }
    }

    private var placeTitle: TextView? = null
    private var placeSub: TextView? = null
    private val weatherDone = Runnable { runOnUiThread { if (!isDestroyed) showPlace() } }

    private fun locateAgain() {
        if (!Weather.hasPermission(this)) { askLocation(); return }
        Weather.forceNext(this)
        placeSub?.text = L("Ubicando…", "Locating…")
        Weather.refreshIfNeeded(this, weatherDone)
    }

    /** Zona o ciudad del clima, con el dato que se está mostrando y su antigüedad. */
    private fun showPlace() {
        val manual = Weather.manual(this)
        placeTitle?.text = if (manual) L("Ciudad", "City") else L("Zona detectada", "Detected area")
        val now = Weather.current(this)
        val min = (System.currentTimeMillis() - Weather.updatedAt(this)) / 60000L
        val age = if (now == null) "" else " · ${Weather.degrees(now.tempC, true)}, " + if (min < 1) L("ahora", "now") else L("hace $min min", "$min min ago")
        placeSub?.text = when {
            manual -> (Weather.cityName(this) ?: L("Sin elegir. Toca para buscarla", "Not chosen. Tap to search for it")) + age
            !Weather.hasPermission(this) -> L("Sin permiso de ubicación. Toca para darlo", "No location permission. Tap to grant it")
            Weather.zoneName(this) != null -> Weather.zoneName(this) + age
            now != null -> L("Ubicación aproximada$age", "Approximate location$age")
            else -> L("Aún sin ubicar. Toca para intentarlo", "Not located yet. Tap to try")
        }
    }

    private fun open(intent: Intent) {
        try { startActivity(intent) } catch (_: Throwable) {
            Notice.show(this, L("No disponible en este teléfono", "Not available on this phone"))
        }
    }
}
