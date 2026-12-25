@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
package com.councilcj.chatexport

import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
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
        Triple("💬", "Keep your chats", "Save servers, DMs and threads to a ZIP on your phone."),
        Triple("🎛️", "Choose what matters", "Tap to select. Press and hold for dates, keywords, people and formats."),
        Triple("🔒", "Stay careful", "Your token goes only to Discord. Automating a personal account breaks Discord's terms and can get it banned."))
    val shapes = listOf(MaterialShapes.Cookie12Sided, MaterialShapes.Clover8Leaf, MaterialShapes.Sunny)
    val pager = rememberPagerState { pages.size }
    val scope = rememberCoroutineScope()
    BackHandler(pager.currentPage > 0) { scope.launch { pager.animateScrollToPage(pager.currentPage - 1) } }
    Surface(Modifier.fillMaxSize()) {
        Column(Modifier.safeDrawingPadding().padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            TextButton(done, Modifier.align(Alignment.End)) { Text("Skip") }
            HorizontalPager(pager, Modifier.weight(1f)) { i ->
                Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(24.dp, Alignment.CenterVertically)) {
                    Box(Modifier.size(220.dp).background(MaterialTheme.colorScheme.tertiaryContainer, shapes[i].toShape()), Alignment.Center) {
                        Text(pages[i].first, Modifier.clearAndSetSemantics {}, style = MaterialTheme.typography.displayLarge)
                    }
                    Text(pages[i].second, style = MaterialTheme.typography.displaySmallEmphasized, textAlign = TextAlign.Center)
                    Text(pages[i].third, style = MaterialTheme.typography.bodyLarge, textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            Text("${pager.currentPage + 1} of ${pages.size}", Modifier.padding(12.dp), style = MaterialTheme.typography.labelLarge)
            Button({ if (pager.currentPage == pages.lastIndex) done() else scope.launch { pager.animateScrollToPage(pager.currentPage + 1) } },
                modifier = Modifier.fillMaxWidth().height(72.dp), shapes = ButtonDefaults.shapes()) {
                Text(if (pager.currentPage == pages.lastIndex) "Get started" else "Next", style = MaterialTheme.typography.titleLarge)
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
            section("Help") { FilledTonalButton({ s.onboarded = false; s.save(); close() }, Modifier.fillMaxWidth()) { Text("Show the intro again") } }
        }
    }
}
