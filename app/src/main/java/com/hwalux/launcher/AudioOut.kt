package com.hwalux.launcher

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import java.util.concurrent.Executors

/**
 * Por dónde suena la música: el teléfono, unos auriculares, un altavoz… Android lo dice sin ningún permiso. El nombre del aparato solo se
 * mira aquí para elegir el dibujo: Bluetooth no distingue unos auriculares de botón de un altavoz. No se guarda ni sale del teléfono.
 */
internal object AudioOut {
    enum class Kind { PHONE, BUDS, HEADSET, SPEAKER, SCREEN }

    @Volatile var kind = Kind.PHONE
        private set
    private val main = Handler(Looper.getMainLooper())
    private val work = Executors.newSingleThreadExecutor()
    private val heard = LinkedHashSet<() -> Unit>()
    private var on = false

    /** Avisa a [f], en el hilo principal, cada vez que cambia. Preguntarlo puede tardar: siempre fuera del hilo que dibuja. */
    fun watch(ctx: Context, f: () -> Unit) { heard.add(f); begin(ctx) }
    fun leave(f: () -> Unit) { heard.remove(f) }

    fun begin(ctx: Context) {
        val app = ctx.applicationContext
        if (!on) {
            on = true
            work.execute { try { app.getSystemService(AudioManager::class.java).registerAudioDeviceCallback(object : AudioDeviceCallback() {
                override fun onAudioDevicesAdded(a: Array<out AudioDeviceInfo>?) = later(app)
                override fun onAudioDevicesRemoved(a: Array<out AudioDeviceInfo>?) = later(app)
            }, main) } catch (_: Throwable) { } }
        }
        ask(app)
    }
    /** Al conectarse, el sonido tarda un poco en pasar al aparato nuevo. */
    private fun later(app: Context) { ask(app); main.postDelayed({ ask(app) }, 700L); main.postDelayed({ ask(app) }, 2000L) }

    private fun ask(app: Context) = work.execute {
        val k = try { of(app.getSystemService(AudioManager::class.java).getAudioDevicesForAttributes(MUSIC)) } catch (_: Throwable) { kind }
        if (k != kind) main.post { if (k != kind) { kind = k; for (f in heard.toList()) f() } }
    }
    private val MUSIC = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build()

    private fun of(all: List<AudioDeviceInfo>): Kind {
        for (a in all) when (a.type) {
            AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, AudioDeviceInfo.TYPE_BLE_HEADSET, AudioDeviceInfo.TYPE_BLUETOOTH_SCO -> return named(a.productName?.toString().orEmpty())
            AudioDeviceInfo.TYPE_BLE_SPEAKER, AudioDeviceInfo.TYPE_LINE_ANALOG, AudioDeviceInfo.TYPE_DOCK -> return Kind.SPEAKER
            AudioDeviceInfo.TYPE_HEARING_AID -> return Kind.BUDS
            AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_WIRED_HEADPHONES, AudioDeviceInfo.TYPE_USB_HEADSET, AudioDeviceInfo.TYPE_USB_DEVICE -> return Kind.HEADSET
            AudioDeviceInfo.TYPE_HDMI, AudioDeviceInfo.TYPE_HDMI_ARC, AudioDeviceInfo.TYPE_HDMI_EARC, AudioDeviceInfo.TYPE_REMOTE_SUBMIX -> return Kind.SCREEN
        }
        return Kind.PHONE
    }
    /** Si el nombre no dice nada, unos auriculares: es lo más común. */
    fun named(name: String): Kind {
        val n = name.lowercase()
        return when {
            OVER.any { it in n } -> Kind.HEADSET
            BUDS.any { it in n } -> Kind.BUDS
            BOX.any { it in n } -> Kind.SPEAKER
            else -> Kind.HEADSET
        }
    }
    private val OVER = listOf("studio", "airpods max", "headphone", "wh-")
    private val BUDS = listOf("buds", "pods", "freeclip", "freearc", "earbud", "wf-", "airdots", " tws")
    private val BOX = listOf("speaker", "altavoz", "bocina", "sound joy", "soundjoy", "soundlink", "soundcore motion", "boom", "flip", "charge", "soundbar", "echo", "homepod")
}
