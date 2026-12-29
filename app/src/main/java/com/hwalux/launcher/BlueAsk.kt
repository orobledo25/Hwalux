package com.hwalux.launcher

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.provider.Settings

/**
 * Enciende o apaga el Bluetooth sin Shizuku: Android no deja que lo haga una app, pero sí que se lo pregunte a la persona. Es transparente;
 * lo único que se ve es la pregunta del teléfono. La primera vez pide antes el permiso de dispositivos cercanos, que hace falta para eso.
 */
class BlueAsk : Activity() {
    override fun onCreate(saved: Bundle?) {
        super.onCreate(saved)
        if (saved != null) return
        if (checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED) ask()
        else requestPermissions(arrayOf(Manifest.permission.BLUETOOTH_CONNECT), 1)
    }
    override fun onRequestPermissionsResult(code: Int, what: Array<String>, got: IntArray) {
        // Sin respuesta (se fue a otra cosa) no se insiste; si dijo que no, queda su pantalla de siempre.
        if (got.isEmpty()) finish() else if (got[0] == PackageManager.PERMISSION_GRANTED) ask() else page()
    }
    private fun ask() {
        val on = Settings.Global.getInt(contentResolver, "bluetooth_on", 0).let { it == 1 || it == 2 }
        try { startActivityForResult(Intent("android.bluetooth.adapter.action." + if (on) "REQUEST_DISABLE" else "REQUEST_ENABLE"), 2) } catch (_: Throwable) { page() }
    }
    private fun page() { try { startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS)) } catch (_: Throwable) { }; finish() }
    override fun onActivityResult(code: Int, result: Int, data: Intent?) { finish() }
}
