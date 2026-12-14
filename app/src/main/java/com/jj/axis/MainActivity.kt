package com.jj.axis

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.provider.Settings
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

class MainActivity : Activity(), GraphView.Listener {

    private lateinit var graph: GraphView
    private lateinit var greet: TextView
    private lateinit var clock: TextView
    private lateinit var status: TextView
    private lateinit var setup: TextView
    private lateinit var prefs: Prefs
    private val d by lazy { resources.displayMetrics.density }
    private val tick = object : Runnable {
        override fun run() { updateClock(); clock.postDelayed(this, 20_000) }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = Prefs(this)
        Store.init(this)
        window.addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS)
        @Suppress("DEPRECATION")
        window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_LAYOUT_STABLE or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN

        val root = FrameLayout(this).apply { setBackgroundColor(0xFF05070D.toInt()) }
        graph = GraphView(this).also { it.listener = this }
        root.addView(graph, FrameLayout.LayoutParams(-1, -1))

        val top = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((22 * d).toInt(), (44 * d).toInt(), (22 * d).toInt(), 0)
        }
        clock = TextView(this).apply {
            setTextColor(Color.WHITE); textSize = 58f; typeface = Typeface.create("sans-serif-thin", Typeface.NORMAL)
            letterSpacing = -0.02f; setShadowLayer(18f, 0f, 0f, 0x885AB0FF.toInt())
        }
        greet = TextView(this).apply { setTextColor(0xFFB8C8E8.toInt()); textSize = 14f; letterSpacing = 0.04f; typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL) }
        top.addView(clock); top.addView(greet)
        root.addView(top, FrameLayout.LayoutParams(-1, -2, Gravity.TOP))

        val gear = TextView(this).apply {
            text = "⚙"; textSize = 24f; setTextColor(0xFF9FB4D9.toInt())
            setPadding((18 * d).toInt(), (48 * d).toInt(), (20 * d).toInt(), (12 * d).toInt())
            setOnClickListener { startActivity(Intent(this@MainActivity, SettingsActivity::class.java)) }
        }
        root.addView(gear, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.END))

        val bottom = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding((20 * d).toInt(), 0, (20 * d).toInt(), (40 * d).toInt())
        }
        setup = TextView(this).apply {
            setTextColor(Color.WHITE); textSize = 14f; gravity = Gravity.CENTER
            setPadding((16 * d).toInt(), (12 * d).toInt(), (16 * d).toInt(), (12 * d).toInt())
            background = GradientDrawable().apply { cornerRadius = 16 * d; setColor(0xCC3B1220.toInt()); setStroke((1 * d).toInt(), 0xFFFF4D5E.toInt()) }
            setOnClickListener { startActivity(Intent(this@MainActivity, SettingsActivity::class.java)) }
        }
        status = TextView(this).apply {
            setTextColor(0xFFD6E2F7.toInt()); textSize = 13f; gravity = Gravity.CENTER
            maxLines = 2; ellipsize = TextUtils.TruncateAt.END
            setPadding((18 * d).toInt(), (11 * d).toInt(), (18 * d).toInt(), (11 * d).toInt())
            background = GradientDrawable().apply {
                cornerRadius = 22 * d
                setColor(0x661A2540)
                setStroke((1 * d).toInt(), 0x445AB0FF)
            }
            text = if (Prefs(this@MainActivity).wakeWord) "Sabihin \"Hey Axis\" · o i-hold ang core habang nagsasalita" else "I-hold ang core habang nagsasalita · bitawan pag tapos · Tap para mag-type"
        }
        bottom.addView(setup)
        bottom.addView(View(this), LinearLayout.LayoutParams(1, (10 * d).toInt()))
        bottom.addView(status)
        bottom.addView(View(this), LinearLayout.LayoutParams(1, (12 * d).toInt()))

        // feature dock
        val dock = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER }
        fun dockItem(icon: String, label: String, onClick: () -> Unit) = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER
            setPadding((10 * d).toInt(), (8 * d).toInt(), (10 * d).toInt(), (8 * d).toInt())
            addView(TextView(this@MainActivity).apply { text = icon; textSize = 20f; gravity = Gravity.CENTER })
            addView(TextView(this@MainActivity).apply { text = label; textSize = 10f; setTextColor(0xFFB8C8E8.toInt()); gravity = Gravity.CENTER; letterSpacing = 0.05f })
            background = GradientDrawable().apply { cornerRadius = 16 * d; setColor(0x551A2540); setStroke((1 * d).toInt(), 0x335AB0FF) }
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = (3 * d).toInt(); marginEnd = (3 * d).toInt() }
            setOnClickListener { onClick() }
        }
        fun openList(mode: String) = startActivity(Intent(this, ListActivity::class.java).putExtra("mode", mode))
        dock.addView(dockItem("🎨", "Canvas") { startActivity(Intent(this, CanvasActivity::class.java)) })
        dock.addView(dockItem("👁", "See") { startActivity(Intent(this, SeeActivity::class.java)) })
        dock.addView(dockItem("📝", "Notes") { openList("notes") })
        dock.addView(dockItem("🧠", "Memory") { openList("memory") })
        dock.addView(dockItem("⚡", "Routines") { openList("routines") })
        dock.addView(dockItem("📜", "Log") { openList("log") })
        dock.addView(dockItem("❔", "Help") { openList("help") })
        bottom.addView(dock, LinearLayout.LayoutParams(-1, -2))
        root.addView(bottom, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))

        setContentView(root)

        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 7)
        }
    }

    override fun onResume() {
        super.onResume()
        graph.setApps(AppRepo.load(this))
        graph.startAnim()
        tick.run()
        AxisAccessibilityService.statusListener = { msg -> runOnUiThread { status.text = msg; graph.agentBusy = AxisAccessibilityService.instance?.isRunning == true } }
        refreshSetup()
    }

    override fun onPause() {
        super.onPause()
        graph.stopAnim()
        clock.removeCallbacks(tick)
    }

    private fun updateClock() {
        val now = Date()
        clock.text = SimpleDateFormat("h:mm", Locale.getDefault()).format(now)
        val h = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
        val part = when (h) {
            in 4..11 -> "Magandang umaga"
            in 12..17 -> "Magandang hapon"
            else -> "Magandang gabi"
        }
        val day = SimpleDateFormat("EEE, MMM d", Locale.getDefault()).format(now)
        greet.text = "$part, ${prefs.userName}  ·  $day"
    }

    private fun refreshSetup() {
        val issues = mutableListOf<String>()
        if (AxisAccessibilityService.instance == null) issues.add("I-on ang Axis Agent sa Accessibility")
        if (prefs.apiKey.isBlank()) issues.add("Ilagay ang Gemini API key")
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) issues.add("Payagan ang mic")
        if (issues.isEmpty()) {
            setup.visibility = View.GONE
        } else {
            setup.visibility = View.VISIBLE
            setup.text = "Setup: " + issues.joinToString(" · ") + "\n(tap dito)"
        }
    }

    private fun service(): AxisAccessibilityService? {
        val s = AxisAccessibilityService.instance
        if (s == null) {
            status.text = "Naka-off pa ang Axis Agent. Buksan sa Settings → Accessibility."
            startActivity(Intent(this, SettingsActivity::class.java))
        }
        return s
    }

    // ---------------- Graph callbacks ----------------

    override fun onAppTap(app: AppEntry) {
        AppRepo.launch(this, app.pkg)
    }

    override fun onCenterLongPress() {
        val s = service() ?: return
        s.startPtt()          // hold the core = mic on
    }

    override fun onCenterRelease() {
        AxisAccessibilityService.instance?.endPtt()   // let go = mic off, run the command
    }

    override fun onCenterTap() {
        val s = service() ?: return
        if (s.isRunning) { s.stopAgent("Itinigil mo ang utos."); return }
        val input = EditText(this).apply {
            hint = "Hal. buksan ang YouTube at i-search ang ICT 2022"
            imeOptions = EditorInfo.IME_ACTION_GO
            setSingleLine(false)
        }
        val dlg = AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
            .setTitle("Utos kay Axis")
            .setView(input)
            .setPositiveButton("Go") { _, _ ->
                val t = input.text.toString().trim()
                if (t.isNotEmpty()) { graph.pulse = 0.01f; s.runCommand(t) }
            }
            .setNegativeButton("Cancel", null)
            .create()
        dlg.show()
    }
}
