package com.hwalux.launcher

import android.Manifest
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Binder
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Parcel
import android.os.ParcelFileDescriptor
import moe.shizuku.api.BinderContainer

/**
 * Shizuku, opcional: una app aparte que presta los permisos de la depuración (los de adb) a las que la persona autorice en ella. Hwalux
 * funciona igual sin él. Aquí está lo justo de su protocolo (versión 13), sin su biblioteca. Se le piden cuatro cosas: conceder a Hwalux el
 * permiso de [StatusIcons]; si la edición lo lleva y se enciende, el ayudante de [NativeOpen]; las órdenes de [flip], una por cada control que la
 * persona toca en el panel; y, mientras está abierta la ventana de las redes, [WifiHand]. Ninguna otra sale de aquí.
 */
object Shizu {
    const val APP = "moe.shizuku.privileged.api"
    private const val SERVICE = "moe.shizuku.server.IShizukuService"
    private const val CLIENT = "moe.shizuku.server.IShizukuApplication"
    private const val PROCESS = "moe.shizuku.server.IRemoteProcess"
    // Números de sus llamadas.
    private const val NEW_PROCESS = 8; private const val ASK = 15; private const val CHECK = 16; private const val ATTACH = 18
    private const val BOUND = 2; private const val ANSWERED = 3
    private const val INTO = 1; private const val FROM = 2; private const val ERRORS = 3; private const val WAIT = 4; private const val DESTROY = 6
    private const val API = 13

    @Volatile private var server: IBinder? = null
    // Cada arranque del servidor entrega un Binder distinto, incluso si se conserva el permiso.
    internal val connection: IBinder? get() = server
    private val main = Handler(Looper.getMainLooper())
    /** Cambió algo: se encendió, se apagó o se contestó la pregunta. En el hilo principal. */
    var changed: Runnable? = null
    private var onAnswer: ((Boolean) -> Unit)? = null

    /** Esta edición lo admite: la de las tiendas sale sin él. */
    fun offered(ctx: Context) = try { ctx.packageManager.resolveContentProvider(ctx.packageName + ".shizuku", 0) != null } catch (_: Throwable) { false }
    fun installed(ctx: Context) = try { ctx.packageManager.getApplicationInfo(APP, 0).enabled } catch (_: Throwable) { false }
    /** Está encendido y nos ha saludado. */
    val running: Boolean get() = server?.isBinderAlive == true
    /** La persona ya dejó que Hwalux lo use. */
    fun allowed(): Boolean = try { call(CHECK) { }.use { it.readInt() != 0 } } catch (_: Throwable) { false }

    /** Encendido y autorizado. Encendido para otras apps no basta: las órdenes fallan, y el control se quedaba sin hacer nada. */
    val usable: Boolean get() = running && allowed()

    fun open(ctx: Context): Boolean = try {
        ctx.startActivity(ctx.packageManager.getLaunchIntentForPackage(APP)!!.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); true
    } catch (_: Throwable) { false }

    /** Enseña la pregunta de Shizuku. [done] llega al hilo principal con la respuesta. */
    fun ask(done: (Boolean) -> Unit) {
        if (allowed()) { done(true); return }
        onAnswer = done
        try { call(ASK) { it.writeInt(1) }.recycle() } catch (_: Throwable) { onAnswer = null; done(false) }
    }

    /** Concede a Hwalux, y solo a él, el permiso para ocultar iconos de la barra de estado. Queda dado aunque Shizuku se apague. */
    fun grantIcons(ctx: Context, done: (Boolean) -> Unit) {
        val app = ctx.applicationContext
        Thread {
            val code = try { run(arrayOf("pm", "grant", app.packageName, Manifest.permission.WRITE_SECURE_SETTINGS)) } catch (e: Throwable) { android.util.Log.w("Hwalux", "Shizuku: $e"); -1 }
            val ok = StatusIcons.canWrite(app)
            android.util.Log.i("Hwalux", "Shizuku: permiso de iconos, salida $code, dado=$ok")
            main.post { done(ok) }
        }.start()
    }

    /** Enciende o apaga una conexión o un modo desde los controles del panel. Las órdenes son estas, escritas enteras aquí, y ninguna más. */
    internal fun flip(k: Switches.Id, on: Boolean, done: (Boolean) -> Unit) {
        val able = if (on) "enable" else "disable"
        val cmd = when (k) {
            Switches.Id.WIFI -> arrayOf("cmd", "wifi", "set-wifi-enabled", if (on) "enabled" else "disabled")
            Switches.Id.BLUE -> arrayOf("cmd", "bluetooth_manager", able)
            Switches.Id.DATA -> arrayOf("cmd", "phone", "data", able)
            Switches.Id.PLANE -> arrayOf("cmd", "connectivity", "airplane-mode", able)
            Switches.Id.NFC -> arrayOf("svc", "nfc", able)
            Switches.Id.PLACE -> arrayOf("cmd", "location", "set-location-enabled", on.toString())
            Switches.Id.DND -> arrayOf("cmd", "notification", "set_dnd", if (on) "priority" else "off")
            Switches.Id.DARK -> arrayOf("cmd", "uimode", "night", if (on) "yes" else "no")
            else -> { done(false); return }
        }
        Thread {
            val code = try { run(cmd) } catch (e: Throwable) { android.util.Log.w("Hwalux", "Shizuku: $e"); -1 }
            android.util.Log.i("Hwalux", "Shizuku: $k ${if (on) "encender" else "apagar"}, salida $code")
            main.post { done(code == 0) }
        }.start()
    }

    /** El ayudante de [NativeOpen]: se le escriben órdenes y contesta por líneas. Shizuku lo cierra solo si Hwalux se acaba. */
    class Helper(private val process: IBinder, val orders: java.io.OutputStream, val said: java.io.InputStream) {
        fun close() {
            try { orders.close() } catch (_: Throwable) { }
            try { call(DESTROY, process, PROCESS) { }.recycle() } catch (_: Throwable) { }
        }
    }
    /** Lanza uno de los ayudantes de Hwalux desde el propio APK. Tarda: fuera del hilo principal. */
    fun windowHelper(ctx: Context, which: String): Helper? {
        val apk = ctx.applicationInfo.sourceDir.replace("'", "")
        val cmd = arrayOf("sh", "-c", "CLASSPATH='$apk' exec app_process /system/bin com.hwalux.launcher.$which")
        val p = call(NEW_PROCESS) { it.writeStringArray(cmd); it.writeStringArray(null); it.writeString(null) }.use { it.readStrongBinder() } ?: return null
        fun pipe(code: Int) = call(code, p, PROCESS) { }.use { if (it.readInt() != 0) ParcelFileDescriptor.CREATOR.createFromParcel(it) else null }
        val into = pipe(INTO); val from = pipe(FROM)
        if (into == null || from == null) { try { call(DESTROY, p, PROCESS) { }.recycle() } catch (_: Throwable) { }; return null }
        return Helper(p, ParcelFileDescriptor.AutoCloseOutputStream(into), ParcelFileDescriptor.AutoCloseInputStream(from))
    }

    // ---------------- Protocolo ----------------

    /** Llega del servidor de Shizuku a través de [ShizukuDoor]. */
    internal fun arrived(ctx: Context, b: IBinder) {
        if (server === b || !b.pingBinder()) return
        server = b
        try { b.linkToDeath({ if (server === b) { server = null; tell() } }, 0) } catch (_: Throwable) { server = null; return }
        try {
            call(ATTACH) { p ->
                p.writeStrongBinder(client); p.writeInt(1)
                Bundle().apply { putInt("shizuku:attach-api-version", API); putString("shizuku:attach-package-name", ctx.packageName) }.writeToParcel(p, 0)
            }.recycle()
        } catch (e: Throwable) { android.util.Log.w("Hwalux", "Shizuku no aceptó la conexión: $e") }
        tell()
    }

    private fun tell() { main.post { NativeOpen.renew(); changed?.run() } }

    private val client = object : Binder() {
        init { attachInterface(null, CLIENT) }
        override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
            if (code != BOUND && code != ANSWERED) return super.onTransact(code, data, reply, flags)
            // Su servidor es root o la depuración; nadie más tiene nada que decir aquí.
            val who = getCallingUid()
            if (who != 0 && who != android.os.Process.SHELL_UID) return false
            data.enforceInterface(CLIENT)
            if (code == ANSWERED) {
                data.readInt()
                val yes = data.readInt() != 0 && Bundle.CREATOR.createFromParcel(data).getBoolean("shizuku:request-permission-reply-allowed", false)
                main.post { val f = onAnswer; onAnswer = null; f?.invoke(yes) }
            }
            tell()
            return true
        }
    }

    private inline fun <T> Parcel.use(f: (Parcel) -> T): T = try { f(this) } finally { recycle() }

    private fun call(code: Int, to: IBinder? = server, name: String = SERVICE, fill: (Parcel) -> Unit): Parcel {
        val b = to ?: throw IllegalStateException("apagado")
        val out = Parcel.obtain(); val back = Parcel.obtain()
        try {
            out.writeInterfaceToken(name); fill(out)
            if (!b.transact(code, out, back, 0)) throw IllegalStateException("llamada $code sin respuesta")
            back.readException()
            return back
        } catch (e: Throwable) { back.recycle(); throw e } finally { out.recycle() }
    }

    /** Lanza una orden y espera a que acabe. Devuelve su código de salida. */
    private fun run(cmd: Array<String>): Int {
        val p = call(NEW_PROCESS) { it.writeStringArray(cmd); it.writeStringArray(null); it.writeString(null) }.use { it.readStrongBinder() } ?: return -1
        try {
            // Si dice algo por la salida de errores, al registro.
            call(ERRORS, p, PROCESS) { }.use { if (it.readInt() != 0) ParcelFileDescriptor.CREATOR.createFromParcel(it) else null }?.let { f ->
                val said = ParcelFileDescriptor.AutoCloseInputStream(f).bufferedReader().use { r -> r.readText().trim() }
                if (said.isNotEmpty()) android.util.Log.w("Hwalux", "Shizuku: ${said.take(300)}")
            }
            return call(WAIT, p, PROCESS) { }.use { it.readInt() }
        } finally { try { call(DESTROY, p, PROCESS) { }.recycle() } catch (_: Throwable) { } }
    }
}

/** Por aquí entrega Shizuku su conexión. Solo puede llamar quien tiene un permiso del sistema (el servidor de Shizuku lo tiene; las apps, no). */
class ShizukuDoor : ContentProvider() {
    override fun onCreate() = true
    override fun call(method: String, arg: String?, extras: Bundle?): Bundle? {
        val ctx = context ?: return null
        // El ayudante de Hwalux pregunta por él: solo a quien trae la palabra que se le acaba de dar, y nunca a otra app.
        if (method == "quien") {
            val uid = Binder.getCallingUid()
            if (uid != 2000 && uid != 0) return null
            return NativeOpen.identity(arg)?.let { Bundle().apply { putBinder("quien", it) } }
        }
        if (method != "sendBinder" || extras == null) return null
        extras.classLoader = BinderContainer::class.java.classLoader
        val box = extras.getParcelable("moe.shizuku.privileged.api.intent.extra.BINDER", BinderContainer::class.java)
        box?.binder?.let { Shizu.arrived(ctx, it) }
        return Bundle()
    }
    override fun query(uri: Uri, p: Array<out String>?, s: String?, a: Array<out String>?, o: String?) = null
    override fun getType(uri: Uri) = null
    override fun insert(uri: Uri, values: ContentValues?) = null
    override fun delete(uri: Uri, s: String?, a: Array<out String>?) = 0
    override fun update(uri: Uri, values: ContentValues?, s: String?, a: Array<out String>?) = 0
}
