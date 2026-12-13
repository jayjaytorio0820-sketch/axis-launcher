package com.jj.axis

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

class GeminiException(msg: String) : Exception(msg)

/** Minimal Gemini REST client (no extra libraries). Returns the model's JSON reply. */
class Gemini(
    private val apiKey: String,
    private var model: String,
    private val onModelChanged: (String) -> Unit = {}
) {
    /** Cuts a connection that hangs (dead Wi-Fi/data socket) so Axis never waits forever. */
    private fun <T> guarded(c: HttpURLConnection, ms: Long, block: () -> T): T {
        val dog = java.util.Timer(true)
        dog.schedule(object : java.util.TimerTask() { override fun run() { try { c.disconnect() } catch (_: Exception) {} } }, ms)
        try { return block() }
        catch (e: java.io.IOException) { throw GeminiException("Mabagal o naputol ang internet (${ms / 1000}s). Subukan ulit.") }
        finally { dog.cancel() }
    }

    private var discovered = false
    private var useThinkingLevel: Boolean
        get() = !noThinkingModels.contains(model)
        set(v) { if (!v) noThinkingModels.add(model) }
    private val queue = ArrayDeque<String>()

    /** Ask Google which models this key can use right now (so retired names never break Axis). */
    private fun discoverModels(): List<String> {
        val c = URL("https://generativelanguage.googleapis.com/v1beta/models?pageSize=200").openConnection() as HttpURLConnection
        return try {
            c.connectTimeout = 15000; c.readTimeout = 30000
            c.setRequestProperty("x-goog-api-key", apiKey)
            if (c.responseCode !in 200..299) return emptyList()
            val arr = JSONObject(c.inputStream.bufferedReader().use { it.readText() }).optJSONArray("models") ?: return emptyList()
            val names = ArrayList<String>()
            for (i in 0 until arr.length()) {
                val m = arr.getJSONObject(i)
                val methods = m.optJSONArray("supportedGenerationMethods")?.toString() ?: ""
                val name = m.optString("name").removePrefix("models/")
                val bad = listOf("tts", "image", "live", "audio", "embed", "native", "veo", "imagen", "robotics", "computer")
                if (methods.contains("generateContent") && name.contains("flash") && bad.none { name.contains(it) }) names.add(name)
            }
            // prefer stable (no "preview"/"exp"), lite first (higher free limits), newest version first
            names.sortedWith(compareBy<String>({ it.contains("preview") || it.contains("exp") }, { !it.contains("lite") }).thenByDescending { it })
        } catch (e: Exception) { emptyList() } finally { c.disconnect() }
    }

    /** Answer a question directly, with live Google Search (prices, news, facts). Plain text. */
    suspend fun answerWithSearch(system: String, question: String, search: Boolean = true): String = withContext(Dispatchers.IO) {
        val body = JSONObject().apply {
            put("systemInstruction", JSONObject().put("parts", JSONArray().put(JSONObject().put("text", system))))
            put("contents", JSONArray().put(JSONObject().put("role", "user").put("parts", JSONArray().put(JSONObject().put("text", question)))))
            if (search) put("tools", JSONArray().put(JSONObject().put("google_search", JSONObject())))
            val gen = JSONObject().put("temperature", 0.3).put("maxOutputTokens", 350)
            if (useThinkingLevel && Regex("gemini-[3-9]").containsMatchIn(model)) gen.put("thinkingConfig", JSONObject().put("thinkingLevel", "minimal"))
            put("generationConfig", gen)
        }.toString()
        val c = URL("https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent").openConnection() as HttpURLConnection
        c.requestMethod = "POST"; c.connectTimeout = 8000; c.readTimeout = 12000; c.doOutput = true
        c.setRequestProperty("Content-Type", "application/json"); c.setRequestProperty("x-goog-api-key", apiKey)
        val (code, text) = guarded(c, 15000) {
            c.outputStream.use { it.write(body.toByteArray()) }
            val code0 = c.responseCode
            code0 to ((if (code0 in 200..299) c.inputStream else c.errorStream)?.bufferedReader()?.use { it.readText() } ?: "")
        }
        if (code !in 200..299) throw GeminiException("HTTP $code: ${errMsg(text).take(200)}")
        val parts = JSONObject(text).optJSONArray("candidates")?.optJSONObject(0)?.optJSONObject("content")?.optJSONArray("parts")
            ?: throw GeminiException("Walang sagot.")
        val sb = StringBuilder()
        for (i in 0 until parts.length()) sb.append(parts.getJSONObject(i).optString("text"))
        sb.toString().trim()
    }

    companion object {
        /** Models that rejected thinkingConfig — remembered so we never pay that extra round-trip again. */
        val noThinkingModels: MutableSet<String> = java.util.Collections.synchronizedSet(HashSet())
        /** Timing of the last call, for the speed readout. */
        @Volatile var lastMs = 0L
        /** Short diagnostic of the last call: model, HTTP codes, time. */
        @Volatile var lastInfo = ""
        /** Set when all models answered "quota exceeded": skip Gemini for a while instead of hanging. */
        @Volatile var quotaOutUntil = 0L
        fun quotaOut() = System.currentTimeMillis() < quotaOutUntil
        /** Models that just hit the free-tier limit, and until when to avoid them. */
        val coolDown = java.util.concurrent.ConcurrentHashMap<String, Long>()
        /** Opens the connection to Google early (while you're still talking) so the real call starts faster. */
        fun warmUp(apiKey: String) {
            if (apiKey.isBlank()) return
            Thread {
                try {
                    val c = URL("https://generativelanguage.googleapis.com/v1beta/models?pageSize=1").openConnection() as HttpURLConnection
                    c.connectTimeout = 8000; c.readTimeout = 8000
                    c.setRequestProperty("x-goog-api-key", apiKey)
                    c.inputStream.use { it.readBytes() }
                } catch (_: Exception) {}
            }.start()
        }
    }

    private fun errMsg(text: String): String = try {
        JSONObject(text).getJSONObject("error").optString("message").ifBlank { text }
    } catch (e: Exception) { text }


    suspend fun askJson(system: String, user: String, maxTokens: Int = 400, imageJpeg: ByteArray? = null, audioWav: ByteArray? = null, audioMime: String = "audio/wav"): JSONObject = withContext(Dispatchers.IO) {
        if (apiKey.isBlank()) throw GeminiException("Walang Gemini API key. Ilagay mo sa Axis Settings.")
        fun body() = JSONObject().apply {
            put("systemInstruction", JSONObject().put("parts", JSONArray().put(JSONObject().put("text", system))))
            put("contents", JSONArray().put(
                JSONObject().put("role", "user").put("parts", JSONArray().apply {
                    if (imageJpeg != null) put(JSONObject().put("inlineData", JSONObject()
                        .put("mimeType", "image/jpeg")
                        .put("data", android.util.Base64.encodeToString(imageJpeg, android.util.Base64.NO_WRAP))))
                    if (audioWav != null) put(JSONObject().put("inlineData", JSONObject()
                        .put("mimeType", audioMime)
                        .put("data", android.util.Base64.encodeToString(audioWav, android.util.Base64.NO_WRAP))))
                    put(JSONObject().put("text", user))
                })
            ))
            val gen = JSONObject()
                .put("temperature", 0.1)
                .put("maxOutputTokens", maxTokens)
                .put("responseMimeType", "application/json")
            // Gemini 3.x: keep thinking minimal for speed
            if (useThinkingLevel && Regex("gemini-[3-9]").containsMatchIn(model)) {
                gen.put("thinkingConfig", JSONObject().put("thinkingLevel", "minimal"))
            }
            put("generationConfig", gen)
        }.toString()

        if (quotaOut()) throw GeminiException("Naubos ang libreng quota ni Gemini ngayong araw (nagre-reset mga 4 PM). Offline na utos lang muna.")
        var lastErr = ""
        val tried = mutableSetOf<String>()
        val t0 = System.currentTimeMillis()
        val codes = ArrayList<String>()
        // skip a model that is cooling down after a rate-limit, if we have another
        coolDown[model]?.let { until ->
            if (System.currentTimeMillis() < until) Prefs.FALLBACK_MODELS.firstOrNull { (coolDown[it] ?: 0) < System.currentTimeMillis() && it != model }?.let { model = it }
        }
        repeat(8) { attempt ->
            tried.add(model)
            val url = URL("https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent")
            val c = url.openConnection() as HttpURLConnection
            try {
                c.requestMethod = "POST"
                c.connectTimeout = 8000
                c.readTimeout = 20000
                c.doOutput = true
                c.setRequestProperty("Content-Type", "application/json")
                c.setRequestProperty("x-goog-api-key", apiKey)
                // after a network hiccup, don't reuse a possibly-dead pooled socket
                if (attempt > 0) c.setRequestProperty("Connection", "close")
                val payload = body().toByteArray()
                val result: Pair<Int, String>? = try {
                    guarded(c, 25000) {
                        c.outputStream.use { it.write(payload) }
                        val code0 = c.responseCode
                        code0 to ((if (code0 in 200..299) c.inputStream else c.errorStream)?.bufferedReader()?.use { it.readText() } ?: "")
                    }
                } catch (e: GeminiException) {
                    lastErr = e.message ?: "network"
                    if (attempt >= 1) throw e
                    null                         // one fresh retry after a network failure
                }
                if (result == null) { codes.add("net"); return@repeat }
                val (code, text) = result
                codes.add("$code")
                if (code in 200..299) {
                    lastMs = System.currentTimeMillis() - t0
                    lastInfo = "$model · ${codes.joinToString(",")} · ${lastMs / 100 / 10.0}s"
                    if (model !in tried.take(1)) onModelChanged(model)
                    return@withContext parse(text)
                }
                lastErr = "HTTP $code ($model): ${errMsg(text).take(220)}"
                if (code == 400 && useThinkingLevel && (text.contains("think", true) || text.contains("Invalid JSON payload", true))) {
                    useThinkingLevel = false; return@repeat   // this model doesn't take thinkingLevel: retry without
                }
                val modelProblem = code == 404 || (code == 400 && text.contains("model", true))
                if (modelProblem && !discovered) {
                    discovered = true
                    queue.addAll(discoverModels().filter { it !in tried })
                    Prefs.FALLBACK_MODELS.filter { it !in tried && it !in queue }.forEach { queue.add(it) }
                }
                val next = if (modelProblem) queue.removeFirstOrNull() else null
                if (modelProblem && next != null) {
                    model = next   // model retired or unknown -> try the next one
                } else if (code == 429 || code >= 500) {
                    // rate-limited/busy: switch to another model (separate quota) instead of waiting
                    coolDown[model] = System.currentTimeMillis() + 60_000
                    val alt = Prefs.FALLBACK_MODELS.firstOrNull { it !in tried && (coolDown[it] ?: 0) < System.currentTimeMillis() }
                    if (alt != null) model = alt else delay(1500L * (attempt + 1))
                } else {
                    throw GeminiException(lastErr)
                }
            } finally {
                // no disconnect(): the connection stays warm for the next step
            }
        }
        lastInfo = "$model · ${codes.joinToString(",")} · bigo"
        if (lastErr.contains("quota", true) || codes.all { it == "429" }) {
            quotaOutUntil = System.currentTimeMillis() + 30 * 60_000
            throw GeminiException("Naubos ang libreng quota ni Gemini ngayong araw (nagre-reset mga 4 PM). Gumagana pa rin ang offline na utos: buksan/isara ang app, alarm, timer, flashlight, notes, memory.")
        }
        throw GeminiException("Hindi makakonekta kay Gemini. $lastErr")
    }

    private fun parse(raw: String): JSONObject {
        val root = JSONObject(raw)
        val cands = root.optJSONArray("candidates") ?: throw GeminiException("Walang sagot si Gemini.")
        val parts = cands.getJSONObject(0).optJSONObject("content")?.optJSONArray("parts")
            ?: throw GeminiException("Walang laman ang sagot ni Gemini.")
        val sb = StringBuilder()
        for (i in 0 until parts.length()) sb.append(parts.getJSONObject(i).optString("text"))
        var t = sb.toString().trim()
        if (t.startsWith("```")) {
            t = t.removePrefix("```json").removePrefix("```").removeSuffix("```").trim()
        }
        val start = t.indexOf('{')
        val end = t.lastIndexOf('}')
        if (start < 0 || end <= start) throw GeminiException("Hindi JSON ang sagot: ${t.take(120)}")
        return JSONObject(t.substring(start, end + 1))
    }
}
