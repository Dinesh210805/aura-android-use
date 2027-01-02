package com.aura.aura_ui.agentcore

import com.aura.aura_ui.presentation.components.columnSide
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import com.aura.aura_ui.platform.platform
import com.aura.aura_ui.presentation.navigation.LocalHasRoute
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.StopCircle
import androidx.compose.material.icons.automirrored.outlined.VolumeUp
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.TextFields
import androidx.compose.foundation.combinedClickable
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.Menu
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material.icons.rounded.Check
import com.aura.aura_ui.agent.llm.ThinkingSupport
import com.aura.aura_ui.agent.llm.ReasoningLevel
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import com.aura.aura_ui.presentation.components.AuraMark
import com.aura.aura_ui.presentation.navigation.AuraRoutes
import com.aura.aura_ui.ui.theme.AuraShape
import com.aura.aura_ui.presentation.components.ToolBubbles
import com.aura.aura_ui.ui.theme.AuraType
import com.aura.aura_ui.ui.theme.LocalAura
import com.aura.aura_ui.ui.theme.LocalHaze
import com.aura.aura_ui.ui.theme.glass
import com.aura.aura_ui.ui.theme.auraBackground
import com.aura.aura_ui.ui.theme.auraCard
import com.aura.aura_ui.ui.theme.rememberBitmap
import dev.chrisbanes.haze.hazeSource
import dev.chrisbanes.haze.rememberHazeState

/**
 * The chat with AURA: the conversation with its cards, and a glass composer with dictation, the model
 * sheet and the voice button.
 *
 * - Contract: no agent logic here or in the files it draws with; what is running is [ChatState]'s. Colours
 *   and type come from `ui/theme/AuraTheme.kt`.
 *
 * @param onMenu opens the list of chats ([ChatDrawer]); null when the list is always beside the chat.
 * @param onVoice opens the voice surface; null hides the voice button.
 * @param enterSends Enter sends and Shift+Enter starts a new line, for a real keyboard.
 * @param notice what is wrong on this device, under the top bar.
 * @param call the call bar while a call is open, over the message box.
 * @param ideas things to ask, on the empty chat's card; a pick puts its text in the composer.
 */
@Composable
fun ChatPage(
    chat: ChatState,
    onNavigate: (route: String) -> Unit,
    onMenu: (() -> Unit)? = null,
    onVoice: (() -> Unit)? = null,
    enterSends: Boolean = false,
    notice: @Composable () -> Unit = {},
    call: @Composable () -> Unit = {},
    ideas: @Composable (onPrompt: (String) -> Unit) -> Unit,
) {
    val aura = LocalAura.current
    val threads by chat.chats.threads.collectAsState()
    val current by chat.current.collectAsState()
    val items by chat.items.collectAsState()
    val prompts by chat.prompts.collectAsState()
    val askingElsewhere by chat.askingElsewhere.collectAsState()
    val running by chat.running.collectAsState()
    val runningThreads by chat.chats.running.collectAsState()
    val bubbles by chat.bubbles.collectAsState()
    val plan by chat.plan.collectAsState()
    val live by chat.live.collectAsState()
    val outOfTime by chat.outOfTime.collectAsState()
    val interrupted by chat.interrupted.collectAsState()
    val learned by chat.learned.collectAsState()
    val profile by chat.profile.collectAsState()
    val has = LocalHasRoute.current
    var draft by rememberSaveable { mutableStateOf("") }
    // Find in chat: the words (null when the bar is closed) and which match is in view, newest first.
    var finding by remember { mutableStateOf<String?>(null) }
    val matches = remember(items, finding) { ChatFind.matches(items, finding.orEmpty()) }
    var findAt by remember { mutableStateOf(0) }
    LaunchedEffect(matches) { findAt = (matches.size - 1).coerceAtLeast(0) }
    LaunchedEffect(current) { finding = null }
    var modelsOpen by remember { mutableStateOf(false) }
    var filesOpen by remember { mutableStateOf(false) }
    val files = remember(items) { chatFiles(items) }
    val voice = platform().readAloud
    // Warms the read-aloud voice so the first tap is not lost; leaving the chat stops reading.
    androidx.compose.runtime.DisposableEffect(Unit) {
        voice?.warm()
        onDispose { voice?.stop() }
    }
    val composerFocus = remember { FocusRequester() }

    // The model may have been changed on another screen.
    LaunchedEffect(Unit) { chat.refresh() }
    LaunchedEffect(current) { if (enterSends) runCatching { composerFocus.requestFocus() } }

    // The content scrolls behind the top bar and the composer, which blur it (LocalHaze).
    val haze = rememberHazeState()
    val density = LocalDensity.current
    var topPx by remember { mutableIntStateOf(0) }
    var bottomPx by remember { mutableIntStateOf(0) }
    CompositionLocalProvider(LocalHaze provides haze) {
        BoxWithConstraints(Modifier.fillMaxSize().background(aura.canvas).imePadding()) {
            val side = columnSide()
            val insets = PaddingValues(start = side, end = side, top = with(density) { topPx.toDp() } + 8.dp, bottom = with(density) { bottomPx.toDp() } + 8.dp)
            Box(Modifier.fillMaxSize().hazeSource(haze).auraBackground()) {
                if (items.isEmpty()) {
                    Welcome(profile.firstName, Modifier.fillMaxSize().padding(insets)) { ideas { draft = it } }
                } else {
                    val redo = if (!running && threads.firstOrNull { it.id == current }?.canUndo == true) {
                        Redo(chat::regenerate) { text ->
                            draft = text
                            chat.startEdit()
                            runCatching { composerFocus.requestFocus() }
                        }
                    } else {
                        null
                    }
                    Transcript(items, chat::pick, insets, Modifier.fillMaxSize(), live, redo, found = matches.getOrNull(findAt).takeIf { finding != null },
                        runningRun = if (current in runningThreads) items.lastOrNull { it.kind == ItemKind.RUN.name }?.text else null,
                        onLog = { onNavigate(AuraRoutes.runLog(it)) },
                    )
                }
            }
            if (finding != null) {
                FindBar(
                    query = finding.orEmpty(),
                    onQuery = { finding = it },
                    count = matches.size,
                    at = findAt,
                    onStep = { step -> if (matches.isNotEmpty()) findAt = (findAt + step).mod(matches.size) },
                    onClose = { finding = null },
                    modifier = Modifier.align(Alignment.TopCenter).statusBarsPadding().onSizeChanged { topPx = it.height },
                )
            } else {
                TopBar(
                    title = threads.firstOrNull { it.id == current }?.title.takeIf { items.isNotEmpty() },
                    profile = profile,
                    onMenu = onMenu,
                    onNewChat = { chat.open(null) }.takeIf { current != null },
                    onProfile = { onNavigate(AuraRoutes.SETTINGS) },
                    onFind = { finding = "" }.takeIf { items.isNotEmpty() },
                    onFiles = { filesOpen = true }.takeIf { files.isNotEmpty() },
                    modifier = Modifier.align(Alignment.TopCenter).onSizeChanged { topPx = it.height },
                )
            }
            // Floats under the top bar, so it moves nothing when it appears or goes.
            Box(Modifier.align(Alignment.TopCenter).padding(top = with(density) { topPx.toDp() })) { notice() }
            Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(horizontal = side).navigationBarsPadding().onSizeChanged { bottomPx = it.height }) {
                AnimatedVisibility(plan != null && running) { plan?.let { PlanCard(it) } }
                AnimatedVisibility(prompts.isNotEmpty()) {
                    prompts.firstOrNull()?.let { prompt ->
                        PromptCard(prompt, chat::answer)
                    }
                }
                AnimatedVisibility(askingElsewhere != null) {
                    PillButton("Question in another chat", Modifier.padding(start = 16.dp, bottom = 8.dp), filled = true) {
                        askingElsewhere?.let(chat::open)
                    }
                }
                AnimatedVisibility(running) {
                    if (prompts.isEmpty()) {
                        ToolBubbles(bubbles, ToolBubbles.thinking(bubbles, active = running), Modifier.padding(horizontal = 16.dp, vertical = 6.dp))
                    } else {
                        StatusLine("Waiting for you")
                    }
                }
                AnimatedVisibility(interrupted != null && !running) {
                    interrupted?.let { (_, request) ->
                        Row(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                            PillButton("Continue: ${request.take(40)}", Modifier.weight(1f, fill = false), filled = true) { chat.resume(true) }
                            Spacer(Modifier.width(8.dp))
                            PillButton("Dismiss") { chat.resume(false) }
                        }
                    }
                }
                LaunchedEffect(running) { if (!running) chat.refreshLearned() }
                AnimatedVisibility(!running && learned.first + learned.second > 0 && has(AuraRoutes.AGENT_MEMORY)) {
                    val n = learned.first + learned.second
                    PillButton("AURA learned $n ${if (n == 1) "thing" else "things"}", Modifier.padding(start = 16.dp, bottom = 8.dp)) {
                        onNavigate(if (learned.first > 0) AuraRoutes.AGENT_MEMORY else AuraRoutes.AGENT_SKILLS)
                    }
                }
                AnimatedVisibility(outOfTime && !running) {
                    PillButton("Keep going", Modifier.padding(start = 16.dp, bottom = 8.dp), filled = true) {
                        chat.send(KEEP_GOING, emptyList())
                    }
                }
                call()
                Composer(
                    text = draft,
                    onText = { draft = it },
                    running = running,
                    focus = composerFocus,
                    chat = chat,
                    enterSends = enterSends,
                    onVoice = onVoice,
                    onModels = { modelsOpen = true },
                    available = { command ->
                        when (val action = command.action) {
                            SlashAction.STOP -> running
                            SlashAction.FILES -> files.isNotEmpty()
                            SlashAction.FIND -> items.isNotEmpty()
                            else -> true
                        }
                    },
                    onCommand = { action ->
                        when (action) {
                            SlashAction.NEW -> chat.open(null)
                            SlashAction.FIND -> finding = ""
                            SlashAction.FILES -> filesOpen = true
                            SlashAction.MODEL, SlashAction.STOP -> Unit
                        }
                    },
                )
            }
        }
    }

    if (filesOpen) FilesSheet(files, onDismiss = { filesOpen = false })
    if (modelsOpen) {
        ModelSheet(
            chat,
            onDismiss = { modelsOpen = false },
            onMoreSettings = {
                modelsOpen = false
                onNavigate(AuraRoutes.AGENT_BRAIN)
            },
            onAddKey = {
                modelsOpen = false
                onNavigate(AuraRoutes.apiKeys())
            },
        )
    }
}

@Composable
private fun TopBar(
    title: String?,
    profile: Profile,
    onMenu: (() -> Unit)?,
    onNewChat: (() -> Unit)?,
    onProfile: () -> Unit,
    onFind: (() -> Unit)? = null,
    onFiles: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val aura = LocalAura.current
    Row(
        modifier.fillMaxWidth().statusBarsPadding().heightIn(min = 60.dp).padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (onMenu != null) GlassIconButton(Icons.Rounded.Menu, "Chats and places", onMenu)
        Box(Modifier.weight(1f).padding(horizontal = 10.dp), contentAlignment = Alignment.Center) {
            Text(
                title?.takeIf { it.isNotBlank() } ?: "AURA",
                style = AuraType.headline,
                color = aura.onSky,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center,
            )
        }
        if (onFind != null) {
            GlassIconButton(Icons.Rounded.Search, "Find in chat", onFind)
            Spacer(Modifier.width(8.dp))
        }
        if (onFiles != null) {
            GlassIconButton(Icons.Outlined.FolderOpen, "Files in this chat", onFiles)
            Spacer(Modifier.width(8.dp))
        }
        if (onNewChat != null) {
            GlassIconButton(Icons.Outlined.Edit, "New chat", onNewChat)
            Spacer(Modifier.width(8.dp))
        }
        // The list has the account too, so it is not said twice when both show.
        if (onMenu != null) Avatar(profile, 40, onProfile)
    }
}

@Composable
private fun GlassIconButton(icon: ImageVector, label: String, onClick: () -> Unit) {
    val aura = LocalAura.current
    Box(Modifier.size(44.dp).clip(CircleShape).clickable(onClickLabel = label, role = Role.Button, onClick = onClick), contentAlignment = Alignment.Center) {
        Box(Modifier.size(40.dp).glass(CircleShape, elevation = 2.dp), contentAlignment = Alignment.Center) {
            Icon(icon, contentDescription = label, tint = aura.label, modifier = Modifier.size(20.dp))
        }
    }
}

/** The account's Google photo, or its initial, or the AURA mark when signed out. */
@Composable
fun Avatar(profile: Profile, sizeDp: Int, onClick: (() -> Unit)? = null) {
    val aura = LocalAura.current
    val platform = platform()
    val px = with(LocalDensity.current) { sizeDp.dp.roundToPx() }
    val photo by rememberBitmap(profile.photoUrl) { profile.photoUrl?.let { platform.picture(it, px) } }
    val initial = (profile.name ?: profile.email)?.take(1)?.uppercase()
    val picture = photo
    Box(
        Modifier.size(sizeDp.dp).clip(CircleShape).background(aura.well)
            .then(if (onClick != null) Modifier.clickable(onClickLabel = "Account and settings", role = Role.Button, onClick = onClick) else Modifier),
        contentAlignment = Alignment.Center,
    ) {
        when {
            picture != null -> Image(picture, contentDescription = "Your account", Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
            initial != null -> Text(initial, style = AuraType.headline, color = aura.label)
            else -> AuraMark(size = (sizeDp * 0.5f).dp)
        }
    }
}

/**
 * The empty chat: the mark, the greeting and the date centred in the space between the top bar
 * and the composer, then things to ask on a card.
 * - Contract: all spacing is fixed in dp and the block is centred in whatever height is left, so
 *   it sits the same on a small phone and a tall one; the greeting wraps rather than shrinks.
 */
@Composable
private fun Welcome(firstName: String?, modifier: Modifier, ideas: @Composable () -> Unit) {
    val aura = LocalAura.current
    val now = remember { java.time.LocalDateTime.now() }
    val greeting = when (now.hour) {
        in 5..11 -> "Good morning"
        in 12..16 -> "Good afternoon"
        else -> "Good evening"
    }
    Column(
        modifier.fillMaxWidth().padding(horizontal = 20.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        AuraMark(size = 48.dp, tint = aura.onSky)
        Spacer(Modifier.height(20.dp))
        Text(listOfNotNull(greeting, firstName).joinToString(", "), style = AuraType.hero, color = aura.onSky, textAlign = TextAlign.Center)
        Text(
            now.format(java.time.format.DateTimeFormatter.ofPattern("EEEE, d MMMM")),
            Modifier.padding(top = 6.dp),
            style = AuraType.heroSub,
            color = aura.onSkyMuted,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(28.dp))
        // On a card, so it reads on any sky.
        Column(Modifier.fillMaxWidth().widthIn(max = 520.dp).auraCard().padding(vertical = 16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Text("Try asking", style = AuraType.footnote, color = aura.secondary)
            ideas()
        }
    }
}

/** Puts text that would sit on the page onto glass when the page is a sky; plain in Classic. */
@Composable
private fun Modifier.onPage(): Modifier {
    val aura = LocalAura.current
    return if (aura.sky == null) this else this.auraCard(AuraShape.Bubble).padding(horizontal = 8.dp, vertical = 10.dp)
}

@Composable
private fun Transcript(
    items: List<ItemRow>,
    onPick: (String) -> Unit,
    padding: PaddingValues,
    modifier: Modifier,
    live: String? = null,
    redo: Redo? = null,
    /** The find match in view: scrolled to and marked. */
    found: Long? = null,
    /** The run id of the task still running here, or null. */
    runningRun: String? = null,
    onLog: (runId: String) -> Unit = {},
) {
    val list = rememberLazyListState()
    val shown = remember(items) { entries(items) }
    val lastAsked = items.lastOrNull { it.kind == ItemKind.USER.name }?.rowid
    val lastAnswer = items.lastOrNull { it.kind == ItemKind.ASSISTANT.name }?.rowid?.takeIf { lastAsked != null && it > lastAsked }
    val aura = LocalAura.current
    LaunchedEffect(shown.size, live != null) {
        val last = shown.size + (if (live != null) 1 else 0) - 1
        if (last >= 0 && found == null) list.animateScrollToItem(last)
    }
    LaunchedEffect(found) {
        val at = shown.indexOfFirst { it is Entry.One && it.row.rowid == found }
        if (found != null && at >= 0) list.animateScrollToItem(at)
    }
    LazyColumn(modifier.fillMaxWidth(), state = list, contentPadding = padding, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        items(shown, key = { it.key }) { entry ->
            when (entry) {
                is Entry.Steps -> StepsFold(entry.rows)
                is Entry.Run -> if (entry.row.text != runningRun) RunFooter(TaskState.of(entry.row.tool, running = false)) { onLog(entry.row.text) }
                is Entry.One -> Box(if (entry.row.rowid == found) Modifier.background(aura.label.copy(alpha = FOUND_TINT)) else Modifier) {
                    ItemView(
                        entry.row,
                        onPick,
                        // Edit and run-again sit on the last exchange only, and only when it changed nothing.
                        redo?.takeIf { entry.row.rowid == lastAsked || entry.row.rowid == lastAnswer },
                        retry = entry.row.rowid == lastAsked && lastAnswer == null,
                    )
                }
            }
        }
        // The reply while it is being written; the stored item replaces it when it is done.
        live?.let { text ->
            item(key = "live") {
                RichText(text, AuraType.body, aura.label, Modifier.padding(horizontal = 12.dp).onPage().padding(horizontal = 6.dp, vertical = 2.dp))
            }
        }
    }
}

/** Under a finished task: how it ended when it did not simply answer, and the way to its log. */
@Composable
private fun RunFooter(state: TaskState?, onLog: () -> Unit) {
    val aura = LocalAura.current
    val tint = if (aura.sky != null) aura.onSkyMuted else aura.tertiary
    Row(Modifier.padding(start = 18.dp), verticalAlignment = Alignment.CenterVertically) {
        state?.let { Text("${it.label} · ", style = AuraType.footnote, color = if (it == TaskState.FAILED) aura.danger else tint) }
        Text(
            "View log",
            Modifier.clip(AuraShape.Pill).clickable(role = Role.Button, onClick = onLog).padding(vertical = 10.dp, horizontal = 4.dp),
            style = AuraType.footnote,
            color = if (aura.sky != null) aura.onSky else aura.secondary,
        )
    }
}

private const val FOUND_TINT = 0.08f

/** Taking back the last turn: run it again, or edit the message (the text goes to the composer). */
private class Redo(val regenerate: () -> Unit, val edit: (String) -> Unit)

@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
private fun ItemView(item: ItemRow, onPick: (String) -> Unit, redo: Redo? = null, retry: Boolean = false) {
    val aura = LocalAura.current
    val copy = rememberCopy()
    when (item.kind) {
        ItemKind.USER.name -> Column(Modifier.fillMaxWidth().padding(start = 56.dp, end = 16.dp), horizontalAlignment = Alignment.End) {
            // On the sky the bubble is a glass card like AURA's replies: the plain well is
            // nearly transparent there, and ink text on a night sky cannot be read.
            val fill = if (aura.sky != null) Modifier.auraCard(AuraShape.Bubble) else Modifier.clip(AuraShape.Bubble).background(aura.well)
            Column(
                fill
                    .combinedClickable(onClickLabel = null, onLongClickLabel = "Copy message", onLongClick = { copy(item.text) }, onClick = {})
                    .padding(horizontal = 14.dp, vertical = 10.dp),
            ) {
                attachments(item.attachmentsJson).takeIf { it.isNotEmpty() }?.let {
                    AttachmentRail(it, modifier = Modifier.padding(bottom = if (item.text.isBlank()) 0.dp else 8.dp))
                }
                if (item.text.isNotBlank()) Text(item.text, style = AuraType.body, color = aura.label)
            }
            redo?.let { r ->
                val tint = if (aura.sky != null) aura.onSkyMuted else aura.tertiary
                Row {
                    if (retry) ReplyAction(Icons.Outlined.Refresh, "Try again", tint, r.regenerate)
                    ReplyAction(Icons.Outlined.Edit, "Edit message", tint) { r.edit(item.text) }
                }
            }
        }
        ItemKind.ASSISTANT.name -> Column {
            SelectionContainer {
                RichText(item.text, AuraType.body, aura.label, Modifier.padding(horizontal = 12.dp).onPage().padding(horizontal = 6.dp, vertical = 2.dp))
            }
            ReplyActions(item.text, copy, redo?.regenerate)
        }
        ItemKind.RUN.name -> Unit
        ItemKind.CARD.name -> ChatCard.decode(item.text)?.let { CardView(it, onPick) }
        ItemKind.PROMPT.name -> Text(
            "Asked: ${item.text}",
            Modifier.padding(horizontal = 12.dp).onPage().padding(horizontal = 6.dp),
            style = AuraType.footnote,
            color = aura.secondary,
            maxLines = 3,
            overflow = TextOverflow.Ellipsis,
        )
        else -> Text(
            item.text,
            Modifier.padding(horizontal = 16.dp).clip(AuraShape.Inner).background(aura.danger.copy(alpha = 0.12f)).padding(12.dp),
            style = AuraType.callout,
            color = aura.label,
        )
    }
}

/** Copies text to the clipboard and says so. */
@Composable
internal fun rememberCopy(): (String) -> Unit {
    val platform = platform()
    val clipboard = androidx.compose.ui.platform.LocalClipboardManager.current
    val haptic = androidx.compose.ui.platform.LocalHapticFeedback.current
    return remember(clipboard) {
        { text ->
            clipboard.setText(androidx.compose.ui.text.AnnotatedString(text))
            haptic.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.LongPress)
            platform.sayCopied()
        }
    }
}

/**
 * Under each of AURA's replies: copy it as written (Markdown), copy it as plain text, or share it.
 * Plain text drops the Markdown marks, for pasting into a message.
 */
@Composable
private fun ReplyActions(text: String, copy: (String) -> Unit, regenerate: (() -> Unit)? = null) {
    val aura = LocalAura.current
    val platform = platform()
    val tint = if (aura.sky != null) aura.onSkyMuted else aura.tertiary
    Row(Modifier.padding(start = 14.dp, top = 2.dp), verticalAlignment = Alignment.CenterVertically) {
        ReplyAction(Icons.Outlined.ContentCopy, "Copy reply", tint) { copy(text) }
        ReplyAction(Icons.Outlined.TextFields, "Copy as plain text", tint) { copy(plainText(text)) }
        platform.shareText?.let { share -> ReplyAction(Icons.Outlined.Share, "Share reply", tint) { share(plainText(text)) } }
        platform.readAloud?.let { voice ->
            val reading by voice.reading.collectAsState()
            if (reading == text) {
                ReplyAction(Icons.Outlined.StopCircle, "Stop reading", tint) { voice.stop() }
            } else {
                ReplyAction(Icons.AutoMirrored.Outlined.VolumeUp, "Read aloud", tint) { voice.toggle(text) }
            }
        }
        regenerate?.let { ReplyAction(Icons.Outlined.Refresh, "Regenerate reply", tint, it) }
    }
}

@Composable
private fun ReplyAction(icon: ImageVector, label: String, tint: androidx.compose.ui.graphics.Color, onClick: () -> Unit) {
    Box(
        Modifier.size(36.dp).clip(CircleShape).clickable(onClickLabel = label, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, contentDescription = label, tint = tint, modifier = Modifier.size(17.dp))
    }
}

/** [markdown] without its marks: headings, emphasis, code fences, link targets, list bullets. Pure. */
internal fun plainText(markdown: String): String = markdown
    .replace(Regex("```[a-zA-Z0-9_-]*\\n?"), "")
    .replace(Regex("\\[([^\\]]+)]\\([^)]+\\)"), "$1")
    .replace(Regex("(?m)^#{1,6}\\s+"), "")
    .replace(Regex("(?m)^\\s*[-*+]\\s+"), "• ")
    .replace(Regex("(\\*\\*|__)(.+?)\\1"), "$2")
    .replace(Regex("(?<![*\\w])[*_](?!\\s)(.+?)(?<!\\s)[*_](?![*\\w])"), "$1")
    .replace("`", "")
    .trim()

@Composable
private fun StatusLine(status: String) {
    val aura = LocalAura.current
    Row(
        Modifier.padding(horizontal = 16.dp, vertical = 6.dp).glass(AuraShape.Pill, elevation = 0.dp).padding(horizontal = 14.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        CircularProgressIndicator(Modifier.size(14.dp), color = aura.label, strokeWidth = 2.dp)
        Spacer(Modifier.width(10.dp))
        Text(status, style = AuraType.footnote, color = aura.secondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/**
 * The glass composer: attach · text · model · mic (dictation) · talk to AURA, or send once
 * there is something to send, or stop while a turn runs.
 */
@Composable
private fun Composer(
    text: String,
    onText: (String) -> Unit,
    running: Boolean,
    focus: FocusRequester,
    chat: ChatState,
    enterSends: Boolean,
    onVoice: (() -> Unit)?,
    onModels: () -> Unit,
    available: (SlashCommand) -> Boolean,
    onCommand: (SlashAction) -> Unit,
) {
    val aura = LocalAura.current
    var attached by remember { mutableStateOf(emptyList<Attachment>()) }
    var field by remember { mutableStateOf(TextFieldValue(text, TextRange(text.length))) }
    // The message just sent, until the field is used again. A closing keyboard finishes its half-typed word
    // by writing the whole old text back; that echo must not refill the composer.
    var echo by remember { mutableStateOf<String?>(null) }
    val commands = SlashCommands.matching(text, available)
    // MODEL and STOP reuse what the composer already has: the model chip's sheet and the Stop button.
    val runCommand = { command: SlashCommand ->
        if (command.takesText) {
            onText(command.name + " ")
        } else {
            onText("")
            when (val action = command.action) {
                SlashAction.MODEL -> onModels()
                SlashAction.STOP -> chat.stop()
                null -> Unit
                else -> onCommand(action)
            }
        }
    }
    SlashMenu(commands, onPick = runCommand)
    val pickFiles = platform().rememberFilePicker { attached = (attached + it).distinctBy(Attachment::uri) }
    val dictation = platform().rememberDictation { heard -> onText(listOf(text.trimEnd(), heard).filter { it.isNotBlank() }.joinToString(" ")) }
    val canSend = text.isNotBlank() || attached.isNotEmpty()
    val keyboard = androidx.compose.ui.platform.LocalSoftwareKeyboardController.current
    val focusManager = androidx.compose.ui.platform.LocalFocusManager.current
    // Sending ends typing: the keyboard closes so the answer has the screen. A real keyboard stays ready.
    val submit = {
        if (canSend) {
            chat.send(text.trim(), attached)
            onText("")
            attached = emptyList()
            if (!enterSends) {
                echo = text
                keyboard?.hide()
                focusManager.clearFocus()
            }
        }
    }

    Column(Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, top = 4.dp, bottom = 10.dp).glass(AuraShape.Composer).padding(12.dp)) {
        if (attached.isNotEmpty()) {
            AttachmentRail(
                attached,
                onRemove = { attached = attached - it },
                modifier = Modifier.padding(bottom = 8.dp),
            )
        }
        Box(Modifier.fillMaxWidth().heightIn(min = 28.dp, max = 140.dp).padding(horizontal = 6.dp)) {
            if (text.isEmpty()) {
                Text(
                    when {
                        dictation?.listening == true -> "Listening…"
                        running -> "Add something to the task"
                        else -> "What can I do for you?"
                    },
                    style = AuraType.body,
                    color = aura.secondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            BasicTextField(
                // Text set from outside (the / menu, dictation, a sent message) puts the cursor at its end.
                value = if (field.text == text) field else TextFieldValue(text, TextRange(text.length)),
                onValueChange = {
                    if (it.text != echo) {
                        field = it
                        onText(it.text)
                    }
                },
                modifier = Modifier.fillMaxWidth().focusRequester(focus).onFocusChanged { state -> if (state.isFocused) echo = null }.semantics { contentDescription = "Message" }.onPreviewKeyEvent { event ->
                    // Enter also ends a word being composed (Japanese, Chinese); that one is not for sending.
                    val sends = enterSends && (event.key == Key.Enter || event.key == Key.NumPadEnter) && !event.isShiftPressed && field.composition == null
                    if (sends && event.type == KeyEventType.KeyDown) submit()
                    sends
                },
                textStyle = AuraType.body.copy(color = aura.label),
                cursorBrush = SolidColor(aura.label),
                maxLines = 6,
                keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
                    capitalization = androidx.compose.ui.text.input.KeyboardCapitalization.Sentences,
                    imeAction = androidx.compose.ui.text.input.ImeAction.Send,
                ),
                keyboardActions = androidx.compose.foundation.text.KeyboardActions(onSend = { submit() }),
            )
        }
        Row(Modifier.padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            ComposerButton(Icons.Rounded.Add, "Attach a file") { pickFiles() }
            // The model name takes what is left and shortens first; the buttons keep their 44dp.
            Box(Modifier.weight(1f)) { ModelChip(chat, onModels) }
            dictation?.let { ComposerButton(if (it.listening) Icons.Rounded.Stop else Icons.Rounded.Mic, if (it.listening) "Stop dictation" else "Dictate", active = it.listening, onClick = it::toggle) }
            Spacer(Modifier.width(4.dp))
            when {
                running && text.isBlank() -> RoundButton(Icons.Rounded.Stop, "Stop", onClick = chat::stop)
                canSend || onVoice == null -> RoundButton(Icons.Rounded.ArrowUpward, "Send", enabled = canSend, onClick = submit)
                else -> TalkButton(onVoice)
            }
        }
    }
}

/**
 * The `/` menu: the commands matching what is typed, on glass just above the composer.
 * - Contract: draws nothing when [commands] is empty; six rows show and the rest scroll.
 */
@Composable
private fun SlashMenu(commands: List<SlashCommand>, onPick: (SlashCommand) -> Unit) {
    if (commands.isEmpty()) return
    val aura = LocalAura.current
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp)
            .glass(AuraShape.Card).heightIn(max = (6 * 56).dp)
            .verticalScroll(rememberScrollState()).padding(vertical = 6.dp),
    ) {
        commands.forEach { command ->
            Row(
                Modifier.fillMaxWidth().heightIn(min = 56.dp)
                    .clickable(onClickLabel = command.hint, role = Role.Button) { onPick(command) }
                    .padding(horizontal = 18.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(command.name, style = AuraType.headline, color = aura.label, modifier = Modifier.widthIn(min = 72.dp))
                Spacer(Modifier.width(12.dp))
                Text(command.hint, style = AuraType.footnote, color = aura.secondary, modifier = Modifier.weight(1f), maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

@Composable
private fun ComposerButton(icon: ImageVector, label: String, active: Boolean = false, onClick: () -> Unit) {
    val aura = LocalAura.current
    Box(
        Modifier.size(44.dp).clip(CircleShape).background(if (active) aura.well else Color.Transparent)
            .clickable(onClickLabel = label, role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, contentDescription = label, tint = aura.label, modifier = Modifier.size(22.dp))
    }
}

/** Send or stop: a filled circle in the accent. */
@Composable
private fun RoundButton(icon: ImageVector, label: String, enabled: Boolean = true, onClick: () -> Unit) {
    val aura = LocalAura.current
    Box(
        Modifier.size(44.dp).clip(CircleShape).clickable(enabled = enabled, onClickLabel = label, role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Box(Modifier.size(38.dp).clip(CircleShape).background(if (enabled) aura.accent else aura.well), contentAlignment = Alignment.Center) {
            Icon(icon, contentDescription = label, tint = if (enabled) aura.onAccent else aura.tertiary, modifier = Modifier.size(20.dp))
        }
    }
}

/** Talk with AURA: the mark in a filled circle, opening the voice overlay. */
@Composable
private fun TalkButton(onClick: () -> Unit) {
    val aura = LocalAura.current
    Box(
        Modifier.size(44.dp).clip(CircleShape).clickable(onClickLabel = "Talk with AURA", role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Box(Modifier.size(38.dp).clip(CircleShape).background(aura.label), contentAlignment = Alignment.Center) {
            AuraMark(size = 22.dp, tint = aura.canvas)
        }
    }
}

/** The model in use, as a chip that opens the model sheet. */
@Composable
private fun ModelChip(chat: ChatState, onClick: () -> Unit) {
    val aura = LocalAura.current
    val models by chat.models.collectAsState()
    val selected = models.firstOrNull { it.selected }
    // One pill, two taps: the name opens the model list, the level opens the thinking menu.
    Row(Modifier.heightIn(min = 44.dp).clip(AuraShape.Pill), verticalAlignment = Alignment.CenterVertically) {
        Text(
            selected?.model?.substringAfterLast('/') ?: "Set up a model",
            Modifier.weight(1f, fill = false).clip(AuraShape.Pill)
                .clickable(onClickLabel = "Choose the model", role = Role.Button, onClick = onClick)
                .padding(start = 8.dp, end = 4.dp, top = 12.dp, bottom = 12.dp),
            style = AuraType.footnote,
            color = aura.label,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        ThinkingLevel(chat)
        Icon(Icons.Rounded.KeyboardArrowDown, contentDescription = null, tint = aura.secondary, modifier = Modifier.size(18.dp))
    }
}

/**
 * How hard the model thinks, as a word beside the model name, opening a menu of the levels this
 * model accepts. Not drawn for a model without a thinking control.
 */
@Composable
private fun ThinkingLevel(chat: ChatState) {
    val aura = LocalAura.current
    val thinking by chat.thinking.collectAsState()
    val state = thinking ?: return
    var open by remember { mutableStateOf(false) }
    Box {
        Text(
            shortLabel(state.current),
            Modifier.clip(AuraShape.Pill)
                .clickable(onClickLabel = "Choose how hard AURA thinks", role = Role.Button) { open = true }
                .padding(horizontal = 4.dp, vertical = 12.dp),
            style = AuraType.footnote,
            color = aura.secondary,
            maxLines = 1,
        )
        androidx.compose.material3.DropdownMenu(
            expanded = open,
            onDismissRequest = { open = false },
            containerColor = aura.surfaceStrong,
            shape = AuraShape.Inner,
        ) {
            Text("Thinking", Modifier.padding(start = 16.dp, end = 16.dp, top = 6.dp, bottom = 4.dp), style = AuraType.caption, color = aura.secondary)
            state.levels.forEach { level ->
                androidx.compose.material3.DropdownMenuItem(
                    text = {
                        Column {
                            Text(ThinkingSupport.label(level), style = AuraType.body, color = aura.label)
                            Text(thinkingHint(level), style = AuraType.footnote, color = aura.secondary)
                        }
                    },
                    trailingIcon = {
                        if (level == state.current) Icon(Icons.Rounded.Check, contentDescription = "Selected", tint = aura.label, modifier = Modifier.size(18.dp))
                    },
                    onClick = {
                        chat.setThinking(level)
                        open = false
                    },
                )
            }
        }
    }
}

/** The level in four letters or fewer, so the composer row never truncates. */
private fun shortLabel(level: ReasoningLevel): String = if (level == ReasoningLevel.MEDIUM) "Med" else ThinkingSupport.label(level)

private fun thinkingHint(level: ReasoningLevel): String = when (level) {
    ReasoningLevel.DEFAULT -> "The model decides"
    ReasoningLevel.OFF -> "Fastest, no reasoning"
    ReasoningLevel.LOW -> "Quick reasoning"
    ReasoningLevel.MEDIUM -> "Balanced"
    ReasoningLevel.HIGH -> "Deepest, slowest"
}

private val BULLET = Regex("""^\s*(?:[-*•]|\d+[.)])\s+(.*)$""")

/**
 * Text as the model writes it: paragraphs, "- " and "1." lists, "#" headings, `**bold**` and
 * ``` code blocks, each with its own copy button.
 * - Contract: anything else is shown as written. This is not a markdown renderer.
 */
@Composable
fun RichText(text: String, style: TextStyle, color: Color, modifier: Modifier = Modifier) {
    val aura = LocalAura.current
    Column(modifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        blocks(text.trim()).forEach { block -> if (block.code) CodeBlock(block.text, style) else Prose(block.text, style, color) }
    }
}

@Composable
private fun Prose(text: String, style: TextStyle, color: Color) {
    val aura = LocalAura.current
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        text.trim().lines().forEach { raw ->
            val line = raw.trimEnd()
            val bullet = BULLET.find(line)
            when {
                line.isBlank() -> Spacer(Modifier.height(4.dp))
                bullet != null -> Row {
                    Text("•", Modifier.width(18.dp), style = style, color = aura.secondary)
                    Text(inline(bullet.groupValues[1]), style = style, color = color)
                }
                line.startsWith("#") -> Text(inline(line.trimStart('#', ' ')), style = style.copy(fontWeight = FontWeight.SemiBold), color = color)
                else -> Text(inline(line), style = style, color = color)
            }
        }
    }
}

private fun inline(text: String): AnnotatedString = buildAnnotatedString {
    text.replace("`", "").split("**").forEachIndexed { index, part ->
        if (index % 2 == 1) withStyle(SpanStyle(fontWeight = FontWeight.SemiBold)) { append(part) } else append(part)
    }
}

/** Sent by the "Keep going" button; the thread still holds the task and what was done. */
private const val KEEP_GOING = "Keep going from where you stopped."
