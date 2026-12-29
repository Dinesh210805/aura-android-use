package com.aura.desktop.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Notification
import androidx.compose.ui.window.Tray
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberTrayState
import androidx.compose.ui.window.rememberWindowState
import com.aura.aura_ui.agentcore.AllChatsPage
import com.aura.aura_ui.agentcore.ChatDrawer
import com.aura.aura_ui.agentcore.ChatPage
import com.aura.aura_ui.agentcore.ChatState
import com.aura.aura_ui.agentcore.runMarkdown
import com.aura.aura_ui.platform.DesktopPlatform
import com.aura.aura_ui.presentation.components.AuraPage
import com.aura.aura_ui.presentation.components.LocalBack
import com.aura.aura_ui.presentation.navigation.AuraRoutes
import com.aura.aura_ui.presentation.navigation.LocalHasRoute
import com.aura.aura_ui.ui.theme.AuraShape
import com.aura.aura_ui.ui.theme.AuraType
import com.aura.aura_ui.ui.theme.AuraUITheme
import com.aura.aura_ui.ui.theme.LocalAura
import com.aura.desktop.DesktopCore
import java.awt.Dimension
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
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
    fun close() = scope.launch { desk.chat.close(); exitApplication() }
    Tray(Mark, tray, "AURA", menu = { Item("Quit AURA", onClick = { close() }) })
    Window(onCloseRequest = { close() }, rememberWindowState(size = DpSize(1120.dp, 780.dp)), title = "AURA", icon = Mark) {
        LaunchedEffect(Unit) { window.minimumSize = Dimension(760, 520) }
        AuraUITheme { DeskView(desk) }
    }
}

/** What the window has open: the chat, and the pages opened over it, newest last. */
class Desk(val core: DesktopCore, scope: CoroutineScope) {
    val chat = ChatState(core, scope)
    private val pages = mutableStateListOf<String>()

    /** The route in view, or null for the chat. */
    val route: String? get() = pages.lastOrNull()

    init {
        if (!core.isReady) open(AuraRoutes.SETTINGS)
    }

    /** Opens [route] over what is in view. One the PC has no page for yet leads to Settings, which holds it. */
    fun open(route: String) {
        pages += if (has(route)) route else AuraRoutes.SETTINGS
    }

    fun back() {
        pages.removeLastOrNull()
    }

    fun openChat(id: String?) {
        chat.open(id)
        pages.clear()
    }

    /** From the list beside the page: a new start, not one more page over the last. */
    fun goTo(route: String) {
        pages.clear()
        open(route)
    }

    companion object {
        fun has(route: String) = route == AuraRoutes.SETTINGS || route == AuraRoutes.CHATS || route.startsWith(RUN_LOG)
    }
}

private val RUN_LOG = AuraRoutes.runLog("")

/** How wide a line of the chat gets on a wide window. */
private val COLUMN = 760.dp

/** Everything inside the window: the list of chats, always open, and what is in view beside it. */
@Composable
fun DeskView(desk: Desk) = CompositionLocalProvider(LocalHasRoute provides Desk::has, LocalBack provides desk::back) {
    Box(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxSize()) {
            Box(Modifier.width(280.dp)) { ChatDrawer(desk.chat, desk::goTo, onOpenChat = desk::openChat) }
            Box(Modifier.width(1.dp).fillMaxHeight().background(LocalAura.current.hairline))
            when (val route = desk.route) {
                null -> ChatPage(desk.chat, desk::open, enterSends = true, maxColumn = COLUMN) { onPrompt -> Ideas(onPrompt) }
                AuraRoutes.SETTINGS -> SettingsPage(desk.core)
                AuraRoutes.CHATS -> AllChatsPage(desk.chat.chats, desk::openChat)
                else -> LogPage(desk.core, route.removePrefix(RUN_LOG))
            }
        }
        Copied(Modifier.align(Alignment.BottomCenter))
    }
}

/** Things to ask that need no phone. */
@Composable
private fun Ideas(onPrompt: (String) -> Unit) = Column(Modifier.fillMaxWidth().padding(top = 8.dp)) {
    listOf("Explain a file I attach", "Compare two things and tell me which to pick", "Every morning at 8, tell me the top news").forEach { idea ->
        Text(
            idea,
            Modifier.fillMaxWidth().clickable(role = Role.Button) { onPrompt(idea) }.padding(horizontal = 16.dp, vertical = 10.dp),
            style = AuraType.body, color = LocalAura.current.label, textAlign = TextAlign.Center,
        )
    }
}

/** Says "Copied" for a moment after each copy. */
@Composable
private fun Copied(modifier: Modifier) {
    val aura = LocalAura.current
    val copies = DesktopPlatform.copies
    var said by remember { mutableStateOf(copies) }
    LaunchedEffect(copies) { delay(1_500); said = copies }
    if (said != copies) Text("Copied", modifier.padding(bottom = 24.dp).clip(AuraShape.Pill).background(aura.label).padding(horizontal = 16.dp, vertical = 8.dp), style = AuraType.footnote, color = aura.canvas)
}

/** One task's log, as `aura log` prints it, to read or copy. */
@Composable
private fun LogPage(core: DesktopCore, runId: String) = AuraPage("Run log", scrollable = false) { padding ->
    val lines by produceState<List<String>?>(null, runId) {
        value = withContext(Dispatchers.IO) { core.telemetry.run(runId)?.let { runMarkdown(it, system = null).lines() } } ?: listOf("This task's log is gone.")
    }
    SelectionContainer { LazyColumn(Modifier.fillMaxSize(), contentPadding = padding) { items(lines.orEmpty()) { Text(it, style = AuraType.code, color = LocalAura.current.label) } } }
}

/** AURA's mark for the title bar and the tray: a ring on a dark disc, which reads on light and dark bars. */
private object Mark : Painter() {
    override val intrinsicSize = Size(64f, 64f)

    override fun DrawScope.onDraw() {
        drawCircle(Color(0xFF0D1117))
        drawCircle(Color.White, radius = size.minDimension * 0.2f, center = Offset(size.width / 2, size.height / 2))
    }
}
