package com.jj.axis

import android.app.Activity
import android.app.AlertDialog
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.Gravity
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** One screen for Notes, Memory, Routines and the Activity log. */
val OFFLINE_HELP = listOf(
    "Wake word (if on in Settings)" to listOf("Hey Axis, open YouTube", "Hey Axis  → wait for the vibration → say your command"),
    "Apps" to listOf("Open YouTube", "Go to my Messenger", "Close this app", "Go back", "Go home"),
    "Alarm & timer" to listOf("Set an alarm for 5:15 AM", "Wake me up at 6:30 PM", "Set a timer for 10 minutes"),
    "Typing & tapping (any app)" to listOf("Type hello, I'm on my way", "Type I'm on my way and send", "Send it", "Press enter", "Click Search", "Tap Like", "Scroll down", "Scroll up", "Clear the text"),
    "Flashlight" to listOf("Turn on the flashlight", "Turn off the flashlight"),
    "Time & date" to listOf("What time is it?", "What's today's date?", "What day is it?"),
    "Notifications" to listOf("Read my notifications", "Read my messages"),
    "Memory" to listOf("Remember that my car is parked at level 2", "What do you remember about my car?", "What's in your memory?", "Forget my car", "Clear your memory"),
    "Notes" to listOf("Take a note: buy printer ink", "Read my notes", "Do I have notes about printer?", "Clear my notes"),
    "Routines & teaching" to listOf("Run trading mode  (or just say the routine name)", "Record morning check  → do the steps → Stop recording"),
    "Confirm" to listOf("Go send it", "Cancel"),
    "Needs internet (no API)" to listOf("Search YouTube for ICT 2022", "Search Google for USDT to PHP")
)

class ListActivity : Activity() {

    private lateinit var list: LinearLayout
    private lateinit var mode: String
    private val d by lazy { resources.displayMetrics.density }
    private val fmt = SimpleDateFormat("MMM d, h:mm a", Locale.getDefault())

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Store.init(this)
        mode = intent.getStringExtra("mode") ?: "notes"
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((18 * d).toInt(), (40 * d).toInt(), (18 * d).toInt(), (30 * d).toInt())
        }
        val (title, hint) = when (mode) {
            "memory" -> "🧠 Memory" to "Sabihin: \"update your memory: …\" o i-type dito"
            "routines" -> "⚡ Routines" to "Isang utos, maraming hakbang. O sabihin: \"turuan kita ng [pangalan]\""
            "log" -> "📜 Activity log" to "Lahat ng inutos mo at ang ginawa ni Axis"
            "help" -> "❔ Offline commands" to "Work without internet or API. Hold ◉ and say them in English."
            else -> "📝 Notes" to "Sabihin: \"update your note: …\" o i-type dito"
        }
        col.addView(TextView(this).apply { text = title; setTextColor(Color.WHITE); textSize = 26f; typeface = Typeface.create("sans-serif-light", Typeface.NORMAL) })
        col.addView(TextView(this).apply { text = hint; setTextColor(0xFF9FB4D9.toInt()); textSize = 13f; setPadding(0, (4 * d).toInt(), 0, (14 * d).toInt()) })

        if (mode == "notes" || mode == "memory") {
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            val input = field(if (mode == "notes") "Bagong note…" else "Ipatandaan kay Axis…")
            row.addView(input, LinearLayout.LayoutParams(0, -2, 1f))
            row.addView(chip("Add", 0xFF5AB0FF.toInt()) {
                val t = input.text.toString().trim()
                if (t.isNotEmpty()) { if (mode == "notes") Store.addNote(t) else Store.remember(t); input.setText(""); refresh() }
            })
            col.addView(row)
        }
        if (mode == "routines") {
            col.addView(chip("+ Bagong routine", 0xFF5AB0FF.toInt()) { editRoutine(null) })
            col.addView(TextView(this).apply {
                text = "Halimbawa: pangalan \"trading mode\", mga hakbang:\nbuksan ang TradingView\nflashlight off"
                setTextColor(0xFF6F82A6.toInt()); textSize = 12f; setPadding(0, (6 * d).toInt(), 0, 0)
            })
        }
        if (mode != "help") col.addView(chip("Clear all", 0xFFFF4D5E.toInt()) {
            AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
                .setTitle("Burahin lahat?")
                .setPositiveButton("Burahin") { _, _ ->
                    when (mode) { "memory" -> Store.clearMemory(); "log" -> Store.clearLog(); "routines" -> Store.saveRoutines(emptyList()); else -> Store.clearNotes() }
                    refresh()
                }.setNegativeButton("Cancel", null).show()
        }.apply { (layoutParams as LinearLayout.LayoutParams).apply { topMargin = (10 * d).toInt(); gravity = Gravity.END } })

        list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(0, (12 * d).toInt(), 0, 0) }
        col.addView(list)
        setContentView(ScrollView(this).apply { setBackgroundColor(0xFF070B18.toInt()); addView(col) })
        refresh()
    }

    override fun onResume() { super.onResume(); refresh() }

    private fun field(h: String) = EditText(this).apply {
        hint = h; setTextColor(Color.WHITE); setHintTextColor(0xFF55627A.toInt()); textSize = 15f
        background = GradientDrawable().apply { cornerRadius = 18 * d; setColor(0x331A2540) ; setStroke((1 * d).toInt(), 0x445AB0FF) }
        setPadding((14 * d).toInt(), (11 * d).toInt(), (14 * d).toInt(), (11 * d).toInt())
    }

    private fun chip(label: String, color: Int, onClick: () -> Unit) = TextView(this).apply {
        text = label; setTextColor(color); textSize = 14f; typeface = Typeface.DEFAULT_BOLD; gravity = Gravity.CENTER
        setPadding((16 * d).toInt(), (10 * d).toInt(), (16 * d).toInt(), (10 * d).toInt())
        background = GradientDrawable().apply { cornerRadius = 20 * d; setColor(0x331A2540); setStroke((1 * d).toInt(), (color and 0x00FFFFFF) or 0x66000000) }
        layoutParams = LinearLayout.LayoutParams(-2, -2).apply { marginStart = (8 * d).toInt() }
        setOnClickListener { onClick() }
    }

    private fun card(main: String, sub: String, onLong: (() -> Unit)?, onTap: (() -> Unit)? = null) = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding((16 * d).toInt(), (12 * d).toInt(), (16 * d).toInt(), (12 * d).toInt())
        background = GradientDrawable().apply { cornerRadius = 18 * d; setColor(0xFF0E1526.toInt()); setStroke((1 * d).toInt(), 0x225AB0FF) }
        addView(TextView(this@ListActivity).apply { text = main; setTextColor(Color.WHITE); textSize = 15f; setLineSpacing(0f, 1.15f) })
        addView(TextView(this@ListActivity).apply { text = sub; setTextColor(0xFF6F82A6.toInt()); textSize = 11f; setPadding(0, (4 * d).toInt(), 0, 0) })
        layoutParams = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = (10 * d).toInt() }
        if (onLong != null) setOnLongClickListener { onLong(); true }
        if (onTap != null) setOnClickListener { onTap() }
    }

    private fun confirmDelete(what: String, action: () -> Unit) {
        AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
            .setTitle("Burahin ito?").setMessage(what.take(200))
            .setPositiveButton("Burahin") { _, _ -> action(); refresh() }
            .setNegativeButton("Cancel", null).show()
    }

    private fun refresh() {
        if (!::list.isInitialized) return
        list.removeAllViews()
        when (mode) {
            "notes" -> Store.notes().forEachIndexed { i, e -> list.addView(card(e.text, "${fmt.format(Date(e.at))} · long-press para burahin", { confirmDelete(e.text) { Store.deleteNote(i) } })) }
            "memory" -> Store.memory().forEachIndexed { i, e -> list.addView(card(e.text, "${fmt.format(Date(e.at))} · long-press para burahin", { confirmDelete(e.text) { Store.deleteMemory(i) } })) }
            "log" -> Store.log().forEach { e ->
                var open = false
                lateinit var c: LinearLayout
                c = card(e.text, fmt.format(Date(e.at)) + " · tap para makita ang mga hakbang", null) {
                    open = !open
                    (c.getChildAt(1) as TextView).text = if (open) e.extra.ifBlank { "(walang hakbang)" } else fmt.format(Date(e.at)) + " · tap para makita ang mga hakbang"
                }
                list.addView(c)
            }
            "help" -> OFFLINE_HELP.forEach { (title, lines) -> list.addView(card(title, lines.joinToString("\n") { "• $it" }, null)) }
            "routines" -> Store.routines().forEach { r ->
                list.addView(card(
                    "⚡ ${r.name}",
                    r.steps.joinToString("\n") { "• " + it.replace("@open:", "buksan ").replace("@click:", "i-click ").replace("@type:", "i-type ") } + "\n\nSabihin: \"${r.name}\" · tap = edit · long-press = burahin",
                    { confirmDelete(r.name) { Store.deleteRoutine(r.name) } }
                ) { editRoutine(r) })
            }
        }
        if (list.childCount == 0) list.addView(TextView(this).apply { text = "Wala pa."; setTextColor(0xFF55627A.toInt()); textSize = 14f; gravity = Gravity.CENTER; setPadding(0, (30 * d).toInt(), 0, 0) })
    }

    private fun editRoutine(r: Routine?) {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding((20 * d).toInt(), (8 * d).toInt(), (20 * d).toInt(), 0) }
        val name = field("Pangalan (hal. trading mode)").apply { setText(r?.name ?: "") }
        val steps = field("Isang utos bawat linya").apply { setText(r?.steps?.joinToString("\n") ?: ""); minLines = 4; isSingleLine = false }
        box.addView(name); box.addView(steps, LinearLayout.LayoutParams(-1, -2).apply { topMargin = (10 * d).toInt() })
        AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
            .setTitle(if (r == null) "Bagong routine" else "I-edit ang routine")
            .setView(box)
            .setPositiveButton("Save") { _, _ ->
                val n = name.text.toString().trim()
                val st = steps.text.toString().lines().map { it.trim() }.filter { it.isNotEmpty() }
                if (n.isNotEmpty() && st.isNotEmpty()) {
                    if (r != null && !r.name.equals(n, true)) Store.deleteRoutine(r.name)
                    Store.putRoutine(Routine(n, st)); refresh()
                }
            }.setNegativeButton("Cancel", null).show()
    }
}
