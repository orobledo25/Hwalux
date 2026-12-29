package com.hwalux.launcher

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Handler
import android.os.Looper
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/**
 * Aviso de versión nueva. Pregunta a GitHub, una vez al día como mucho y solo con Hwalux delante, cuál es la última
 * versión estable. No descarga ni instala nada: enseña qué trae y abre la página. Se apaga en Ajustes → General.
 */
object Updates {
    const val KEY = "update_notice"
    private const val ASK = "https://api.github.com/repos/orobledo25/Hwalux/releases/latest"
    private const val PAGE = "https://github.com/orobledo25/Hwalux/releases/latest"
    private const val DAY_MS = 24 * 3600000L
    /** Recién instalada no pregunta aún: da tiempo a apagarlo en la bienvenida. */
    private const val FIRST_MS = 3600000L
    /** GitHub limita las consultas por conexión, y con datos móviles la comparte mucha gente: si falla, con calma. */
    private const val RETRY_MS = 6 * 3600000L

    /** Hay una versión nueva y aún no se ha abierto Ajustes para verla: cuenta como un aviso en su icono. */
    @Volatile var fresh = false
        private set
    @Volatile private var running = false

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("hwalux_updates", Context.MODE_PRIVATE)
    /** Las tiendas ya avisan de lo suyo, y su edición no debe mandar a descargar otra. */
    fun offered(ctx: Context) = ctx.packageName != "com.hwalux.home"
    fun on(ctx: Context) = offered(ctx) && ctx.getSharedPreferences(HomeSettings.FILE, Context.MODE_PRIVATE).getBoolean(KEY, true)
    fun set(ctx: Context, on: Boolean) { HomeSettings.putBool(ctx, KEY, on); load(ctx) }

    private fun mine(ctx: Context) = ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName ?: ""
    /** La versión nueva que se conoce, sin la «v», o null si la instalada está al día. */
    fun waiting(ctx: Context): String? = if (!on(ctx)) null else prefs(ctx).getString("tag", null)?.takeIf { newer(it, mine(ctx)) }

    /** Por números, no por letras: la 1.1.10 va después de la 1.1.9. */
    fun newer(a: String, b: String): Boolean {
        val x = a.split('.').map { it.toIntOrNull() ?: return false }
        val y = b.split('.').map { p -> p.takeWhile { it.isDigit() }.toIntOrNull() ?: 0 }
        for (i in 0 until maxOf(x.size, y.size)) { val d = x.getOrElse(i) { 0 } - y.getOrElse(i) { 0 }; if (d != 0) return d > 0 }
        return false
    }

    private fun load(ctx: Context) {
        val was = fresh
        fresh = waiting(ctx)?.let { it != prefs(ctx).getString("seen", null) } ?: false
        if (fresh != was) Handler(Looper.getMainLooper()).post { Badges.listener?.run() }
    }
    fun seen(ctx: Context) { val t = waiting(ctx) ?: return; if (prefs(ctx).getString("seen", null) != t) prefs(ctx).edit().putString("seen", t).apply(); load(ctx) }

    /** [done] se llama en el hilo principal, y solo si se ha preguntado. */
    fun refreshIfNeeded(ctx: Context, done: Runnable? = null) {
        val app = ctx.applicationContext
        if (!on(app)) return
        load(app)
        val p = prefs(app); val now = System.currentTimeMillis(); val next = p.getLong("next", 0L)
        if (next == 0L) { p.edit().putLong("next", now + FIRST_MS).apply(); return }
        // Con el reloj del teléfono atrasado a mano no se queda meses sin preguntar.
        if (running || now < next && next - now <= DAY_MS || !online(app)) return
        running = true
        Thread {
            val ok = try { fetch(app) } catch (_: Throwable) { false }
            p.edit().putLong("next", System.currentTimeMillis() + if (ok) DAY_MS else RETRY_MS).apply()
            running = false
            load(app)
            if (done != null) Handler(Looper.getMainLooper()).post(done)
        }.start()
    }

    private fun online(ctx: Context): Boolean = try {
        val cm = ctx.getSystemService(ConnectivityManager::class.java)
        cm.getNetworkCapabilities(cm.activeNetwork)?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true
    } catch (_: Throwable) { false }

    private fun fetch(ctx: Context): Boolean {
        val c = URL(ASK).openConnection() as HttpURLConnection
        try {
            c.setRequestProperty("User-Agent", "HwaluxLauncher/${mine(ctx)} (Android; com.hwalux.launcher)")
            c.setRequestProperty("Accept", "application/vnd.github+json")
            c.connectTimeout = 10000; c.readTimeout = 10000
            if (c.responseCode != 200) return false
            val o = JSONObject(c.inputStream.bufferedReader().use { it.readText() })
            val tag = o.optString("tag_name").removePrefix("v")
            if (tag.isEmpty() || o.optBoolean("prerelease") || o.optBoolean("draft")) return false
            val body = o.optString("body")
            prefs(ctx).edit().putString("tag", tag).putString("es", news(body, "Español")).putString("en", news(body, "English")).apply()
            return true
        } finally { c.disconnect() }
    }

    /** Las novedades de un idioma, como están en las notas de GitHub: su título en negrita y una lista. Corto: el resto se lee en la página. */
    fun news(body: String, lang: String): String {
        val out = ArrayList<String>(); var inside = false; var size = 0
        for (raw in body.lineSequence()) {
            val l = raw.trim()
            if (l.startsWith("**") && l.endsWith("**")) { if (inside) break; inside = l.trim('*') == lang; continue }
            if (!inside) continue
            if (l.startsWith("- ")) {
                val t = short(l.substring(2).replace(Regex("\\[([^]]*)]\\([^)]*\\)"), "$1").replace("**", "").replace("`", ""))
                if (out.size == 5 || size + t.length > 620) break
                out.add("• $t"); size += t.length
            } else if (out.isNotEmpty()) break
        }
        return out.joinToString("\n")
    }
    /** Las primeras frases, sin cortar ninguna a medias salvo que la primera ya sea larguísima. */
    private fun short(t: String): String {
        if (t.length <= 300) return t
        val end = t.lastIndexOf(". ", 300)
        return if (end > 40) t.substring(0, end + 1) else t.take(298).substringBeforeLast(' ') + "…"
    }

    fun show(act: Activity, dark: Boolean) {
        val v = waiting(act) ?: return
        val news = prefs(act).getString(if (Lang.es) "es" else "en", null).orEmpty()
        val how = L("Se abre la página de descarga en GitHub. Instálala encima de la que tienes: no se pierde nada.", "This opens the download page on GitHub. Install it over the one you have: nothing is lost.")
        GlassConfirm.show(act, dark, "Hwalux $v", if (news.isEmpty()) how else "$news\n\n$how", L("Ver descarga", "View download"), false, other = L("Más tarde", "Later") to {}) {
            try { act.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(PAGE))) } catch (_: Throwable) { Notice.show(act, PAGE.removePrefix("https://")) }
        }
    }
}
