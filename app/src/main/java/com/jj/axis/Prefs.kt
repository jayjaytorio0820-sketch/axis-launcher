package com.jj.axis

import android.content.Context

class Prefs(ctx: Context) {
    private val sp = ctx.getSharedPreferences("axis", Context.MODE_PRIVATE)

    var apiKey: String
        get() = sp.getString("apiKey", "") ?: ""
        set(v) = sp.edit().putString("apiKey", v.trim()).apply()

    var model: String
        get() = sp.getString("model", "gemini-2.5-flash") ?: "gemini-2.5-flash"
        set(v) = sp.edit().putString("model", v.trim().ifEmpty { "gemini-2.5-flash" }).apply()

    var userName: String
        get() = sp.getString("userName", "JJ") ?: "JJ"
        set(v) = sp.edit().putString("userName", v.trim().ifEmpty { "JJ" }).apply()

    var confirmSend: Boolean
        get() = sp.getBoolean("confirmSend", true)
        set(v) = sp.edit().putBoolean("confirmSend", v).apply()

    var speakReplies: Boolean
        get() = sp.getBoolean("speakReplies", true)
        set(v) = sp.edit().putBoolean("speakReplies", v).apply()

    var showBubble: Boolean
        get() = sp.getBoolean("showBubble", true)
        set(v) = sp.edit().putBoolean("showBubble", v).apply()

    var language: String
        get() = sp.getString("language", "fil-PH") ?: "fil-PH"
        set(v) = sp.edit().putString("language", v).apply()
}
