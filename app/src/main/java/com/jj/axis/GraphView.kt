package com.jj.axis

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Shader
import android.graphics.Typeface
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import kotlin.math.PI
import kotlin.math.acos
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

/**
 * Home screen: a slowly rotating 3D "brain" graph.
 * Center = Axis agent, hubs = groups (Teacher, Trading, ...), nodes = apps, dust = ambience.
 */
class GraphView(ctx: Context) : View(ctx) {

    interface Listener {
        fun onAppTap(app: AppEntry)
        fun onCenterTap()
        fun onCenterLongPress()
        fun onCenterRelease()
    }

    var listener: Listener? = null

    private class P3(var x: Float, var y: Float, var z: Float)
    private class Node(val p: P3, val color: Int, val r: Float, val app: AppEntry?, val label: String?, val hub: Int) {
        var sx = 0f; var sy = 0f; var sz = 0f; var ss = 1f
    }

    private val d = resources.displayMetrics.density
    private val nodes = ArrayList<Node>()
    private val hubs = ArrayList<Node>()
    private val dust = ArrayList<Node>()
    private val dustLinks = ArrayList<Pair<Int, Int>>() // dust index -> hub index

    private var rotY = 0f
    private var rotX = -0.25f
    private var zoom = 1f
    private var spin = 0.0025f
    private var running = false
    var pulse = 0f          // >0 while listening/working, animates the core
    var agentBusy = false

    private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeWidth = 1f * d }
    private val bgPaint = Paint()
    private val star = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val stars = List(90) { floatArrayOf(Random.nextFloat(), Random.nextFloat(), Random.nextFloat() * 6.28f, 0.4f + Random.nextFloat()) }
    private var tGlobal = 0f
    private val dot = Paint(Paint.ANTI_ALIAS_FLAG)
    private val glow = Paint(Paint.ANTI_ALIAS_FLAG)
    private val label = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; textSize = 10f * d; setShadowLayer(4f, 0f, 0f, Color.BLACK) }
    private val hubLabel = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 12f * d; typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL); letterSpacing = 0.08f; setShadowLayer(6f, 0f, 0f, Color.BLACK) }
    private val coreText = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; textSize = 11f * d; typeface = Typeface.DEFAULT_BOLD; textAlign = Paint.Align.CENTER }

    fun setApps(apps: List<AppEntry>) {
        nodes.clear(); hubs.clear(); dust.clear(); dustLinks.clear()
        val rnd = Random(7)
        val groups = Group.values().filter { g -> apps.any { it.group == g } }
        // Spread hubs evenly on a sphere (Fibonacci)
        groups.forEachIndexed { i, g ->
            val dir = fib(i, max(groups.size, 2))
            val hub = Node(P3(dir.x * 0.55f, dir.y * 0.55f, dir.z * 0.55f), g.color, 7f, null, g.title, i)
            hubs.add(hub)
            val members = apps.filter { it.group == g }
            members.forEachIndexed { j, a ->
                // apps scatter on the sphere surface around their hub direction
                val spread = 0.42f + 0.02f * min(members.size, 20)
                val jitter = P3(
                    dir.x + (rnd.nextFloat() - 0.5f) * spread,
                    dir.y + (rnd.nextFloat() - 0.5f) * spread,
                    dir.z + (rnd.nextFloat() - 0.5f) * spread
                )
                val n = norm(jitter)
                val rad = 0.85f + rnd.nextFloat() * 0.15f
                nodes.add(Node(P3(n.x * rad, n.y * rad, n.z * rad), g.color, 4.2f, a, a.label, i))
            }
        }
        // Ambient dust on the outer shell, linked to nearest hub
        repeat(360) {
            val u = rnd.nextFloat(); val v = rnd.nextFloat()
            val th = 2 * PI.toFloat() * u
            val ph = acos(2 * v - 1)
            val p = P3(sin(ph) * cos(th), cos(ph), sin(ph) * sin(th))
            var best = 0; var bd = Float.MAX_VALUE
            hubs.forEachIndexed { hi, h ->
                val dd = dist2(p, h.p); if (dd < bd) { bd = dd; best = hi }
            }
            val col = if (hubs.isEmpty()) 0xFFB9C7E6.toInt() else blend(hubs[best].color, 0xFFB9C7E6.toInt(), 0.55f)
            dust.add(Node(p, col, 1.6f, null, null, best))
            if (rnd.nextFloat() < 0.35f) dustLinks.add(dust.size - 1 to best)
        }
        invalidate()
    }

    private fun fib(i: Int, n: Int): P3 {
        val y = 1 - (i + 0.5f) / n * 2
        val r = sqrt(1 - y * y)
        val th = PI.toFloat() * (3 - sqrt(5f)) * i
        return P3(cos(th) * r, y, sin(th) * r)
    }
    private fun norm(p: P3): P3 { val l = sqrt(p.x * p.x + p.y * p.y + p.z * p.z).coerceAtLeast(0.0001f); return P3(p.x / l, p.y / l, p.z / l) }
    private fun dist2(a: P3, b: P3): Float { val dx = a.x - b.x; val dy = a.y - b.y; val dz = a.z - b.z; return dx * dx + dy * dy + dz * dz }
    private fun blend(a: Int, b: Int, t: Float): Int {
        fun ch(s: Int) = ((((a shr s) and 255) * (1 - t)) + (((b shr s) and 255) * t)).toInt() shl s
        return (0xFF shl 24) or ch(16) or ch(8) or ch(0)
    }

    private fun project(n: Node, cx: Float, cy: Float, radius: Float) {
        val cy1 = cos(rotY); val sy1 = sin(rotY); val cx1 = cos(rotX); val sx1 = sin(rotX)
        val x1 = n.p.x * cy1 + n.p.z * sy1
        val z1 = -n.p.x * sy1 + n.p.z * cy1
        val y1 = n.p.y * cx1 - z1 * sx1
        val z2 = n.p.y * sx1 + z1 * cx1
        val persp = 2.6f / (2.6f - z2)
        n.sx = cx + x1 * radius * persp
        n.sy = cy + y1 * radius * persp
        n.sz = z2
        n.ss = persp
    }

    fun startAnim() { running = true; postInvalidateOnAnimation() }
    fun stopAnim() { running = false }

    override fun onDraw(canvas: Canvas) {
        val cx = width / 2f
        val cy = height * 0.47f
        val radius = min(width, height) * 0.42f * zoom
        rotY += if (agentBusy) spin * 4 else spin
        tGlobal += 0.016f

        // deep-space background: radial vignette + twinkling stars
        bgPaint.shader = RadialGradient(cx, cy, max(width, height) * 0.75f,
            intArrayOf(0xFF0B1630.toInt(), 0xFF070B18.toInt(), 0xFF020308.toInt()), floatArrayOf(0f, 0.55f, 1f), Shader.TileMode.CLAMP)
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), bgPaint)
        for (st in stars) {
            star.alpha = (40 + 90 * (0.5f + 0.5f * sin(tGlobal * st[3] * 2 + st[2]))).toInt()
            canvas.drawCircle(st[0] * width, st[1] * height, 0.9f * d, star)
        }
        if (pulse > 0f) pulse += 0.05f

        for (n in dust) project(n, cx, cy, radius)
        for (n in hubs) project(n, cx, cy, radius)
        for (n in nodes) project(n, cx, cy, radius)

        // links: center->hubs, hubs->apps, hubs->dust
        for (h in hubs) {
            linePaint.color = h.color; linePaint.alpha = 110
            canvas.drawLine(cx, cy, h.sx, h.sy, linePaint)
        }
        for (n in nodes) {
            val h = hubs.getOrNull(n.hub) ?: continue
            linePaint.color = n.color; linePaint.alpha = (60 + 50 * (n.sz + 1) / 2).toInt()
            canvas.drawLine(h.sx, h.sy, n.sx, n.sy, linePaint)
        }
        for ((di, hi) in dustLinks) {
            val a = dust[di]; val h = hubs.getOrNull(hi) ?: continue
            linePaint.color = a.color; linePaint.alpha = (18 + 30 * (a.sz + 1) / 2).toInt()
            canvas.drawLine(h.sx, h.sy, a.sx, a.sy, linePaint)
        }
        // dust
        for (n in dust) {
            dot.color = n.color; dot.alpha = (70 + 150 * (n.sz + 1) / 2).toInt().coerceIn(0, 255)
            canvas.drawCircle(n.sx, n.sy, n.r * d * n.ss, dot)
        }
        // app nodes (back to front)
        val sorted = nodes.sortedBy { it.sz }
        for (n in sorted) {
            dot.color = n.color; dot.alpha = (110 + 145 * (n.sz + 1) / 2).toInt().coerceIn(0, 255)
            canvas.drawCircle(n.sx, n.sy, n.r * d * n.ss, dot)
            if (n.label != null && n.sz > 0.35f && (zoom > 1.25f || n.sz > 0.75f)) {
                label.alpha = (255 * ((n.sz - 0.35f) / 0.65f)).toInt().coerceIn(0, 255)
                canvas.drawText(n.label.take(14), n.sx + 6 * d, n.sy + 3 * d, label)
            }
        }
        // hubs
        for (h in hubs) {
            val hr = h.r * d * h.ss
            glow.shader = RadialGradient(h.sx, h.sy, hr * 4, intArrayOf((h.color and 0x00FFFFFF) or 0x66000000, h.color and 0x00FFFFFF), null, Shader.TileMode.CLAMP)
            canvas.drawCircle(h.sx, h.sy, hr * 4, glow)
            dot.color = h.color
            canvas.drawCircle(h.sx, h.sy, hr, dot)
            hubLabel.color = h.color
            hubLabel.alpha = (120 + 135 * (h.sz + 1) / 2).toInt().coerceIn(0, 255)
            canvas.drawText(h.label ?: "", h.sx + 10 * d, h.sy - 8 * d, hubLabel)
        }
        // core (Axis)
        val beat = if (pulse > 0f) (sin(pulse * 3) * 0.5f + 0.5f) else 0f
        val coreR = (16 + 8 * beat) * d
        glow.shader = RadialGradient(cx, cy, coreR * 3.2f, intArrayOf(0x995AB0FF.toInt(), 0x005AB0FF), null, Shader.TileMode.CLAMP)
        canvas.drawCircle(cx, cy, coreR * 3.2f, glow)
        // orbit rings around the core
        for (i in 0 until 3) {
            ring.strokeWidth = (1.2f - i * 0.3f) * d
            ring.color = 0xFF5AB0FF.toInt(); ring.alpha = 140 - i * 40
            val rr = coreR * (1.7f + i * 0.55f)
            val start = (tGlobal * (60 + i * 35) * (if (i % 2 == 0) 1 else -1)) % 360
            canvas.drawArc(cx - rr, cy - rr, cx + rr, cy + rr, start, 250f - i * 60, false, ring)
        }
        dot.shader = RadialGradient(cx - coreR * 0.3f, cy - coreR * 0.3f, coreR * 1.2f,
            intArrayOf(0xFFCFE9FF.toInt(), 0xFF5AB0FF.toInt(), 0xFF1D4FB8.toInt()), floatArrayOf(0f, 0.45f, 1f), Shader.TileMode.CLAMP)
        canvas.drawCircle(cx, cy, coreR, dot)
        dot.shader = null
        canvas.drawText("A X I S", cx, cy + coreR * 2.9f + 14 * d, coreText)

        if (running) postInvalidateOnAnimation()
    }

    // ---------------- Touch ----------------

    private var dragging = false
    private var coreHeld = false
    private val scaleDet = ScaleGestureDetector(ctx, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScale(detector: ScaleGestureDetector): Boolean {
            zoom = (zoom * detector.scaleFactor).coerceIn(0.7f, 2.6f); return true
        }
    })
    private val gest = GestureDetector(ctx, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent) = true
        override fun onScroll(e1: MotionEvent?, e2: MotionEvent, dx: Float, dy: Float): Boolean {
            if (e2.pointerCount > 1 || coreHeld) return false
            rotY -= dx / (width * 0.5f)
            rotX = (rotX + dy / (height * 0.6f)).coerceIn(-1.2f, 1.2f)
            dragging = true
            return true
        }
        override fun onSingleTapUp(e: MotionEvent): Boolean {
            if (isCenter(e)) { listener?.onCenterTap(); return true }
            hit(e.x, e.y)?.let { n -> n.app?.let { listener?.onAppTap(it) } }
            return true
        }
        override fun onLongPress(e: MotionEvent) {
            if (isCenter(e)) {
                performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
                coreHeld = true
                pulse = 0.01f
                listener?.onCenterLongPress()
            }
        }
    })

    private fun isCenter(e: MotionEvent): Boolean {
        val dx = e.x - width / 2f; val dy = e.y - height * 0.47f
        return dx * dx + dy * dy < (46 * d) * (46 * d)
    }

    private fun hit(x: Float, y: Float): Node? {
        var best: Node? = null; var bd = (28 * d) * (28 * d)
        for (n in nodes) {
            if (n.sz < -0.2f) continue
            val dx = n.sx - x; val dy = n.sy - y
            val dd = dx * dx + dy * dy
            if (dd < bd) { bd = dd; best = n }
        }
        return best
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        scaleDet.onTouchEvent(event)
        gest.onTouchEvent(event)
        if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) {
            dragging = false
            if (coreHeld) { coreHeld = false; pulse = 0f; listener?.onCenterRelease() }
        }
        return true
    }
}
