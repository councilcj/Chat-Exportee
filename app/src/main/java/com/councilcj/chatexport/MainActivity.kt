@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class, ExperimentalFoundationApi::class, ExperimentalLayoutApi::class)
package com.councilcj.chatexport

import android.content.Intent
import android.webkit.WebView
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.core.view.WindowCompat
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.graphics.shapes.RoundedPolygon
import org.json.JSONArray
import org.json.JSONObject
import java.net.URL
import java.util.zip.ZipOutputStream
import kotlin.concurrent.thread
import kotlin.math.abs

class MainActivity : ComponentActivity() {
    private var step by mutableIntStateOf(0)
    private var busy by mutableStateOf(false)
    private var note by mutableStateOf("")
    private var account by mutableStateOf(false)
    private var token by mutableStateOf("")
    private lateinit var api: Api
    private var me by mutableStateOf(JSONObject())
    private var guilds by mutableStateOf(listOf<JSONObject>())
    private var dms by mutableStateOf(listOf<JSONObject>())
    private val picked = mutableStateMapOf<String, String>()      // DM or server id -> name
    private val servers = mutableStateListOf<String>()
    private val opts = mutableStateMapOf<String, Opt>()
    private val channels = mutableStateMapOf<String, List<JSONObject>>()
    private val skipped = mutableStateListOf<String>()
    private var editing by mutableStateOf<Pair<String, String>?>(null) // id to title

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        settings = Settings(this)
        Cfg.load(getSharedPreferences("settings", MODE_PRIVATE))
        setContent {
            val dark = settings.theme == "Dark" || (settings.theme == "System" && isSystemInDarkTheme())
            val c = LocalContext.current
            var colors = if (Build.VERSION.SDK_INT >= 31 && settings.dynamic) (if (dark) dynamicDarkColorScheme(c) else dynamicLightColorScheme(c))
                else if (dark) darkColorScheme() else expressiveLightColorScheme()
            if (!(Build.VERSION.SDK_INT >= 31 && settings.dynamic)) {
                val accent = when (Cfg.str("Accent", "Purple")) { "Blue" -> Color(0xFF0B57D0) to Color(0xFFA8C7FA); "Green" -> Color(0xFF146C2E) to Color(0xFFA8DAB5); "Orange" -> Color(0xFF8B5000) to Color(0xFFFFB870); else -> null }
                if (accent != null) colors = colors.copy(primary = if (dark) accent.second else accent.first, onPrimary = if (dark) Color.Black else Color.White)
            }
            if (dark && settings.black) colors = colors.copy(background = Color.Black, surface = Color.Black)
            // keep status bar icons readable when the theme differs from the system's
            SideEffect { WindowCompat.getInsetsController(window, window.decorView).apply { isAppearanceLightStatusBars = !dark; isAppearanceLightNavigationBars = !dark } }
            val density = LocalDensity.current
            val scale = when (Cfg.str("Text size", "Normal")) { "Large" -> 1.15f; "Small" -> 0.9f; else -> 1f }
            MaterialExpressiveTheme(colorScheme = colors, motionScheme = if (Cfg.on("Calmer motion", false)) MotionScheme.standard() else MotionScheme.expressive()) {
                CompositionLocalProvider(LocalDensity provides Density(density.density, density.fontScale * scale)) {
                if (!settings.onboarded) Onboarding { settings.onboarded = true; settings.save() } else App()
                }
            }
        }
    }

    private lateinit var settings: Settings
    private var showSettings by mutableStateOf(false)

    private fun work(block: () -> Unit) {
        if (busy) return
        busy = true; note = ""
        thread {
            try { block() } catch (e: Exception) { note = "Failed: ${e.message}" }
            busy = false
        }
    }

    private fun load() = work {
        guilds = JSONArray(api.get("/users/@me/guilds")).objects()
        dms = if (account) JSONArray(api.get("/users/@me/channels")).objects() else emptyList()
        step = 2
    }

    private fun textChannels(g: String) = JSONArray(api.get("/guilds/$g/channels")).objects().filter { it.getInt("type") in listOf(0, 2, 5, 15, 16) }

    private var viewing by mutableStateOf<List<java.io.File>?>(null)
    private var shown by mutableStateOf<java.io.File?>(null)

    private fun export(uri: Uri) {
        runCatching { contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
        startForegroundService(Intent(this, ExportService::class.java))
        runOnUiThread { window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
        work {
            try {
            val prefs = getSharedPreferences("last", MODE_PRIVATE)
            val ok = java.util.concurrent.atomic.AtomicInteger(); val failed = java.util.concurrent.atomic.AtomicInteger()
            // several channels at once for bots; accounts stay one at a time to lower ban risk
            val pool = java.util.concurrent.Executors.newFixedThreadPool(if (account) 1 else 6)
            val jobs = mutableListOf<java.util.concurrent.Future<*>>()
            ZipOutputStream(contentResolver.openOutputStream(uri, "wt")!!.buffered(65536)).use { zip ->
                zip.setLevel(1)
                Live.cancel = false; Live.messages.set(0); Live.done.set(0); Live.total = 0; lastExport = null; exporting = true
                fun one(id: String, name: String, o: Opt) {
                    Live.total++
                    jobs += pool.submit {
                    note = "Exporting $name"
                    try {
                        val (found, newest) = api.messages(id, o, prefs.getLong(id, 0))
                        writeChat(zip, name, id, if (o.oldestFirst) found.asReversed() else found, o)
                        // only move the bookmark after a complete, unfiltered export
                        if (newest > 0 && o.count == 0 && !o.mediaOnly && (o.keyword + o.people + o.from + o.to).isBlank())
                            prefs.edit().putLong(id, newest).apply()
                        ok.incrementAndGet()
                    } catch (e: Exception) { failed.incrementAndGet() }
                    Live.done.incrementAndGet()
                    }
                }
                for ((id, name) in picked.toMap()) if (id !in servers) one(id, name, opts[id] ?: settings.defaults())
                for (g in servers.toList()) {
                    val list = textChannels(g).filter { it.getString("id") !in skipped }
                    for (ch in list) if (ch.getInt("type") < 15) { val id = ch.getString("id"); one(id, picked[g] + " " + ch.getString("name"), opts[id] ?: opts[g] ?: settings.defaults()) }
                    note = "Finding threads"
                    for (t in threads(api, g, list, !account)) { val p = t.getString("parent_id"); if ((opts[p] ?: opts[g] ?: settings.defaults()).threads) one(t.getString("id"), picked[g] + " " + t.getString("name"), opts[p] ?: opts[g] ?: settings.defaults()) }
                }
                jobs.forEach { it.get() }
                pool.shutdown()
            }
            lastExport = uri
            note = "Saved $ok chats. $failed failed or had no access."
            remember(this, "history", JSONObject().put("name", java.time.LocalDateTime.now().toString().take(19).replace('T', ' ') + " · $ok chats").put("uri", uri.toString()))
            } finally { exporting = false; stopService(Intent(this, ExportService::class.java)) }
        }
    }

    private var exporting by mutableStateOf(false)
    private var lastExport by mutableStateOf<Uri?>(null)

    @Composable private fun Progress() {
        var tick by remember { mutableIntStateOf(0) }
        LaunchedEffect(Unit) { while (true) { kotlinx.coroutines.delay(500); tick++ } }
        val seconds = tick / 2
        val count = remember(tick) { Live.messages.get() }
        val done = remember(tick) { Live.done.get() }
        ElevatedCard(Modifier.fillMaxWidth().padding(vertical = 8.dp), shape = RoundedCornerShape(32.dp)) {
            Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                LinearWavyProgressIndicator(progress = { done.toFloat() / maxOf(Live.total, 1) }, modifier = Modifier.fillMaxWidth())
                Text("$done of ${Live.total} chats", style = MaterialTheme.typography.titleLargeEmphasized)
                Text("$count messages · ${count / maxOf(seconds, 1)}/s · ${seconds / 60}m ${seconds % 60}s")
                OutlinedButton({ Live.cancel = true }) { Text("Cancel") }
            }
        }
    }

    private fun toggle(id: String, name: String, server: Boolean) {
        if (picked.remove(id) != null) servers.remove(id) else { picked[id] = name; if (server) servers.add(id) }
    }

    @Composable private fun App() {
        val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { it?.let(::export) }
        val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { save.launch("discord-export.zip") }
        if (showSettings) { SettingsScreen(settings) { showSettings = false }; return }
        BackHandler(step > 0) { if (!busy) step-- }
        Scaffold(
            floatingActionButton = {
                if (step != 1) MediumExtendedFloatingActionButton(onClick = {
                    when {
                        busy -> {}
                        step == 0 -> if (token.isNotBlank()) work {
                            api = Api(token.trim(), account)
                            me = JSONObject(api.get("/users/@me"))
                            picked.clear(); servers.clear(); opts.clear(); channels.clear(); skipped.clear()
                            step = 1
                        }
                        step == 2 -> if (picked.isEmpty()) note = "Select at least one chat." else { note = ""; step = 3 }
                        else -> if (Build.VERSION.SDK_INT >= 33) ask.launch("android.permission.POST_NOTIFICATIONS") else save.launch("discord-export.zip")
                    }
                }, shape = RoundedCornerShape(50)) { Text(if (step == 3) "Export" else "Next") }
            }
        ) { pad ->
            Column(Modifier.fillMaxSize().padding(pad).padding(horizontal = 20.dp)) {
                FilledTonalIconButton({ showSettings = true }, modifier = Modifier.align(Alignment.End).semantics { contentDescription = "Settings" }) { Text("⚙", style = MaterialTheme.typography.titleLarge) }
                Text(listOf("Let's get\nyou in", "Is this\nyou?", "Pick your\nchats", "Ready to\nexport")[step], style = MaterialTheme.typography.displayMediumEmphasized, fontWeight = FontWeight.Black)
                if (busy) LoadingIndicator(Modifier.align(Alignment.CenterHorizontally))
                if (exporting) Progress()
                lastExport?.let { u -> FilledTonalButton({
                    startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("application/zip")
                        .putExtra(Intent.EXTRA_STREAM, u).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), "Share export"))
                }, Modifier.fillMaxWidth()) { Text("Share last export") } }
                if (note.isNotEmpty()) Text(note, Modifier.padding(vertical = 8.dp))
                AnimatedContent(step, transitionSpec = { val dir = if (targetState > initialState) 1 else -1
                    slideInHorizontally(spring(0.75f, 300f)) { it * dir } + fadeIn() togetherWith slideOutHorizontally { -it * dir } + fadeOut() }, label = "step") { s ->
                    when (s) { 0 -> SignIn(); 1 -> Confirm(); 2 -> Picker(); else -> Summary() }
                }
            }
        }
        editing?.let { (id, title) -> ChatSettings(id, title) }
        viewing?.let { Viewer(it) }
    }

    @Composable private fun Viewer(files: List<java.io.File>) {
        Dialog(onDismissRequest = { if (shown != null) shown = null else viewing = null }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
            Surface(Modifier.fillMaxSize()) {
                val f = shown
                if (f == null) Page {
                    TextButton({ viewing = null }) { Text("Close") }
                    for (file in files) FilledTonalButton({ shown = file }, Modifier.fillMaxWidth()) { Text(file.parentFile!!.name + " / " + file.name) }
                } else AndroidView(factory = { c ->
                    WebView(c).apply {
                        settings.javaScriptEnabled = false
                        settings.allowFileAccess = true
                        loadUrl(Uri.fromFile(f).toString())
                    }
                }, modifier = Modifier.fillMaxSize())
            }
        }
    }

    @Composable private fun Page(content: @Composable ColumnScope.() -> Unit) =
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(top = 16.dp, bottom = 120.dp), verticalArrangement = Arrangement.spacedBy(12.dp), content = content)

    @Composable private fun Blob(shape: RoundedPolygon, label: String) =
        Box(Modifier.size(160.dp).background(MaterialTheme.colorScheme.tertiaryContainer, shape.toShape()), Alignment.Center) {
            Text(label, style = MaterialTheme.typography.displayMedium, color = MaterialTheme.colorScheme.onTertiaryContainer)
        }

    @Composable private fun Choices(names: List<String>, on: (String) -> Boolean, pick: (String) -> Unit) =
        FlowRow(horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween)) {
            names.forEachIndexed { i, n ->
                ToggleButton(checked = on(n), onCheckedChange = { pick(n) }, shapes = when (i) {
                    0 -> ButtonGroupDefaults.connectedLeadingButtonShapes()
                    names.lastIndex -> ButtonGroupDefaults.connectedTrailingButtonShapes()
                    else -> ButtonGroupDefaults.connectedMiddleButtonShapes()
                }) { Text(n) }
            }
        }

    @Composable private fun SignIn() = Page {
        Box(Modifier.align(Alignment.CenterHorizontally)) { Blob(MaterialShapes.Cookie12Sided, "⌁") }
        OutlinedTextField(token, { token = it }, label = { Text("Token") }, singleLine = true, visualTransformation = PasswordVisualTransformation(), shape = RoundedCornerShape(24.dp), modifier = Modifier.fillMaxWidth())
        Choices(listOf("Bot", "My account"), { (it == "Bot") != account }) { account = it != "Bot" }
        if (account) Text("Account tokens break Discord's terms and risk a ban.", color = MaterialTheme.colorScheme.error)
        for (h in saved(this@MainActivity, "history").take(5))
            OutlinedButton({ work { viewing = unpack(this@MainActivity, Uri.parse(h.getString("uri"))) } }, Modifier.fillMaxWidth()) { Text(h.getString("name")) }
    }

    @Composable private fun Confirm() {
        var drag by remember { mutableFloatStateOf(0f) }
        val x by animateFloatAsState(drag, spring(0.6f, 400f), label = "x")
        // the whole screen area takes the swipe, not just the card
        Column(Modifier.fillMaxSize().pointerInput(Unit) {
            detectHorizontalDragGestures(
                onDragEnd = { if (!busy && abs(drag) > size.width / 4) { if (drag < 0) load() else step = 0 }; drag = 0f },
                onDragCancel = { drag = 0f }
            ) { change, d -> change.consume(); drag += d }
        }.padding(top = 16.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(16.dp)) {
            ElevatedCard(Modifier.fillMaxWidth().graphicsLayer { translationX = x; rotationZ = x / 50 }, shape = RoundedCornerShape(48.dp)) {
                Column(Modifier.fillMaxWidth().padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    val id = me.optString("id")
                    val name = if (me.isNull("global_name")) me.optString("username") else me.optString("global_name")
                    if (me.isNull("avatar")) Blob(MaterialShapes.Cookie9Sided, name.take(1))
                    else Picture("https://cdn.discordapp.com/avatars/$id/${me.optString("avatar")}.png?size=256", Modifier.size(160.dp).clip(MaterialShapes.Cookie9Sided.toShape()))
                    Text(name, style = MaterialTheme.typography.headlineLargeEmphasized)
                    Text("@${me.optString("username")}\nID $id")
                }
            }
            Text("Swipe left for yes, right for no")
            Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                FilledTonalButton({ step = 0 }, Modifier.height(72.dp).width(110.dp), enabled = !busy) { Text("No") }
                Button({ load() }, Modifier.height(72.dp).width(150.dp), enabled = !busy) { Text("Yes") }
            }
        }
    }

    @Composable private fun Picture(url: String, m: Modifier) {
        val img by produceState<androidx.compose.ui.graphics.ImageBitmap?>(null, url) {
            thread { runCatching { value = URL(url).openStream().use { BitmapFactory.decodeStream(it) }?.asImageBitmap() } }
        }
        img?.let { Image(it, null, m) } ?: Box(m.background(MaterialTheme.colorScheme.secondaryContainer))
    }

    @Composable private fun ChatRow(name: String, sub: String, on: Boolean, icon: String?, tap: () -> Unit, hold: () -> Unit) {
        val corner by animateDpAsState(if (on) 32.dp else 12.dp, spring(0.6f, 500f), label = "c")
        Surface(color = if (on) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerHigh, shape = RoundedCornerShape(corner),
            modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(corner)).combinedClickable(onClick = tap, onLongClick = hold)) {
            Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                Checkbox(on, { tap() })
                icon?.let { Picture(it, Modifier.padding(end = 12.dp).size(44.dp).clip(RoundedCornerShape(16.dp))) }
                Column { Text(name, style = MaterialTheme.typography.titleMedium); Text(sub, style = MaterialTheme.typography.bodySmall) }
            }
        }
    }

    @Composable private fun Picker() = Page {
        var query by remember { mutableStateOf("") }
        var openServers by remember { mutableStateOf(false) }
        var openDms by remember { mutableStateOf(false) }
        OutlinedTextField(query, { query = it }, label = { Text("Search chats") }, singleLine = true, shape = RoundedCornerShape(50), modifier = Modifier.fillMaxWidth())
        Text("Tap to select, hold for settings. ${picked.size} selected.")
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            AssistChip({ for (g in guilds) { val id = g.getString("id"); picked[id] = g.getString("name"); if (id !in servers) servers.add(id) } }, { Text("All servers") })
            AssistChip({ for (d in dms) { val id = d.getString("id"); picked[id] = d.optJSONArray("recipients")?.objects()?.joinToString { it.getString("username") } ?: id } }, { Text("All DMs") })
            AssistChip({ picked.clear(); servers.clear() }, { Text("Clear") })
        }
        FilledTonalButton({ openServers = !openServers }, Modifier.fillMaxWidth().height(64.dp)) { Text((if (openServers) "⌄" else "›") + "  Servers") }
        if (openServers) for (g in guilds) {
            val id = g.getString("id"); val name = g.getString("name")
            if (name.contains(query, true)) ChatRow(name, (opts[id] ?: settings.defaults()).label(), id in picked,
                if (g.isNull("icon")) null else "https://cdn.discordapp.com/icons/$id/${g.getString("icon")}.png?size=96",
                { toggle(id, name, true) }) { picked[id] = name; if (id !in servers) servers.add(id); editing = id to name }
        }
        FilledTonalButton({ openDms = !openDms }, Modifier.fillMaxWidth().height(64.dp)) { Text((if (openDms) "⌄" else "›") + "  DMs") }
        if (openDms) {
            if (!account) Text("Bot tokens can't list DMs.")
            for (d in dms) {
                val id = d.getString("id")
                val name = if (d.isNull("name")) d.optJSONArray("recipients")?.objects()?.joinToString { it.getString("username") }.orEmpty() else d.getString("name")
                if (name.contains(query, true)) ChatRow(name, (opts[id] ?: settings.defaults()).label(), id in picked, null, { toggle(id, name, false) }) { picked[id] = name; editing = id to name }
            }
        }
    }

    @Composable private fun Summary() = Page {
        for ((id, name) in picked) ElevatedCard(Modifier.fillMaxWidth(), shape = RoundedCornerShape(32.dp)) {
            Column(Modifier.padding(20.dp)) {
                Text(name, style = MaterialTheme.typography.titleLargeEmphasized)
                Text((opts[id] ?: settings.defaults()).label())
                if (id in servers) {
                    val list = channels[id]
                    if (list == null) Text("Entire server")
                    else for (ch in list) { val c = ch.getString("id"); if (c !in skipped) Text("#${ch.getString("name")}: ${(opts[c] ?: opts[id] ?: settings.defaults()).label()}") }
                }
            }
        }
    }

    @Composable private fun ChatSettings(id: String, title: String) {
        val parent = channels.entries.firstOrNull { e -> e.value.any { it.getString("id") == id } }?.key
        var o by remember(id) { mutableStateOf(opts[id] ?: opts[parent] ?: settings.defaults()) }
        ModalBottomSheet(onDismissRequest = { editing = null }, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
            Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 24.dp).padding(bottom = 32.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(title, style = MaterialTheme.typography.headlineMediumEmphasized)
                @Composable fun field(label: String, value: String, set: (String) -> Unit) =
                    OutlinedTextField(value, set, label = { Text(label) }, singleLine = true, shape = RoundedCornerShape(20.dp), modifier = Modifier.fillMaxWidth())
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    var version by remember { mutableIntStateOf(0) }
                    val presets = remember(version) { saved(this@MainActivity, "presets") }
                    for (p in presets) SuggestionChip({ o = opt(p) }, { Text(p.getString("name")) })
                    AssistChip({ remember(this@MainActivity, "presets", o.json()); version++ }, { Text("+ Save preset") })
                }
                field("How many messages (blank = all)", if (o.count == 0) "" else o.count.toString()) { o = o.copy(count = it.toIntOrNull() ?: 0) }
                Choices(listOf("First → last", "Last → first"), { (it == "First → last") == o.oldestFirst }) { o = o.copy(oldestFirst = it == "First → last") }
                Choices(listOf("HTML", "JSON", "CSV", "TXT", "MD", "All"), { it.lowercase() in o.formats }) {
                    val f = it.lowercase()
                    val next = if (f == "all") setOf("html", "json", "csv", "txt", "md") else if (f in o.formats) o.formats - f else o.formats + f
                    if (next.isNotEmpty()) o = o.copy(formats = next)
                }
                field("From date (YYYY-MM-DD)", o.from) { o = o.copy(from = it) }
                field("To date (YYYY-MM-DD)", o.to) { o = o.copy(to = it) }
                field("Keyword", o.keyword) { o = o.copy(keyword = it) }
                field("People (usernames, comma separated)", o.people) { o = o.copy(people = it) }
                @Composable fun switch(label: String, on: Boolean, set: (Boolean) -> Unit) =
                    Row(verticalAlignment = Alignment.CenterVertically) { Text(label, Modifier.weight(1f)); Switch(on, set) }
                switch("Only media or links", o.mediaOnly) { o = o.copy(mediaOnly = it) }
                switch("Download attachments", o.download) { o = o.copy(download = it) }
                switch("Only new since last export", o.onlyNew) { o = o.copy(onlyNew = it) }
                switch("Include threads and forum posts", o.threads) { o = o.copy(threads = it) }
                if (id in servers) {
                    OutlinedButton({ work { channels[id] = textChannels(id) } }) { Text("Choose channels (hold for settings)") }
                    for (ch in channels[id].orEmpty()) {
                        val c = ch.getString("id"); val n = "#" + ch.getString("name")
                        ChatRow(n, (opts[c] ?: o).label(), c !in skipped, null, { if (!skipped.remove(c)) skipped.add(c) }) { opts[id] = o; editing = c to n }
                    }
                }
                Button({ opts[id] = o; editing = parent?.let { it to picked[it].orEmpty() } }, Modifier.fillMaxWidth().height(64.dp)) { Text("Save") }
            }
        }
    }
}
