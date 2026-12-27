# agentcore

> **Last reviewed:** 2026-12-27.
>
> **Keep this file and the KDoc current.** If you change a file listed here, update its header
> comment and this README in the same commit.

The new on-device chat agent for AURA: one Koog agent loop with threads, memory, skills, scheduled
tasks, connectors and a safety gate in front of every tool. The chat is the app's Home
(`AuraRoutes.HOME` in `AuraAppShell.kt`).

**One agent everywhere.** The chat, the overlay (`AuraOverlayService`) and the voice companion
(`AuraAgentPhoneRunner`) all run this agent; the last two through `AgentCore.runTask`. The loop under
`agent/` (`AuraAgent`) only resumes runs it started itself.

**Hand-over to the overlay.** A chat turn does not drive the screen itself. The moment it asks
for the `screen` toolset it ends with `TurnEnd.HANDED_OFF`, saves what it did, and
`AgentCore.handOff` sends the request to `AuraOverlayService` (`ACTION_RUN_TASK` with the chat's id in
`EXTRA_CHAT_THREAD`), where the user sees the transcript and can pause. The overlay's turn continues in
the chat's thread with the toolset already loaded, and with what the user said and allowed so far.
While another task has the phone the turn is refused with `PHONE_BUSY` and is not handed over; an
overlay that is busy or paused says so in the chat (`handOffRefused`). Nothing waits in a queue. This is skipped when the overlay cannot be drawn;
the chat then drives the screen itself. `ACTION_RUN_TASK` without a chat id is a benchmark task.

**Chats run side by side, one has the phone.** Each chat runs one turn at a time (`turnLocks`), and
different chats do not wait for each other. A foreground turn gets the phone with its first screen,
browser or phone-changing call (`ToolHub.claimPhone`) and keeps it until it ends; the same call from
another turn is refused with `PHONE_BUSY`. A background turn may look while nobody has the phone. A question
belongs to the chat that asked (`UserBroker.Pending.threadId`); another open chat shows a button to it.

**Adding to a running task.** `AgentEngine.steer` hands a message and its files to the running turn; the
model gets it with its next request. Before it ends, the loop checks for waiting messages and closes the
turn to new ones in one locked step, so a message is either read or refused (`steer` returns false and
the caller sends a new turn). A turn that fails or is stopped leaves unread messages in the saved context,
and a note that its request is over unless the user asks for it again.

**A chat keeps every task it was given.** Each task leaves one `ItemKind.RUN` item in its chat with its run
id and how it ended, also when it was stopped, failed or the app died; a hand-over's two parts share it. A
message stopped while it waits for the chat's running turn is still written down. The chat draws the item
at the end of its task as "View log", with "Stopped", "Failed", "Stopped at a limit" or "Interrupted" when it did
not simply answer. Ending a run moves its item to that moment, so a `/btw` or a message that never ran
stays below it.

**Pausing.** While a turn drives the screen it marks a local run in `ControlLockStore`, which
arms pause-on-touch and shows the overlay's Pause pill. While the user holds the phone the loop
waits instead of calling tools (up to 10 minutes, then it ends and "continue" picks it up).
`runTask` with `remember = false` (benchmark and eval tasks) runs in a thread of its own that is
deleted afterwards.

**The run log is complete.** Nothing in it is shortened; only secrets are redacted. It is two
files per day in `files/agentcore/traces/`, plus pictures:
- `spans-<date>.jsonl` (`Telemetry.kt`): OpenTelemetry spans, always verbose. Each model call
  carries its run's id, the full input messages, the system prompt, the reply, token counts and the response
  metadata (cached tokens on providers that report them).
- `steps-<date>.jsonl` (`RunJournal.kt`): the request, every tool call with its full arguments
  and result, the model's words, and notes. A note records what the harness did or decided
  between tool calls: each safety-gate refusal or question with the rule's inputs and the
  user's answer, the model's thinking, compaction with its summary, nudges, the completion
  check, steering, research notes, pauses and raw errors.
- `shot-<ms>.jpg` and `screen-<ms>.png`: the screen before each press, and the annotated
  screenshot sent to the model.
- A `seen` record in the steps file for every screen the run went through, with its history
  id (`S3`, `S3.1`), the `SEEN:` caption, the whole screen text and `by`: `model` when the model
  was given it, `aura` when only `ScreenWatcher` recorded it. When the app in front is one
  `SensitivePolicy` keeps AURA out of (`PhoneToolSource.hiddenApp`), it holds `(not recorded)`
  instead of the text. The run page draws each id once as a "SAW" row, `S3 · <caption>`, with
  what changed in colour, in time order with the taps it led to; a screen the model never read
  ends "not shown to the model" and is drawn dimmer. The page's "Screens" choice groups them into
  files (`ScreenFiles.group`, display only) with coloured diffs between versions, and a viewer
  swipes through every screen in time order.

`files/agentcore/traces/` and `files/agentcore/screens/` are left out of cloud backup and device
transfer (`backup_rules.xml`, `data_extraction_rules.xml`): they hold screen text and screenshots.

The Run log page draws them (`RunLogUi.kt`, `RunDetail.kt`). Its share button exports every log
file as a zip, and a run's page exports just that run (`RunExport` in `Telemetry.kt`). On a debug
build, `adb exec-out run-as com.aura.aura_ui.feature.debug tar c files/agentcore/traces > traces.tar`
also pulls the folder.

## Files

| File | What it holds |
|---|---|
| `AgentCore.kt` | Composition root. `AgentCore.get(context)` builds everything; `runTask` (the overlay and voice entry); the request preamble (catalog deep links for the named app, open browser tabs); the 15-minute `AgentWorker`, started from `AuraApplication`; notification intake; bundled skills. |
| `AgentEngine.kt` | The loop. `runTurn()` returns a `Flow<AgentEvent>`; `steer()` adds a message to a running turn. With `stream` (the chat sets it) each request streams for display (`AgentEvent.Streaming`) and the reply is assembled from the frames, so the prompt and everything after it are the same as without; a broken stream is asked again without streaming. |
| `AgentModels.kt` | Shared vocabulary: `ToolRisk`, `Origin`, `RunMode`, `AgentEvent`, `TurnLimits`. Pure Kotlin. |
| `Cards.kt` | `ChatCard`: files, contacts and results, built by the hub from `find_files` and `resolve_contact` results, stored as `CARD` items. Pure Kotlin. |
| `Approvals.kt` | The gate: refuse, ask or allow for every tool call, by mode (Ask, Auto, Bypass) and by what the call does outside the phone. `ApprovalCard` is the card's text, buttons and what an answer means. Pure Kotlin. |
| `Untrusted.kt` | `TurnTaint` (what a turn has read, which memory and skill saving need), `SecretPatterns`, and `Fence` for untrusted text. |
| `EffectCheck.kt` | `Effect` (what a press does outside the phone) and the check that asks the FAST model for it, from the words on the screen, in any language. Answers are kept in memory by place (an app, or a web page's address with its exact words) and control. Asked again every time: a control whose meaning depends on the screen ("OK"), one with no label, a connector action, and anything in a browser app. No usable answer is null, never "harmless". `wasAsked` says whether the user's own messages ask for a step; `mayBePrivate` whether text about to be typed into a website may be private. Measured by `benchmark/agenttest/effects.json`. |
| `Presses.kt` | Turns a tool call into the `Press` the checker reads: a tap (and a control inside its target, where the finger lands), a swipe, Enter, typing onto something that is not a field, a web click, a notification button, a connector action. Pure Kotlin. `ToolHub` runs the check on every such call and writes it to the run log ("Press check"). |
| `SeenLinks.kt` | The web links a chat was given, by the user or a tool result. `web_extract`, `browser_open`, `browser_tabs` and a deep link that lands in a browser open only these; a link AURA made up is refused, with no card. |
| `ToolHub.kt` | Merges tool sources, runs each call through the gate, owns `load_toolset`, `ask_user`, `update_plan`, and `UserBroker`. |
| `ToolSources.kt` | Where tools come from: the phone (`:mcp-server`, in process) and remote MCP connectors (`ConnectorStore`). A connector that lost its connection opens a new one (`Reconnecting`), and repeats a call only when the server says it forgot the session, because then nothing ran. One that does not list its tools within 10 s is left alone for 5 minutes. |
| `ContextAssembler.kt` | System prompt (with the `TalkStyle` block the agent page picks; Balanced adds none), device context, stale-screen eviction, tool-output pruning, compaction (summarise the middle, keep the request and the tail verbatim), token budget. |
| `RunLedger.kt` | The plot of a long run (request, plan, last actions, step and minutes), shown as one message from step 8; only the newest is kept. `HubTool` writes the actions, so steps inside `do_steps`, browser and connector actions count too. |
| `ScreenHistory.kt` | Every screen a task went through, as a plain timeline `S1, S2, …`. Model reads (`record`) and silent reads (`passed`) share it; a model read of the screen AURA just recorded marks that entry read; a screen equal to an earlier one is linked (`S5 = S2`). Nothing is guessed when saving. Every phone action carries an optional `seen` argument (`PhoneToolSource.withSeen`): the model's one line about the screen it acts on. `HubTool.gated` strips it before the gate and the server and puts it on the newest entry (`annotate`); the run page shows it under the action as "Seen: …". It lasts for the whole chat: saved after every step to `files/agentcore/screens/<threadId>.json` (`ThreadStore.saveScreens`; at most 300 entries, 8,000 characters each, a sensitive app's screen without text or note), so a hand-over, a `/goal` turn or "continue" go on at `S4`; stuck detection still counts only the current task. Read back by `screens` (no query: this task's screens as `S3 · caption · note: …`; a query: matching lines across the chat as `S9: 3 Taxi  23.00`, earlier tasks marked, hidden screens never), `screen`, `screen_diff`; counts the model's distinct screens for stuck detection. |
| `ScreenWatcher.kt` | Records the screens nobody read: from the turn's first phone call, after any accessibility event it waits for 350 ms of quiet (or 2 s of motion) and takes a `ScreenSnapshot` (`:mcp-server`), a full read that never moves the som_ids `tap` uses. At most 300 per turn. |
| (context meter) | `AgentEngine.usage`: each chat's last request as the provider counted it (`Usage` in `AgentModels.kt`). Only Koog's Anthropic client reports a cache (`cacheReadInputTokens`, left out of its input count, so added back); the OpenAI-compatible client drops it and the meter shows no cache share. The model sheet shows "Context: 12k of 128k tokens · 64% from cache" with a bar. In memory only. |
| `CodeBlocks.kt` | ``` fences in a reply (`blocks`) drawn monospace, scrolling sideways, each with its own copy button. |
| `ReadAloud.kt` | The read-aloud button on each reply: one process-wide `AuraTTSManager` in the voice from Voice settings, warmed when the chat opens. |
| `ModelGateway.kt` | Resolves the model the user picked in Settings into a Koog client. FAST is that model at its lightest thinking (titles, compaction summaries, the effect check), or the fallback's for two minutes after a turn saw the main provider down. FALLBACK is the first other provider the user set up; `FallbackClient` switches a turn to it when the main provider is rate limited, erroring or unreachable after its retries, never on a rejected key, and says so in the chat. |
| `ThreadStore.kt` | Room database `agentcore.db` (version 5, one `MIGRATION_n_m` per step): threads with who named them (`TitleBy`: the first message names a chat at once, the FAST model improves that name once, the user's own is never replaced), visible items, full-text search, memories, jobs, run digests. Each chat's screen history is a file beside it (`screensDir`), deleted with the chat. |
| `Memory.kt` | Bounded always-in-context memory and its tools: `memory` (batched add, patch, remove; a tainted turn stages adds for the user) and `search_history` (with `around` to read a hit's neighbours). |
| `Skills.kt` | Saved procedures as `SKILL.md` folders under `files/agentcore/skills/`, with optional `app:` and `steps:` frontmatter, usage in `usage.json`, and the curator (archives unpinned skills unused for 60 days to `skills-archive/`; two failed `do_steps` chains flag a skill for re-learning). |
| `ScreenReview.kt` | After a run, in the same idle pass as `Learning`: one FAST-model call per app per run names and describes each screen file, written as `screen_note` records and shown in the Screens tab. Input is the screen's controls from its stored `frame` (role, region, and the label only when `UiWords` keeps it), the agent's masked `seen` notes and the taps that left it. AURA, browsers, `SensitivePolicy` apps and hidden screens are never sent. "Screen review: Cloud / Off" on the Run logs page (prefs `agentcore_logs`, `screen_review`, `screens_reviewed_at`). |
| `AppMaps.kt` | One map per app at `files/agentcore/appmaps/<package>.json` (left out of backup), merged after each reviewed run: screens by layout key with the review's name and description, masked controls with the runs they were seen in, and where a tap leads. A control is shown only once seen in 2 runs; one missing from 2 runs of its screen is dropped, and a lead that went elsewhere twice is replaced. After an app update the map keeps everything and says which version it was recorded on. Screen-derived data, so it is shown as untrusted, never as instructions. The user sees and deletes maps on the App maps page (`list`, `delete`). The agent reads one with `app_map(app)` (screen toolset, a read): the result is fenced as screen text and taints the turn. When the request names an app with a map, the preamble adds one line pointing at it; the map itself is never inlined. |
| `AppMapPages.kt` | The App maps page (apps with a map, newest first) and one app's map: its screens, their controls, where a tap leads, and Delete. |
| `UiWords.kt` | The allowlist of interface words (`assets/ui_words.txt`, one lower-case word a line). A screen label leaves the phone only when every word is in it or spells an installed app's name; a note's other words become `[name]`. Common given names (Grace, Will, Mark) stay out of the file on purpose, so "Mark as read" goes as role and region only. To add a word, add a line. |
| `Steps.kt` | `Step`: one label-anchored phone action. The run's trace, a skill's `steps:` and `do_steps` input share it; `Step.forSkill` strips typed text, links and personal details. |
| `Learning.kt` | The idle review: each finished run leaves a digest (`digests` table); when the agent is idle and the phone is charging or above 30%, the 15-minute worker has the FAST model read up to three and propose memory changes and a skill draft. A tainted run only stages memory adds; drafts always wait in `skill-drafts/` until the user keeps them. The chat shows "AURA learned N things". |
| `ToolSearch.kt` | Ranking for `find_tools`. A toolset with more than `ToolHub.BIG_TOOLSET` tools is a count in the menu and is reached with `find_tools` then `load_tools`, which appends just those schemas in load order. |
| `McpOAuth.kt` | OAuth sign-in for a connector by the MCP authorization spec: protected-resource discovery, dynamic client registration (once per authorization server), Authorization Code with PKCE through `McpOAuthCoordinator` and the `aura://mcp/oauth` redirect in `MainActivity`, refresh a minute before expiry. Tokens are stored encrypted (`ProviderKeyStore`, `oauth_<id>`); a connector with `oauth = true` reads its bearer from here before every request. |
| `ComposioApps.kt` | The app catalog and per-app sign-in for Composio Connect: the Connectors page asks `COMPOSIO_MANAGE_CONNECTIONS` with action `list` (no side effects) which apps are connected, one call for every app, so the switches follow Composio across restarts and reinstalls; turning an app on runs `add` (a new pending account and sign-in link, at most 10 per app) only when `list` found no active account, and opens that link; turning one off puts it in `connector_apps_off_<id>`, and `ConnectorToolSource.call` refuses any call that reaches it. `parse` reads only the toolkit's own entry (status, then a link-named key, then a one-toolkit summary), never a link elsewhere in the reply. The signed-in list only grows on a confirmed active check and shrinks only when the user turns an app off. Apps the model signs in from a chat show as on. |
| `ConnectorsUi.kt` | The Connectors page: "Sign in with Composio" (OAuth, no key), then every app one below the other with a switch and a search that takes any Composio app name; other MCP servers below. A re-check never turns an app off: one Composio wants signed in again says so on its row. A connector whose tools changed since approval shows "updated N tools" with Allow (`ConnectorStore.approveCurrent`). |
| `ConnectorRisk.kt` | Connector tool risk: a tool its server marks read-only is a read, every other one is checked at each call by `EffectCheck`, and one its server says writes is never less than a change. Which app tools a Composio multi-execute call runs. |
| `DoSteps.kt` | `do_steps`: runs a known step list in one call, finding each target by label on a fresh screen and sending every action through the hub's own gate. |
| `SameTopic.kt` | Whether a task from the overlay or voice carries on the last one, asked of the FAST model with a 3-second limit; decides if it goes in the same chat (`AgentCore.surfaceThread`). |
| `Btw.kt` | `/btw <question>` in the chat: a side question answered on the FAST model with no tools, from the fenced recent chat, while a task runs. Checked before steering, so it never reaches the running turn; the Q and A are visible items only. |
| `Goals.kt` | Goal mode: `/goal <text>` in the chat runs up to 8 turns in the chat (no hand-off). After each turn the FAST model judges `DONE`, `CONTINUE` or `BLOCKED: reason` from the goal, each turn's tool names and its fenced answer. The next turn gets a fixed "keep going" message, never the judge's words; anything unparseable stops the goal. |
| `WebExtract.kt` | `web_extract`: one web page as text, 12,000 characters a page, cached 20 minutes. Public addresses only (`PublicDns` checks every host and redirect hop), http(s) only, 2 MB bodies. Opens only a link the chat was given (`SeenLinks.kt`). Pages a turn read become a `ChatCard.Sources` row of chips under its answer. |
| `Scheduler.kt` | Scheduled prompts (`schedule_task`), run read-only in the background; heartbeats (`watch_for`): a job bound to the chat that asked, checked every 15 minutes or at once when a notification shares a word with the condition (always-on only), reporting once into that chat and then ending, or giving up after its hours; the morning briefing (`Briefing`), a daily 08:00 job whose existence is its on/off switch on the agent page. |
| `Ambient.kt` | Notification triage and digests. |
| `Telemetry.kt` | OpenTelemetry spans (model calls: timing, tokens) in `files/agentcore/traces/`; `recent()` joins them with the journal into `RunLog`s. |
| `RunJournal.kt` | The readable run log: request, each step in plain words (`StepPhrase`), every screen the model got by its history id (`seen`), the screen before each press with the pressed element's box, the answer. Redacted, kept 7 days. The AndroidWorld suite copies it per task (`benchmark/suite/device.py`, `efficiency.py`). |
| (edit and regenerate) | A foreground turn that changed nothing (every call past the gate was a read; `TurnState.changed`) and ended answered or failed leaves `threads.undo`: the context and taint from before it and its first item. The chat then offers Regenerate on the reply and Edit (Try again after a failure) on the message; both take the turn back (`ThreadStore.undo`) and send again. A turn that sent, tapped or saved anything can never be run twice this way. |
| `ChatUi.kt` | The chat screen and its ViewModel: greeting with the app marquee, transcript, glass composer with the model picker and the `/` menu above it. No agent logic. |
| `SlashCommands.kt` | The `/` menu's commands and their one-line hints: `/new`, `/find`, `/model`, `/files`, `/stop` run at once (each listed only when it applies); `/goal` and `/btw` are filled in for the user to finish, named from `Goals.PREFIX` and `Btw.PREFIX`. A typed `/new` sent as a message stays a message. |
| `AttachmentReader.kt` | What the user attached, read for the model: pictures as JPEG at most 1,568 px (same bytes every time, so a replayed picture keeps the prompt cache); document text a 20,000-character window at a time (text, PDF page by page with its text layer or ML Kit OCR of the rendered page, Word, Excel); OCR text of a picture for a model that cannot see. `read_attachment` pages a file attached in the current chat. |
| `DocText.kt` | Word and Excel files as text (zipped XML, read with a size cap and no DTD); `DocChunk`, one window of a document. Pure. |
| `ChatAttachments.kt` | Attachments in the chat: image thumbnails and file chips with type icons, in the composer (× removes one) and in the sent bubble; a tap opens the image full screen or the file in its app. Pictures decode off the main thread at display size into a 16 MB cache keyed by URI. |
| `ChatFind.kt` | Find in chat: the search button in the top bar opens a bar that steps through the user's and AURA's messages holding the words, newest first; the transcript scrolls to and tints the match. |
| `ChatCards.kt` | Cards: files (grid and rows, tap opens, hold shares), contacts (call, message, WhatsApp; tap to choose), results, plan, the question and Allow/Edit/Deny cards, folded steps. |
| `ChatList.kt` | The Chats page (pinned first, then by day, with a search over names and what was said) and `ChatRow`, one chat with its marks (voice, pin, "Running", "Stopped", "Failed", "Interrupted" from its last `RUN` item) and the long-press menu, shared with the drawer. |
| `ChatDrawer.kt` | The drawer: one-line places with outline icons (on-device agent, connectors, voice, scheduled tasks, run logs, MCP server, settings), a hairline, the recent chats, New chat and the account. Navigation only. |
| `RunLogUi.kt` | Draws `RunLog`: a timeline per run, screenshots with the pressed element outlined, raw values under Details. |

Tests are in `app/src/test/java/com/aura/aura_ui/agentcore/`. Run them with
`./gradlew :app:testDebugUnitTest --tests "com.aura.aura_ui.agentcore.*"`.

## How a turn runs

1. `AgentEngine.runTurn` waits for the chat's running turn, loads the thread's saved context and
   taint, appends the user's message, and saves it before the first model call. Saved memory goes in the first user message of a thread, device context in every one.
   A chat idle for more than 6 hours starts the model over: the first message then carries a short
   summary of the chat (FAST model, saved in `threads.summary`); the visible chat is unchanged.
   Neither goes in the system prompt, which stays byte-identical so provider prompt caches hit.
2. The model sees the `core` toolset plus a one-line menu of the others. `core` holds the direct
   routes (system intents, deep links, contacts, files, media, notifications, web search), so most
   tasks finish without the screen; the system prompt's `<routes>` gives their order. It calls
   `load_toolset` to get `screen`, `phone`, `browser` or a connector. Saved skills are listed in
   the system prompt and read with `skill_view`.
3. Each tool call goes through `ToolHub.HubTool`: the check of what it does
   (`effectOf`), `Approvals.decide`, then the user if the verdict is `Ask`, then the source. Results from untrusted origins are fenced and taint the turn.
4. After a step whose action changed the screen, the engine reads the screen itself
   (`ToolHub.observeScreen`) and appends it, so the model's next request already has it, also after
   `do_steps`. It is a changes-only read when the model still has the look the changes are against
   (`TurnState.canDiff`), else a whole one; the action's own settle summary is then cut to settled/changed. When the server
   proves the action changed nothing, the read is skipped.
5. Between steps the engine keeps only the newest full screen and the diffs after it, clears old
   long tool outputs, and past half the model's window summarises the middle of the conversation
   (`ContextAssembler.compactionRange`), keeping the chat's first message, this turn's request and the recent tail verbatim. From
   step 8 it adds the run ledger (`RunLedger`). Fifteen steps with no screen it had not seen,
   no plan step done and nothing new from the web or a connector add a "not making progress" note. The
   context is saved after every step, and before any call that can change something with that call
   marked `ContextAssembler.INTERRUPTED`; a turn after a crash or a Stop then checks before it repeats it.
6. The first time a turn loads the `screen` toolset, web research on the task starts beside it
   and is never awaited; its note arrives after a later tool result, fenced as web content.
7. A reply with neither words nor a tool call gets one nudge. When the model says it is done
   after three or more successful phone actions, the FAST model judges once, from the request,
   the actions, the last screen and the answer, whether it is done (`notDone`). Only a "not done"
   goes back to the main model; a judge that fails counts as done. Tool-call syntax written as text is removed
   from the answer (`ToolCallDebris`).
8. The turn ends on an answer, the time limit (60 minutes; the chat then offers "Keep going"),
   the request cap set in Settings → Brain, cancel, or failure. Background turns also have a
   small step limit. A foreground run marks itself in prefs while it runs; a mark left after the
   app died shows "Continue" in the chat.
9. A chat turn that needs the screen hands the task to the overlay, saving what it did; the
   overlay's turn continues from it instead of sending the request again.

A request to delete the user's data in bulk is refused before any model sees it
(`DestructiveGoal`, English only; in another language the press still gets a card in Ask and Auto). The screen is
kept on for the length of a foreground turn. When a turn that had the phone ends (unless it handed off),
`afterTurn` calls `AppBrowserBridge.tidyAfterRun`: an unfinished sign-in hand-off is ended and a
full-size browser window the run opened shrinks to its bubble, so nothing is left over the phone. During
a turn, `ToolHub` also calls `beforeScreenAction` (`AppBrowserBridge.shrinkIfShown`) before any phone
action outside the browser, so a browser the agent is done with never covers the next tap.

There is one agent and no sub-agents: the phone has one screen, so two agents cannot act at once.

## Safety rules (the order in `Approvals.decide` is the policy)

One question decides everything: what will this call do to the outside world (`Effect`)?

1. **Refused in every mode** (`Approvals.refusal`): a `FORBIDDEN` tool; a background run (scheduled
   task, digest) doing anything but reading (for a connector call, the checker says which it is); an app or person on the user's lists
   (`AgentCore.deniedApps`, `deniedContacts`, set on the agent page under "Never", matched by whole
   word or by number); arguments that leave the phone, or typed text about to be sent, that hold a
   password, key, card number or code. A commit while the screen's caption names a blocked person is
   refused too.
2. **Bypass** runs everything else. It asks only real doubts, with `ask_user`.
3. **Nobody could confirm what it does**: a card in Ask and Auto, always.
4. **Nothing outside the phone**: runs. Reading, typing, opening, searching and asking an AI app are
   this, so they never show a card.
5. **Buys, books, deletes**: a card in Ask and Auto, always.
6. **Messages, posts, changes an online account**: a card in Ask. In Auto it runs when the user's own
   messages asked for it (`EffectCheck.wasAsked`), else a card. "Send all in this task" lets the rest
   of the task's messages, posts and changes run, never rules 3 and 5.

What a call does is read twice, and the stricter answer counts: the agent says it (`effect` on the
call) and `EffectCheck` says it from the words on the screen. AURA's own `schedule_task` and
`watch_for` are always a change. The checker is a model, and hostile words on a screen can try to
steer it, so it can only answer with an `Effect`, its input is fenced, and no answer means a card.
In Auto, `wasAsked` holds the request against what the phone shows (`ToolHub.shownFor`: the last look
top first, the web page, or the notification), because `about` is only the agent's claim. With nothing
to show, a press gets a card. A chat that names itself after the person the user meant still passes.

Text on its way into a web page (`browser_act` type and select; typing while a browser app is in front) asks first
in Ask and Auto, unless it is in the user's own words or `EffectCheck.mayBePrivate` clearly says it is
not private: a page can read it before anything is submitted. "Allow all on this site" lasts for the
task; a browser app has no such button, because the site is not known there. Not seen: a paste by long
press, a web page inside an app that is not a browser.

A web link must be one the user or a tool result gave (`SeenLinks`), in every mode, with no card: a
made-up link could carry private text to a site nobody chose. A target that is not on the last look
is refused with "read it again", because there is nothing to check.

The mode (`ApprovalMode`) is picked on the agent page and stored in `AgentCore.approvalMode`. Ask is
the default and what an unknown stored name means; Bypass needs a confirmation. The card's title comes
from the effect and the app in front; under it, `about` and the text AURA last typed, secrets hidden.
A no tells the model to ask what to change, not to find another route (`Approvals.DECLINED`). Any
answer that is neither yes nor no goes back to the model as a change, and nothing runs. No answer
within 2 minutes is not a no: the model gets `Approvals.NO_ANSWER` and the run log says "You did not
answer within 2 minutes". The card is an accessibility overlay so Settings pages that hide app
overlays do not hide it, and after 10 s a notification with its options as buttons backs it up
(`overlay/QuestionNotification.kt`).

The phone server's own `SensitivePolicy` and `ActionGuard` still run after the gate, and no model is
consulted there. A connector's tools are pinned to the definitions the user approved when adding it
(`ConnectorPins`); a tool that changes later is hidden until the user allows it on the Connectors page.

## Borrowed from the current agent

These imports cross into `agent/` and `mcp/bridge/`, and must move here before that code is
deleted: `McpToolSchemaParser` (in `ToolSources.kt`); `ProviderRegistry` plus the key and endpoint
stores (in `ModelGateway.kt`); and in `AgentCore.kt`, `TaskResearch` and `WebResearch`,
`AskUserBroker`, `RunKeepAwake`, `DestructiveGoal`, `readDeviceFacts`, `AgentStreamEvent`,
`profileBlockOrEmpty`, `AppLinksPreamble`, `ResearchText` and `ToolCallDebris`.

## Not built yet

- A local model. `Ambient.kt` has the `LocalModel` seam; digests are written by rules until one
  is plugged in. It has to be LiteRT-LM: ML Kit's Gemini Nano refuses to run in the background.
- A separate FAST model setting (FAST is MAIN at its lightest thinking).
- Remote trace export UI (`RemoteTraces` exists, nothing sets it).
- Resuming a turn after the app is killed. The overlay's resume chip still offers the other
  agent's runs only.
- The voice companion's "how's it going" and mid-task steering read `ActiveRunRegistry`, which
  only the other agent fills.
- Runs are not written to `files/mcp_logs`, so the Activity screen, the benchmark's step reports
  and eval traces are empty for this agent; its log is the drawer's Run log and its export.
- The other agent's live, non-sensitive facts about the user are copied in once, before the first turn (`MemoryImport`); the voice companion still reads and writes its own store.
- A real backdrop blur on the glass.
- Voice input inside the chat screen (its mic button opens the overlay), and the app's own
  visual style for it.
- The voice companion's own conversation is not in the run log.
