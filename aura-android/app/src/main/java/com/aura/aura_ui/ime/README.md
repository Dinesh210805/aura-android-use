# `ime/`: AURA's keyboard

> **Keep this file current.** Update it in the same commit as any change it describes.
>
> **Last reviewed:** 2026-12-30.

The keyboard AURA types on while the person watches, and the text fields behind `type_text`, `set_value` and
`edit_text`. What an edit means (finding the words, what changes, the safety checks) is not here: that is
`TextEdits` and `TextTools` in `:mcp-server`, which act on the `TextField` this folder hands over.

| File | What it does |
|---|---|
| `KeyboardSession.kt` | Brings the keyboard up for text work and gives the person's back: at the end of a run, on Pause, before any tool that is not text work (`KEEPS_KEYBOARD` in `:mcp-server`), or after 15 idle seconds. Owned by `AuraAccessibilityService`, which is what may switch keyboards (Android 11+). |
| `AuraKeyboardService.kt` | The Android keyboard. Started with no session open, it switches back by itself, so nobody is left with keys that do nothing. |
| `AuraKeyboardView.kt` | What the person sees: Pause, Mic and End, the clipboard line, the edits, the keys. Only the round buttons answer a finger. |
| `KeyboardControls.kt` | What Mic and End do; `AuraOverlayService`, which owns the call, sets it. |
| `ImeTextField.kt` | The field the keyboard is bound to, written key by key. |
| `NodeTextField.kt` | A field reached through accessibility, for when the keyboard is off or on Android 8 to 10. |
| `KeyMap.kt`, `TypingPace.kt` | Which key makes a character; which pieces a text is typed in, and how fast. |

Easy to break:
- The keyboard covers half the screen and makes the app lay itself out again. A look or a gesture while it is up
  sees or hits the wrong place, so it always closes first.
- Android draws a keyboard above AURA's floating buttons. Pause, Mic and End must stay on the keyboard itself.
- Chrome turns a lone line break into the Enter key, which submits. `TypingPace` never sends one alone.
