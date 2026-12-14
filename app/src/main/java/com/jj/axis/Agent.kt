package com.jj.axis

import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.net.URLEncoder

/**
 * The phone-use agent loop: read screen -> ask Gemini for ONE action -> do it -> repeat.
 * Three visible "agents" share the work: Reader (scans), Planner (decides), Axis (acts).
 */
class Agent(private val svc: AxisAccessibilityService) {

    companion object {
        private val blocked = listOf(
            "gcash", "paymaya", "maya", "bdo", "bpi", "metrobank", "landbank", "unionbank",
            "securitybank", "rcbc", "pnb", "chinabank", "seabank", "gotyme", "coins.ph", "binance", "paypal",
            "wallet", "banking", "bank"
        )
        fun isBlockedPkg(pkg: String) = blocked.any { pkg.lowercase().contains(it) }
        val sendWords = Regex(
        "\\b(send|ipadala|i-send|post|i-post|share|ibahagi|publish|reply|comment|tweet|upload|submit)\\b",
        RegexOption.IGNORE_CASE
        )


        private val askRx = Regex(
            "\\b(read|basahin|basa|what|what's|whats|who|when|where|how many|how much|tell me|sabihin|ano|anong|ano'ng|sino|kailan|saan|ilan|ilang|magkano|oras|time|date|petsa|describe|ilarawan|explain|ipaliwanag|nakikita|see)\\b",
            RegexOption.IGNORE_CASE
        )
        /** Axis talks back only when you asked it to read or answer something. */
        fun wantsSpokenAnswer(cmd: String) = askRx.containsMatchIn(cmd)

        private val phoneActionRx = Regex(
            "\\b(buksan|bukas|open|i-?open|isara|close|i-?message|message|i-?chat|i-?text|text|send|i-?send|ipadala|i-?type|type|" +
                "click|i-?click|pindutin|i-?play|play|patugtugin|scroll|i-?post|post|i-?search sa|search on|sa youtube|on youtube|" +
                "tawagan|call|i-?call|alarm|timer|flashlight|screen|notification|notes?|memory|drawing|draw|camera|routine|" +
                "i-?like|i-?follow|i-?share|i-?download|download|i-?install|settings|wifi|bluetooth|volume|brightness)\\b",
            RegexOption.IGNORE_CASE
        )
        /** A plain question ("magkano ang bitcoin ngayon?") — answer it directly, no need to drive apps. */
        private val questionStartRx = Regex("^(ano|anong|ano'ng|sino|kailan|saan|bakit|paano|ilan|ilang|magkano|gaano|alin|pwede ba|puwede ba|may|meron|what|who|when|where|why|how|which|is|are|can|does|do|tell me|explain|ipaliwanag)\\b", RegexOption.IGNORE_CASE)
        private val liveInfoRx = Regex("(?i)(ngayon|today|now|latest|current|price|presyo|magkano|balita|news|weather|panahon|ulan|score|resulta|result|exchange|palitan|stock|bitcoin|crypto|nasdaq|us100|gold|dollar|piso|peso)")
        fun isPureQuestion(cmd: String) = (questionStartRx.containsMatchIn(cmd.trim()) || cmd.trim().endsWith("?")) && !phoneActionRx.containsMatchIn(cmd)
        fun needsLiveInfo(cmd: String) = liveInfoRx.containsMatchIn(cmd)
    }

    private val layer get() = svc.overlay.layer
    val history = ArrayList<String>()
    /** true when the command was said in English (no Tagalog words) -> reply in English. */
    private var en = false
    private fun t(fil: String, eng: String) = if (en) eng else fil
    /** Replayable version of what was done, so a successful command can be learned. */
    private val learned = ArrayList<String>()
    private var learnable = true
    private var usedAi = false
    val timings = ArrayList<String>()
    private var answer: String? = null


    private val system = """
Ikaw si Axis, isang AI agent na kumokontrol sa Android phone ni ${'$'}USER gamit ang accessibility.
Lubos mong naiintindihan ang Tagalog, Filipino, English at Taglish — kasama ang kolokyal at text-speak:
"paki-", "pa-" (pabukas, pa-play, pakisend), "nga", "naman", "lang", "yung/ung/yng", "kay/si/ni", "mo/ko",
"i-chat/i-PM/i-text/i-message mo si X" = mag-message kay X, "sabihin mo kay X na Y" = i-message si X ng Y,
"patugtugin/pa-play" = i-play, "hanapin/pahanap" = i-search, "balik" = back, "taas/baba" = scroll up/down,
"yung pula/yung nasa taas/yung pangalawa" = tukuyin gamit ang screenshot at posisyon.
Unawain ang IBIG SABIHIN, hindi lang ang salita. Kung ang mensahe para sa ibang tao ay nasa Tagalog/Taglish, i-type ito nang eksakto (huwag isalin).
Sumagot sa "say" gamit ang parehong wika na ginamit ni ${'$'}USER.
Bawat hakbang, bibigyan ka ng utos, ng mga nagawa na, at ng listahan ng mga elemento sa screen (may [numero]).
Sumagot ng EKSAKTONG isang JSON object. Puwedeng isang aksyon:
{"thought":"maikling dahilan","action":"...", ...}
o hanggang 4 na sunod-sunod na aksyon kung HINDI na kailangang makita ang bagong screen sa pagitan (hal. type tapos enter, o type tapos click ng Send na nakikita na):
{"thought":"...","actions":[{"action":"type","id":5,"text":"hello"},{"action":"click","id":9}]}

Mga action:
- {"action":"open_app","app":"pangalan ng app"}   (pangalan lang na sinabi ng user; hahanapin ko ito)
- {"action":"youtube_search","query":"..."}   (diretsong bubuksan ang YouTube search results)
- {"action":"open_url","url":"https://..."}
- {"action":"click","id":N}                   (i-click ang elemento [N])
- {"action":"tap","x":X,"y":Y}                (kapag posisyon ang sinabi, gaya ng "kanang itaas")
- {"action":"type","id":N,"text":"..."}       (i-type sa text field [N]; kung walang id, sa naka-focus)
- {"action":"enter"}                          (pindutin ang Enter/Search sa keyboard)
- {"action":"scroll","direction":"up|down|left|right"}  (down = tingnan ang nasa ibaba)
- {"action":"back"} | {"action":"home"} | {"action":"close_app"}
- {"action":"wait"}                           (hintayin mag-load)
- {"action":"done","say":"maikling sagot o ulat sa Taglish"}
- {"action":"fail","say":"bakit hindi magawa"}

May kasamang SCREENSHOT ng screen. Ang mga pulang kahon na may numero ay ang mga [id] sa listahan. Gamitin ang screenshot para makita ang mga icon na walang label (hal. arrow = Send, magnifier = Search, ⋮ = more).
Ang #pangalan ay internal na id ng button (hal. #send_button) — malaking tulong ito.

Mga patakaran:
- Gamitin lang ang mga [id] na nasa listahan ngayon. Kapag magbabago ang screen (bubukas ng app/page), isang aksyon lang.
- Kung may "⚠ WALANG NAGBAGO" sa nagawa na, HUWAG ulitin ang parehong aksyon; pumili ng ibang paraan.
- Maikli lang ang "thought" (wala pang 8 salita) para mabilis.
- Para buksan ang app, gamitin ang open_app (hindi kailangang hanapin ang icon). Kung pagbukas lang ng app ang buong utos, isabay na ang done: {"actions":[{"action":"open_app","app":"X"},{"action":"done","say":"Binuksan ko ang X."}]}
- Para mag-message sa Messenger: buksan ang Messenger, i-click ang search, i-type ang pangalan, piliin ang tamang tao, i-type ang message sa message box, tapos i-click ang Send.
- Kung "i-play" ang unang video, i-click ang unang resulta na video (hindi ad, hindi Shorts kung hindi hiniling).
- Kung tanong ito na masasagot mula sa ALAALA MO o sa sarili mong kaalaman, sagutin agad ng done (walang kailangang gawin sa phone).
- Kapag tapos na ang utos (nakita mo sa screen), sagutin ng done. Kapag tanong lang at walang kailangang gawin sa phone, done na may sagot.
- Huwag gumalaw sa banking, payment o password screens. Huwag mag-imbento ng message na hindi sinabi ng user.
""".trimIndent()

    // ---------- FAST PATH: simple commands run instantly, no AI call ----------
    private val openRx = Regex("^(?:axis,?\\s*)?(?:paki-?|pa-?)?(?:buksan|buksan mo|bukas|bukas mo|i-?open|open|bukas|launch|start|patakbuhin|open mo|go to|go into|take me to|switch to|pumunta sa|punta sa|pumunta ka sa|lipat sa|lumipat sa)(?: mo)?(?: nga| naman| lang| na)*(?: ang| yung| ung| yng| si| the| sa)?\\s+(.+?)(?:\\s+(?:nga|naman|lang|please|po))*$", RegexOption.IGNORE_CASE)
    private val closeRx = Regex("^(?:axis,?\\s*)?(?:paki-?|pa-?)?(?:isara|isara mo|sara|sarado|i-?close|close|patayin ang app)(?: mo)?(?: nga| naman| lang| na)*(?: ang| yung| ung| the)?(?:\\s+.*)?$", RegexOption.IGNORE_CASE)
    private val ytRx = Regex("(?:i-?search|hanapin|pahanap|hanap|search|i-?look up)(?: mo)?(?: nga| naman| lang)*(?: ang| yung| ung| for)?\\s+(.+?)(?:\\s+(?:sa|on)\\s+youtube)?(?:\\s+(?:nga|naman|po))*$", RegexOption.IGNORE_CASE)
    private val splitRx = Regex("\\s+(?:at|tapos|then|and|pagkatapos|saka|tsaka|pagkatapos nun|tapos nun)\\s+|,\\s*", RegexOption.IGNORE_CASE)

    /** Returns the remaining part of the command for the AI, or null if fully handled. */
    // ---------- whole-command features (memory, notes, routines, canvas, teach, screen) ----------
    private fun rx(p: String) = Regex(p, RegexOption.IGNORE_CASE)
    private val memAddRx = rx("^(?:update (?:your|ang) memory|remember(?: that)?|tandaan mo(?: na| ito| to| ang| na ang)?|alalahanin mo|i-?remember mo|i-?save (?:mo )?sa memory|add to (?:your )?memory)\\s*[:,-]?\\s*(.+)$")
    private val memListRx = rx("^(?:what(?:'s| is) in your memory|show (?:your )?memory|read (?:your )?memory|ano(?:ng| ang) (?:laman ng )?memory mo|ano(?:ng| ang) natatandaan mo)\\??$")
    private val memClearRx = rx("^(?:clear (?:your )?memory|burahin (?:mo )?(?:ang |lahat ng )?memory)$")
    private val memForgetRx = rx("^(?:forget|kalimutan mo(?: na)?)\\s+(.+)$")
    private val memAskRx = rx("^(?:what do you (?:remember|know) about|ano(?:ng| ang) (?:alam|natatandaan) mo (?:tungkol )?(?:sa|kay))\\s+(.+?)\\??$")
    private val noteAddRx = rx("^(?:update (?:your|my|ang) notes?|add (?:to )?(?:my |your )?notes?|i-?note mo(?: na| ito| to)?|isulat mo(?: sa notes?)?|ilista mo|ilagay mo sa notes?|take (?:a )?note|new note|pa-?note)\\s*[:,-]?\\s*(.+)$")
    private val noteClearRx = rx("^(?:clear (?:your |my |the )?notes?|burahin (?:mo )?(?:ang |lahat ng )?notes?|delete (?:all )?(?:my )?notes?)$")
    private val noteReadRx = rx("^(?:read (?:my |your |the )?notes?|show (?:my )?notes?|ano(?:ng| ang) notes? (?:ko|mo)|basahin (?:mo )?(?:ang |yung |ung )?notes?(?: ko)?|ano(?:ng| ang)? (?:nasa |laman ng )?notes? ko)\\??$")
    private val noteAskRx = rx("^(?:(?:may|meron(?:g)?) (?:ba )?(?:akong |kang )?notes? (?:ba )?(?:tungkol sa|about|sa)|do (?:i|you) have (?:any )?notes? (?:about|on)|is there (?:a )?note (?:about|on))\\s+(.+?)\\??$")
    private val teachRx = rx("^(?:turuan kita(?: ng| kung paano)?|teach you(?: how to)?|record(?: routine)?|i-?record mo)\\s+(.+)$")
    private val teachStopRx = rx("^(?:tapos na(?: ang record)?|stop recording|done recording|i-?save mo na|ok(?:ay)? tapos na)$")
    private val routineAddRx = rx("^(?:gumawa ng routine|create (?:a )?routine|new routine)\\s+(.+?)\\s*[:,-]\\s*(.+)$")
    private val screenRx = rx("(ano(?:ng| ang) (?:nasa|nakikita sa) screen|what(?:'s| is) on (?:my |the )?screen|explain (?:this|the screen|ito)|summari[sz]e (?:this|the screen|ito)|ibuod mo|ipaliwanag mo(?: ito| ang screen)?|translate (?:this|the screen)|isalin mo(?: ito)?)")
    private val drawRx = rx("^(?:mag-?drawing|magdrawing|gumuhit|iguhit mo|i-?drawing mo|draw|mag-?drawing ka)(?: ka)?(?: ng| mo ang| mo| a| an| me a| me an| me)?\\s+(.+)$")
    private val seeOpenRx = rx("(see the world|tingnan (mo )?ang mundo|buksan (mo )?ang (camera|mata) ni axis|open (your|axis) camera|axis camera|gamitin (mo )?ang camera mo)")
    private val seeAskRx = rx("(nakikita|see|ito|this|that|iyan|yan|describe|ilarawan|basahin|read)")
    private val canvasOpenRx = rx("^(?:buksan(?: mo)?(?: ang)?|open)\\s+(?:axis )?canvas$")

    private suspend fun features(cmd: String): String? {
        val c = cmd.trim().trimEnd('.', '!')
        memAddRx.find(c)?.let { Store.remember(it.groupValues[1]); history.add("memory+"); return t("Natandaan ko: ", "Got it, I'll remember: ") + it.groupValues[1] }
        if (memClearRx.matches(c)) { Store.clearMemory(); history.add("memory clear"); return t("Na-clear ko ang memory ko.", "Memory cleared.") }
        if (memListRx.matches(c)) {
            val m = Store.memory()
            if (m.isEmpty()) return t("Wala pa akong natatandaan.", "My memory is empty.")
            svc.overlay.showAnswer("🧠 Memory ni Axis", m.take(30).joinToString("\n") { "• ${it.text}" })
            return "May ${m.size} akong natatandaan. " + m.take(3).joinToString(". ") { it.text }
        }
        memForgetRx.find(c)?.let { val n = Store.forget(it.groupValues[1]); return if (n > 0) "Kinalimutan ko na ang $n na alaala." else "Wala akong ganoong natatandaan." }
        memAskRx.find(c)?.let {
            val hits = Store.search(Store.memory(), it.groupValues[1])
            return if (hits.isEmpty()) "Wala akong natatandaan tungkol diyan." else hits.joinToString(". ") { h -> h.text }
        }
        noteAddRx.find(c)?.let { Store.addNote(it.groupValues[1]); history.add("note+"); return t("Naisulat sa notes: ", "Added to your notes: ") + it.groupValues[1] }
        if (noteClearRx.matches(c)) { Store.clearNotes(); return t("Na-clear ko ang lahat ng notes.", "All notes cleared.") }
        if (noteReadRx.matches(c)) {
            val n = Store.notes()
            if (n.isEmpty()) return t("Wala kang notes.", "You have no notes.")
            svc.overlay.showAnswer("📝 Notes", n.take(40).mapIndexed { i, e -> "${i + 1}. ${e.text}" }.joinToString("\n"))
            return "May ${n.size} kang notes. " + n.take(3).mapIndexed { i, e -> "${i + 1}: ${e.text}" }.joinToString(". ")
        }
        noteAskRx.find(c)?.let {
            val hits = Store.search(Store.notes(), it.groupValues[1])
            if (hits.isEmpty()) return t("Wala kang notes tungkol sa ", "No notes about ") + it.groupValues[1] + "."
            svc.overlay.showAnswer("📝 Notes: ${it.groupValues[1]}", hits.joinToString("\n") { h -> "• ${h.text}" })
            return "Oo, may ${hits.size}: " + hits.joinToString(". ") { h -> h.text }
        }
        teachRx.find(c)?.let { svc.startRecording(it.groupValues[1].trim()); return "Sige, nanonood ako. Gawin mo na, tapos sabihin ang \"tapos na\"." }
        if (teachStopRx.matches(c)) return svc.stopRecording()
        routineAddRx.find(c)?.let {
            val steps = it.groupValues[2].split(splitRx).map { s -> s.trim() }.filter { s -> s.isNotEmpty() }
            Store.putRoutine(Routine(it.groupValues[1].trim(), steps))
            return "Na-save ang routine \"${it.groupValues[1].trim()}\" (${steps.size} hakbang)."
        }
        if (canvasOpenRx.matches(c)) { svc.openCanvas(null); return "Binuksan ang Axis Canvas." }
        drawRx.find(c)?.let { svc.openCanvas(it.groupValues[1].trim()); return "Gumuguhit na ako sa Axis Canvas…" }
        if (seeOpenRx.containsMatchIn(c)) { svc.openSee(); return "Binuksan ko ang mata ko. Itanong mo kung ano ang nakikita ko." }
        SeeActivity.current?.let { cam ->
            // camera is open: questions are about what it sees
            if (wantsSpokenAnswer(c) || seeAskRx.containsMatchIn(c)) return cam.ask(c)
        }
        if (screenRx.containsMatchIn(c)) return explainScreen(c)
        Store.findRoutine(c)?.let { return runRoutine(it) }
        return null
    }

    private suspend fun runRoutine(r: Routine): String {
        layer.status = "Routine: ${r.name}"
        for ((i, step) in r.steps.withIndex()) {
            layer.caption = "${i + 1}/${r.steps.size}: ${step.removePrefix("@")}"
            if (step.startsWith("@")) {
                if (!svc.replayStep(step)) return "Huminto ang routine sa hakbang ${i + 1} (${step.substringAfter(':').take(30)})."
                svc.waitForIdle(minMs = 250, quietMs = 300, maxMs = 2500)
            } else {
                val res = Agent(svc).run(step)
                if (res.startsWith("May error") || res.startsWith("Sige, hindi")) return "Huminto ang routine: $res"
            }
        }
        return "Tapos ang routine na ${r.name}."
    }

    /** "What's on my screen?" — read all text on screen and let Gemini explain / summarize / translate. */
    private suspend fun explainScreen(question: String): String {
        if (!svc.isOnline()) return "Kailangan ng internet para ipaliwanag ang screen."
        val els = svc.readScreen()
        val text = els.map { it.text }.filter { it.isNotBlank() }.distinct().joinToString("\n").take(7000)
        layer.status = "Reader: binabasa ang buong screen…"
        val scan = svc.scope.launch { scanAnimation(els) }
        val g = Gemini(svc.prefs.apiKey, svc.prefs.model) { m -> svc.prefs.model = m }
        val r = try {
            g.askJson(
                "Ikaw si Axis. Sagutin ang tanong tungkol sa laman ng screen ng phone. Taglish, malinaw, maikli (hanggang 6 na pangungusap). Sumagot ng JSON: {\"say\":\"...\"}",
                "TANONG: $question\n\nLAMAN NG SCREEN:\n$text", maxTokens = 900
            )
        } finally { scan.cancel(); layer.highlights = emptyList() }
        val say = r.optString("say").ifBlank { "Hindi ko maintindihan ang screen." }
        svc.overlay.showAnswer("👁 Ano ang nasa screen", say)
        return say
    }

    // ---------- offline screen actions: type / send / enter / click / scroll / clear ----------
    private val typeRx = Regex("^(?:type|write|enter text|input|i-?type(?: mo)?|isulat mo)(?: this| in| ang)?\\s*[:,-]?\\s+(.+?)(?:[,.]?\\s+(?:and|then|at|tapos)\\s+(send(?: it)?|press send|press enter|enter|search|submit|post(?: it)?|i-?send))?$", RegexOption.IGNORE_CASE)
    private val sendRx = Regex("^(?:send(?: it| the message| na)?|press send|tap send|click send|i-?send(?: mo)?(?: na)?|ipadala(?: mo)?(?: na)?)$", RegexOption.IGNORE_CASE)
    private val enterRx = Regex("^(?:press enter|enter|hit enter|press search|submit|i-?enter)$", RegexOption.IGNORE_CASE)
    private val clickRx = Regex("^(?:click on|tap on|press on|click|clock|klick|tap|press|select|choose|open the video|play|pindutin(?: mo)?|i-?click(?: mo)?|i-?tap(?: mo)?)(?: on| the| ang| yung)*\\s+(.+?)(?:\\s+button)?$", RegexOption.IGNORE_CASE)
    private val scrollRx = Regex("^(?:scroll|swipe|mag-?scroll)\\s+(up|down|left|right|pataas|pababa)$|^(?:page|go) (down|up)$", RegexOption.IGNORE_CASE)
    private val clearTextRx = Regex("^(?:clear|delete|erase|burahin)(?: the| all| ang| lahat ng)* (?:text|typed text|message|tinype)$", RegexOption.IGNORE_CASE)
    private val sendLabelRx = Regex("(?i)^(send|ipadala|post|reply|submit|share)$|send_button|send|composer_send")

    private fun findSend(els: List<UiElement>) =
        els.firstOrNull { sendLabelRx.containsMatchIn(it.text) || it.rid.contains("send", true) }

    private suspend fun clickWithCursor(e: UiElement): Boolean {
        layer.focusRect = e.bounds
        moveClickerTo(e.bounds.exactCenterX(), e.bounds.exactCenterY())
        layer.clicker.ripple = 0.01f
        val ok = svc.clickElement(e)
        layer.focusRect = null
        return ok
    }

    private suspend fun doSend(): String? {
        svc.waitForIdle(minMs = 150, quietMs = 180, maxMs = 800)
        val btn = findSend(svc.readScreen()) ?: return if (svc.pressEnter()) t("Pinindot ang Enter.", "Pressed Enter.") else t("Walang Send button sa screen.", "I can't find a Send button on this screen.")
        if (svc.prefs.confirmSend && !svc.confirm(t("I-send?", "Send it?"))) return t("Hindi ko itinuloy.", "Okay, not sent.")
        return if (clickWithCursor(btn)) t("Naipadala.", "Sent.") else t("Hindi ma-pindot ang Send.", "Couldn't tap Send.")
    }

    /** Things done directly on the current screen, no AI needed (work offline). */
    private suspend fun screenAction(c: String): String? {
        val lowerC = c.lowercase()
        en = !Regex("(?i)\\b(ang|ng|mo|na|po|nga|yung|i-?type|isulat|pindutin|ipadala|burahin|mag-?scroll|pataas|pababa)\\b").containsMatchIn(c)
        layer.clicker.visible = true
        typeRx.find(c)?.let { m ->
            val text = m.groupValues[1].trim()
            val then = m.groupValues[2].lowercase()
            val els = svc.readScreen()
            val field = els.firstOrNull { it.editable && it.state.contains("focused") } ?: els.firstOrNull { it.editable }
            field?.let { moveClickerTo(it.bounds.exactCenterX(), it.bounds.exactCenterY()) }
            if (!svc.typeInto(field, text)) return t("Walang text box sa screen na mata-type-an.", "There's no text box on this screen to type in.")
            history.add("@type:$text")
            if (then.isBlank()) return t("Na-type: $text", "Typed: $text")
            return if (then.contains("enter") || then.contains("search") || then.contains("submit")) {
                if (svc.pressEnter()) t("Na-type at pinindot ang Enter.", "Typed and pressed Enter.") else doSend()
            } else doSend()
        }
        if (Regex("(?i)^(?:search|click search|clock search|tap search|open search|hanap|search bar)$").matches(lowerC)) {
            val els = svc.readScreen()
            val e = els.firstOrNull { it.editable && (it.text.contains("search", true) || it.rid.contains("search", true)) }
                ?: els.firstOrNull { it.text.equals("search", true) || it.text.contains("search", true) || it.rid.contains("search", true) }
                ?: return t("Walang Search sa screen na ito.", "There's no Search on this screen.")
            return if (clickWithCursor(e)) t("Binuksan ang Search. Sabihin: \"Type …\"", "Search opened. Now say: \"Type …\"") else t("Hindi ma-pindot ang Search.", "Couldn't tap Search.")
        }
        if (sendRx.matches(lowerC)) return doSend()
        if (enterRx.matches(lowerC)) return if (svc.pressEnter()) t("Pinindot ang Enter.", "Pressed Enter.") else t("Walang Enter dito.", "No Enter key here.")
        if (clearTextRx.matches(lowerC)) {
            val els = svc.readScreen()
            val f = els.firstOrNull { it.editable && it.state.contains("focused") } ?: els.firstOrNull { it.editable }
                ?: return t("Walang text box.", "No text box here.")
            val args = android.os.Bundle().apply { putCharSequence(android.view.accessibility.AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, "") }
            f.node.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_SET_TEXT, args)
            return t("Binura ang text.", "Text cleared.")
        }
        scrollRx.find(lowerC)?.let { m ->
            val dir = (m.groupValues[1].ifBlank { m.groupValues[2] }).let { if (it == "pataas") "up" else if (it == "pababa") "down" else it }
            svc.swipe(when (dir) { "down" -> "up"; "up" -> "down"; "left" -> "right"; else -> "left" })
            return t("Nag-scroll $dir.", "Scrolled $dir.")
        }
        clickRx.find(c)?.let { m ->
            val target = m.groupValues[1].trim().trimEnd('.', '!')
            if (target.isBlank() || target.split(" ").size > 6) return null
            val els = svc.readScreen()
            // ignore punctuation/dashes so "Bruno Mars Versace on the floor" finds "Bruno Mars - Versace On The Floor [Official Video]"
            fun clean(x: String) = x.lowercase().replace(Regex("[^\\p{L}\\p{N} ]"), " ").replace(Regex("\\s+"), " ").trim()
            val tc = clean(target)
            val tWords = tc.split(" ").filter { it.length >= 2 }
            val byWords = if (tWords.isEmpty()) null else els.filter { it.text.isNotBlank() }
                .map { el -> el to tWords.count { w -> clean(el.text).split(" ").any { it == w || (w.length >= 4 && it.startsWith(w)) } } }
                .filter { it.second * 10 >= tWords.size * 7 }                  // at least 70% of the words
                .maxWithOrNull(compareBy<Pair<UiElement, Int>>({ it.second }, { if (it.first.clickable) 1 else 0 }, { -it.first.text.length }))?.first
            val e = els.firstOrNull { clean(it.text) == tc }
                ?: els.firstOrNull { it.clickable && clean(it.text).startsWith(tc) }
                ?: els.firstOrNull { clean(it.text).contains(tc) }
                ?: byWords
                ?: els.firstOrNull { it.rid.replace('_', ' ').contains(target, true) }
            if (e == null) {
                // not on screen by name: let Gemini try if it can, otherwise say so clearly
                if (svc.isOnline() && !Gemini.quotaOut()) return null
                return t("Hindi ko makita ang \"$target\" sa screen. Subukan ang ibang salita na nakasulat mismo sa screen, o mag-scroll muna.",
                         "I can't find \"$target\" on this screen. Try words exactly as written on screen, or scroll first.")
            }
            if (svc.prefs.confirmSend && sendWords.containsMatchIn(e.text) && !svc.confirm(t("I-${e.text}?", "${e.text}?"))) return t("Hindi ko itinuloy.", "Okay, cancelled.")
            return if (clickWithCursor(e)) t("Pinindot: ${e.text.ifBlank { target }}", "Tapped: ${e.text.ifBlank { target }}") else t("Hindi ma-pindot.", "Couldn't tap it.")
        }
        return null
    }

    /** Cleans a spoken command: trailing dots, fillers ("now", "okay", "please", "hey Axis"), "the/my". */
    private fun normalize(c: String): String {
        var t = c.trim().trimEnd('.', '!', '?', ',').trim()
        val filler = Regex("^(?:(?:hey |hi |ok |okay )?axis[,.]?|now[,.]?|okay[,.]?|ok[,.]?|so[,.]?|please|pls|sige[,.]?|ngayon[,.]?|can you|could you|pwede bang|puwede bang|pwede mo bang|paki)\\s+", RegexOption.IGNORE_CASE)
        repeat(3) { t = t.replace(filler, "") }
        return t.trim()
    }

    private suspend fun fastPath(rawCommand: String): String? {
        val command = normalize(rawCommand)
        en = !Regex("(?i)\\b(ang|ng|mga|sa|ko|mo|na|ay|po|ba|nga|naman|yung|ung|buksan|isara|anong|ano|paki|tandaan|basahin|alas|ngayon|gisingin|i-?search|hanapin|kay|si|ni|lang|ako|ikaw)\\b").containsMatchIn(command)
        features(command)?.let { answer = it; return null }
        screenAction(command)?.let { answer = it; return null }
        val parts = command.trim().split(splitRx).map { it.trim().trimEnd('.', '!', ',') }.filter { it.isNotEmpty() }
        if (parts.isEmpty()) return command
        val first = parts[0]
        val rest = parts.drop(1).joinToString(" at ")
        val lower = first.lowercase()

        // ---- alarm & timer (exact, instant, offline) ----
        if (Regex("(?i)(alarm|gisingin|gising(in)? mo|wake me|i-?alarm|pa-?alarm)").containsMatchIn(first)) {
            val c = TimeParse.parse(first)
            if (c != null) {
                val label = Regex("(?i)(?:para sa|for|label)\\s+(.+)$").find(first)?.groupValues?.get(1)
                if (svc.setAlarm(c.hour, c.minute, label)) {
                    history.add("alarm ${TimeParse.format(c)}"); answer = t("Naka-set ang alarm sa ${TimeParse.format(c)}.", "Alarm set for ${TimeParse.format(c)}.")
                    return rest.ifBlank { null }
                }
            } else { answer = t("Anong oras ang alarm? Hal. \"alarm 5:15 AM\".", "What time? Say for example: \"set an alarm for 5:15 AM\"."); return null }
        }
        if (Regex("(?i)(timer|countdown|i-?time mo)").containsMatchIn(first)) {
            val secs = TimeParse.parseDuration(first)
            if (secs != null && svc.setTimer(secs, null)) {
                val mins = secs / 60; val sec = secs % 60
                history.add("timer $secs"); answer = t("Naka-set ang timer: ", "Timer set: ") + "${if (mins > 0) "$mins min " else ""}${if (sec > 0) "$sec sec" else ""}".trim()
                return rest.ifBlank { null }
            }
        }

        // ---- flashlight (instant, offline) ----
        if (Regex("(?i)(flash ?light|flashlight|torch|ilaw ng phone|ilaw ng cellphone)").containsMatchIn(first)) {
            val off = Regex("(?i)\\b(off|patayin|i-?off|isara|turn off|patay)\\b").containsMatchIn(first)
            val on = Regex("(?i)\\b(on|buksan|i-?on|turn on|sindihan|bukas)\\b").containsMatchIn(first)
            val want: Boolean? = when { off -> false; on -> true; else -> null }
            if (svc.setTorch(want)) { history.add("torch"); answer = if (want == false) "Flashlight off." else "Flashlight on."; return rest.ifBlank { null } }
        }

        // ---- instant answers (no internet needed) ----
        if (Regex("(?i)(what time|what's the time|whats the time|current time|time now|tell me the time|anong oras|ano ang oras|time na|oras na)").containsMatchIn(first)) {
            val tm = java.text.SimpleDateFormat("h:mm a", java.util.Locale.US).format(java.util.Date())
            history.add("time"); answer = t("Alas $tm na.", "It's $tm."); return null
        }
        if (Regex("(?i)(what('s| is)? (the|today's) date|date today|today's date|what day|which day|anong petsa|ano ang petsa|anong araw)").containsMatchIn(first)) {
            val dt = java.text.SimpleDateFormat("EEEE, MMMM d", java.util.Locale.US).format(java.util.Date())
            history.add("date"); answer = t("Ngayon ay $dt.", "Today is $dt."); return null
        }
        if (Regex("(?i)(read|check|any|basahin|basa).*(notif)").containsMatchIn(first)) {
            history.add("notif"); answer = svc.readNotifications(messagesOnly = false); return null
        }
        if (Regex("(?i)(read|basahin|basa).*(message|mensahe|chat|text)").containsMatchIn(first) &&
            !Regex("(?i)\\b(sa|in|from|ni|kay)\\b").containsMatchIn(first)) {
            val r = svc.readNotifications(messagesOnly = true)
            if (!r.startsWith("Walang")) { history.add("msgs"); answer = r; return null }
            // nothing in notifications -> let the AI read the open chat on screen
        }
        // home / back in many phrasings ("go back to my home screen", "balik sa home", "go to homepage")
        if (Regex("(?i)\\b(home ?screen|home ?page|homepage|homescreen|home)\\b").containsMatchIn(first) &&
            Regex("(?i)^(?:please |paki-?|pa-?)?(go|go back|back|balik|bumalik|pumunta|punta|return|take me|dalhin mo ako|uwi|umuwi|home|sa)\\b").containsMatchIn(lower)) {
            svc.home(); history.add("home"); answer = t("Nasa home screen na.", "You're on the home screen."); return rest.ifBlank { null }
        }
        if (Regex("(?i)^(?:please |paki-?)?(go back|back|bumalik|balik|bumalik ka|previous|nakaraan)(?: (?:ka|na|nga|please|po))*$").matches(lower)) {
            svc.back(); history.add("back"); return rest.ifBlank { null }
        }
        // "open Chrome and search for X", "i-google mo ang X", "search X on Google"
        Regex("(?i)(?:i-?google(?: mo)?|^google(?! chrome)|search(?: for)?|i-?search(?: mo)?|hanapin(?: mo)?|look up)(?: ang| yung| for)?\\s+(.+?)$").find(
            if (parts.size > 1 && Regex("(?i)(chrome|google|browser)").containsMatchIn(first)) parts[1] else first
        )?.let { m ->
            val wantsWeb = Regex("(?i)(chrome|google|browser|web)").containsMatchIn(command) && !lower.contains("youtube")
            if (wantsWeb) {
                val q = m.groupValues[1]
                    .replace(Regex("(?i)\\b(?:sa|on|in|using|gamit ang)\\s+(?:the\\s+)?(?:google chrome|chrome|google|browser|internet)\\b"), " ")
                    .replace(Regex("(?i)\\b(?:google chrome|chrome browser)\\b"), " ")
                    .replace(Regex("\\s+"), " ").trim()
                    .replace(Regex("(?i)^(?:google|chrome|the web|the internet)\\s+"), "")
                    .replace(Regex("(?i)^(?:ang|yung|ung|for|the)\\s+"), "")
                    .trimEnd('.', '!', '?')
                if (q.isNotBlank()) {
                    val chrome = AppRepo.apps.firstOrNull { it.pkg == "com.android.chrome" }?.pkg
                    svc.openUrl("https://www.google.com/search?q=" + java.net.URLEncoder.encode(q, "UTF-8"), chrome)
                    history.add("google $q"); answer = t("Hinanap sa Google: $q", "Searched Google for: $q")
                    val consumed = if (parts.size > 1 && Regex("(?i)(chrome|google|browser)").containsMatchIn(first)) 2 else 1
                    return parts.drop(consumed).joinToString(" at ").ifBlank { null }
                }
            }
        }
        if (closeRx.matches(first)) {
            layer.status = "Axis: isinasara ang app"
            svc.closeCurrentApp(); history.add("close_app -> isinara"); return rest.ifBlank { null }
        }
        // "i-search sa YouTube ang X" / "search X on youtube"
        if (lower.contains("youtube") && ytRx.containsMatchIn(first.replace(Regex("(?i)sa youtube|on youtube|youtube"), " youtube").trim())) {
            val q = ytRx.find(first)?.groupValues?.get(1)?.replace(Regex("(?i)\\b(sa|on)? ?youtube\\b"), "")?.trim()
                ?.replace(Regex("(?i)^(?:for|ang|yung|the)\\s+"), "")?.trim()
            if (!q.isNullOrBlank()) {
                act("youtube_search", JSONObject().put("query", q), emptyList())
                history.add("youtube_search $q -> tapos na")
                return rest.ifBlank { null }
            }
        }
        openRx.find(first)?.let { m ->
            val name = m.groupValues[1]
                .replace(Regex("(?i)^(?:the|my|ang|yung|ung|aking|ko|sa)\\s+"), "")
                .replace(Regex("(?i)^(?:the|my|ang|yung|ung|aking)\\s+"), "")
                .replace(Regex("(?i)\\s+(?:app|apps|application|applications|na app|ko|mo|please|po|nga)$"), "")
                .replace(Regex("(?i)\\s+(?:app|application)$"), "")
                .trim().trimEnd('.', '!')
            val n = name.lowercase()
            val app = AppRepo.find(name)?.takeIf { a ->
                val l = a.label.lowercase()
                // only when the whole phrase IS the app name (not "chat ni Con sa Messenger")
                n == l || l.startsWith(n) || (n.startsWith(l) && n.length <= l.length + 4) ||
                    (n.endsWith(l) && n.length <= l.length + 8)      // "google chrome" -> Chrome
            }
            if (app != null) {
                // "buksan ang youtube at i-search X" -> open via search directly
                if (app.pkg == "com.google.android.youtube" && parts.size > 1) {
                    val q = ytRx.find(parts[1])?.groupValues?.get(1)
                    if (!q.isNullOrBlank()) {
                        act("youtube_search", JSONObject().put("query", q.trim()), emptyList())
                        history.add("youtube_search $q -> tapos na (nasa results na)")
                        return parts.drop(2).joinToString(" at ").ifBlank { null }
                    }
                }
                act("open_app", JSONObject().put("app", app.label), emptyList())
                history.add("open_app ${app.label} -> nabuksan")
                return rest.ifBlank { null }
            }
        }
        return command
    }

    suspend fun run(command: String): String {
        val prefs = svc.prefs
        val gemini = Gemini(prefs.apiKey, prefs.model) { m -> prefs.model = m }
        val sys = system.replace("\$USER", prefs.userName)
        val apps = AppRepo.apps.joinToString(", ") { it.label }.take(2000)
        val (sw, sh) = svc.screenSize()

        layer.reader.visible = true
        layer.planner.visible = true
        layer.clicker.visible = true

        // 0) Already learned this exact command? Replay it quickly (no AI needed)
        Store.learnedFor(command)?.let { steps ->
            layer.status = "⚡ Natutunan ko na ito — inuulit…"
            var ok = true
            for (st in steps) {
                if (!svc.replayStep(st)) { ok = false; break }
                svc.waitForIdle(minMs = 200, quietMs = 280, maxMs = 2500)
            }
            if (ok) return "Tapos na."
            Store.forgetLearned(command)          // the app changed: learn it again below
            history.add("(hindi gumana ang dating paraan, susubok ng bago)")
        }

        // 1) Instant local handling for simple parts
        val remaining = fastPath(command) ?: return answer ?: "Tapos na."

        // 2) Plain question? Answer straight away (with live Google Search) instead of opening the browser
        if (history.isEmpty() && svc.isOnline() && isPureQuestion(command)) {
            layer.status = "Planner: hinahanapan ka ng sagot…"
            layer.planner.bubble = "nag-iisip…"
            val mem = Store.memory().take(20).joinToString("\n") { "- " + it.text }
            val ans = try {
                gemini.answerWithSearch(
                    "Ikaw si Axis, assistant ni ${prefs.userName} (Pilipinas, oras ngayon: ${java.text.SimpleDateFormat("MMM d yyyy h:mm a", java.util.Locale.US).format(java.util.Date())}). " +
                        "Sagutin nang diretso, tama at maikli (1–4 pangungusap), sa parehong wika ng tanong (Tagalog/Taglish/English). " +
                        "Gamitin ang Google Search para sa presyo, balita, panahon at iba pang nagbabago. Walang markdown." +
                        (if (mem.isNotBlank()) "\nAlaala tungkol kay ${prefs.userName}:\n$mem" else ""),
                    command, search = needsLiveInfo(command)
                )
            } catch (e: Exception) { "" }
            if (ans.isNotBlank()) {
                svc.overlay.showAnswer("💬 ${command.take(60)}", ans)
                return ans
            }
            // if that failed, fall through to the normal agent
        }
        val handledLocally = history.isNotEmpty()
        if (!svc.isOnline()) {
            if (!handledLocally && wantsSpokenAnswer(command)) {
                val hits = Store.search(Store.memory() + Store.notes(), command, 3)
                if (hits.isNotEmpty()) return hits.joinToString(". ") { it.text }
            }
            return if (handledLocally) "Nagawa ko ang kaya offline. Kailangan ng internet para sa natitira: $remaining"
            else "Walang internet. Offline, kaya ko lang: buksan/isara ang app, back, home."
        }

        for (step in 1..25) {
            // 2) Smart wait: continue as soon as the screen stops changing
            svc.waitForIdle(minMs = if (step == 1 && !handledLocally) 40 else 120, quietMs = 180, maxMs = 900)

            val pkg = svc.currentPackage()
            if (isBlockedPkg(pkg) && pkg != svc.packageName) {
                return "Hindi ako gagalaw sa banking o payment app. Ikaw na ang bahala dito."
            }
            val els = svc.readScreen()
            layer.status = "Planner: nag-iisip…"
            layer.reader.bubble = "${els.size} elements"
            layer.planner.bubble = "nag-iisip…"
            // 3) Reader animates WHILE the Planner thinks (no waiting on animation)
            val scan = svc.scope.launch { scanAnimation(els) }

            val prompt = buildString {
                append("UTOS: ").append(command).append('\n')
                if (step == 1) {
                    val mem = Store.memory().take(25)
                    if (mem.isNotEmpty()) append("ALAALA MO (sinabi ni ${prefs.userName} na tandaan mo; gamitin kung may kinalaman):\n").append(mem.joinToString("\n") { "- " + it.text }).append('\n')
                }
                if (remaining != command) append("NATITIRANG GAGAWIN: ").append(remaining).append('\n')
                append("SCREEN: ").append(sw).append('x').append(sh).append(", app ngayon: ").append(pkg).append('\n')
                // app list only when it may be needed (saves tokens = faster)
                if (history.lastOrNull()?.contains("hindi makita ang app") == true) {
                    append("MGA APP: ").append(apps).append('\n')
                }
                append("MGA NAGAWA NA:\n")
                if (history.isEmpty()) append("(wala pa)\n") else history.takeLast(10).forEachIndexed { i, h -> append(i + 1).append(". ").append(h).append('\n') }
                append("ELEMENTO SA SCREEN:\n").append(ScreenReader.describe(els))
            }
            // see the real screen too (icons without labels), with [id] marks drawn on it
            // smart vision: only send a screenshot when it helps (unlabeled icons, or the last try didn't work)
            val unlabeled = els.count { (it.clickable || it.editable) && it.text.isBlank() && it.rid.isBlank() }
            val struggling = history.lastOrNull()?.let { it.contains("WALANG NAGBAGO") || it.contains("hindi") || it.contains("walang") } == true
            val labeled = els.count { it.text.isNotBlank() || it.rid.isNotBlank() }
            val needVision = prefs.vision && (struggling || (unlabeled >= 4 && unlabeled * 2 > labeled) || Regex("(?i)(pula|blue|asul|kulay|icon|picture|larawan|nasa (taas|baba|kanan|kaliwa)|pangalawa|una|huli|first|second|last)").containsMatchIn(command))
            val shot = if (needVision) svc.screenshotMarked(els) else null
            usedAi = true
            val tStep = System.currentTimeMillis()
            // live seconds counter, and a hint when the internet is the slow part
            val ticker = svc.scope.launch {
                while (true) {
                    delay(1000)
                    val s = (System.currentTimeMillis() - tStep) / 1000
                    layer.status = "Planner: nag-iisip… ${s}s" + if (s >= 6) " (abala si Gemini, lilipat ng model…)" else ""
                }
            }
            val reply: JSONObject = try { gemini.askJson(sys, prompt, imageJpeg = shot) } finally { scan.cancel(); ticker.cancel() }
            val secs = (System.currentTimeMillis() - tStep) / 100 / 10.0
            timings.add("hakbang $step: ${secs}s${if (shot != null) " +screenshot" else ""} [${Gemini.lastInfo}]")
            val sigBefore = ScreenReader.signature(pkg, els)
            layer.highlights = emptyList()
            layer.reader.bubble = null
            layer.planner.bubble = reply.optString("thought").ifBlank { reply.optString("action") }

            // 4) Several actions per AI call (e.g. type + send) = fewer round-trips
            val actions = ArrayList<JSONObject>()
            reply.optJSONArray("actions")?.let { arr -> for (i in 0 until minOf(arr.length(), 4)) arr.optJSONObject(i)?.let { actions.add(it) } }
            if (actions.isEmpty()) actions.add(reply)
            for ((i, a) in actions.withIndex()) {
                val action = a.optString("action")
                val note = act(action, a, els)
                history.add("$action ${a.optString("app")}${a.optString("query")}${a.optString("text")} id=${a.optInt("id", -1)} -> $note")
                if (note.startsWith("DONE:")) {
                    // remember how this was done, for next time
                    if (usedAi && learnable && learned.size >= 2 && !wantsSpokenAnswer(command)) Store.putLearned(command, learned)
                    return note.removePrefix("DONE:")
                }
                if (note.startsWith("STOP:")) return note.removePrefix("STOP:")
                if (note.startsWith("hindi") || note.startsWith("walang")) break
                if (i < actions.size - 1) svc.waitForIdle(minMs = 120, quietMs = 220, maxMs = 1200)
            }
            // verify: did that actually change anything? If not, tell the Planner to try another way
            val lastAct = actions.last().optString("action")
            if (lastAct in listOf("click", "tap", "enter")) {
                svc.waitForIdle(minMs = 250, quietMs = 280, maxMs = 1500)
                val after = svc.readScreen()
                if (ScreenReader.signature(svc.currentPackage(), after) == sigBefore) {
                    history.add("⚠ WALANG NAGBAGO sa screen pagkatapos ng huling aksyon — subukan ang ibang paraan (ibang [id], tap sa ibang bahagi, scroll, o back)")
                }
            }
        }
        return "Natapos ang 25 hakbang pero hindi ko pa nabuo ang utos. Subukan mong hatiin ang utos."
    }

    private suspend fun scanAnimation(els: List<UiElement>) {
        val picks = els.filter { it.clickable || it.editable }.shuffled().take(8)
        layer.highlights = els.take(40).map { it.bounds }
        for (e in picks) {
            layer.reader.tx = e.bounds.exactCenterX()
            layer.reader.ty = e.bounds.exactCenterY()
            delay(180)
        }
    }

    /** Glide the Axis cursor and make sure its tip is EXACTLY on the target before acting. */
    private suspend fun moveClickerTo(x: Float, y: Float) {
        val c = layer.clicker
        c.tx = x; c.ty = y
        var waited = 0
        while (waited < 300 && (kotlin.math.abs(c.x - x) > 2f || kotlin.math.abs(c.y - y) > 2f)) { delay(16); waited += 16 }
        c.x = x; c.y = y
        layer.postInvalidate()
    }

    private suspend fun act(action: String, r: JSONObject, els: List<UiElement>): String {
        val layer = this.layer
        layer.highlights = emptyList()
        when (action) {
            "open_app" -> {
                val name = r.optString("app")
                layer.status = "Axis: binubuksan ang $name"
                layer.clicker.bubble = "open $name"
                val app = svc.openApp(name) ?: return "hindi makita ang app na '$name'"
                learned.add("@open:${app.pkg}")
                svc.waitForIdle(minMs = 350, quietMs = 300, maxMs = 2500)
                return "nabuksan ang ${app.label}"
            }
            "youtube_search" -> {
                val q = r.optString("query")
                layer.status = "Axis: YouTube search \"$q\""
                val url = "https://www.youtube.com/results?search_query=" + URLEncoder.encode(q, "UTF-8")
                svc.openUrl(url, "com.google.android.youtube")
                learned.add("@yt:$q")
                svc.waitForIdle(minMs = 600, quietMs = 350, maxMs = 3000)
                return "nag-search sa YouTube ng '$q'"
            }
            "open_url" -> {
                svc.openUrl(r.optString("url"))
                learnable = false
                svc.waitForIdle(minMs = 500, quietMs = 350, maxMs = 3000)
                return "binuksan ang link"
            }
            "click" -> {
                val e = els.getOrNull(r.optInt("id", -1)) ?: return "walang ganoong id"
                layer.focusRect = e.bounds
                layer.status = "Axis: click \"${e.text.ifBlank { e.kind }}\""
                moveClickerTo(e.bounds.exactCenterX(), e.bounds.exactCenterY())
                if (needsConfirm(e.text)) {
                    val ok = svc.confirm("I-${e.text.ifBlank { "click" }}?  (utos: ${layer.caption.take(80)})")
                    if (!ok) return "STOP:Sige, hindi ko itinuloy."
                }
                layer.clicker.ripple = 0.01f
                val ok = svc.clickElement(e)
                if (e.text.isNotBlank()) learned.add("@click:${e.text}") else learnable = false
                layer.focusRect = null
                return if (ok) "na-click ang '${e.text}'" else "hindi na-click"
            }
            "tap" -> {
                val x = r.optDouble("x", -1.0).toFloat()
                val y = r.optDouble("y", -1.0).toFloat()
                if (x < 0 || y < 0) return "maling coordinates"
                layer.status = "Axis: tap sa $x,$y"
                learnable = false
                moveClickerTo(x, y)
                layer.clicker.ripple = 0.01f
                return if (svc.tap(x, y)) "na-tap" else "hindi na-tap"
            }
            "type" -> {
                val text = r.optString("text")
                val e = els.getOrNull(r.optInt("id", -1))
                if (e != null) {
                    layer.focusRect = e.bounds
                    moveClickerTo(e.bounds.exactCenterX(), e.bounds.exactCenterY())
                }
                layer.status = "Axis: nagta-type…"
                val ok = svc.typeInto(e, text)
                learned.add("@type:$text")
                layer.clicker.bubble = null
                layer.focusRect = null
                return if (ok) "na-type: '$text'" else "hindi ma-type (walang text field)"
            }
            "enter" -> {
                layer.status = "Axis: Enter"
                learned.add("@enter")
                return if (svc.pressEnter()) "pinindot ang Enter" else "walang Enter; hanapin ang search/send button"
            }
            "scroll" -> {
                val dir = r.optString("direction", "down")
                layer.status = "Axis: scroll $dir"
                val swipeDir = when (dir) { "down" -> "up"; "up" -> "down"; "left" -> "right"; else -> "left" }
                svc.swipe(swipeDir)
                learned.add("@scroll:$dir")
                return "nag-scroll $dir"
            }
            "back" -> { svc.back(); learned.add("@back"); return "back" }
            "home" -> { svc.home(); learnable = false; return "home" }
            "close_app" -> {
                layer.status = "Axis: isinasara ang app"
                svc.closeCurrentApp()
                learnable = false
                return "isinara ang app"
            }
            "wait" -> { svc.waitForIdle(minMs = 500, quietMs = 400, maxMs = 2500); return "naghintay" }
            "done" -> return "DONE:" + r.optString("say", "Tapos na.")
            "fail" -> return "STOP:" + r.optString("say", "Hindi ko ito magawa.")
            else -> return "hindi kilalang action '$action'"
        }
    }

    private fun needsConfirm(label: String): Boolean =
        svc.prefs.confirmSend && sendWords.containsMatchIn(label)
}
