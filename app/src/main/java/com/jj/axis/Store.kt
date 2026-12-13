package com.jj.axis

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/** One saved line (memory, note or log entry). */
data class Entry(val text: String, val at: Long, val extra: String = "")

/** A routine: a name and the commands/steps it runs, in order. */
data class Routine(val name: String, val steps: List<String>)

/**
 * Everything Axis keeps on the phone (works offline): memory, notes, routines, activity log.
 * Stored as JSON in private app storage.
 */
object Store {
    private const val FILE = "axis_store"
    private lateinit var appCtx: Context

    fun init(ctx: Context) { if (!::appCtx.isInitialized) appCtx = ctx.applicationContext }
    private val sp get() = appCtx.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    // ---------- generic entry lists ----------
    private fun load(key: String): MutableList<Entry> {
        val arr = try { JSONArray(sp.getString(key, "[]")) } catch (e: Exception) { JSONArray() }
        val out = ArrayList<Entry>()
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            out.add(Entry(o.optString("t"), o.optLong("at"), o.optString("x")))
        }
        return out
    }
    private fun save(key: String, list: List<Entry>) {
        val arr = JSONArray()
        list.forEach { arr.put(JSONObject().put("t", it.text).put("at", it.at).put("x", it.extra)) }
        sp.edit().putString(key, arr.toString()).apply()
    }

    // ---------- memory ----------
    fun memory(): List<Entry> = load("memory")
    fun remember(text: String) { val l = load("memory"); l.add(0, Entry(text.trim(), System.currentTimeMillis())); save("memory", l.take(300)) }
    fun forget(query: String): Int {
        val l = load("memory"); val before = l.size
        val keep = l.filterNot { matchScore(query, it.text) >= 1 && relevant(query, it.text) }
        save("memory", keep); return before - keep.size
    }
    fun clearMemory() = save("memory", emptyList())
    fun deleteMemory(i: Int) { val l = load("memory"); if (i in l.indices) { l.removeAt(i); save("memory", l) } }

    // ---------- notes ----------
    fun notes(): List<Entry> = load("notes")
    fun addNote(text: String) { val l = load("notes"); l.add(0, Entry(text.trim(), System.currentTimeMillis())); save("notes", l.take(500)) }
    fun clearNotes() = save("notes", emptyList())
    fun deleteNote(i: Int) { val l = load("notes"); if (i in l.indices) { l.removeAt(i); save("notes", l) } }

    // ---------- activity log ----------
    fun log(): List<Entry> = load("log")
    fun addLog(command: String, result: String, steps: List<String>) {
        val l = load("log")
        l.add(0, Entry("$command → $result", System.currentTimeMillis(), steps.joinToString("\n")))
        save("log", l.take(150))
    }
    fun clearLog() = save("log", emptyList())

    // ---------- routines ----------
    fun routines(): List<Routine> {
        val arr = try { JSONArray(sp.getString("routines", "[]")) } catch (e: Exception) { JSONArray() }
        val out = ArrayList<Routine>()
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            val st = o.optJSONArray("steps") ?: JSONArray()
            out.add(Routine(o.optString("name"), List(st.length()) { st.optString(it) }))
        }
        return out
    }
    fun saveRoutines(list: List<Routine>) {
        val arr = JSONArray()
        list.forEach { r -> arr.put(JSONObject().put("name", r.name).put("steps", JSONArray(r.steps))) }
        sp.edit().putString("routines", arr.toString()).apply()
    }
    fun putRoutine(r: Routine) {
        val l = routines().filterNot { it.name.equals(r.name, true) }.toMutableList()
        l.add(0, r); saveRoutines(l)
    }
    fun deleteRoutine(name: String) = saveRoutines(routines().filterNot { it.name.equals(name, true) })
    fun findRoutine(cmd: String): Routine? {
        val c = cmd.lowercase().trim()
            .removePrefix("run ").removePrefix("gawin mo ang ").removePrefix("gawin ang ").removePrefix("simulan ang ")
            .removePrefix("start ").trim()
        return routines().firstOrNull { it.name.lowercase() == c }
            ?: routines().firstOrNull { c.isNotEmpty() && it.name.lowercase().length >= 3 && c == it.name.lowercase() + " mode" }
    }

    // ---------- learned commands (auto-learned from successful runs) ----------
    private fun key(cmd: String) = cmd.lowercase().replace(Regex("[^\\p{L}\\p{N} ]"), " ").replace(Regex("\\s+"), " ").trim()
    fun learnedFor(cmd: String): List<String>? {
        val o = try { JSONObject(sp.getString("learned", "{}")) } catch (e: Exception) { JSONObject() }
        val arr = o.optJSONArray(key(cmd)) ?: return null
        return List(arr.length()) { arr.optString(it) }
    }
    fun putLearned(cmd: String, steps: List<String>) {
        val o = try { JSONObject(sp.getString("learned", "{}")) } catch (e: Exception) { JSONObject() }
        o.put(key(cmd), JSONArray(steps))
        sp.edit().putString("learned", o.toString()).apply()
    }
    fun forgetLearned(cmd: String) {
        val o = try { JSONObject(sp.getString("learned", "{}")) } catch (e: Exception) { JSONObject() }
        o.remove(key(cmd)); sp.edit().putString("learned", o.toString()).apply()
    }
    fun learnedCount(): Int = try { JSONObject(sp.getString("learned", "{}")).length() } catch (e: Exception) { 0 }
    fun clearLearned() = sp.edit().putString("learned", "{}").apply()

    // ---------- simple offline search ----------
    private val stop = setOf(
        "the", "a", "an", "is", "are", "my", "me", "i", "you", "your", "of", "to", "in", "on", "and", "what", "who",
        "ang", "ng", "sa", "si", "ni", "na", "ko", "mo", "ba", "ano", "sino", "ay", "at", "mga", "yung", "ung", "kung",
        "may", "about", "tungkol", "do", "does", "have", "notes", "note", "memory", "remember", "alam"
    )
    fun words(s: String) = s.lowercase().split(Regex("[^\\p{L}\\p{N}]+")).filter { it.length >= 2 && it !in stop }.toSet()
    fun matchScore(q: String, text: String): Int {
        val qw = words(q); val tw = words(text)
        return qw.count { w -> tw.any { it == w || (w.length >= 4 && (it.startsWith(w) || w.startsWith(it))) } }
    }
    private fun relevant(q: String, t: String) = words(q).isNotEmpty() && matchScore(q, t) * 2 >= words(q).size

    fun search(list: List<Entry>, q: String, max: Int = 5): List<Entry> =
        list.map { it to matchScore(q, it.text) }.filter { it.second > 0 }.sortedByDescending { it.second }.take(max).map { it.first }
}
