package com.hwalux.launcher

import android.content.ComponentName
import android.content.Context
import android.graphics.RectF
import android.os.IBinder

/**
 * Sitio donde se engancha quien quiera mover la ventana de verdad de una app, y no el dibujo que la imita. Android solo se lo deja a quien
 * tiene los permisos de la depuración, y hacerlo mal puede cerrar el launcher del teléfono, así que esta edición no lo hace: contesta que
 * no a todo y Hwalux usa siempre su propia animación.
 */
object NativeOpen {
    const val offered = false
    const val KEY = "native_open"
    const val RECENTS = "native_recents"
    const val HOLD = "native_hold"
    const val ICONS = "island_clear"
    const val SYSTEM = "island_clear_system"

    val ready = false
    val refused = false
    val known = false
    val stranger = false
    val flies = false
    val leaving = false
    val holding = false
    val returning = false
    val floats = false
    val turn = -1

    fun on(ctx: Context, key: String) = false
    fun wanted(ctx: Context) = false
    fun clears(ctx: Context, key: String) = false
    fun renew(ctx: Context? = null, now: Boolean = false) { }
    fun beat(t: Float) { }
    fun settle(then: () -> Unit) = false
    fun open(door: ComponentName, from: RectF, width: Int, height: Int, corner: Float, speed: Float, done: (Boolean) -> Unit) = false
    fun leave(pkg: String, task: Int, width: Int, height: Int, r: RectF, radius: Float, alive: () -> Unit, stay: () -> Unit) = false
    fun follow(r: RectF, radius: Float, zoom: Float) { }
    fun arrived() { }
    fun hold(pkg: String, width: Int, height: Int, r: RectF, radius: Float, alive: () -> Unit, lost: (Boolean) -> Unit) = false
    fun release(stay: () -> Unit) { stay() }
    fun giveBack(done: (Boolean) -> Unit) { done(true) }
    fun float() = false
    fun peek(pkg: String, width: Int, height: Int, inset: Int, foot: Int, card: RectF, corner: Float, speed: Float, took: (Boolean) -> Unit, landed: () -> Unit, lost: () -> Unit) = false
    fun prepare() { }
    fun carry(r: RectF, radius: Float) { }
    fun land() { }
    fun letGo() { }
    internal fun identity(said: String?): IBinder? = null
}
