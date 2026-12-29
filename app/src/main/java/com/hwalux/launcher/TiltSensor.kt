package com.hwalux.launcher

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max

/**
 * Inclinación suavizada del teléfono a partir del sensor de gravedad.
 * x, y quedan aproximadamente en [-1, 1]. No requiere permisos.
 *
 * El sensor llega a saltos y a su propio ritmo: aquí solo mueve el destino. Quien dibuja llama a
 * [advance] en cada cuadro y x, y se deslizan hacia él, así que la luz no avanza a escalones.
 */
class TiltSensor(context: Context, private val delay: Int = SensorManager.SENSOR_DELAY_GAME) :
    SensorEventListener {

    private val manager = context.getSystemService(SensorManager::class.java)
    private val accel: Sensor? = manager?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
    private val sensor: Sensor? = manager?.getDefaultSensor(Sensor.TYPE_GRAVITY) ?: accel
    /**
     * En reposo, el acelerómetro despacio. La gravedad de Huawei no baja de 50 Hz (lo que se le pida más lento se queda
     * en 20 ms) y además va con el giroscopio; y al volver a pedirla da unas primeras lecturas que parecen un movimiento,
     * así que cada vez que todo se calmaba volvía a despertar la luz (cada unos 12 s, con el teléfono en la mesa).
     */
    private val idle: Sensor? = accel ?: sensor
    /** Las primeras lecturas tras pedir un sensor no cuentan: aún se está asentando. */
    @Volatile private var settleUntil = 0L
    /** En reposo con el acelerómetro: su primera lectura es la referencia, para que el cambio de sensor no sea un movimiento. */
    private var based = false
    private var baseX = 0f
    private var baseY = 0f

    /**
     * Cambiar de sensor es esperar al sistema, y se hace en mitad de un cuadro (al primer toque, al acabar de cerrar el cajón):
     * en el hilo principal lo alargaba hasta 10 ms. Aparte y en orden. Las lecturas siguen llegando al principal.
     */
    private fun listen(s: Sensor?, us: Int) {
        settleUntil = android.os.SystemClock.uptimeMillis() + SETTLE_MS
        worker.post {
            manager?.unregisterListener(this)
            if (s != null) { settleUntil = android.os.SystemClock.uptimeMillis() + SETTLE_MS; manager?.registerListener(this, s, us, main) }
        }
    }

    @Volatile var x = 0f
        private set
    @Volatile var y = 0f
        private set

    private var goalX = 0f
    private var goalY = 0f
    private var vx = 0f
    private var vy = 0f
    private var last = 0L
    /** La luz va de camino a una inclinación nueva. */
    var gliding = false
        private set
    /** Se llama cuando el teléfono se ha inclinado lo bastante para que se note. */
    var onWake: (() -> Unit)? = null

    private val away: Float get() = max(abs(goalX - x), abs(goalY - y))

    /** Un cuadro más hacia la inclinación actual. El temblor de la mano no cuenta: en reposo no gasta nada. */
    fun advance() {
        val now = android.view.animation.AnimationUtils.currentAnimationTimeMillis()
        val dt = if (gliding) ((now - last) / 1000f).coerceIn(0f, 0.05f) else 0.016f
        last = now
        if (!gliding) { if (away < WAKE) return; gliding = true }
        // Muelle sin rebote, en pasos cortos para que dé igual la frecuencia de la pantalla.
        val n = ceil(dt / 0.009f).toInt().coerceAtLeast(1); val h = dt / n
        var px = x; var py = y
        repeat(n) {
            vx += (OMEGA * OMEGA * (goalX - px) - 2f * OMEGA * vx) * h; px += vx * h
            vy += (OMEGA * OMEGA * (goalY - py) - 2f * OMEGA * vy) * h; py += vy * h
        }
        x = px; y = py
        if (away < REST && abs(vx) + abs(vy) < REST_SPEED) { gliding = false; vx = 0f; vy = 0f }
    }

    private companion object {
        /** La última pantalla que ha escuchado el sensor, y hasta cuándo. */
        var lead: TiltSensor? = null
        var leadAt = 0L
        const val ADOPT_MS = 1500L
        const val WAKE = 0.022f
        // Lo que queda por debajo son décimas de píxel. Con un margen menor el pulso de la mano no dejaba que se parara nunca,
        // y la pantalla se redibujaba a 60 sin que se viera cambiar nada.
        const val REST = 0.006f
        const val REST_SPEED = 0.05f
        const val SLOW_US = 66_000
        const val SETTLE_MS = 160L
        val main = android.os.Handler(android.os.Looper.getMainLooper())
        val worker by lazy { android.os.Handler(android.os.HandlerThread("hwalux-tilt").apply { start() }.looper) }
        /** Tarda unas tres décimas en alcanzar la inclinación. */
        const val OMEGA = 17f
    }

    val available: Boolean get() = sensor != null

    private var on = false
    private var slow = false

    /**
     * Mientras no se escuchaba (con una app delante) el teléfono se ha movido. Ponerse al día de golpe era ver saltar la luz de todo el
     * escritorio nada más volver, con la pantalla redibujándose entera: con la cámara, que casi siempre se levanta, pasaba siempre.
     * Lo de ahora cuenta como lo de antes, y la diferencia se va gastando solo cuando el teléfono se mueve, que es cuando no se nota.
     */
    private var fresh = false
    private var offX = 0f
    private var offY = 0f
    private var rawX = 0f
    private var rawY = 0f

    /** Sigue desde donde dejó la luz la otra pantalla (el reloj del bloqueo): cada una llevaba la suya, y al desbloquear saltaba de una a otra. */
    fun adopt() {
        val o = lead ?: return
        if (o === this || android.os.SystemClock.uptimeMillis() - leadAt > ADOPT_MS) return
        x = o.x; y = o.y; goalX = o.goalX; goalY = o.goalY; vx = 0f; vy = 0f; offX = o.offX; offY = o.offY
        gliding = false
    }

    fun start() {
        adopt()
        lead = this
        on = true; slow = false; fresh = true
        listen(sensor, delay)
    }

    fun stop() {
        on = false
        if (lead === this) leadAt = android.os.SystemClock.uptimeMillis()
        listen(null, 0)
    }

    /** Con todo quieto basta con preguntar unas 15 veces por segundo en vez de 50: solo hay que notar que se mueve. */
    fun rest(quiet: Boolean) {
        if (!on || slow == quiet) return
        slow = quiet
        based = false
        if (quiet) listen(idle, SLOW_US) else listen(sensor, delay)
    }

    override fun onSensorChanged(event: SensorEvent) {
        val g = SensorManager.GRAVITY_EARTH
        // Con el teléfono vertical en la mano, gravedad ≈ (0, 9.8, z).
        if (android.os.SystemClock.uptimeMillis() < settleUntil) return
        // Una última lectura del sensor que se acaba de dejar.
        if (!on || event.sensor.type != (if (slow) idle else sensor)?.type) return
        var tx = (-event.values[0] / g).coerceIn(-1f, 1f)
        var ty = ((event.values[1] / g) - 0.75f).coerceIn(-1f, 1f)
        if (lead === this) leadAt = android.os.SystemClock.uptimeMillis()
        if (slow && idle !== sensor) {
            if (!based) { baseX = tx - goalX; baseY = ty - goalY; based = true; return }
            tx -= baseX; ty -= baseY
        } else {
            if (fresh) { fresh = false; offX = tx - goalX; offY = ty - goalY }
            else {
                // El temblor de la mano no la gasta: sería mover la luz sin que se mueva nada.
                val m = abs(tx - rawX) + abs(ty - rawY)
                if (m > 0.012f) { val left = (1f - m * 1.4f).coerceIn(0f, 1f); offX *= left; offY *= left }
            }
            rawX = tx; rawY = ty
            tx -= offX; ty -= offY
        }
        val k = 0.35f
        goalX += (tx - goalX) * k
        goalY += (ty - goalY) * k
        if (!gliding && away >= WAKE) onWake?.invoke()
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
}
