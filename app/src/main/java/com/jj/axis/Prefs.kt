package com.jj.axis

import android.content.Context

class Prefs(ctx: Context) {
    private val sp = ctx.getSharedPreferences("axis", Context.MODE_PRIVATE)

    var apiKey: String
        get() = sp.getString("apiKey", "") ?: ""
        set(v) = sp.edit().putString("apiKey", v.trim()).apply()

    var model: String
        get() {
            val m = sp.getString("model", DEFAULT_MODEL) ?: DEFAULT_MODEL
            // gemini-2.5-flash / 2.5-pro were retired for new users (Dec 2026)
            return if (m == "gemini-2.5-flash" || m == "gemini-2.5-pro" || m.isBlank()) DEFAULT_MODEL else m
        }
        set(v) = sp.edit().putString("model", v.trim().ifEmpty { DEFAULT_MODEL }).apply()

    companion object {
        const val DEFAULT_MODEL = "gemini-3.5-flash-lite"
        val FALLBACK_MODELS = listOf("gemini-3.5-flash-lite", "gemini-2.5-flash-lite", "gemini-3.5-flash")
    }

    var userName: String
        get() = sp.getString("userName", "JJ") ?: "JJ"
        set(v) = sp.edit().putString("userName", v.trim().ifEmpty { "JJ" }).apply()

    var confirmSend: Boolean
        get() = sp.getBoolean("confirmSend", true)
        set(v) = sp.edit().putBoolean("confirmSend", v).apply()

    var speakReplies: Boolean
        get() = sp.getBoolean("speakReplies", true)
        set(v) = sp.edit().putBoolean("speakReplies", v).apply()

    /** "Hey Axis" hands-free wake word (optional; push-to-talk always works too). */
    var wakeWord: Boolean
        get() = sp.getBoolean("wakeWord", false)
        set(v) = sp.edit().putBoolean("wakeWord", v).apply()

    /** Your fixes for words the voice often gets wrong: one per line, "mali = tama". */
    var corrections: String
        get() = sp.getString("corrections", "") ?: ""
        set(v) = sp.edit().putString("corrections", v).apply()

    /** true = Gemini listens to your recording (best for Taglish); false = Google speech (faster). */
    var geminiVoice: Boolean
        get() = sp.getBoolean("geminiVoice", true)
        set(v) = sp.edit().putBoolean("geminiVoice", v).apply()

    /** Send a screenshot to Gemini each step so it can see icons. */
    var vision: Boolean
        get() = sp.getBoolean("vision", true)
        set(v) = sp.edit().putBoolean("vision", v).apply()

    var ttsVoiceFil: String
        get() = sp.getString("ttsVoiceFil", "") ?: ""
        set(v) = sp.edit().putString("ttsVoiceFil", v).apply()
    var ttsVoiceEn: String
        get() = sp.getString("ttsVoiceEn", "") ?: ""
        set(v) = sp.edit().putString("ttsVoiceEn", v).apply()
    var ttsRate: Float
        get() = sp.getFloat("ttsRate", 1.05f)
        set(v) = sp.edit().putFloat("ttsRate", v).apply()

    var showBubble: Boolean
        get() = sp.getBoolean("showBubble", true)
        set(v) = sp.edit().putBoolean("showBubble", v).apply()

    var language: String
        // en-PH understands Filipino-accented English and Taglish better than fil-PH
        get() = (sp.getString("language", "en-PH") ?: "en-PH").let { if (it == "fil-PH") "en-PH" else it }
        set(v) = sp.edit().putString("language", v).apply()
}
