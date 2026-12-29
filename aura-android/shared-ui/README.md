# shared-ui

> **Last reviewed:** 2026-12-29. Update this file in the same commit as any change it describes.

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
| `presentation/components/` | Page frame, sections, rows, switches, buttons. Used by every page. |

## Checking the phone's pages without a phone
`PhonePicturesTest` in `:app` draws each page, light and dark, to `app/build/pages/`. Before a change that should not
alter the look, copy that folder; after it, compare:
```
./gradlew :app:testDebugUnitTest --tests "*PhonePicturesTest*"
python shared-ui/compare_pages.py <the copy> app/build/pages     # 0 of 42 pages differ
```
`SharedLookTest` in `:desktop` draws the building blocks on the PC to `desktop/build/window/`.
