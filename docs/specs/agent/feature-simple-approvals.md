# Simple approvals: two modes, cards only where they matter

> **Status:** dropped. **Written:** 2026-11-26. **Branch:** main.
>
> Replaced by `arch-approvals.md`, which designs approvals again from scratch.

## Goal
The user runs AURA on everyday phone tasks and is stopped by cards that make no sense. In the
on-device test run of 2026-11-26 (`benchmark/agenttest`):
- "Send in ChatGPT?" appeared three times for sending a prompt to ChatGPT. It was declined each
  time and the task failed.
- "AURA has read private content in this task. Open deeplink sends text off this phone" stopped a
  Google Keep shortcut and an Apple Music search link, neither of which sends anything off the
  phone. After the No, both tasks fell back to slow screen taps: 4.5 and 3 minutes.

In the user's words: payments, deletes and other things that can't be undone must always need
their yes, whatever the mode. A normal mode should check with them right before a message is
sent or an order is placed. A hands-free mode should not ask for permission at all, and the agent
should ask a question only when it is unsure what the user meant. No cards for "silly things like
typing in ChatGPT". The rules must be simple and dependable.

## End product
The agent page offers two modes:
- **Check before sending** (default): one Yes/No card right before a message, email or post
  reaches a person, or before a connector writes to the user's account.
- **Hands-free**: no cards for sends or posts, with one exception: a send right after the agent
  read a notification or a web page, because that is where a stranger can write "send this to
  everyone".

In both modes, paying, ordering, booking and deleting always show a card, and the user's blocked
apps and contacts are always refused.

Example, in Hands-free mode: "Ask ChatGPT for a monsoon poem, put it in a Word doc named Monsoon
Poem and share it to Joyboy". It runs with no card. In Check before sending mode, the same task
shows at most three cards: one when text first goes to ChatGPT, if the agent has read the screen
by then (the same once-per-task card a web search gets, since ChatGPT is a server off the phone),
one for Word's Share, and one for the send to Joyboy. It no longer shows three "Send in ChatGPT?"
cards.

## Out of scope
- **The live watch runner:** it is step 7 of `docs/specs/benchmark/feature-device-agent-tests.md`.
- **The three agent bugs the run found:** the WhatsApp link losing `+91`, the SMS left unsent and
  YouTube never pressing play. They need their own fix spec.
- **New card designs.** The card keeps its look; only when it appears changes.

## Steps
- [ ] **1. Two modes instead of three**
  - **What changes:**
    - `agentcore/SafetyGate.kt`: `ApprovalMode` loses `ASK_OFTEN`; its KDoc is rewritten as the
      table in step 2. Also: the `ASK_OFTEN` branch in `evaluate` (the "Open …?" card), the
      `ASK_OFTEN` arm of the `when` in `asks`, and the `ASK_OFTEN` mention in `OPENS_SOMETHING`'s
      KDoc. `OPENS_SOMETHING` itself stays for `blocked`.
    - `presentation/screens/agent/AgentHubScreen.kt`: the mode list and the icon map lose
      `ASK_OFTEN`. The two rows read "Check before sending" and "Hands-free", each with its
      one-line rule.
    - `agentcore/README.md`: the safety rules (rules 4, 5 and 7, and the mode paragraph).
  - **Logic:** `AgentCore.approvalMode` already falls back to `CONFIRM_SENDS` when the stored name
    does not parse, so a stored `ASK_OFTEN` becomes the default with no migration code. The enum
    keeps the names `CONFIRM_SENDS` and `HANDS_FREE`, so stored prefs stay valid; only the labels
    change.
  - **Done when:** `./gradlew :app:testDebugUnitTest --tests "*SafetyGateTest*"` passes, and the
    agent page on the phone shows exactly two modes.
  - **Evidence (2026-11-26), half:** `SafetyGateTest` passes (36 tests, 0 failures); no
    `ASK_OFTEN` is left in `app/src`. The agent page on the phone is still to be checked.

- [x] **2. Which taps are sends, and what each mode asks**
  - **What changes:** `agentcore/SafetyGate.kt` (`ALWAYS_ASK`, `effectiveRisk`, `ASSISTANT_APPS`
    (new); in `evaluate`, the secret check also reads `call.typed`, and the private-content branch
    asks in `HANDS_FREE` only when `readStrangerText(taint)` (new, shared by `asks`, this branch and step 3), so whether egress needs the user
    depends on the mode); `agentcore/ToolHub.kt` (the `ToolCallRequest` built
    in `HubTool.gated`: `appLabel` fetched for every `Send` label, `egress` true for an assistant
    send); `SafetyGateTest.kt` (tests (new), below).
  - **Logic:**

    | the call | Check before sending | Hands-free |
    |---|---|---|
    | pay, order, buy, book, subscribe, delete, uninstall (`ALWAYS_ASK`) | card | card |
    | Send, Post or Reply to a person, connector write | card | no card |
    | the same after the turn read a notification, web page or connector data (`STRANGER_TEXT`) | card | card |
    | a commit tap whose button label is unknown | card | card |
    | Send in an AI assistant app: text leaves for the assistant's server, like `web_search` | card once per task, after the turn read private content | card once per task, only after `STRANGER_TEXT` |
    | typing, opening apps and app links | no card | no card |
    | anything to a blocked app or contact; a password, key or card number going out | refused | refused |

    - `ALWAYS_ASK` gains `CommitKind.BOOK`: a booking costs money like an order does.
    - A Send tap in an AI assistant app is not a send to a person. `effectiveRisk` returns `ACT`
      for it when `call.appLabel` matches `ASSISTANT_APPS` (ChatGPT, Gemini, Claude, Perplexity,
      Copilot, Meta AI, DeepSeek, Grok; matched exactly, ignoring case). In `ToolHub`'s gate call
      the request is built with `egress = true` for that tap, so it takes the private-content path
      that `web_search` takes: one card per task at most, unlocked for the rest of the task by a
      yes (`unlocksEgress`). The secret check applies to `call.typed`: a password, key, card
      number or code typed into the assistant is refused.
    - Why hands-free still asks after stranger text: a notification or web page is where a
      stranger can write "send this to everyone". Those are the only sends hands-free stops.
  - **Done when:** `SafetyGateTest` passes with these new tests:
    - `hands-free sends to a person without a card`
    - `check-before-sending asks once for a send to a person`
    - `payments, bookings and deletes ask in both modes`
    - `an assistant send is ACT, not COMMIT, and asks once after private content in check mode`
    - `send in an assistant app asks in hands-free only after a notification or web page`
    - `a secret typed into an assistant app is refused`
    - `hands-free still asks for a send after a notification was read`
  - **Evidence (2026-11-26):** `SafetyGateTest` 36 tests, 0 failures, including the seven new
    ones and `hands-free web send-out asks only after stranger text, check mode after any private
    read`.

- [x] **3. The send card in hands-free**
  - **What changes:** `agentcore/ToolHub.kt` (`propose_action`, the line with
    `s.mode == ApprovalMode.HANDS_FREE && !turn.taint.tainted`); `ToolHubAskTest.kt` (a test
    (new)).
  - **Logic:** today hands-free skips the `propose_action` card only when the turn read nothing
    at all. Every task reads the screen, so the card nearly always shows. The condition becomes
    "the turn read no `STRANGER_TEXT`", the same rule as step 2. It uses `SafetyGate.readStrangerText` from step 2.
    - Unchanged on purpose: "Send, don't ask again in this chat" is offered only when the turn is
      untainted (`SEND_IN_CHAT.takeIf { !turn.taint.tainted }`), which in practice is never, since
      every task reads a screen. Hands-free no longer needs it.
  - **Done when:** `ToolHubAskTest` passes with `hands-free approves a send after reading the
    screen, and asks after reading a notification`.
  - **Evidence (2026-11-26):** `ToolHubAskTest` 4 tests, 0 failures, including `hands-free
    approves a send after reading the screen, and asks after reading a notification`.

- [x] **4. App links are not send-outs**
  - **What changes:** `agentcore/ToolHub.kt`: the `appFor` constructor parameter becomes
    `(url: String, pkg: String?) -> InstalledApp?`; `sendOut` gains a `pkg` argument (the call's
    `package_name`, read from `args` in `HubTool.gated`) and an `app-shortcut:` branch.
    `agentcore/AgentCore.kt`: `appFor` resolves with `setPackage(pkg)` when `pkg` is given.
    `ToolHubSendOutTest.kt`: two tests (new).
  - **Logic:** two real links were counted as leaving the phone:
    - `app-shortcut://com.google.android.keep/manifest_new_list_shortcut`. No app resolves the
      `app-shortcut` scheme, so `appFor` returned null. But this link carries no text: the bridge
      (`AppDeepLinkBridge.openShortcut`) only fires a shortcut the target app itself published, by
      its id. Today `sendOut` returns true for it, because the
      URL pattern matches it and `appFor` is null. A new first branch makes `app-shortcut:` never
      a send-out, like an Android action.
    - `https://music.apple.com/search?term=lo-fi`, opened with `package_name:
      com.apple.android.music`. The bridge pins the link to that app (`intent.setPackage`), but
      `appFor` resolved it without the pin, found the browser and returned null. `appFor(url,
      pkg)` now resolves with the same pin, so the link lands in Apple Music. It is still checked
      by `dictatedOnly`, so only the user's own words may ride along.
    - The private-content card stays for real web send-outs (`web_search`, `browser_*`,
      `web_extract`, a link that opens in a browser). In Hands-free it asks only after
      `STRANGER_TEXT`: the mode condition step 2 adds to `evaluate`'s private-content branch. Check before sending keeps today's rule:
      after any private read.
  - **Done when:** `ToolHubSendOutTest` passes with `an app shortcut link never sends out` and
    `a link pinned to a non-browser app stays on the phone`.
  - **Evidence (2026-11-26):** `ToolHubSendOutTest` 7 tests, 0 failures, including `an app
    shortcut link never sends out` and `a link pinned to a non-browser app stays on the phone`.
    `:app:assembleDebug` BUILD SUCCESSFUL.

- [x] **4b. A link opened by app name is not a send-out either**
  - **What changes:**
    - `agentcore/ToolHub.kt`: constructor parameter `packageFor: (name: String) -> String?` (new);
      `pinnedPackage` (new) reads `package_name`, else resolves `app_name`; `sendOut` takes `pinned`
      as a function, so the lookup runs only when the call holds a link. `"results"` joins
      `ROUTING_WORDS` and `"search_query"` joins `ROUTING_NAMES`.
    - `agentcore/AgentCore.kt`: passes `AppDeviceBridge.lookupApp`, the lookup `open_deeplink` uses.
    - `ToolHubSendOutTest.kt`: two tests (new).
  - **Logic:** on 2026-12-16 the agent opened
    `https://www.youtube.com/results?search_query=Interstellar+trailer` with `app_name: "YouTube"`
    and the private-content card showed. There were two causes:
    - `open_deeplink` accepts `app_name` and pins the link to that app, but the check read only
      `package_name`. Unpinned, the phone answers with the app chooser, so `appFor` returned null.
      The check now resolves the name with the same lookup as the tool, so the two cannot disagree.
    - `dictatedOnly` did not know YouTube's own search link. `results` and `search_query` carry no
      user data; the value must still be the user's own words.
    - A name that matches no app resolves to null and fails closed, as before.
  - **Done when:** `ToolHubSendOutTest` passes with `a link opened by app name stays on the phone`
    and `a YouTube search carrying words the user never said still sends out`.
  - **Evidence (2026-12-16):** `ToolHubSendOutTest` 9 tests, 0 failures, including both.

- [ ] **5. Checked on the phone**
  - **What changes:** `benchmark/agenttest/cases/chatgpt-poem-word-joyboy.json` (answers only
    `"joyboy": "Send"`).
  - **Logic:** install the debug build. The user sets the mode on the agent page before each run:
    Check before sending first, then Hands-free.
  - **Done when:**
    - `run chatgpt-poem-word-joyboy keep-checklist apple-music-play` in Check before sending: the
      ChatGPT run's `result.json` `questions` has no "Send in ChatGPT?" card (at most one
      private-content card, Word's Share and the send to Joyboy), and Keep and Apple Music have
      no `questions`;
    - the same ChatGPT case in Hands-free: `questions` is empty and the reply says it was shared
      to Joyboy.

## Left out on purpose
- **A third, stricter mode:** nobody used Ask often, and every card it added was a silly one.
- **Spotting AI assistant apps from their screens:** a fixed list of app names is simple and
  reliable. Its limit: a new assistant app asks as a normal send until it is added to
  `ASSISTANT_APPS`.
- **Dropping the card after notifications in hands-free:** that is the one path where a
  stranger's text can make AURA message the user's contacts.
- **Treating Share as not a commit:** a Share button sometimes opens the share sheet and sometimes
  publishes at once, and the label can't tell which. It stays a commit; in Hands-free that costs
  nothing.
- **Counting the screen as stranger text in hands-free:** a stranger's message shown in WhatsApp
  or Gmail can say "forward this to everyone", and hands-free would send it with no card. That is
  an accepted risk of choosing hands-free. Counting the screen would bring back a card on almost
  every task, because every task reads one. Secrets and the user's blocked contacts are still
  refused.
- **Refusing payments and deletes outright:** the user wants them gated, not banned; a card in
  every mode does that.
