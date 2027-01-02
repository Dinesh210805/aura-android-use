> **Status:** done. **Written:** 2027-01-02. **Branch:** fix/rough-edges.

# AURA keeps working when things around it go wrong

The user asked for this work to be done end to end without questions, so there was no interview. The
problems come from tests written for it, not from guesses.

## Goal
"Try to ensure that all features work properly. Create false endpoints and test it completely, even
think of some crazy ideas." The desktop app was tested against fake services, providers and bridges
that drop the line, answer with nonsense or never answer. 92 new tests in the `Rough*Test.kt` files: 53 passed on
the first run, the rest are this spec's work list. Almost all the causes are in `:agent-core` and `shared-ui/`, so the phone app has the same problems.

What a user meets today:
- One "send" or tap can happen up to three times when the connection drops.
- A connected service that stops answering holds the task for ever.
- A web page can make AURA read pages on the user's own computer.
- Two open AURAs undo each other's settings, such as a blocked contact.
- Schedules run an hour off after the clocks change; some watches end without ever looking.
- When the model's provider is down, AURA is silent for over four minutes, then says the wrong thing.

## End product
The user says "add a note: buy milk". The notes service takes the note and the line drops. Within two
minutes AURA says the service did not answer and that the note may already be there, and there is one
note, not three. All 92 tests pass, and so do the ones that existed before.

## Out of scope
- New screens, and a redesign of the Connectors page.
- The ten seconds a message can take when the bridge accepts a connection and never answers.
- `DesktopPlatform.webPicture`: its address is the fixed `COMPOSIO_LOGO_URL`, which no page or model can change.
- Tests on a real phone. They need the phone and the user's yes.

## Steps
Test names are in `aura-android/desktop/src/test/kotlin/com/aura/desktop/` unless another place is named.
Run from `aura-android/`: `./gradlew :desktop:test --tests '*RoughConnectorsTest*'` and the like.

- [x] **1. The tests that show the problems.** (Commit 4589bd3.)
  - **What changes:** `RoughFakes.kt` (the fakes and the test certificate `LocalHttps`), `RoughConnectorsTest.kt` (32 tests),
    `RoughSchedulesTest.kt` (15), `RoughProviderTest.kt` (23), `RoughProgramTest.kt` (6), `RoughPhoneAndGoalsTest.kt` (11),
    `RoughWindowTest.kt` (5) (all new); `FakeProvider.kt` and `BridgePhoneSourceTest.kt` load the certificate first.
  - **Logic:** each test plays one thing that can go wrong against the real program code. This commit is red on
    purpose, on this branch only; `main` gets the tests together with the fixes.
  - **Done when:** `:desktop:test` runs them. On the first run (before eight tests were added) 53 passed and 31 failed.
    Every failing one is named in a later step; the others must stay passing, and step 11 runs them all.

- [x] **2. An action is sent once, and a silent service is given up on.**
  - **What changes:** `BridgePhoneSource.kt`; `Connectors.kt` (`answerWithin` (new), `ConnectorToolSource`); the comment of
    `rethrowIfCancelled` in `ToolHub.kt`.
  - **Logic:** OkHttp resends a request by itself when the line drops. Both clients turn that off
    (`sendsOnce()` (new); the connector's client gets an `engine` block for it). Without the resend a kept connection is a
    trap: a server closes an idle one unannounced (Node after five seconds) and the next call on it fails. So
    `sendsOnce()` also gives every request a connection of its own. The MCP library's own
    time limit does not fire when an answer is empty, so both use `answerWithin` *inside* the code that drops a broken
    connection: two minutes for a call (`CALL_MINUTES`), ten seconds (`LIST_TIMEOUT_MS`) for the MCP greeting that opens a
    connection. The bridge's 500 ms for the TCP connection stays. A connector's read timeout becomes two
    minutes, as the bridge has. The error says the action may have happened and to check before repeating it. The
    ten-second limit `list` has moves down into `offered`, which `list`, `add` and `approveCurrent` all use.
  - **Done when:** in `RoughConnectorsTest`, `a dropped line after a write is not repeated`, `a dropped line does
    not hold the task for ever`, `an empty answer does not hold the task for ever` and `an action that takes twelve
    seconds is waited for` pass; all of `RoughPhoneAndGoalsTest` and `BridgePhoneSourceTest` passes. Two of these (`… hangs up on idle connections gets every …, once`)
    were added after the first version failed most calls against such a server.

- [x] **3. Signing in to any service, and staying signed in.**
  - **What changes:** `ConnectorStore.idFor` (new) and `ConnectorStore.nameOf` (new) in `Connectors.kt`; `ConnectorToolSource`'s `token`
    and `ConnectorStore`'s `oauthToken` get the rejected token; `McpOAuth.accessToken(id, rejected)`; its callers
    `AgentCore.kt` and `DesktopCore.kt`; `McpOAuth.start`, which takes the name instead of an id, and its callers; `ConnectorNamesTest` (new, `:agent-core`).
  - **Logic:**
    - *Name:* `idFor(name)` is the rule `add` has today, in one place, with the edge `_` removed after the cut instead of
      before, so an id given to it comes back unchanged. Signing in saves the token under it, so the connector
      finds the token. Saved connectors keep the id they were saved with. It returns null for an empty or
      reserved name, and then `McpOAuth.start` fails before anything is saved. `nameOf(id)` is the name shown for a service added by sign-in.
    - *Early expiry:* a 401 to an OAuth connector means nothing ran. `accessToken(id, rejected)` refreshes
      when the stored token is the rejected one, and the call is made once more.
    - *Right address only:* a sign-in counts only for the address it was made at (`OAuthTokens.resource`), and a key is
      given only while the saved connector has the address this source was made for. Another open AURA may have put
      another service under the same id.
  - **Done when:** `a service with a space in its name can be signed in to`, `a service with a long name can be signed in
    to`, `a token the server stopped accepting early is renewed` and `ConnectorNamesTest` pass.

- [x] **4. Long tool lists, odd tool names and answers that are not text.**
  - **What changes:** `Connectors.kt` (`offered`, `ToolNames` (new), `resultText` (new)); `ContextAssembler.clamp`; `HubTool.dispatch` in `ToolHub.kt`.
  - **Logic:**
    - *Long lists:* `offered` follows `nextCursor` until there is none, a cursor repeats, or 50 pages.
    - *Tool names:* a name providers accept (`[a-zA-Z0-9_-]`, 64 characters with the prefix) is kept. Another gets `_`
      for the other characters, is cut, and ends in a short hash of the server's name. The source keeps
      the map back. Pins, risk, the approval check, the card and Composio checks use the server's
      name (`ToolSpec.serverName` (new)), so a cut name hides nothing.
    - *Answers:* text parts as today, plus the text of an embedded resource and the address of a resource
      link. With no text at all: `structuredContent` as JSON, else a line naming what came ("an image").
    - *Cut emoji:* `clamp` never cuts between the two halves of a character, and `dispatch` replaces half
      characters in any tool's result.
  - **Done when:** every test in `RoughConnectorsTest` passes; `ConnectorNamesTest` shows that two odd tool names that clean to
    the same text stay different; `ContextAssemblerTest` passes.

- [x] **5. Two open AURAs keep each other's settings.**
  - **What changes:** `FileStore` in `DesktopStores.kt`; the comment of `RunningMarks`; `FileStoreTest` (new, `:desktop`).
  - **Logic:** a save takes a lock file (`<name>.lock`), reads the file again, puts only the changed keys on top and
    writes. A read loads the file again when its time or size changed. Values that are not on disk (a
    secret with no cipher, or a save that failed) are kept in memory on top of what the file says. Only a file that
    cannot be decoded is set aside as `.bad`. One that cannot be read at this moment leaves the values as they are.
  - **Done when:** `two open AURAs do not undo each other's settings` and `damaged settings and keys do not stop AURA
    from starting` pass; `FileStoreTest` shows that one store sees what another saved, that two stores saving from
    many threads lose nothing, and that a secret with no cipher stays in memory and out of the file.

- [x] **6. A web page cannot reach the user's own network.**
  - **What changes:** `OkHttpClient.Builder.publicOnly()` (new) beside `PublicDns` in `WebExtract.kt`; used by `WebExtract`
    and by `TaskResearch.httpGet` in `:app`, which had no check at all.
  - **Logic:** `PublicDns` checks names, but OkHttp does not ask it about an address written as a number.
    `publicOnly()` sets `PublicDns` and a network interceptor, which sees every hop, redirects included, after connecting and before
    the request is sent, and refuses when the address is not `PublicDns.isPublic`.
  - **Done when:** `a page on this computer is never read, however it is written`, `:agent-core:test --tests '*WebExtractTest*'` and
    `:app:testDebugUnitTest --tests '*TaskResearchTest*'` pass. The first one proves `publicOnly()` for both users.

- [x] **7. The model's provider is down.**
  - **What changes:** `AgentContextConfig`: `retryMaxAttempts` 10 to 5, `retryMaxTotalMs` 300 000 to 20 000, and their
    comments (`AgentRetryPolicy` builds the waits from these two); `ProviderOutage.kind` (new) in
    `ModelGateway.kt`; `AgentEngine.failureMessage`.
  - **Logic:**
    - *Waiting:* five tries with 1, 2, 4 and 8 seconds between. That stays under a minute even when
      a reply that was being streamed is asked for a second time without streaming. A wait the provider itself
      names is still followed in full (`serverWaitBudgetMs`).
    - *Words:* `kind` decides what went wrong, and both the message and the switch to another provider use it. It
      looks at the status code first, then for an unreadable answer, then at words. "Expected quotation mark"
      is not "quota". A dropped line is a connection problem. An unreadable answer is told as that.
  - **Done when:** the seven `RoughProviderTest` tests named `… is told …`, `… is not told …`, `… is not a wall of code` and `…
    told within a minute …` pass; `ProviderOutageTest`, `AgentRetryPolicyTest`, `AgentContextConfigTest` and `ServerRetryDelayTest` pass.

- [x] **8. The model itself makes no sense.**
  - **What changes:** `ToolArguments` (new, `agent/llm`), used by `OpenAiCompatProvider` and `AgentEngine.streaming`;
    `HubTool.gated`; `TurnState.blockedCalls` (new); the loop limit in `AgentEngine.execute`.
  - **Logic:**
    - *Unreadable tool call:* the provider's reply is repaired before the model library reads it, where
      AURA's other reply repairs are. Arguments that are not a JSON object become an object with one marker
      key holding the start of the text. `gated` answers a marked call with an error and runs nothing. Empty
      arguments mean "no arguments" and become `{}`. Only the client made by `ProviderRegistry.chatModel` does this: the older loop
      in `agent/` does not know the marker. A streamed call is repaired the same way before its pieces are
      joined.
    - *Repeating:* a call refused for having failed four times is counted for the whole turn. After ten, the turn
      ends as it does at the time limit: one last answer without tools.
  - **Done when:** every test in `RoughProviderTest` passes, and so does `AgentEngineTest` in `:app`.

- [x] **9. Schedules and watches keep their promises.**
  - **What changes:** `Scheduler.kt`: `Schedule.next`, `Schedule.MAX_EVERY_MINUTES` (new, 30 days), `JobStore.watch`, `JobStore.finished`,
    `JobRunner.run`, `scheduleTools`.
  - **Logic:**
    - *Clock changes:* a daily time is that time on the wall clock of that day, not minutes after midnight.
    - *Watches:* no check is planned later than the watch's end, so the last one is at the end. It is made
      if AURA gets to it within 15 minutes, the time between two looks at the schedules; later than that the
      watch ends without one, as today.
    - *Cancelled while running:* when the job is gone after its run, its chat is deleted and nobody is told.
    - *Closed while running:* the chat of a stopped run is deleted; the job is still due.
    - *Nonsense times:* `schedule_task` refuses a `daily_at` it cannot read even beside an interval. Intervals are checked
      before they are cut to an `Int`: 15 minutes to 30 days.
  - **Done when:** every test in `RoughSchedulesTest` passes, and so does `JobRunnerTest` in `:app`.

- [x] **10. The Scheduled tasks page says why.**
  - **What changes:** `Schedule.parseWhen` (new): a time read by `parseDailyAt`, or else minutes within the limits of step 9;
    `PagesState.addJob` and `SchedulesPage` both use it instead of their own two checks.
  - **Logic:** under the fields the page says what a valid time is when the typed one is not. With 20 schedules it
    says to cancel one first and the button is off, so nothing typed is lost.
  - **Done when:** `an interval is shown as often as it really runs`, `a negative or zero interval cannot be scheduled`
    and `the twenty-first schedule is not lost without a word` in `RoughWindowTest` pass. They type into the real page.

- [x] **11. Everything together.**
  - **What changes:** `agent-core/README.md`, `desktop/README.md`, `shared-ui/README.md` and the app's `agentcore/README.md` where they
    describe something that changed, with "Last reviewed"; `CHANGELOG.md` in the repo root; this file.
  - **Logic:** the docs say what is true now.
  - **Done when:** `./gradlew :app:testDebugUnitTest :mcp-server:test :mcp-contract:test :agent-core:test :desktop:test
    :app:assembleDebug` ends with BUILD SUCCESSFUL. This runs all 92 tests.
    (2027-01-02: BUILD SUCCESSFUL in 15m 49s; `:desktop` 170 tests, `:app` 1539, `:mcp-server` 1216, 0 failures.)

## Left out on purpose
- **Repeating a failed action by itself.** AURA cannot know whether the first one happened. The model is told
  to look.
- **A database instead of the settings file.** The lock and the second read fix the loss.
- **Refusing the address with a `SocketFactory`.** With a proxy on this computer every page would be refused.
- **Retrying for minutes when a provider names no wait.** A user who sees nothing for four minutes believes AURA is
  broken. "Try again" is one tap.
- **Switching provider after one unreadable answer.** One odd reply does not mean the provider is down.
