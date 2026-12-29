package com.hwalux.launcher

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.provider.Settings

/**
 * Iconos del sistema que no se quieren ver en la barra de estado ni en el panel de avisos (NFC, Bluetooth, vibración…).
 * Usa la lista estándar de Android, `icon_blacklist`, que también respeta EMUI. Escribirla pide un permiso que solo se
 * concede una vez desde una computadora con adb; sin él, solo se lee. Las entradas que no conocemos se conservan.
 */
object StatusIcons {
    private const val KEY = "icon_blacklist"
    /** El permiso, tal como se escribe en una terminal del teléfono (con Shizuku) o, delante «adb shell», en una computadora. */
    const val SHELL = "pm grant com.hwalux.launcher android.permission.WRITE_SECURE_SETTINGS"
    const val GRANT = "adb shell $SHELL"

    /** Nombre del icono para Android y cómo se llama aquí. */
    val ALL: List<Pair<String, String>> get() = listOf(
        "nfc" to "NFC",
        "bluetooth" to "Bluetooth",
        "volume" to L("Vibración y silencio", "Vibrate and mute"),
        "zen" to L("No molestar", "Do not disturb"),
        "alarm_clock" to L("Alarma", "Alarm"),
        "location" to L("Ubicación", "Location"),
        "headset" to L("Auriculares", "Headphones"),
        "hotspot" to L("Punto de acceso", "Hotspot"),
    )

    /** La edición de AppGallery no pide este permiso, que solo se da desde una computadora: ahí no se habla de él. */
    fun offered(ctx: Context) = try {
        ctx.packageManager.getPackageInfo(ctx.packageName, PackageManager.GET_PERMISSIONS).requestedPermissions?.contains(Manifest.permission.WRITE_SECURE_SETTINGS) == true
    } catch (_: Throwable) { false }
    fun canWrite(ctx: Context) = ctx.checkSelfPermission(Manifest.permission.WRITE_SECURE_SETTINGS) == PackageManager.PERMISSION_GRANTED

    fun hidden(ctx: Context): Set<String> =
        Settings.Secure.getString(ctx.contentResolver, KEY)?.split(',')?.map { it.trim() }?.filter { it.isNotEmpty() }?.toSet() ?: emptySet()

    /** Oculta o vuelve a enseñar [slot]. False si no hay permiso para escribir. */
    fun set(ctx: Context, slot: String, hide: Boolean): Boolean = try {
        val s = LinkedHashSet(hidden(ctx))
        if (hide) s.add(slot) else s.remove(slot)
        Settings.Secure.putString(ctx.contentResolver, KEY, s.joinToString(","))
    } catch (_: SecurityException) { false }
}
