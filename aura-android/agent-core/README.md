# agent-core

> **Last reviewed:** 2027-01-02. Update this file in the same commit as any change it describes.

The agent, with no Android in it. The Android app (`:app`) and the desktop app (`:desktop`) both run
this code, so a fix here reaches both. It is a plain Kotlin/JVM module: an Android import does not
compile.

How a turn runs and the safety rules are in
[`agentcore/README.md`](../app/src/main/java/com/aura/aura_ui/agentcore/README.md).

## What each app must give it
- **Settings:** a `KeyValueStore` (`AndroidStores.kt` in `:app`, `DesktopStores.kt` in `:desktop`).
- **Tables:** a Room database over the tables in `ThreadStore.kt` and `Scheduler.kt`, which hands out
  `AgentDao` (`AgentCoreDatabase` in `:app`, `DesktopDatabase` in `:desktop`). A schema change needs a version bump and a migration in both apps.
- **Files:** an `AttachmentReader`.
- **Tools:** `ToolSource`s, given to `ToolHub`. `AgentCore.kt` in `:app` and `DesktopCore.kt` in
  `:desktop` show the whole wiring. A phone reached from a computer comes through
  `BridgePhoneSource.kt` in `:desktop`, which gets the screen's controls in each result's `_meta` (`ScreenControlsJson`).
- **Where it runs:** a `Host`, which picks the system prompt's opening line and routes.
- **Logs:** `AuraLog.sink`; silent until it is set.

## Packages
| Package | What |
|---|---|
| `agentcore` | The agent; files below. |
| `agent` | `DestructiveGoal`: requests to wipe the user's data, refused before a run starts. |
| `agent.llm` | Providers: the catalog, clients, and per-provider wire fixes behind `ProviderRegistry`. |
| `voice.live` | A voice call with Gemini Live; files below. |
| `services` | `VoiceControl`: tells a spoken "stop" from a task such as "stop the music". |
| `agent.mcpbridge` | Tool schemas, connector sign-in helpers, and `McpEnvelopeText` (an MCP result's text for a reader). |
| `mcp.bridge` | `ProviderKeyStore` (keys and model choice), `CustomEndpointStore`, and `AppWebSearchBridge` (Tavily). |
| `agent.memory` | `EncryptedJsonStore`, and the scrubbers that keep personal details out of stored text. |

## Files in `agentcore`
| File | What |
|---|---|
| `AgentEngine.kt` | The loop. `runTurn()` returns a `Flow<AgentEvent>`; `steer()` adds a message to a running turn. With `stream` (the chat sets it) each request streams for display (`AgentEvent.Streaming`), beneath the normal request so tracing logs it, and the reply is assembled from the frames, so the prompt and everything after it are the same as without; a broken stream is asked again without streaming. |
| `AppCore.kt` | `AppCore`: what a shared screen may ask of its app, implemented by `AgentCore` (phone) and `DesktopCore` (PC). `AppCore.ask` is `AgentQuestion`: one read-only background turn in a temporary chat, deleted in any case, 90 s at most. `AgentChoices`: approval mode, talk style and the two "never" lists, for both apps. |
| `AgentModels.kt` | Shared vocabulary: `ToolRisk`, `Origin`, `RunMode`, `AgentEvent`, `TurnLimits`. Pure Kotlin. |
| `Transcript.kt` | What a chat's rows mean before they are drawn, for both apps: the order around a task's end, folded steps, `TaskState`, code fences. Pure Kotlin. |
| `Cards.kt` | `ChatCard`: files, contacts and results, built by the hub from `find_files` and `resolve_contact` results, stored as `CARD` items. Pure Kotlin. |
| `Approvals.kt` | The gate: refuse, ask or allow for every tool call, by mode (Ask, Auto, Bypass) and by what the call does outside the phone. `ApprovalCard` is the card's text, buttons and what an answer means. Pure Kotlin. |
| `Untrusted.kt` | `TurnTaint` (what a turn has read, which memory and skill saving need), `SecretPatterns`, and `Fence` for untrusted text. |
| `EffectCheck.kt` | `Effect` (what a press does outside the phone) and the check that asks the FAST model for it, from the words on the screen, in any language. Answers are kept in memory by place (an app, or a web page's address with its exact words) and control. Asked again every time: a control whose meaning depends on the screen ("OK"), one with no label, a connector action, and anything in a browser app. No usable answer is null, never "harmless". `wasAsked` says whether the user's own messages ask for a step; `mayBePrivate` whether text about to be typed into a website may be private. Measured by `benchmark/agenttest/effects.json`. |
| `EffectBench.kt` | Runs `EffectCheck` over `benchmark/agenttest/effects.json`, for the phone's debug receiver and `aura effects`. |
| `Presses.kt` | Turns a tool call into the `Press` the checker reads: a tap (and a control inside its target, where the finger lands), a swipe, Enter, typing onto something that is not a field, a web click, a notification button, a connector action. Pure Kotlin. `ToolHub` runs the check on every such call and writes it to the run log ("Press check"). |
| `SeenLinks.kt` | The web links a chat was given, by the user or a tool result. `web_extract`, `browser_open`, `browser_tabs` and a deep link that lands in a browser open only these; a link AURA made up is refused, with no card. |
| `LockedAgent.kt` | The agent of the locked phone: a short loop with the tools it is given and nothing else. After it read a page or a notification it can no longer call, search or read more in that reply. `LockedNotices` hides codes. The app builds its tools. |
| `ToolHub.kt` | Merges tool sources, runs each call through the gate, owns `load_toolset`, `ask_user`, `update_plan`, and `UserBroker`. |
| `PhoneTools.kt` | What the agent knows about the phone's tools: risk, toolset, where their results come from, whether one works or takes the screen (`drivesScreen`, `takesScreen`), and the `seen`, `effect` and `about` notes every action carries. Pure. |
| `Connectors.kt` | Remote MCP connectors as tool sources (`ConnectorStore`). A connector that lost its connection opens a new one (`Reconnecting`), and repeats a call only when the server says it forgot the session, because then nothing ran. One that does not list its tools within 10 s is left alone for 5 minutes; `ToolSource.trouble` tells the agent and the voice so. A request is sent once, never again by the network library, and each on a connection of its own (`sendsOnce`), because servers close idle ones unannounced; a call is given up on after two minutes and its error says the action may have happened (`answerWithin`). `ConnectorStore.idFor` is the one rule from a name to an id. Tool names a provider would refuse are changed for the model and back (`ToolNames`); the checker and the card read the server's own name. A key or sign-in goes only to the address it was given for. |
| `ConnectorDefinitions.kt` | Which of a connector's tools the agent gets, and in whose words: a tool the server only reworded keeps the definition the user approved; one with other inputs or marks waits for Allow. Pure. |
| `Abilities.kt` | What AURA can do, written from the live tools: the `<toolsets>` menu for the agent and the list for the voice (`AgentEngine.abilities`). Nothing in it is kept by hand per connector. |
| `ToolFace.kt` | A tool call as the user sees it: short name, service logo, app. Made from the whole arguments; carried by `AgentEvent.ToolStarted`. |
| `ContextAssembler.kt` | System prompt (with the opening and routes of the `Host` it runs on, and the `TalkStyle` block the agent page picks; Balanced adds none), device context, stale-screen eviction, tool-output pruning, compaction (summarise the middle, keep the request and the tail verbatim), token budget. |
| `RunLedger.kt` | The plot of a long run (request, plan, last actions, step and minutes), shown as one message from step 8; only the newest is kept. `HubTool` writes the actions, so steps inside `do_steps`, browser and connector actions count too. |
| `ScreenHistory.kt` | Every screen a task went through, as a plain timeline `S1, S2, …`. Model reads (`record`) and silent reads (`passed`) share it; a model read of the screen AURA just recorded marks that entry read; a screen equal to an earlier one is linked (`S5 = S2`). Nothing is guessed when saving. Every phone action carries an optional `seen` argument (`PhoneToolSource.withSeen`): the model's one line about the screen it acts on. `HubTool.gated` strips it before the gate and the server and puts it on the newest entry (`annotate`); the run page shows it under the action as "Seen: …". It lasts for the whole chat: saved after every step to `files/agentcore/screens/<threadId>.json` (`ThreadStore.saveScreens`; at most 300 entries, 8,000 characters each, a sensitive app's screen without text or note), so a hand-over, a `/goal` turn or "continue" go on at `S4`; stuck detection still counts only the current task. Read back by `screens` (no query: this task's screens as `S3 · caption · note: …`; a query: matching lines across the chat as `S9: 3 Taxi  23.00`, earlier tasks marked, hidden screens never), `screen`, `screen_diff`; counts the model's distinct screens for stuck detection. |
| `ScreenWatcher.kt` | Records the screens nobody read: from the turn's first phone call, after any accessibility event it waits for 350 ms of quiet (or 2 s of motion) and takes a `ScreenSnapshot` (`:mcp-server`), a full read that never moves the som_ids `tap` uses. At most 300 per turn. |
| `ModelGateway.kt` | Resolves the model the user picked in Settings into a Koog client. FAST is that model at its lightest thinking (titles, compaction summaries, the effect check), or the fallback's for two minutes after a turn saw the main provider down. FALLBACK is the first other provider the user set up; `FallbackClient` switches a turn to it when the main provider is rate limited, erroring or unreachable after its retries, never on a rejected key, and says so in the chat. `ProviderOutage.kind` says what went wrong with a request, for the message to the user and for the switch to another provider. |
| `ThreadStore.kt` | Room database `agentcore.db` (version 5, one `MIGRATION_n_m` per step): threads with who named them (`TitleBy`: the first message names a chat at once, the FAST model improves that name once, the user's own is never replaced), visible items, full-text search, memories, jobs, run digests. Each chat's screen history is a file beside it (`screensDir`), deleted with the chat. |
| `Memory.kt` | Bounded always-in-context memory and its tools: `memory` (batched add, patch, remove; a tainted turn stages adds for the user) and `search_history` (with `around` to read a hit's neighbours). |
| `Skills.kt` | Saved procedures as `SKILL.md` folders under `files/agentcore/skills/`, with optional `app:` and `steps:` frontmatter, usage in `usage.json`, and the curator (archives unpinned skills unused for 60 days to `skills-archive/`; two failed `do_steps` chains flag a skill for re-learning). |
| `ScreenReview.kt` | After a run, in the same idle pass as `Learning`: one FAST-model call per app per run names and describes each screen file, written as `screen_note` records and shown in the Screens tab. Input is the screen's controls from its stored `frame` (role, region, and the label only when `UiWords` keeps it), the agent's masked `seen` notes and the taps that left it. AURA, browsers, `SensitivePolicy` apps and hidden screens are never sent. "Screen review: Cloud / Off" on the Run logs page (prefs `agentcore_logs`, `screen_review`, `screens_reviewed_at`). |
| `AppMaps.kt` | One map per app at `files/agentcore/appmaps/<package>.json` (left out of backup), merged after each reviewed run: screens by layout key with the review's name and description, masked controls with the runs they were seen in, and where a tap leads. A control is shown only once seen in 2 runs; one missing from 2 runs of its screen is dropped, and a lead that went elsewhere twice is replaced. After an app update the map keeps everything and says which version it was recorded on. Screen-derived data, so it is shown as untrusted, never as instructions. The user sees and deletes maps on the App maps page (`list`, `delete`). The agent reads one with `app_map(app)` (screen toolset, a read): the result is fenced as screen text and taints the turn. When the request names an app with a map, the preamble adds one line pointing at it; the map itself is never inlined. |
| `UiWords.kt` | The allowlist of interface words (`assets/ui_words.txt`, one lower-case word a line). A screen label leaves the phone only when every word is in it or spells an installed app's name; a note's other words become `[name]`. Common given names (Grace, Will, Mark) stay out of the file on purpose, so "Mark as read" goes as role and region only. To add a word, add a line. |
| `Steps.kt` | `Step`: one label-anchored phone action. The run's trace, a skill's `steps:` and `do_steps` input share it; `Step.forSkill` strips typed text, links and personal details. |
| `Learning.kt` | The idle review: each finished run leaves a digest (`digests` table); when the agent is idle and the phone is charging or above 30%, the 15-minute worker has the FAST model read up to three and propose memory changes and a skill draft. A tainted run only stages memory adds; drafts always wait in `skill-drafts/` until the user keeps them. The chat shows "AURA learned N things". |
| `ToolSearch.kt` | Ranking for `find_tools`. A toolset with more than `ToolHub.BIG_TOOLSET` tools is a count in the menu and is reached with `find_tools`, which loads the best matches itself (never screen tools) and appends just those schemas in load order. A query that names a signed-in app loads that service's search and run tools. |
| `McpOAuth.kt` | OAuth sign-in for a connector by the MCP authorization spec: protected-resource discovery, dynamic client registration (once per authorization server), Authorization Code with PKCE through `McpOAuthCoordinator` and the `aura://mcp/oauth` redirect in `MainActivity`, refresh a minute before expiry. Tokens are stored encrypted (`ProviderKeyStore`, `oauth_<id>`); a connector with `oauth = true` reads its bearer from here before every request. |
| `ComposioApps.kt` | The app catalog and per-app sign-in for Composio Connect: the Connectors page asks `COMPOSIO_MANAGE_CONNECTIONS` with action `list` (no side effects) which apps are connected, one call for every app, so the switches follow Composio across restarts and reinstalls; turning an app on runs `add` (a new pending account and sign-in link, at most 10 per app) only when `list` found no active account, and opens that link; turning one off puts it in `connector_apps_off_<id>`, and `ConnectorToolSource.call` refuses any call that reaches it. `parse` reads only the toolkit's own entry (status, then a link-named key, then a one-toolkit summary), never a link elsewhere in the reply. The signed-in list only grows on a confirmed active check and shrinks only when the user turns an app off. Apps the model signs in from a chat show as on. |
| `ConnectorRisk.kt` | Connector tool risk: a tool its server marks read-only is a read, every other one is checked at each call by `EffectCheck`, and one its server says writes is never less than a change. Which app tools a Composio multi-execute call runs. |
| `DoSteps.kt` | `do_steps`: runs a known step list in one call, finding each target by label on a fresh screen and sending every action through the hub's own gate. |
| `SameTopic.kt` | Whether a task from the overlay or voice carries on the last one, asked of the FAST model with a 3-second limit; decides if it goes in the same chat (`AgentCore.surfaceThread`). |
| `Btw.kt` | `/btw <question>` in the chat: a side question answered on the FAST model with no tools, from the fenced recent chat, while a task runs. Checked before steering, so it never reaches the running turn; the Q and A are visible items only. |
| `Goals.kt` | Goal mode: `/goal <text>` in the chat runs up to 8 turns in the chat (no hand-off). After each turn the FAST model judges `DONE`, `CONTINUE` or `BLOCKED: reason` from the goal, each turn's tool names and its fenced answer. The next turn gets a fixed "keep going" message, never the judge's words; anything unparseable stops the goal. |
| `WebExtract.kt` | `web_extract`: one web page as text, 12,000 characters a page, cached 20 minutes. Public addresses only (`publicOnly` checks every host, by name or number, and every redirect hop), http(s) only, 2 MB bodies. Opens only a link the chat was given (`SeenLinks.kt`). Pages a turn read become a `ChatCard.Sources` row of chips under its answer. |
| `Scheduler.kt` | Scheduled prompts (`schedule_task`), run read-only in the background; heartbeats (`watch_for`): a job bound to the chat that asked, checked every 15 minutes or at once when a notification shares a word with the condition (always-on only), reporting once into that chat and then ending, or giving up after its hours; the morning briefing (`Briefing`), a daily 08:00 job whose existence is its on/off switch on the agent page. Intervals are 15 minutes to 30 days. A watch's last check is at its end. A job cancelled while it runs tells nothing. |
| `Ambient.kt` | Notification triage and digests. |
| `Telemetry.kt` | OpenTelemetry spans (model calls: timing, tokens) in `files/agentcore/traces/`, each written as it ends; `recent()` joins them with the journal into `RunLog`s. |
| `RunJournal.kt` | The readable run log: request, each step in plain words (`StepPhrase`), every screen the model got by its history id (`seen`), the screen before each press with the pressed element's box, the answer. Redacted, kept 7 days. The AndroidWorld suite copies it per task (`benchmark/suite/device.py`, `efficiency.py`). |
| `SlashCommands.kt` | The `/` menu's commands and their one-line hints: `/new`, `/find`, `/model`, `/files`, `/stop` run at once (each listed only when it applies); `/goal` and `/btw` are filled in for the user to finish, named from `Goals.PREFIX` and `Btw.PREFIX`. A typed `/new` sent as a message stays a message. |
| `AttachmentReader.kt` | What the agent needs from an attachment reader, and the `read_attachment` tool. Each app has its own reader. |
| `DocText.kt` | Word and Excel files as text (zipped XML, read with a size cap and no DTD); `DocChunk`, one window of a document. Pure. |
| `ScreenPicture.kt` | Reads a recorded screen's frame into boxes, for drawing. Pure. |
| `RunMarkdown.kt` | A run as Markdown, for a coding agent. Pure. |

Tests: `./gradlew :agent-core:test`. `src/testFixtures` holds fake tools that the other modules' tests
use too. Tests that need the phone's database run in `:app` with Robolectric.

### `voice.live`
Gemini Live holds the conversation and never does the work: it hands a request to the agent with a tool and
is told what came of it in a text turn that starts with `[AURA]`. It is given every card the agent shows, with its buttons, and a spoken answer presses one; a yes to buying or deleting needs a tap (`ApprovalCard.needsTap`). A card answered on the screen, a pause, a task the person stopped on the screen, and each change of what the agent can do are told without speaking (`CallWire.note`). The setup carries what the agent can do (`AgentEngine.abilities`, read at every connect and about every 5 s); a question the call cannot answer goes to the agent in the background (`ask_agent` → `CallHost.ask` → `AppCore.ask`, a temporary chat that is deleted, see `AgentQuestion`), and its answer is news under its own key. Each app gives `LiveCall` a `CallAudio` (its microphone
and speakers) and a `CallHost` (what carries out the work).

| File | What |
|---|---|
| `LiveCall.kt` | One call: the link and its reconnects, playing and cutting replies, when news may be told, "stop" without the model, the abilities' notes, questions in the background, and the end after end_call (the goodbye is heard out; a cap ends it when none comes). |
| `CallTools.kt` | What Live is told (`instruction`, with the agent's list), its tools, and `CallHost`. A tool that acts or asks is refused unless the person has spoken since the last news; a yes to buying or deleting is refused. `abilitiesChange` and `answerNews` are pure: news of a change is the lines added and removed, and a phone number in an answer is kept out unless the question asks for one. |
| `CallMic.kt` | When the microphone is open: the three modes, what mutes it by itself, holding and tapping. Pure. |
| `CallWire.kt` | The WebSocket's messages. Pure. |
| `CallSettings.kt`, `LiveVoices.kt` | The user's choices, and the voices to choose from. |
| `LiveProblem.kt` | Why the link closed, and what to tell the person. |

`FakeLive` in the test fixtures is a local server that plays Google's part, for the tests of every module.
