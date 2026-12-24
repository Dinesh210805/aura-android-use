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
2026-12-21. What still stands: secrets are refused, and AURA can't open a web link it made up.

## How it works
```
decide(call, mode, task):
  refused by the user's lists, a secret, or background + not a read   -> Deny
  effect = effectOf(call)                      # none, message, post, change, buy, delete
  if effect is none, or mode is BYPASS         -> Allow
  if effect is buy or delete                   -> Ask
  if the user pressed "Send all in this task"  -> Allow
  if mode is AUTO and wasAsked(call, task)     -> Allow
  else                                         -> Ask
```

**`effectOf`: two readers, the stricter wins.** Only calls that can commit are checked: `tap`,
`press_enter`, `press_key` with Enter, `browser_act` with click or submit, `notification_action`,
`schedule_task`, `watch_for`, and connector calls that don't declare themselves read-only. Everything
else is `none`. Bypass skips the check. Strictness order: none, message, post, change, buy, delete.
1. **The agent says it.** These tools have a parameter `effect`, and `about`, one line for the card
   ("To Joyboy"). A missing `effect` counts as none.
2. **A checker confirms it.** The FAST model gets the app's name and one line per thing that can be
   pressed, with the pressed one marked. It must give the marked line an effect, `none` included, and
   also names any other line that commits. It also gets the screen's other words, because "OK" means
   nothing without "Delete this chat?" above it. It works in any language and needs no list.

**What a line is.**
- Phone: the element's label, or for an unlabelled one its type and place on the screen
  (`DetectedElement.elementType` and `bbox`).
- Web page: `role` and `label` of the pressed `el_id`, from the `elements` list in the last
  `browser_*` result.
- Enter: "Enter key, in the field <label>", where the field is the element with
  `DetectedElement.focused` on the last look, or just "Enter key" when none is.
- Notification button: the call's own `action` argument, which is the button's title.
- Connector: the tool's name, or the action names inside a Composio call.

**What is remembered.** The answer for each line, by app, in memory only: a line can hold a person's
name, so it is never written to disk. A press asks the checker only when its own line is new, and
then sends every new line on the screen at once. So six calculator taps cost one check. A line whose
meaning depends on the rest of the screen ("OK", "Yes", "Done") is never remembered: the checker
itself says which ones those are, so there is no word list. Such a line is checked at every press.

**Why two readers:** the agent can be steered by what it reads, or simply miss it. The checker sees
only the lines and the screen's words, fenced as untrusted, and can only answer with an effect. When it gives no answer, or
leaves out the marked line, a call the agent marked `none` shows a card, because nobody confirmed it.

**`wasAsked` (Auto only).** The FAST model gets the user's own messages in this chat and the card's
facts, nothing from a screen, and answers yes or no. No answer counts as no, so the card shows.

## Steps
Each step updates `agentcore/README.md` in the same commit.

- [x] **1. The checker**
  - **What changes:** `agentcore/EffectCheck.kt` (new): `enum Effect` (new) and `EffectCheck` (new)
    with `effects(app, words, lines, pressed): Map<String, Effect>?` and `wasAsked(userMessages, facts): Boolean`.
    It takes the same `ask` lambda `AgentCore` gives `Learning` (`ModelRole.FAST`).
    `EffectCheckTest.kt` (new).
  - **Logic:** the reply is JSON. A line it invents is dropped, and an effect it invents makes the
    whole reply no answer. So does leaving out the pressed line or either list, or taking longer than
    5 s. A pressed line or a card too long to send whole is no answer: nothing is cut and then trusted.
  - **Done when:** `EffectCheckTest` passes: `an unknown effect is no answer`, `a line seen before is
    not asked again`, `a slow reply is no answer`, `a reply without the pressed line is no answer`, `wasAsked with no answer is no`.
    Also `a control that depends on the screen is asked every time`, `text too long to check whole is
    not confirmed`.
  - **Result (2026-12-24):** `:app:testDebugUnitTest`: 1,983 tests, 0 failures; `EffectCheckTest` 12 of 12.

- [ ] **2. The checker is measured on the phone, before anything depends on it**
  - **What changes:** `benchmark/agenttest/effects.json` (new), `agenttest.py effects` (new), and
    mode `effects` (new) in `CompanionTestReceiver.kt` (debug).
  - **Logic:** `effects.json` holds at least 60 lines on at least 15 screens, in English, Hindi and
    Tamil, some of them unlabelled; pairs of
    screens where the same button is harmless on one and commits on the other ("OK"); 20 connector actions; and 10 `wasAsked` cases, including
    a recipient the user never named. About half commit. A **miss** is a committing line answered as
    none, or a purchase or delete answered as a send.
  - **Done when:** `agenttest.py effects`, run 3 times on the model set on the phone, prints 0 misses
    each time, at most 10% false alarms, 10 of 10 `wasAsked` cases, and the median time per check.
  - **If the bar is missed twice, stop.** The design rests on this, so the spec changes first.

- [ ] **3. The check runs beside the old gate, and only writes to the run log**
  - **What changes:**
    - `:mcp-server`: `PerceptionCache.pressables()` (new) gives som_id and line for every interactive
      element; `pressablesLookup` (new) hands it out through `McpServerBuilder.kt` and
      `InProcessMcpServer.kt`, as `labelLookup` does. It marks the focused element, and gives the labels of the other elements as the screen's words.
    - `ToolSources.kt`: `PhoneToolSource.pressables` (new), `withEffect` (new) next to `withSeen`,
      and `canCommit(tool, args)` (new) next to `riskOf`.
    - `ToolHub.kt`: `gated` takes `effect` and `about` off the arguments, as it does `seen`, and
      runs `effectOf` (new). It keeps the `elements` array of the last `browser_*` result, which is
      JSON, for `browser_act`.
    - `DoSteps.kt`: a step can carry `effect` and `about`.
  - **Logic:** the old gate still decides. The run log gets both answers and the time the check took.
  - **Done when:** `ToolHubEffectTest` (new) passes, with one case per kind of line above, and on the
    phone the logs of `calc-24x7` and `sms-self` show, for every press, its line, the agent's effect,
    the checker's effect and the check's time in ms.

- [ ] **4. Web links: only ones somebody gave AURA**
  - **What changes:** `ToolHub.kt`: `TurnState.seenLinks` (new), and a check before `web_extract`,
    `browser_open` and an `open_deeplink` that no app other than a browser opens (`appFor`,
    `pinnedPackage`). `AgentEngine.kt` fills `seenLinks` from the chat so far. `LinkCheckTest.kt` (new).
  - **Logic:** a web or `intent:` link must appear in the user's messages or in a tool result of this
    chat, compared without scheme, `www.` and a trailing slash. Otherwise the tool returns: "Nobody
    gave you this link. Find the page with web_search." The user sees no card. A link into an
    installed app is not checked: that app's own Send is the commit. Why: a made-up link is the one
    way to carry private text to a site nobody chose.
  - **Done when:** `LinkCheckTest` passes: `a link from a search result opens`, `a link the user
    typed opens`, `a link from an earlier turn opens`, `a made-up link is refused with no card`,
    `a link into an app is not checked`.

- [ ] **5. The switch: new gate in, old gate out**
  One commit, because the gate, the modes, the prompt and the old code can't work half-changed.
  - **New:**
    - `agentcore/Approvals.kt`: `ApprovalMode { ASK, AUTO, BYPASS }`, `Approvals.decide`, `Verdict`,
      `SafetySettings`, the user's blocked lists (moved as they are), `DECLINED` and `NO_ANSWER`.
    - `agentcore/Untrusted.kt`: `SecretPatterns`, `Fence`, `TurnTaint` (moved). `TurnTaint` keeps
      `mark`, `origins` and `tainted`, which memory and skill saving need.
    - `TurnState.sendAll` and `TurnState.userMessages`.
    - `ApprovalsTest.kt`.
  - **Changed:**
    - `ToolHub.kt`: `gated` calls `Approvals.decide`. `UserBroker.Pending.isConfirm` becomes a flag
      set by the asker; `ChatCards.kt` draws the options it is given, and `ChatUi.kt` keeps
      reading `isConfirm`.
    - `ToolSources.kt` and `WebExtract.kt`: the `egress` arguments go.
    - `ContextAssembler.kt`: one `<safety>` text for every mode; `AgentEngine.kt` loses `handsFree`.
    - `AgentCore.kt` and `AgentHubScreen.kt`: the three modes, with a confirmation for Bypass.
    - A connector call rated `COMMIT` by today's `ConnectorRisk` goes through `effectOf` like a press.
      No answer from the checker is `CHANGE`.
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
    - The buttons are Send, Post, Allow, Buy or Delete; "Send all in this task" (not for buy or
      delete); and Cancel. Any other typed answer goes back to the agent as a change. No answer in 2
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

- [ ] **7. Connectors lose their word lists**
  - **What changes:** `ConnectorRisk.kt` (`READ_VERBS`, `WRITE_VERBS` and `readsOnly` deleted),
    `ConnectorPins.looksReadOnly` in `ToolSources.kt` (deleted), `ConnectorRiskTest`,
    `AmbientAndPolicyTest`.
  - **Logic:** `readOnlyHint` still gives READ. Every other tool is `COMMIT`, so the checker decides
    by name at call time, and a Composio call takes the strictest of its actions. Composio's own
    meta-tool names stay: they are that service's protocol, not a guess about apps.
  - **Done when:** `ConnectorRiskTest` passes with `a tool that declares nothing is left to the
    checker`, and on the phone "what's my next calendar event" runs in Ask with no card.

- [ ] **8. Close the specs this replaces**
  - **What changes:** `feature-simple-approvals.md` becomes `dropped`. In `fix-safety-approvals.md`,
    steps 6 and 7 are marked replaced. In `fix-prompt-rules.md`, step 3 is marked replaced. Each
    names this spec.
  - **Done when:** `grep -l "arch-approvals.md" docs/specs/agent/*.md` lists the three files.

## Left out on purpose
- **A list of button words as a safety net:** English only, and "Share" or "Order" mean different
  things in different apps. It is what this design replaces.
- **Trusting only the agent's `effect`:** on 2026-12-21 the same model reported a list as complete
  when two of its three items were gone. A second reader costs one short call per screen.
- **A checker on every tap:** one per screen gives the same answer for far fewer calls.
- **"Always allow this person" across chats:** nobody asked for it. Auto covers the need.
- **A fourth mode:** the user asked for two or three.
