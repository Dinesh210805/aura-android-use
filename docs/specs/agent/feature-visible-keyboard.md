# A visible keyboard for the agent, with real text editing

> **Status:** done. **Written:** 2026-12-30. **Branch:** feat/agent-keyboard (on feat/live-call).

## Goal
The user wants AURA to stop struggling with text: "it must not struggle with typing, editing or anything
related to text". They want to see it type, key by key, on a keyboard in the app's look, and they want AURA
to know what it copied.

Today:
- `type_text` can only overwrite a whole field. There is no way to change one word, add to the end, select,
  copy, cut, paste, undo or start a new line. `press_enter` submits.
- In apps without an accessibility text field, text goes in through `AuraKeyboardService`, which is invisible
  and adds to the old text instead of replacing it.
- Android 10+ lets only the app in front or the active keyboard read the clipboard, so `clipboard` read
  usually fails.
- After typing, AURA hides the keyboard, so the user sees text appear from nowhere.

## End product
The user says: "In my note, change Monday to Friday, add 'bring the keys' at the end, and copy it all."
AURA's keyboard slides up. "Monday" is selected in the note, then the keys F-r-i-d-a-y light up one by one.
The new line is typed the same way. `Copy` lights up, and the strip shows the copied text.
AURA answers with the text it read back. Then the user's own keyboard is the active one again.

```
[ Pause ]            [ Mic ] [ End ]     Mic and End only during a voice call
Copied: "Meet on Friday, bring the k…"   hidden for passwords, card numbers and codes
Select   Copy   Cut   Paste   Undo       lights up when AURA does it
 q  w  e  r  t  y  u  i  o  p            the pressed key lights up
  a  s  d  f  g  h  j  k  l
 ⇧  z  x  c  v  b  n  m  ⌫
123   ,       space       .   ⏎
```

- It shows only while AURA handles text. Any look at the screen, any gesture, the end of the run, Pause, or
  15 seconds without text work closes it.
- Only Pause, Mic and End react to a finger. Other touches do nothing, and do not pause AURA.
- Pause stops the typing, keeps what is typed, and gives the user's keyboard back.
- While it is up, the floating Pause and Mic buttons hide, because Android draws a keyboard above them. They
  return when it closes. **The user must always be able to reach Pause, Mic and End.**
- Short text is typed at a natural pace. Longer text speeds up, so any text takes about 4 seconds.
- Keyboard off, or Android 8 to 10 (an app cannot switch keyboards there): AURA types the old way and says so
  once. An edit that cannot be done that way fails with the reason.

## Out of scope
- The user typing on it, autocorrect, suggestions, swipe typing, an emoji panel (AURA can still insert emoji):
  that is a daily keyboard, a project of its own.
- Clipboard history: the user chose the current clip only.
- Copying text that is not in a field: AURA reads it from the screen and uses `clipboard` write.
- AURA's own browser (`browser_act`), which types into its page directly.
- The website's tool list: it changes with the release.

## Design
**Who does what.** `:mcp-server` holds all logic: finding the phrase, what an edit changes, the safety checks,
the read-back. `:app` hands it a `TextField` (new): read, select, write, press Enter. There are two real ones,
`ImeTextField` (the keyboard) and `NodeTextField` (accessibility), and `MockPhone` has a third for tests.

| | `ImeTextField` | `NodeTextField` |
|---|---|---|
| read | `InputConnection`: text before the cursor, selected, after it | the node's text and selection |
| select | `setSelection` | `ACTION_SET_SELECTION` |
| write | `commitText`, in pieces | `ACTION_SET_TEXT` with the whole new text |

Copy writes the selected text to `ClipboardManager`; paste reads it and writes it into the field; undo writes back
the text from before the last edit. Reading the clipboard works because AURA's keyboard is then the active one.

**The tool.** `edit_text(action, find?, text?, nth?, at?, som_id?)`:

| action | does |
|---|---|
| `read` | returns the field's text, the selection and the clipboard |
| `select` | selects `find`, or everything |
| `replace` | puts `text` in place of the target |
| `insert` | adds `text` at `at`: `start`, `end`, `cursor` (default); or right after `find` |
| `new_line` | the same with a line break; refused in a one-line field |
| `delete`, `copy`, `cut` | act on the target |
| `paste` | puts the clipboard at the cursor, over the selection, or over `find` |
| `undo` | puts back the field as it was before AURA's last edit |

The *target* is `find`; without it, the selection; without one, the whole field. `find` is matched exactly,
then ignoring case. No match, or several without `nth`, changes nothing and says how many there are.
Every result holds the field's text, the selection and, after copy, cut, paste and read, the clipboard, all read
back from the phone.

`type_text` and `set_value` keep their meaning: the field ends up holding exactly this text. They use the same
`TextField`, so they are typed on the visible keyboard and replace the old text in every app.

**Safety**
- Text from `edit_text` passes the same `SensitivePolicy` as `type_text`. A clip is screened before it is pasted
  or returned.
- A password field is never read back, copied or shown on the keys.
- In a browser, `paste` is refused and the agent is told to read the clipboard and `insert` the text, so that
  `mayBePrivate` judges the real words (`arch-approvals.md`).
- A line break is never sent as an Enter key, so `edit_text` cannot submit what `press_enter` would ask about.

**The user is never left on AURA's keyboard.** The id of the user's keyboard is saved before switching
(preferences file `aura_keyboard`, key `user_ime`), so it survives a crash, and is never overwritten with AURA's own. A keyboard that starts without an open session switches back by itself; this
covers a crash, a restart, and picking it by hand.

## Steps
- [x] **1. The editing rules**
  - **What changes:** `mcp-server/.../text/TextEdits.kt` (new): `TextState` (new), `TextEdits.plan` (new);
    `mcp-server/.../bridge/TextField.kt` (new): `TextField`, `WriteResult` (new).
  - **Logic:** `plan(action, state, find, text, nth, at)` gives the range to select and the text to put there, or an
    error. Pure.
  - **Done when:** `./gradlew :mcp-server:test --tests "*TextEditsTest"` passes: phrase, `nth`, ambiguous, not
    found, ignoring case, emoji, empty field, selection as target.
- [x] **2. The tool**
  - **What changes:** `mcp-server/.../tools/TextTools.kt` (new) with `registerTextTools` (new);
    `DeviceBridge.openTextField` and `closeKeyboard` (new, with defaults); `type_text` in `AppTools.kt` and
    `setText` in `StepTools.kt` use the field first and `typeTextAt` when there is none. `edit_text` joins every
    list that names `type_text` in `:mcp-contract`, `:mcp-server`, `:agent-core` and `:app`. `scopedTool`, after every
    gate has passed and just before the handler, calls `closeKeyboard` unless the tool is in `KEEPS_KEYBOARD` (new).
    It joins: `McpToolScopes`, `SensitivePolicy`, `McpToolCatalog`, `ActionGuard.SCREEN_CHANGING_TOOLS`,
    `ForegroundGuard`, `CapabilityNarrative`, `STEP_TOOLS`, `OTP_SOURCE_TOOLS`; `PhoneTools.SCREEN_TOOLS`,
    `Approvals.KEEPS_TEXT_HERE`, `ToolHub.TYPING`, `StepRunner.CHAIN_ACTIONS`, `Presses`, `RunJournal`,
    `PathStepSanitizer`; `DeferredTools`, `StatusNarrationHook`, `ToolVerbs`, `StepPill`, `ArgSanityHook`. It does
    not join the lists that make the agent look after an action (`PostActionObservation.OBSERVED_TOOLS`,
    `ContextAssembler.SCREEN_CHANGING`, `ScreenAfterAction`): it reads the field back itself, and a look would close
    the keyboard between two edits. `clipboard` read stops using the app-name rules, which refuse any copied sentence
    with "bank" or "cities" in it. The `type_text` wording and the "works in EVERY app"
    paragraph of `AuraInstructions` are cut to pay for the new description.
  - **Done when:** `:mcp-server:test` passes with new bench scenarios E1 to E10 (replace a word, append a line,
    copy and read back, cut and paste, ambiguous phrase, undo, password, card number on the clipboard, one-line
    field, a look closes the keyboard) and `ToolDescriptionBudgetTest`; `:agent-core:test` passes with a test that
    `paste` in a browser is refused and `insert` asks like `type_text`.
- [x] **3. The keyboard**
  - **What changes:** `ime/AuraKeyboardService.kt`; `ime/AuraKeyboardView.kt`, `ime/KeyMap.kt`,
    `ime/TypingPace.kt`, `ime/KeyboardSession.kt`, `ime/ImeTextField.kt`, `ime/NodeTextField.kt` (all new);
    `AppDeviceBridge`; `typeViaIme` in `AuraAccessibilityService` is deleted. The permission text, manifest and
    `aura_ime.xml` comments stop saying the keyboard is invisible.
  - **Logic:** open: hide the user's keyboard, focus the field (tap only when it is not focused), save the user's
    keyboard id, switch, wait until a text field of another app is bound, show. Write: select, then commit in
    pieces of whole characters, stamping `noteDispatch(TYPE)` and checking Pause and the bound field before each.
    Close: switch back; also on run end, Pause and 15 s idle.
  - **Done when:** `:app:testDebugUnitTest` passes with `TypingPaceTest`, `KeyMapTest` and `AuraKeyboardViewTest`
    (new, Robolectric): every ASCII letter, digit and the common signs has a key; the planned pauses for 500 characters add up to at most 4 s; pieces join
    to the text and never split an emoji.
- [x] **4. Pause, Mic and End on the keyboard**
  - **What changes:** `ime/KeyboardControls.kt` (new); `AuraOverlayService` gives it the handlers the floating
    buttons use, and `VoiceLoop.end` for End; `PausePillOverlay` hides while the keyboard is shown; a touch
    inside the keyboard's bounds is dropped where `AuraAccessibilityService` hands `TouchWatchOverlay` touches to
    `ControlLockStore.onHumanTouch`.
  - **Done when:** `AuraKeyboardViewTest` shows: Pause always there; Mic and End only in a call; each runs its
    handler; a key does nothing.
- [x] **5. The four proofs on the phone**
  - **Done when:** seen on the device, with the field's text read back after each:
    1. Note: type two lines, replace one word, add a line, select all, copy; the strip shows that text.
    2. Copy one sentence from the note into a WhatsApp chat box, not sent, and it matches.
    3. Rapido, or another app whose field accessibility cannot edit (name it): type a place, clear it, type another; nothing is left over.
    4. Chrome: fill a form field, then change one word of it.
    After each, `adb shell settings get secure default_input_method` names the user's own keyboard.
  - **Result (2026-12-30, OnePlus, Android 16):** all four seen, Gboard back after each. In 2, `paste` put in exactly
    the copied sentence; the box had an old draft, so the last run replaced its text with the copied words. App in 3:
    Rapido. Also seen in a Gemini Live call with the keyboard up: Pause, Mic and End all visible, Mic mutes and
    unmutes, End hangs up, a letter key does nothing. AURA killed with its keyboard up: Gboard was back within 4 s.

## Left out on purpose
- The app's own Copy, Paste and Undo commands: they answer late or not at all in some apps, and undo takes back
  a few letters of key-by-key typing. Reading and writing the text is the same everywhere.
- The accessibility input method of Android 13+: it gives no visible keyboard and no clipboard.
- Lifting the floating buttons above the keyboard: they would cover the message box and Send of chat apps.
- Tapping the drawn keys with real gestures: slower, and a missed key is a wrong letter.
