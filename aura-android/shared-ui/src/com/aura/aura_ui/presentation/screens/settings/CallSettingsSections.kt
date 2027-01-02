package com.aura.aura_ui.presentation.screens.settings

import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.aura.aura_ui.presentation.components.AuraDivider
import com.aura.aura_ui.presentation.components.AuraRow
import com.aura.aura_ui.presentation.components.AuraSection
import com.aura.aura_ui.ui.theme.LocalAura
import com.aura.aura_ui.voice.live.CallSettings
import com.aura.aura_ui.voice.live.LiveModel
import com.aura.aura_ui.voice.live.LiveVoices
import com.aura.aura_ui.voice.live.MicMode

/** When the mic is open in a call. [onChange] also tells a call that is open now. */
@Composable
fun MicModeSection(settings: CallSettings, onChange: (MicMode) -> Unit = {}) =
    Choices("Microphone in a call", CallSettings.PRIVACY, MicMode.entries, settings.micMode, { it.title }, { it.note }) { settings.micMode = it; onChange(it) }

@Composable
fun LiveModelSection(settings: CallSettings) =
    Choices("Live model", "Used from your next call.", LiveModel.entries, settings.model, { it.title }, { it.note }) { settings.model = it }

@Composable
fun LiveVoiceSection(settings: CallSettings) =
    Choices("AURA's voice", "Used from your next call.", LiveVoices.all, LiveVoices.all.firstOrNull { it.name == settings.voice }, { it.name }, { it.note }) { settings.voice = it.name }

/** One choice of several, saved at once. */
@Composable
private fun <T> Choices(title: String, footer: String, options: List<T>, saved: T?, name: (T) -> String, note: (T) -> String?, save: (T) -> Unit) {
    var chosen by remember { mutableStateOf(saved) }
    AuraSection(title = title, footer = footer) {
        options.forEachIndexed { i, option ->
            if (i > 0) AuraDivider(16.dp)
            AuraRow(
                name(option),
                subtitle = note(option),
                onClick = { chosen = option; save(option) },
                trailing = { if (option == chosen) Icon(Icons.Rounded.Check, "Selected", tint = LocalAura.current.label, modifier = Modifier.size(20.dp)) },
            )
        }
    }
}
