package com.hwalux.launcher

import android.app.Activity
import android.app.role.RoleManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.SystemClock
import android.provider.Settings
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.ViewOutlineProvider
import android.view.WindowInsets
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * La presentación de la primera vez: unas escenas cortas que se pasan solas, como un video, pero dibujadas al momento con
 * el cristal de verdad. Tocar a la derecha avanza, a la izquierda retrocede y mantener pulsado la para. Se puede volver a
 * ver en Ajustes → Sistema.
 */
class TourActivity : Activity() {
    private lateinit var view: TourView
    private lateinit var fast: FastRoll
    private lateinit var lock: LockView
    private lateinit var buttons: LinearLayout
    /** El paso de activar: null donde no hay nada que activar. */
    private var setup: LinearLayout? = null
    private val switches by lazy { LinearLayout(this).apply { orientation = LinearLayout.VERTICAL } }
    private lateinit var skip: TextView
    private val d by lazy { resources.displayMetrics.density }
    private var askedAt = 0L

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        window.setDecorFitsSystemWindows(false)
        fast = FastRoll(this)
        val root = FrameLayout(this)
        val scenes = if (Edition.hasGesture(this) && Edition.huawei) Tour.ALL else Tour.ALL.filter { it.id != Tour.LOCK && it.id != Tour.PANEL && it.id != Tour.BARS && it.id != Tour.SETUP }
        view = TourView(this, scenes, ::stage, ::ended)
        root.addView(view, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        if (Tour.halfway(this)) view.post { view.jump(Tour.SETUP) }

        // El bloqueo es el de verdad, en pequeño, igual que en su editor.
        lock = LockView(this, fast, editing = true, {}, {}).apply {
            visibility = View.GONE
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            outlineProvider = object : ViewOutlineProvider() { override fun getOutline(v: View, o: Outline) = o.setRoundRect(0, 0, v.width, v.height, TourView.ROUND * d) }
            clipToOutline = true; pinned = true
            setOnTouchListener { _, _ -> false }
        }
        root.addView(lock, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))

        skip = TextView(this).apply {
            text = L("Saltar", "Skip"); textSize = 15f; setTextColor(0xD9FFFFFF.toInt()); gravity = Gravity.CENTER
            setPadding(px(18f), px(10f), px(18f), px(10f)); setOnClickListener { finish() }
        }
        root.addView(skip, FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.TOP or Gravity.END))

        buttons = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; visibility = View.INVISIBLE; alpha = 0f; isClickable = true }
        buttons.addView(choices(), LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        val last = LinearLayout(this)
        if (Safety.isHome(this)) last.addView(pill(L("Listo", "Done"), true) { finish() }, LinearLayout.LayoutParams(0, px(52f), 1f))
        else {
            last.addView(pill(L("Ahora no", "Not now"), false) { finish() }, LinearLayout.LayoutParams(0, px(52f), 0.8f).apply { rightMargin = px(10f) })
            last.addView(pill(L("Usar como inicio", "Use as home"), true) { useAsHome() }, LinearLayout.LayoutParams(0, px(52f), 1.2f))
        }
        val more = scenes.last().id == Tour.SETUP
        val end = if (more) LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; visibility = View.INVISIBLE; alpha = 0f; isClickable = true; addView(switches, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT)) } else buttons
        if (more) { setup = end; buttons.addView(pill(L("Siguiente", "Next"), true) { view.performClick() }, LinearLayout.LayoutParams(MATCH_PARENT, px(52f)).apply { topMargin = px(14f) }) }
        end.addView(last, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = px(14f) })
        if (Donate.offered(this)) end.addView(donate(), LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = px(12f) })
        val sheets = listOfNotNull(buttons, setup)
        for (o in sheets) {
            o.addOnLayoutChangeListener { _, _, t, _, _, _, _, _, _ -> if (o === shown) { view.room = t.toFloat(); view.invalidate() } }
            root.addView(o, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT, Gravity.BOTTOM))
        }
        root.addView(fast)
        root.setOnApplyWindowInsetsListener { _, insets ->
            val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
            view.top = bars.top.toFloat()
            (skip.layoutParams as FrameLayout.LayoutParams).apply { topMargin = bars.top + px(16f); rightMargin = px(8f) }
            for (o in sheets) { (o.layoutParams as FrameLayout.LayoutParams).apply { leftMargin = px(18f); rightMargin = px(18f); bottomMargin = bars.bottom + px(14f) }; o.requestLayout() }
            skip.requestLayout()
            insets
        }
        // Dura más que el apagado automático de muchos teléfonos.
        root.keepScreenOn = true
        setContentView(root)
        SystemBars.apply(this, true)
    }

    private fun px(v: Float) = (v * d).toInt()

    /** Al final y sin estorbar: se termina igual sin tocarlo, y al volver de la página la bienvenida sigue aquí. */
    private fun donate() = LinearLayout(this).apply {
        gravity = Gravity.CENTER_VERTICAL; setPadding(px(4f), 0, 0, 0)
        addView(TextView(context).apply {
            text = L("¿Te interesa ayudar a que Hwalux llegue a más personas y a más plataformas?", "Want to help Hwalux reach more people and more platforms?")
            textSize = 13f; setTextColor(0xD9FFFFFF.toInt())
        }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { rightMargin = px(12f) })
        addView(pill(L("\u2665\uFE0E Donar", "\u2665\uFE0E Donate"), false) {
            if (!Donate.open(this@TourActivity, Donate.KOFI)) Notice.show(this@TourActivity, Donate.KOFI.removePrefix("https://"))
        }.apply { textSize = 14f; setPadding(px(16f), 0, px(16f), 0) }, LinearLayout.LayoutParams(WRAP_CONTENT, px(48f)))
    }

    private val swatches = ArrayList<PaletteSwatch>()

    /** Lo esencial para empezar. Cada cambio se guarda y se ve al momento en el teléfono de muestra. */
    private fun choices(): View {
        val ui = GlassUi(this, true); val s = HomeSettings.load(this)
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(px(16f), px(12f), px(16f), px(14f))
            background = GradientDrawable().apply { cornerRadius = 28f * d; setColor(0x24FFFFFF); setStroke(px(1f), 0x38FFFFFF) }
        }
        fun part(name: String, v: View) {
            box.addView(TextView(this).apply { text = name; textSize = 13f; setTextColor(0xB3FFFFFF.toInt()); setPadding(px(4f), px(if (box.childCount == 0) 0f else 9f), 0, px(5f)) })
            box.addView(v, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        }
        part(L("Cristal", "Glass"), ui.segmented(listOf(L("Luminoso", "Luminous"), L("Espacial", "Space")), if (GlassMaterial.space) 1 else 0) { i -> HomeSettings.putInt(this, "glass_style", i); GlassMaterial.space = i == 1; view.changed() })
        val photo = Wallpaper.mode(this) != Wallpaper.MODE_LIGHT
        // Un renglón que se desliza: con tantas paletas, repartidas en el ancho los círculos se encimaban. La foto, delante, para que se vea.
        val row = LinearLayout(this)
        val cell = LinearLayout.LayoutParams(px(46f), px(42f))
        for (i in Palettes.shown) {
            val sw = PaletteSwatch(this, i, true, Color.WHITE)
            sw.contentDescription = Palettes.all[i].name; sw.chosen = !photo && i == Palettes.index(this)
            sw.setOnClickListener {
                sw.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                for (o in swatches) o.chosen = o === sw
                Palettes.setIndex(this, i); Wallpaper.setMode(this, Wallpaper.MODE_LIGHT); view.photo = null; view.pick(i)
            }
            swatches.add(sw)
            row.addView(LinearLayout(this).apply { gravity = Gravity.CENTER; addView(sw, LinearLayout.LayoutParams(px(34f), px(34f))) }, LinearLayout.LayoutParams(cell))
        }
        row.addView(LinearLayout(this).apply {
            gravity = Gravity.CENTER; contentDescription = L("Elegir una foto", "Choose a photo")
            addView(object : View(context) {
                val p = Paint(Paint.ANTI_ALIAS_FLAG)
                override fun onDraw(c: Canvas) { p.style = Paint.Style.FILL; p.color = 0x33FFFFFF; c.drawCircle(width / 2f, height / 2f, width / 2f, p); p.color = Color.WHITE; p.strokeCap = Paint.Cap.ROUND; Glyphs.draw(c, G_IMAGE, width / 2f, height / 2f, 19f * d, p) }
            }, LinearLayout.LayoutParams(px(34f), px(34f)))
            setOnClickListener { pickPhoto() }
        }, 0, LinearLayout.LayoutParams(cell))
        part(L("Fondo", "Wallpaper"), android.widget.HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false; isHorizontalFadingEdgeEnabled = true; setFadingEdgeLength(px(28f)); overScrollMode = View.OVER_SCROLL_NEVER
            addView(row)
            // Empieza con la elegida a la vista.
            post { scrollTo(cell.width * (1 + Palettes.shown.indexOf(Palettes.index(context))) - (width - cell.width) / 2, 0) }
        })
        part(L("Tono", "Theme"), ui.segmented(listOf(L("Sistema", "System"), L("Claro", "Light"), L("Oscuro", "Dark")), when (Prefs.darkMode(this)) { 0 -> 1; 1 -> 2; else -> 0 }) { i -> Prefs.setDarkMode(this, when (i) { 1 -> 0; 2 -> 1; else -> -1 }); view.night = Prefs.isDark(this); view.changed() })
        part("Apps", ui.segmented(listOf(L("Todas en el escritorio", "All on the home screen"), L("Cajón de apps", "App drawer")), if (s.drawer) 1 else 0) { i ->
            HomeSettings.putBool(this, "drawer_mode", i == 1)
            // Recién llegado: el escritorio se rehace a la medida de lo que elija, porque aún no ha colocado nada suyo.
            if (Tour.fresh(this)) HomeSettings.putBool(this, "reset_layout", true)
        })
        if (Updates.offered(this)) box.addView(ui.row(L("Avisar de versiones nuevas", "Tell me about new versions"), L("Pregunta a GitHub una vez al día", "Asks GitHub once a day"),
            ui.switchView(Updates.on(this)) { on -> Updates.set(this, on) }).apply { setPadding(px(4f), px(8f), 0, 0); minimumHeight = 0 })
        if (photo) loadPhoto {}
        return box
    }

    private fun loadPhoto(then: () -> Unit) { val app = applicationContext; Thread { val b = Wallpaper.picture(app); runOnUiThread { view.photo = b; view.changed(); then() } }.start() }

    @Suppress("DEPRECATION")
    private fun pickPhoto() = try {
        startActivityForResult(Intent.createChooser(Intent(Intent.ACTION_GET_CONTENT).setType("image/*").addCategory(Intent.CATEGORY_OPENABLE), L("Elige una foto", "Choose a photo")), 2)
    } catch (_: Throwable) { Notice.show(this, L("No hay galería disponible", "No gallery available")) }

    private fun pill(t: String, strong: Boolean, go: () -> Unit) = TextView(this).apply {
        text = t; textSize = 16.5f; gravity = Gravity.CENTER; setTextColor(if (strong) 0xFF1E1A66.toInt() else 0xE6FFFFFF.toInt())
        typeface = Typeface.create(Typeface.DEFAULT, 600, false)
        background = GradientDrawable().apply { cornerRadius = 26f * d; setColor(if (strong) 0xF2FFFFFF.toInt() else 0x1FFFFFFF); if (!strong) setStroke(1, 0x40FFFFFF) }
        isFocusable = true
        setOnClickListener { performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK); go() }
    }

    /** Cada cuadro: dónde va el teléfono de muestra y si toca el bloqueo. [alpha] 0 a 1; [t]: segundos de escena. */
    private var locked = false
    private var face = 0
    private var rolled = 0L
    private fun stage(on: Boolean, alpha: Float, scale: Float, cy: Float, t: Float) {
        // Lo que pide los 120 Hz se agota a los pocos segundos: se renueva mientras dure.
        val now = SystemClock.uptimeMillis(); if (!view.over && now - rolled > 1000L) { rolled = now; fast.roll(true) }
        if (on != locked) {
            locked = on
            if (on) { face = 0; lock.trial = FACES[0]; lock.visibility = View.VISIBLE; lock.wake(); lock.tour(0) } else { lock.rest(); lock.tour(4); lock.visibility = View.GONE }
        }
        if (!on) return
        lock.pivotX = lock.width / 2f; lock.pivotY = lock.height / 2f
        lock.scaleX = scale; lock.scaleY = scale; lock.translationY = cy - lock.height / 2f; lock.alpha = alpha
        // Primero unos cuantos relojes; luego llegan los avisos y la música.
        val n = (t / FACE_S).toInt().coerceIn(0, FACES.size - 1); if (n != face) { face = n; lock.trial = FACES[n] }
        // Un solo paso por cuadro: pidiéndolos todos cada vez, volvían a empezar sin parar y la píldora no llegaba a moverse.
        lock.tour(if (t > 6.6f) 3 else if (t > 5.4f) 2 else if (t > 4.2f) 1 else 0)
    }

    /** Los controles del paso [id], o ninguno mientras se pasa de uno a otro. [on]: se llega o se está en un paso con controles. */
    private var shown: View? = null
    private fun ended(id: Int, on: Boolean) {
        skip.animate().alpha(if (on) 0f else 1f).setDuration(220).start(); skip.isEnabled = !on
        val next = when (id) { Tour.END -> buttons; Tour.SETUP -> setup; else -> null }
        shown?.takeIf { it !== next }?.let { v -> v.animate().alpha(0f).setStartDelay(0L).setDuration(220).withEndAction { v.visibility = View.INVISIBLE }.start() }
        shown = next
        if (next != null) {
            if (next === setup) { fill(); Tour.reached(this) }
            view.room = next.top.toFloat(); next.visibility = View.VISIBLE
            next.animate().alpha(1f).setStartDelay(350L).setDuration(320).withEndAction(null).start()
        }
        fast.roll(!on); fast.rootView.findViewById<android.view.ViewGroup>(android.R.id.content)?.getChildAt(0)?.keepScreenOn = !on
    }

    /**
     * Lo que viene apagado y necesita un permiso, junto y con su porqué. Los permisos solo los puede dar la persona en los ajustes de Android:
     * aquí se explica cada uno y se abre su sitio. Al volver se rehace, con lo que ya esté dado.
     */
    private fun fill() {
        val ui = GlassUi(this, true); switches.removeAllViews()
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(px(16f), px(6f), px(16f), px(6f))
            background = GradientDrawable().apply { cornerRadius = 28f * d; setColor(0x24FFFFFF); setStroke(px(1f), 0x38FFFFFF) }
        }
        val prefs = getSharedPreferences(HomeSettings.FILE, MODE_PRIVATE)
        val service = RecentsGesture.isOn(this); val access = Badges.hasAccess(this)
        val panel = prefs.getBoolean(Shade.ON, false)
        fun state(on: Boolean) = ui.valueText(if (on) L("Activo", "On") else L("Activar", "Turn on")).apply { setTextColor(if (on) 0x99FFFFFF.toInt() else Color.WHITE); textSize = 15f }
        val rows = listOfNotNull(
            ui.row(L("Accesibilidad", "Accessibility"), L("Para el gesto, el reloj del bloqueo, la cápsula y los paneles", "For the gesture, the lock clock, the capsule and the panels"), state(service), if (service) null else ({ askService() })),
            ui.row(L("Acceso a notificaciones", "Notification access"), L("Para enseñar tus avisos y la música", "To show your notifications and music"), state(access), if (access) null else ({ askAccess() })),
            ui.row(L("Panel de avisos (en pruebas)", "Notification panel (in testing)"), if (panel && !(service && access)) L("Funcionará cuando actives los dos permisos de arriba", "It will work once you turn on both permissions above") else L("Desliza hacia abajo desde la izquierda de la cámara", "Swipe down from the left of the camera"),
                ui.switchView(panel) { on -> HomeSettings.putBool(this, Shade.ON, on); RecentsGesture.shadeChanged(this); switches.postDelayed({ if (!isDestroyed) fill() }, 320L) }),
            ui.row(L("Panel de controles", "Controls panel"), L("Desde la derecha: Wi‑Fi, linterna, brillo y música", "From the right: Wi‑Fi, torch, brightness and music"),
                // Va dentro del otro: encenderlo enciende los dos.
                ui.switchView(panel && Shade.rights(this)) { on -> HomeSettings.putBool(this, Shade.RIGHT, on); if (on) HomeSettings.putBool(this, Shade.ON, true); RecentsGesture.shadeChanged(this); switches.postDelayed({ if (!isDestroyed) fill() }, 320L) }),
        )
        for ((i, o) in rows.withIndex()) {
            if (i > 0) box.addView(View(this).apply { setBackgroundColor(0x1FFFFFFF) }, LinearLayout.LayoutParams(MATCH_PARENT, 1))
            box.addView(o.apply { setPadding(px(4f), px(9f), 0, px(9f)) })
        }
        switches.addView(box, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
    }

    private val gray get() = L("\n\nSi sale en gris: ajustes del teléfono → Aplicaciones → Hwalux Launcher → menú de arriba a la derecha → «Permitir ajustes restringidos».",
        "\n\nIf it’s grayed out: phone settings → Apps → Hwalux Launcher → menu at the top right → “Allow restricted settings”.")
    private fun askService() = GlassConfirm.show(this, true, L("Permiso de accesibilidad", "Accessibility permission"),
        L("En la pantalla que se abre, entra en Apps instaladas → Hwalux Launcher y enciéndelo.\n\nNo lee textos ni lo que escribes. Para animar las apps y desenfocar el fondo toma imágenes de la pantalla, que se quedan solo en memoria y no se envían.\n\nAlgunas apps de bancos avisan si está encendido: puedes pausarlo para ellas en Ajustes → Sistema → Permisos.",
          "On the screen that opens, go to Installed apps → Hwalux Launcher and turn it on.\n\nIt doesn’t read text or what you type. To animate apps and blur the background it takes images of the screen, which stay only in memory and are never sent.\n\nSome banking apps warn you while it’s on: you can pause it for them in Settings → System → Permissions.") + gray,
        L("Ir a Accesibilidad", "Go to Accessibility"), false) { try { RecentsGesture.openSettings(this) } catch (_: Throwable) { } }
    private fun askAccess() = GlassConfirm.show(this, true, L("Acceso a notificaciones", "Notification access"),
        L("Es distinto del permiso normal de notificaciones. Actívalo para Hwalux Launcher: sirve para enseñar tus avisos en el panel y en el bloqueo, contarlos en los iconos y saber qué música suena. Se quedan en tu teléfono.",
          "It’s different from the normal notification permission. Turn it on for Hwalux Launcher: it’s used to show your notifications in the panel and on the lock screen, count them on the icons and know what music is playing. They stay on your phone.") + gray,
        L("Activar", "Turn on"), false) { Badges.openAccess(this) }

    /** La pregunta del sistema y, si el teléfono no la ofrece, su pantalla para elegir. */
    /** Vista es terminada, saltada o cerrada con «atrás». Quien sale a los ajustes de Android a dar un permiso y no sabe volver, la encuentra otra vez. */
    override fun finish() { Tour.seen(this); super.finish() }

    private fun useAsHome() {
        // Al aceptar, Android abre ya el escritorio: que no la encuentre pendiente.
        Tour.seen(this)
        askedAt = SystemClock.uptimeMillis()
        try { @Suppress("DEPRECATION") startActivityForResult(getSystemService(RoleManager::class.java).createRequestRoleIntent(RoleManager.ROLE_HOME), 1) } catch (_: Throwable) { choose() }
    }
    private fun choose() { try { startActivity(Intent(Settings.ACTION_HOME_SETTINGS)) } catch (_: Throwable) { }; finish() }

    @Deprecated("Basta para una sola pregunta")
    override fun onActivityResult(code: Int, result: Int, data: Intent?) {
        @Suppress("DEPRECATION") super.onActivityResult(code, result, data)
        val uri = data?.data
        if (code == 2 && result == RESULT_OK && uri != null) FramingActivity.start(this, uri, 3, ask = false)
        if (code == 3 && result == RESULT_OK) { for (o in swatches) o.chosen = false; loadPhoto { } }
        if (code == 3 && result == RESULT_FIRST_USER) Notice.show(this, L("No se pudo usar esa imagen", "Couldn’t use that image"))
        if (code != 1) return
        if (Safety.isHome(this)) { startActivity(HomeActivity.open(this)); finish() }
        // Contestó sin llegar a preguntar.
        else if (SystemClock.uptimeMillis() - askedAt < 700L) choose()
    }

    override fun onResume() { super.onResume(); if (setup != null && shown === setup) { fill(); RecentsGesture.shadeChanged(this) }; view.run(true); if (!view.over) fast.roll(true); if (locked) lock.wake() }
    override fun onPause() { view.run(false); fast.roll(false); if (locked) lock.rest(); super.onPause() }

    private companion object {
        /** Los relojes que se ven y cuánto dura cada uno: solo en la presentación, no cambian el de la persona. */
        val FACES = listOf(LockLook(LockLook.TALL, 0, 0, 8, LockLook.CLEAR, LockLook.WEIGHT), LockLook(LockLook.BLOCK, 0, 4, 14, LockLook.CLEAR, LockLook.WEIGHT), LockLook(LockLook.DROPS, 0, 2, LockLook.STEPS, LockLook.CLEAR, LockLook.WEIGHT))
        const val FACE_S = 1.35f
    }
}

/** Las escenas y cuándo enseñarlas. */
object Tour {
    class Scene(val id: Int, val title: String, val text: String, val seconds: Float)
    const val HELLO = 0; const val GLASS = 1; const val WIDGETS = 2; const val STYLE = 3; const val LOCK = 4; const val END = 5; const val PANEL = 6; const val BARS = 7; const val SETUP = 8
    val ALL = listOf(
        Scene(HELLO, "Hwalux", L("Launcher inmersivo hecho con amor", "Immersive launcher made with love"), 3.4f),
        Scene(GLASS, L("Cristal que reacciona", "Glass that reacts"), L("Carpetas, dock y widgets dejan ver el fondo y siguen la luz al inclinar el teléfono", "Folders, dock and widgets let the wallpaper show through and follow the light as you tilt the phone"), 5.6f),
        Scene(PANEL, L("Avisos de cristal", "Glass notifications"), L("Bórralos y se van en un remolino; quita una app y se hace polvo. El panel se enciende al final de esta presentación", "Clear them all and they swirl away; remove an app and it turns to dust. You can turn the panel on at the end of this tour"), 7.1f),
        Scene(WIDGETS, L("Widgets vivos", "Living widgets"), L("Relojes, mapa, clima, calendario, música, batería y notas para tu escritorio", "Clocks, map, weather, calendar, music, battery and notes for your home screen"), 8f),
        Scene(LOCK, L("También en el bloqueo", "On the lock screen too"), L("Relojes de cristal, avisos y música. Mantén pulsado para cambiarlo a tu gusto. Viene apagado: se enciende en Ajustes → Bloqueo", "Glass clocks, notifications and music. Touch and hold to make it yours. It starts off: turn it on in Settings → Lock"), 8.4f),
        Scene(BARS, L("Luz y sonido", "Light and sound"), L("Brillo y volumen en barras de cristal que sueltan estrellas al subir", "Brightness and volume in glass bars that shed stars as they rise"), 4.8f),
        Scene(STYLE, L("A tu manera", "Your way"), L("Elige los colores de la luz, una foto tuya, la forma de los iconos y las transiciones", "Choose the light colors, your own photo, the icon shape and the transitions"), 5.4f),
        Scene(END, L("Hazlo tuyo", "Make it yours"), L("Podrás cambiarlo todo después en Ajustes", "You can change everything later in Settings"), 4f),
        Scene(SETUP, L("Activa lo nuevo", "Turn on what’s new"), L("Todo es opcional y se cambia después en Ajustes", "It’s all optional, and you can change it later in Settings"), 4f),
    )

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("hwalux_tour", Context.MODE_PRIVATE)
    /** Llegó a los permisos: si vuelve, sigue ahí y no desde el principio. */
    fun reached(ctx: Context) = prefs(ctx).edit().putBoolean("reached", true).apply()
    fun halfway(ctx: Context) = prefs(ctx).let { it.getBoolean("reached", false) && !it.getBoolean("seen", false) }
    fun fresh(ctx: Context) = !prefs(ctx).getBoolean("seen", false)
    fun seen(ctx: Context) = prefs(ctx).edit().putBoolean("seen", true).apply()
    /** Sin terminarla se ofrece unas pocas veces, no más: hay quien va dos veces a los ajustes de Android, una por permiso. */
    private const val TRIES = 4

    /** Solo en una instalación nueva: a quien ya usaba Hwalux no se le interrumpe al actualizar. */
    fun pending(ctx: Context): Boolean = !prefs(ctx).getBoolean("seen", false) && prefs(ctx).getInt("tries", 0) < TRIES && try {
        ctx.packageManager.getPackageInfo(ctx.packageName, 0).let { it.firstInstallTime == it.lastUpdateTime }
    } catch (_: Throwable) { false }

    fun open(act: Activity) = try { prefs(act).let { it.edit().putInt("tries", it.getInt("tries", 0) + 1).apply() }; act.startActivity(Intent(act, TourActivity::class.java)) } catch (_: Throwable) { }
}

/** Dibuja las escenas: la luz, un teléfono de muestra y el texto. */
internal class TourView(private val ctx: Context, private val scenes: List<Tour.Scene>, private val stage: (Boolean, Float, Float, Float, Float) -> Unit, private val ended: (Int, Boolean) -> Unit) : View(ctx) {
    private val d = resources.displayMetrics.density
    /** Borde de arriba libre. */
    var top = 0f
    private var at = 0
    private var t = 0f
    private var last = 0L
    private var time = 0f
    private var running = false
    private var held = false
    /** Yéndose hacia la escena [to]: segundos que lleva, o -1. */
    private var leaving = -1f
    private var to = 0
    /** En el último paso: dónde empiezan los controles, el tono elegido y la foto, si la hay. */
    var room = 0f
    var night = Prefs.isDark(ctx)
    var photo: android.graphics.Bitmap? = null
    fun changed() { if (running) invalidate() }
    fun pick(p: Int) { first = p; tint(p); changed() }
    /** En un paso con controles, que espera a la persona. */
    val over: Boolean get() = still(at)
    private fun still(i: Int) = scenes[i].id == Tour.END || scenes[i].id == Tour.SETUP

    private val lightPaint = Paint(Paint.DITHER_FLAG)
    private val soft = Array(4) { SoftBackdrop() }
    private val still = FloatArray(3)
    private val mixer = RuntimeShader("uniform shader a; uniform shader b; uniform float k; half4 main(float2 p) { return mix(a.eval(p), b.eval(p), k); }")
    private var first = Palettes.index(ctx)
    private var from = first
    private var now = first
    private var blend = 1f

    private val panes = arrayOf(CardGlass(d, false), CardGlass(d, true))
    /** Tono de lo que se está dibujando. */
    private var dark = true
    private val pane get() = panes[if (dark) 1 else 0]
    private val behindPhoto = SoftBackdrop()
    private val sharp = Paint(Paint.FILTER_BITMAP_FLAG)
    private val whole = RectF()
    private val face = ClockFace(context, d) { invalidate() }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val glyph = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }
    private fun text(size: Float, weight: Int) = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { textSize = size * d; color = Color.WHITE; typeface = Typeface.create(Typeface.DEFAULT, weight, false) }
    private val title = text(29f, 700).apply { textAlign = Paint.Align.CENTER }
    private val body = text(16f, 400)
    private var layouts: List<StaticLayout> = emptyList()
    private val box = RectF(); private val clip = Path()
    private val logo = listOf("ic_launcher_bg", "ic_launcher_fg").mapNotNull { val id = resources.getIdentifier(it, "drawable", "com.hwalux.launcher"); if (id != 0) ctx.getDrawable(id) else null }

    /** Iconos inventados: ninguno es de una app real. */
    private class Tile(val a: Int, val b: Int, val glyph: Int)
    private val tiles = listOf(
        Tile(0xFF6FB4FF.toInt(), 0xFF2E5BFF.toInt(), G_IMAGE), Tile(0xFFFFB56B.toInt(), 0xFFFF6B4A.toInt(), G_THEME), Tile(0xFF9B8CFF.toInt(), 0xFF5650FF.toInt(), G_WIDGET), Tile(0xFF7CEBC6.toInt(), 0xFF12A594.toInt(), G_CHECK),
        Tile(0xFFFF9FD6.toInt(), 0xFFD63FA8.toInt(), G_EDIT), Tile(0xFF8FA3C8.toInt(), 0xFF4A5A85.toInt(), G_SETTINGS), Tile(0xFFD77BFF.toInt(), 0xFF8A2BE2.toInt(), G_PAGES), Tile(0xFF6BE0FF.toInt(), 0xFF0A8FD6.toInt(), G_INFO),
        Tile(0xFFFFD86B.toInt(), 0xFFF09A1A.toInt(), G_FOLDER), Tile(0xFF8C9BFF.toInt(), 0xFF3A46D6.toInt(), G_PHONE), Tile(0xFF73E08A.toInt(), 0xFF1E9E54.toInt(), G_PHONE), Tile(0xFFFF8A8A.toInt(), 0xFFE0364C.toInt(), G_HOME))
    private val paints = tiles.map { Paint(Paint.ANTI_ALIAS_FLAG).apply { shader = LinearGradient(0f, -0.5f, 0f, 0.5f, it.a, it.b, Shader.TileMode.CLAMP) } }

    init { isFocusable = true; say() }
    private fun say() { contentDescription = scenes[at].title + ". " + scenes[at].text }

    fun jump(id: Int) = go(scenes.indexOfFirst { it.id == id })
    fun run(on: Boolean) { running = on; last = 0L; if (on) invalidate() }

    private fun go(next: Int) { if (leaving >= 0f || next !in scenes.indices || next == at) return; to = next; leaving = 0f; if (over) ended(-1, still(next)); /* Quieta solo se dibuja al cambiar el minuto. */ changed() }

    private fun step() {
        val n = SystemClock.uptimeMillis(); val dt = if (last == 0L) 0f else min((n - last) / 1000f, 0.05f); last = n
        // En el último paso la luz se va parando sola: en reposo no gasta nada.
        time += if (over) dt * (1f - smooth((t - 2f) / 2f)) else dt
        blend = min(1f, blend + dt / 0.7f)
        if (leaving >= 0f) {
            leaving += dt
            if (leaving >= OUT) {
                at = to; t = 0f; leaving = -1f; enter(scenes[at].id); say(); announceForAccessibility(contentDescription)
                if (scenes[at].id != Tour.STYLE) tint(first)
                if (over) ended(scenes[at].id, true)
            }
        } else if (!held) { t += dt; if (t >= scenes[at].seconds && !over) go(at + 1) }
    }

    /** Otra paleta, fundida con la anterior. */
    private fun tint(p: Int) { if (p == now) return; from = now; now = p; blend = 0f }

    private fun smooth(x: Float): Float { val v = x.coerceIn(0f, 1f); return v * v * (3f - 2f * v) }
    /** Aparece en el segundo [s], con muelle. */
    private fun pop(s: Float, response: Float = 0.55f, damping: Float = 0.8f) = if (t <= s) 0f else Motion.spring(t - s, response, damping)

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) {
        val wide = w - (64f * d).toInt()
        layouts = scenes.map { StaticLayout.Builder.obtain(it.text, 0, it.text.length, body, max(1, wide)).setAlignment(Layout.Alignment.ALIGN_CENTER).setLineSpacing(0f, 1.2f).build() }
        if (w > 0 && h > 0) prepare(w, h)
    }

    override fun onDraw(c: Canvas) {
        val w = width; val h = height
        if (w == 0 || h == 0) return
        step()
        val s = scenes[at]
        // Como si alguien inclinara el teléfono despacio.
        val tx = 0.75f * sin(time * 0.9f); val ty = 0.45f * sin(time * 0.63f + 1f)
        if (s.id == Tour.STYLE && leaving < 0f) { val i = (t / 1.05f).toInt(); tint(CHOICES[i % CHOICES.size]) }
        light(c, w, h, tx, ty)

        val seen = if (leaving >= 0f) 1f - smooth(leaving / OUT) else smooth(t / 0.45f)
        // En el último paso el teléfono ocupa lo que dejan los controles.
        // El título se apoya donde quepa todo su texto encima de ellos: con dos líneas, o con la letra grande, se metía debajo.
        val stand = if (over && room > 0f) room - layouts[at].height - 24f * d else h * 0.752f
        val low = if (over && room > 0f) stand - title.textSize - 14f * d else 0f; val high = top + 34f * d
        val full = if (over && low > high) (low - high) / h else PHONE
        val scale = full * (if (leaving >= 0f) 1f - 0.05f * (1f - seen) else 0.93f + 0.07f * min(1.04f, Motion.spring(t, 0.6f, 0.85f)))
        val cy = if (over && low > high) (low + high) / 2f else h * CENTER
        stage(s.id == Tour.LOCK, seen, scale, cy, t)
        if (s.id == Tour.HELLO) hello(c, w, h, seen) else if (s.id != Tour.LOCK || t == 0f) phone(c, w, h, cy, scale, seen, tx, ty, s.id)
        if (s.id == Tour.LOCK) rim(c, w, h, cy, scale, seen)

        // Texto, que llega un poco después.
        val say = if (leaving >= 0f) seen else smooth((t - 0.15f) / 0.5f)
        val y = stand + (1f - say) * 14f * d
        title.alpha = (255 * say).toInt(); c.drawText(s.title, w / 2f, y, title)
        body.alpha = (205 * say).toInt()
        c.save(); c.translate(32f * d, y + (if (over) 8f else 14f) * d); layouts[at].draw(c); c.restore()
        marks(c, w)

        if (!running) return
        if (over && t > 4f && leaving < 0f && blend >= 1f) { last = 0L; postInvalidateDelayed(LightClock.toNextMinute()) } else postInvalidateOnAnimation()
    }

    /** La luz ya mezclada, a pocos puntos y ampliada: es tan suave que no se nota y deja la pantalla a 120 Hz. */
    private fun light(c: Canvas, w: Int, h: Int, tx: Float, ty: Float) { lightPaint.shader = behind(w, h, tx, ty); c.drawPaint(lightPaint) }

    private fun behind(w: Int, h: Int, tx: Float, ty: Float): Shader {
        val set = if (dark) 0 else 2 // Cada tono guarda la suya: en el último paso se ven los dos a la vez.
        val b = soft[set + 1].light(w, h, time, tx, ty, 0f, now, dark, still)
        mixer.setInputShader("a", if (blend < 1f) soft[set].light(w, h, time, tx, ty, 0f, from, dark, still) else b)
        mixer.setInputShader("b", b); mixer.setFloatUniform("k", smooth(blend))
        return mixer
    }

    /** Cuánto falta: una raya por escena. */
    private fun marks(c: Canvas, w: Int) {
        val side = 20f * d; val gap = 5f * d; val y = top + 8f * d; val one = (w - 2f * side - gap * (scenes.size - 1)) / scenes.size
        for (i in scenes.indices) {
            val x = side + i * (one + gap)
            fill.color = 0x40FFFFFF; c.drawRoundRect(x, y, x + one, y + 3f * d, 1.5f * d, 1.5f * d, fill)
            val k = if (i < at) 1f else if (i > at) 0f else if (over) 1f else (t / scenes[i].seconds).coerceIn(0f, 1f)
            if (k > 0f) { fill.color = 0xE6FFFFFF.toInt(); c.drawRoundRect(x, y, x + max(3f * d, one * k), y + 3f * d, 1.5f * d, 1.5f * d, fill) }
        }
    }

    private fun hello(c: Canvas, w: Int, h: Int, seen: Float) {
        val k = pop(0.1f, 0.75f, 0.7f); val size = 132f * d * (0.7f + 0.3f * k); val x = w / 2f; val y = h * 0.42f
        box.set(x - size / 2f, y - size / 2f, x + size / 2f, y + size / 2f)
        fill.color = Color.BLACK; fill.alpha = (70 * seen).toInt(); fill.setShadowLayer(40f * d, 0f, 14f * d, Color.argb((150 * seen).toInt(), 12, 8, 60))
        c.drawRoundRect(box, size * 0.25f, size * 0.25f, fill); fill.clearShadowLayer(); fill.alpha = 255
        val layer = c.saveLayerAlpha(box, (255 * seen).toInt())
        clip.reset(); clip.addRoundRect(box, size * 0.25f, size * 0.25f, Path.Direction.CW); c.clipPath(clip)
        val m = size / 4f
        for (l in logo) { l.setBounds((box.left - m).toInt(), (box.top - m).toInt(), (box.right + m).toInt(), (box.bottom + m).toInt()); l.draw(c) }
        c.restoreToCount(layer)
    }

    private fun rim(c: Canvas, w: Int, h: Int, cy: Float, scale: Float, seen: Float) {
        box.set(w / 2f - w * scale / 2f, cy - h * scale / 2f, w / 2f + w * scale / 2f, cy + h * scale / 2f); box.inset(-3f * d, -3f * d)
        line.strokeWidth = 2f * d; line.color = Color.argb((90 * seen).toInt(), 255, 255, 255); c.drawRoundRect(box, ROUND * d * scale + 3f * d, ROUND * d * scale + 3f * d, line)
    }

    /** Un teléfono de muestra. Dentro se dibuja a tamaño real y se encoge: el cristal es el mismo que en el escritorio. */
    private fun phone(c: Canvas, w: Int, h: Int, cy: Float, scale: Float, seen: Float, tx: Float, ty: Float, id: Int) {
        rim(c, w, h, cy, scale, seen)
        box.set(0f, 0f, w.toFloat(), h.toFloat())
        c.save(); c.translate(w / 2f - w * scale / 2f, cy - h * scale / 2f); c.scale(scale, scale)
        clip.reset(); clip.addRoundRect(box, ROUND * d, ROUND * d, Path.Direction.CW); c.clipPath(clip)
        val layer = if (seen < 0.999f) c.saveLayerAlpha(0f, 0f, w.toFloat(), h.toFloat(), (255 * seen).toInt()) else c.save()
        val mine = id == Tour.END || id == Tour.SETUP
        dark = !mine || night
        val own = if (mine) photo else null
        val back = if (own != null) {
            val k = max(w / own.width.toFloat(), h / own.height.toFloat()); val pw = own.width * k; val ph = own.height * k
            whole.set((w - pw) / 2f, (h - ph) / 2f, (w + pw) / 2f, (h + ph) / 2f); c.drawBitmap(own, null, whole, sharp)
            behindPhoto.photo(own, whole, 18f * d, dark)
        } else { light(c, w, h, tx, ty); behind(w, h, tx, ty) }
        when (id) { Tour.WIDGETS -> widgets(c, w, h, back, tx, ty); Tour.PANEL -> { desktop(c, w, h, back, tx, ty, id); panel(c, w, h, back, tx, ty) }; Tour.BARS -> { desktop(c, w, h, back, tx, ty, id); bars(c, w, h, back) }; else -> desktop(c, w, h, back, tx, ty, id) }
        c.restoreToCount(layer); c.restore()
        dark = true
    }

    private fun tile(c: Canvas, i: Int, x: Float, y: Float, s: Float, round: Float, alpha: Float) {
        if (s <= 1f || alpha <= 0f) return
        val n = i % tiles.size; val p = paints[n]; p.alpha = (255 * alpha.coerceIn(0f, 1f)).toInt()
        c.save(); c.translate(x, y); c.scale(s, s); c.drawRoundRect(-0.5f, -0.5f, 0.5f, 0.5f, round, round, p); c.restore()
        glyph.alpha = (235 * alpha.coerceIn(0f, 1f)).toInt(); Glyphs.draw(c, tiles[n].glyph, x, y, s * 0.50f, glyph)
    }

    /** Iconos que llegan de lejos, el dock y una carpeta que se abre; en «A tu manera», colores y formas. */
    private fun desktop(c: Canvas, w: Int, h: Int, back: Shader, tx: Float, ty: Float, id: Int) {
        val glass = id == Tour.GLASS; val style = id == Tour.STYLE
        val icon = 60f * d; val cw = (w - 36f * d) / 4f; val rh = 104f * d; val y0 = h * 0.375f
        val open = if (glass) (pop(1.9f, 0.5f, 0.84f) - pop(4.3f, 0.42f, 1f)).coerceIn(0f, 1.1f) else 0f
        val round = if (style) shapeNow() else 0.28f
        val dim = 1f - 0.75f * open.coerceIn(0f, 1f)
        fun arrive(i: Int) = if (glass) pop(0.15f + 0.05f * i) else 1f

        val k0 = arrive(0)
        box.set(16f * d, h * 0.085f, w - 16f * d, h * 0.30f)
        c.saveLayerAlpha(0f, 0f, w.toFloat(), h * 0.34f, (255 * (k0 * dim).coerceIn(0f, 1f)).toInt()); face.draw(c, box, back, 0f, 0f, tx, ty, dark, false, SKY); c.restore()

        for (i in 0 until 12) {
            if (i == FOLDER || i == CRUMB && id == Tour.PANEL && crumb != null) continue
            val k = arrive(i / 4 + i % 4); val x = 18f * d + cw * (i % 4 + 0.5f); val y = y0 + rh * (i / 4) + (1f - k) * 40f * d
            tile(c, i, x, y, icon * (0.6f + 0.4f * k), round, k * dim)
        }
        // Dock.
        val kd = arrive(5); val dy = h - 78f * d + (1f - kd) * 60f * d
        box.set(16f * d, dy - 46f * d, w - 16f * d, dy + 46f * d)
        if (kd > 0f) pane.draw(c, box, 30f * d, back, (kd * dim).coerceIn(0f, 1f), tx, ty)
        for (i in 0 until 4) tile(c, 9 + i * 5, 30f * d + (w - 60f * d) * (i + 0.5f) / 4f, dy, icon, round, kd * dim)

        // La carpeta: de su celda al centro.
        val kf = arrive(FOLDER / 4 + FOLDER % 4)
        if (kf > 0f) {
            val fx = 18f * d + cw * (FOLDER % 4 + 0.5f); val fy = y0 + rh * (FOLDER / 4) + (1f - kf) * 40f * d
            val side = icon * 1.12f * (0.6f + 0.4f * kf); val size = side + (w * 0.80f - side) * open
            val x = fx + (w / 2f - fx) * open; val y = fy + (h * 0.47f - fy) * open
            box.set(x - size / 2f, y - size / 2f, x + size / 2f, y + size / 2f)
            pane.draw(c, box, size * (0.28f - 0.14f * open.coerceIn(0f, 1f)), back, kf.coerceIn(0f, 1f), tx, ty)
            for (i in 0 until 9) {
                val step = size * 0.285f
                tile(c, i + 2, x + (i % 3 - 1) * step, y + (i / 3 - 1) * step, size * (0.22f - 0.015f * open), round, kf)
            }
        }

        if (style) {
            val k = pop(0.3f, 0.6f, 0.85f); val cy = h * 0.735f + (1f - k) * 60f * d
            box.set(24f * d, cy - 40f * d, w - 24f * d, cy + 40f * d)
            pane.draw(c, box, 40f * d, back, k.coerceIn(0f, 1f), tx, ty)
            val gap = (w - 48f * d) / CHOICES.size
            for (i in CHOICES.indices) {
                val col = Palettes.all[CHOICES[i]].c; val x = 24f * d + gap * (i + 0.5f); val on = CHOICES[i] == now
                fun tone(v: FloatArray) = Color.argb((255 * k.coerceIn(0f, 1f)).toInt(), (v[0] * 255).toInt(), (v[1] * 255).toInt(), (v[2] * 255).toInt())
                val r = (if (on) 17f + 4f * smooth(blend) else 17f) * d
                fill.shader = LinearGradient(x - r, cy - r, x + r, cy + r, tone(col[0]), tone(col[1]), Shader.TileMode.CLAMP); fill.alpha = 255
                c.drawCircle(x, cy, r, fill); fill.shader = null
                if (on) { line.strokeWidth = 2.5f * d; line.color = Color.WHITE; line.alpha = (255 * smooth(blend) * k.coerceIn(0f, 1f)).toInt(); c.drawCircle(x, cy, r + 5f * d, line) }
            }
        }
    }

    // ---- El panel y las barras: también los de verdad. ----
    private fun enter(id: Int) {
        if (id == Tour.PANEL) { deck.reset(); alerts = notices; wiped = false; crumb = null }
        if (id == Tour.BARS) levels.fresh()
    }
    private var alerts: List<LockAlert> = emptyList()
    private var wiped = false
    private val deck = NoticeCards(d, true, { gone -> alerts = LockNotices.without(alerts, gone) }, true) { changed() }
    private var crumb: Dissolve? = null
    private val veil = Paint(Paint.DITHER_FLAG)
    private val hour = text(27f, 400)
    private val clock by lazy { java.text.SimpleDateFormat(Lang.hours(ctx) + ":mm", java.util.Locale.getDefault()).format(java.util.Date()) }

    private fun shot(i: Int): Bitmap { val s = (60f * d).toInt(); val b = Bitmap.createBitmap(s, s, Bitmap.Config.ARGB_8888); tile(Canvas(b), i, s / 2f, s / 2f, s.toFloat(), 0.28f, 1f); return b }
    /** Inventados: ni apps ni personas reales. */
    private val notices by lazy {
        val now = System.currentTimeMillis()
        fun one(i: Int, app: String, text: String, ago: Int, vararg more: String): LockAlert {
            val icon = android.graphics.drawable.BitmapDrawable(resources, shot(i))
            val parts = if (more.isEmpty()) emptyList() else (listOf(text) + more).mapIndexed { n, s -> LockAlert("$app/$n", "", app, icon, app, s, now - (ago + n) * 60_000L, 1, null, null, listOf("$n")) }
            return LockAlert(app, "", app, icon, app, text, now - ago * 60_000L, 1 + more.size, null, null, listOf(app), parts)
        }
        listOf(one(4, L("Mensajes", "Messages"), L("¿Vienes esta noche?", "Are you coming tonight?"), 0, L("Llevo el postre", "I’ll bring dessert"), L("¡Nos vemos allí!", "See you there!")),
            one(0, L("Fotos", "Photos"), L("Tu viaje a la playa ya tiene álbum", "Your beach trip now has an album"), 8),
            one(3, L("Tareas", "Tasks"), L("Regar las plantas", "Water the plants"), 24),
            one(8, L("Archivos", "Files"), L("Descarga terminada", "Download complete"), 51),
            one(7, L("Noticias", "News"), L("Esta noche habrá lluvia de estrellas", "There’s a meteor shower tonight"), 93))
    }

    /** Un dedo de luz que enseña el gesto. */
    private fun finger(c: Canvas, x: Float, y: Float, a: Float, press: Float) {
        if (a <= 0f) return
        val r = (30f - 7f * press) * d
        fill.color = Color.WHITE; fill.alpha = (70 * a).toInt(); c.drawCircle(x, y, r, fill)
        line.color = Color.WHITE; line.alpha = (190 * a).toInt(); line.strokeWidth = 2f * d; c.drawCircle(x, y, r, line)
    }

    /** Baja con el dedo, se borra entero en un remolino y, ya en el escritorio, una app se hace polvo. */
    private fun panel(c: Canvas, w: Int, h: Int, back: Shader, tx: Float, ty: Float) {
        val pull = smooth((t - 0.55f) / 0.7f); val amt = (pull - smooth((t - 4.2f) / 0.45f)).coerceIn(0f, 1f)
        if (amt > 0f) {
            val shown = smooth(amt / 0.55f)
            veil.shader = back; veil.alpha = (255 * shown).toInt(); c.drawPaint(veil)
            c.drawColor((54 * shown).toInt() shl 24)
            c.save(); c.translate(0f, (amt - 1f) * 90f * d)
            val layer = c.saveLayerAlpha(0f, 0f, w.toFloat(), h + 100f * d, (255 * ((amt - 0.3f) / 0.5f).coerceIn(0f, 1f)).toInt())
            c.drawText(clock, 30f * d, 66f * d, hour)
            val y = 84f * d
            if (alerts.isNotEmpty()) deck.top(c, alerts, w, y + 16f * d, 1f, back, tx, ty)
            deck.draw(c, alerts, w, y + 42f * d, h - 40f * d, h - 40f * d, 1f, back, tx, ty, true, 1f, -h.toFloat())
            c.restoreToCount(layer); c.restore()
            if (!wiped && t > 2.75f && alerts.isNotEmpty()) { wiped = true; post { deck.wipeAll(alerts) } }
        }
        if (t < 1.7f) finger(c, w * 0.32f, 20f * d + h * 0.52f * pull, smooth((t - 0.2f) / 0.25f) - smooth((t - 1.3f) / 0.3f), 1f)
        if (!wiped || t < 3.0f) { val s = deck.wipeSpot; if (!s.isEmpty) finger(c, s.centerX(), s.centerY(), smooth((t - 2.25f) / 0.25f) - smooth((t - 2.75f) / 0.2f), smooth((t - 2.5f) / 0.2f)) }

        val icon = 60f * d; val x = 18f * d + (w - 36f * d) / 4f * (CRUMB % 4 + 0.5f); val y = h * 0.375f + 104f * d * (CRUMB / 4)
        if (crumb == null && t > 5.15f) crumb = Dissolve(shot(CRUMB), RectF(x - icon / 2f, y - icon / 2f, x + icon / 2f, y + icon / 2f), true, null, true, d, 1f, 1.5f)
        crumb?.let { val p = it.progress(SystemClock.uptimeMillis(), false); if (p < 1f) it.draw(c, p, 0f) }
    }

    private val levels by lazy { Levels(ctx, d, true, false, { }) { changed() } }
    /** El brillo aclara la pantalla mientras sube; después, el volumen. */
    private fun bars(c: Canvas, w: Int, h: Int, back: Shader) {
        val k = pop(0.2f, 0.5f, 0.82f); val a = k.coerceIn(0f, 1f); if (a <= 0f) return
        val bright = 0.20f + 0.70f * smooth((t - 0.85f) / 1.3f); val loud = 0.18f + 0.66f * smooth((t - 2.65f) / 1.2f)
        c.drawColor((165 * (1f - bright) * a).toInt() shl 24)
        levels.play(bright, loud, t < 2.45f)
        c.save(); c.scale(1.7f, 1.7f, w / 2f, h * 0.47f)
        levels.draw(c, w, h * 0.47f + Levels.HIGH / 2f * d + (1f - k) * 50f * d, back, a, 0f, null)
        c.restore()
    }

    /** Las esquinas de los iconos pasan por varias formas. */
    private fun shapeNow(): Float {
        val shapes = floatArrayOf(0.28f, 0.5f, 0.18f, 0.40f, 0.28f); val p = (t / 1.05f).coerceAtMost(shapes.size - 1f); val i = p.toInt().coerceAtMost(shapes.size - 2)
        return shapes[i] + (shapes[i + 1] - shapes[i]) * smooth((p - i - 0.55f) / 0.45f)
    }

    // ---- Los widgets: son los de verdad, con datos inventados, ya en imagen para que la escena no pierda cuadros. ----
    private class Shots(val sky: List<Bitmap>, val calendar: List<Bitmap>, val music: List<Bitmap>, val battery: List<Bitmap>, val notes: List<Bitmap>)
    @Volatile private var shots: Shots? = null
    private var side = 0f; private var half = 0f

    /** Se preparan durante el saludo, en otro hilo. */
    private fun prepare(w: Int, h: Int) {
        // Cinco sitios, en tres filas y bajo el reloj, también en pantallas anchas o cortas.
        half = min((w - 36f * d - GAP * d) / 2f, (h * 0.66f - 2f * GAP * d) / 3f); side = (w - 2f * half - GAP * d) / 2f
        val one = half.toInt(); val two = (2f * half + GAP * d).toInt(); if (one <= 0) return
        val ctx = context; val round = CORNER * d
        Thread({
            try {
                fun sky(symbol: String, sun: Float, now: Int, hi: Int, lo: Int, next: List<Pair<String, Int>>): Bitmap? {
                    val at = System.currentTimeMillis()
                    val v = WeatherView(ctx); v.fixedSun = sun
                    v.show(Weather.Outlook(Weather.Now(now, symbol), hi, lo, next.mapIndexed { i, n -> Weather.Hour(at + (i + 1) * 3_600_000L, n.second, n.first) }), L("Tu ciudad", "Your city"), "")
                    return LiveView.shot(v, two, one, SHOT, round)
                }
                val list = Notes.sample(); val first = list[0]
                val ticked = first.with(text = first.text.replaceFirst(Notes.OPEN, Notes.DONE))
                val skies = listOf(
                    sky("fair_day", 50f, 24, 27, 15, listOf("fair_day" to 25, "clearsky_day" to 26, "clearsky_day" to 27, "partlycloudy_day" to 25, "fair_day" to 22, "clearsky_night" to 19)),
                    sky("heavyrain", 30f, 16, 18, 12, listOf("rain" to 16, "rain" to 15, "cloudy" to 15, "cloudy" to 14, "partlycloudy_night" to 13, "clearsky_night" to 12)),
                    sky("clearsky_night", -30f, 13, 21, 11, listOf("clearsky_night" to 13, "clearsky_night" to 12, "clearsky_night" to 12, "clearsky_night" to 11, "fair_night" to 11, "fair_day" to 13))).map { it ?: return@Thread }
                fun small(v: LiveView): Bitmap? = LiveView.shot(v, one, one, SHOT, round)
                val hour = java.time.ZonedDateTime.now().withHour(10).withMinute(9)
                shots = Shots(skies,
                    listOf(small(CalendarView(ctx).also { it.sample() }) ?: return@Thread, small(DialView(ctx).also { it.fixed = hour }) ?: return@Thread),
                    listOf(small(MusicView(ctx).also { it.sample(LockMusic.sample(ctx, L("Tu canción", "Your song"), L("De cualquier app", "From any app"))) }) ?: return@Thread, small(MapView(ctx).also { it.sample() }) ?: return@Thread),
                    listOf(small(BatteryView(ctx).also { it.sample(Battery.Now(72, false, false, 29, 50_400_000L, 5f, 0f, L("Quedan unas 14 h", "About 14 h left"))) }) ?: return@Thread, small(DigitsView(ctx).also { it.fixed = hour }) ?: return@Thread),
                    listOf(list, listOf(ticked) + list.drop(1)).map { l -> small(NotesView(ctx).also { it.sample(l) }) ?: return@Thread })
            } catch (t: Throwable) { android.util.Log.e("Hwalux", "Widgets de la bienvenida", t) }
        }, "hwalux-tour").start()
    }

    private val shotPaint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
    /** Llegan de abajo, uno tras otro; el cielo cambia de tiempo, una casilla se marca sola y tres sitios enseñan otro widget. */
    private fun widgets(c: Canvas, w: Int, h: Int, back: Shader, tx: Float, ty: Float) {
        val top = (h - 3f * half - 2f * GAP * d + 130f * d) / 2f - 134f * d; val a = pop(0.05f)
        c.saveLayerAlpha(0f, 0f, w.toFloat(), top + 134f * d, (255 * a.coerceIn(0f, 1f)).toInt())
        box.set(side, top + (1f - a) * 40f * d, w - side, top + 122f * d + (1f - a) * 40f * d); face.draw(c, box, back, 0f, 0f, tx, ty, true, false, null); c.restore()
        val s = shots ?: return
        val gap = GAP * d; val row = half + gap; val y0 = (h - 3f * half - 2f * gap + 130f * d) / 2f; val x2 = side + row
        fun card(at: Float, x: Float, y: Float, cw: Float, pics: List<Bitmap>, show: Float) {
            val k = pop(at); if (k <= 0f) return
            val z = 0.85f + 0.15f * k; val i = show.toInt().coerceIn(0, pics.size - 1); val q = show - i
            c.save(); c.translate(0f, (1f - k) * 50f * d); c.scale(z, z, x + cw / 2f, y + half / 2f)
            box.set(x, y, x + cw, y + half)
            shotPaint.alpha = (255 * k.coerceIn(0f, 1f)).toInt(); c.drawBitmap(pics[i], null, box, shotPaint)
            if (q > 0f && i + 1 < pics.size) { shotPaint.alpha = (255 * q).toInt(); c.drawBitmap(pics[i + 1], null, box, shotPaint) }
            c.restore()
        }
        card(0.15f, side, y0, 2f * half + gap, s.sky, smooth((t - 2.2f) / 0.7f) + smooth((t - 4.0f) / 0.7f))
        card(0.35f, side, y0 + row, half, s.calendar, smooth((t - 4.5f) / 0.5f))
        card(0.50f, x2, y0 + row, half, s.music, smooth((t - 4.8f) / 0.5f))
        card(0.65f, side, y0 + 2f * row, half, s.battery, smooth((t - 5.1f) / 0.5f))
        card(0.80f, x2, y0 + 2f * row, half, s.notes, smooth((t - 3.3f) / 0.22f))
    }

    private var downX = 0f; private var downY = 0f; private var downAt = 0L
    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> { downX = e.x; downY = e.y; downAt = SystemClock.uptimeMillis(); held = true }
            MotionEvent.ACTION_CANCEL -> held = false
            MotionEvent.ACTION_UP -> {
                held = false
                val dx = e.x - downX
                if (abs(dx) > 48f * d && abs(dx) > abs(e.y - downY)) go(at + if (dx < 0f) 1 else -1)
                else if (SystemClock.uptimeMillis() - downAt < 350L && abs(dx) < 16f * d) { if (e.x < width * 0.3f) go(at - 1) else performClick() }
            }
        }
        return true
    }
    override fun performClick(): Boolean { super.performClick(); go(at + 1); return true }

    companion object {
        /** Tamaño del teléfono de muestra, su centro y sus esquinas, en dp antes de encoger. */
        private const val PHONE = 0.575f
        private const val CENTER = 0.40f
        const val ROUND = 48f
        private const val OUT = 0.30f
        private const val FOLDER = 5
        /** La app que se hace polvo en la escena de los avisos. */
        private const val CRUMB = 6
        private val CHOICES = intArrayOf(0, 8, 2, 3, 5)
        private val SKY: Weather.Now? = null
        /** En dp: lo que separa los widgets, sus esquinas y a qué tamaño se guardan, algo más que el del teléfono de muestra. */
        private const val GAP = 14f
        private const val CORNER = 28f
        private const val SHOT = 0.62f
    }
}
