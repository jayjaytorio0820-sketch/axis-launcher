package com.jj.axis

import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo

data class UiElement(
    val id: Int,
    val node: AccessibilityNodeInfo,
    val bounds: Rect,
    val kind: String,
    val text: String,
    val clickable: Boolean,
    val editable: Boolean,
    val scrollable: Boolean,
    val rid: String = "",
    val state: String = ""
)

/** Turns the accessibility tree into a compact, numbered list the model can act on. */
object ScreenReader {

    fun read(root: AccessibilityNodeInfo?, screenW: Int, screenH: Int, limit: Int = 60): List<UiElement> {
        val out = ArrayList<UiElement>()
        if (root == null) return out
        val screen = Rect(0, 0, screenW, screenH)
        fun walk(n: AccessibilityNodeInfo?, depth: Int) {
            if (n == null || out.size >= limit || depth > 40) return
            if (!n.isVisibleToUser) return
            val r = Rect(); n.getBoundsInScreen(r)
            val text = (n.text?.toString() ?: "").trim()
            val desc = (n.contentDescription?.toString() ?: "").trim()
            val hint = if (android.os.Build.VERSION.SDK_INT >= 26) (n.hintText?.toString() ?: "").trim() else ""
            val label = listOf(text, desc, hint).filter { it.isNotEmpty() }.distinct().joinToString(" | ")
            val clickable = n.isClickable || n.isLongClickable
            val editable = n.isEditable
            val scrollable = n.isScrollable
            val useful = clickable || editable || scrollable || label.isNotEmpty()
            if (useful && r.width() > 2 && r.height() > 2 && Rect.intersects(r, screen)) {
                val cls = n.className?.toString()?.substringAfterLast('.') ?: "View"
                val rid = n.viewIdResourceName?.substringAfter(":id/")?.take(40) ?: ""
                val st = buildList {
                    if (n.isCheckable) add(if (n.isChecked) "checked" else "unchecked")
                    if (n.isSelected) add("selected")
                    if (!n.isEnabled) add("disabled")
                    if (n.isFocused) add("focused")
                }.joinToString(",")
                out.add(UiElement(out.size, n, r, cls, label.take(50), clickable, editable, scrollable, rid, st))
            }
            for (i in 0 until n.childCount) walk(n.getChild(i), depth + 1)
        }
        walk(root, 0)
        return out
    }

    /** A fingerprint of the screen, to tell if an action changed anything. */
    fun signature(pkg: String, els: List<UiElement>): Int =
        (pkg + "|" + els.joinToString("|") { it.text + it.rid + it.state + it.bounds.top / 40 }).hashCode()

    fun describe(els: List<UiElement>): String {
        if (els.isEmpty()) return "(walang nababasang elemento sa screen)"
        val sb = StringBuilder()
        for (e in els) {
            sb.append('[').append(e.id).append("] ").append(e.kind)
            if (e.text.isNotEmpty()) sb.append(" \"").append(e.text.replace("\n", " ")).append('"')
            if (e.rid.isNotEmpty()) sb.append(" #").append(e.rid)
            if (e.state.isNotEmpty()) sb.append(" [").append(e.state).append(']')
            val flags = buildList {
                if (e.clickable) add("click")
                if (e.editable) add("edit")
                if (e.scrollable) add("scroll")
            }
            if (flags.isNotEmpty()) sb.append(" (").append(flags.joinToString(",")).append(')')
            sb.append(" @").append(e.bounds.centerX()).append(',').append(e.bounds.centerY()).append('\n')
        }
        return sb.toString()
    }

    /** Walk up to the nearest clickable ancestor (many apps put the click on a parent). */
    fun clickableTarget(n: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        var cur: AccessibilityNodeInfo? = n
        var hops = 0
        while (cur != null && hops < 6) {
            if (cur.isClickable) return cur
            cur = cur.parent; hops++
        }
        return null
    }
}
