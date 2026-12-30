package com.aura.aura_ui.presentation.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Apps
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.CalendarMonth
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Checklist
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Contacts
import androidx.compose.material.icons.rounded.Extension
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.HelpOutline
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material.icons.rounded.Smartphone
import androidx.compose.material.icons.rounded.TouchApp
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.unit.dp
import com.aura.aura_ui.agentcore.ConnectorTile
import com.aura.aura_ui.agentcore.ToolFace
import com.aura.aura_ui.platform.platform
import com.aura.aura_ui.ui.theme.AuraShape
import com.aura.aura_ui.ui.theme.AuraType
import com.aura.aura_ui.ui.theme.LocalAura
import com.aura.aura_ui.ui.theme.Mono
import com.aura.aura_ui.ui.theme.animationsOn
import com.aura.aura_ui.ui.theme.glass
import kotlinx.coroutines.delay
import kotlin.math.PI
import kotlin.math.sin

/** Where one tool call stands in its bubble. */
enum class BubbleState { RUNNING, DONE, FAILED }

/**
 * One tool call as its bubble shows it.
 *
 * - Contract: [callId] pairs the start of a call with its end; two calls of one tool can run at once.
 */
data class ToolBubble(
    val callId: String,
    /** The tool's own name, for its symbol when there is no logo or app icon. */
    val tool: String,
    val face: ToolFace,
    val state: BubbleState = BubbleState.RUNNING,
)

/**
 * The list of bubbles a run shows: calls in order, at most [MAX_SHOWN], and a running call is never
 * dropped for a finished one.
 *
 * - Contract: pure. [started] and [finished] return a new list. A finished call that is pushed out of
 *   the list is gone. [finished] with an unknown [ToolBubble.callId] returns the list as it was.
 */
object ToolBubbles {
    const val MAX_SHOWN = 3

    fun started(list: List<ToolBubble>, callId: String, tool: String, face: ToolFace): List<ToolBubble> =
        keep(list + ToolBubble(callId, tool, face))

    fun finished(list: List<ToolBubble>, callId: String, ok: Boolean): List<ToolBubble> = keep(
        list.map {
            if (it.callId == callId && it.state == BubbleState.RUNNING) {
                it.copy(state = if (ok) BubbleState.DONE else BubbleState.FAILED)
            } else {
                it
            }
        },
    )

    /** The thinking bubble shows while the run is active and no call is running. */
    fun thinking(list: List<ToolBubble>, active: Boolean): Boolean = active && list.none { it.state == BubbleState.RUNNING }

    /** What a screen reader says for [bubble], e.g. "Gmail, fetch emails, done". */
    fun spoken(bubble: ToolBubble): String {
        val title = bubble.face.title.replace(" · ", ", ")
        return when (bubble.state) {
            BubbleState.RUNNING -> title
            BubbleState.DONE -> "$title, done"
            BubbleState.FAILED -> "$title, failed"
        }
    }

    /** Keeps every running call (the newest [MAX_SHOWN] if there are more), then the newest finished ones. */
    private fun keep(list: List<ToolBubble>): List<ToolBubble> {
        val running = list.filter { it.state == BubbleState.RUNNING }.takeLast(MAX_SHOWN)
        val finished = list.filter { it.state != BubbleState.RUNNING }.takeLast(MAX_SHOWN - running.size)
        val ids = (running + finished).mapTo(HashSet()) { it.callId }
        return list.filter { it.callId in ids }
    }
}

/**
 * The row of bubbles over the prompt box and in the chat: a thinking bubble while the model works,
 * then one bubble per tool call with its icon and title. A finished call fades out after a moment.
 *
 * - Contract: shows at most [ToolBubbles.MAX_SHOWN] calls. Draws nothing when there are none and
 *   [thinking] is false. Animates only transform and alpha, and stays still when the system has
 *   animations off.
 * - Why it scrolls: a long title or several calls must never push the call bar or the composer off screen,
 *   so the newest bubble is kept in view.
 */
@Composable
fun ToolBubbles(bubbles: List<ToolBubble>, thinking: Boolean, modifier: Modifier = Modifier) {
    val animate = remember { animationsOn() }
    val scroll = rememberScrollState()
    LaunchedEffect(bubbles.size, thinking) { scroll.animateScrollTo(scroll.maxValue) }
    Row(
        modifier.horizontalScroll(scroll),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        bubbles.forEach { bubble -> key(bubble.callId) { ToolBubbleView(bubble, animate) } }
        AnimatedVisibility(
            visible = thinking,
            enter = if (animate) fadeIn(tween(Mono.MotionNormal)) + scaleIn(initialScale = 0.6f, transformOrigin = TransformOrigin(0f, 0.5f)) else EnterTransition.None,
            exit = if (animate) fadeOut(tween(Mono.MotionFast)) + scaleOut(targetScale = 0.8f) else ExitTransition.None,
        ) {
            ThinkingBubble(animate)
        }
    }
}

/** One call: its icon with a state badge, and its title. Enters with a spring; a finished call drifts away. */
@Composable
private fun ToolBubbleView(bubble: ToolBubble, animate: Boolean) {
    val aura = LocalAura.current
    val visible = remember { MutableTransitionState(!animate) }
    LaunchedEffect(bubble.state) {
        visible.targetState = true
        if (animate && bubble.state != BubbleState.RUNNING) {
            delay(LINGER_MS)
            visible.targetState = false
        }
    }
    AnimatedVisibility(
        visibleState = visible,
        enter = if (animate) {
            fadeIn(tween(Mono.MotionNormal)) +
                scaleIn(spring(Spring.DampingRatioMediumBouncy, Spring.StiffnessMediumLow), initialScale = 0.5f, transformOrigin = TransformOrigin(0f, 0.5f))
        } else {
            EnterTransition.None
        },
        exit = if (animate) {
            fadeOut(tween(Mono.MotionSlow)) +
                scaleOut(tween(Mono.MotionSlow), targetScale = 0.7f, transformOrigin = TransformOrigin(0f, 0.5f)) +
                slideOutVertically(tween(Mono.MotionSlow)) { -it / 2 }
        } else {
            ExitTransition.None
        },
    ) {
        Row(
            Modifier
                .semantics {
                    contentDescription = ToolBubbles.spoken(bubble)
                    liveRegion = LiveRegionMode.Polite
                }
                .glass(AuraShape.Pill, elevation = 4.dp)
                .drawWithContent {
                    drawContent()
                    drawSheen(aura.isDark)
                }
                .padding(start = 4.dp, end = 12.dp, top = 4.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            BubbleIcon(bubble, animate)
            Spacer(Modifier.width(8.dp))
            Text(
                bubble.face.title,
                style = AuraType.footnote,
                color = if (bubble.state == BubbleState.FAILED) aura.secondary else aura.label,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.widthIn(max = 180.dp),
            )
        }
    }
}

/** The icon in a small circle: the connector's logo, the app's icon, or a symbol for AURA's own tool. */
@Composable
private fun BubbleIcon(bubble: ToolBubble, animate: Boolean) {
    val aura = LocalAura.current
    val service = bubble.face.service
    val app = bubble.face.app
    val platform = platform()
    val appIcon = remember(service, app) { if (service == null && app != null) platform.appIcon(app) else null }
    Box(Modifier.size(28.dp), contentAlignment = Alignment.Center) {
        Box(Modifier.size(24.dp).clip(CircleShape).background(aura.well), contentAlignment = Alignment.Center) {
            when {
                service != null -> ConnectorTile(service, ToolFace.serviceName(service), size = 24.dp, shape = CircleShape)
                appIcon != null -> Image(appIcon, contentDescription = null, modifier = Modifier.size(24.dp).clip(CircleShape))
                else -> Icon(toolSymbol(bubble.tool), contentDescription = null, modifier = Modifier.size(14.dp), tint = aura.label)
            }
        }
        if (bubble.state == BubbleState.RUNNING && animate) RunningRing() else StateRing(bubble.state)
        StateBadge(bubble.state, animate)
    }
}

/** A slim arc that turns around the icon while the call runs. */
@Composable
private fun BoxScope.RunningRing() {
    val aura = LocalAura.current
    val turn by rememberInfiniteTransition(label = "ring").animateFloat(
        0f, 360f, infiniteRepeatable(tween(1100, easing = LinearEasing)), label = "turn",
    )
    Canvas(Modifier.matchParentSize()) {
        val stroke = 1.5.dp.toPx()
        val inset = stroke / 2
        val box = Size(size.width - stroke, size.height - stroke)
        drawArc(aura.accent.copy(alpha = 0.18f), 0f, 360f, false, Offset(inset, inset), box, style = Stroke(stroke))
        drawArc(aura.accent, turn - 90f, 96f, false, Offset(inset, inset), box, style = Stroke(stroke, cap = StrokeCap.Round))
    }
}

/** A still ring: faint while running without motion, quiet when the call failed, a faint success ring when done. */
@Composable
private fun BoxScope.StateRing(state: BubbleState) {
    val aura = LocalAura.current
    val color = when (state) {
        BubbleState.RUNNING -> aura.accent.copy(alpha = 0.5f)
        BubbleState.DONE -> aura.success.copy(alpha = 0.45f)
        BubbleState.FAILED -> aura.secondary.copy(alpha = 0.35f)
    }
    Canvas(Modifier.matchParentSize()) {
        val stroke = 1.5.dp.toPx()
        val inset = stroke / 2
        drawArc(color, 0f, 360f, false, Offset(inset, inset), Size(size.width - stroke, size.height - stroke), style = Stroke(stroke))
    }
}

/** The small check or cross on the icon's corner, springing in when the call ends. */
@Composable
private fun BoxScope.StateBadge(state: BubbleState, animate: Boolean) {
    val aura = LocalAura.current
    val scale by animateFloatAsState(
        targetValue = if (state == BubbleState.RUNNING) 0f else 1f,
        animationSpec = if (animate) spring(Spring.DampingRatioMediumBouncy, Spring.StiffnessMedium) else snap(),
        label = "badge",
    )
    val failed = state == BubbleState.FAILED
    Box(
        Modifier
            .align(Alignment.BottomEnd)
            .graphicsLayer { scaleX = scale; scaleY = scale }
            .size(12.dp)
            .background(if (failed) aura.surfaceStrong else aura.success, CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            if (failed) Icons.Rounded.Close else Icons.Rounded.Check,
            contentDescription = null,
            modifier = Modifier.size(8.dp),
            // `success` is white on dark and black on light.
            tint = if (failed) aura.secondary else if (aura.isDark) Color.Black else Color.White,
        )
    }
}

/** Three dots that lift in turn while the model thinks. */
@Composable
private fun ThinkingBubble(animate: Boolean) {
    val aura = LocalAura.current
    val phase = if (animate) dotsPhase() else 0f
    Row(
        Modifier
            .semantics { contentDescription = "Thinking" }
            .glass(AuraShape.Pill, elevation = 4.dp)
            .drawWithContent {
                drawContent()
                drawSheen(aura.isDark)
            }
            .padding(horizontal = 14.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        repeat(3) { i ->
            val lift = if (animate) dotLift(phase, i) else 0f
            Box(
                Modifier
                    .size(6.dp)
                    .graphicsLayer { translationY = -lift * 4.dp.toPx() }
                    .background(aura.secondary.copy(alpha = 0.55f + 0.4f * lift), CircleShape),
            )
        }
    }
}

/** The thinking dots' loop, 0..1, running only while animations are on. */
@Composable
private fun dotsPhase(): Float = rememberInfiniteTransition(label = "thinking").animateFloat(
    0f, 1f, infiniteRepeatable(tween(DOTS_LOOP_MS, easing = LinearEasing), RepeatMode.Restart), label = "phase",
).value

/** A soft top sheen and a thin light rim: the bubble reads as glass, not as a flat chip. */
private fun androidx.compose.ui.graphics.drawscope.DrawScope.drawSheen(dark: Boolean) {
    val radius = CornerRadius(size.height / 2)
    drawRoundRect(
        brush = Brush.verticalGradient(
            listOf(Color.White.copy(alpha = if (dark) 0.10f else 0.42f), Color.Transparent),
            startY = 0f,
            endY = size.height * 0.7f,
        ),
        cornerRadius = radius,
    )
    drawRoundRect(
        brush = Brush.linearGradient(
            listOf(Color.White.copy(alpha = if (dark) 0.30f else 0.75f), Color.Transparent, Color.White.copy(alpha = if (dark) 0.08f else 0.30f)),
            start = Offset(0f, 0f),
            end = Offset(size.width, size.height),
        ),
        cornerRadius = radius,
        style = Stroke(1.dp.toPx()),
    )
}

/** How far dot [index] is lifted at [phase] (0..1 over one loop): a short bounce, staggered per dot. */
private fun dotLift(phase: Float, index: Int): Float {
    val p = ((phase - index * DOT_STAGGER) % 1f + 1f) % 1f
    return if (p < 0.5f) sin(p / 0.5f * PI).toFloat().coerceAtLeast(0f) else 0f
}

/** The symbol for one of AURA's own tools; a sparkle for a tool not listed here. */
fun toolSymbol(tool: String): ImageVector = when (tool) {
    "web_search", "web_extract", "browser_open", "browser_read", "browser_act" -> Icons.Rounded.Language
    "resolve_contact" -> Icons.Rounded.Contacts
    "find_files", "open_file", "read_attachment" -> Icons.Rounded.Folder
    "schedule_task", "watch_for" -> Icons.Rounded.CalendarMonth
    "read_notifications", "notification_action", "dismiss_notification" -> Icons.Rounded.Notifications
    "media_control", "get_media_sessions" -> Icons.Rounded.MusicNote
    "system_intent", "get_device_status" -> Icons.Rounded.Smartphone
    "launch_app", "open_deeplink", "resolve_deeplink", "lookup_app", "list_app_deeplinks" -> Icons.Rounded.Apps
    "search_history" -> Icons.Rounded.History
    "update_plan" -> Icons.Rounded.Checklist
    "find_tools", "load_tools", "load_toolset" -> Icons.Rounded.Extension
    "ask_user" -> Icons.Rounded.HelpOutline
    "read_screen", "perceive_screen", "get_screenshot", "verify_action", "wait_for" -> Icons.Rounded.Visibility
    "tap", "type_text", "edit_text", "press_key", "swipe", "scroll", "set_value" -> Icons.Rounded.TouchApp
    else -> Icons.Rounded.AutoAwesome
}

private const val LINGER_MS = 1_600L
private const val DOTS_LOOP_MS = 1_200
private const val DOT_STAGGER = 0.15f
