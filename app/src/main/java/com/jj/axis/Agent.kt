package com.jj.axis

import kotlinx.coroutines.delay
import org.json.JSONObject
import java.net.URLEncoder

/**
 * The phone-use agent loop: read screen -> ask Gemini for ONE action -> do it -> repeat.
 * Three visible "agents" share the work: Reader (scans), Planner (decides), Axis (acts).
 */
class Agent(private val svc: AxisAccessibilityService) {

    private val layer get() = svc.overlay.layer
    private val history = ArrayList<String>()

    private val blockedPkgs = listOf(
        "gcash", "globe.gcash", "paymaya", "maya", "bdo", "bpi", "metrobank", "landbank", "unionbank",
        "securitybank", "rcbc", "pnb", "chinabank", "seabank", "gotyme", "coins.ph", "binance", "paypal",
        "wallet", "banking", "bank"
    )
    private val sendWords = Regex(
        "\\b(send|ipadala|i-send|post|i-post|share|ibahagi|publish|reply|comment|tweet|upload|submit)\\b",
        RegexOption.IGNORE_CASE
    )

    private val system = """
Ikaw si Axis, isang AI agent na kumokontrol sa Android phone ni ${'$'}USER gamit ang accessibility.
Bawat hakbang, bibigyan ka ng utos, ng mga nagawa na, at ng listahan ng mga elemento sa screen (may [numero]).
Sumagot ng EKSAKTONG isang JSON object para sa SUSUNOD na isang aksyon lang:
{"thought":"maikling dahilan","action":"...", ...}

Mga action:
- {"action":"open_app","app":"pangalan ng app"}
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

Mga patakaran:
- Isang aksyon lang bawat sagot. Gamitin lang ang mga [id] na nasa listahan ngayon.
- Para buksan ang app, gamitin ang open_app (hindi kailangang hanapin ang icon).
- Para mag-message sa Messenger: buksan ang Messenger, i-click ang search, i-type ang pangalan, piliin ang tamang tao, i-type ang message sa message box, tapos i-click ang Send.
- Kung "i-play" ang unang video, i-click ang unang resulta na video (hindi ad, hindi Shorts kung hindi hiniling).
- Kapag tapos na ang utos (nakita mo sa screen), sagutin ng done. Kapag tanong lang at walang kailangang gawin sa phone, done na may sagot.
- Huwag gumalaw sa banking, payment o password screens. Huwag mag-imbento ng message na hindi sinabi ng user.
""".trimIndent()

    suspend fun run(command: String): String {
        val prefs = svc.prefs
        val gemini = Gemini(prefs.apiKey, prefs.model) { m -> prefs.model = m }
        val sys = system.replace("\$USER", prefs.userName)
        val apps = AppRepo.apps.joinToString(", ") { it.label }.take(2500)
        val (sw, sh) = svc.screenSize()

        layer.reader.visible = true
        layer.planner.visible = true
        layer.clicker.visible = true

        for (step in 1..25) {
            delay(if (step == 1) 150 else 700)

            // ----- Reader scans the screen -----
            val pkg = svc.currentPackage()
            if (blockedPkgs.any { pkg.lowercase().contains(it) } && pkg != svc.packageName) {
                return "Hindi ako gagalaw sa banking o payment app. Ikaw na ang bahala dito."
            }
            val els = svc.readScreen()
            layer.status = "Reader: binabasa ang screen…"
            layer.reader.bubble = "${els.size} elements"
            scanAnimation(els)

            // ----- Planner decides -----
            layer.status = "Planner: nag-iisip…"
            layer.planner.bubble = "nag-iisip…"
            val prompt = buildString {
                append("UTOS: ").append(command).append('\n')
                append("SCREEN: ").append(sw).append('x').append(sh).append(", app ngayon: ").append(pkg).append('\n')
                append("MGA APP NA NAKA-INSTALL: ").append(apps).append('\n')
                append("MGA NAGAWA NA:\n")
                if (history.isEmpty()) append("(wala pa)\n") else history.takeLast(12).forEachIndexed { i, h -> append(i + 1).append(". ").append(h).append('\n') }
                append("ELEMENTO SA SCREEN:\n").append(ScreenReader.describe(els))
            }
            val reply: JSONObject = gemini.askJson(sys, prompt)
            val action = reply.optString("action")
            val thought = reply.optString("thought")
            layer.planner.bubble = thought.ifBlank { action }
            layer.reader.bubble = null

            // ----- Axis acts -----
            val note = act(action, reply, els)
            history.add("$action ${reply.optString("app")}${reply.optString("query")}${reply.optString("text")} id=${reply.optInt("id", -1)} -> $note")
            if (note.startsWith("DONE:")) return note.removePrefix("DONE:")
            if (note.startsWith("STOP:")) return note.removePrefix("STOP:")
        }
        return "Natapos ang 25 hakbang pero hindi ko pa nabuo ang utos. Subukan mong hatiin ang utos."
    }

    private suspend fun scanAnimation(els: List<UiElement>) {
        val picks = els.filter { it.clickable || it.editable }.shuffled().take(5)
        layer.highlights = els.take(40).map { it.bounds }
        for (e in picks) {
            layer.reader.tx = e.bounds.exactCenterX()
            layer.reader.ty = e.bounds.exactCenterY()
            delay(110)
        }
    }

    private suspend fun moveClickerTo(x: Float, y: Float) {
        layer.clicker.tx = x
        layer.clicker.ty = y
        delay(420)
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
                delay(1200)
                return "nabuksan ang ${app.label}"
            }
            "youtube_search" -> {
                val q = r.optString("query")
                layer.status = "Axis: YouTube search \"$q\""
                val url = "https://www.youtube.com/results?search_query=" + URLEncoder.encode(q, "UTF-8")
                svc.openUrl(url, "com.google.android.youtube")
                delay(2200)
                return "nag-search sa YouTube ng '$q'"
            }
            "open_url" -> {
                svc.openUrl(r.optString("url"))
                delay(1800)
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
                layer.focusRect = null
                return if (ok) "na-click ang '${e.text}'" else "hindi na-click"
            }
            "tap" -> {
                val x = r.optDouble("x", -1.0).toFloat()
                val y = r.optDouble("y", -1.0).toFloat()
                if (x < 0 || y < 0) return "maling coordinates"
                layer.status = "Axis: tap sa $x,$y"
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
                layer.clicker.bubble = null
                layer.focusRect = null
                return if (ok) "na-type: '$text'" else "hindi ma-type (walang text field)"
            }
            "enter" -> {
                layer.status = "Axis: Enter"
                return if (svc.pressEnter()) "pinindot ang Enter" else "walang Enter; hanapin ang search/send button"
            }
            "scroll" -> {
                val dir = r.optString("direction", "down")
                layer.status = "Axis: scroll $dir"
                val swipeDir = when (dir) { "down" -> "up"; "up" -> "down"; "left" -> "right"; else -> "left" }
                svc.swipe(swipeDir)
                return "nag-scroll $dir"
            }
            "back" -> { svc.back(); return "back" }
            "home" -> { svc.home(); return "home" }
            "close_app" -> {
                layer.status = "Axis: isinasara ang app"
                svc.closeCurrentApp()
                return "isinara ang app"
            }
            "wait" -> { delay(1500); return "naghintay" }
            "done" -> return "DONE:" + r.optString("say", "Tapos na.")
            "fail" -> return "STOP:" + r.optString("say", "Hindi ko ito magawa.")
            else -> return "hindi kilalang action '$action'"
        }
    }

    private fun needsConfirm(label: String): Boolean =
        svc.prefs.confirmSend && sendWords.containsMatchIn(label)
}
