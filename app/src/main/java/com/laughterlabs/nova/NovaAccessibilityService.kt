package com.laughterlabs.nova

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Color
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.TextView

/**
 * The "hands" of Boba. Once you switch it on in Settings > Accessibility,
 * Boba can see what's on screen and tap, type, scroll and navigate in ANY app.
 */
class NovaAccessibilityService : AccessibilityService() {

    companion object {
        @Volatile var instance: NovaAccessibilityService? = null
            private set
        @Volatile private var whatsappSendUntil = 0L

        /** After Boba opens a WhatsApp chat with text filled in, press Send automatically for 10 seconds. */
        fun armWhatsAppSend() { whatsappSendUntil = System.currentTimeMillis() + 10_000 }
    }

    override fun onServiceConnected() { instance = this }
    override fun onUnbind(intent: android.content.Intent?): Boolean { instance = null; return super.onUnbind(intent) }
    override fun onDestroy() { instance = null; super.onDestroy() }
    override fun onInterrupt() {}

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        lastChange = System.currentTimeMillis()
        val pkg = event?.packageName?.toString() ?: return
        if (System.currentTimeMillis() < whatsappSendUntil && pkg.startsWith("com.whatsapp")) {
            if (pressWhatsAppSend(pkg)) whatsappSendUntil = 0
        }
    }

    private fun pressWhatsAppSend(pkg: String): Boolean {
        val root = rootInActiveWindow ?: return false
        val byId = root.findAccessibilityNodeInfosByViewId("$pkg:id/send").firstOrNull { it.isVisibleToUser }
        if (byId != null && click(byId)) return true
        val byDesc = root.findAccessibilityNodeInfosByText("Send")
            .firstOrNull { it.isVisibleToUser && it.contentDescription?.toString().equals("Send", ignoreCase = true) }
        return byDesc != null && click(byDesc)
    }

    // ---------------------------------------------------------------- eyes and hands for the Agent

    class UiNode(val node: AccessibilityNodeInfo, val label: String) {
        private val seen = node.text?.toString() to node.contentDescription?.toString()
        /** Lists reuse their rows, so make sure this is still the same button before pressing it. */
        fun stillSame() = node.refresh() && seen == (node.text?.toString() to node.contentDescription?.toString())
    }

    @Volatile private var lastChange = 0L
    @Volatile private var nodes: List<UiNode> = emptyList()

    fun currentPackage() = rootInActiveWindow?.packageName?.toString() ?: ""
    fun node(id: Int) = nodes.getOrNull(id - 1)

    /** The current screen as short numbered lines. Password boxes are never included. */
    fun describeScreen(): String {
        val root = rootInActiveWindow ?: return "(screen not readable, use wait)"
        val found = mutableListOf<UiNode>()
        val out = StringBuilder()
        fun own(n: AccessibilityNodeInfo) =
            (n.text ?: n.contentDescription ?: if (n.isEditable) n.hintText else null)?.toString()?.trim().orEmpty()
        fun inside(n: AccessibilityNodeInfo, depth: Int = 0): String {
            if (n.isPassword) return ""
            val s = own(n)
            if (s.isNotEmpty() || depth > 5) return s
            return (0 until n.childCount).mapNotNull { n.getChild(it) }.map { inside(it, depth + 1) }
                .filter { it.isNotEmpty() }.joinToString(" ").take(120)
        }
        fun walk(n: AccessibilityNodeInfo?, inButton: Boolean) {
            if (n == null || !n.isVisibleToUser || out.length > 7000) return
            if (n.isPassword) { out.append("password box (only the user may fill it)\n"); return }
            var button = inButton
            when {
                n.isEditable -> {
                    val l = own(n).replace('\n', ' ').take(120)
                    found += UiNode(n, l); out.append("[${found.size}] text box \"$l\"${if (n.isFocused) " focused" else ""}\n")
                }
                n.isClickable || n.isCheckable -> {
                    val l = inside(n).ifEmpty { n.viewIdResourceName?.substringAfter('/')?.replace('_', ' ').orEmpty() }.replace('\n', ' ').take(120)
                    if (l.isNotEmpty()) {
                        found += UiNode(n, l)
                        out.append("[${found.size}] button \"$l\"${if (n.isCheckable) (if (n.isChecked) " on" else " off") else ""}\n")
                        button = true
                    }
                }
                !inButton -> own(n).takeIf { it.isNotEmpty() }?.let { out.append("text \"${it.replace('\n', ' ').take(200)}\"\n") }
            }
            for (i in 0 until n.childCount) walk(n.getChild(i), button)
        }
        walk(root, false)
        nodes = found
        return out.toString().ifBlank { "(empty screen, use wait)" }
    }

    fun tapNode(n: UiNode) = n.stillSame() && click(n.node)

    fun typeInto(n: UiNode, text: String, submit: Boolean): Boolean {
        val f = n.node
        if (!f.refresh() || f.isPassword) return false
        f.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        val args = Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text) }
        if (!f.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)) return false
        if (!submit) return true
        Thread.sleep(150)
        return Build.VERSION.SDK_INT >= 30 &&
            f.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
    }

    /** Waits only as long as the screen is still moving, so fast phones go fast. */
    fun waitUntilStill(min: Long) {
        val start = System.currentTimeMillis()
        Thread.sleep(min)
        while (System.currentTimeMillis() - start < 1500 && System.currentTimeMillis() - lastChange < 200) Thread.sleep(60)
    }

    // ---- small bar on top of every app: what Boba is doing, tap to STOP

    private val ui = Handler(Looper.getMainLooper())
    private var bar: TextView? = null

    fun banner(text: String) = ui.post {
        val b = bar ?: TextView(this).apply {
            setTextColor(Color.WHITE)
            textSize = 15f
            setPadding(48, 28, 48, 28)
            background = GradientDrawable().apply { cornerRadius = 80f; setColor(Color.parseColor("#E6B91C1C")) }
            setOnClickListener { Agent.stop() }
            val lp = WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE, PixelFormat.TRANSLUCENT,
            ).apply { gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL; y = 90 }
            getSystemService(WindowManager::class.java).addView(this, lp)
            bar = this
        }
        b.text = "$text  |  STOP"
    }

    fun hideBanner() = ui.post {
        bar?.let { getSystemService(WindowManager::class.java).removeView(it) }
        bar = null
    }

    // ---------------------------------------------------------------- public abilities

    /** "tap Send", "click Login": finds the text on screen and taps it. */
    fun clickText(text: String): Boolean {
        val root = rootInActiveWindow ?: return false
        val matches = root.findAccessibilityNodeInfosByText(text).filter { it.isVisibleToUser }
        val best = matches.firstOrNull {
            it.text?.toString().equals(text, true) || it.contentDescription?.toString().equals(text, true)
        } ?: matches.firstOrNull() ?: return false
        return click(best)
    }

    /** Types into the focused text box (or the first box on screen). */
    fun typeText(text: String): Boolean {
        val root = rootInActiveWindow ?: return false
        val field = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) ?: findFirst(root) { it.isEditable } ?: return false
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        }
        return field.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
    }

    /** Swipes the screen like a finger would. */
    fun scroll(down: Boolean) {
        val dm = resources.displayMetrics
        val x = dm.widthPixels / 2f
        val from = dm.heightPixels * if (down) 0.75f else 0.30f
        val to = dm.heightPixels * if (down) 0.30f else 0.75f
        swipe(x, from, x, to)
    }

    /** All readable text on the current screen, for "read the screen". */
    fun screenText(): String {
        val root = rootInActiveWindow ?: return ""
        val out = StringBuilder()
        fun walk(n: AccessibilityNodeInfo?) {
            if (n == null || out.length > 500) return
            val t = n.text?.toString() ?: n.contentDescription?.toString()
            if (!t.isNullOrBlank() && n.isVisibleToUser) out.append(t.trim()).append(". ")
            for (i in 0 until n.childCount) walk(n.getChild(i))
        }
        walk(root)
        return out.toString().take(500)
    }

    // ---------------------------------------------------------------- low level

    private fun click(node: AccessibilityNodeInfo): Boolean {
        var n: AccessibilityNodeInfo? = node
        while (n != null) {
            if (n.isClickable && n.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true
            n = n.parent
        }
        // Nothing clickable in the tree: tap the exact spot on screen instead.
        val r = Rect().also { node.getBoundsInScreen(it) }
        if (r.isEmpty) return false
        tap(r.exactCenterX(), r.exactCenterY())
        return true
    }

    private fun findFirst(n: AccessibilityNodeInfo?, test: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo? {
        if (n == null) return null
        if (test(n)) return n
        for (i in 0 until n.childCount) findFirst(n.getChild(i), test)?.let { return it }
        return null
    }

    private fun tap(x: Float, y: Float) {
        val p = Path().apply { moveTo(x, y) }
        dispatchGesture(GestureDescription.Builder().addStroke(GestureDescription.StrokeDescription(p, 0, 60)).build(), null, null)
    }

    private fun swipe(x1: Float, y1: Float, x2: Float, y2: Float) {
        val p = Path().apply { moveTo(x1, y1); lineTo(x2, y2) }
        dispatchGesture(GestureDescription.Builder().addStroke(GestureDescription.StrokeDescription(p, 0, 320)).build(), null, null)
    }
}
