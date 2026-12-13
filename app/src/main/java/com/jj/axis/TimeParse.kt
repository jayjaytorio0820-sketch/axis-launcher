package com.jj.axis

/**
 * Understands spoken times in English, Tagalog and Spanish-Filipino numbers:
 * "5:15 AM", "5.15 pm", "515 am", "five fifteen a.m.", "alas singko kinse ng umaga",
 * "alas sais y medya ng gabi", "quarter to six", "17:30", "in 10 minutes".
 */
object TimeParse {
    data class Clock(val hour: Int, val minute: Int)

    private val num = mapOf(
        // English
        "zero" to 0, "oh" to 0, "one" to 1, "two" to 2, "three" to 3, "four" to 4, "five" to 5, "six" to 6, "seven" to 7,
        "eight" to 8, "nine" to 9, "ten" to 10, "eleven" to 11, "twelve" to 12, "thirteen" to 13, "fourteen" to 14,
        "fifteen" to 15, "sixteen" to 16, "seventeen" to 17, "eighteen" to 18, "nineteen" to 19, "twenty" to 20,
        "thirty" to 30, "forty" to 40, "fourty" to 40, "fifty" to 50,
        // Spanish-Filipino (alas ...)
        "una" to 1, "dos" to 2, "tres" to 3, "kwatro" to 4, "kuwatro" to 4, "singko" to 5, "sinko" to 5, "sais" to 6,
        "siyete" to 7, "syete" to 7, "otso" to 8, "nuwebe" to 9, "nuebe" to 9, "diyes" to 10, "dyes" to 10, "onse" to 11, "dose" to 12,
        "trese" to 13, "katorse" to 14, "kinse" to 15, "disisais" to 16, "disisiyete" to 17, "disiotso" to 18, "disinuwebe" to 19,
        "beynte" to 20, "bente" to 20, "trenta" to 30, "kwarenta" to 40, "kuwarenta" to 40, "singkuwenta" to 50, "singkwenta" to 50,
        // Tagalog
        "isa" to 1, "dalawa" to 2, "tatlo" to 3, "apat" to 4, "lima" to 5, "anim" to 6, "pito" to 7, "walo" to 8, "siyam" to 9, "sampu" to 10
    )

    private fun words(s: String) = s.lowercase()
        .replace(Regex("(\\d)(a\\.?m|p\\.?m)"), "$1 $2")
        .replace(Regex("\\ba\\.?\\s?m\\b\\.?"), " am ").replace(Regex("\\bp\\.?\\s?m\\b\\.?"), " pm ")
        .replace("y medya", " 30 ").replace("y media", " 30 ").replace("kalahati", " 30 ")
        .replace("-", " ")
        .split(Regex("[^a-z0-9:.]+")).filter { it.isNotBlank() }

    /** Turns "twenty five" / "beynte singko" / "25" into a number. */
    private fun readNumber(tokens: List<String>, start: Int): Pair<Int, Int>? {
        if (start >= tokens.size) return null
        tokens[start].toIntOrNull()?.let { return it to 1 }
        val a = num[tokens[start]] ?: return null
        if (a >= 20 && a % 10 == 0 && start + 1 < tokens.size) {
            val b = num[tokens[start + 1]]
            if (b != null && b in 1..9) return (a + b) to 2
        }
        return a to 1
    }

    fun parse(text: String): Clock? {
        val t = " " + text.lowercase().replace(Regex("(\\d)(a\\.?m|p\\.?m)"), "$1 $2") + " "
        val pm = Regex("\\b(pm|p\\.m\\.|hapon|gabi|ng gabi|ng hapon|evening|night|tanghali)\\b").containsMatchIn(words(text).joinToString(" ").let { " $it " }) || t.contains("p.m")
        val am = Regex("\\b(am|umaga|madaling araw|morning)\\b").containsMatchIn(words(text).joinToString(" "))
        val noonWord = t.contains("tanghali")

        var h: Int? = null; var m = 0
        // 1) digits: 5:15, 5.15, 17:30
        Regex("(\\d{1,2})\\s*[:.]\\s*(\\d{2})").find(t)?.let { h = it.groupValues[1].toInt(); m = it.groupValues[2].toInt() }
        // 2) "515 am" / "1730"
        if (h == null) Regex("\\b(\\d{3,4})\\s*(am|pm|a\\.m|p\\.m|ng)?").find(t)?.let {
            val v = it.groupValues[1].toInt(); if (v % 100 < 60 && v / 100 in 0..23) { h = v / 100; m = v % 100 }
        }
        // 3) words: "quarter to six", "half past five"
        val w = words(text)
        if (h == null) {
            val i = w.indexOf("quarter").takeIf { it >= 0 } ?: w.indexOf("half")
            if (i >= 0 && i + 2 < w.size && (w[i + 1] == "past" || w[i + 1] == "to")) {
                readNumber(w, i + 2)?.let { (hh, _) ->
                    val mins = if (w[i] == "half") 30 else 15
                    if (w[i + 1] == "past") { h = hh; m = mins } else { h = (hh + 23) % 24; m = 60 - mins }
                }
            }
        }
        // 4) "alas singko kinse", "five fifteen", "at 5 15", "5 am"
        if (h == null) {
            val startIdx = w.indexOfFirst { it == "alas" || it == "at" || it == "sa" }.let { if (it >= 0) it + 1 else -1 }
            val candidates = if (startIdx > 0) listOf(startIdx) + w.indices.toList() else w.indices.toList()
            for (i in candidates) {
                val hr = readNumber(w, i) ?: continue
                if (hr.first !in 0..23) continue
                h = hr.first
                readNumber(w, i + hr.second)?.let { mn -> if (mn.first in 0..59) m = mn.first }
                if (i + hr.second < w.size && w[i + hr.second] in listOf("o'clock", "oclock")) m = 0
                break
            }
        }
        var hour = h ?: return null
        if (hour > 23 || m > 59) return null
        if (pm && hour in 1..11) hour += 12
        if (noonWord && hour == 12) hour = 12
        if (am && hour == 12) hour = 0
        return Clock(hour, m)
    }

    /** "10 minutes", "sampung minuto", "1 hour 30 minutes", "30 seconds" -> seconds */
    fun parseDuration(text: String): Int? {
        val w = words(text)
        var total = 0; var found = false
        var i = 0
        while (i < w.size) {
            val n = readNumber(w, i)
            if (n != null) {
                val unitIdx = i + n.second
                val unit = w.getOrNull(unitIdx) ?: ""
                val mult = when {
                    unit.startsWith("hour") || unit.startsWith("oras") -> 3600
                    unit.startsWith("min") -> 60
                    unit.startsWith("sec") || unit.startsWith("segundo") -> 1
                    else -> 0
                }
                if (mult > 0) { total += n.first * mult; found = true; i = unitIdx + 1; continue }
            }
            i++
        }
        return if (found && total > 0) total else null
    }

    fun format(c: Clock): String {
        val h12 = if (c.hour % 12 == 0) 12 else c.hour % 12
        return "%d:%02d %s".format(h12, c.minute, if (c.hour < 12) "AM" else "PM")
    }
}
