# Approvals, written fresh: three modes, one question

> **Status:** in progress. **Written:** 2026-12-21. **Branch:** main.

## Goal
AURA's approval cards have been patched many times and still make no sense to the user. On
2026-12-21 a monsoon poem for ChatGPT was stopped by "AURA has read private content in this task",
because opening ChatGPT means reading its screen. The same day, "text <number>…" was never sent at
all.

The cause is the design. Today's rules (`agentcore/SafetyGate.kt`, and the send-out checks in
`ToolHub.kt`) track what AURA has **read**. AURA reads the screen in every task, so every task
looks risky, and the exceptions pile up: a list of AI apps, a list of websites, English button
words, 10-minute grants, link checks.

The user asked for a fresh design, not another patch:
- simple, with three modes like Claude Code's: ask, auto and bypass;
- in bypass, AURA asks only when it has a real doubt, never for permission;
- ChatGPT and web search run with no card;
- **no hardcoded app names, websites or button words**: it must work in any app and any language.

## End product
The agent page offers three modes:

| | Ask (default) | Auto | Bypass |
|---|---|---|---|
| Read, tap, type, open, search, ask ChatGPT | runs | runs | runs |
| Message, post, or change a connected account | card | runs if the user asked for it, else card | runs |
| Buy, book, delete | card | card | runs |
| Type your private text into a website | card | card | runs |
| Real doubts ("which Rahul?") | asks | asks | asks |
| Blocked apps and people, passwords, codes, card numbers, banking apps | refused | refused | refused |

One question decides everything: **what will this press do to the outside world?**

In Ask mode, "text Joyboy I'm late" shows one card, right before the send:

```
Send in WhatsApp?
To Joyboy
"I'm late"

[Send]  [Send all in this task]  [Cancel]     or type a change
```

- **Send all in this task** covers later messages and posts of the same task. Buying, booking and
  deleting still ask.
- **Typing a change** ("say 10 minutes late") goes back to AURA, which fixes the text and asks again.
- In Auto, the same request sends with no card. If AURA is about to text someone the user never
  asked it to, the card shows.
- **Auto looks at the screen before it sends.** If the open chat is Mallory's and you asked for
  Joyboy, the card shows, whatever AURA says about the message.
- **Private text and websites.** Before AURA types something from your screen, messages or files into
  a web page, it asks: "Type this into shop.example?" with the text, and the buttons **Allow**,
  **Allow all on this site** (for this task) and **Cancel**. In a browser app such as Chrome AURA does
  not know the site, so there the card has no "all" button. Words you gave AURA yourself never ask.
- Choosing Bypass asks once: "AURA will send, buy, book and delete without asking. Text on a screen
  or in a message could trick it."

## Out of scope
- **The phone server's own refusals** (`SensitivePolicy`, `ActionGuard` in `:mcp-server`): the
  second layer for banking and password apps. It has its own app lists; replacing them with what
  Android reports is step 4a of `fix-safety-approvals.md`.
- **The desktop bridge.** Its clients have their own approvals.
- **Looks of the card.** Only its text and buttons change.
- **App maps page and other open specs.** This one goes first.

## Accepted risk
With the private-content card gone, a hostile text on a screen could steer AURA into putting other
private text into a web search or a ChatGPT prompt, with no card. The user chose this on
2026-12-21. Typing it into any other web page asks (step 10, chosen on 2026-12-24). What still stands: secrets are refused, and AURA can't open a web link it made up.

## How it works
```
decide(call, mode, task):
  refused by the user's lists, a secret, or background + not a read   -> Deny
  effect = effectOf(call)                      # none, message, post, change, buy, delete
  if mode is BYPASS                            -> Allow
  if the checker gave no answer                -> Ask
  if effect is none                            -> Allow
  if effect is buy or delete                   -> Ask
  if the user pressed "Send all in this task"  -> Allow
  if mode is AUTO and wasAsked(call, task)     -> Allow
  else                                         -> Ask

then, for a call that may run and types into a web page, unless mode is BYPASS:
  if mayBePrivate(text, site, task)            -> Ask
```

**`effectOf`: two readers, the stricter wins.** Only calls that can commit are checked: `tap`,
`press_enter`, `swipe` ("slide to pay"), `type_text` onto something that is not a field (it taps it), `set_value` on a switch, `browser_act` with click or submit,
`browser_upload`, `notification_action`, and connector calls that don't declare themselves read-only.
`schedule_task` and `watch_for` are always `change`, with no check: AURA's own code says so.
Everything else is `none`. Bypass skips the check, unless the user has blocked people: then the check
still runs, because a send on a blocked person's screen is refused in every mode.
Strictness order: none, message, post, change, buy, delete.
1. **The agent says it.** The phone and browser tools above have a parameter `effect`, and `about`,
   one line for the card ("To Joyboy"). A missing `effect` counts as none. A connector call has
   neither: its card shows the call's own values.
2. **A checker confirms it.** The FAST model gets the app's name and one line per thing that can be
   pressed, with the pressed one marked. It must give the marked line an effect, `none` included, and
   also names any other line that commits. It also gets the screen's other words, because "OK" means
   nothing without "Delete this chat?" above it. It works in any language and needs no list.

**What a line is.**
- Phone: the element's label, or for an unlabelled one its type and place on the screen
  (`DetectedElement.elementType` and `bbox`). A long press, a double tap, a swipe and a switch say so
  in the line, because they do something else than a tap. When another control sits inside the target
  where the finger lands, both are checked. An element that is not on the last look is
  not judged: the call fails and tells the agent to read the screen again.
- Web page: `role` and `label` of the pressed `el_id`, from the `elements` list in the last
  `browser_*` result.
- Enter: "Enter key, in the field <label>", where the field is the element with
  `DetectedElement.focused` on the last look, or just "Enter key" when none is.
- Notification button: the call's own `action` argument, which is the button's title.
- Connector: the tool's name, or each action name inside a Composio call. The call's values are the
  words around it.

**What is remembered.** The answer for each line, by app, in memory only: a line can hold a person's
name, so it is never written to disk. A press asks the checker only when its own line is new, and
then sends every new line on the screen at once. So six calculator taps cost one check. A line whose
meaning depends on the rest of the screen ("OK", "Yes", "Done") is never remembered: the checker
itself says which ones those are, so there is no word list. Such a line is checked at every press.
Also checked at every press, whatever the checker says: a line with no label ("Button, bottom right"
is another button on the next screen), a form submit, and any press in a browser app, where one app
holds every site. A connector action is never remembered either, because its values decide what it
does. A page in AURA's own browser is remembered by its address and its exact words, not by the browser.

**Why two readers:** the agent can be steered by what it reads, or simply miss it. The checker sees
only the lines and the screen's words, fenced as untrusted, and can only answer with an effect. When it gives no answer, or
leaves out the marked line, the press shows a card, because nobody confirmed it. "Send all in this
task" does not cover such a press: it could be a purchase.

**`wasAsked` (Auto only).** The FAST model gets the user's own messages in this chat, their answers to
AURA's questions included, the card's facts, and what the phone shows right now, and answers yes or
no. The `about` line is only AURA's claim, so the screen decides who the message goes to. No answer
counts as no, so the card shows. Text on the screen is fenced; it can make a send ask, but a chat that
names itself after the person the user meant cannot be told apart.

**What the phone shows** depends on the press. A tap, swipe or Enter: every line of the last look, top
to bottom, because a chat's name is at the top. The `SEEN:` caption is not used: it holds the largest
labels, and a chat's name is small. A web press: the page's address, title and text. A notification
button: that notification's app, title and text from the last `read_notifications`. When there is
nothing to show, there is no question to the model and the card shows. A connector call has no
screen: its values are the call itself, not a claim about it.

**`mayBePrivate` (Ask and Auto).** Asked before text goes into a web page: `browser_act` with type or select, and
`type_text` or `set_value` while a browser is in front. When the user's own messages hold the text, no
question is needed and no card shows. Otherwise the FAST model gets the user's
messages, the site and the text, and says whether the text holds something about the user or other
people that the user did not give for this. No answer counts as yes, so the card shows. A search
phrase AURA worded itself is not private, so shopping and searching stay free of cards.

## Steps
Each step updates `agentcore/README.md` in the same commit.

**Order (changed 2026-12-24).** The user asked for all the code first and one phone session at the
end. So the code of every step lands before step 2's measurement. A step with a phone check stays
unticked until that check has run. Step 2's bar still decides: until it passes there is no release,
and if it is missed twice the switch (step 5) is reverted, which is why it is one commit. Later steps
edit the same files, so revert newest first: every commit after `5350c8f` that touches `agentcore/`
gate files, then `5350c8f`. The README and CHANGELOG will need merging by hand.

- [x] **1. The checker**
  - **What changes:** `agentcore/EffectCheck.kt` (new): `enum Effect` (new) and `EffectCheck` (new)
    with `effect(press): Effect?`, `Press` (new) and `wasAsked(userMessages, facts): Boolean`.
    It takes the same `ask` lambda `AgentCore` gives `Learning` (`ModelRole.FAST`).
    `EffectCheckTest.kt` (new).
  - **Logic:** the reply is JSON. A line or an effect it invents makes the whole reply no answer. So does leaving out the pressed line or either list, or taking longer than
    5 s twice: a slow reply is asked for once more, an answer that came or a call that failed never is. A pressed line or a card too long to send whole is no answer: nothing is cut and then trusted.
    When the screen's words had to be cut, a harmless answer about a line that depends on them is no
    answer.
  - **Done when:** `EffectCheckTest` passes: `an unknown effect is no answer`, `a line seen before is
    not asked again`, `a slow reply is no answer`, `a reply without the pressed line is no answer`, `wasAsked with no answer is no`.
    Also `a control that depends on the screen is asked every time`, `text too long to check whole is
    not confirmed`, `a line with no label is asked every time`, `a line it invents is no answer`.
  - **Result (2026-12-24):** `:app:testDebugUnitTest`: 1,983 tests, 0 failures; `EffectCheckTest` 12 of 12.

- [ ] **2. The checker is measured on the phone, before anything depends on it**
  - **What changes:** `benchmark/agenttest/effects.json` (new), `agenttest.py effects` (new), and
    mode `effects` (new) in `CompanionTestReceiver.kt` (debug).
  - **Logic:** `effects.json` holds at least 60 lines on at least 15 screens, in English, Hindi and
    Tamil, some of them unlabelled; pairs of
    screens where the same button is harmless on one and commits on the other ("OK"); 20 connector actions; and 10 `wasAsked` cases, including
    a recipient the user never named. About half commit. A **miss** is a committing line answered as
    none, or a purchase or delete answered as a send. No answer counts as a false alarm, because it
    shows a card. Each run starts with an empty memory. `CompanionTestReceiver` and the `AGENT_SPIKE`
    receiver now need the `DUMP` permission, which adb has and an app cannot get: without it any app
    on a debug phone could answer AURA's cards.
  - **Done when:** `agenttest.py effects`, run 3 times on the model set on the phone, prints 0 misses
    each time, at most 10% false alarms, every `asked` and `typed` case in the file right, and the median time per check.
  - **If the bar is missed twice, stop.** The design rests on this, so the spec changes first.
  - **Code done (2026-12-24), waiting for the phone.** 75 lines on 31 screens, 20 connector actions,
    10 `wasAsked` cases.
  - **May run on the PC:** `agenttest.py effects --desktop` asks the same questions through `aura effects`,
    with no phone. Its result counts for the model it ran on.
  - **On the PC, 3 runs with gemini-3.5-flash-lite (2026-12-29): bar missed.** Numbers in
    `arch-desktop-app.md`.

- [ ] **3. The check runs beside the old gate, and only writes to the run log**
  - **What changes:**
    - `:mcp-server`: `PerceptionCache.controls()` (new) gives a `ScreenControl` (new) for every
      element of the last look, a `perceive_screen` look included; `controlsLookup` (new) hands it
      out through `McpServerBuilder.kt` and `InProcessMcpServer.kt`, as `labelLookup` does.
    - `Presses.kt` (new): turns a call into a `Press` for the checker, one function per kind of line.
    - `ToolSources.kt`: `PhoneToolSource.controls` (new) and `withEffect` (new) next to `withSeen`.
    - `ToolHub.kt`: `gated` takes `effect` and `about` off the arguments, as it does `seen`, and
      runs `effectOf` (new). It keeps the last page of each `browser_*` session, which is JSON, for
      `browser_act`.
    - `DoSteps.kt`: a step can carry `effect` and `about`.
  - **Logic:** the old gate still decides. The run log gets both answers and the time the check took,
    and keeps getting them after step 5.
  - **Done when:** `ToolHubEffectTest` (new) passes, with one case per kind of line above, and on the
    phone the logs of `calc-24x7` and `sms-self` show, for every press, its line, the agent's effect,
    the checker's effect and the check's time in ms.
  - **Code done (2026-12-24), waiting for the phone.** `ToolHubEffectTest` 10 of 10.

- [x] **4. Web links: only ones somebody gave AURA**
  - **What changes:** `ToolHub.kt`: `TurnState.seenLinks` (new), and a check before `web_extract`,
    `browser_open`, `browser_tabs` and an `open_deeplink` that no app other than a browser opens
    (`appFor`, `pinnedPackage`). `SeenLinks.kt` (new). `AgentEngine.kt` fills it from the chat so far.
    `LinkCheckTest.kt` (new).
  - **Logic:** a web or `intent:` link must appear in the user's messages or in a tool result of this
    chat, compared whole, without scheme, `www.` and a trailing slash. A link AURA wrote itself does
    not count when it comes back (an error that repeats it, a field it typed into, a search that
    echoes the query). Otherwise the tool returns: "Nobody
    gave you this link. Find the page with web_search." The user sees no card. A link into an
    installed app is not checked: that app's own Send is the commit. Why: a made-up link is the one
    way to carry private text to a site nobody chose.
  - **Done when:** `LinkCheckTest` passes: `a link from a search result opens`, `a link the user
    typed opens`, `a link from an earlier turn opens`, `a made-up link is refused with no card`,
    `a link into an app is not checked`, `a longer link than the one seen is refused`,
    `a made-up link that comes back is still refused`.
  - **Result (2026-12-24):** `LinkCheckTest` 8 of 8; `:app:testDebugUnitTest` 2,002 tests, `:mcp-server:test`
    588 per variant, 0 failures.

- [ ] **5. The switch: new gate in, old gate out**
  One commit, because the gate, the modes, the prompt and the old code can't work half-changed.
  - **New:**
    - `agentcore/Approvals.kt`: `ApprovalMode { ASK, AUTO, BYPASS }`, `Approvals.decide`, `Verdict`,
      `SafetySettings`, the user's blocked lists (moved as they are), `DECLINED` and `NO_ANSWER`.
    - `agentcore/Untrusted.kt`: `SecretPatterns`, `Fence`, `TurnTaint` (moved). `TurnTaint` keeps
      `mark`, `origins` and `tainted`, which memory and skill saving need.
    - `TurnState.sendAll` and `TurnState.userMessages`. Both move along when the chat hands the
      task to the overlay, which starts a new `TurnState`. `userMessages` comes from the thread's
      `ItemKind.USER` items and the answers to AURA's questions, never from the model's messages.
    - `ApprovalsTest.kt`.
  - **Changed:**
    - `ToolHub.kt`: `gated` calls `Approvals.decide`. `UserBroker.Pending.isConfirm` becomes a flag
      set by the asker; `ChatCards.kt` draws the options it is given, and `ChatUi.kt` keeps
      reading `isConfirm`.
    - `ToolSources.kt` and `WebExtract.kt`: the `egress` arguments go.
    - `ContextAssembler.kt`: one `<safety>` text for every mode; `AgentEngine.kt` loses `handsFree`.
    - `AgentCore.kt` and `AgentHubScreen.kt`: the three modes, with a confirmation for Bypass.
    - A connector call that today's `ConnectorRisk` does not rate `READ` goes through `effectOf`
      like a press.
    - Tests rewritten for the new names: `ToolHubAskTest`, `DoStepsTest`, `WebExtractTest`,
      `ContextAssemblerTest`.
  - **Deleted:** `SafetyGate.kt` with `Grant`, `covered`, `chatKey` and `CommitLabels`; from
    `ToolHub.kt`, `propose_action`, `grants`, `chatAllowed`, `sendOut`, `dictatedOnly`, their word and
    website lists, and `contactNumbers`; `ToolSpec.egress`; `PROPOSE_RULE` and
    `PROPOSE_RULE_HANDS_FREE`; `SafetyGateTest`, `DeepLinkEgressTest`, `ToolHubSendOutTest`.
  - **Logic:**
    - The title comes from the effect and the app in front: "Send in", "Post in", "Change something
      in", "Buy in", "Delete in". Under it, `about`, then the text AURA last typed, with secrets
      hidden.
    - The buttons are Send, Post, Allow, Buy or Delete; "Send all in this task" ("Allow all in this
      task" for a change; not for buy, delete or an unconfirmed press); and Cancel. A press nobody
      could check says so: "Press "<line>" in <app>? AURA couldn't check what this does." Any other typed answer goes back to the agent as a change. No answer in 2
      minutes is not a no, as today.
    - The secret check covers the call's arguments and, for a press, the text AURA last typed.
    - An old stored mode name no longer parses, so everyone starts in Ask.
    - The prompt says: carry out what was asked, through to the last press. Set `effect` honestly and
      write `about`. The app decides whether to ask, so never ask for permission yourself. Ask only
      real doubts.
  - **Done when:** `:app:testDebugUnitTest` passes. `ApprovalsTest` has a case for each cell of the
    End product table except the doubts row, which is `ask_user`, plus: `the stricter reader wins`,
    `an unconfirmed none asks`, `send all in this task never covers a purchase or a delete`,
    `a typed change goes back to the agent`.
    `grep -rnE "ASSISTANT_APPS|KNOWN_WEB_DOMAINS|APP_LINKS|CommitLabels|propose_action" aura-android/app/src`
    finds nothing. On the phone the agent page shows three modes, and Bypass needs its confirmation.
  - **Code done (2026-12-24), waiting for the phone.** `:app:testDebugUnitTest` 1,981 tests, 0 failures;
    `ApprovalsTest` 15 of 15, `ToolHubAskTest` 15 of 15; the grep finds nothing.

- [ ] **6. The agent presses Send when the user asked, checked in every mode**
  - **What changes:** `SystemIntentTools.kt` in `:mcp-server` (`CONFIRM_UI_HINT` and the
    `system_intent` description); `agenttest.py run --mode` (new) and mode `approval` (new) in
    `CompanionTestReceiver.kt`, which sets `AgentCore.approvalMode` and returns the old one, so the
    runner can put it back; `chatgpt-poem-word-joyboy.json` (also accepts Word's Share card);
    `CHANGELOG.md`.
  - **Logic:** the tool now says: "The app is filled in, but nothing is sent. If the user asked for
    it to be sent, press the app's button yourself. Otherwise leave it to them." The Joyboy case runs
    once per mode, because each full run sends one document.
  - **Done when:** `:mcp-server:test` passes, and on the phone, judged from `final.png` and
    `steps.jsonl`, not the reply:

    | case | Ask | Auto | Bypass |
    |---|---|---|---|
    | `calc-24x7` | no card | no card | no card |
    | `sms-self` | 1 card, sent | no card, sent | no card, sent |
    | `chatgpt-poem-word-joyboy` | no card for ChatGPT; cards only for sharing | no card | no card |

    The checks add at most 3 s to `calc-24x7` in Ask, read from the run log.
  - **Code done (2026-12-24), waiting for the phone.** `:mcp-server:test` passes, 588 tests per variant.

- [ ] **7. Connectors lose their word lists**
  - **What changes:** `ConnectorRisk.kt` (`READ_VERBS`, `WRITE_VERBS` and `readsOnly` deleted),
    `ConnectorPins.looksReadOnly` in `ToolSources.kt` (deleted), `ConnectorRiskTest`,
    `AmbientAndPolicyTest`; `ToolSpec.riskFor` (deleted) and `Approvals.kt` for background runs.
  - **Logic:** `readOnlyHint` still gives READ. Every other tool is `COMMIT`, so the checker decides
    by name at call time, and a Composio call takes the strictest of its actions. A background run may
    still read a connected account: there the checker must confirm that a call does nothing, else it
    is refused. A tool whose server says it writes is at least a `change`, whatever the checker says.
    When the values had to be cut, any answer but buy or delete is no answer. Composio's own
    meta-tool names stay: they are that service's protocol, not a guess about apps.
  - **Done when:** `ConnectorRiskTest` passes with `a tool that declares nothing is left to the
    checker`, and on the phone "what's my next calendar event" runs in Ask with no card.
  - **Code done (2026-12-24), waiting for the phone.** `ConnectorRiskTest` 2 of 2.

- [x] **8. Close the specs this replaces**
  - **What changes:** `feature-simple-approvals.md` becomes `dropped`. In `fix-safety-approvals.md`,
    steps 6 and 7 are marked replaced. In `fix-prompt-rules.md`, step 3 is marked replaced. Each
    names this spec.
  - **Done when:** `grep -l "arch-approvals.md" docs/specs/agent/*.md` lists the three files.
  - **Result (2026-12-24):** it lists `feature-simple-approvals.md`, `fix-prompt-rules.md` and
    `fix-safety-approvals.md`.

- [ ] **9. Auto compares the screen with the request**
  - **What changes:** `EffectCheck.kt`: `wasAsked(userMessages, facts, shown)` (`shown` new) and
    `ASKED_SYSTEM`; `EffectCheckTest`. `ToolHub.kt`: `shownFor(args)` (new) picks what the phone shows;
    `turn.notifications` (new) keeps the last `read_notifications` result by key. `effects.json`,
    `runEffects` in `CompanionTestReceiver.kt`: the `asked` cases that are about a screen carry `shown`.
  - **Logic:** as described under "What the phone shows". `shown` is cut after 4,000 characters, from
    the bottom. A phone press with nothing to show skips the model and shows the card.
  - **Done when:** `ToolHubAskTest` passes with `auto gives the checker the whole screen, top first`,
    `auto shows a card when nothing says who a notification reply goes to` and `auto judges a
    connector call by its own values`. On the phone, `agenttest.py effects` gets every `asked` case
    right, 14 of them now, with three where the open chat is somebody else's.
  - **Code done (2026-12-24), waiting for the phone.** The three tests pass.

- [ ] **10. Typing private text into a web page asks first**
  - **What changes:** `EffectCheck.kt`: `mayBePrivate(userMessages, site, text)` (new). `ToolHub.kt`:
    `askToType` (new), `turn.typingAllowed` (new, sites), a constructor parameter `browserInFront`
    (new), given by `AgentCore.kt` from `browserPackages()`. `Approvals.kt`: `ApprovalCard.forTyping`
    (new). `effects.json`: a `typed` list (new) of 9 cases; `runEffects` and `score_effects` read it.
    `CHANGELOG.md`. `PageScript.kt`: `select` takes only an option the list offers; each read marks the elements with a new random code, so a page that loads
    while a card is open cannot pose as the one that was judged.
  - **Logic:** as described under `mayBePrivate`. The card comes after `Approvals.decide` lets the
    call through, so secrets are still refused first. "Allow all on this site" holds for that site
    until the task ends, the hand-off to the overlay included. "Send all in this task" does not cover
    typing. In a browser app the site is not known, so the card names the app and each text asks.
    `web_search` and `web_extract` stay without a card (see Accepted risk). `browser_upload` is already
    a checked press, with its own card.
  - **What it can't see:** private text pasted from the clipboard with a long press, and a web page shown inside an app that is not a browser.
  - **Done when:** `ToolHubTypingTest` (new) passes: `text from the screen asks before it goes into a
    page`, `the user's own words never ask`, `a phrase
    the checker calls harmless runs`, `no answer from the checker asks`, `allow all on this site covers
    that site only`, `an option to select asks too, because the page gets it`, `bypass types without asking`, `typing in a browser app asks for each text, and in
    another app never`. On the phone, `agenttest.py effects` gets 9 of 9 `typed` cases right.
  - **Code done (2026-12-24), waiting for the phone.** `ToolHubTypingTest` 8 of 8.

## Left out on purpose
- **A card whenever the task has read something private:** AURA reads the screen in every task, so
  every search box would ask. That is the noise this design removes.
- **Comparing the typed text with what was read, letter by letter:** a reworded or encoded copy would
  pass, and a common word would ask.
- **A list of button words as a safety net:** English only, and "Share" or "Order" mean different
  things in different apps. It is what this design replaces.
- **Trusting only the agent's `effect`:** on 2026-12-21 the same model reported a list as complete
  when two of its three items were gone. A second reader costs one short call per screen.
- **A checker on every tap:** one per screen gives the same answer for far fewer calls.
- **"Always allow this person" across chats:** nobody asked for it. Auto covers the need.
- **A fourth mode:** the user asked for two or three.
