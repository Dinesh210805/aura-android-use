# shared-ui

> **Last reviewed:** 2027-01-02. Update this file in the same commit as any change it describes.

The screens the phone app and the desktop app both show. It is a folder, not a Gradle module: `:app` and `:desktop`
each compile `src/` with `srcDir`, so a change here reaches both.

- **No Android here.** An `android.*` import compiles in `:app` and fails in `:desktop`. Build both.
- **What an app must bring:** `ui/theme/AuraAssets.kt` in each app, with the same names: the fonts, the mark, the system
  bars, and whether animations are on.
- **What a page may ask of its app:** `AppCore` in `:agent-core`. `AgentCore` (phone) and `DesktopCore` (PC) are the two.
- **Do not ask "is this the PC?"** Ask whether an ability is there.

| Folder | What |
|---|---|
| `ui/theme/` | Colours, type, shapes, glass, the sky, and `AppearanceStore` (the user's theme). |
| `platform/` | `Platform`: what a page asks of the device (open, share, pick a file, read aloud, an installed app's icon). Each app supplies `platform()`: `AndroidPlatform.kt`, `DesktopPlatform.kt` (no app icons: `appIcon` is null). An ability that is missing has no button. |
| `presentation/navigation/` | `AuraRoutes`, and `LocalHasRoute`: a row to a page the app does not have is not drawn. That one rule hides the phone-only parts on the PC. |
| `agentcore/` | The chat and the agent's pages; files below. |
| `presentation/screens/` | `AgentHubScreen` (the agent's settings; an app adds its own background rows), `ProviderSettingsScreen` (provider and model), `ApiKeysScreen`, `AppearanceScreen`, and the legal pages. The list called Settings is each app's own. |
| `presentation/screens/trace/` | `TraceFormatting`: a stored payload as readable text. |
| `presentation/screens/settings/CallSettingsSections.kt` | The microphone, Live model and voice of a call; each app puts them on its own voice page. |
| `presentation/components/` | Page frame, sections, rows, switches, buttons. Used by every page. `CallBar.kt` is the bar of a voice call: hang up, the voice as a ribbon with the last words, and the mic button. `ToolBubbles.kt` is the run's tool calls as small glass bubbles (icon, title, a ring while running, a check when done) with a thinking bubble; its list logic (`ToolBubbles.started/finished`, at most three shown) is pure and tested in `desktop/src/test/.../ToolBubblesTest.kt`. |

### `agentcore/`
| File | What |
|---|---|
| `ChatState.kt` | The chat without its looks: the open thread, each chat's running task and its tool-call bubbles, the model in use. A plain class over `AppCore`; the phone holds it in `ChatViewModel`, the PC in `Desk`. |
| `ChatUi.kt` | `ChatPage`: greeting, transcript, glass composer with the model picker and the `/` menu above it. The app says whether the list of chats is behind a button, whether Enter sends, and what to suggest on the empty chat, and draws its call bar above the message box. |
| `CodeBlocks.kt` | ``` fences in a reply (`blocks`, in `:agent-core`) drawn monospace, scrolling sideways, each with its own copy button. |
| `ChatAttachments.kt` | Attachments in the chat: image thumbnails and file chips with type icons, in the composer (× removes one) and in the sent bubble; a tap opens the image full screen or the file in its app. Pictures decode off the main thread at display size into a 16 MB cache keyed by URI. |
| `ChatFind.kt` | Find in chat: the search button in the top bar opens a bar that steps through the user's and AURA's messages holding the words, newest first; the transcript scrolls to and tints the match. |
| `ChatCards.kt` | Cards: files (grid and rows, tap opens, hold shares), contacts (call, message, WhatsApp; tap to choose), results, plan, the question and Allow/Edit/Deny cards, folded steps. |
| `ChatList.kt` | The Chats page (pinned first, then by day, with a search over names and what was said) and `ChatRow`, one chat with its marks (voice, pin, "Running", "Stopped", "Failed", "Interrupted" from its last `RUN` item) and the long-press menu, shared with the drawer. |
| `ChatDrawer.kt` | The drawer: one-line places with outline icons (on-device agent, connectors, voice, scheduled tasks, run logs, MCP server, settings), a hairline, the recent chats, New chat and the account. Navigation only. |
| `PagesState.kt` | The agent's pages without their looks: memories, skills and drafts, schedules, run logs, connectors. The phone holds it in `AgentPagesViewModel`, the PC in `Desk`. |
| `AgentPages.kt` | The Memory, Skills, Schedules and Run logs pages, and how long run logs are kept. The Schedules page says what a valid time is, and that one must go when there are already 20. |
| `RunLogUi.kt` | Draws `RunLog`: a timeline per run, screenshots with the pressed element outlined, raw values under Details. |
| `RunDetail.kt` | One run: totals, the answer, every step with its values, the screens it saw. |
| `ScreenPictureView.kt` | Draws a recorded screen from its frame. |
| `ConnectorsUi.kt` | The Connectors page: "Sign in with Composio" (OAuth, no key), then every app one below the other with a switch and a search that takes any Composio app name; other MCP servers below. A re-check never turns an app off: one Composio wants signed in again says so on its row. A connector whose tools changed since approval shows "updated N tools" with Allow (`ConnectorStore.approveCurrent`). `ConnectorTile(slug, name, size, shape)` is the app's logo tile, also used by the tool bubbles; a slug with no logo shows its first letter. |
| `PageParts.kt` | A text field, a search field, the delete question, and the right click that stands in for a long press. |

## Checking the phone's pages without a phone
`PhonePicturesTest` in `:app` draws each page, light and dark, to `app/build/pages/`. Before a change that should not
alter the look, copy that folder; after it, compare:
```
./gradlew :app:testDebugUnitTest --tests "*PhonePicturesTest*"
python shared-ui/compare_pages.py <the copy> app/build/pages     # 0 of 44 pages differ
```
`python shared-ui/check_docs.py` checks that this and the neighbouring READMEs still name files that exist.

`SharedLookTest` in `:desktop` draws the building blocks on the PC to `desktop/build/window/`.
