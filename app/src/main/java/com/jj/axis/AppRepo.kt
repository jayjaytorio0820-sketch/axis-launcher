package com.jj.axis

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.drawable.Drawable

data class AppEntry(
    val label: String,
    val pkg: String,
    val icon: Drawable?,
    val group: Group
)

enum class Group(val title: String, val color: Int) {
    TEACHER("Teacher", 0xFFF5C542.toInt()),
    TRADING("Trading", 0xFFFF4D5E.toInt()),
    BUILDER("Builder", 0xFF4ADE80.toInt()),
    WORSHIP("Worship", 0xFFE8EEF8.toInt()),
    SOCIAL("Social", 0xFFA78BFA.toInt()),
    OTHERS("Iba pa", 0xFF7DA2FF.toInt())
}

object AppRepo {
    @Volatile
    var apps: List<AppEntry> = emptyList()
        private set

    private val keywords = linkedMapOf(
        Group.TRADING to listOf("tradingview", "metatrader", "mt4", "mt5", "ctrader", "forex", "investing", "trading", "binance", "bloomberg", "myfxbook", "alpha"),
        Group.BUILDER to listOf("github", "vercel", "claude", "anthropic", "chatgpt", "openai", "gemini", "bard", "termux", "acode", "spck", "supabase", "cloudflare", "code", "dev", "copilot"),
        Group.WORSHIP to listOf("bible", "biblio", "suguan", "iglesia", "church", "pasugo", "hymn", "worship"),
        Group.TEACHER to listOf("notion", "canva", "classroom", "docs", "sheets", "slides", "drive", "office", "word", "excel", "powerpoint", "deped", "zoom", "meet", "teams", "todoist", "calendar", "lms", "quizizz", "kahoot", "wps"),
        Group.SOCIAL to listOf("facebook", "katana", "messenger", "orca", "tiktok", "musically", "instagram", "telegram", "viber", "whatsapp", "youtube", "spotify", "twitter", "threads", "discord", "snapchat", "netflix")
    )

    fun load(ctx: Context): List<AppEntry> {
        val pm = ctx.packageManager
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val list = pm.queryIntentActivities(intent, PackageManager.MATCH_ALL)
            .asSequence()
            .filter { it.activityInfo.packageName != ctx.packageName }
            .map {
                val label = it.loadLabel(pm).toString()
                val pkg = it.activityInfo.packageName
                val icon = try { it.loadIcon(pm) } catch (e: Exception) { null }
                AppEntry(label, pkg, icon, classify(label, pkg))
            }
            .distinctBy { it.pkg }
            .sortedBy { it.label.lowercase() }
            .toList()
        apps = list
        return list
    }

    private fun classify(label: String, pkg: String): Group {
        val hay = (label + " " + pkg).lowercase()
        for ((g, words) in keywords) {
            if (words.any { hay.contains(it) }) return g
        }
        return Group.OTHERS
    }

    /** Fuzzy match a spoken app name to an installed app. */
    fun find(name: String): AppEntry? {
        val q = name.lowercase().trim()
        if (q.isEmpty()) return null
        apps.firstOrNull { it.label.lowercase() == q }?.let { return it }
        apps.firstOrNull { it.pkg.lowercase() == q }?.let { return it }
        apps.firstOrNull { it.label.lowercase().startsWith(q) }?.let { return it }
        apps.firstOrNull { it.label.lowercase().contains(q) }?.let { return it }
        apps.firstOrNull { q.contains(it.label.lowercase()) && it.label.length >= 3 }?.let { return it }
        apps.firstOrNull { it.pkg.lowercase().contains(q.replace(" ", "")) }?.let { return it }
        return null
    }

    fun launch(ctx: Context, pkg: String): Boolean {
        val i = ctx.packageManager.getLaunchIntentForPackage(pkg) ?: return false
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
        return try { ctx.startActivity(i); true } catch (e: Exception) { false }
    }
}
