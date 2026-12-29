# AURA on the desktop

> **Last reviewed:** 2026-12-29. Update this file in the same commit as any change it describes.

The agent from [`:agent-core`](../agent-core/README.md) in a window and a terminal. It is the same agent
the Android app runs, without the phone's screen. It does not control PC apps.

## Run it
You need JDK 17, the Android SDK path in `aura-android/local.properties`, and
`aura-android/app/google-services.json` (see `AGENTS.md`), because Gradle sets up every module. From
`aura-android/` (`gradlew.bat` on Windows):
```
./gradlew :desktop:installDist
desktop/build/install/aura/bin/aura          # the window
desktop/build/install/aura/bin/aura chat     # the same agent in the terminal
desktop/build/install/aura/bin/aura help     # every command
```
The first start opens Settings: pick a provider, paste its key, save. Setting `AURA_KEY_<PROVIDER>`
(for example `AURA_KEY_GEMINI`) works too and is never written to disk.
Close AURA before you build again: Windows locks the files of a running program.

## The phone
Start [`aura-mcp-connect`](../../aura-mcp-connect/README.md) on this PC and pair it with the AURA app. The phone's
tools then appear on their own, and Settings shows "Connected". A phone app too old to send what is on
its screen makes AURA ask before each press.

## Where data is kept
`%APPDATA%/AURA` on Windows, `~/.aura-desktop` elsewhere; `--data <folder>` picks another place. Keys are
encrypted with Windows' own encryption (DPAPI). Other systems have no safe store here, so there keys come only from the
environment.

## Files
| File | What |
|---|---|
| `Main.kt` | The command line. No command opens the window. |
| `Terminal.kt` | `aura chat` and `aura run`. |
| `DesktopCore.kt` | Wires the agent for the PC: what `AgentCore.kt` is in `:app`. The window and the terminal use it and hold no agent logic. |
| `DesktopStores.kt`, `DesktopDatabase.kt` | Settings, encrypted keys and the database. |
| `DesktopAttachments.kt`, `DesktopTools.kt`, `DesktopSchedules.kt`, `DesktopConnectors.kt` | Files, web search, schedules (only while AURA is open; one program at a time runs them) and browser sign-in. |
| `BridgePhoneSource.kt` | The phone, through `aura-mcp-connect`. |
| `ui/Window.kt` | The window, its tray icon, and one task's log. |
| `ui/Desk.kt` | What is open and which tasks run. |
| `ui/Sidebar.kt`, `ui/Chat.kt`, `ui/Settings.kt`, `ui/Parts.kt` | The pages and their shared pieces. |
| `ui/Theme.kt` | The phone's Classic colours and type. Change together with `ui/theme/AuraTheme.kt` in `:app`. The fonts are read from `:app`'s `res/font`. |

## Tests
`./gradlew :desktop:test` runs the real engine and database against a local fake provider
(`FakeProvider.kt`). `WindowTest` clicks through the window and writes pictures of each page, light and
dark, to `desktop/build/window/`. Look at them after a change to `ui/`.
