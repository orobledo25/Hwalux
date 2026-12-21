package com.hwalux.launcher

import android.graphics.Rect
import android.graphics.RectF
import android.os.Bundle
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityManager
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction
import android.view.accessibility.AccessibilityNodeProvider

/** Algo que se ve y se toca en una vista dibujada a mano: lo que dice un lector de pantalla y lo que hace. */
class Spot(
    /** El mismo mientras sea la misma cosa, aunque se mueva. */
    val key: String,
    val text: String,
    val rect: RectF,
    val tapLabel: String? = null,
    val holdLabel: String? = null,
    val heading: Boolean = false,
    val selected: Boolean = false,
    val next: (() -> Unit)? = null,
    val back: (() -> Unit)? = null,
    val hold: (() -> Unit)? = null,
    val tap: (() -> Unit)? = null,
)

/**
 * Lector de pantalla (TalkBack) para el escritorio, el cajón y las categorías: se pintan enteros a mano, así que para él eran una sola
 * vista vacía. [fill] da lo que hay ahora; [kids], las vistas de verdad que hay dentro (los widgets). Sin un lector encendido no se
 * llama a nada de esto. El servicio de Hwalux no cuenta como lector: no puede leer la pantalla.
 */
class Reader(private val host: View, private val kids: () -> List<View> = { emptyList() }, private val fill: (ArrayList<Spot>) -> Unit) : AccessibilityNodeProvider() {
    private val manager = host.context.getSystemService(AccessibilityManager::class.java)
    private var asked = 0L
    /** Hay alguien leyendo: exploración táctil encendida, o un servicio que ha preguntado hace poco (control por botones o por voz). */
    val live: Boolean get() = manager.isTouchExplorationEnabled || asked != 0L && manager.isEnabled && SystemClock.uptimeMillis() - asked < ASKED_MS

    private val ids = HashMap<String, Int>()
    private val spots = ArrayList<Spot>()
    private var readAt = 0L
    private var focused = NONE
    private var hovered = NONE

    private fun idOf(s: Spot) = ids.getOrPut(s.key) { ids.size + 1 }
    private fun now(): List<Spot> {
        val t = SystemClock.uptimeMillis()
        if (t - readAt > FRESH_MS) { spots.clear(); fill(spots); readAt = SystemClock.uptimeMillis() }
        return spots
    }
    private fun find(id: Int) = now().firstOrNull { idOf(it) == id }

    override fun createAccessibilityNodeInfo(id: Int): AccessibilityNodeInfo? {
        asked = SystemClock.uptimeMillis()
        if (id == HOST_VIEW_ID) {
            val n = AccessibilityNodeInfo(host)
            host.onInitializeAccessibilityNodeInfo(n)
            for (s in now()) n.addChild(host, idOf(s))
            for (k in kids()) n.addChild(k)
            return n
        }
        val s = find(id) ?: return null
        val n = AccessibilityNodeInfo(host, id)
        n.packageName = host.context.packageName
        n.className = if (s.tap != null) "android.widget.Button" else "android.widget.TextView"
        n.setParent(host)
        n.contentDescription = s.text
        n.isEnabled = true; n.isHeading = s.heading; n.isSelected = s.selected
        n.isScreenReaderFocusable = true
        val at = IntArray(2); host.getLocationOnScreen(at)
        val r = Rect(); s.rect.roundOut(r); r.offset(at[0], at[1])
        n.setBoundsInScreen(r)
        val seen = Rect()
        n.isVisibleToUser = host.isShown && host.getGlobalVisibleRect(seen) && Rect.intersects(seen, r)
        if (s.tap != null) { n.isClickable = true; n.addAction(if (s.tapLabel != null) AccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK, s.tapLabel) else AccessibilityAction.ACTION_CLICK) }
        if (s.hold != null) { n.isLongClickable = true; n.addAction(if (s.holdLabel != null) AccessibilityAction(AccessibilityNodeInfo.ACTION_LONG_CLICK, s.holdLabel) else AccessibilityAction.ACTION_LONG_CLICK) }
        if (s.next != null || s.back != null) n.isScrollable = true
        if (s.next != null) n.addAction(AccessibilityAction.ACTION_SCROLL_FORWARD)
        if (s.back != null) n.addAction(AccessibilityAction.ACTION_SCROLL_BACKWARD)
        n.addAction(AccessibilityAction.ACTION_SHOW_ON_SCREEN)
        n.isAccessibilityFocused = focused == id
        n.addAction(if (focused == id) AccessibilityAction.ACTION_CLEAR_ACCESSIBILITY_FOCUS else AccessibilityAction.ACTION_ACCESSIBILITY_FOCUS)
        return n
    }

    override fun performAction(id: Int, action: Int, args: Bundle?): Boolean {
        if (id == HOST_VIEW_ID) return host.performAccessibilityAction(action, args)
        val s = find(id) ?: return false
        when (action) {
            AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS -> return focus(id, s)
            AccessibilityNodeInfo.ACTION_CLEAR_ACCESSIBILITY_FOCUS -> {
                if (focused != id) return false
                focused = NONE; send(id, AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUS_CLEARED, s.text); return true
            }
            AccessibilityAction.ACTION_SHOW_ON_SCREEN.id -> { show(s); return true }
            AccessibilityNodeInfo.ACTION_CLICK -> { (s.tap ?: return false)(); send(id, AccessibilityEvent.TYPE_VIEW_CLICKED, s.text) }
            AccessibilityNodeInfo.ACTION_LONG_CLICK -> { (s.hold ?: return false)(); send(id, AccessibilityEvent.TYPE_VIEW_LONG_CLICKED, s.text) }
            AccessibilityNodeInfo.ACTION_SCROLL_FORWARD -> (s.next ?: return false)()
            AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD -> (s.back ?: return false)()
            else -> return false
        }
        readAt = 0L
        return true
    }

    private fun show(s: Spot) { val r = Rect(); s.rect.roundOut(r); host.requestRectangleOnScreen(r) }

    private fun focus(id: Int, s: Spot): Boolean {
        if (focused == id) return false
        val old = focused
        focused = id
        if (old != NONE) send(old, AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUS_CLEARED, null)
        show(s)
        send(id, AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUSED, s.text)
        return true
    }

    /** El dedo que explora la pantalla; false si debajo no hay nada de lo dibujado a mano (un widget, un hueco). */
    fun hover(e: MotionEvent): Boolean {
        if (!manager.isTouchExplorationEnabled) return false
        val on = if (e.actionMasked == MotionEvent.ACTION_HOVER_EXIT) null else now().firstOrNull { it.rect.contains(e.x, e.y) }
        val id = on?.let { idOf(it) } ?: NONE
        val was = hovered
        if (id != was) {
            hovered = id
            if (on != null) send(id, AccessibilityEvent.TYPE_VIEW_HOVER_ENTER, on.text)
            if (was != NONE) send(was, AccessibilityEvent.TYPE_VIEW_HOVER_EXIT, null)
        }
        return id != NONE || was != NONE
    }

    private var state = ""
    /** Al dibujar, solo con [live]: si [key] cambió, lo que hay es otra cosa. [say] se dice en voz alta; [jump] lleva el foco a lo primero. */
    fun sync(key: String, jump: Boolean, say: () -> String?) {
        if (key == state) return
        val first = state.isEmpty()
        state = key; readAt = 0L
        if (!manager.isEnabled) return
        val e = AccessibilityEvent(AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED)
        e.contentChangeTypes = AccessibilityEvent.CONTENT_CHANGE_TYPE_SUBTREE
        push(e, HOST_VIEW_ID)
        if (first) return
        say(say())
        if (jump) host.post { readAt = 0L; now().firstOrNull()?.let { focus(idOf(it), it) } }
    }

    fun say(text: String?) {
        if (text == null || !live || !manager.isEnabled) return
        val e = AccessibilityEvent(AccessibilityEvent.TYPE_ANNOUNCEMENT)
        e.text.add(text)
        push(e, HOST_VIEW_ID)
    }

    private fun send(id: Int, type: Int, text: String?) {
        if (!manager.isEnabled) return
        val e = AccessibilityEvent(type)
        if (text != null) e.contentDescription = text
        push(e, id)
    }

    private fun push(e: AccessibilityEvent, id: Int) {
        e.packageName = host.context.packageName; e.className = "android.view.View"
        if (id == HOST_VIEW_ID) e.setSource(host) else e.setSource(host, id)
        host.parent?.requestSendAccessibilityEvent(host, e)
    }

    private companion object {
        const val NONE = Int.MIN_VALUE
        const val FRESH_MS = 120L
        const val ASKED_MS = 60_000L
    }
}
