package com.hwalux.launcher

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.RenderNode
import android.graphics.RuntimeShader
import android.text.TextPaint
import android.text.TextUtils
import android.view.View
import android.view.ViewOutlineProvider
import android.view.animation.DecelerateInterpolator
import kotlin.math.min

/**
 * Una fila del escritorio a tamaño real, con apps del usuario y una carpeta, para ver los cambios
 * de tamaño, columnas, forma y nombres sin salir de Ajustes. Solo se redibuja cuando algo cambia.
 */
class IconPreview(context: Context, private var apps: List<AppInfo>, private val dark: Boolean, s: HomeSettings) : View(context) {
    private val d = resources.displayMetrics.density
    private val palette = Palettes.index(context)
    private var photo: Bitmap? = null
    private val light = RuntimeShader(Shaders.LIGHT)
    private val bgPaint = Paint().apply { shader = light }
    private val bgNode = RenderNode("ip-bg")
    private val glassNode = RenderNode("ip-glass")
    private val glass = GlassMaterial(GlassMaterial.ONE)
    private val blur = s.blurDp * d
    private val bmp = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
    private val blank = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xCCFFFFFF.toInt() }
    private val label = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE; textSize = 12f * d; textAlign = Paint.Align.CENTER
        setShadowLayer(3f * d, 0f, 0.5f * d, 0x80000000.toInt())
    }
    private var icons: List<Bitmap> = apps.map { it.icon }

    // Lo que se ve ahora mismo: se acerca con suavidad a lo elegido.
    private var iconPx = s.iconDp * d
    private var cols = s.cols.toFloat()
    private var anim: ValueAnimator? = null

    var iconDp = s.iconDp; set(v) { if (field != v) { field = v; glide() } }
    var columns = s.cols; set(v) { if (field != v) { field = v; glide() } }
    var labels = s.labels; set(v) { field = v; invalidate() }
    var folderLabels = s.folderLabels; set(v) { field = v; invalidate() }

    init {
        if (Wallpaper.mode(context) != Wallpaper.MODE_LIGHT) {
            val app = context.applicationContext
            Thread { val p = Wallpaper.picture(app); post { photo = p; invalidate() } }.start()
        }
        if (apps.isEmpty()) findApps()
        clipToOutline = true
        outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(v: View, o: android.graphics.Outline) = o.setRoundRect(0, 0, v.width, v.height, 24f * d)
        }
        contentDescription = L("Vista previa de los iconos a tamaño real", "Preview of the icons at actual size")
    }

    /** Ajustes abierto sin que el escritorio se haya cargado aún: unas cuantas apps del teléfono. */
    private fun findApps() {
        val app = context.applicationContext
        Thread {
            val pm = app.packageManager
            val main = android.content.Intent(android.content.Intent.ACTION_MAIN).addCategory(android.content.Intent.CATEGORY_LAUNCHER)
            val mode = IconShaper.mode(app)
            val found = try {
                pm.queryIntentActivities(main, 0).take(12).map { r ->
                    val icon = IconShaper.render(OwnIcons.load(app, r.activityInfo) ?: IconPacks.load(app, r.activityInfo) { r.loadIcon(pm) } ?: r.loadIcon(pm), (64 * d).toInt(), mode)
                    AppInfo(android.content.ComponentName(r.activityInfo.packageName, r.activityInfo.name), r.loadLabel(pm).toString(), icon)
                }
            } catch (_: Throwable) { emptyList() }
            post { apps = found; icons = found.map { it.icon }; invalidate() }
        }.start()
    }

    private fun glide() {
        anim?.cancel()
        val fromPx = iconPx; val fromCols = cols
        anim = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 180; interpolator = DecelerateInterpolator()
            addUpdateListener {
                val t = it.animatedValue as Float
                iconPx = fromPx + (iconDp * d - fromPx) * t
                cols = fromCols + (columns - fromCols) * t
                invalidate()
            }
            start()
        }
    }

    /** Vuelve a dibujar los iconos con la forma [mode] (en segundo plano). */
    fun shape(mode: Int) {
        val app = context.applicationContext
        val pm = app.packageManager
        Thread {
            val source = IconVault.source(app); val pack = IconPacks.chosen(app) != null
            fun icon(cn: android.content.ComponentName): android.graphics.drawable.Drawable {
                if (OwnIcons.on(app)) try { OwnIcons.load(app, pm.getActivityInfo(cn, 0))?.let { return it } } catch (_: Throwable) { }
                fun plain(): android.graphics.drawable.Drawable {
                    val ai = if (source == IconVault.THEME) null else pm.getActivityInfo(cn, 0)
                    return ai?.let { if (source == IconVault.SAVED) IconVault.load(app, it) else IconVault.original(app, it) } ?: pm.getActivityIcon(cn)
                }
                if (pack) try { IconPacks.load(app, pm.getActivityInfo(cn, 0)) { plain() }?.let { return it } } catch (_: Throwable) { }
                return plain()
            }
            val out = apps.map { a -> try { IconShaper.render(icon(a.component), a.icon.width, mode) } catch (_: Throwable) { a.icon } }
            post { icons = out; invalidate() }
        }.start()
    }

    private fun name(c: Canvas, text: String, cx: Float, bottom: Float, cell: Float) {
        val t = TextUtils.ellipsize(text, label, cell - 6f * d, TextUtils.TruncateAt.END)
        c.drawText(t, 0, t.length, cx, bottom + 16f * d, label)
    }

    private fun background(c: Canvas, w: Int, h: Int) {
        val p = photo
        if (p != null) {
            val s = resources.displayMetrics.widthPixels / p.width.toFloat()
            val top = (h - p.height * s) / 2f; val left = (w - p.width * s) / 2f
            c.drawBitmap(p, null, RectF(left, top, left + p.width * s, top + p.height * s), bmp)
            if (dark && Wallpaper.mode(context) == Wallpaper.MODE_PHOTO) c.drawColor(0x33000000)
            return
        }
        light.setFloatUniform("iResolution", w.toFloat(), h.toFloat())
        light.setFloatUniform("iTime", 4f)
        light.setFloatUniform("iTilt", 0f, 0f)
        light.setFloatUniform("iPage", 0.3f)
        light.setFloatUniform("iDark", if (dark) 1f else 0f)
        Palettes.apply(light, palette, dark)
        c.drawPaint(bgPaint)
    }

    override fun onDraw(canvas: Canvas) {
        val w = width; val h = height
        if (w == 0 || h == 0) return
        bgNode.setPosition(0, 0, w, h)
        background(bgNode.beginRecording(w, h), w, h)
        bgNode.endRecording()
        canvas.drawRenderNode(bgNode)

        // Mismas medidas que el escritorio: el ancho de celda sale de la pantalla, no de esta vista.
        val cell = (resources.displayMetrics.widthPixels - 28f * d) / cols
        val n = columns
        val left = w / 2f - cell * n / 2f
        val top = (h - iconPx - if (labels || folderLabels) 20f * d else 0f) / 2f
        val r = RectF()
        for (i in 0 until n) {
            val cx = left + cell * (i + 0.5f)
            r.set(cx - iconPx / 2f, top, cx + iconPx / 2f, top + iconPx)
            if (i == n - 1) { folder(canvas, r, w, h); if (folderLabels) name(canvas, L("Carpeta", "Folder"), cx, r.bottom, cell); continue }
            val b = icons.getOrNull(i)
            if (b != null) canvas.drawBitmap(b, null, r, bmp) else canvas.drawRoundRect(r, iconPx * 0.28f, iconPx * 0.28f, blank)
            if (labels) name(canvas, apps.getOrNull(i)?.label ?: "App", cx, r.bottom, cell)
        }
    }

    private fun folder(c: Canvas, r: RectF, w: Int, h: Int) {
        glass.clear(); glass.dark = dark
        glass.refractPx = 14f * d; glass.bezelPx = 12f * d
        glass.tint = 0.14f; glass.chroma = 0.06f; glass.shadow = 0.6f
        glass.add(r, iconPx * 0.3f)
        glassNode.setPosition(0, 0, w, h)
        glassNode.setRenderEffect(glass.effect(blur, 0f, 0f))
        glassNode.beginRecording(w, h).drawRenderNode(bgNode)
        glassNode.endRecording()
        c.drawRenderNode(glassNode)
        val pad = iconPx * 0.13f; val gap = iconPx * 0.06f
        val s = (iconPx - 2 * pad - 2 * gap) / 3f
        for (k in 0 until min(9, icons.size)) {
            val x = r.left + pad + (k % 3) * (s + gap); val y = r.top + pad + (k / 3) * (s + gap)
            c.drawBitmap(icons[icons.size - 1 - k], null, RectF(x, y, x + s, y + s), bmp)
        }
    }
}
