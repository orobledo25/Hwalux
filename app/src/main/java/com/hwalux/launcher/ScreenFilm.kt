package com.hwalux.launcher

import android.Manifest
import android.app.*
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.MediaRecorder
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.*
import android.provider.MediaStore
import android.util.Log
import android.view.WindowManager
import android.widget.Toast
import kotlin.math.roundToInt

/** Solo un toque en Grabar abre la pregunta de Android. Cancelar no crea ningún vídeo. */
class FilmAsk : Activity() {
    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        if (state != null) return
        // En EMUI la notificación es la forma de detener el vídeo sin volver a desplegar los controles.
        if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) ask()
        else requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
    }

    override fun onRequestPermissionsResult(code: Int, names: Array<String>, grants: IntArray) {
        super.onRequestPermissionsResult(code, names, grants)
        if (code == 1 && grants.firstOrNull() == PackageManager.PERMISSION_GRANTED) ask()
        else {
            Toast.makeText(this, L("Activa las notificaciones para poder detener la grabación.", "Enable notifications so you can stop the recording."), Toast.LENGTH_LONG).show()
            finish()
        }
    }

    private fun ask() {
        try {
            startActivityForResult(getSystemService(MediaProjectionManager::class.java).createScreenCaptureIntent(), 2)
        } catch (_: Exception) {
            Toast.makeText(this, L("Este teléfono no permite grabar la pantalla.", "Screen recording is unavailable on this phone."), Toast.LENGTH_LONG).show()
            finish()
        }
    }

    override fun onActivityResult(request: Int, result: Int, data: Intent?) {
        super.onActivityResult(request, result, data)
        if (request == 2 && result == RESULT_OK && data != null) try {
            startForegroundService(Intent(this, ScreenFilm::class.java).putExtra("consent", data))
        } catch (_: Exception) {
            Toast.makeText(this, L("No se pudo iniciar la grabación.", "Couldn’t start recording."), Toast.LENGTH_LONG).show()
        }
        finish()
    }
}

/** Una autorización de Android por sesión. Solo vídeo, sin micrófono ni permisos de almacenamiento. */
class ScreenFilm : Service() {
    companion object {
        // Canal nuevo con importancia normal en silencio: Android no sube la importancia de un canal ya creado en bajo.
        private const val OLD_CHANNEL = "screen_film"
        private const val CHANNEL = "screen_film_live"
        private const val ID = 7361
        private const val STOP = "stop"
        var active = false
            private set
        var startedAt = 0L
            private set
        var changed: Runnable? = null
        var island: Runnable? = null
        private fun notifyChanged() { changed?.run(); island?.run() }

        fun stopIntent(c: Context): PendingIntent =
            PendingIntent.getService(c, ID, Intent(c, ScreenFilm::class.java).setAction(STOP), PendingIntent.FLAG_IMMUTABLE)

        fun toggle(c: Context) {
            if (active) { c.stopService(Intent(c, ScreenFilm::class.java)); return }
            // Si ya graba EMUI, respetar su sesión y su propio botón de parar.
            if (BarIcons.recording != null) {
                Toast.makeText(c, L("Ya hay una grabación en curso.", "A recording is already running."), Toast.LENGTH_SHORT).show()
                return
            }
            try {
                c.startActivity(Intent(c, FilmAsk::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            } catch (_: Exception) {
                Toast.makeText(c, L("No se pudo pedir permiso para grabar.", "Couldn’t ask to record the screen."), Toast.LENGTH_LONG).show()
            }
        }
    }

    private val main = Handler(Looper.getMainLooper())
    private val work = HandlerThread("Hwalux MP4").apply { start() }
    private val writer = Handler(work.looper)
    private var projection: MediaProjection? = null
    private var display: VirtualDisplay? = null
    private var encoder: MediaRecorder? = null
    private var target: Uri? = null
    private var descriptor: ParcelFileDescriptor? = null
    private var started = false
    private val callback = object : MediaProjection.Callback() {
        override fun onStop() { stopSelf() }
    }

    override fun onBind(intent: Intent?) = null

    private fun notice(): Notification {
        val manager = getSystemService(NotificationManager::class.java)
        manager.deleteNotificationChannel(OLD_CHANNEL)
        val channel = NotificationChannel(CHANNEL, L("Grabar pantalla", "Screen recording"), NotificationManager.IMPORTANCE_DEFAULT).apply {
            setSound(null, null); enableVibration(false); setShowBadge(false)
        }
        manager.createNotificationChannel(channel)
        val stop = stopIntent(this)
        val end = L("Detener y guardar", "Stop and save")
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.presence_video_online)
            .setContentTitle(L("Grabando pantalla sin audio", "Recording screen without audio"))
            .setContentText(end).setContentIntent(stop).setOngoing(true).setOnlyAlertOnce(true)
            .setWhen(if (startedAt > 0L) startedAt else System.currentTimeMillis())
            .setShowWhen(true).setUsesChronometer(true).setCategory(Notification.CATEGORY_SERVICE)
            .addAction(Notification.Action.Builder(null, end, stop).build()).build()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == STOP) { stopSelf(); return START_NOT_STICKY }
        if (active) return START_NOT_STICKY
        val data = intent?.getParcelableExtra("consent", Intent::class.java)
        if (data == null) { stopSelf(); return START_NOT_STICKY }
        try {
            startedAt = System.currentTimeMillis()
            // Android 14 exige el servicio visible antes de consumir el permiso, que es de un solo uso.
            startForeground(ID, notice(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
            val p = checkNotNull(getSystemService(MediaProjectionManager::class.java).getMediaProjection(Activity.RESULT_OK, data))
            projection = p
            p.registerCallback(callback, main)
            active = true; notifyChanged()
            val bounds = getSystemService(WindowManager::class.java).maximumWindowMetrics.bounds
            val dpi = resources.displayMetrics.densityDpi
            writer.post {
                try { begin(p, bounds.width(), bounds.height(), dpi) }
                catch (e: Exception) { Log.w("Hwalux", "Grabación: no se pudo iniciar", e); main.post { stopSelf() } }
            }
        } catch (e: Exception) {
            Log.w("Hwalux", "Grabación: sin proyección", e)
            stopSelf()
        }
        return START_NOT_STICKY
    }

    private fun begin(p: MediaProjection, width: Int, height: Int, dpi: Int) {
        val fields = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, "Hwalux-" + System.currentTimeMillis() + ".mp4")
            put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
            put(MediaStore.Video.Media.RELATIVE_PATH, Environment.DIRECTORY_MOVIES + "/Hwalux")
            put(MediaStore.Video.Media.IS_PENDING, 1)
        }
        val uri = checkNotNull(contentResolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, fields))
        target = uri
        val fd = checkNotNull(contentResolver.openFileDescriptor(uri, "w"))
        descriptor = fd
        // Se conserva la proporción de las pantallas altas. El codificador necesita dimensiones pares.
        val scale = minOf(1f, 1920f / maxOf(width, height))
        val w = (width * scale / 2).roundToInt() * 2
        val h = (height * scale / 2).roundToInt() * 2
        val rec = MediaRecorder(this)
        encoder = rec
        rec.setVideoSource(MediaRecorder.VideoSource.SURFACE)
        rec.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
        rec.setOutputFile(fd.fileDescriptor)
        rec.setVideoEncoder(MediaRecorder.VideoEncoder.H264)
        rec.setVideoSize(w, h)
        rec.setVideoEncodingBitRate(w * h * 6)
        rec.setVideoFrameRate(30)
        rec.setOnErrorListener { _, _, _ -> main.post { stopSelf() } }
        rec.prepare()
        display = checkNotNull(p.createVirtualDisplay("Hwalux", w, h, dpi, DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, rec.surface, null, null))
        rec.start()
        started = true
    }

    override fun onDestroy() {
        val wasActive = active
        active = false
        startedAt = 0L
        notifyChanged()
        // Las tres salidas (panel, aviso o Android) acaban aquí. Finalizar el MP4 no debe frenar el gesto.
        writer.post {
            val complete = started && runCatching { encoder!!.stop() }.isSuccess
            runCatching { display?.release() }
            runCatching { encoder?.release() }
            runCatching { descriptor?.close() }
            runCatching { projection?.unregisterCallback(callback) }
            runCatching { projection?.stop() }
            val saved = complete && runCatching {
                contentResolver.update(checkNotNull(target), ContentValues().apply { put(MediaStore.Video.Media.IS_PENDING, 0) }, null, null) == 1
            }.getOrDefault(false)
            if (!saved) target?.let { runCatching { contentResolver.delete(it, null, null) } }
            if (wasActive || projection != null) main.post {
                val msg = if (saved) L("Vídeo guardado en Películas/Hwalux", "Video saved to Movies/Hwalux")
                    else L("No se pudo guardar el vídeo. Comprueba el espacio disponible.", "Couldn’t save the video. Check free space.")
                Toast.makeText(applicationContext, msg, Toast.LENGTH_LONG).show()
            }
            work.quitSafely()
        }
        super.onDestroy()
    }
}
