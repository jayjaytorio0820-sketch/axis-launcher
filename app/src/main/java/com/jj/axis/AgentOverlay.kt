package com.jj.axis

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

/** One visible agent cursor on screen. */
class AgentCursor(val name: String, val color: Int) {
    var x = 0f; var y = 0f
    var tx = 0f; var ty = 0f
    var visible = false
    var bubble: String? = null
    var ripple = 0f   // 0 = none, >0 animating
    val trail = ArrayDeque<Pair<Float, Float>>()
}

/**
 * Full-screen, NON-touchable overlay that draws the agents' cursors, highlights,
 * ripples and the caption bar. Touches pass straight through to the app below.
 */
@SuppressLint("ViewConstructor")
class CursorLayer(ctx: Context) : View(ctx) {
    val reader = AgentCursor("Reader", 0xFF4ADE80.toInt())
    val planner = AgentCursor("Planner", 0xFFF5C542.toInt())
    val clicker = AgentCursor("Axis", 0xFF5AB0FF.toInt())
    private val cursors = listOf(reader, planner, clicker)

    var highlights: List<Rect> = emptyList()
    var focusRect: Rect? = null
    var caption: String = ""
    var status: String = ""
    var active = false
    var level = 0f   // live mic level 0..1 while recording

    private val d = resources.displayMetrics.density
    private val arrow = Paint(Paint.ANTI_ALIAS_FLAG)
    private val outline = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 1.2f * d; color = 0xE6FFFFFF.toInt() }
    private val glowDot = Paint(Paint.ANTI_ALIAS_FLAG)
    private val capBorder = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 1f * d }
    private val label = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 11f * d; typeface = Typeface.DEFAULT_BOLD; color = Color.BLACK }
    private val pill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val hl = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 1.5f * d }
    private val ripplePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 3f * d }
    private val capBg = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xD90A0F1C.toInt() }
    private val capText = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; textSize = 12f * d }
    private val capStatus = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF5AB0FF.toInt(); textSize = 10f * d; typeface = Typeface.DEFAULT_BOLD }
    private val bubbleText = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; textSize = 11f * d }
    private val bubbleBg = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xE6101624.toInt() }
    private var t = 0f

    private val ticker = ValueAnimator.ofFloat(0f, 1f).apply {
        duration = 1000
        repeatCount = ValueAnimator.INFINITE
        addUpdateListener { step() }
    }

    fun start() { if (!ticker.isStarted) ticker.start() }
    fun stop() { ticker.cancel() }

    private fun step() {
        t += 0.016f
        for (c in cursors) {
            if (c.visible) { c.trail.addFirst(c.x to c.y); while (c.trail.size > 7) c.trail.removeLast() }
            c.x += (c.tx - c.x) * 0.28f
            c.y += (c.ty - c.y) * 0.28f
            if (kotlin.math.abs(c.tx - c.x) < 1.2f && kotlin.math.abs(c.ty - c.y) < 1.2f) { c.x = c.tx; c.y = c.ty }
            if (c.ripple > 0f) { c.ripple += 0.05f; if (c.ripple > 1f) c.ripple = 0f }
        }
        if (planner.visible && planner.bubble != null) {
            // planner hovers in a small orbit while thinking
            planner.tx = width * 0.5f + cos(t * 2f) * 40f * d
            planner.ty = height * 0.22f + sin(t * 3f) * 20f * d
        }
        invalidate()
        if (!active && cursors.none { it.visible } && caption.isEmpty()) stop()
    }

    fun placeAll(cx: Float, cy: Float) {
        for ((i, c) in cursors.withIndex()) {
            c.x = cx + (i - 1) * 30 * d; c.y = cy
            c.tx = c.x; c.ty = c.y
        }
    }

    override fun onDraw(canvas: Canvas) {
        // element highlights (what Reader is scanning)
        hl.color = 0x554ADE80.toInt()
        for (r in highlights) canvas.drawRoundRect(RectF(r), 6 * d, 6 * d, hl)
        focusRect?.let {
            hl.color = 0xFF5AB0FF.toInt()
            hl.setShadowLayer(8 * d, 0f, 0f, 0xFF5AB0FF.toInt())
            val L = 12 * d
            val r = RectF(it)
            canvas.drawLine(r.left, r.top, r.left + L, r.top, hl); canvas.drawLine(r.left, r.top, r.left, r.top + L, hl)
            canvas.drawLine(r.right, r.top, r.right - L, r.top, hl); canvas.drawLine(r.right, r.top, r.right, r.top + L, hl)
            canvas.drawLine(r.left, r.bottom, r.left + L, r.bottom, hl); canvas.drawLine(r.left, r.bottom, r.left, r.bottom - L, hl)
            canvas.drawLine(r.right, r.bottom, r.right - L, r.bottom, hl); canvas.drawLine(r.right, r.bottom, r.right, r.bottom - L, hl)
            hl.clearShadowLayer()
        }
        for (c in cursors) {
            if (!c.visible) continue
            if (c.ripple > 0f) {
                ripplePaint.color = c.color
                ripplePaint.alpha = ((1f - c.ripple) * 255).toInt()
                canvas.drawCircle(c.x, c.y, 6 * d + c.ripple * 30 * d, ripplePaint)
                ripplePaint.alpha = ((1f - c.ripple) * 140).toInt()
                canvas.drawCircle(c.x, c.y, 2 * d + c.ripple * 16 * d, ripplePaint)
            }
            drawArrow(canvas, c)
            c.bubble?.let { drawBubble(canvas, c, it) }
        }
        if (caption.isNotEmpty() || status.isNotEmpty()) drawCaption(canvas)
    }

    private fun drawArrow(canvas: Canvas, c: AgentCursor) {
        val s = d * 1.1f
        val p = Path().apply {
            moveTo(c.x, c.y)
            lineTo(c.x, c.y + 18 * s)
            lineTo(c.x + 5 * s, c.y + 13.5f * s)
            lineTo(c.x + 9 * s, c.y + 21 * s)
            lineTo(c.x + 12 * s, c.y + 19.5f * s)
            lineTo(c.x + 8 * s, c.y + 12 * s)
            lineTo(c.x + 14 * s, c.y + 12 * s)
            close()
        }
        // motion trail
        var a = 90
        for ((tx, ty) in c.trail) {
            glowDot.color = c.color; glowDot.alpha = a
            canvas.drawCircle(tx, ty, 3.2f * d * (a / 90f), glowDot)
            a = (a * 0.72f).toInt()
        }
        // soft glow under the arrow, then the arrow; the TIP is exactly at (x, y)
        arrow.color = c.color
        arrow.setShadowLayer(10 * d, 0f, 0f, c.color)
        canvas.drawPath(p, arrow)
        arrow.clearShadowLayer()
        canvas.drawPath(p, outline)
        // precise target dot at the tip
        glowDot.color = Color.WHITE; glowDot.alpha = 230
        canvas.drawCircle(c.x, c.y, 1.8f * d, glowDot)
        // name tag
        val w = label.measureText(c.name) + 12 * d
        val r = RectF(c.x + 14 * s, c.y + 16 * s, c.x + 14 * s + w, c.y + 16 * s + 18 * d)
        pill.color = c.color
        canvas.drawRoundRect(r, 9 * d, 9 * d, pill)
        canvas.drawText(c.name, r.left + 6 * d, r.bottom - 5 * d, label)
    }

    private fun drawBubble(canvas: Canvas, c: AgentCursor, text: String) {
        val txt = if (text.length > 42) text.take(41) + "…" else text
        val w = bubbleText.measureText(txt) + 16 * d
        var left = c.x + 18 * d
        if (left + w > width - 8 * d) left = width - 8 * d - w
        val top = c.y - 30 * d
        val r = RectF(left, top, left + w, top + 22 * d)
        canvas.drawRoundRect(r, 11 * d, 11 * d, bubbleBg)
        canvas.drawText(txt, r.left + 8 * d, r.bottom - 7 * d, bubbleText)
    }

    private fun drawCaption(canvas: Canvas) {
        // compact subtitle bar at the TOP (just under the status bar)
        val h = 40 * d
        val top = 34 * d
        val r = RectF(16 * d, top, width - 16 * d, top + h)
        canvas.drawRoundRect(r, 20 * d, 20 * d, capBg)
        capBorder.shader = android.graphics.LinearGradient(r.left, r.top, r.right, r.bottom,
            intArrayOf(0xAA5AB0FF.toInt(), 0x33FFFFFF, 0xAAF5C542.toInt()), null, android.graphics.Shader.TileMode.CLAMP)
        canvas.drawRoundRect(r, 20 * d, 20 * d, capBorder)
        // little waveform while active
        if (active) {
            for (i in 0 until 5) {
                val live = if (level > 0.01f) level * (0.6f + 0.4f * abs(sin(t * 9f + i * 1.3f))) * 16 else abs(sin(t * 6f + i)) * 9
                val amp = (live + 3) * d
                val x = r.left + 14 * d + i * 4.5f * d
                capStatus.strokeWidth = 2.2f * d
                canvas.drawLine(x, r.centerY() - amp / 2, x, r.centerY() + amp / 2, capStatus)
            }
        }
        val textLeft = r.left + (if (active) 42 else 16) * d
        val maxW = r.right - textLeft - 12 * d
        canvas.drawText(fit(status, capStatus, maxW, false), textLeft, r.top + 16 * d, capStatus)
        canvas.drawText(fit(caption, capText, maxW, true), textLeft, r.top + 32 * d, capText)
    }

    /** Shorten text to fit the bar (keep the end for captions, the start for status). */
    private fun fit(s: String, p: Paint, maxW: Float, keepEnd: Boolean): String {
        if (p.measureText(s) <= maxW) return s
        var t = s
        while (t.length > 1 && p.measureText("…$t") > maxW) t = if (keepEnd) t.drop(1) else t.dropLast(1)
        return if (keepEnd) "…$t" else "$t…"
    }
}

/** Owns the overlay windows: cursor layer, floating mic bubble, confirm panel. */
class AgentOverlay(
    private val ctx: Context,
    private val onBubbleTap: () -> Unit,
    private val onHoldStart: () -> Unit = {},
    private val onHoldEnd: () -> Unit = {}
) {
    private val wm = ctx.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val d = ctx.resources.displayMetrics.density
    val layer = CursorLayer(ctx)
    private var layerAdded = false
    private var bubble: TextView? = null
    private var confirmView: View? = null

    private fun overlayParams(touchable: Boolean, w: Int, h: Int): WindowManager.LayoutParams {
        var flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
        if (!touchable) flags = flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        return WindowManager.LayoutParams(
            w, h,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            flags,
            PixelFormat.TRANSLUCENT
        ).apply {
            if (android.os.Build.VERSION.SDK_INT >= 30) layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            else if (android.os.Build.VERSION.SDK_INT >= 28) layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        }
    }

    fun showLayer() {
        if (layerAdded) { layer.start(); return }
        val p = overlayParams(false, WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT)
        p.gravity = Gravity.TOP or Gravity.START
        p.x = 0; p.y = 0
        try { wm.addView(layer, p); layerAdded = true } catch (_: Exception) {}
        layer.post { layer.placeAll(layer.width / 2f, layer.height * 0.75f) }
        layer.start()
    }

    fun hideLayerSoon() {
        layer.postDelayed({
            if (!layer.active) {
                layer.reader.visible = false; layer.planner.visible = false; layer.clicker.visible = false
                layer.highlights = emptyList(); layer.focusRect = null
                layer.caption = ""; layer.status = ""
                layer.invalidate()
            }
        }, 3500)
    }

    @SuppressLint("ClickableViewAccessibility", "SetTextI18n")
    fun showBubble() {
        if (bubble != null) return
        val size = (56 * d).toInt()
        val tv = TextView(ctx).apply {
            text = "◉"
            textSize = 22f
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                gradientType = GradientDrawable.RADIAL_GRADIENT
                gradientRadius = 34 * d
                colors = intArrayOf(0xFF8FD0FF.toInt(), 0xFF2B6CE0.toInt(), 0xFF0B1E4D.toInt())
                setStroke((2 * d).toInt(), 0x66FFFFFF)
            }
            alpha = 0.92f
        }
        val p = overlayParams(true, size, size)
        p.gravity = Gravity.TOP or Gravity.START
        val dm = ctx.resources.displayMetrics
        p.x = dm.widthPixels - size - (8 * d).toInt()
        p.y = (dm.heightPixels * 0.45f).toInt()
        // HOLD = push-to-talk (mic on while pressed), quick TAP = stop/hint, DRAG quickly = move bubble
        var downX = 0f; var downY = 0f; var startX = 0; var startY = 0; var moved = false; var holding = false
        val holdRunnable = Runnable {
            if (!moved) {
                holding = true
                tv.animate().scaleX(1.25f).scaleY(1.25f).setDuration(120).start()
                tv.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
                onHoldStart()
            }
        }
        tv.setOnTouchListener { v, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = e.rawX; downY = e.rawY; startX = p.x; startY = p.y; moved = false; holding = false
                    v.postDelayed(holdRunnable, 180)
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = e.rawX - downX; val dy = e.rawY - downY
                    if (!holding && (abs(dx) > 12 * d || abs(dy) > 12 * d)) { moved = true; v.removeCallbacks(holdRunnable) }
                    if (moved && !holding) {
                        p.x = (startX + dx).toInt(); p.y = (startY + dy).toInt()
                        try { wm.updateViewLayout(v, p) } catch (_: Exception) {}
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    v.removeCallbacks(holdRunnable)
                    if (holding) {
                        holding = false
                        tv.animate().scaleX(1f).scaleY(1f).setDuration(120).start()
                        onHoldEnd()
                    } else if (!moved && e.actionMasked == MotionEvent.ACTION_UP) {
                        onBubbleTap()
                    }
                }
            }
            true
        }
        try { wm.addView(tv, p); bubble = tv } catch (_: Exception) {}
    }

    fun setBubbleListening(listening: Boolean, running: Boolean) {
        bubble?.text = when {
            listening -> "🎙"
            running -> "■"
            else -> "◉"
        }
    }

    fun setBubbleWake(on: Boolean) {
        val b = bubble ?: return
        (b.background as? GradientDrawable)?.setStroke(((if (on) 3 else 2) * d).toInt(), if (on) 0xFF4ADE80.toInt() else 0x66FFFFFF)
        if (on && b.text == "◉") b.text = "◉"
    }

    fun hideBubble() {
        bubble?.let { try { wm.removeView(it) } catch (_: Exception) {} }
        bubble = null
    }

    @SuppressLint("SetTextI18n")
    fun askConfirm(message: String, onResult: (Boolean) -> Unit) {
        dismissConfirm()
        val panel = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((18 * d).toInt(), (16 * d).toInt(), (18 * d).toInt(), (12 * d).toInt())
            background = GradientDrawable().apply {
                cornerRadius = 20 * d
                setColor(0xF2101624.toInt())
                setStroke((1 * d).toInt(), 0xFF5AB0FF.toInt())
            }
        }
        val title = TextView(ctx).apply {
            text = "Axis: Gagawin ko na ba ito?"
            setTextColor(0xFF5AB0FF.toInt()); textSize = 13f; typeface = Typeface.DEFAULT_BOLD
        }
        val msg = TextView(ctx).apply {
            text = message; setTextColor(Color.WHITE); textSize = 15f
            setPadding(0, (6 * d).toInt(), 0, (10 * d).toInt())
        }
        val row = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.END }
        val no = Button(ctx).apply { text = "Cancel" }
        val yes = Button(ctx).apply { text = "Go" }
        row.addView(no); row.addView(yes)
        panel.addView(title); panel.addView(msg); panel.addView(row)
        no.setOnClickListener { dismissConfirm(); onResult(false) }
        yes.setOnClickListener { dismissConfirm(); onResult(true) }
        val p = overlayParams(true, WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.WRAP_CONTENT)
        p.gravity = Gravity.TOP
        p.y = (84 * d).toInt()
        p.horizontalMargin = 0.03f
        try { wm.addView(panel, p); confirmView = panel } catch (_: Exception) { onResult(false) }
    }

    private var answerView: View? = null

    /** A readable card for longer answers (notes, memory, screen explanations). */
    fun showAnswer(title: String, body: String) {
        dismissAnswer()
        val card = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((18 * d).toInt(), (14 * d).toInt(), (18 * d).toInt(), (10 * d).toInt())
            background = GradientDrawable().apply {
                cornerRadius = 22 * d
                setColor(0xF20A0F1C.toInt())
                setStroke((1 * d).toInt(), 0x885AB0FF.toInt())
            }
        }
        card.addView(TextView(ctx).apply { text = title; setTextColor(0xFF5AB0FF.toInt()); textSize = 14f; typeface = Typeface.DEFAULT_BOLD })
        val sv = android.widget.ScrollView(ctx)
        sv.addView(TextView(ctx).apply { text = body; setTextColor(Color.WHITE); textSize = 15f; setLineSpacing(0f, 1.2f); setPadding(0, (8 * d).toInt(), 0, (8 * d).toInt()) })
        card.addView(sv, LinearLayout.LayoutParams(-1, 0, 1f))
        card.addView(Button(ctx).apply { text = "Isara"; setOnClickListener { dismissAnswer() } }, LinearLayout.LayoutParams(-2, -2).apply { gravity = Gravity.END })
        val p = overlayParams(true, WindowManager.LayoutParams.MATCH_PARENT, (ctx.resources.displayMetrics.heightPixels * 0.5f).toInt())
        p.gravity = Gravity.TOP
        p.y = (84 * d).toInt()
        p.horizontalMargin = 0.03f
        try { wm.addView(card, p); answerView = card } catch (_: Exception) {}
        card.postDelayed({ if (answerView === card) dismissAnswer() }, 45_000)
    }

    fun dismissAnswer() {
        answerView?.let { try { wm.removeView(it) } catch (_: Exception) {} }
        answerView = null
    }

    fun dismissConfirm() {
        confirmView?.let { try { wm.removeView(it) } catch (_: Exception) {} }
        confirmView = null
    }

    fun destroy() {
        dismissConfirm(); dismissAnswer(); hideBubble()
        layer.stop()
        if (layerAdded) try { wm.removeView(layer) } catch (_: Exception) {}
        layerAdded = false
    }
}
