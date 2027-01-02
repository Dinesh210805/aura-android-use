# AURA on the desktop

> **Last reviewed:** 2027-01-02. Update this file in the same commit as any change it describes.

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
The first start opens Settings: "Add an API key", paste it, save. Setting `AURA_KEY_<PROVIDER>`
(for example `AURA_KEY_GEMINI`) works too and is never written to disk.
Close AURA before you build again: Windows locks the files of a running program.

## Install it on Windows
```
./gradlew :desktop:installer:packageExe      # writes desktop/installer/build/compose/binaries/main/exe/AURA-<version>.exe
```
Run that file. AURA is then in the Start menu and on the desktop, with its own Java, and needs no administrator. It opens
the window only; for the terminal commands use the build above. Both share the same data folder. To update, commit, build
and run the new installer: the version counts commits, and Windows replaces only an older one. Quit AURA first.
The installer is not signed, so another PC shows a SmartScreen warning.

## The phone
Start [`aura-mcp-connect`](../../aura-mcp-connect/README.md) on this PC and pair it with the AURA app. The phone's
tools then appear on their own, and Settings shows "Connected". A phone app too old to send what is on
its screen makes AURA ask before each press.

## Talk with AURA
The round AURA button in the message box starts a voice call with Gemini Live. It needs a Gemini key, whichever
provider the agent uses. Requests go to the open chat, and AURA says the result aloud. A click on the mic mutes it;
Ctrl+Space does the same, and is the button to hold in push to talk. A card is answered by voice or with a click;
a yes to buying or deleting needs the click. Settings > Voice calls has the microphone, the Live model and the voice. The sound goes through the system's
default microphone and speakers.

## Where data is kept
`%APPDATA%/AURA` on Windows, `~/.aura-desktop` elsewhere; `--data <folder>` picks another place. Keys are
encrypted with Windows' own encryption (DPAPI). Other systems have no safe store here, so there keys come only from the
environment.

## Files
| File | What |
|---|---|
| `Main.kt` | The command line. No command opens the window. |
| `Terminal.kt` | `aura chat` and `aura run`. |
| `DesktopCore.kt` | Wires the agent for the PC: what `AgentCore.kt` is in `:app`. Both are an `AppCore` (`:agent-core`), which is all the shared screens may ask for. The window and the terminal use it and hold no agent logic. |
| `DesktopStores.kt`, `DesktopDatabase.kt` | Settings, encrypted keys, the marks of running tasks (`running/`, one file per chat, so a task AURA died in can be offered again) and the database. |
| `DesktopAttachments.kt`, `DesktopTools.kt`, `DesktopSchedules.kt`, `DesktopConnectors.kt` | Files, web search, schedules and the idle review (only while AURA is open; one program at a time runs them) and browser sign-in. |
| `BridgePhoneSource.kt` | The phone, through `aura-mcp-connect`. |
| `PcCalls.kt` | The call of the window, one at a time, and `ChatCallHost`: the open chat doing its work. The call itself is `LiveCall` in `:agent-core`, the same as on the phone. |
| `PcCallAudio.kt`, `EchoCanceller.kt` | The PC's microphone and speakers for a call. WebRTC takes AURA's own voice out of what the microphone hears, so the person can talk over it without headphones. |
| `WindowsVoice.kt` | Reads a reply aloud in Windows' own voice, through PowerShell. The reply goes in on standard input, so it cannot run as a command. |
| `ui/Window.kt` | The window, its tray icon, what is in view (`Desk`) and the routes the PC has a page for. The chat and the agent's pages are the phone's, from [`shared-ui/`](../shared-ui/README.md). |
| `ui/Settings.kt` | The list called Settings: rows that open the shared pages, and whether the phone is connected. |
| `DesktopPlatform.kt` | What the shared pages may ask of the PC: open, pick a file, show a picture, save an export, read aloud. |
| `AuraAssets.kt` | The fonts and the mark for the shared look in [`shared-ui/`](../shared-ui/README.md). Both are read from `:app`'s `res/`. |

## Tests
`./gradlew :desktop:test` runs the real engine and database against a local fake provider
(`FakeProvider.kt`). A test builds its core with `testCore`, never with the default bridge address: a real bridge may be
listening there with a real phone behind it. `WindowTest` (the chat), `PagesTest` (memory, skills, schedules, run logs), `SettingsTest` and `PcCallsTest` (a call, with
`FakeLive` as Google) click through the window, set up by `DeskTest`, and write pictures of each page, light and
dark, to `desktop/build/window/`. Look at them after a change to `ui/`.

The `Rough*Test` files play what can go wrong, with the fakes in `RoughFakes.kt`: providers and services that drop the
line, answer with nonsense or never answer, clocks that change, two AURAs on one data folder. Three of them
wait out a real two-minute limit, so the whole run takes over ten minutes.
