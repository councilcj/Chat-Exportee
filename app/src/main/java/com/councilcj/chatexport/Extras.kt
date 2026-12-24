package com.councilcj.chatexport

import android.app.*
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import android.os.IBinder
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.zip.ZipInputStream

/** Keeps the process in the foreground while the export thread runs. */
class ExportService : Service() {
    override fun onBind(i: Intent?): IBinder? = null
    override fun onStartCommand(i: Intent?, flags: Int, id: Int): Int {
        getSystemService(NotificationManager::class.java).createNotificationChannel(NotificationChannel("export", "Exports", NotificationManager.IMPORTANCE_LOW))
        val n = Notification.Builder(this, "export").setContentTitle("Exporting chats").setSmallIcon(android.R.drawable.stat_sys_download).setOngoing(true).build()
        if (Build.VERSION.SDK_INT >= 29) startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC) else startForeground(1, n)
        return START_NOT_STICKY
    }
    override fun onTimeout(startId: Int, fgsType: Int) = stopSelf()
}

fun threads(api: Api, guild: String, parents: List<JSONObject>, bot: Boolean): List<JSONObject> {
    val out = mutableListOf<JSONObject>()
    val ids = parents.map { it.getString("id") }.toSet()
    if (bot) runCatching { out += JSONObject(api.get("/guilds/$guild/threads/active")).getJSONArray("threads").objects().filter { it.getString("parent_id") in ids } }
    if (!bot) for (p in ids) runCatching {
        var offset = 0
        do {
            val r = JSONObject(api.get("/channels/$p/threads/search?archived=false&limit=25&offset=$offset"))
            out += r.getJSONArray("threads").objects(); offset += 25
        } while (r.optBoolean("has_more"))
    }
    for (p in ids) runCatching {
        var before = ""
        while (true) {
            val r = JSONObject(api.get("/channels/$p/threads/archived/public?limit=100$before"))
            val list = r.getJSONArray("threads").objects()
            out += list
            if (!r.optBoolean("has_more") || list.isEmpty()) break
            before = "&before=" + android.net.Uri.encode(list.last().getJSONObject("thread_metadata").getString("archive_timestamp"))
        }
    }
    return out.distinctBy { it.getString("id") }
}

private fun prefs(c: Context) = c.getSharedPreferences("saved", Context.MODE_PRIVATE)
fun saved(c: Context, key: String) = JSONArray(prefs(c).getString(key, "[]")).objects()
fun remember(c: Context, key: String, item: JSONObject) {
    val list = listOf(item) + saved(c, key).filter { it.optString("name") != item.optString("name") }
    prefs(c).edit().putString(key, JSONArray(list.take(20)).toString()).apply()
}

fun Opt.json() = JSONObject().put("name", label()).put("count", count).put("old", oldestFirst).put("formats", formats.joinToString(","))
    .put("from", from).put("to", to).put("keyword", keyword).put("people", people).put("media", mediaOnly).put("download", download).put("new", onlyNew)
fun opt(j: JSONObject) = Opt(j.getInt("count"), j.getBoolean("old"), j.getString("formats").split(",").toSet(), j.getString("from"), j.getString("to"),
    j.getString("keyword"), j.getString("people"), j.getBoolean("media"), j.getBoolean("download"), j.getBoolean("new"))

/** Unzips into cache and returns the readable chat files. */
fun unpack(c: Context, uri: Uri): List<File> {
    val root = File(c.cacheDir, "view").apply { deleteRecursively(); mkdirs() }
    ZipInputStream(c.contentResolver.openInputStream(uri)!!).use { zip ->
        while (true) {
            val e = zip.nextEntry ?: break
            val f = File(root, e.name)
            require(f.canonicalPath.startsWith(root.canonicalPath + File.separator)) { "Bad zip" }
            f.parentFile!!.mkdirs()
            f.outputStream().use { zip.copyTo(it) }
        }
    }
    return root.walk().filter { it.isFile && it.name.startsWith("chat.") }.toList()
}
