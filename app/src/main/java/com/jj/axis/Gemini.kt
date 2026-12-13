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
class Gemini(private val apiKey: String, private var model: String) {

    suspend fun askJson(system: String, user: String): JSONObject = withContext(Dispatchers.IO) {
        if (apiKey.isBlank()) throw GeminiException("Walang Gemini API key. Ilagay mo sa Axis Settings.")
        val body = JSONObject().apply {
            put("systemInstruction", JSONObject().put("parts", JSONArray().put(JSONObject().put("text", system))))
            put("contents", JSONArray().put(
                JSONObject().put("role", "user").put("parts", JSONArray().put(JSONObject().put("text", user)))
            ))
            val gen = JSONObject()
                .put("temperature", 0.2)
                .put("responseMimeType", "application/json")
            put("generationConfig", gen)
        }.toString()

        var lastErr = ""
        val tried = mutableSetOf<String>()
        repeat(6) { attempt ->
            tried.add(model)
            val url = URL("https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent")
            val c = url.openConnection() as HttpURLConnection
            try {
                c.requestMethod = "POST"
                c.connectTimeout = 15000
                c.readTimeout = 45000
                c.doOutput = true
                c.setRequestProperty("Content-Type", "application/json")
                c.setRequestProperty("x-goog-api-key", apiKey)
                c.outputStream.use { it.write(body.toByteArray()) }
                val code = c.responseCode
                val text = (if (code in 200..299) c.inputStream else c.errorStream)
                    ?.bufferedReader()?.use { it.readText() } ?: ""
                if (code in 200..299) {
                    return@withContext parse(text)
                }
                lastErr = "HTTP $code: ${text.take(300)}"
                val next = Prefs.FALLBACK_MODELS.firstOrNull { it !in tried }
                if ((code == 404 || (code == 400 && text.contains("model", true))) && next != null) {
                    model = next   // model retired or unknown -> try the next one
                } else if (code == 429 || code >= 500) {
                    delay(4000L * (attempt + 1))
                } else {
                    throw GeminiException(lastErr)
                }
            } finally {
                c.disconnect()
            }
        }
        throw GeminiException("Naabot ang limit ng Gemini (free tier). Subukan ulit maya-maya. $lastErr")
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
