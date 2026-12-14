package com.jj.axis

/**
 * Helps the speech recognizer "understand" you better:
 *  - bias words (app names, commands, names from memory) are sent to the recognizer
 *  - among several guesses, pick the one that makes the most sense as a command
 *  - fix common mishearings (your own "mali = tama" list + near-matches of app names)
 */
object Vocab {
    private val commandWords = listOf(
        "open", "close", "buksan", "isara", "search", "i-search", "play", "i-play", "send", "go send it", "cancel",
        "message", "i-message", "type", "click", "scroll", "back", "home", "flashlight", "read", "notes", "note",
        "memory", "update your memory", "update your note", "clear your notes", "read my notes", "remember",
        "see the world", "draw", "mag-drawing", "canvas", "routine", "teach", "turuan kita", "tapos na",
        "what time is it", "anong oras na", "notification", "screen", "summarize", "translate", "YouTube", "Messenger"
    )

    fun biasStrings(): ArrayList<String> {
        val out = LinkedHashSet<String>()
        out.addAll(commandWords)
        AppRepo.apps.forEach { out.add(it.label) }
        Store.routines().forEach { out.add(it.name) }
        corrections().values.forEach { out.add(it) }
        // capitalised words you taught Axis (names of people, places)
        Store.memory().take(40).forEach { e -> Regex("\\b[A-Z][a-zA-Z]{2,}\\b").findAll(e.text).forEach { out.add(it.value) } }
        return ArrayList(out.take(150))
    }

    /** Your own fixes, from Settings: one per line, "mali = tama". */
    fun corrections(): Map<String, String> {
        if (AxisAccessibilityService.instance == null && !::ctxPrefs.isInitialized) return emptyMap()
        val raw = prefs().corrections
        return raw.lines().mapNotNull { l ->
            val i = l.indexOf('=')
            if (i <= 0) null else l.substring(0, i).trim().lowercase() to l.substring(i + 1).trim()
        }.filter { it.first.isNotEmpty() && it.second.isNotEmpty() }.toMap()
    }

    private lateinit var ctxPrefs: Prefs
    fun init(p: Prefs) { ctxPrefs = p }
    private fun prefs(): Prefs = if (::ctxPrefs.isInitialized) ctxPrefs else AxisAccessibilityService.instance!!.prefs

    /** Pick the best of the recognizer's guesses. */
    fun best(candidates: List<String>): String {
        if (candidates.isEmpty()) return ""
        return candidates.maxByOrNull { score(it) * 10 - candidates.indexOf(it) } ?: candidates[0]
    }

    private fun score(t: String): Int {
        val l = t.lowercase()
        var s = 0
        commandWords.forEach { if (l.contains(it.lowercase())) s += 2 }
        AppRepo.apps.forEach { if (it.label.length >= 3 && l.contains(it.label.lowercase())) s += 3 }
        corrections().keys.forEach { if (l.contains(it)) s += 1 }
        return s
    }

    /** Built-in fixes for words the offline voice often mishears at the START of a command. */
    private val starts = listOf(
        Regex("(?i)^(clock|klik|klick|clique|kick)\\s") to "click ",
        Regex("(?i)^(stop on|top on)\\s") to "tap on ",
        Regex("(?i)^(scrawl|scroll own|school down)\\b") to "scroll"
    )

    /** Apply your corrections, then snap near-misses to real app names ("massenger" -> "Messenger"). */
    fun fix(text: String): String {
        var start = text.trim()
        for ((rx, rep) in starts) start = start.replaceFirst(rx, rep)
        var t = " $start "
        for ((wrong, right) in corrections()) {
            t = t.replace(Regex("(?i)(?<=\\W)" + Regex.escape(wrong) + "(?=\\W)"), right)
        }
        // join split app names: "you tube" -> "YouTube", "tik tok" -> "TikTok"
        AppRepo.apps.forEach { a ->
            val label = a.label
            if (!label.contains(' ') && label.length >= 5) {
                for (cut in 2 until label.length - 1) {
                    val spaced = label.substring(0, cut) + " " + label.substring(cut)
                    t = t.replace(Regex("(?i)(?<=\\W)" + Regex.escape(spaced) + "(?=\\W)"), label)
                }
            }
        }
        // single-word near misses of app names
        val words = t.trim().split(Regex("\\s+")).toMutableList()
        for (i in words.indices) {
            val w = words[i].trim(',', '.', '!', '?')
            if (w.length < 5) continue
            val hit = AppRepo.apps.firstOrNull { a ->
                val l = a.label.lowercase()
                !l.contains(' ') && l != w.lowercase() && kotlin.math.abs(l.length - w.length) <= 2 &&
                    lev(l, w.lowercase()) <= (if (l.length >= 8) 2 else 1)
            }
            if (hit != null) words[i] = words[i].replace(w, hit.label)
        }
        return words.joinToString(" ")
    }

    fun lev(a: String, b: String): Int {
        val dp = IntArray(b.length + 1) { it }
        for (i in 1..a.length) {
            var prev = dp[0]; dp[0] = i
            for (j in 1..b.length) {
                val tmp = dp[j]
                dp[j] = minOf(dp[j] + 1, dp[j - 1] + 1, prev + if (a[i - 1] == b[j - 1]) 0 else 1)
                prev = tmp
            }
        }
        return dp[b.length]
    }
}
