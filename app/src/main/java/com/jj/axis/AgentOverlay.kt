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

    private val d = resources.displayMetrics.density
    private val arrow = Paint(Paint.ANTI_ALIAS_FLAG)
    private val outline = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 1.5f * d; color = Color.BLACK }
    private val label = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 11f * d; typeface = Typeface.DEFAULT_BOLD; color = Color.BLACK }
    private val pill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val hl = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 1.5f * d }
    private val ripplePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 3f * d }
    private val capBg = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xE6070B14.toInt() }
    private val capText = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; textSize = 14f * d }
    private val capStatus = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF5AB0FF.toInt(); textSize = 12f * d; typeface = Typeface.DEFAULT_BOLD }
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
            c.x += (c.tx - c.x) * 0.16f
            c.y += (c.ty - c.y) * 0.16f
            if (c.ripple > 0f) { c.ripple += 0.05f; if (c.ripple > 1f) c.ripple = 0f }
        }
        if (planner.visible && planner.bubble != null) {
            // planner hovers in a small orbit while thinking
            planner.tx = width * 0.5f + cos(t * 2f) * 40f * d
            planner.ty = height * 0.2f + sin(t * 3f) * 20f * d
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
        hl.color = 0x884ADE80.toInt()
        for (r in highlights) canvas.drawRect(r, hl)
        focusRect?.let {
            hl.color = 0xFF5AB0FF.toInt()
            canvas.drawRoundRect(RectF(it), 8 * d, 8 * d, hl)
        }
        for (c in cursors) {
            if (!c.visible) continue
            if (c.ripple > 0f) {
                ripplePaint.color = c.color
                ripplePaint.alpha = ((1f - c.ripple) * 255).toInt()
                canvas.drawCircle(c.x, c.y, 8 * d + c.ripple * 34 * d, ripplePaint)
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
        arrow.color = c.color
        canvas.drawPath(p, arrow)
        canvas.drawPath(p, outline)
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
        val h = 64 * d
        val top = height - h - 56 * d
        val r = RectF(12 * d, top, width - 12 * d, top + h)
        canvas.drawRoundRect(r, 18 * d, 18 * d, capBg)
        // little waveform while active
        if (active) {
            for (i in 0 until 5) {
                val amp = (abs(sin(t * 6f + i)) * 14 + 4) * d
                val x = r.left + 18 * d + i * 6 * d
                capStatus.strokeWidth = 3 * d
                canvas.drawLine(x, r.centerY() - amp / 2, x, r.centerY() + amp / 2, capStatus)
            }
        }
        val textLeft = r.left + 56 * d
        canvas.drawText(status, textLeft, r.top + 24 * d, capStatus)
        val cap = if (caption.length > 46) "…" + caption.takeLast(45) else caption
        canvas.drawText(cap, textLeft, r.top + 46 * d, capText)
    }
}

/** Owns the overlay windows: cursor layer, floating mic bubble, confirm panel. */
class AgentOverlay(private val ctx: Context, private val onBubbleTap: () -> Unit) {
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
        )
    }

    fun showLayer() {
        if (layerAdded) { layer.start(); return }
        val p = overlayParams(false, WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT)
        p.gravity = Gravity.TOP or Gravity.START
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
                colors = intArrayOf(0xFF5AB0FF.toInt(), 0xFF1E3A8A.toInt())
                setStroke((2 * d).toInt(), 0x66FFFFFF)
            }
            alpha = 0.92f
        }
        val p = overlayParams(true, size, size)
        p.gravity = Gravity.TOP or Gravity.START
        val dm = ctx.resources.displayMetrics
        p.x = dm.widthPixels - size - (8 * d).toInt()
        p.y = (dm.heightPixels * 0.45f).toInt()
        var downX = 0f; var downY = 0f; var startX = 0; var startY = 0; var moved = false
        tv.setOnTouchListener { v, e ->
            when (e.action) {
                MotionEvent.ACTION_DOWN -> { downX = e.rawX; downY = e.rawY; startX = p.x; startY = p.y; moved = false }
                MotionEvent.ACTION_MOVE -> {
                    val dx = e.rawX - downX; val dy = e.rawY - downY
                    if (abs(dx) > 12 * d || abs(dy) > 12 * d) moved = true
                    if (moved) {
                        p.x = (startX + dx).toInt(); p.y = (startY + dy).toInt()
                        try { wm.updateViewLayout(v, p) } catch (_: Exception) {}
                    }
                }
                MotionEvent.ACTION_UP -> if (!moved) onBubbleTap()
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
        p.y = (90 * d).toInt()
        p.horizontalMargin = 0.03f
        try { wm.addView(panel, p); confirmView = panel } catch (_: Exception) { onResult(false) }
    }

    fun dismissConfirm() {
        confirmView?.let { try { wm.removeView(it) } catch (_: Exception) {} }
        confirmView = null
    }

    fun destroy() {
        dismissConfirm(); hideBubble()
        layer.stop()
        if (layerAdded) try { wm.removeView(layer) } catch (_: Exception) {}
        layerAdded = false
    }
}
