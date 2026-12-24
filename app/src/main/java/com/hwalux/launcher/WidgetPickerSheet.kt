package com.hwalux.launcher

import android.app.Activity
import android.app.Dialog
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProviderInfo
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.os.Process
import android.text.TextUtils
import android.util.LruCache
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.Window
import android.widget.AbsListView
import android.widget.BaseAdapter
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import java.text.Collator
import java.util.concurrent.LinkedBlockingDeque
import kotlin.math.min

/**
 * Selector de widgets en una hoja inferior: agrupado por app, con la vista previa de cada
 * widget y su tamaño en celdas. Hay apps con cientos de widgets, así que solo existen las
 * filas que se ven, y las vistas previas se cargan al aparecer y ya reducidas.
 */
class WidgetPickerSheet(
    private val act: Activity,
    private val dark: Boolean,
    /** Solo los de una app: hoja más baja y todos a la vista. */
    private val single: Boolean,
    private val providers: () -> List<AppWidgetProviderInfo>,
    private val spans: (AppWidgetProviderInfo) -> Pair<Int, Int>,
    private val onPick: (AppWidgetProviderInfo, Int, Int) -> Unit,
    private val onClose: () -> Unit,
    /** Adónde irá el que se elija, si no es a esta página. */
    private val about: String? = null,
) {
    private class Entry(val info: AppWidgetProviderInfo, val label: String, val sx: Int, val sy: Int) {
        val key: String = info.provider.flattenToString() + "/" + sx + "x" + sy
    }
    private class Group(val pkg: String, val name: String, val icon: Bitmap?, val entries: ArrayList<Entry>) { var open = false }

    /** Fila de la lista: la cabecera de una app o una pareja de widgets suyos. */
    private class Row(val group: Group, val first: Int)

    companion object {
        private const val PER_ROW = 2
        /** Vistas previas ya reducidas; sobreviven entre aperturas del selector. */
        private val cache = object : LruCache<String, Bitmap>(24 * 1024 * 1024) {
            override fun sizeOf(key: String, value: Bitmap) = value.allocationByteCount
        }
    }

    private val ui = GlassUi(act, dark)
    private val dialog = Dialog(act)
    private val adapter = Rows()
    private var groups: List<Group> = emptyList()
    private var rows: List<Row> = emptyList()
    private val previewW = ui.px(134f)
    private val previewH = ui.px(104f)

    // Cola de vistas previas: primero lo último que apareció en pantalla.
    private class Job(val entry: Entry, val view: ImageView)
    private val jobs = LinkedBlockingDeque<Job>()
    private var loader: Thread? = null
    @Volatile private var closed = false

    fun show() {
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        val root = SheetRoot(act)
        root.orientation = LinearLayout.VERTICAL
        root.onDismiss = { dialog.dismiss() }
        root.setPadding(ui.px(18f), ui.px(10f), ui.px(18f), 0)
        val clear = GlassWindow.tall(dialog, root, act, ui)
        root.addView(FrameLayout(act).apply {
            addView(View(act).apply {
                background = GradientDrawable().apply { cornerRadius = 2f * ui.d; setColor(if (dark) 0x55FFFFFF else 0x33000000) }
            }, FrameLayout.LayoutParams(ui.px(38f), ui.px(4f), Gravity.CENTER))
        }, LinearLayout.LayoutParams(MATCH_PARENT, ui.px(14f)))
        root.addView(TextView(act).apply {
            text = "Widgets"; textSize = 26f; setTextColor(ui.text)
            typeface = Typeface.create(Typeface.DEFAULT, 700, false)
            setPadding(ui.px(4f), ui.px(6f), 0, 0)
        })
        root.addView(TextView(act).apply {
            text = about ?: L("Toca uno para añadirlo a esta página", "Tap one to add it to this page"); textSize = 14f; setTextColor(ui.text2)
            setPadding(ui.px(4f), 0, 0, ui.px(8f))
        })
        val status = TextView(act).apply { text = L("Cargando…", "Loading…"); setTextColor(ui.text2); textSize = 14f; setPadding(ui.px(4f), ui.px(20f), 0, 0) }
        val list = ListView(act).apply {
            divider = null; dividerHeight = 0
            selector = ColorDrawable(0)
            isVerticalScrollBarEnabled = false
            clipToPadding = false
            setPadding(0, 0, 0, ui.px(44f))
            adapter = this@WidgetPickerSheet.adapter
        }
        root.atTop = { !list.canScrollVertically(-1) }
        val body = FrameLayout(act)
        body.addView(list, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        body.addView(status, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        root.addView(body, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))

        dialog.setContentView(root)
        dialog.setOnDismissListener { clear(); closed = true; loader?.interrupt(); jobs.clear(); onClose() }
        dialog.window?.let { w ->
            w.setLayout(MATCH_PARENT, (act.resources.displayMetrics.heightPixels * (if (single) 0.56f else 0.80f)).toInt())
            w.setGravity(Gravity.BOTTOM)
            // Hasta el borde inferior, también detrás de la barra de navegación.
            w.setDecorFitsSystemWindows(false)
            w.attributes = w.attributes.apply { fitInsetsTypes = 0 }
            w.setWindowAnimations(android.R.style.Animation_InputMethod)
        }
        dialog.show()

        Thread {
            // Los nuestros salen ya: juntar los de todas las apps puede llevar unos segundos la primera vez.
            if (!single) try {
                val own = load(AppWidgetManager.getInstance(act).getInstalledProvidersForPackage(act.packageName, Process.myUserHandle()))
                if (own.isNotEmpty()) act.runOnUiThread { if (!closed && groups.isEmpty()) { groups = own; status.visibility = View.GONE; rebuild() } }
            } catch (_: Throwable) { }
            val g = try { load(providers()) } catch (_: Throwable) { emptyList() }
            act.runOnUiThread {
                if (closed) return@runOnUiThread
                // Lo que ya se había desplegado sigue desplegado.
                for (x in g) if (groups.any { it.open && it.pkg == x.pkg }) x.open = true
                if (g.isNotEmpty() || single) groups = g
                if (single) for (x in g) x.open = true
                if (groups.isEmpty()) status.text = L("No hay widgets disponibles", "No widgets available") else status.visibility = View.GONE
                rebuild()
            }
        }.start()
        loader = Thread { previewLoop() }.also { it.start() }
    }

    private fun rebuild() {
        val out = ArrayList<Row>()
        for (g in groups) {
            out.add(Row(g, -1))
            val n = if (g.open) g.entries.size else min(PER_ROW, g.entries.size)
            for (i in 0 until n step PER_ROW) out.add(Row(g, i))
        }
        rows = out
        adapter.notifyDataSetChanged()
    }

    private fun load(from: List<AppWidgetProviderInfo>): List<Group> {
        val pm = act.packageManager
        val byPkg = LinkedHashMap<String, Group>()
        val iconPx = ui.px(28f)
        for (p in from) {
            if (closed) return emptyList()
            val pkg = p.provider.packageName
            var g = byPkg[pkg]
            if (g == null) {
                var name = pkg
                var icon: Bitmap? = null
                try {
                    val ai = pm.getApplicationInfo(pkg, PackageManager.ApplicationInfoFlags.of(0))
                    name = pm.getApplicationLabel(ai).toString()
                    icon = render(pm.getApplicationIcon(ai), iconPx, iconPx)
                } catch (_: Throwable) { }
                g = Group(pkg, name, icon, ArrayList())
                byPkg[pkg] = g
            }
            val label = try { p.loadLabel(pm) } catch (_: Throwable) { null } ?: ""
            val (sx, sy) = spans(p)
            g.entries.add(Entry(p, label, sx, sy))
            // Los nuestros, también en sus otros tamaños.
            if (pkg == act.packageName) LiveView.alsoIn(p.provider.className).forEach { (x, y) -> if (x != sx || y != sy) g.entries.add(Entry(p, label, x, y)) }
        }
        val collator = Collator.getInstance()
        // Los propios, primero.
        return byPkg.values.sortedWith { a, b -> if ((a.pkg == act.packageName) != (b.pkg == act.packageName)) (if (a.pkg == act.packageName) -1 else 1) else collator.compare(a.name, b.name) }
    }

    /** Dibuja [dr] centrado en una imagen de como mucho [w]×[h], lista para la GPU. */
    private fun render(dr: Drawable, w: Int, h: Int): Bitmap? {
        val iw = if (dr.intrinsicWidth > 0) dr.intrinsicWidth else w
        val ih = if (dr.intrinsicHeight > 0) dr.intrinsicHeight else h
        val k = min(1f, min(w / iw.toFloat(), h / ih.toFloat()))
        val bw = (iw * k).toInt().coerceAtLeast(1); val bh = (ih * k).toInt().coerceAtLeast(1)
        val b = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888)
        dr.isFilterBitmap = true
        dr.setBounds(0, 0, bw, bh)
        dr.draw(Canvas(b))
        return b.copy(Bitmap.Config.HARDWARE, false) ?: b
    }

    private fun previewLoop() {
        Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
        val dpi = act.resources.displayMetrics.densityDpi
        while (!closed) {
            val j = try { jobs.takeFirst() } catch (_: InterruptedException) { return }
            // La fila ya se recicló para otro widget: no hace falta.
            if (j.view.tag !== j.entry) continue
            val info = j.entry.info
            val b = cache.get(j.entry.key) ?: try {
                (if (info.provider.packageName == act.packageName) (LiveView.preview(act, info.provider.className, j.entry.sx, j.entry.sy)) else info.loadPreviewImage(act, dpi) ?: info.loadIcon(act, dpi))?.let { render(it, previewW, previewH) }
            } catch (_: Throwable) { null } ?: continue
            cache.put(j.entry.key, b)
            act.runOnUiThread {
                if (closed || j.view.tag !== j.entry) return@runOnUiThread
                j.view.setImageBitmap(b)
                j.view.alpha = 0f
                j.view.animate().alpha(1f).setDuration(140).start()
            }
        }
    }

    private class Head(val box: LinearLayout, val icon: ImageView, val name: TextView, val count: TextView, val more: TextView)
    private class Card(val box: LinearLayout, val image: ImageView, val label: TextView, val size: TextView, var entry: Entry? = null)

    private inner class Rows : BaseAdapter() {
        override fun getCount() = rows.size
        override fun getItem(i: Int): Any = rows[i]
        override fun getItemId(i: Int) = i.toLong()
        override fun getViewTypeCount() = 2
        override fun getItemViewType(i: Int) = if (rows[i].first < 0) 0 else 1
        override fun areAllItemsEnabled() = false
        override fun isEnabled(i: Int) = false

        override fun getView(i: Int, old: View?, parent: ViewGroup): View {
            val row = rows[i]
            if (row.first < 0) {
                val h = old?.tag as? Head ?: head()
                bindHead(h, row.group)
                return h.box
            }
            @Suppress("UNCHECKED_CAST")
            val cards = old?.tag as? Array<Card> ?: arrayOf(card(), card())
            val v = old as? LinearLayout ?: LinearLayout(act).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(0, 0, 0, ui.px(12f))
                for ((k, c) in cards.withIndex()) addView(c.box, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { if (k > 0) leftMargin = ui.px(12f) })
                layoutParams = AbsListView.LayoutParams(MATCH_PARENT, WRAP_CONTENT)
                tag = cards
            }
            for (k in cards.indices) bindCard(cards[k], row.group.entries.getOrNull(row.first + k))
            return v
        }
    }

    private fun head(): Head {
        val box = LinearLayout(act)
        box.orientation = LinearLayout.HORIZONTAL
        box.gravity = Gravity.CENTER_VERTICAL
        box.setPadding(ui.px(4f), ui.px(8f), ui.px(4f), ui.px(8f))
        box.layoutParams = AbsListView.LayoutParams(MATCH_PARENT, WRAP_CONTENT)
        val icon = ImageView(act)
        val name = TextView(act).apply {
            textSize = 16f; setTextColor(ui.text)
            typeface = Typeface.create(Typeface.DEFAULT, 600, false)
            maxLines = 1; ellipsize = TextUtils.TruncateAt.END
            setPadding(ui.px(10f), 0, 0, 0)
        }
        val count = TextView(act).apply { textSize = 13f; setTextColor(ui.text2); maxLines = 1; setPadding(ui.px(8f), 0, 0, 0) }
        val more = TextView(act).apply {
            textSize = 14f; setTextColor(ui.accent); maxLines = 1
            setPadding(ui.px(12f), ui.px(8f), 0, ui.px(8f))
        }
        box.addView(icon, LinearLayout.LayoutParams(ui.px(28f), ui.px(28f)))
        box.addView(name, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        box.addView(count)
        box.addView(more)
        return Head(box, icon, name, count, more).also { box.tag = it }
    }

    private fun bindHead(h: Head, g: Group) {
        h.icon.setImageBitmap(g.icon)
        h.name.text = g.name
        val n = g.entries.size
        h.count.text = if (n == 1) "1 widget" else "$n widgets"
        val can = n > PER_ROW
        h.more.visibility = if (can) View.VISIBLE else View.GONE
        h.more.text = if (g.open) L("Ver menos", "Show less") else L("Ver todos", "Show all")
        if (can) h.box.setOnClickListener { g.open = !g.open; rebuild() }
        else { h.box.setOnClickListener(null); h.box.isClickable = false }
    }

    private fun card(): Card {
        val box = LinearLayout(act)
        box.orientation = LinearLayout.VERTICAL
        val frame = FrameLayout(act)
        frame.background = GradientDrawable().apply {
            cornerRadius = 20f * ui.d
            setColor(if (dark) 0x1AFFFFFF else 0xB3FFFFFF.toInt())
            setStroke(1, if (dark) 0x26FFFFFF else 0x14000000)
        }
        val image = ImageView(act)
        image.scaleType = ImageView.ScaleType.CENTER_INSIDE
        val p = ui.px(12f)
        frame.addView(image, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT).apply { setMargins(p, p, p, p) })
        box.addView(frame, LinearLayout.LayoutParams(MATCH_PARENT, ui.px(128f)))
        // Altura fija: la lista no se recoloca al reciclar filas.
        val label = TextView(act).apply {
            textSize = 13f; setTextColor(ui.text)
            setLines(1); ellipsize = TextUtils.TruncateAt.END
            setPadding(ui.px(4f), ui.px(6f), 0, 0)
        }
        box.addView(label, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        val size = TextView(act).apply { textSize = 12f; setTextColor(ui.accent); setPadding(ui.px(4f), ui.px(1f), 0, 0) }
        box.addView(size)
        val c = Card(box, image, label, size)
        frame.setOnClickListener { val e = c.entry; if (e != null) { dialog.dismiss(); onPick(e.info, e.sx, e.sy) } }
        return c
    }

    private fun bindCard(c: Card, e: Entry?) {
        c.box.visibility = if (e == null) View.INVISIBLE else View.VISIBLE
        if (c.entry === e) return
        c.entry = e
        c.image.animate().cancel()
        c.image.alpha = 1f
        c.image.tag = e
        if (e == null) { c.image.setImageDrawable(null); return }
        c.label.text = e.label
        c.size.text = "${e.sx} × ${e.sy}"
        val b = cache.get(e.key)
        c.image.setImageBitmap(b)
        if (b == null) jobs.putFirst(Job(e, c.image))
    }
}

/**
 * Raíz de la hoja inferior: se arrastra hacia abajo para cerrarla, desde la cabecera o
 * desde la lista cuando ya está arriba del todo.
 */
internal class SheetRoot(ctx: android.content.Context) : LinearLayout(ctx) {
    var atTop: () -> Boolean = { true }
    var onDismiss: (() -> Unit)? = null
    private val slop = android.view.ViewConfiguration.get(ctx).scaledTouchSlop
    private var downY = 0f
    private var downX = 0f
    private var dragging = false
    private var vt: android.view.VelocityTracker? = null

    override fun onInterceptTouchEvent(e: android.view.MotionEvent): Boolean {
        when (e.actionMasked) {
            android.view.MotionEvent.ACTION_DOWN -> {
                downY = e.rawY; downX = e.rawX; dragging = false
                vt?.recycle(); vt = android.view.VelocityTracker.obtain(); vt?.addMovement(e)
            }
            android.view.MotionEvent.ACTION_MOVE -> {
                vt?.addMovement(e)
                val dy = e.rawY - downY; val dx = e.rawX - downX
                if (dy > slop && dy > kotlin.math.abs(dx) && atTop()) { dragging = true; return true }
            }
        }
        return false
    }

    override fun onTouchEvent(e: android.view.MotionEvent): Boolean {
        vt?.addMovement(e)
        when (e.actionMasked) {
            android.view.MotionEvent.ACTION_DOWN -> { downY = e.rawY; return true }
            android.view.MotionEvent.ACTION_MOVE -> {
                translationY = (e.rawY - downY).coerceAtLeast(0f)
            }
            android.view.MotionEvent.ACTION_UP, android.view.MotionEvent.ACTION_CANCEL -> {
                vt?.computeCurrentVelocity(1000)
                val vy = vt?.yVelocity ?: 0f
                val close = translationY > height * 0.25f || vy > 1500f
                if (close) animate().translationY(height.toFloat()).setDuration(180).withEndAction { onDismiss?.invoke() }.start()
                else animate().translationY(0f).setDuration(200).start()
                dragging = false
            }
        }
        return true
    }
}
