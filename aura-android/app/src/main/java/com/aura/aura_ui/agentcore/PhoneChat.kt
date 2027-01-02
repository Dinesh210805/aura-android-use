package com.aura.aura_ui.agentcore

import android.app.Application
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AccessibilityNew
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.Text
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import com.aura.aura_ui.presentation.screens.home.AppPromptMarquee
import com.aura.aura_ui.ui.theme.AuraShape
import com.aura.aura_ui.ui.theme.AuraType
import com.aura.aura_ui.ui.theme.Capsule
import com.aura.aura_ui.ui.theme.LocalAura
import com.google.firebase.auth.FirebaseAuth
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.launch

/**
 * Keeps the chat's [ChatState] through a rotation, and gives it what only the phone has: the overlay
 * and the signed-in account.
 * - Contract: it is the only collector of `AgentCore.openThread`, so a notification tap opens its chat.
 */
class ChatViewModel(app: Application) : AndroidViewModel(app) {
    private val core = AgentCore.get(app)
    val chat = ChatState(
        core,
        viewModelScope,
        object : ScreenHandOff {
            override fun isOn() = core.handsOffScreen()
            override fun handOff(threadId: String, text: String) = core.handOff(threadId, text)
            override fun releaseIdlePause() = core.releaseIdlePause()
        },
    )

    init {
        refreshProfile()
        // A notification for a scheduled task or a digest opens its chat.
        viewModelScope.launch {
            AgentCore.openThread.filterNotNull().collect { id ->
                chat.open(id)
                AgentCore.openThread.value = null
            }
        }
    }

    /** The account may have been changed on another screen. */
    fun refreshProfile() {
        chat.profile.value = runCatching {
            FirebaseAuth.getInstance().currentUser?.takeIf { !it.isAnonymous }
                ?.let { Profile(it.displayName, it.email, it.photoUrl?.toString()) }
        }.getOrNull() ?: Profile()
    }
}

/**
 * The chat on the phone: [ChatPage], with the list of chats in a drawer, the app carousel on the empty
 * chat, and a notice while AURA cannot use the phone.
 * - Change together: the routes the drawer opens are registered in `AuraAppShell.kt`.
 *
 * @param onVoice opens the voice overlay; null hides the voice button.
 */
@Composable
fun AgentChatScreen(
    onNavigate: (route: String) -> Unit = {},
    onVoice: (() -> Unit)? = null,
    vm: ChatViewModel = viewModel(),
) {
    val aura = LocalAura.current
    val drawer = rememberDrawerState(DrawerValue.Closed)
    val scope = rememberCoroutineScope()
    LaunchedEffect(Unit) { vm.refreshProfile() }

    ModalNavigationDrawer(
        drawerState = drawer,
        scrimColor = Color.Black.copy(alpha = 0.32f),
        drawerContent = {
            // Leaves a strip of the chat showing, as ChatGPT does, on any screen width.
            ModalDrawerSheet(
                modifier = Modifier.fillMaxWidth(DRAWER_FRACTION).widthIn(max = DRAWER_MAX),
                drawerContainerColor = aura.surfaceStrong,
                drawerContentColor = aura.label,
                windowInsets = WindowInsets(0),
            ) { ChatDrawer(vm.chat, onNavigate, close = { scope.launch { drawer.close() } }) }
        },
    ) {
        val phoneAccess = rememberPhoneAccess()
        ChatPage(
            vm.chat,
            onNavigate,
            onMenu = { scope.launch { drawer.open() } },
            onVoice = onVoice,
            // Floats under the top bar, so it moves nothing when it appears or goes.
            notice = { AnimatedVisibility(!phoneAccess) { AccessChip() } },
            // The apps on this phone, each with a thing to ask.
            ideas = { onPrompt -> AppPromptMarquee(cs = Capsule.scheme().copy(card = aura.surfaceStrong, ink = aura.label), onPrompt = onPrompt) },
        )
    }
}

/** Share of the screen width the drawer takes, and its cap on tablets. */
private const val DRAWER_FRACTION = 0.82f
private val DRAWER_MAX = 360.dp

/**
 * Shown under the top bar while the accessibility service is off: without it AURA can answer but
 * cannot use the phone. One tap opens Accessibility with AURA's row picked out.
 */
@Composable
private fun AccessChip() {
    val aura = LocalAura.current
    val context = LocalContext.current
    Row(
        Modifier.clip(AuraShape.Pill).background(aura.surfaceStrong)
            .clickable(onClickLabel = "Turn on accessibility", role = Role.Button) { PhoneAccess.openSettings(context) }
            .heightIn(min = 36.dp).padding(horizontal = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Outlined.AccessibilityNew, contentDescription = null, tint = aura.danger, modifier = Modifier.size(16.dp).drawWithContent {
            drawContent()
            drawLine(aura.danger, Offset(0f, 0f), Offset(size.width, size.height), strokeWidth = 1.6.dp.toPx())
        })
        Text("Accessibility is off", Modifier.padding(start = 8.dp), style = AuraType.caption, color = aura.label)
        Text("Turn on", Modifier.padding(start = 8.dp), style = AuraType.caption.copy(fontWeight = FontWeight.SemiBold), color = aura.label)
    }
}
