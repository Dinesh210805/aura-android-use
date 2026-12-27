# The agent loop keeps its word when something goes wrong

> **Status:** done. **Written:** 2026-12-24. **Branch:** fix/agent-loop.

The user asked for these fixes to be done without an interview or an approval round, after a review
of the whole agent. This file is the record.

## Goal
The agent works when everything goes right. The review found it loses things when something does not:
a message sent at the wrong moment, a request whose first model call failed, a background watch that
hit a network blip, a phone action finished just before the app died. The user wants logic that is
reliable and efficient with any model they pick: general rules, nothing written for one case, and
nothing over-built.

## End product
- "Not him, send it to Ravi" reaches AURA even when it is writing its last sentence.
- A watch for a parcel survives a lost connection and still reports when the parcel comes.
- After a crash or a Stop, "continue" knows the request and what may already have been sent.
- Writing in one chat never stops a task in another, and two tasks never tap the phone at once.
- "1mg" on the Never list is blocked like "Instagram" is.

## Out of scope
- Deleting the old loop in `agent/`. Its voice, provider and research code is in use.
- A bulk-delete check for every language before a run. `DestructiveGoal` reads English only. In Ask
  and Auto, a delete in any language still gets a card at the press (`EffectCheck`, `Effect.DELETE`).
- "Pin: 560001" read as a secret: six digits after "pin" can be a UPI PIN, so it stays refused.

## Steps
- [x] **1. The turn is saved before it can be lost.**
  - **What changes:** `AgentEngine.runTurn`, `execute`, `save`; `ThreadStore.saveContext`, `rename`,
    `AgentDao.threads`; `AgentEngineTest` (new).
  - **Logic:** The request is saved before the first model call. Before a reply's calls run, unless
    all of them only read, the context is saved with each call answered "interrupted: it may or may
    not have happened, check first"; the real results replace that as soon as they are in. A finished
    turn writes everything it has to save in one uncancellable block, then tells the UI. `saveContext`
    and `rename` update only their own columns, so neither can undo the other, and the chat list no
    longer reads every chat's history.
  - **Done when:** `AgentEngineTest` passes: a failed first call keeps the request; a turn cancelled
    inside a tap has the tap in its saved context as interrupted; `ThreadStoreTest` shows a rename
    and a context save both survive.
- [x] **2. Nothing the user says mid-task is dropped.**
  - **What changes:** `TurnState.steer`, `drainSteeringOrClose`, `endSteering` (new), `continueFrom`; `AgentEngine.steer`.
  - **Logic:** Before ending, the loop closes the turn to new messages in the same locked step that
    checks for waiting ones. One waiting: the model gets it and goes on. None: closed, and `steer`
    returns false so the caller sends a new turn. A turn that ends another way leaves waiting messages
    in the saved context; a hand-off passes them to the overlay's turn. The engine runs one turn per
    chat at a time by itself (a lock per chat), so a new turn starts from what the last one saved.
  - **Done when:** `AgentEngineTest`: a message sent while the last reply is written is in the next
    model request; `steer` on a closed turn returns false; two turns in one chat run one after the other.
- [x] **3. Chats do not stop each other, and one task has the phone.**
  - **What changes:** `ChatViewModel` (`ChatRun` (new) per chat); `ToolHub` (`claimPhone`,
    `releasePhone` (new)); `AgentCore` (`phone.startTask` runs at the claim).
  - **Logic:** Running, status, plan and live text belong to a chat. A foreground turn owns the phone
    from its first screen tool or phone action until it ends; another turn's such call is refused with
    a sentence saying another task has it. A background turn never owns it. A question shows only in the
    chat that asked it, so an answer cannot reach another chat's task.
  - **Done when:** `ToolHubPhoneTest` (new) passes for both turns and for the release.
- [x] **4. A failed background run is not an answer.**
  - **What changes:** `JobRunner.run`.
  - **Logic:** Only an answered turn can meet a watch. A scheduled task also shows a turn that ran out
    of steps. Anything else is recorded on the job and tried at its next time.
  - **Done when:** `JobRunnerTest`: a failed check keeps the watch and notifies nobody.
- [x] **5. Safety lists say what they mean.**
  - **What changes:** `Approvals.mentions`; `DestructiveGoal`.
  - **Logic:** A blocked entry matches as a whole word, or by its digits when it has at least six. A
    bulk delete needs a plural or a whole collection, not one item with "the" in front.
  - **Done when:** `ApprovalsTest` blocks "1mg"; `DestructiveGoalTest` allows "delete the reminder for
    milk" and refuses "get rid of all my photos".
- [x] **6. The model's picture of the screen is the one diffs are made against.**
  - **What changes:** `TurnState.canDiff` (new); `ToolHub`; `ContextAssembler.isDiffScreen`,
    `shouldObserve`; `StepRunner`.
  - **Logic:** The server answers `changes_only` against its own last look. The hub passes it on only
    when the model was shown that look and still has it: not at the start of a turn, after a `query`
    look, after a look inside `do_steps`, or after a compaction. `do_steps` returns what ran, and the
    engine then shows the screen as after any action.
  - **Done when:** `ToolHubPhoneTest`, `DoStepsTest` and `ContextAssemblerTest` pass for each case.
- [x] **7. The run's record is complete and its counters are fair.**
  - **What changes:** `ToolHub.HubTool`; `RunLedger`; `ContextAssembler.withSummary`; `AgentEngine`.
  - **Logic:** Every call that changed something goes in the ledger, from the hub, so `do_steps`,
    browser and connector actions count. Compaction keeps the current request word for word.
    A failing call's count starts over when another action works or the user says something. A new
    result from the web or a connector is progress. Each call keeps its own timing.
  - **Done when:** `ToolHubPhoneTest`, `ContextAssemblerTest`, `AgentEngineTest` pass.
- [x] **8. Side jobs and connectors recover.**
  - **What changes:** `ModelProvider.noteOutage` (new), `SavedSettingsModelProvider`, `FallbackClient`;
    `AgentEngine.streamOrNot`; `ConnectorToolSource`; `ToolHub.refresh`.
  - **Logic:** While the main provider is down, FAST uses the fallback too. Streaming is turned off
    for a model only when the same request then works without it and the failure was no outage. A
    connector whose call throws reconnects on the next call; it is asked again at once only when the
    server says the session is gone, because then nothing ran. Sources are listed side by side, a
    connector has a time limit, and one that failed is left alone for five minutes.
  - **Done when:** `ReconnectingTest` (new) and `AgentEngineTest` pass.
- [x] **9. A hand-off keeps its chat and is never dropped.**
  - **What changes:** `AuraOverlayService` (`EXTRA_CHAT_THREAD` (new), `runOnDeviceAgent`,
    `executeAgent`); `AgentCore.handOff`, `runTask`.
  - **Logic:** Found while rechecking. `ACTION_RUN_TASK` was read as a benchmark task whoever sent it,
    so a chat's hand-off ran with `remember = false` and `runTask` deleted the chat at the end. The
    intent now names the chat it continues; without one it is a benchmark task. While another
    turn has the phone a chat is refused instead of handed over, and an overlay that is busy or paused
    says so in the chat.
  - **Done when:** `ToolHubPhoneTest` shows a refused hand-over, and on the device a chat task that moved to the overlay
    is still in the chat list when it ends.
- [x] **10. A task that ends early does not crash the app.**
  - **What changes:** `AppBrowserBridge.loadUrl`.
  - **Logic:** Found on the device. Ending a turn cancels its web research, and the cancel handler called
    `WebView.stopLoading` on the thread that cancelled; a WebView throws off the main thread. It now runs
    on the main thread, and only if the tab has not started another page.
  - **Done when:** the chat task that crashed ("open Settings, find Battery, tell me the percentage") ends
    with its answer in the chat, and logcat has no `FATAL EXCEPTION`.
- [x] **11. The docs match the code.**
  - **What changes:** `agentcore/README.md`, `AGENTS.md`.
  - **Done when:** `grep -rn "ifEnabled\|AgentCore.enabled" aura-android/app/src AGENTS.md` finds nothing.

## Left out on purpose
- Retrying a connector call after any error: a send could go out twice.
- Queueing a second task until the phone is free: it could start an hour later, unexpected.
- Splitting `ToolHub` and `AgentEngine` into more files: another session is editing them, and moving
  code would hide these fixes in the diff.
