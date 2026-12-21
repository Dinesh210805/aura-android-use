# The chat title no longer holds back the answer

> **Status:** in progress. **Written:** 2026-11-25. **Branch:** feat/agentcore.

## Goal
Users say AURA takes too long. Timing an overlay task with the on-device test runner
(`benchmark/agenttest`, "Open the Clock app and switch to the Timer tab") showed 9.4 s between
the agent's `end` record and the overlay getting the answer. Of that, 6.3 s was one model call
that names the chat (`AgentEngine.title`). `runTurn`'s flow only completes after that call, so
the overlay shows and speaks the answer late on every first turn of a chat.

## End product
The same task's answer reaches the overlay right after the agent's last step. The test runner's
`after_end` column drops from 9.4 s to under 3 s. Chats in the app still get their short title,
a moment after the answer.

## Out of scope
- The other ~3 s after the run (saving the digest, the overlay finishing up): measure again after
  this fix, and give it its own spec if it is still large.
- Not titling throwaway chats (`runTask` with `remember = false` deletes the chat): the call no
  longer costs the user time, only a few tokens on test runs.

## Steps
- [ ] **1. Name the chat in the background**
  - **What changes:** `agentcore/AgentEngine.kt`: `background` (new, a `CoroutineScope` of
    `SupervisorJob() + Dispatchers.IO`), and the `title(threadId, text)` call at the end of the
    turn.
  - **Logic:** the end of the turn becomes
    `if (untitled && ended.end == TurnEnd.ANSWERED) background.launch { runCatching { title(threadId, text) } }`.
    The flow completes right after `send(ended)`. A failed title leaves the default one, as it
    does today when the model gives none.
  - **Done when:** `./gradlew :app:assembleDebug` builds; on the phone,
    `python benchmark/agenttest/agenttest.py run clock-timer-tab` shows `after_end` under 3 s
    (it was 9.4 s); and a new chat typed in the debug app gets a title in the chat list.

## Left out on purpose
- **A shared app-wide scope passed into the engine:** the engine lives as long as the process, so
  its own scope is enough.
