package com.aura.desktop.ui

import com.aura.aura_ui.agentcore.ConnectorsPage
import com.aura.aura_ui.agentcore.LogKeepPage
import com.aura.aura_ui.agentcore.MemoryPage
import com.aura.aura_ui.agentcore.PagesState
import com.aura.aura_ui.agentcore.RunDetailPage
import com.aura.aura_ui.agentcore.RunLogsPage
import com.aura.aura_ui.agentcore.SchedulesPage
import com.aura.aura_ui.agentcore.SkillsPage
import com.aura.aura_ui.presentation.components.LocalMaxColumn
import com.aura.desktop.signIn
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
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
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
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
import com.aura.aura_ui.platform.DesktopPlatform
import com.aura.aura_ui.presentation.components.CallBar
import com.aura.aura_ui.presentation.components.LocalBack
import com.aura.aura_ui.presentation.navigation.AuraRoutes
import com.aura.aura_ui.presentation.navigation.LocalHasRoute
import com.aura.aura_ui.ui.theme.AuraShape
import com.aura.aura_ui.ui.theme.AuraType
import com.aura.aura_ui.ui.theme.AppearanceStore
import com.aura.aura_ui.presentation.screens.ProviderSettingsScreen
import com.aura.aura_ui.presentation.screens.agent.AgentHubScreen
import com.aura.aura_ui.presentation.screens.legal.LicensesScreen
import com.aura.aura_ui.presentation.screens.legal.PrivacyPolicyScreen
import com.aura.aura_ui.presentation.screens.legal.TermsScreen
import com.aura.aura_ui.presentation.screens.settings.ApiKeysScreen
import com.aura.aura_ui.presentation.screens.settings.AppearanceScreen
import com.aura.aura_ui.ui.theme.AuraUITheme
import com.aura.aura_ui.ui.theme.LocalAura
import com.aura.aura_ui.agent.llm.LlmEndpointCatalog
import com.aura.aura_ui.ui.theme.glass
import com.aura.aura_ui.voice.live.LiveCall
import com.aura.desktop.DesktopCore
import com.aura.desktop.PcCalls
import java.awt.Dimension
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Opens the window and returns when the user closed it. Schedules run while it is open. */
fun openWindow(core: DesktopCore) = application {
    val scope = rememberCoroutineScope()
    val desk = remember { Desk(core, scope) }
    val tray = rememberTrayState()
    LaunchedEffect(Unit) {
        core.onScheduled = { title, text, _ -> tray.sendNotification(Notification(title, text)) }
        core.keepSchedules()
    }
    fun close() = scope.launch { DesktopPlatform.readAloud?.stop(); desk.calls.dismiss(); desk.chat.close(); exitApplication() }
    Tray(Mark, tray, "AURA", menu = { Item("Quit AURA", onClick = { close() }) })
    Window(onCloseRequest = { close() }, rememberWindowState(size = DpSize(1120.dp, 780.dp)), title = "AURA", icon = Mark, onPreviewKeyEvent = desk::micKey) {
        LaunchedEffect(Unit) { window.minimumSize = Dimension(760, 520) }
        AuraUITheme { DeskView(desk) }
    }
}

/** What the window has open: the chat, and the pages opened over it, newest last. */
class Desk(val core: DesktopCore, scope: CoroutineScope, makeCalls: (ChatState) -> PcCalls = { PcCalls(core, it, scope) }) {
    val chat = ChatState(core, scope)
    val calls = makeCalls(chat)
    private var micKeyDown = false

    /** Ctrl+Space is the mic button on the keyboard, held or tapped. True when the key was for it. */
    fun micKey(event: KeyEvent): Boolean {
        if (event.key != Key.Spacebar) return false
        val call = calls.current.value ?: return false
        return when {
            // Held keys repeat; only the first press counts. Ctrl may be let go first.
            event.type == KeyEventType.KeyDown && event.isCtrlPressed -> { if (!micKeyDown) call.press(); micKeyDown = true; true }
            event.type == KeyEventType.KeyUp && micKeyDown -> { micKeyDown = false; call.release(); true }
            else -> micKeyDown
        }
    }

    /** Calls AURA, or opens the page to add the key a call needs. */
    fun talk() {
        if (!calls.start()) open(AuraRoutes.apiKeys(LlmEndpointCatalog.GEMINI_ID))
    }

    val agentPages = PagesState(core, scope) { id, url, open -> core.oauth.status.value = signIn(core.oauth, id, url, open) }
    private val pages = mutableStateListOf<String>()

    /** The route in view, or null for the chat. */
    val route: String? get() = pages.lastOrNull()

    init {
        AppearanceStore.hydrate(core.settings)
        if (!core.isReady) open(AuraRoutes.SETTINGS)
    }

    /** Opens [route] over what is in view. One the PC has no page for is ignored; its row is not drawn ([LocalHasRoute]). */
    fun open(route: String) {
        if (has(route)) pages += route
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
        private val ROUTES = setOf(
            AuraRoutes.SETTINGS, AuraRoutes.CHATS, AuraRoutes.RUN_LOGS, AuraRoutes.RUN_LOGS_KEEP, AuraRoutes.SCHEDULES,
            AuraRoutes.AGENT_MEMORY, AuraRoutes.AGENT_SKILLS, AuraRoutes.AGENT_CONNECTORS,
            AuraRoutes.AGENT, AuraRoutes.AGENT_VOICE, AuraRoutes.AGENT_BRAIN, AuraRoutes.SETTINGS_APPEARANCE,
            AuraRoutes.SETTINGS_PRIVACY, AuraRoutes.SETTINGS_TERMS, AuraRoutes.SETTINGS_LICENSES,
        )

        /** Change together: `Page`, which draws each. */
        fun has(route: String) = route in ROUTES || route.startsWith(RUN_LOG) || route.startsWith(API_KEYS)
    }
}

private val RUN_LOG = AuraRoutes.runLog("")
private val API_KEYS = AuraRoutes.apiKeys()

/** How wide a line of the chat gets on a wide window. */
private val COLUMN = 760.dp

/** Everything inside the window: the list of chats, always open, and what is in view beside it. */
@Composable
fun DeskView(desk: Desk) = CompositionLocalProvider(LocalHasRoute provides Desk::has, LocalBack provides desk::back, LocalMaxColumn provides COLUMN) {
    Box(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxSize()) {
            Box(Modifier.width(280.dp)) { ChatDrawer(desk.chat, desk::goTo, onOpenChat = desk::openChat) }
            Box(Modifier.width(1.dp).fillMaxHeight().background(LocalAura.current.hairline))
            Page(desk)
        }
        Notice(Modifier.align(Alignment.BottomCenter))
    }
}

@Composable
private fun Page(desk: Desk) {
    val pages = desk.agentPages
    when (val route = desk.route) {
        null -> {
            val call by desk.calls.current.collectAsState()
            ChatPage(desk.chat, desk::open, onVoice = desk::talk.takeIf { call == null }, enterSends = true, call = { call?.let { Call(it, desk.calls::dismiss) } }) { onPrompt -> Ideas(onPrompt) }
        }
        AuraRoutes.AGENT_VOICE -> VoiceCallsPage(desk.core) { desk.calls.micMode(it) }
        AuraRoutes.SETTINGS -> SettingsPage(desk.core, desk::open)
        AuraRoutes.CHATS -> AllChatsPage(desk.chat.chats, desk::openChat)
        AuraRoutes.RUN_LOGS -> RunLogsPage(pages, onOpen = { desk.open(AuraRoutes.runLog(it)) }, onKeep = { desk.open(AuraRoutes.RUN_LOGS_KEEP) })
        AuraRoutes.RUN_LOGS_KEEP -> LogKeepPage(pages)
        AuraRoutes.SCHEDULES -> SchedulesPage(pages)
        AuraRoutes.AGENT_MEMORY -> MemoryPage(pages)
        AuraRoutes.AGENT_SKILLS -> SkillsPage(pages)
        AuraRoutes.AGENT_CONNECTORS -> ConnectorsPage(pages)
        AuraRoutes.AGENT -> AgentHubScreen(desk.core, desk::open)
        AuraRoutes.AGENT_BRAIN -> ProviderSettingsScreen(desk.core, onOpenApiKeys = { desk.open(AuraRoutes.apiKeys(it)) })
        AuraRoutes.SETTINGS_APPEARANCE -> AppearanceScreen()
        AuraRoutes.SETTINGS_PRIVACY -> PrivacyPolicyScreen(desk::back)
        AuraRoutes.SETTINGS_TERMS -> TermsScreen(desk::back)
        AuraRoutes.SETTINGS_LICENSES -> LicensesScreen(desk::back)
        else -> if (route.startsWith(API_KEYS)) {
            ApiKeysScreen(desk.core, preselect = route.substringAfter("provider=", "").ifEmpty { null }, onSaved = desk.core::useProviderWithKey)
        } else RunDetailPage(pages, route.removePrefix(RUN_LOG), onDeleted = desk::back)
    }
}

/** The open call, over the message box. */
@Composable
private fun Call(call: LiveCall, onEnd: () -> Unit) {
    val state by call.state.collectAsState()
    val level by call.level.collectAsState()
    CallBar(state, { level }, call, onEnd, Modifier.padding(horizontal = 12.dp, vertical = 4.dp).glass(AuraShape.Pill).padding(horizontal = 10.dp, vertical = 8.dp))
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

/** The last short notice ("Copied"), for a moment. */
@Composable
private fun Notice(modifier: Modifier) {
    val aura = LocalAura.current
    val notice = DesktopPlatform.notice
    var over by remember { mutableStateOf(notice) }
    LaunchedEffect(notice) { delay(1_500); over = notice }
    if (over != notice) Text(notice?.first.orEmpty(), modifier.padding(bottom = 24.dp).clip(AuraShape.Pill).background(aura.label).padding(horizontal = 16.dp, vertical = 8.dp), style = AuraType.footnote, color = aura.canvas)
}

/** AURA's mark for the title bar and the tray: a ring on a dark disc, which reads on light and dark bars. */
private object Mark : Painter() {
    override val intrinsicSize = Size(64f, 64f)

    override fun DrawScope.onDraw() {
        drawCircle(Color(0xFF0D1117))
        drawCircle(Color.White, radius = size.minDimension * 0.2f, center = Offset(size.width / 2, size.height / 2))
    }
}
