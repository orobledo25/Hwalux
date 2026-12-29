package com.hwalux.launcher

import android.net.wifi.ScanResult
import android.net.wifi.WifiConfiguration
import android.net.wifi.WifiInfo
import android.net.wifi.WifiManager
import android.os.Binder
import android.os.Bundle
import android.os.IBinder
import android.os.Parcel
import java.io.FileDescriptor
import java.io.FileOutputStream
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Method
import kotlin.system.exitProcess

/**
 * El ayudante de [WifiBox]. No corre dentro de Hwalux: Shizuku lo lanza como un proceso suelto con la identidad de la depuración mientras la
 * ventana está abierta. Entiende tres órdenes y ninguna más: «mira» (las redes a la vista), «busca» (que el teléfono las busque otra vez) y
 * «une» (conectarse a una que ya está guardada, por su número). Las contraseñas no pasan por aquí: Android las entrega tapadas y tampoco se leen.
 */
@Suppress("DEPRECATION")
object WifiHand {
    private const val WHO = "com.android.shell"
    private val out = FileOutputStream(FileDescriptor.out)
    @Synchronized private fun say(s: String) { try { out.write((s + "\n").toByteArray()); out.flush() } catch (_: Throwable) { exitProcess(0) } }

    private lateinit var wifi: Any
    private fun find(n: String): Method = wifi.javaClass.methods.first { it.name == n }

    /** Los parámetros cambian de una versión de Android a otra: se ponen según su tipo. La primera palabra es quién llama; las demás sobran. */
    private fun call(n: String, id: Int = 0, heard: Any? = null): Any? {
        val m = find(n); var named = false
        val given = m.parameterTypes.map { t ->
            when (t) {
                String::class.java -> if (named) null else { named = true; WHO }
                Int::class.javaPrimitiveType -> id
                Boolean::class.javaPrimitiveType -> false
                Bundle::class.java -> Bundle().apply {
                    putParcelable("EXTRA_PARAM_KEY_ATTRIBUTION_SOURCE", android.content.AttributionSource.Builder(android.os.Process.myUid()).setPackageName(WHO).build())
                }
                else -> if (t.name.endsWith("IActionListener")) heard else null
            }
        }
        return try { m.invoke(wifi, *given.toTypedArray()) } catch (e: InvocationTargetException) { throw e.cause ?: e }
    }
    private fun all(n: String): List<*> = call(n).let { if (it is List<*>) it else it!!.javaClass.getMethod("getList").invoke(it) as List<*> }

    private fun bare(s: String?): String = if (s != null && s.length > 1 && s.startsWith("\"") && s.endsWith("\"")) s.substring(1, s.length - 1) else ""
    /** Si pide algo para entrar. */
    private fun locked(c: WifiConfiguration) = !(c.allowedKeyManagement.get(WifiConfiguration.KeyMgmt.OWE) || c.allowedKeyManagement.get(WifiConfiguration.KeyMgmt.NONE) && c.wepKeys?.all { it == null } != false)
    private fun locked(r: ScanResult) = listOf("PSK", "SAE", "EAP", "WEP", "WAPI").any { it in (r.capabilities ?: "") }

    private class Net(var level: Int, val lock: Boolean)

    private fun look() {
        val on = call("getWifiEnabledState") as Int == WifiManager.WIFI_STATE_ENABLED
        val now = call("getConnectionInfo") as? WifiInfo
        val here = if (on && now != null && now.networkId >= 0) bare(now.ssid) else ""
        val joined = here.isNotEmpty() && now!!.supplicantState == android.net.wifi.SupplicantState.COMPLETED
        val seen = LinkedHashMap<String, Net>()
        if (on) for (o in all("getScanResults")) {
            val r = o as ScanResult; val n = r.SSID ?: continue
            if (n.isBlank()) continue
            val was = seen[n]
            if (was == null) seen[n] = Net(r.level, locked(r)) else if (r.level > was.level) was.level = r.level
        }
        // Dos con el mismo nombre, una abierta y otra no, no son la misma: solo cuenta como guardada la que coincide.
        val kept = HashMap<String, Int>()
        if (on) for (o in all("getConfiguredNetworks")) {
            val c = o as WifiConfiguration; val n = bare(c.SSID)
            if (n == here && c.networkId == now!!.networkId && n !in seen) seen[n] = Net(now.rssi, locked(c))
            if (seen[n]?.lock == locked(c)) kept.putIfAbsent(n, c.networkId)
        }
        if (joined) { seen[here]?.level = now!!.rssi; kept[here] = now!!.networkId }
        say("estado\t${if (on) 1 else 0}")
        for ((n, r) in seen) {
            val name = android.util.Base64.encodeToString(n.toByteArray(), android.util.Base64.NO_WRAP)
            say("red\t$name\t${WifiManager.calculateSignalLevel(r.level, 5)}\t${if (r.lock) 1 else 0}\t${kept[n] ?: -1}\t${if (joined && n == here) 1 else 0}")
        }
        say("fin")
    }

    private fun join(id: Int) {
        val heard = object : Binder() {
            override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean = when (code) {
                1 -> { say("va\t$id"); true }
                2 -> { say("mal\t$id"); true }
                else -> super.onTransact(code, data, reply, flags)
            }
        }
        call("connect", id, Class.forName("android.net.wifi.IActionListener\$Stub").getMethod("asInterface", IBinder::class.java).invoke(null, heard))
    }

    @JvmStatic fun main(args: Array<String>) {
        try {
            val b = Class.forName("android.os.ServiceManager").getMethod("getService", String::class.java).invoke(null, "wifi")
            wifi = Class.forName("android.net.wifi.IWifiManager\$Stub").getMethod("asInterface", IBinder::class.java).invoke(null, b)!!
            look()
        } catch (t: Throwable) { say("no\t${t.javaClass.simpleName}"); exitProcess(1) }
        try {
            System.`in`.bufferedReader().forEachLine { l ->
                val w = l.split(' ')
                try {
                    when (w[0]) { "mira" -> look(); "busca" -> call("startScan"); "une" -> join(w[1].toInt()) }
                } catch (t: Throwable) { if (w[0] == "une") say("mal\t${w.getOrNull(1)}") else say("tropiezo\t${w[0]} ${t.javaClass.simpleName}") }
            }
        } catch (_: Throwable) { }
        exitProcess(0)
    }
}
