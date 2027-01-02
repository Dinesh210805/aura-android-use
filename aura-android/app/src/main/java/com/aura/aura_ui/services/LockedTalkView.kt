package com.aura.aura_ui.services

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.aura.aura_ui.ui.theme.AuraUITheme
import com.aura.aura_ui.voice.LockedTalk
import com.aura.aura_ui.voice.VoiceLoop

/** The conversation over the lock screen: what AURA is doing, the words just heard and the answer. Nothing else. */
@Composable
internal fun LockedTalkView(talk: LockedTalk, onClose: () -> Unit) {
    val look by talk.look.collectAsState()
    val phase by talk.phase.collectAsState()
    val level by talk.level.collectAsState()
    val hearing by talk.hearing.collectAsState()
    LockedTalkContent(look, phase, { level }, hearing, onClose)
}

@Composable
internal fun LockedTalkContent(look: LockedTalk.Look, phase: VoiceLoop.Phase, level: () -> Float, hearing: String, onClose: () -> Unit) {
    AuraUITheme(darkTheme = true) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background.copy(alpha = 0.94f)) {
            Column(
                Modifier.fillMaxSize().safeDrawingPadding().padding(horizontal = 32.dp, vertical = 48.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(20.dp)) {
                    Box(
                        Modifier.padding(24.dp).size(56.dp).graphicsLayer {
                            val size = 1f + level().coerceIn(0f, 1f) * 0.6f
                            scaleX = size
                            scaleY = size
                        }.background(MaterialTheme.colorScheme.primary, CircleShape),
                    )
                    Text(
                        when {
                            look.calling != null -> "Calling"
                            phase == VoiceLoop.Phase.LISTENING -> "Listening"
                            phase == VoiceLoop.Phase.SPEAKING -> "AURA"
                            phase == VoiceLoop.Phase.THINKING -> "Thinking"
                            else -> "One moment"
                        },
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.7f),
                    )
                }
                Column(
                    Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()).semantics { liveRegion = LiveRegionMode.Polite },
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    val heard = hearing.takeIf { it.isNotBlank() && it != "…" } ?: look.heard
                    if (heard.isNotBlank()) {
                        Text(heard, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.7f), textAlign = TextAlign.Center)
                    }
                    if (look.said.isNotBlank()) {
                        Text(look.said, style = MaterialTheme.typography.headlineSmall, color = MaterialTheme.colorScheme.onBackground, textAlign = TextAlign.Center)
                    }
                }
                Button(onClick = onClose) { Text(if (look.calling != null) "Cancel call" else "Close") }
            }
        }
    }
}
