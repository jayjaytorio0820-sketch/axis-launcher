package com.jj.axis

import android.app.Activity
import android.content.ContentValues
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.provider.MediaStore
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.sin

/** One stroke on the canvas (points in view pixels). */
class Stroke(val color: Int, val width: Float, val fill: Int? = null) {
    val pts = ArrayList<Float>()   // x0,y0,x1,y1,...
    var text: String? = null
    var textSize = 0f
    fun path(): Path {
        val p = Path()
        if (pts.size >= 2) {
            p.moveTo(pts[0], pts[1])
            var i = 2
            while (i + 1 < pts.size) { p.lineTo(pts[i], pts[i + 1]); i += 2 }
        }
        return p
    }
}

/** The drawing surface: you draw with your finger, Axis draws stroke by stroke with its cursor. */
class DrawView(ctx: android.content.Context) : View(ctx) {
    val strokes = ArrayList<Stroke>()
    var color = Color.BLACK
    var brush = 8f
    var eraser = false
    var cursorX = -1f; var cursorY = -1f
    private val d = resources.displayMetrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL) }
    private val cur = Paint(Paint.ANTI_ALIAS_FLAG)
    private var current: Stroke? = null

    /** The square drawing area that Axis's 0–1000 coordinates map onto. */
    fun board(): RectF {
        val s = min(width, height) - 24 * d
        val l = (width - s) / 2f; val t = (height - s) / 2f
        return RectF(l, t, l + s, t + s)
    }

    override fun onDraw(c: Canvas) {
        c.drawColor(Color.WHITE)
        for (s in strokes) drawStroke(c, s)
        if (cursorX >= 0) drawCursor(c)
    }

    private fun drawStroke(c: Canvas, s: Stroke) {
        s.text?.let {
            textPaint.color = s.color; textPaint.textSize = s.textSize
            if (s.pts.size >= 2) c.drawText(it, s.pts[0], s.pts[1], textPaint)
            return
        }
        val p = s.path()
        s.fill?.let { fillPaint.color = it; c.drawPath(p, fillPaint) }
        paint.color = s.color; paint.strokeWidth = s.width
        if (s.pts.size == 2) c.drawPoint(s.pts[0], s.pts[1], paint) else c.drawPath(p, paint)
    }

    private fun drawCursor(c: Canvas) {
        val x = cursorX; val y = cursorY; val k = d * 1.1f
        val p = Path().apply {
            moveTo(x, y); lineTo(x, y + 18 * k); lineTo(x + 5 * k, y + 13.5f * k); lineTo(x + 9 * k, y + 21 * k)
            lineTo(x + 12 * k, y + 19.5f * k); lineTo(x + 8 * k, y + 12 * k); lineTo(x + 14 * k, y + 12 * k); close()
        }
        cur.style = Paint.Style.FILL; cur.color = 0xFF5AB0FF.toInt(); cur.setShadowLayer(8 * d, 0f, 0f, 0xFF5AB0FF.toInt())
        c.drawPath(p, cur); cur.clearShadowLayer()
        cur.style = Paint.Style.STROKE; cur.strokeWidth = 1.2f * d; cur.color = Color.WHITE
        c.drawPath(p, cur)
        cur.style = Paint.Style.FILL; cur.color = 0xFF5AB0FF.toInt()
        val tag = "Axis"; cur.textSize = 11 * d
        val w = cur.measureText(tag) + 12 * d
        c.drawRoundRect(RectF(x + 15 * k, y + 16 * k, x + 15 * k + w, y + 16 * k + 18 * d), 9 * d, 9 * d, cur)
        cur.color = Color.WHITE; c.drawText(tag, x + 15 * k + 6 * d, y + 16 * k + 13 * d, cur)
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                current = Stroke(if (eraser) Color.WHITE else color, if (eraser) brush * 3 else brush).also { it.pts.add(e.x); it.pts.add(e.y); strokes.add(it) }
            }
            MotionEvent.ACTION_MOVE -> { current?.pts?.add(e.x); current?.pts?.add(e.y) }
            MotionEvent.ACTION_UP -> current = null
        }
        invalidate(); return true
    }

    fun render(): Bitmap {
        val b = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val c = Canvas(b); val cx = cursorX; cursorX = -1f; draw(c); cursorX = cx
        return b
    }
}

class CanvasActivity : Activity() {
    companion object { @Volatile var current: CanvasActivity? = null }

    private lateinit var view: DrawView
    private lateinit var status: TextView
    private val scope = MainScope()
    private var drawJob: Job? = null
    private val d by lazy { resources.displayMetrics.density }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Store.init(this)
        current = this
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(0xFF070B18.toInt()) }

        // header
        root.addView(TextView(this).apply {
            text = "Axis Canvas"; setTextColor(Color.WHITE); textSize = 22f; typeface = Typeface.create("sans-serif-light", Typeface.NORMAL)
            setPadding((18 * d).toInt(), (36 * d).toInt(), 0, (4 * d).toInt())
        })
        status = TextView(this).apply { setTextColor(0xFF9FB4D9.toInt()); textSize = 13f; setPadding((18 * d).toInt(), 0, (18 * d).toInt(), (8 * d).toInt()); text = "Gumuhit gamit ang daliri, o ipaguhit kay Axis." }
        root.addView(status)

        view = DrawView(this)
        val frame = FrameLayout(this).apply { setPadding((10 * d).toInt(), 0, (10 * d).toInt(), 0) }
        frame.addView(view, FrameLayout.LayoutParams(-1, -1))
        root.addView(frame, LinearLayout.LayoutParams(-1, 0, 1f))

        // AI prompt row
        val promptRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding((10 * d).toInt(), (8 * d).toInt(), (10 * d).toInt(), 0) }
        val input = EditText(this).apply {
            hint = "Ipaguhit kay Axis… (hal. bahay na may araw)"; setTextColor(Color.WHITE); setHintTextColor(0xFF55627A.toInt()); textSize = 14f
            background = pill(0x331A2540, 0x445AB0FF); setPadding((14 * d).toInt(), (10 * d).toInt(), (14 * d).toInt(), (10 * d).toInt())
        }
        promptRow.addView(input, LinearLayout.LayoutParams(0, -2, 1f))
        promptRow.addView(chip("✦ Draw", 0xFF5AB0FF.toInt()) { val t = input.text.toString().trim(); if (t.isNotEmpty()) aiDraw(t) })
        root.addView(promptRow)

        // tools
        val tools = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding((8 * d).toInt(), (8 * d).toInt(), (8 * d).toInt(), (28 * d).toInt()); gravity = Gravity.CENTER_VERTICAL }
        val colors = intArrayOf(Color.BLACK, 0xFFE53935.toInt(), 0xFFFB8C00.toInt(), 0xFFFDD835.toInt(), 0xFF43A047.toInt(), 0xFF1E88E5.toInt(), 0xFF8E24AA.toInt(), 0xFF6D4C41.toInt())
        for (c in colors) tools.addView(View(this).apply {
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(c); setStroke((2 * d).toInt(), 0x66FFFFFF) }
            setOnClickListener { view.color = c; view.eraser = false; status.text = "Brush" }
        }, LinearLayout.LayoutParams((30 * d).toInt(), (30 * d).toInt()).apply { marginEnd = (8 * d).toInt() })
        tools.addView(chip("S/M/L", 0xFF9FB4D9.toInt()) { view.brush = when (view.brush) { 4f -> 8f; 8f -> 16f; else -> 4f }; status.text = "Laki: ${view.brush.toInt()}" })
        tools.addView(chip("Eraser", 0xFF9FB4D9.toInt()) { view.eraser = !view.eraser; status.text = if (view.eraser) "Eraser" else "Brush" })
        tools.addView(chip("Undo", 0xFF9FB4D9.toInt()) { if (view.strokes.isNotEmpty()) { view.strokes.removeAt(view.strokes.size - 1); view.invalidate() } })
        tools.addView(chip("Clear", 0xFFFF4D5E.toInt()) { drawJob?.cancel(); view.strokes.clear(); view.invalidate() })
        tools.addView(chip("Save", 0xFF4ADE80.toInt()) { save() })
        root.addView(HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(tools) })

        setContentView(root)
        intent?.getStringExtra("prompt")?.let { p -> view.post { aiDraw(p) } }
    }

    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        intent.getStringExtra("prompt")?.let { aiDraw(it) }
    }

    override fun onDestroy() { if (current === this) current = null; scope.cancel(); super.onDestroy() }

    private fun pill(bg: Int, stroke: Int) = GradientDrawable().apply { cornerRadius = 20 * d; setColor(bg); setStroke((1 * d).toInt(), stroke) }
    private fun chip(label: String, color: Int, onClick: () -> Unit) = TextView(this).apply {
        text = label; setTextColor(color); textSize = 13f; typeface = Typeface.DEFAULT_BOLD
        setPadding((14 * d).toInt(), (9 * d).toInt(), (14 * d).toInt(), (9 * d).toInt())
        background = pill(0x331A2540, (color and 0x00FFFFFF) or 0x66000000)
        layoutParams = LinearLayout.LayoutParams(-2, -2).apply { marginStart = (6 * d).toInt() }
        setOnClickListener { onClick() }
    }

    private fun save() {
        try {
            val bmp = view.render()
            val values = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, "Axis_${System.currentTimeMillis()}.png")
                put(MediaStore.Images.Media.MIME_TYPE, "image/png")
                put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/Axis")
            }
            val uri = contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: throw Exception("no uri")
            contentResolver.openOutputStream(uri)?.use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
            Toast.makeText(this, "Na-save sa Gallery (Pictures/Axis)", Toast.LENGTH_SHORT).show()
        } catch (e: Exception) {
            Toast.makeText(this, "Hindi ma-save: ${e.message}", Toast.LENGTH_SHORT).show()
        }
    }

    private fun parseColor(s: String?, def: Int?): Int? = try { if (s.isNullOrBlank() || s == "none" || s == "null") def else Color.parseColor(s) } catch (e: Exception) { def }

    /** Ask Gemini for a drawing plan, then let the Axis cursor draw it stroke by stroke. */
    fun aiDraw(prompt: String) {
        drawJob?.cancel()
        drawJob = scope.launch {
            val prefs = Prefs(this@CanvasActivity)
            status.text = "Planner: iniisip kung paano iguguhit ang \"$prompt\"…"
            val sys = """
Ikaw si Axis, isang illustrator. Gumawa ng simpleng, malinis, makulay na line-art drawing sa 1000x1000 na canvas (0,0 = kaliwang-itaas).
Sumagot ng JSON lang: {"title":"...","shapes":[...]} na hanggang 60 shapes, nakaayos mula likod (background) hanggang harap (detalye).
Mga uri ng shape:
{"type":"rect","x":..,"y":..,"w":..,"h":..,"stroke":"#hex","fill":"#hex o none","width":4}
{"type":"circle","cx":..,"cy":..,"r":..,"stroke":"#hex","fill":"#hex o none","width":4}
{"type":"ellipse","cx":..,"cy":..,"rx":..,"ry":..,"stroke":"#hex","fill":"#hex o none","width":4}
{"type":"line","points":[[x,y],[x,y]],"stroke":"#hex","width":4}
{"type":"polyline","points":[[x,y],...],"stroke":"#hex","fill":"#hex o none","closed":true,"width":4}
{"type":"text","x":..,"y":..,"text":"...","size":40,"stroke":"#hex"}
Gumamit ng fill para sa malalaking bahagi (langit, lupa, katawan), at polyline para sa kurba at detalye.
""".trimIndent()
            val plan = try {
                Gemini(prefs.apiKey, prefs.model) { m -> prefs.model = m }.askJson(sys, "IGUHIT: $prompt", maxTokens = 6000)
            } catch (e: Exception) {
                status.text = "❌ ${e.message}"; return@launch
            }
            val shapes = plan.optJSONArray("shapes") ?: JSONArray()
            status.text = "Axis: gumuguhit ng \"${plan.optString("title", prompt)}\" (${shapes.length()} bahagi)…"
            for (i in 0 until shapes.length()) {
                val sh = shapes.optJSONObject(i) ?: continue
                drawShape(sh)
            }
            view.cursorX = -1f; view.invalidate()
            status.text = "✅ Tapos: ${plan.optString("title", prompt)}. Puwede mong dagdagan, o i-Save."
        }
    }

    private suspend fun drawShape(o: JSONObject) {
        val b = view.board(); val k = b.width() / 1000f
        fun X(v: Double) = (b.left + v * k).toFloat()
        fun Y(v: Double) = (b.top + v * k).toFloat()
        val strokeC = parseColor(o.optString("stroke"), Color.BLACK)!!
        val fillC = parseColor(o.optString("fill"), null)
        val w = (o.optDouble("width", 4.0) * k).toFloat().coerceIn(1.5f, 30f)
        val pts = ArrayList<Float>()
        when (o.optString("type")) {
            "rect" -> {
                val x = o.optDouble("x"); val y = o.optDouble("y"); val ww = o.optDouble("w"); val hh = o.optDouble("h")
                listOf(x to y, x + ww to y, x + ww to y + hh, x to y + hh, x to y).forEach { (px, py) -> pts.add(X(px)); pts.add(Y(py)) }
            }
            "circle", "ellipse" -> {
                val cx = o.optDouble("cx"); val cy = o.optDouble("cy")
                val rx = if (o.has("rx")) o.optDouble("rx") else o.optDouble("r"); val ry = if (o.has("ry")) o.optDouble("ry") else o.optDouble("r")
                for (a in 0..40) { val t = a / 40.0 * Math.PI * 2; pts.add(X(cx + rx * cos(t))); pts.add(Y(cy + ry * sin(t))) }
            }
            "line", "polyline" -> {
                val arr = o.optJSONArray("points") ?: return
                for (i in 0 until arr.length()) { val p = arr.optJSONArray(i) ?: continue; pts.add(X(p.optDouble(0))); pts.add(Y(p.optDouble(1))) }
                if (o.optBoolean("closed") && pts.size >= 4) { pts.add(pts[0]); pts.add(pts[1]) }
            }
            "text" -> {
                val s = Stroke(strokeC, w).apply { text = o.optString("text"); textSize = (o.optDouble("size", 40.0) * k).toFloat(); pts.add(X(o.optDouble("x"))); pts.add(Y(o.optDouble("y"))) }
                view.cursorX = s.pts[0]; view.cursorY = s.pts[1]; view.strokes.add(s); view.invalidate(); delay(150); return
            }
            else -> return
        }
        if (pts.size < 2) return
        // fill appears first (quick fade-in), then the outline is traced by the cursor
        val stroke = Stroke(strokeC, w, if (o.optString("type") == "line") null else fillC)
        view.strokes.add(stroke)
        // speed: ~ constant pixels per frame so long shapes still finish quickly
        var i = 0
        while (i + 1 < pts.size) {
            val x = pts[i]; val y = pts[i + 1]
            if (stroke.pts.size >= 2) {
                val lx = stroke.pts[stroke.pts.size - 2]; val ly = stroke.pts[stroke.pts.size - 1]
                val dist = hypot(x - lx, y - ly); val steps = (dist / (14 * d)).toInt().coerceIn(1, 12)
                for (sIdx in 1..steps) {
                    val ix = lx + (x - lx) * sIdx / steps; val iy = ly + (y - ly) * sIdx / steps
                    stroke.pts.add(ix); stroke.pts.add(iy)
                    view.cursorX = ix; view.cursorY = iy; view.invalidate()
                    delay(8)
                }
            } else {
                stroke.pts.add(x); stroke.pts.add(y)
                view.cursorX = x; view.cursorY = y; view.invalidate(); delay(60)
            }
            i += 2
        }
    }
}
