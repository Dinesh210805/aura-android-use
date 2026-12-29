package com.aura.desktop.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Notification
import androidx.compose.ui.window.Tray
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberTrayState
import androidx.compose.ui.window.rememberWindowState
import com.aura.aura_ui.ui.theme.AuraType
import com.aura.aura_ui.ui.theme.LocalAura
import com.aura.aura_ui.ui.theme.AuraUITheme
import com.aura.aura_ui.agentcore.runMarkdown
import com.aura.desktop.DesktopCore
import java.awt.Desktop
import java.awt.Dimension
import java.net.URI
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Opens the window and returns when the user closed it. Schedules run while it is open. */
fun openWindow(core: DesktopCore) = application {
    val scope = rememberCoroutineScope()
    val desk = remember { Desk(core, scope) }
    val tray = rememberTrayState()
    LaunchedEffect(Unit) {
        core.onScheduled = { title, text, _ -> tray.sendNotification(Notification(title, text)) }
        core.keepSchedules()
    }
    fun close() = scope.launch { desk.close(); exitApplication() }
    Tray(Mark, tray, "AURA", menu = { Item("Quit AURA", onClick = { close() }) })
    Window(onCloseRequest = { close() }, rememberWindowState(size = DpSize(1120.dp, 780.dp)), title = "AURA", icon = Mark) {
        LaunchedEffect(Unit) { window.minimumSize = Dimension(760, 520) }
        AuraUITheme { DeskView(desk) }
    }
}

/** Everything inside the window. */
@Composable
fun DeskView(desk: Desk) = Row(Modifier.fillMaxSize()) {
    Sidebar(desk)
    Box(Modifier.width(1.dp).fillMaxHeight().background(LocalAura.current.hairline))
    when (val page = desk.page) {
        Page.Chat -> ChatPage(desk)
        Page.Settings -> SettingsPage(desk.core)
        is Page.Log -> LogPage(desk, page.runId)
    }
}

/** One task's log, as `aura log` prints it, to read or copy. */
@Composable
private fun LogPage(desk: Desk, runId: String) {
    val aura = LocalAura.current
    val lines by produceState<List<String>?>(null, runId) {
        value = withContext(Dispatchers.IO) { desk.core.telemetry.run(runId)?.let { runMarkdown(it, system = null).lines() } } ?: listOf("This task's log is gone.")
    }
    Column(Modifier.fillMaxSize().background(aura.canvas).padding(24.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        PillButton("Back to the chat") { desk.page = Page.Chat }
        SelectionContainer { LazyColumn(Modifier.fillMaxSize()) { items(lines.orEmpty()) { Text(it, style = AuraType.code, color = aura.label) } } }
    }
}

/** Opens a web page in the browser. Anything but a web address is ignored: the link may come from a page AURA read. */
fun openPage(url: String) {
    val uri = runCatching { URI(url) }.getOrNull()?.takeIf { it.scheme?.lowercase() in setOf("http", "https") } ?: return
    runCatching { Desktop.getDesktop().browse(uri) }
}

/** AURA's mark for the title bar and the tray: a ring on a dark disc, which reads on light and dark bars. */
private object Mark : Painter() {
    override val intrinsicSize = Size(64f, 64f)

    override fun DrawScope.onDraw() {
        drawCircle(Color(0xFF0D1117))
        drawCircle(Color.White, radius = size.minDimension * 0.2f, center = Offset(size.width / 2, size.height / 2))
    }
}
