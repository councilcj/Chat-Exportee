package com.councilcj.chatexport

import android.content.SharedPreferences
import androidx.compose.runtime.mutableStateMapOf

/** Every extra setting, saved as soon as it changes. */
object Cfg {
    private lateinit var prefs: SharedPreferences
    private val values = mutableStateMapOf<String, String>()
    fun load(p: SharedPreferences) { prefs = p; p.all.forEach { if (it.key.startsWith("x.")) values[it.key.drop(2)] = it.value.toString() } }
    fun str(key: String, default: String) = values[key] ?: default
    fun on(key: String, default: Boolean) = str(key, default.toString()) == "true"
    fun set(key: String, value: Any) { values[key] = value.toString(); prefs.edit().putString("x.$key", value.toString()).apply() }
    val filtering get() = on("Skip bot messages", false) || on("Skip system messages", false) || on("Links only", false) || on("Files only", false) || str("Date range", "All") != "All"
    fun wants(a: org.json.JSONObject): Boolean {
        val type = a.optString("content_type")
        val kind = when { type.startsWith("image") -> "Download images"; type.startsWith("video") -> "Download videos"; type.startsWith("audio") -> "Download audio"; else -> "Download other files" }
        val limit = str("Size limit (MB)", "None").toLongOrNull()
        return on(kind, true) && (limit == null || a.optLong("size") <= limit * 1_000_000)
    }
}
