# Every task is a chat you can find again

> **Status:** done. **Written:** 2026-12-27. **Branch:** feat/chat-list.

## Goal
The user: "Sometimes I give a task and cancel it and it is not showing in chat. Chats must be properly
shown with names updated meaningfully, like in Claude's chat list. If I give a task over voice, store it
as a chat. Also have a button to open the logs from the chat for that particular task."

What is wrong today:
- A chat is named only after a turn that was answered (`AgentEngine.oneTurn`, the `untitled` check). A
  cancelled or failed one stays "New chat" for good, and nothing in it says it was stopped. "Continue"
  after a crash names the chat after the word "Continue", not after the task.
- A message stopped while it waits for the chat's running turn is never written down.
- Voice tasks are saved, but every task within 15 minutes of the last lands in one chat
  (`AgentCore.surfaceThread`), named after the first.
- A chat does not know which runs belong to it, so it cannot open a log.
- The run log gives a model call to every run whose time span contains it (`RunLogBuilder.build`). Chats
  run side by side, so two tasks at once show each other's calls.

## End product
The user says "Hey AURA, set a timer for ten minutes", then "make it fifteen", then "find earbuds under
2,000", and stops the last one halfway. The chat list shows:

```
Search chats
Pinned
  Monthly rent note
Today
  Earbuds under ₹2,000        (mic)  Stopped · 9:42
  Ten minute timer            (mic)  9:40
  Trip to Ooty                       Running
```

Opening "Earbuds under ₹2,000" shows the request, the steps that ran, and under them
`Stopped · View log`. The button opens that task's log. A long press on a chat offers Rename, Pin and
Delete.

## Decided with the user
- Voice: a follow-up stays in the chat, an unrelated task starts a new one.
- The log button is under each task, also for stopped and failed ones.
- The list gets rename, pin, search, and status and voice marks.
- A chat is named at once from the request, improved once, then left alone.

## Out of scope
- Small talk in the live voice conversation that never becomes a task. The voice companion keeps its own
  store.
- Folders, sharing, and syncing chats between phones.
- The look of the run log page itself.

## Steps
- [x] **1. Each task leaves a mark in its chat.**
  - **What changes:** `ItemKind.RUN` (new); `AgentEngine.runTurn`, `oneTurn` (its cancel branch too),
    `finish`; `TurnState.runId` (a constructor parameter); `AgentDao.setRunEnd` (new);
    `ThreadStore.startRun`, `endRun` (new); `ChatViewModel.start`; `ItemView` in `ChatUi.kt` (draws no
    `RUN` row until step 5); README.
  - **Logic:** When a turn starts, a `RUN` item is added after the user's message: `text` is the run's id,
    `tool` is null. When it ends, however it ends, `tool` becomes the `TurnEnd` name. A mark without an end
    whose chat is not running means the app died there. A turn that continues a hand-off takes the chat
    turn's `runId` and writes no second journal start, so one task has one mark and one log; its screen
    history then counts the screens from before the hand-off as this task's, which they are. Waiting for
    the chat's running turn happens only in `runTurn`, on `turnLocks`, no longer in `ChatViewModel` as
    well. A message cancelled there is written to the chat then, with no `RUN` item because nothing ran.
    Undo removes the mark with the turn; the log stays on the Run logs page.
  - **Done when:** `AgentEngineTest`: an answered, a failed and a cancelled turn each leave one `RUN` item
    with the right end; a hand-off and its continuation leave one between them; a message cancelled while
    waiting is in the chat.
- [x] **2. A run's log holds its own model calls only.**
  - **What changes:** `AgentTelemetry.configure(config, runId)`, `DeviceSpanExporter`, `ModelCall.run` (new),
    `RunLogBuilder.build`, `AgentTelemetry.systemPrompt`, `delete`,
    `DeviceSpanExporter.deleteWithin`, `RunExport`; README.
  - **Logic:** Each turn builds its own agent, so its exporter writes the run's id on every span line. The
    log takes calls by that id. A line without one, written before this change, is still placed by time.
    Deleting, exporting and the system prompt follow the same
    rule; today all three go by time, so deleting one run removes another's calls.
  - **Done when:** `RunLogTest`: two runs that overlap in time each show only their own calls, deleting one
    keeps the other's, and an old line without an id still shows.
- [x] **3. Names that mean something, at once.**
  - **What changes:** `ThreadRow.titleBy`, `pinned`, `voice` (new), `MIGRATION_4_5` (new); `TitleBy` (new):
    `NONE`, `REQUEST`, `MODEL`, `USER`; `ThreadStore.create`, `rename`, `nameFrom` (new); `AgentEngine.title`; README.
  - **Logic:** The first message names the chat as it is saved: its first line, cut at a word, or the file's
    name when it is only a file. When a turn ends, answered or not, the FAST model improves a `REQUEST` name
    once, from the chat's first message. A failed call leaves the name; the next turn tries again. The
    update only applies while the name is still a `REQUEST` one, so it can never replace the user's own.
    Chats made with a title (a digest, a scheduled task) start as `MODEL`.
    The new columns have SQL defaults that match the entity's `@ColumnInfo`. `MIGRATION_4_5` reads each
    "New chat" row's first message and names it with the same Kotlin `nameFrom`.
  - **Done when:** `ThreadStoreTest` and `AgentEngineTest`: a cancelled first turn has a name from its
    request; "Continue" does not name a chat; a user's name survives a late model answer.
    `AgentDbMigrationTest`: a version 4 "New chat" gets its first message as its name,
    and the new columns hold their defaults.
- [x] **4. A voice task gets the right chat.**
  - **What changes:** `AgentCore.surfaceThread`, `runTask(..., voice)`; `SameTopic` (new, one function);
    `AuraOverlayService.executeAgent` (passes `source == "voice"`), `AuraAgentPhoneRunner.run` (always
    voice, so `PhoneTaskRunner` does not change); README.
  - **Logic:** Within 15 minutes of the last overlay or voice task, the FAST model is asked whether the new
    request continues it, from the last request, its answer (fenced) and the new words. "New" starts a new
    chat. No clear answer within 3 seconds keeps the chat, because losing "it" in "send it to mom" is worse
    than a shared chat. After 15 minutes it is always a new one, with no call. A running task is steered as
    before, with no question. A chat started by voice is marked `voice`. A request stopped while the
    question is out is still written to a new chat. `SameTopic` takes the model call and the time limit as
    parameters.
  - **Done when:** `SameTopicTest` (new): "continues", "new", nonsense, an error and a timeout each give the
    chat described above.
- [x] **5. "View log" under each task.**
  - **What changes:** `ChatUi.kt` (`entries`, `Entry.Run` (new)), `AgentChatScreen` (`onNavigate` with
    `AuraRoutes.runLog`), `RunLogUi.kt` (the end's words, shared); README.
  - **Logic:** When a task ends, its `RUN` item moves to that moment, so a `/btw` or a message that never
    ran stays below it. One without an end is drawn before the next message. It shows
    "View log", and before it "Stopped", "Failed", "Stopped at a limit" or "Interrupted" when the task did not
    simply answer. Nothing is shown while it runs. A log that was deleted opens the page's existing "Run not
    found". Chats from before this change have no button.
  - **Done when:** `ChatListTest` (new): the mark lands at the end of its own task for one task, two
    tasks, and a stopped one; and on the phone the button opens that task's log.
- [x] **6. The chat list.**
  - **What changes:** `ThreadHead` (`pinned`, `voice`, `lastEnd`); `AgentDao.threads`, `setPinned` (new);
    `AgentEngine.runningThreads` (new, a `StateFlow`); `ThreadStore.find` (new); `ChatDrawer.kt`;
    `ChatList.kt` (new): `AllChatsPage` and `groupByDay`, moved out of `AgentPages.kt`, and `ChatRow` with
    its menu, used by both; README.
  - **Logic:** Pinned chats come first, then by day. A row shows a mic for a voice chat and "Running",
    "Stopped", "Failed" or "Interrupted" from its last `RUN` item. A long press offers Rename, Pin or
    Unpin, and Delete, which asks first. The search box on the Chats page looks in names and in what was
    said (`AgentDao.search`), groups the hits by chat, and shows one row per chat with the matching words.
  - **Done when:** `ThreadStoreTest`: pinned order, last end, and a search that finds one chat by name and
    another by a word said in it. `AgentEngineTest`: a chat is in `runningThreads` only while its turn
    runs. And on the phone the example under End product looks as drawn.
- [x] **7. On the phone.**
  - **What changes:** `CHANGELOG.md`; `AgentEngine.noteUnfinished` (new), found here: after a stopped task
    the model did that task together with the next message, because its history did not say it was over.
  - **Done when:** on the phone, a cancelled chat task, a spoken task, its follow-up and an unrelated spoken
    task show as the end product describes, and each "View log" opens its own task.

## Left out on purpose
- Judging follow-ups by word lists ("it", "that"): works in one language only.
- A new name each time the topic changes: the user wants to find a chat where they left it.
- A log button for old chats, matched by time and text: a wrong log is worse than none.
- Multi-select in the chat list: Delete on one chat is enough until someone asks.
