package com.councilcj.chatexport

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.OutputStream
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.net.HttpURLConnection
import java.net.URL
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

data class Opt(
    val count: Int = 0, val oldestFirst: Boolean = true, val formats: Set<String> = setOf("html"),
    val from: String = "", val to: String = "", val keyword: String = "", val people: String = "",
    val mediaOnly: Boolean = false, val download: Boolean = true, val onlyNew: Boolean = false, val threads: Boolean = true
) {
    fun label() = (if (count == 0) "All" else "Latest $count") + " · " + (if (oldestFirst) "first → last" else "last → first") +
        " · " + formats.joinToString().uppercase() + (if (from + to + keyword + people != "" || mediaOnly) " · filtered" else "") +
        (if (download) " · media" else "") + (if (onlyNew) " · new only" else "")
}

object Live {
    @Volatile var cancel = false
    val messages = java.util.concurrent.atomic.AtomicInteger()
    val done = java.util.concurrent.atomic.AtomicInteger()
    @Volatile var total = 0
}

// attachments download while messages are still being fetched
private val media = Executors.newFixedThreadPool(8)
private val pending = ConcurrentHashMap<String, java.util.concurrent.Future<File?>>()

private fun prefetch(a: JSONObject) {
    pending.computeIfAbsent(a.getString("id")) {
        media.submit(java.util.concurrent.Callable<File?> {
            var tmp: File? = null
            try {
                val url = URL(a.getString("url"))
                if (!Live.cancel && url.protocol == "https" && url.host in setOf("cdn.discordapp.com", "media.discordapp.net")) {
                    val file = File.createTempFile("att", null).also { tmp = it }
                    url.openStream().use { input -> file.outputStream().use { input.copyTo(it, 65536) } }
                    file
                } else null
            } catch (e: Exception) { tmp?.delete(); null }
        })
    }
}

fun JSONArray.objects() = (0 until length()).map { getJSONObject(it) }
fun snowflake(date: LocalDate) = (date.atStartOfDay().toInstant(ZoneOffset.UTC).toEpochMilli() - 1420070400000L) shl 22

class Api(private val token: String, private val account: Boolean) {
    fun get(path: String): String {
        while (true) {
            check(!Live.cancel) { "Cancelled" }
            if (account) Thread.sleep(350)
            val h = URL("https://discord.com/api/v10$path").openConnection() as HttpURLConnection
            h.setRequestProperty("Authorization", if (account) token else "Bot $token")
            if (!account) h.setRequestProperty("User-Agent", "DiscordBot (https://github.com/councilcj, 2.0)")
            h.connectTimeout = 20000; h.readTimeout = 30000
            val code = h.responseCode
            if (code == 429) { Thread.sleep(((h.getHeaderField("Retry-After")?.toDoubleOrNull() ?: 5.0) * 1000).toLong() + 250); continue }
            check(code == 200) { "Discord returned $code" }
            val body = h.inputStream.bufferedReader().use { it.readText() }
            // wait only when Discord says the limit is used up
            if (h.getHeaderField("X-RateLimit-Remaining") == "0")
                Thread.sleep(((h.getHeaderField("X-RateLimit-Reset-After")?.toDoubleOrNull() ?: 1.0) * 1000).toLong())
            return body
        }
    }

    /** Returns matching messages (newest first) and the newest id seen. */
    fun messages(id: String, o: Opt, after: Long): Pair<List<JSONObject>, Long> {
        val start = o.from.takeIf { it.isNotBlank() }?.let { snowflake(LocalDate.parse(it)) } ?: 0L
        var before: Long? = o.to.takeIf { it.isNotBlank() }?.let { snowflake(LocalDate.parse(it).plusDays(1)) }
        val days = Cfg.str("Date range", "All").substringBefore(" ").toLongOrNull()
        val recent = days?.let { snowflake(LocalDate.now().minusDays(it)) } ?: 0L
        val floor = maxOf(start - 1, recent, if (o.onlyNew) after else 0L)
        val who = o.people.lowercase().split(",").map { it.trim() }.filter { it.isNotEmpty() }
        val out = mutableListOf<JSONObject>()
        var newest = 0L
        while (true) {
            val page = JSONArray(get("/channels/$id/messages?limit=100" + (before?.let { "&before=$it" } ?: ""))).objects()
            for (m in page) {
                val mid = m.getString("id").toLong()
                if (mid <= floor) return out to (if (Cfg.filtering) 0L else newest)
                newest = maxOf(newest, mid)
                val text = m.optString("content")
                val author = m.getJSONObject("author")
                if (o.keyword.isNotBlank() && !text.contains(o.keyword, true)) continue
                if (who.isNotEmpty() && author.getString("username").lowercase() !in who && author.getString("id") !in who) continue
                if (o.mediaOnly && m.getJSONArray("attachments").length() == 0 && "http" !in text) continue
                if (Cfg.on("Skip bot messages", false) && author.optBoolean("bot")) continue
                if (Cfg.on("Skip system messages", false) && m.optInt("type") !in listOf(0, 19, 20, 23)) continue
                if (Cfg.on("Links only", false) && "http" !in text) continue
                if (Cfg.on("Files only", false) && m.getJSONArray("attachments").length() == 0) continue
                out += m
                Live.messages.incrementAndGet()
                if (o.download) m.getJSONArray("attachments").objects().filter(Cfg::wants).forEach(::prefetch)
                if (o.count > 0 && out.size >= o.count) return out to (if (Cfg.filtering) 0L else newest)
            }
            if (page.size < 100) return out to (if (Cfg.filtering) 0L else newest)
            before = page.last().getString("id").toLong()
        }
    }
}

private fun esc(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")
private fun cell(s: String) = "\"" + (if (s.isNotEmpty() && s[0] in "=+-@") "'$s" else s).replace("\"", "\"\"") + "\""
private fun safe(s: String) = s.replace(Regex("[^\\p{L}\\p{N} ._-]"), "_").takeLast(80)

private const val CSS = "body{margin:0;background:#313338;color:#dbdee1;font:15px/1.45 sans-serif}header{position:sticky;top:0;background:#2b2d31;padding:14px 16px;font-size:20px;font-weight:700}.m{display:flex;gap:12px;padding:8px 16px}.a{width:40px;height:40px;border-radius:50%;flex:none;background:#5865f2;text-align:center;line-height:40px;color:#fff}.b{min-width:0;white-space:pre-wrap;overflow-wrap:anywhere}small{color:#949ba4}a{color:#00a8fc}img,video{display:block;max-width:100%;max-height:320px;border-radius:10px;margin-top:6px}.q{color:#949ba4;border-left:2px solid #6d6f78;padding-left:8px}.e{background:#2b2d31;border-left:4px solid #5865f2;border-radius:6px;padding:8px 12px;margin-top:6px}.r{display:inline-block;background:#404249;border-radius:8px;padding:1px 8px;margin:4px 4px 0 0}h4{text-align:center;color:#949ba4;border-bottom:1px solid #4e5058;margin:12px 16px;font-size:12px}"

fun writeChat(zip: ZipOutputStream, name: String, id: String, msgs: List<JSONObject>, o: Opt) {
    val dir = safe(name) + " " + id
    val temps = mutableMapOf<String, Pair<String, File>>()
    if (o.download) for (m in msgs) for (a in m.getJSONArray("attachments").objects()) {
        val key = a.getString("id")
        pending.remove(key)?.get()?.let { temps[key] = ("media/" + key + "_" + safe(a.getString("filename")).replace(" ", "_")) to it }
    }
    synchronized(zip) {
    val local = mutableMapOf<String, String>()
    for ((key, file) in temps) {
        zip.putNextEntry(ZipEntry("$dir/${file.first}")); file.second.inputStream().use { it.copyTo(zip) }; zip.closeEntry()
        file.second.delete()
        local[key] = file.first
    }
    for (f in o.formats) {
        zip.putNextEntry(ZipEntry("$dir/chat.$f"))
        fun put(s: String) = (zip as OutputStream).write(s.toByteArray())
        if (f == "json") { put("["); msgs.forEachIndexed { i, m -> put((if (i > 0) ",\n" else "\n") + m.toString()) }; put("\n]") }
        if (f == "csv") put("time,author,content,attachments\n")
        if (f == "html") put("<!doctype html><meta charset=utf-8><meta name=viewport content='width=device-width'><style>$CSS${themeCss()}</style><header># ${esc(name)} <small>${msgs.size} messages</small></header>\n")
        var day = ""
        if (f != "json") for (m in msgs) {
            val who = m.getJSONObject("author").getString("username")
            val time = m.getString("timestamp")
            val text = m.optString("content")
            val files = m.getJSONArray("attachments").objects()
            val links = files.joinToString(" ") { it.getString("url") }
            if (f == "csv") put("${cell(time)},${cell(who)},${cell(text)},${cell(links)}\n")
            if (f == "md") put("**$who** · ${time.take(16).replace('T', ' ')}\n$text $links\n\n")
            if (f == "txt") put("[$time] $who: $text $links\n")
            if (f == "html") {
                val date = stamp(time, "yyyy-MM-dd")
                if (date != day && Cfg.on("Date dividers", true)) { day = date; put("<h4>$day</h4>") }
                val h = StringBuilder("<div class=m>" + (if (Cfg.on("Avatars", true)) "<div class=a>${esc(who.take(1).uppercase())}</div>" else "") + "<div class=b>")
                m.optJSONObject("referenced_message")?.takeIf { Cfg.on("Replies", true) }?.let { r -> h.append("<div class=q>↪ ${esc(r.getJSONObject("author").getString("username"))}: ${esc(r.optString("content").take(120))}</div>") }
                h.append("<b>${esc(who)}</b> <small>${stamp(time, clock())}${if (Cfg.on("Show user IDs", false)) " · " + m.getJSONObject("author").getString("id") else ""}${if (Cfg.on("Show edited", false) && !m.isNull("edited_timestamp")) " (edited)" else ""}</small><br>${esc(text)}")
                for (a in files) {
                    val src = esc(local[a.getString("id")] ?: a.getString("url"))
                    val type = a.optString("content_type")
                    h.append(when {
                        type.startsWith("image") -> "<img src=\"$src\">"
                        type.startsWith("video") -> "<video controls src=\"$src\"></video>"
                        else -> "<br><a href=\"$src\">${esc(a.getString("filename"))}</a>"
                    })
                }
                for (e in m.optJSONArray("embeds")?.takeIf { Cfg.on("Embeds", true) }?.objects().orEmpty()) h.append("<div class=e><b>${esc(e.optString("title"))}</b><br>${esc(e.optString("description"))}</div>")
                for (r in m.optJSONArray("reactions")?.takeIf { Cfg.on("Reactions", true) }?.objects().orEmpty()) h.append("<span class=r>${esc(r.getJSONObject("emoji").optString("name"))} ${r.getInt("count")}</span>")
                put("$h</div></div>\n")
            }
        }
        zip.closeEntry()
    }
    }
}

private fun clock() = if (Cfg.str("Time format", "24-hour") == "12-hour") "h:mm a" else "HH:mm"

private fun stamp(time: String, pattern: String): String {
    val zone = if (Cfg.str("Time zone", "Phone") == "UTC") ZoneOffset.UTC else java.time.ZoneId.systemDefault()
    return java.time.OffsetDateTime.parse(time).atZoneSameInstant(zone).format(java.time.format.DateTimeFormatter.ofPattern(pattern))
}

private fun themeCss() = when (Cfg.str("HTML theme", "Dark")) {
    "Light" -> "body{background:#fff;color:#222}header,.e{background:#f2f3f5}.r{background:#e3e5e8}"
    "Black" -> "body,header{background:#000}"
    "Compact" -> ".m{padding:2px 12px;font-size:13px}.a{display:none}"
    else -> ""
}
