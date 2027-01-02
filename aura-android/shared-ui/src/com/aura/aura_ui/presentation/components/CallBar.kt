package com.aura.aura_ui.presentation.components

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CallEnd
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.MicOff
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.aura.aura_ui.ui.theme.AuraType
import com.aura.aura_ui.ui.theme.LocalAura
import com.aura.aura_ui.voice.live.CallPhase
import com.aura.aura_ui.voice.live.CallState
import com.aura.aura_ui.voice.live.LiveCall
import com.aura.aura_ui.voice.live.MicLook
import kotlin.math.PI
import kotlin.math.log10
import kotlin.math.sin

/**
 * The inside of the call bar: hang up, the person's voice with what was last said, and the mic button.
 *
 * - Contract: [level] is the mic's loudness, 0 to 1. The caller draws the shape behind it.
 * @param onType clicking the middle, to type instead; null where a message box is already there.
 */
@Composable
fun CallBar(state: CallState, level: () -> Float, call: LiveCall?, onEnd: () -> Unit, modifier: Modifier = Modifier, onType: (() -> Unit)? = null) =
    CallBar(state, level, onEnd, { call?.press() }, { call?.release(it) }, { call?.tap() }, modifier, onType)

@Composable
fun CallBar(
    state: CallState,
    level: () -> Float,
    onEnd: () -> Unit,
    onPress: () -> Unit,
    onRelease: (cancelled: Boolean) -> Unit,
    onTap: () -> Unit,
    modifier: Modifier = Modifier,
    onType: (() -> Unit)? = null,
) {
    val aura = LocalAura.current
    val ended = state.phase == CallPhase.ENDED
    Row(modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Box(
            Modifier.size(48.dp).clip(CircleShape).background(if (ended) aura.well else END).clickable(role = Role.Button, onClick = onEnd),
            contentAlignment = Alignment.Center,
        ) {
            if (ended) Icon(Icons.Rounded.Close, contentDescription = "Close", tint = aura.label, modifier = Modifier.size(24.dp))
            else Icon(Icons.Rounded.CallEnd, contentDescription = "End call", tint = Color.White, modifier = Modifier.size(24.dp))
        }
        val trouble = state.trouble
        if (trouble != null) {
            // In place of the voice, and whole: it says what to do.
            Text(trouble, Modifier.weight(1f).padding(horizontal = 4.dp), style = AuraType.footnote, color = aura.danger)
        } else {
            Column(
                Modifier.weight(1f).then(if (onType == null) Modifier else Modifier.clickable(onClickLabel = "Type instead", role = Role.Button, onClick = onType)),
            ) {
                VoiceRibbon({ if (state.mic == MicLook.OPEN) level() else 0f }, aura.label, 34.dp)
                Text(
                    callCaption(state),
                    // Reversed, a scroller rests at its end: a long caption shows its newest words.
                    Modifier.fillMaxWidth().padding(horizontal = 4.dp).horizontalScroll(rememberScrollState(), enabled = false, reverseScrolling = true),
                    style = AuraType.footnote,
                    color = if (state.byPerson && state.caption.isNotBlank()) aura.label else aura.secondary,
                    maxLines = 1,
                    softWrap = false,
                )
            }
        }
        if (!ended) MicButton(state.mic, onPress, onRelease, onTap)
    }
}

/** The one line under the voice: why the mic is closed, or what was said. */
fun callCaption(state: CallState): String = when {
    state.phase == CallPhase.CONNECTING -> "Connecting…"
    state.speaking -> state.caption
    state.mic == MicLook.MUTED_FOR_MEDIA -> "Muted while media plays"
    state.mic == MicLook.MUTED_FOR_WORK -> "Muted while AURA works"
    state.mic == MicLook.MUTED -> "Muted"
    state.mic == MicLook.HOLD_TO_TALK -> "Hold to talk"
    else -> state.caption.ifBlank { "Listening" }
}

/** What a screen reader says about the mic: its state, and what a click does. */
fun micState(look: MicLook): Pair<String, String> = when (look) {
    MicLook.OPEN -> "on" to "Mute"
    MicLook.MUTED -> "muted" to "Unmute"
    MicLook.MUTED_FOR_MEDIA -> "muted while media plays" to "Unmute"
    MicLook.MUTED_FOR_WORK -> "muted while AURA works" to "Unmute"
    MicLook.HOLD_TO_TALK -> "off, hold to talk" to "Turn on"
}

/**
 * The mic button of a call.
 * - Contract: [onPress] and [onRelease] always come in pairs. The finger may slide off while it is held:
 *   in push to talk that must not end the sentence. [onTap] is a screen reader's click, which has no length.
 */
@Composable
fun MicButton(look: MicLook, onPress: () -> Unit, onRelease: (cancelled: Boolean) -> Unit, onTap: () -> Unit, modifier: Modifier = Modifier) {
    val haptic = LocalHapticFeedback.current
    val press by rememberUpdatedState(onPress)
    val release by rememberUpdatedState(onRelease)
    val (says, does) = micState(look)
    val open = look == MicLook.OPEN
    val off = open || look == MicLook.HOLD_TO_TALK
    Box(
        modifier.size(48.dp).clip(CircleShape).background(INK)
            .semantics(mergeDescendants = true) {
                role = Role.Button
                contentDescription = "Microphone"
                stateDescription = says
                onClick(does) { onTap(); true }
            }
            .pointerInput(Unit) {
                awaitEachGesture {
                    awaitFirstDown().consume()
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    press()
                    var cancelled = true
                    try {
                        while (true) {
                            val change = awaitPointerEvent().changes.firstOrNull() ?: break
                            // Before consuming: a scroll or a swipe that took the touch has consumed it.
                            if (change.isConsumed) break
                            change.consume()
                            if (!change.pressed) { cancelled = false; break }
                        }
                    } finally {
                        release(cancelled)
                    }
                }
            }
            // Inside the disc, so it shows on a white bar too.
            .padding(3.dp)
            .border(if (open) 2.dp else 1.dp, Color.White.copy(alpha = if (open) 0.95f else 0.25f), CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        Icon(if (off) Icons.Rounded.Mic else Icons.Rounded.MicOff, contentDescription = null, tint = Color.White.copy(alpha = if (open) 1f else 0.6f), modifier = Modifier.size(24.dp))
    }
}

/**
 * The voice as a ribbon in [ink]: three sine strands that swell with the mic level and drift sideways,
 * tapering to nothing at both ends. Nearly flat in silence.
 *
 * - Contract: [amplitude] is linear RMS as a fraction of full scale, 0 when not listening.
 * - Why dB: speech sits around 0.01 to 0.2 of full scale, so a linear height would barely move. The floor
 *   keeps room noise still.
 * - Why it is smoothed: levels jump every 40 ms; a spring makes the ribbon settle like a voice.
 */
@Composable
fun VoiceRibbon(amplitude: () -> Float, ink: Color, height: Dp, modifier: Modifier = Modifier) {
    val level by animateFloatAsState(ribbonLevel(amplitude()), spring(dampingRatio = 0.7f, stiffness = 120f), label = "ribbonLevel")
    val phase by rememberInfiniteTransition(label = "ribbonDrift").animateFloat(
        initialValue = 0f,
        targetValue = (2 * PI).toFloat(),
        animationSpec = infiniteRepeatable(tween(PERIOD_MS, easing = LinearEasing)),
        label = "ribbonPhase",
    )
    Canvas(modifier.height(height).fillMaxWidth().padding(horizontal = 8.dp)) {
        STRANDS.forEach { (waves, speed, alpha) ->
            drawPath(strand(size, waves, phase * speed, level), ink.copy(alpha = alpha), style = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round))
        }
    }
}

private fun strand(size: Size, waves: Float, phase: Float, level: Float) = Path().apply {
    val swell = size.height * (0.04f + 0.42f * level)
    var x = 0f
    while (x <= size.width) {
        val t = x / size.width
        val y = size.height / 2f + swell * sin(PI * t).toFloat() * sin(t * waves * 2 * PI + phase).toFloat()
        if (x == 0f) moveTo(x, y) else lineTo(x, y)
        x += 3f
    }
}

private fun ribbonLevel(rms: Float): Float =
    if (rms <= 0f) 0f else ((20f * log10(rms) - FLOOR_DB) / (CEIL_DB - FLOOR_DB)).coerceIn(0f, 1f)

/** Each strand: cycles across the width, drift speed, opacity. */
private val STRANDS = listOf(Triple(1.5f, 1f, 0.95f), Triple(2.2f, -1.4f, 0.5f), Triple(3.1f, 2f, 0.28f))
private const val PERIOD_MS = 2_400

/** Below this the mic counts as silent. Raise it if room noise moves the ribbon. */
private const val FLOOR_DB = -48f

/** Full height. Lower it if normal speech never reaches the top. */
private const val CEIL_DB = -12f

/** Red is for hanging up and other endings only; the mic is ink in every theme, like the AURA button. */
private val END = Color(0xFFA31621)
private val INK = Color(0xFF0B0B0C)
