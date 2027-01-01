> **Status:** in progress. **Written:** 2026-12-30. **Branch:** feat/live-call.

# AURA knows its own powers, and shows honestly what it is doing

The user asked for this to be built end to end without questions, so there was no interview; the
request and the phone's run log are the source.

## Goal
In the user's words: "the agent feels not in sync with its capabilities, like its permissions,
deeplinks, shortcuts, connectors." What went wrong on the phone:

- "The name of the contact for this number" opened the Contacts app. `resolve_contact` only goes from
  name to number, and `find_tools` answered "No tool matches" for "contacts".
- "Get a poem from ChatGPT, put it in Notes, send it on WhatsApp to this number" searched WhatsApp's
  screens for ten minutes. One `wa.me` link opens that chat with the text filled in.
- "Summarise today's email" took 11 steps with guessed tool names. The user had approved
  `COMPOSIO_SEARCH_TOOLS`, but it was missing from the agent's tools: a connector tool whose text
  changes on the server is hidden and nobody is told (`ConnectorPins`). The other approved tools were
  there, so a changed text (or the server no longer listing it) is the only way it can go missing.
- The same email task showed the cursor, the pause controls and a muted microphone, though nothing
  on the screen was touched.
- The voice (Gemini Live) is told nothing about what the agent can do, so it guesses.

The user also wants: abilities that update by themselves when a connector is added, tools given to the
model without filling its context, small bubbles that show each tool with its icon, and a notification
while a computer is connected.

## End product
- "Whose number is 98… ?" is answered with the name. No app opens.
- "Summarise today's email" shows a row of small bubbles over the box: the Gmail logo and "Gmail · fetch
  emails", then the answer. No cursor, no pause controls, and the call's microphone stays open.
- "Send this poem on WhatsApp to 98…" opens that chat with the poem filled in.
- The user adds Notion during a call and asks "can you use my Notion?". The voice says yes. Asked
  something it does not know, it says it will check, asks the agent, and then answers.
- With a computer connected, the notification says "Connected to OFFICE-PC" with **Disconnect** and
  **Open**. After disconnecting it says "Disconnected from OFFICE-PC" and goes away by itself.

## Out of scope
- The older agent loop (`agent/AuraAgent.kt`), except where it shares code that changes here.
- The npm bridge: it already sends the computer's name.
- Semantic (embedding) tool search: word weights answer the failures in the log, offline.

## Steps

- [x] **1. A connector tool the user approved never disappears silently.**
  - **What changes:** `Connectors.kt`: `ConnectorConfig.definitions` (new), `ConnectorToolSource.fetch`,
    `ConnectorStore.add/approveCurrent`; `ToolSource.trouble` (new, null by default) in
    `ToolHub.kt`; `ConnectorsUi.ChangedTools` wording; `agentcore/README.md`.
  - **Logic:** an approval keeps the tool's whole definition (JSON), not only its hash. When the server only
    reworded the tool (same inputs once descriptions are left out, same read or write marks), the agent
    keeps using the approved definition: the model still sees only text the user approved. When its inputs
    or marks changed, it is another tool: it stays hidden and is counted. The Connectors page offers the
    new version in both cases. An approval from before this has no stored definition: a tool that
    still matches its hash gets its definition stored; one that already differs stays hidden and is
    counted in `trouble` ("1 tool changed and waits for the user's Allow on the Connectors page").
    `trouble` also says when a server did not answer. The refusal text in `ConnectorToolSource.call`
    names `COMPOSIO_SEARCH_TOOLS` only when it is listed.
  - **Done when:** `ConnectorDefinitionsTest` (new) passes: a reworded tool with a stored definition is
    listed with the approved text; one whose inputs or write mark changed, or with nothing stored, is
    hidden and counted; a new tool is hidden
    and counted; a matching one is stored.

- [x] **2. One text of abilities, made from the live tools.**
  - **What changes:** `Abilities.kt` (new) renders it; `ToolHub.toolsetMenu`, `ToolHub.abilities` (new),
    `AgentEngine.abilities` (new); `DeviceSnapshot.notAllowed` (new) and `DeviceContext.render` in `ContextAssembler.kt`, filled on
    the phone from `PermissionRegistry.all`.
  - **Logic:** nothing is written by hand per connector. The agent's menu gets one line per toolset: its
    tools, or for a big one the count and the most frequent nouns of its tool names; the signed-in apps;
    its `trouble`. A connector that failed keeps a line. The menu is fixed for a whole turn, so the
    provider's prompt cache holds. `abilities` is the same data for the voice: each tool that is not a
    connector's with its one-line hint, each connector with its apps, the saved skills, and what the user
    has not allowed. Missing permissions go in the per-message `<device_context>`, only when there are any.
  - **Done when:** `AbilitiesTest` (new) passes: a connector added between two refreshes appears in both
    texts with no other change; an unreachable one says so; a 40-tool connector costs one line under 300
    characters.

- [x] **3. `find_tools` finds and loads.**
  - **What changes:** `ToolSearch.rank` (returns hits with their score; only `ToolHub` calls it), `findToolsTool`, `loadToolsetTool`, their descriptions.
  - **Logic:** a query word matches a tool word when one starts with the other (at least four letters,
    at most three letters longer), so "contacts" finds "contact". Each word weighs by how rare it is
    among all tools, so "the" counts for nothing in any language. Names count double; parameter names
    count too. Tools that are already callable are included and marked. The best five other hits are
    loaded at once, so a search costs one step, not two; screen tools are named but never loaded this way,
    because loading them takes the phone. When a query names a signed-in app, that connector's tools are
    loaded. Every answer ends with the connectors and their signed-in apps, also when nothing matched.
  - **Done when:** `ToolSearchTest` passes with the log's own queries: "search contacts" and "contacts" give
    `resolve_contact`; "gmail today's emails" loads the Composio search and execute tools; a query that
    hits `tap` loads nothing.

- [ ] **4. The missing powers.**
  - **What changes:** `ContactTools.kt`, `ContactsBridge.kt`, `AppContactsBridge.kt`;
    `SystemIntentPlanner.kt`, `SystemIntentTools.kt`, `SystemIntentBridge.kt`,
    `AppSystemIntentBridge.kt`; `deeplink_catalog.json`; the text of `list_app_deeplinks`. `PathStepSanitizer`
    already keeps every `resolve_contact` argument out of what AURA learns, so a number is covered too.
  - **Logic:** `resolve_contact` takes a name or a number in the same parameter. A number is looked up with
    `ContactsContract.PhoneLookup`; the answer always holds the number in international form
    (`PhoneNumberUtils.formatNumberToE164` with the SIM's region, then the network's, then the locale's),
    also when nobody is saved under it. Name matches return the international form too. `system_intent`
    gains `go_home`, `compose_email` (to, subject, body) and `open_settings` (page), and `share_text` takes
    an optional `app_name`, so text goes straight into Notes. WhatsApp Business joins the link catalog.
    `list_app_deeplinks` no longer tells the agent to ask before a link: the app's own check does that.
  - **Done when:** `SystemIntentPlannerTest` and `ContactToolsTest` (new) pass, `ToolDescriptionBudgetTest`
    passes, and on the phone a saved number gives its name.

- [x] **5. The routes in the prompt say what is true.**
  - **What changes:** `SystemPrompt.PHONE_ROUTES`, `NO_PHONE_ROUTES`, `BEFORE_ROUTES` in `ContextAssembler.kt`.
  - **Logic:** connected services come first when one covers the app; then a direct call; then a link; the
    screen last. New general rules: a person given by name or number goes through `resolve_contact`, and a
    chat app is opened at that person by its link with the text filled in; text is carried between apps in
    the next call, never through copy and paste menus; when unsure whether a power exists, `find_tools`
    before the screen; questions about AURA's own abilities are answered from `<toolsets>` and
    `<device_context>`. No model or app gets a special case.
  - **Done when:** `RoutesMatchToolsTest` (new, in `app`) passes: every `system_intent` action exists in the
    prompt's first route by its everyday name, and every tool the routes name is a real tool.

- [x] **6. Each step says what it is, and whether it uses the screen.**
  - **What changes:** `ToolFace.kt` (new); `AgentEvent.ToolStarted.face` (new field);
    `AgentStreamEvent.ToolStarting` carries `callId` and the face, `ToolCompleted` and `ToolFailed` the
    `callId`, all with defaults so the older loop is unchanged;
    `PhoneTools.drivesScreen` and `PhoneTools.takesScreen` (new).
  - **Logic:** `ToolFace(title, service, app)` is made from the full arguments before they are cut:
    `service` is the connector or the Composio app slug, `app` the phone app a call names, `title` a short
    name ("Gmail · fetch emails", "Contacts"). An unknown tool gets its own name made readable.
    `drivesScreen` is true for the screen tools that write, and `browser_act`. `takesScreen` adds the calls
    that put another app in front: `launch_app`, `open_deeplink`, `open_file`, `browser_open`, and
    `system_intent` except its silent actions. Both are lists of what is true, so an unknown name is
    false. `McpToolScopes` stays as it is: it is a security gate.
  - **Done when:** `ToolFaceTest` (new) passes, and shows `drivesScreen` false for a connector tool,
    `find_tools`, `web_search` and `launch_app`, and true for `tap`.

- [ ] **7. Cursor, pause controls and muted microphone only while the screen is driven.**
  - **What changes:** `AgentCursorOverlay.kt`, `AgentCore.drivesPhone`, `ControlLockStore.isDriving`,
    `AuraOverlayService.kt` (`ToolStarting`, report card), `VoiceLoop.kt` (the muted microphone), and the
    `onDriving` wiring in `AgentCore.kt`.
  - **Logic:** the cursor, the muted microphone and touch-to-pause follow `drivesScreen`. Minimising the box
    and the pause controls follow `takesScreen`, so the box never covers an app the user asked to open,
    and a call can still be ended from the controls then. A computer driving the phone is unchanged.
    `AgentEngine`'s own `driving` keeps its meaning (the turn has the phone and holds for a touch); it
    no longer raises the cursor by itself.
  - **Done when:** `ControlLockStoreTest` has a case where a touch during a run that has not driven the
    screen pauses nothing, and on the phone the email task shows no cursor and no controls.

- [ ] **8. Bubbles while AURA thinks and uses tools.**
  - **What changes:** `ToolBubbles.kt` (new) in `shared-ui`; `AppTile` in `ConnectorsUi.kt` made shareable with a
    size; `Platform` gains the icon of an installed app, with its
    phone and PC versions; `VoiceAssistantOverlay.kt`, `ChatUi.kt`,
    `ChatState.kt`.
  - **Logic:** before the first tool, one bubble with three moving dots. Each call adds a bubble with its icon
    (connector logo, app icon, or a tool symbol) and title; it ends with a check or a cross and older ones
    shrink away, so at most three show. Same component on phone and PC, still when animations are off,
    read out by a screen reader. It replaces the "Thinking…" strip where the box is visible.
  - **Done when:** `ToolBubblesTest` (new, in `desktop`) passes for the list logic (order, at most three, a failed call,
    two calls at once), and it is seen on the phone and in the desktop chat.

- [ ] **9. The voice knows what the agent can do, and asks when it does not know.**
  - **What changes:** `CallTools.kt` (`instruction`, `ask_agent` (new)), `CallHost.ask` (new), `LiveCall.kt`,
    `AppCore.ask` (new, with `AgentCore` and `DesktopCore`), `VoiceLoop.kt`, `PcCalls.kt`,
    `AuraOverlayService.kt`, and the test hosts.
  - **Logic:** `AgentEngine.abilities()` goes into the call's setup at every connect. While the call runs it is
    compared every few seconds and a change is sent as a silent `CallWire.note`. The instruction says this
    list is all it knows about the agent and that it never guesses. `ask_agent(question)` starts a
    read-only `RunMode.BACKGROUND` turn in a temporary chat that is deleted afterwards; the tool answers
    "asked" at once and the reply comes as news. It also works while a task runs. A cut result says it is
    cut. A task stopped on the screen is told to the voice.
  - **Done when:** `LiveCallTest` has cases for abilities in the setup, one note per change and none without a
    change, and `ask_agent` answering while a task runs; and on the phone, asked for a
    contact's name by number, the voice asks the agent (seen in the run log).

- [ ] **10. A notification while a computer is connected.**
  - **What changes:** `AssistantForegroundService.kt`, `ComputerNotice.kt` (new, the pure choice of what to show).
  - **Logic:** notification 7001 shows "Connected to <host>" from `McpConnectionRegistry.clients` while nothing
    runs, with Disconnect (`ACTION_MCP_DISCONNECT`), Open (AURA's connection screen), and Stop task while
    the computer drives the phone. Disconnect also ends the computer's run (`RemoteRun.shared.stopByUser`). When the last computer is gone for three seconds, a second notification says
    "Disconnected from <host>", removes itself after ten seconds, and offers to start the server again when
    the user was the one who disconnected.
  - **Done when:** `ComputerNoticeTest` (new) passes (connect, two computers, a short drop, user disconnect,
    running task), and it is seen on the phone.

- [ ] **11. The user's own failures, again, on the phone.**
  - **What changes:** nothing new; what this finds is fixed in the step it belongs to.
  - **Logic:** each request is spoken or typed to the installed build, then its run log is read.
  - **Also fixed here:** a part the user gave to a named app ("ask X") is done in that app or reported as not
    done: the routes say so, and `update_plan` asks whether a step really happened when calls failed before it
    was ticked off (`RunLedger.plan`). A refused link names only ways on that exist (`ToolHub.madeUpLink`).
    Each request comes with the installed apps it names (`AppLinksPreamble.installed`), all of them, not only the
    best match. The typed overlay shows an answer that came without phone actions (`OnDeviceReport.forTurn`).
  - **Done when:** the contact by number, the email summary, and the poem to WhatsApp (stopped before Send)
    each finish by the short route in the run log, and in a call the voice knows a connector that was just
    added.

## Left out on purpose
- Hiding a connector tool that was only reworded: the approved text gives the same protection.
- Putting all connector tools in the prompt: 100 tools cost more than the rest of the prompt together.
- A hand-kept list of synonyms ("email" means Gmail): the model knows; it only needs to see what is signed in.
- `contextUpdate` for the voice: tested, the model does not react to it on its own; a silent note works.
- Changing the unknown-tool default in `McpToolScopes`: unknown must stay the strict case there.
