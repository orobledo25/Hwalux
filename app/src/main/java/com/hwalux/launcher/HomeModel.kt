package com.hwalux.launcher

import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.net.Uri
import android.provider.MediaStore
import java.text.Collator
import java.util.Collections
import java.util.Comparator
import java.util.IdentityHashMap

/** Una app lanzable. */
class AppInfo(val component: ComponentName, val label: String, val icon: Bitmap, /** Cambia al actualizar la app. */ val stamp: Int = 0,
    /** Categoría que declara la app (ApplicationInfo.CATEGORY_*; -1 = ninguna). */ val category: Int = -1,
    /** Acceso directo fijado (por ejemplo, una app clonada de GBox): su id; el paquete es el de quien lo creó. */ val shortcut: String? = null,
    /** App gemela o del trabajo: el perfil donde vive (null = la de siempre). Ver [Twins]. */ val user: android.os.UserHandle? = null) {
    val key: String = component.flattenToString().let { if (user == null) it else "$it@${user.hashCode()}" }
    /** Con qué nombre se cuentan sus avisos. */
    val badge: String get() = Twins.who(component.packageName, user)
}

/** Elemento del escritorio con posición libre (página, columna, fila) y tamaño en celdas. */
sealed class HomeItem {
    var page = 0
    var col = 0
    var row = 0
    abstract val spanX: Int
    abstract val spanY: Int
    /** Tamaño máximo en celdas al cambiarlo con los tiradores. */
    open val maxX: Int get() = Int.MAX_VALUE
    open val maxY: Int get() = Int.MAX_VALUE
    open fun setSpan(x: Int, y: Int) {}
}

class AppItem(val app: AppInfo) : HomeItem() {
    /** Más de una celda solo mientras se estira para sacar su widget: no se guarda. */
    private var sx = 1
    private var sy = 1
    override val spanX get() = sx
    override val spanY get() = sy
    override fun setSpan(x: Int, y: Int) { sx = x; sy = y }
    val stretched: Boolean get() = sx > 1 || sy > 1
}

/** Carpeta de 1×1 hasta 5×2 celdas (todo el ancho en cualquier cuadrícula). De más de una celda, sus apps se abren sin entrar en ella. */
class FolderItem(var name: String, val apps: MutableList<AppInfo>, private var sx: Int = 1, private var sy: Int = 1) : HomeItem() {
    override val spanX get() = sx
    override val spanY get() = sy
    override val maxX get() = MAX_X
    override val maxY get() = 2
    override fun setSpan(x: Int, y: Int) { sx = x.coerceIn(1, maxX); sy = y.coerceIn(1, maxY) }

    val big: Boolean get() = sx > 1 || sy > 1
    companion object { const val MAX_X = 5; const val CLUSTER = 4 }
    /** Ancha y con pocas apps: dos filas de iconos más grandes en vez de tres con huecos. */
    private val roomy: Boolean get() = sx >= 3 && sy == 2 && apps.size <= 2 * (sx + 1)
    /** Estilo «grandes + 4»: una app por celda y, si no caben todas, la última casilla se parte en cuatro pequeñas. Solo con dos filas. */
    var nested = false
    val canNest: Boolean get() = sx > 1 && sy == 2
    private val nests: Boolean get() = nested && canNest
    /** La última casilla lleva el grupo de pequeñas. Al tocarla se abre la carpeta: a ese tamaño no se acierta con una sola. */
    val cluster: Boolean get() = nests && apps.size > sx * 2
    /** Casillas a la vista en una carpeta grande: 3 por cada 2 celdas. */
    val slotCols: Int get() = when { sx == 1 -> 1; nests -> sx; roomy -> if (apps.size <= 2 * sx) sx else sx + 1; else -> sx * 3 / 2 }
    val slotRows: Int get() = if (sy == 1) 1 else if (nests || roomy) 2 else 3
    val slots: Int get() = slotCols * slotRows + if (cluster) CLUSTER - 1 else 0
    /** Apps que se ven sin abrirla. */
    val shownApps: Int get() = minOf(apps.size, slots)
    /** Las que además se abren desde fuera; las demás, al abrirla. */
    val directApps: Int get() = if (cluster) slotCols * slotRows - 1 else shownApps
}

class WidgetItem(var widgetId: Int, var provider: ComponentName, var sx: Int, var sy: Int) : HomeItem() {
    override val spanX get() = sx
    override val spanY get() = sy
    override fun setSpan(x: Int, y: Int) { sx = x; sy = y }

    /** Pila: los demás widgets del mismo hueco (el visible es widgetId). */
    val stack = ArrayList<Pair<Int, ComponentName>>()
    val stackSize get() = 1 + stack.size
    var stackIndexHint = 0

    fun allIds(): List<Int> { val l = ArrayList<Int>(); l.add(widgetId); for (p in stack) l.add(p.first); return l }

    /** Siguiente (+1) o anterior (-1) de la pila. */
    fun rotate(dir: Int) {
        if (stack.isEmpty()) return
        val n = stackSize
        stackIndexHint = if (dir > 0) (stackIndexHint + 1) % n else (stackIndexHint - 1 + n) % n
        if (dir > 0) {
            stack.add(Pair(widgetId, provider)); val n = stack.removeAt(0)
            widgetId = n.first; provider = n.second
        } else {
            val n = stack.removeAt(stack.size - 1); stack.add(0, Pair(widgetId, provider))
            widgetId = n.first; provider = n.second
        }
    }

    fun peek(dir: Int): Int = if (stack.isEmpty()) -1 else if (dir > 0) stack[0].first else stack[stack.size - 1].first
}

/** Tamaño de la cuadrícula. En la página 0 las primeras filas son del reloj. */
class GridSpec(val cols: Int, val rows: Int, val clockRows: Int) {
    fun firstRow(page: Int) = if (page == 0) clockRows else 0
}

/**
 * Modelo del escritorio: apps instaladas, elementos con posición libre (apps,
 * carpetas normales o grandes, widgets) y dock. Se guarda en SharedPreferences.
 */
class HomeModel(private val context: Context) {

    val items = ArrayList<HomeItem>()
    val dock = ArrayList<AppInfo>()
    /** Todas las apps en orden alfabético (para el cajón y el buscador). */
    val allApps = ArrayList<AppInfo>()
    var drawerMode = false
        private set
    var spec = GridSpec(4, 6, 2)
        private set

    private val prefs = context.getSharedPreferences("hwalux_home", Context.MODE_PRIVATE)

    /**
     * Carga apps e iconos. Llamar fuera del hilo principal. No guarda: quien la llama debe
     * hacer [save] al aceptar el resultado (si no, pisaría cambios hechos mientras cargaba).
     */
    /** [gone]: lo desinstalado desde la última carga (el paquete o, si es una gemela, su [AppInfo.badge]). */
    fun load(iconPx: Int, gridSpec: GridSpec, drawer: Boolean = false, gone: Set<String> = emptySet()): HomeModel {
        val now = System.currentTimeMillis()
        spec = gridSpec
        drawerMode = drawer
        val pm = context.packageManager
        val shapeMode = IconShaper.mode(context)
        val main = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val infos = pm.queryIntentActivities(main, PackageManager.ResolveInfoFlags.of(0))
        val apps = LinkedHashMap<String, AppInfo>()
        val source = IconVault.source(context)
        val reader = IconReader(context, infos)
        // Nombre e icono salen de la caché; solo se leen de la app si es nueva o se actualizó.
        val conf = context.resources.configuration
        val look = "$iconPx/$shapeMode/${conf.locales.toLanguageTags()}/${conf.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK}${IconVault.look(context)}${IconPacks.look(context)}"
        val cns = ArrayList<ComponentName>()
        val stamps = ArrayList<Int>()
        val cats = ArrayList<Int>()
        val reqs = ArrayList<IconStore.Request>()
        for (ri in infos) {
            val ai = ri.activityInfo ?: continue
            if (ai.packageName == context.packageName) continue
            val cn = ComponentName(ai.packageName, ai.name)
            val src = ai.applicationInfo?.sourceDir ?: ""
            cns.add(cn); stamps.add(src.hashCode()); cats.add(ai.applicationInfo?.category ?: -1)
            reqs.add(IconStore.Request("${cn.flattenToString()}|$src|$look${OwnIcons.tag(context, ai)}${IconPacks.tag(context, ai)}") {
                val label = ri.loadLabel(pm)?.toString() ?: ai.packageName
                Pair(label, reader.read(ri, source))
            })
        }
        // Accesos directos fijados en el escritorio, como las apps clonadas de GBox: van como una app más.
        val pins = Pins.load(context)
        for (si in pins) {
            val cn = Pins.component(si)
            cns.add(cn); stamps.add(si.lastChangedTimestamp.hashCode()); cats.add(-1)
            reqs.add(IconStore.Request("${cn.flattenToString()}|${si.lastChangedTimestamp}|$look") {
                Pair((si.shortLabel ?: si.longLabel ?: si.`package`).toString(), Pins.icon(context, si))
            })
        }
        val firstPin = cns.size - pins.size
        // Las gemelas van detrás de las originales: quien busca una app por su paquete encuentra antes la de siempre. Comparten su icono.
        val twins = Twins.load(context); val firstTwin = cns.size
        for (li in twins) {
            val cn = li.componentName; val same = cns.indexOf(cn)
            cns.add(cn); stamps.add(if (same >= 0) stamps[same] else (li.applicationInfo?.sourceDir ?: "").hashCode())
            cats.add(li.applicationInfo?.category ?: -1)
            reqs.add(if (same >= 0) reqs[same] else IconStore.Request("${cn.flattenToString()}|${li.applicationInfo?.sourceDir}|$look|perfil") {
                Pair((li.label ?: cn.packageName).toString(), li.getIcon(context.resources.displayMetrics.densityDpi))
            })
        }
        val entries = IconStore.loadAll(context, reqs, iconPx, shapeMode)
        for (i in entries.indices) {
            val e = entries[i] ?: continue
            val a = if (i >= firstTwin) AppInfo(cns[i], e.label, Twins.mark(e.icon), stamps[i], cats[i], null, twins[i - firstTwin].user)
                else AppInfo(cns[i], e.label, e.icon, stamps[i], cats[i], if (i >= firstPin) pins[i - firstPin].id else null)
            apps[a.key] = a
        }

        val placed = HashSet<String>()
        val savedLayout = prefs.getString(KEY_LAYOUT, null); newborn = savedLayout == null
        val savedDock = prefs.getString(KEY_DOCK, null)
        findSwaps(apps, savedLayout, savedDock, gone)

        items.clear(); dock.clear()
        if (savedDock != null) {
            val fixDialer = !prefs.getBoolean("fix_dialer_dock_v1", false)
            for (k0 in splitOn(savedDock, ',')) {
                var k = k0
                if (fixDialer && k.endsWith("/com.android.contacts.activities.PeopleActivity")) {
                    val dial = k.substringBefore('/') + "/com.android.contacts.activities.DialtactsActivity"
                    if (apps.containsKey(dial)) k = dial
                }
                val a = apps[k] ?: swaps[k] ?: continue
                if (placed.add(a.key)) dock.add(a)
            }
            prefs.edit().putBoolean("fix_dialer_dock_v1", true).apply()
        } else {
            for (a in defaultDock(apps)) if (placed.add(a.key)) dock.add(a)
        }

        // Elementos guardados. Formato v2 con posición; v1 (sin posición) se coloca en orden.
        val unplaced = ArrayList<HomeItem>()
        val awm = AppWidgetManager.getInstance(context)
        if (savedLayout != null) {
            for (line in splitOn(savedLayout, '\n')) {
                val p = splitOn(line, '\t')
                var item: HomeItem? = null
                var posAt = -1
                when (p[0]) {
                    "A" -> if (p.size >= 2) {
                        val a = apps[p[1]] ?: swaps[p[1]]
                        if (a != null && placed.add(a.key)) { item = AppItem(a); posAt = 2 }
                    }
                    "F" -> if (p.size >= 3) {
                        val list = ArrayList<AppInfo>()
                        for (k in splitOn(p[2], ',')) { val a = apps[k] ?: swaps[k] ?: continue; if (placed.add(a.key)) list.add(a) }
                        // Antes solo había un número: 1 (normal) o 2 (2×2).
                        val fx = p.getOrNull(6)?.toIntOrNull()?.coerceIn(1, FolderItem.MAX_X) ?: 1
                        val fy = (p.getOrNull(7)?.toIntOrNull() ?: fx).coerceIn(1, 2)
                        item = when {
                            list.isEmpty() -> null
                            list.size == 1 -> AppItem(list[0])
                            else -> FolderItem(p[1], list, fx, fy).apply { nested = p.getOrNull(8) == "1" }
                        }
                        posAt = 3
                    }
                    "W" -> if (p.size >= 8) {
                        val id = p[1].toIntOrNull()
                        val cn = ComponentName.unflattenFromString(p[2])
                        // El visible primero y luego la pila. Si se desinstaló la app del visible, la pila sigue: pasa al frente el siguiente.
                        val alive = ArrayList<Pair<Int, ComponentName>>()
                        if (id != null && cn != null && awm.getAppWidgetInfo(id) != null) alive.add(Pair(id, cn))
                        if (p.size >= 9) for (part in splitOn(p[8], ',')) {
                            val bar = part.indexOf('|'); if (bar <= 0) continue
                            val sid = part.substring(0, bar).toIntOrNull() ?: continue
                            val scn = ComponentName.unflattenFromString(part.substring(bar + 1)) ?: continue
                            if (awm.getAppWidgetInfo(sid) != null) alive.add(Pair(sid, scn))
                        }
                        if (alive.isNotEmpty()) {
                            val wi = WidgetItem(alive[0].first, alive[0].second, p[6].toIntOrNull() ?: 2, p[7].toIntOrNull() ?: 2)
                            for (k in 1 until alive.size) wi.stack.add(alive[k])
                            item = wi
                            posAt = 3
                        }
                    }
                }
                if (item == null) continue
                if (posAt > 0 && p.size >= posAt + 3) {
                    item.page = p[posAt].toIntOrNull() ?: -1
                    item.col = p[posAt + 1].toIntOrNull() ?: -1
                    item.row = p[posAt + 2].toIntOrNull() ?: -1
                    items.add(item)
                } else unplaced.add(item)
            }
        }

        // Apps nuevas o primera ejecución, en orden alfabético.
        val rest = ArrayList<AppInfo>()
        for (a in apps.values) if (!placed.contains(a.key)) rest.add(a)
        val collator = Collator.getInstance()
        Collections.sort(rest, Comparator<AppInfo> { x, y -> collator.compare(x.label, y.label) })
        if (savedLayout == null && drawer) {
            // Modo cajón, primera vez: solo unas apps sugeridas; el resto queda en el cajón.
            fillFirstPage(rest)
        } else if (savedLayout == null) {
            // Escritorio nuevo: lo más relevante suelto en la primera página y el resto en carpetas.
            unplaced.addAll(grouped(fillFirstPage(rest)))
        } else {
            for (a in rest) unplaced.add(AppItem(a))
        }

        allApps.clear()
        allApps.addAll(apps.values)
        Collections.sort(allApps, Comparator<AppInfo> { x, y -> collator.compare(x.label, y.label) })

        normalize(spec)
        // En modo cajón solo se ponen en el escritorio las recién instaladas, si se quiere (y unas sugeridas la primera vez).
        // Las carpetas y las apps nuevas van de la segunda página en adelante.
        val from = if (savedLayout == null || pageCount() > 1) 1 else 0
        val fresh = freshPackages(apps.values, now)
        // Las gemelas comparten paquete con su original, que ya estaba visto: se cuentan aparte, o ninguna parecería nueva.
        val news = TwinChoice.news(apps.values.filter { it.user != null }.mapTo(HashSet()) { it.badge }, prefs.getString(KEY_TWINS, null)?.let { splitOn(it, ',').filterTo(HashSet()) { s -> s.isNotEmpty() } }, gone) { Twins.alive(context, it) }
        seenTwins = news.seen.sorted().joinToString(",")
        // Una gemela recién creada va a la última página, y si no cabe, a una nueva. Las demás, al primer hueco.
        fun isNew(a: AppInfo) = if (a.user != null) a.badge in news.fresh else a.component.packageName in fresh && a.shortcut == null
        val toHome = addsNew()
        // Un acceso directo recién fijado va al escritorio también en modo cajón: se pidió ponerlo ahí.
        val asked = Pins.asked(context); pinsPlaced = asked
        for (it in unplaced) if (!drawer || savedLayout == null || it is AppItem && (isNew(it.app) && (it.app.user == null || toHome) || it.app.key in asked)) {
            val twin = savedLayout != null && it is AppItem && it.app.user != null && isNew(it.app)
            if (placeFree(it, if (twin) maxOf(from, pageCount() - 1) else from)) { items.add(it); if (twin) android.util.Log.i("Hwalux", "gemela nueva: a la página ${it.page + 1} de ${pageCount()}") }
        }
        return this
    }

    /** Recién hecho: no había ninguno guardado. */
    var newborn = false

    /**
     * Las sueltas de la primera página que menos se abren dejan su sitio a las que se abren bastante más y no están en el escritorio. Lo demás
     * no se toca, y las que salen siguen en el cajón. Solo si la persona lo encendió. Devuelve cuántas cambió.
     */
    fun freshenFirst(): Int {
        val s = Usage.scores(context); var n = 0
        val good = allApps.filter { AppSorter.used(s[it.key]) && !isOnDesktop(it) }.sortedByDescending { s[it.key] ?: 0f }
        val spots = items.filter { it is AppItem && it.page == 0 && it.app.shortcut == null }.map { it as AppItem }.sortedBy { s[it.app.key] ?: 0f }
        for ((i, a) in good.withIndex()) {
            val old = spots.getOrNull(i) ?: break
            if ((s[a.key] ?: 0f) < (s[old.app.key] ?: 0f) * 1.5f + 1f) break
            items[items.indexOf(old)] = AppItem(a).also { it.page = old.page; it.col = old.col; it.row = old.row }; n++
        }
        if (n > 0) save()
        return n
    }

    /** Entrada guardada que ya no existe → la que la sustituye. */
    val swaps = HashMap<String, AppInfo>()
    /** Alguna app instalada no tiene ahora mismo ninguna entrada: puede estar a medio cambiar de icono. */
    var halfway = false
        private set

    /**
     * Una app que deja elegir su icono (Firefox, por ejemplo) tiene una entrada por cada uno: apaga la que se usaba y enciende otra. Es la
     * misma app, así que la nueva ocupa el sitio de la que falta, en vez de perderse el icono. Lo mismo si una actualización le cambia el
     * nombre a su entrada. Solo valen las que no están ya puestas: Teléfono y Contactos, por ejemplo, son dos entradas de la misma app.
     */
    private fun findSwaps(apps: Map<String, AppInfo>, layout: String?, dockLine: String?, gone: Set<String>) {
        swaps.clear(); halfway = false
        val saved = LinkedHashSet<String>()
        if (dockLine != null) saved.addAll(splitOn(dockLine, ','))
        if (layout != null) for (line in splitOn(layout, '\n')) {
            val p = splitOn(line, '\t')
            if (p[0] == "A" && p.size >= 2) saved.add(p[1]) else if (p[0] == "F" && p.size >= 3) saved.addAll(splitOn(p[2], ','))
        }
        val pm = context.packageManager
        val used = HashSet<String>()
        for (k in saved) {
            if (apps.containsKey(k)) continue
            // Una gemela que falta nunca se cambia por la original. Si su perfil sigue ahí, se le da un momento, salvo que se sepa que se borró.
            if ('@' in k) {
                // Si la misma gemela sale con otra entrada, la que falta es un icono repetido o cambiado: esa ocupa su sitio, una sola vez.
                val pkg = k.substringBefore('/'); val who = k.substringAfterLast('@')
                val same = apps.values.filter { it.user != null && it.component.packageName == pkg && it.key.substringAfterLast('@') == who }
                if (same.isEmpty()) { if ("$pkg@$who" !in gone && Twins.alive(context, k)) halfway = true }
                else same.firstOrNull { it.key !in saved && it.key !in used }?.let { swaps[k] = it; used.add(it.key) }
                continue
            }
            val cn = ComponentName.unflattenFromString(k) ?: continue
            if (Pins.isPin(cn)) continue
            var pick: AppInfo? = null; var any = false
            for (a in apps.values) {
                if (a.component.packageName != cn.packageName || a.shortcut != null || a.user != null) continue
                any = true
                if (a.key in saved || a.key in used) continue
                // Si hay varias, la que la app ha encendido a propósito.
                val on = try { pm.getComponentEnabledSetting(a.component) == PackageManager.COMPONENT_ENABLED_STATE_ENABLED } catch (_: Throwable) { false }
                if (pick == null || on) pick = a
                if (on) break
            }
            if (pick != null) { swaps[k] = pick; used.add(pick.key) }
            else if (!any && try { pm.getApplicationInfo(cn.packageName, 0).enabled } catch (_: Throwable) { false }) halfway = true
        }
    }

    /** Las apps vistas en esta carga y cuándo; se apuntan con el primer [save], cuando la carga ya se ha dado por buena. */
    private var seen: String? = null
    /** Accesos directos pedidos que esta carga ya colocó; se olvidan con el primer [save]. */
    private var pinsPlaced: Set<String> = emptySet()
    private var seenAt = 0L
    private var seenTwins: String? = null
    private fun addsNew() = context.getSharedPreferences(HomeSettings.FILE, Context.MODE_PRIVATE).getBoolean("drawer_new", true)

    /**
     * Paquetes instalados desde la última carga, también si el launcher no estaba en marcha. No cuentan las actualizaciones ni las apps
     * que vuelven tras estar desactivadas: su primera instalación es antigua. La primera vez solo se apuntan las que hay. Las que se
     * instalan con el ajuste apagado también se apuntan, así que encenderlo no llena el escritorio de golpe.
     */
    private fun freshPackages(apps: Collection<AppInfo>, now: Long): Set<String> {
        val all = java.util.TreeSet<String>(); for (a in apps) if (a.user == null) all.add(a.component.packageName)
        val old = prefs.getString(KEY_SEEN, null)
        val at = prefs.getLong(KEY_SEEN_AT, 0L)
        seen = all.joinToString(","); seenAt = now
        if (old == null || !addsNew()) return emptySet()
        val known = splitOn(old, ',').toHashSet()
        return all.filterTo(HashSet()) { p ->
            p !in known && try { context.packageManager.getPackageInfo(p, PackageManager.PackageInfoFlags.of(0)).firstInstallTime >= at - INSTALL_MS } catch (_: Throwable) { false }
        }
    }

    // ---------------- Cuadrícula ----------------

    fun pageCount(): Int {
        var m = maxOf(0, holdPage)
        for (it in items) if (it.page > m) m = it.page
        return m + 1
    }

    private fun overlaps(a: HomeItem, page: Int, col: Int, row: Int, sx: Int, sy: Int): Boolean =
        a.page == page && a.col < col + sx && col < a.col + a.spanX && a.row < row + sy && row < a.row + a.spanY

    fun inBounds(page: Int, col: Int, row: Int, sx: Int, sy: Int): Boolean =
        page >= 0 && col >= 0 && row >= spec.firstRow(page) && col + sx <= spec.cols && row + sy <= spec.rows

    /** ¿Cabe un elemento de sx×sy en esa posición, ignorando [ignore] e [ignore2]? */
    fun fits(page: Int, col: Int, row: Int, sx: Int, sy: Int, ignore: HomeItem? = null, ignore2: HomeItem? = null): Boolean {
        if (!inBounds(page, col, row, sx, sy)) return false
        for (it in items) {
            if (it === ignore || it === ignore2) continue
            if (overlaps(it, page, col, row, sx, sy)) return false
        }
        return true
    }

    fun itemAt(page: Int, col: Int, row: Int, ignore: HomeItem? = null): HomeItem? {
        for (it in items) {
            if (it === ignore) continue
            if (overlaps(it, page, col, row, 1, 1)) return it
        }
        return null
    }

    /** Coloca [item] en el primer hueco libre a partir de [fromPage] (no lo añade a la lista). */
    fun placeFree(item: HomeItem, fromPage: Int): Boolean {
        val sx = item.spanX; val sy = item.spanY
        if (sx > spec.cols || sy > spec.rows) return false
        var page = fromPage.coerceAtLeast(0)
        while (page < 200) {
            val first = spec.firstRow(page)
            if (first + sy <= spec.rows) {
                for (row in first..(spec.rows - sy)) {
                    for (col in 0..(spec.cols - sx)) {
                        if (fits(page, col, row, sx, sy, item)) {
                            item.page = page; item.col = col; item.row = row
                            return true
                        }
                    }
                }
            }
            page++
        }
        return false
    }

    /** Recoloca lo que no quepa (por ejemplo tras cambiar columnas o filas). */
    fun normalize(newSpec: GridSpec) {
        spec = newSpec
        val ok = ArrayList<HomeItem>()
        val bad = ArrayList<HomeItem>()
        for (it in items) {
            var good = inBounds(it.page, it.col, it.row, it.spanX, it.spanY)
            if (good) for (o in ok) if (overlaps(o, it.page, it.col, it.row, it.spanX, it.spanY)) { good = false; break }
            if (good) ok.add(it) else bad.add(it)
        }
        items.clear(); items.addAll(ok)
        for (it in bad) {
            if (it is AppItem) it.setSpan(1, 1) else it.setSpan(it.spanX.coerceAtMost(spec.cols), it.spanY.coerceAtMost(spec.rows))
            if (placeFree(it, 0)) items.add(it)
        }
        compactPages()
    }

    /** Quita páginas vacías: la 0 se queda, el resto pasa a ser consecutivo. */
    fun compactPages() {
        val used = java.util.TreeSet<Int>()
        for (it in items) used.add(it.page)
        val hold = holdPage; if (hold > 0) used.add(hold)
        val map = HashMap<Int, Int>()
        var next = 1
        for (p in used) { if (p == 0) map[0] = 0 else map[p] = next++ }
        for (it in items) it.page = map[it.page] ?: it.page
    }

    fun save() {
        revision++
        val sb = StringBuilder()
        for (it in items) {
            if (sb.isNotEmpty()) sb.append('\n')
            when (it) {
                is AppItem -> sb.append("A\t").append(it.app.key)
                is FolderItem -> {
                    sb.append("F\t").append(it.name.replace('\t', ' ').replace('\n', ' ')).append('\t')
                    it.apps.forEachIndexed { i, a -> if (i > 0) sb.append(','); sb.append(a.key) }
                }
                is WidgetItem -> sb.append("W\t").append(it.widgetId).append('\t').append(it.provider.flattenToString())
            }
            sb.append('\t').append(it.page).append('\t').append(it.col).append('\t').append(it.row)
            when (it) {
                is FolderItem -> { sb.append('\t').append(it.spanX).append('\t').append(it.spanY); if (it.nested) sb.append("\t1") }
                is WidgetItem -> {
                    sb.append('\t').append(it.sx).append('\t').append(it.sy).append('\t')
                    for (k in it.stack.indices) { if (k > 0) sb.append(','); sb.append(it.stack[k].first).append('|').append(it.stack[k].second.flattenToString()) }
                }
                else -> Unit
            }
        }
        val dk = StringBuilder()
        dock.forEachIndexed { i, a -> if (i > 0) dk.append(','); dk.append(a.key) }
        val e = prefs.edit().putString(KEY_LAYOUT, sb.toString()).putString(KEY_DOCK, dk.toString())
        seen?.let { e.putString(KEY_SEEN, it).putLong(KEY_SEEN_AT, seenAt); seen = null }
        seenTwins?.let { e.putString(KEY_TWINS, it); seenTwins = null }
        if (pinsPlaced.isNotEmpty()) { Pins.placed(context, pinsPlaced); pinsPlaced = emptySet() }
        e.apply()
    }

    // ---------------- Operaciones de edición ----------------

    fun folders(): List<FolderItem> = items.filterIsInstance<FolderItem>()
    fun widgets(): List<WidgetItem> = items.filterIsInstance<WidgetItem>()

    fun folderOf(app: AppInfo): FolderItem? = folders().firstOrNull { f -> f.apps.contains(app) }

    fun isInDock(app: AppInfo) = dock.contains(app)

    private fun gridItemOf(app: AppInfo): AppItem? {
        for (it in items) if (it is AppItem && it.app == app) return it
        return null
    }

    /** Quita la app de donde esté. */
    private fun detach(app: AppInfo) {
        dock.remove(app)
        val gi = gridItemOf(app)
        if (gi != null) { items.remove(gi); return }
        val f = folderOf(app)
        if (f != null) { f.apps.remove(app); collapseFolder(f) }
    }

    /** Carpeta vacía → fuera; con una sola app → esa app ocupa su sitio. */
    fun collapseFolder(f: FolderItem) {
        val idx = items.indexOf(f)
        if (idx < 0) return
        if (f.apps.isEmpty()) items.removeAt(idx)
        else if (f.apps.size == 1) {
            val a = AppItem(f.apps[0]); a.page = f.page; a.col = f.col; a.row = f.row
            items[idx] = a
        }
    }

    fun isOnDesktop(app: AppInfo) = dock.contains(app) || gridItemOf(app) != null || folderOf(app) != null

    /** Modo cajón: quita la app del escritorio (no la desinstala). Con [close], las de detrás cierran su hueco. */
    fun removeFromDesktop(app: AppInfo, close: Boolean = false) {
        val at = gridItemOf(app) ?: folderOf(app)
        detach(app)
        if (close && at != null && at.spanX == 1 && at.spanY == 1) closeGap(at.page, at.col, at.row)
        compactPages(); save()
    }

    /**
     * Cierra el hueco de una casilla: lo que va detrás, en orden de lectura, corre un lugar hasta el primer hueco que ya hubiera. Así no se
     * deshacen los que la persona dejó a propósito. Los widgets y las carpetas grandes no se mueven, y nada cambia de página.
     */
    fun closeGap(page: Int, col: Int, row: Int) {
        if (!inBounds(page, col, row, 1, 1) || itemAt(page, col, row) != null) return
        val n = spec.cols * spec.rows; val who = arrayOfNulls<HomeItem>(n)
        for (it in items) if (it.page == page) for (y in it.row until it.row + it.spanY) for (x in it.col until it.col + it.spanX) {
            val k = y * spec.cols + x; if (k in 0 until n) who[k] = it
        }
        val line = (spec.firstRow(page) * spec.cols until n).filter { k -> who[k].let { it == null || it.spanX == 1 && it.spanY == 1 } }
        var t = line.indexOf(row * spec.cols + col); if (t < 0) return
        while (t + 1 < line.size) {
            val it = who[line[t + 1]] ?: break
            it.col = line[t] % spec.cols; it.row = line[t] / spec.cols; t++
        }
    }

    /** Lo mismo que [o], de otra carga del escritorio, si sigue en su casilla (la página puede haber cambiado de número). */
    fun twin(o: HomeItem): HomeItem? = items.firstOrNull { it.col == o.col && it.row == o.row && when (o) {
        is WidgetItem -> it is WidgetItem && it.widgetId == o.widgetId
        else -> { val keys = keysOf(it); keysOf(o).any { k -> k in keys } }
    } }
    private fun keysOf(it: HomeItem): List<String> = when (it) { is AppItem -> listOf(it.app.key); is FolderItem -> it.apps.map { a -> a.key }; is WidgetItem -> emptyList() }

    fun addToDesktop(app: AppInfo, page: Int): Boolean {
        if (isOnDesktop(app)) return true
        val a = AppItem(app)
        if (!placeFree(a, page)) return false
        items.add(a); save(); return true
    }

    fun pinToDock(app: AppInfo): Boolean {
        if (dock.size >= MAX_DOCK) return false
        detach(app); dock.add(app); save(); return true
    }

    fun unpinFromDock(app: AppInfo, page: Int) {
        detach(app)
        val a = AppItem(app)
        if (placeFree(a, page)) items.add(a)
        save()
    }

    fun moveToFolder(app: AppInfo, folder: FolderItem) {
        detach(app)
        folder.apps.add(app); save()
    }

    /** Varias a la vez, de donde estén. */
    fun addToFolder(apps: List<AppInfo>, folder: FolderItem) {
        for (a in apps) if (a !in folder.apps) { detach(a); folder.apps.add(a) }
        save()
    }

    fun newFolder(app: AppInfo, name: String) {
        val old = gridItemOf(app)
        detach(app)
        val f = FolderItem(name, arrayListOf(app))
        if (old != null) { f.page = old.page; f.col = old.col; f.row = old.row; items.add(f) }
        else if (placeFree(f, 0)) items.add(f)
        save()
    }

    fun takeOutOfFolder(app: AppInfo) {
        val f = folderOf(app) ?: return
        val page = f.page
        f.apps.remove(app)
        collapseFolder(f)
        val a = AppItem(app)
        if (placeFree(a, page)) items.add(a)
        save()
    }

    fun renameFolder(f: FolderItem, name: String) { f.name = name; save() }

    fun dissolveFolder(f: FolderItem) {
        val idx = items.indexOf(f)
        if (idx < 0) return
        items.removeAt(idx)
        var first = true
        for (a in f.apps) {
            val ai = AppItem(a)
            if (first) { ai.page = f.page; ai.col = f.col; ai.row = f.row; first = false; items.add(ai) }
            else if (placeFree(ai, f.page)) items.add(ai)
        }
        save()
    }

    /** Sitio actual de todo, para poder volver a él mientras se prueba un tamaño. */
    fun places(): IdentityHashMap<HomeItem, Reorder.Cell> {
        val out = IdentityHashMap<HomeItem, Reorder.Cell>()
        for (it in items) out[it] = Reorder.Cell(it.page, it.col, it.row)
        return out
    }

    private fun moveTo(places: Map<HomeItem, Reorder.Cell>, except: HomeItem) {
        for ((it, c) in places) if (it !== except) { it.page = c.page; it.col = c.col; it.row = c.row }
    }

    /**
     * Cambia el sitio y el tamaño de [item]; lo que estorba se aparta. Parte siempre de [base]
     * (los sitios al empezar el gesto), así que al encoger todo vuelve a donde estaba.
     */
    fun reshape(item: HomeItem, col: Int, row: Int, sx: Int, sy: Int, base: Map<HomeItem, Reorder.Cell>): Boolean {
        val before = places()
        moveTo(base, item)
        val moves = Reorder.plan(items.filter { it !== item }, spec, Reorder.Cell(item.page, col, row), sx, sy, null)
        if (moves == null) { moveTo(before, item); return false }
        moveTo(moves, item)
        item.col = col; item.row = row; item.setSpan(sx, sy)
        return true
    }

    fun addWidget(id: Int, provider: ComponentName, sx: Int, sy: Int, page: Int): WidgetItem? {
        val w = WidgetItem(id, provider, sx.coerceIn(1, spec.cols), sy.coerceIn(1, spec.rows))
        if (!placeFree(w, page)) return null
        items.add(w); save()
        return w
    }

    /**
     * El widget [id] se queda en el hueco al que se estiró el icono [app], y el icono pasa al sitio libre más cercano (o a la primera
     * página donde quepa). Null si ya no cabe.
     */
    fun sprout(app: AppItem, id: Int, provider: ComponentName, col: Int, row: Int, sx: Int, sy: Int): WidgetItem? {
        if ((app.col != col || app.row != row || app.spanX != sx || app.spanY != sy) && !reshape(app, col, row, sx, sy, places())) return null
        val w = WidgetItem(id, provider, sx, sy)
        w.page = app.page; w.col = col; w.row = row
        items.remove(app); items.add(w); app.setSpan(1, 1)
        var best = Int.MAX_VALUE
        for (r in spec.firstRow(w.page) until spec.rows) for (c in 0 until spec.cols) {
            // Lo que falta para tocar la tarjeta, no hasta su esquina: el icono queda a su lado.
            val dx = if (c < col) col - c else maxOf(0, c - (col + sx - 1)); val dy = if (r < row) row - r else maxOf(0, r - (row + sy - 1))
            val far = dx + dy * 2
            if (far < best && fits(w.page, c, r, 1, 1, app)) { best = far; app.col = c; app.row = r }
        }
        if (best == Int.MAX_VALUE) placeFree(app, w.page)
        items.add(app); save()
        return w
    }

    /** Añade un widget a la pila de [w] y lo deja visible. */
    fun addToStack(w: WidgetItem, id: Int, provider: ComponentName) {
        w.stack.add(0, Pair(w.widgetId, w.provider))
        w.widgetId = id; w.provider = provider; w.stackIndexHint = 0
        save()
    }

    /** Quita el widget visible de la pila; devuelve su id (o -1 si no hay pila). */
    fun removeFromStack(w: WidgetItem): Int {
        if (w.stack.isEmpty()) return -1
        val old = w.widgetId
        val n = w.stack.removeAt(0); w.widgetId = n.first; w.provider = n.second
        w.stackIndexHint = w.stackIndexHint.coerceAtMost(w.stackSize - 1)
        save(); return old
    }

    fun removeItem(item: HomeItem) {
        items.remove(item); compactPages(); save()
    }

    // ---------------- Organizar por categorías ----------------

    /** Carpetas por categoría; las categorías con una sola app la dejan suelta, al final. */
    private fun grouped(apps: List<AppInfo>): List<HomeItem> {
        val out = ArrayList<HomeItem>(); val loose = ArrayList<HomeItem>()
        for ((name, list) in AppSorter.group(apps)) {
            if (list.size >= 2) out.add(FolderItem(name, list)) else loose.add(AppItem(list[0]))
        }
        out.addAll(loose)
        return out
    }

    /**
     * Pone sueltas en la primera página las apps más relevantes (tres filas; la última queda
     * libre para lo que se quiera añadir) y devuelve las que no entraron.
     */
    private fun fillFirstPage(pool: List<AppInfo>): List<AppInfo> {
        val max = spec.cols * (spec.rows - spec.clockRows - 1).coerceIn(1, 3)
        val left = ArrayList(pool)
        for (a in AppSorter.relevant(pool, dock, Usage.scores(context), max)) {
            val it = AppItem(a)
            if (!placeFree(it, 0) || it.page != 0) break
            items.add(it); left.remove(a)
        }
        return left
    }

    /**
     * Ordena el escritorio: primera página con apps sueltas y carpetas por categoría desde la
     * segunda. El dock y los widgets no se mueven. Con [keepFirst] la primera página y las
     * carpetas que ya existen se respetan y solo se agrupa lo demás. Se revierte con [undoOrganize].
     */
    fun organize(keepFirst: Boolean) {
        save()
        prefs.edit().putString(KEY_BACKUP, prefs.getString(KEY_LAYOUT, "")).putString(KEY_BACKUP_DOCK, prefs.getString(KEY_DOCK, "")).apply()
        if (keepFirst) items.removeAll { it is AppItem && it.page > 0 } else items.removeAll { it !is WidgetItem }
        var pool: List<AppInfo> = allApps.filter { a -> !isOnDesktop(a) }
        if (!keepFirst) pool = fillFirstPage(pool)
        val rest = ArrayList<AppInfo>()
        for (a in pool) {
            val name = AppSorter.categoryOf(a)
            val f = folders().firstOrNull { x -> x.name == name }
            if (f != null) f.apps.add(a) else rest.add(a)
        }
        for (it in grouped(rest)) if (placeFree(it, 1)) items.add(it)
        compactPages(); save()
    }

    val canUndoOrganize: Boolean get() = prefs.contains(KEY_BACKUP)

    /** Recupera el escritorio anterior a [organize]. Después hay que recargar. */
    fun undoOrganize() {
        val layout = prefs.getString(KEY_BACKUP, null) ?: return
        revision++
        prefs.edit().putString(KEY_LAYOUT, layout).putString(KEY_DOCK, prefs.getString(KEY_BACKUP_DOCK, "")).remove(KEY_BACKUP).remove(KEY_BACKUP_DOCK).commit()
    }

    /** Borra el diseño guardado (la próxima carga vuelve al orden inicial). */
    fun resetLayout() {
        revision++
        prefs.edit().remove(KEY_LAYOUT).remove(KEY_DOCK).commit()
    }

    /** Pone en su sitio el escritorio de una copia recién restaurada, si lo hay. */
    fun takeRestored(): Boolean {
        val l = prefs.getString(KEY_NEW_LAYOUT, null) ?: return false
        revision++
        prefs.edit().putString(KEY_LAYOUT, l).putString(KEY_DOCK, prefs.getString(KEY_NEW_DOCK, ""))
            .remove(KEY_NEW_LAYOUT).remove(KEY_NEW_DOCK).commit()
        return true
    }

    // ---------------- Utilidades ----------------

    private fun defaultDock(apps: Map<String, AppInfo>): List<AppInfo> {
        val pm = context.packageManager
        val intents = listOf(
            Intent(Intent.ACTION_DIAL),
            Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:")),
            Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA),
            Intent(Intent.ACTION_VIEW, Uri.parse("https://example.com")),
        )
        val out = ArrayList<AppInfo>()
        for (intent in intents) {
            val res = pm.resolveActivity(intent, PackageManager.ResolveInfoFlags.of(PackageManager.MATCH_DEFAULT_ONLY.toLong()))
                ?.activityInfo ?: continue
            val pick = bestLauncherFor(apps, res.packageName, res.name, intent.action == Intent.ACTION_DIAL)
            if (pick != null) out.add(pick)
        }
        return out
    }

    /** En EMUI Teléfono y Contactos están en el mismo paquete; la primera actividad es Contactos. */
    private fun bestLauncherFor(apps: Map<String, AppInfo>, pkg: String, cls: String, dialer: Boolean): AppInfo? {
        var first: AppInfo? = null
        for (a in apps.values) {
            if (a.component.packageName != pkg) continue
            // EMUI responde "Contactos" al preguntar por el marcador: manda la actividad de marcar.
            if (dialer && a.component.className.lowercase().contains("dial")) return a
            if (!dialer && a.component.className == cls) return a
            if (first == null || a.component.className == cls) first = a
        }
        return first
    }

    /** split sin lambdas del stdlib (evita invokedynamic). */
    private fun splitOn(s: String, sep: Char): List<String> {
        val out = ArrayList<String>()
        var start = 0
        while (true) {
            val i = s.indexOf(sep, start)
            if (i < 0) { out.add(s.substring(start)); break }
            out.add(s.substring(start, i)); start = i + 1
        }
        return out
    }

    companion object {
        fun isDialerSharingIcon(cn: ComponentName, label: String, dialPkg: String?, perPkg: Map<String, Int>): Boolean {
            if ((perPkg[cn.packageName] ?: 0) < 2) return false
            val n = cn.className.lowercase()
            val l = label.trim().lowercase()
            val dialerLabel = l == "teléfono" || l == "telefono" || l == "phone" || l == "marcador" ||
                l == "llamadas" || l == "dialer" || l == "teléfonos"
            val dialerClass = n.contains("dialtacts") || n.contains("dialer") || n.contains("dialpad")
            return dialerLabel || dialerClass || (cn.packageName == dialPkg && n.contains("dial"))
        }

        fun phoneIconRes(ctx: Context): Int =
            ctx.resources.getIdentifier("ic_hg_phone", "drawable", "com.hwalux.launcher")

        /**
         * Página que no se quita aunque se quede vacía: la de un icono que se está haciendo polvo. Sin esto la página
         * desaparecía al instante y el polvo, que se dibuja en ella, no se veía. La suelta la vista al terminar el polvo.
         */
        @Volatile var holdPage = -1
        private const val KEY_LAYOUT = "layout"
        /** Ya hay un escritorio guardado. */
        fun saved(context: Context) = context.getSharedPreferences("hwalux_home", Context.MODE_PRIVATE).contains(KEY_LAYOUT)
        private const val KEY_SEEN = "seen_apps"
        private const val KEY_SEEN_AT = "seen_apps_at"
        private const val KEY_TWINS = "seen_twins"
        /** Lo que puede tardar en terminar una instalación: su hora es la de cuando empezó. */
        private const val INSTALL_MS = 600_000L
        private const val KEY_DOCK = "dock"
        /** Copia restaurada que espera a que el escritorio esté delante: así nada la pisa. */
        const val KEY_NEW_LAYOUT = "restored_layout"
        const val KEY_NEW_DOCK = "restored_dock"
        private const val KEY_BACKUP = "layout_before_organize"
        private const val KEY_BACKUP_DOCK = "dock_before_organize"
        const val MAX_DOCK = 5
        /** Sube con cada cambio guardado del escritorio (solo se toca en el hilo principal). */
        var revision = 0
            private set
    }
}
