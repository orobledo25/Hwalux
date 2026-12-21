package com.hwalux.launcher

import android.app.Activity
import android.app.WallpaperManager
import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Intent
import android.graphics.ImageDecoder
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.provider.MediaStore
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import kotlin.math.roundToInt

class MainActivity : Activity() {

    private lateinit var tilt: TiltSensor
    private lateinit var scene: GlassSceneView
    private lateinit var panel: LinearLayout
    private lateinit var darkButton: Button

    private val d get() = resources.displayMetrics.density

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.setDecorFitsSystemWindows(false)

        tilt = TiltSensor(this)
        scene = GlassSceneView(this, tilt)
        scene.dark = Prefs.isDark(this)

        val root = FrameLayout(this)
        root.addView(scene, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))

        val toggle = Button(this).apply {
            text = L("Ajustes", "Settings")
            setOnClickListener {
                panel.visibility = if (panel.visibility == View.VISIBLE) View.GONE else View.VISIBLE
            }
        }
        root.addView(toggle, FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.TOP or Gravity.END).apply {
            topMargin = (44 * d).roundToInt(); rightMargin = (12 * d).roundToInt()
        })

        panel = buildPanel()
        root.addView(panel, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT, Gravity.BOTTOM).apply {
            leftMargin = (10 * d).roundToInt(); rightMargin = (10 * d).roundToInt(); bottomMargin = (10 * d).roundToInt()
        })

        root.setOnApplyWindowInsetsListener { v, insets ->
            val bars = insets.getInsets(android.view.WindowInsets.Type.systemBars())
            (panel.layoutParams as FrameLayout.LayoutParams).bottomMargin = bars.bottom + (10 * d).roundToInt()
            (toggle.layoutParams as FrameLayout.LayoutParams).topMargin = bars.top + (8 * d).roundToInt()
            panel.requestLayout(); toggle.requestLayout()
            insets
        }

        setContentView(root)

        if (Safety.isSafeMode(this)) {
            Notice.show(this, L("Home en modo seguro. Último error: ${Safety.lastError(this)}", "Home in safe mode. Last error: ${Safety.lastError(this)}"), true)
        }
    }

    private fun buildPanel(): LinearLayout {
        val p = LinearLayout(this)
        p.orientation = LinearLayout.VERTICAL
        val pad = (14 * d).roundToInt()
        p.setPadding(pad, pad, pad, pad)
        p.background = GradientDrawable().apply {
            cornerRadius = 26 * d
            setColor(0xE6121626.toInt())
        }
        p.visibility = View.GONE

        p.addView(slider(L("Desenfoque", "Blur"), 0, 40, scene.blurDp.roundToInt()) { scene.blurDp = it.toFloat() })
        p.addView(slider(L("Refracción", "Refraction"), -40, 40, scene.refractDp.roundToInt()) { scene.refractDp = it.toFloat() })
        p.addView(slider(L("Tinte", "Tint"), 0, 60, (scene.tint * 100).roundToInt()) { scene.tint = it / 100f })
        p.addView(slider(L("Aberración", "Aberration"), 0, 40, (scene.chroma * 100).roundToInt()) { scene.chroma = it / 100f })

        val row1 = LinearLayout(this)
        darkButton = button(darkLabel()) {
            val next = !scene.dark
            scene.dark = next
            Prefs.setDarkMode(this, if (next) 1 else 0)
            darkButton.text = darkLabel()
        }
        row1.addView(darkButton, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        row1.addView(button(L("Foto", "Photo")) { pickPhoto() }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        row1.addView(button(L("Luz", "Light")) { scene.photo = null }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        row1.addView(button("Reset") { scene.resetLayout() }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        p.addView(row1)

        p.addView(button(L("Usar Luz inmersiva como fondo de pantalla", "Use Immersive light as wallpaper")) { setLiveWallpaper() },
            LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))

        val row2 = LinearLayout(this)
        row2.addView(button(L("Probar Hwalux Launcher", "Try Hwalux Launcher")) {
            Safety.clearSafeMode(this)
            startActivity(Intent(this, HomeActivity::class.java))
        }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        row2.addView(button(L("Launcher predeterminado", "Default launcher")) {
            try { startActivity(Intent(android.provider.Settings.ACTION_HOME_SETTINGS)) }
            catch (_: ActivityNotFoundException) { Notice.show(this, L("No disponible", "Not available")) }
        }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        p.addView(row2)
        return p
    }

    private fun darkLabel() = if (scene.dark) L("Claro", "Light") else L("Oscuro", "Dark")

    private fun slider(label: String, minV: Int, maxV: Int, value: Int, onChange: (Int) -> Unit): LinearLayout {
        val row = LinearLayout(this)
        row.orientation = LinearLayout.HORIZONTAL
        row.gravity = Gravity.CENTER_VERTICAL
        val tv = TextView(this).apply {
            setTextColor(0xFFFFFFFF.toInt()); textSize = 13f
            text = "$label  $value"
        }
        row.addView(tv, LinearLayout.LayoutParams((118 * d).roundToInt(), WRAP_CONTENT))
        val sb = SeekBar(this).apply {
            min = minV; max = maxV; progress = value
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar, v: Int, fromUser: Boolean) {
                    tv.text = "$label  $v"; onChange(v)
                }
                override fun onStartTrackingTouch(s: SeekBar) = Unit
                override fun onStopTrackingTouch(s: SeekBar) = Unit
            })
        }
        row.addView(sb, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        return row
    }

    private fun button(label: String, onClick: () -> Unit) = Button(this).apply {
        text = label; isAllCaps = false; textSize = 13f
        setOnClickListener { onClick() }
    }

    private fun pickPhoto() {
        try {
            startActivityForResult(Intent(MediaStore.ACTION_PICK_IMAGES).setType("image/*"), REQ_PHOTO)
        } catch (_: ActivityNotFoundException) {
            startActivityForResult(Intent(Intent.ACTION_GET_CONTENT).setType("image/*"), REQ_PHOTO)
        }
    }

    @Deprecated("Activity sin AndroidX")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        val uri = data?.data
        if (requestCode != REQ_PHOTO || resultCode != RESULT_OK || uri == null) return
        try {
            val target = maxOf(scene.width, scene.height, 1)
            val src = ImageDecoder.createSource(contentResolver, uri)
            scene.photo = ImageDecoder.decodeBitmap(src) { decoder, info, _ ->
                val longest = maxOf(info.size.width, info.size.height)
                if (longest > target) {
                    val s = target.toFloat() / longest
                    decoder.setTargetSize((info.size.width * s).roundToInt(), (info.size.height * s).roundToInt())
                }
            }
        } catch (t: Throwable) {
            Notice.show(this, L("No se pudo abrir la imagen: ${t.message}", "Couldn’t open the image: ${t.message}"), true)
        }
    }

    private fun setLiveWallpaper() {
        val component = ComponentName(this, LightWallpaperService::class.java)
        val direct = Intent(WallpaperManager.ACTION_CHANGE_LIVE_WALLPAPER)
            .putExtra(WallpaperManager.EXTRA_LIVE_WALLPAPER_COMPONENT, component)
        try {
            startActivity(direct)
        } catch (_: ActivityNotFoundException) {
            try {
                startActivity(Intent(WallpaperManager.ACTION_LIVE_WALLPAPER_CHOOSER))
            } catch (_: ActivityNotFoundException) {
                Notice.show(this, L("El teléfono no ofrece el selector de fondos animados", "The phone doesn’t offer the live wallpaper picker"), true)
            }
        }
    }

    override fun onResume() {
        super.onResume()
        tilt.start()
    }

    override fun onPause() {
        tilt.stop()
        super.onPause()
    }

    companion object {
        private const val REQ_PHOTO = 7
    }
}
