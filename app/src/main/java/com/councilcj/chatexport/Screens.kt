@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class, androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
package com.councilcj.chatexport

import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch

/** App-wide settings, saved as they change. */
class Settings(context: Context) {
    private val p = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
    var theme by mutableStateOf(p.getString("theme", "System")!!)
    var black by mutableStateOf(p.getBoolean("black", false))
    var dynamic by mutableStateOf(p.getBoolean("dynamic", true))
    var download by mutableStateOf(p.getBoolean("download", true))
    var threads by mutableStateOf(p.getBoolean("threads", true))
    var oldestFirst by mutableStateOf(p.getBoolean("oldest", true))
    var format by mutableStateOf(p.getString("format", "html")!!)
    var onboarded by mutableStateOf(p.getBoolean("onboarded", false))
    fun defaults() = Opt(download = download, threads = threads, oldestFirst = oldestFirst, formats = setOf(format))
    fun save() = p.edit().putString("theme", theme).putBoolean("black", black).putBoolean("dynamic", dynamic)
        .putBoolean("download", download).putBoolean("threads", threads).putBoolean("oldest", oldestFirst)
        .putString("format", format).putBoolean("onboarded", onboarded).apply()
}

@Composable
fun Onboarding(done: () -> Unit) {
    val pages = listOf(
        Triple("💬", "Your chats, saved", "Export servers, DMs and threads into one ZIP on your phone."),
        Triple("👆", "Tap. Hold.", "Tap a chat to select it. Press and hold for format, order, dates and more."),
        Triple("↔️", "Swipe to move", "On “Is this you?”, swipe left for yes and right for no."))
    val shapes = listOf(MaterialShapes.Cookie12Sided, MaterialShapes.Clover8Leaf, MaterialShapes.Sunny)
    val count = pages.size + 1
    val pager = rememberPagerState { count }
    val scope = rememberCoroutineScope()
    var agreed by remember { mutableStateOf(false) }
    val last = pager.currentPage == count - 1
    BackHandler(pager.currentPage > 0) { scope.launch { pager.animateScrollToPage(pager.currentPage - 1) } }
    Surface(Modifier.fillMaxSize()) {
        Column(Modifier.safeDrawingPadding().padding(24.dp)) {
            HorizontalPager(pager, Modifier.weight(1f)) { i ->
                Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 4.dp), verticalArrangement = Arrangement.spacedBy(20.dp, Alignment.CenterVertically)) {
                    if (i < pages.size) {
                        Box(Modifier.align(Alignment.CenterHorizontally).size(200.dp).background(MaterialTheme.colorScheme.tertiaryContainer, shapes[i].toShape()), Alignment.Center) {
                            Text(pages[i].first, Modifier.clearAndSetSemantics {}, style = MaterialTheme.typography.displayLarge)
                        }
                        Text(pages[i].second, style = MaterialTheme.typography.displaySmallEmphasized)
                        Text(pages[i].third, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    } else {
                        Card(shape = MaterialTheme.shapes.extraLarge, colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
                            border = BorderStroke(4.dp, MaterialTheme.colorScheme.error)) {
                            Column(Modifier.padding(24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                Text("⚠️ DON’T USE YOUR ACCOUNT TOKEN", style = MaterialTheme.typography.headlineLargeEmphasized)
                                Text("Your account will probably get banned.", style = MaterialTheme.typography.titleLargeEmphasized)
                                Text("• Automating a user account breaks Discord’s terms.\n• A ban can cost you your servers, DMs and purchases.\n• Your token is full access. It skips your password and 2FA.\n• Use a bot token instead. Bots can’t read your DMs.")
                            }
                        }
                        Row(Modifier.fillMaxWidth().toggleable(agreed, role = Role.Checkbox) { agreed = it }, verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(agreed, null, Modifier.padding(12.dp)); Text("I understand the risk")
                        }
                    }
                }
            }
            Row(Modifier.fillMaxWidth().padding(top = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    repeat(count) { i ->
                        val width by animateDpAsState(if (i == pager.currentPage) 32.dp else 10.dp, label = "dot")
                        Box(Modifier.size(width, 10.dp).background(if (i == pager.currentPage) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant, CircleShape))
                    }
                }
                Button({ if (last) done() else scope.launch { pager.animateScrollToPage(pager.currentPage + 1) } },
                    enabled = !last || agreed, modifier = Modifier.height(56.dp), shapes = ButtonDefaults.shapes()) { Text(if (last) "Start" else "Next") }
            }
        }
    }
}

@Composable
fun SettingsScreen(s: Settings, close: () -> Unit) {
    BackHandler { close() }
    @Composable fun section(title: String, content: @Composable ColumnScope.() -> Unit) {
        Text(title, style = MaterialTheme.typography.titleSmallEmphasized, color = MaterialTheme.colorScheme.primary)
        Card(Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.extraLarge, colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)) {
            Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(16.dp), content = content)
        }
    }
    @Composable fun toggle(label: String, on: Boolean, set: (Boolean) -> Unit) =
        Row(verticalAlignment = Alignment.CenterVertically) { Text(label, Modifier.weight(1f)); Switch(on, { set(it); s.save() }) }
    @Composable fun choices(label: String, all: List<String>, selected: String, set: (String) -> Unit) {
        Text(label, style = MaterialTheme.typography.bodyLarge)
        Row(horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween)) {
            all.forEachIndexed { i, n ->
                ToggleButton(n == selected, { set(n); s.save() }, Modifier.weight(1f), shapes = when (i) {
                    0 -> ButtonGroupDefaults.connectedLeadingButtonShapes()
                    all.lastIndex -> ButtonGroupDefaults.connectedTrailingButtonShapes()
                    else -> ButtonGroupDefaults.connectedMiddleButtonShapes()
                }, contentPadding = PaddingValues(4.dp)) { Text(n, maxLines = 1) }
            }
        }
    }
    Surface(Modifier.fillMaxSize()) {
        Column(Modifier.safeDrawingPadding().verticalScroll(rememberScrollState()).padding(20.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            TextButton(close) { Text("← Back") }
            Text("Settings", style = MaterialTheme.typography.displaySmallEmphasized)
            section("Appearance") {
                choices("Theme", listOf("System", "Light", "Dark"), s.theme) { s.theme = it }
                toggle("Wallpaper colors (Android 12+)", s.dynamic) { s.dynamic = it }
                toggle("Pure black in dark mode", s.black) { s.black = it }
            }
            section("Export defaults") {
                choices("Format", listOf("html", "json", "csv", "txt", "md"), s.format) { s.format = it }
                choices("Order", listOf("First → last", "Last → first"), if (s.oldestFirst) "First → last" else "Last → first") { s.oldestFirst = it == "First → last" }
                toggle("Download attachments", s.download) { s.download = it }
                toggle("Include threads and forum posts", s.threads) { s.threads = it }
            }
            @Composable fun flag(key: String, default: Boolean) = Row(verticalAlignment = Alignment.CenterVertically) {
                Text(key, Modifier.weight(1f)); Switch(Cfg.on(key, default), { Cfg.set(key, it) })
            }
            @Composable fun pick(key: String, all: List<String>) {
                Text(key)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    all.forEach { FilterChip(Cfg.str(key, all[0]) == it, { Cfg.set(key, it) }, { Text(it) }) }
                }
            }
            section("Look and feel") {
                pick("Accent", listOf("Purple", "Blue", "Green", "Orange"))
                Text("Accent applies when wallpaper colors are off.", style = MaterialTheme.typography.bodySmall)
                pick("Text size", listOf("Normal", "Large", "Small"))
                flag("Calmer motion", false)
            }
            section("HTML export") {
                pick("HTML theme", listOf("Dark", "Light", "Black", "Compact"))
                pick("Time format", listOf("24-hour", "12-hour"))
                pick("Time zone", listOf("Phone", "UTC"))
                for (k in listOf("Date dividers", "Avatars", "Replies", "Reactions", "Embeds")) flag(k, true)
                flag("Show user IDs", false); flag("Show edited", false)
            }
            section("Media") {
                for (k in listOf("Download images", "Download videos", "Download audio", "Download other files")) flag(k, true)
                pick("Size limit (MB)", listOf("None", "8", "25", "100"))
            }
            section("Filters for every export") {
                for (k in listOf("Skip bot messages", "Skip system messages", "Links only", "Files only")) flag(k, false)
                pick("Date range", listOf("All", "7 days", "30 days", "365 days"))
            }
            section("Help") { FilledTonalButton({ s.onboarded = false; s.save(); close() }, Modifier.fillMaxWidth()) { Text("Show the intro again") } }
        }
    }
}
