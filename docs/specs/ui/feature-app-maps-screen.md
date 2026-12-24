# A page that shows the app maps

> **Status:** in progress. **Written:** 2026-12-21. **Branch:** main.

## Goal
After a run, AURA saves a map of each app it used: the app's screens, their buttons, and where each
button leads (`agentcore/AppMaps.kt`). The agent reads a map as a hint with its `app_map` tool.
The user expected to find these maps next to the skills, but nothing in the app shows them. So AURA
saves things about the user's apps that the user can't see or delete.

The user wants a separate page for app maps, where they can look at each map and delete it.

**Order (changed 2026-12-24):** the user asked for all the code first and one phone session at the
end, so this no longer waits for other phone checks. Steps 2 and 3 stay unticked until theirs have run.

## End product
On-device agent → **Knowledge** has a new row, **App maps**. It opens a page with one row per app,
the most recently updated first:

```
App maps
  Instagram                          ›
  12 screens · Yesterday
  YouTube                            ›
  5 screens · 3 days ago
```

Tapping Instagram opens its map. Tapping a screen unfolds it:

```
Instagram
  Home feed                          ⌄
  Posts from people you follow
     Search · button · bottom
       → Explore
     Profile · button · bottom-right
       → Your profile
     Reels · button · bottom
       Seen once, not used yet
  Explore                            ›
  Your profile                       ›

  [ Delete this map ]
```

- Tapping "→ Explore" unfolds the Explore screen and scrolls to it.
- "Delete this map" asks first, then goes back to the list, where Instagram is gone.
- With no maps, the page says: "No app maps yet. AURA makes one after it uses an app."

Everything is read from files on the phone, so the page works offline.

## Out of scope
- **A diagram with boxes and arrows:** far more work, and crowded on a phone for an app with many
  screens. The user chose the list.
- **Editing a map:** maps correct themselves as AURA uses the app.
- **A "don't map this app" switch:** the user chose view and delete. "Screen review: Off" on the
  Run logs page already stops new mapping for every app.
- **Any change to how maps are made or how the agent uses them.**

## Steps
Each step's README lines go in the same commit, with that README's **Last reviewed** date bumped
after checking it against the code.

- [x] **1. The store can list and delete maps**
  - **What changes:**
    - `agentcore/AppMaps.kt`: `list()` (new), `delete(pkg)` (new), `AppMap.updatedAtMs` (new,
      computed), `Control.used` (new, computed). `render` uses `Control.used` in place of its own
      `runs.size >= MIN_RUNS` check.
    - `AppMapsTest.kt`: two tests (new).
    - `agentcore/README.md`: the `AppMaps.kt` row says maps can be listed and deleted.
  - **Logic:**
    - `list(): List<AppMap>` takes each file in `dir` whose name ends in `.json`, passes the name
      without `.json` to `read`, skips one that can't be read (`merge`'s `.json.tmp` files don't match), and sorts by `updatedAtMs`, newest first. No folder gives an empty list.
    - `updatedAtMs` is the largest `seenAtMs` of the map's screens, or 0. It is a getter, so it is
      not written to the file.
    - `Control.used` is `runs.size >= MIN_RUNS`: the agent reads only these. One rule in one place,
      so the page and the agent can't disagree.
    - `delete(pkg): Boolean` deletes the file from `fileOf(pkg)`, which already refuses anything
      that is not a plain package name. It is `@Synchronized` like `merge`, so it can't run in the
      middle of a merge.
    - A deleted map starts again from the next reviewed run of that app.
  - **Done when:** `./gradlew :app:testDebugUnitTest --tests "*AppMapsTest*"` passes with
    `maps are listed newest first and an unreadable file is skipped` and
    `a deleted map is gone, and a name that is not a package deletes nothing`.
  - **Result (2026-12-24):** `AppMapsTest` passes, both new tests included.

- [ ] **2. The list page**
  - **What changes:**
    - `agentcore/AppMapPages.kt` (new): `AppMapsPage(onOpen: (String) -> Unit)`. A new file because
      `AgentPages.kt` is already 760 lines.
    - `agentcore/AgentPages.kt`, `AgentPagesViewModel`: `appMaps` (new, null while loading),
      `appLabels` (new, package to app name), `loadAppMaps()` (new).
    - `presentation/navigation/AuraAppShell.kt`: `AuraRoutes.AGENT_APP_MAPS = "agent/app_maps"`
      (new) and its `composable`.
    - `presentation/screens/agent/AgentHubScreen.kt`: the "App maps" row under "Skills".
    - `agentcore/README.md`: a row for `AppMapPages.kt`.
    - `presentation/README.md`, "Routes → screens": a row for `agent/app_maps` that names
      `agentcore/AppMapPages.kt`. The `agent/skills` and `agent/memory` rows name files that no
      longer exist; they now name `SkillsPage` and `MemoryPage` in `agentcore/AgentPages.kt`.
  - **Logic:**
    - `loadAppMaps` calls `core.appMaps.list()` and looks up each app's name with `PackageManager`,
      both on `Dispatchers.IO`. An uninstalled app shows its package name, and can still be deleted.
    - A row is an `AuraRow`: the app's name, then "12 screens · Yesterday" ("1 screen" for one).
      The time is `DateUtils.getRelativeTimeSpanString(updatedAtMs)` as returned, as in `ChatCards.kt`.
    - The section footer reads: "Made by AURA from the screens it has seen. It uses them as hints
      and still checks the real screen."
    - The empty text shows only once loading has finished, so it never flashes first.
  - **Done when:** on the phone, On-device agent → App maps lists the same packages as
    `adb shell run-as com.aura.aura_ui.feature.debug ls files/agentcore/appmaps`. If the phone has no maps
    yet, the page shows the empty text, and a map is then made by running AURA in one app and
    waiting for the after-run review.
  - **Code done (2026-12-24), waiting for the phone.**

- [ ] **3. One app's map, and delete**
  - **What changes:**
    - `agentcore/AppMapPages.kt`: `AppMapPage(pkg: String, onDeleted: () -> Unit)` (new).
    - `AuraAppShell.kt`: `AuraRoutes.AGENT_APP_MAP = "agent/app_maps/{pkg}"` (new),
      `AuraRoutes.appMap(pkg)` (new), and its `composable`, built like `RUN_LOG`.
    - `AgentPages.kt`, `AgentPagesViewModel`: `deleteAppMap(pkg)` (new).
    - `presentation/README.md`: a row for `agent/app_maps/{pkg}`.
    - `CHANGELOG.md`, under `## Unreleased`: "See the map AURA keeps of each app, and delete any you
      don't want, in On-device agent → App maps."
  - **Logic:**
    - One row per screen, in the stored order (last seen first), folded at first. A blank name shows
      as "Unnamed screen". The fold uses `FoldArrow`, as on `SkillsPage`.
    - An open screen lists its controls: label (or role, when it has none), role and region. A
      control that is not `used` adds "Seen once, not used yet".
    - A lead shows "→ <screen name>". Tapping it opens the screen whose `layoutKey` is `lead.to` and
      brings it into view with a `BringIntoViewRequester`. When that screen is no longer in the map,
      it reads "→ another screen" and can't be tapped.
    - When `recordedOn` is set, a line at the top reads "Recorded on version X. The app is now Y, so
      parts may be out of date."
    - All map text is drawn with plain `Text`, never `RichText`: it came from screens, so it must
      not turn into links or formatting.
    - "Delete this map" is a destructive `AuraButton`. It opens an `AlertDialog`: "Delete AURA's map
      of Instagram? AURA makes a new one the next time it uses the app." Delete calls
      `deleteAppMap`, then `onDeleted` goes back to the list.
  - **Done when:** on the phone, with a map that has at least one lead:
    - tapping a lead opens the target screen and scrolls to it;
    - a control seen in one run shows "Seen once, not used yet" (every control does after the first
      reviewed run of an app AURA has not used before);
    - Cancel in the dialog keeps the map. Delete returns to the list without that app, and
      `adb shell run-as com.aura.aura_ui.feature.debug ls files/agentcore/appmaps` no longer shows its file.
  - **Code done (2026-12-24), waiting for the phone.**

## Left out on purpose
- **Putting maps inside the Skills page:** the user asked for a separate page. A skill is
  instructions the user approved; a map is notes AURA made by itself. Mixing them would hide that.
- **Hiding buttons seen once:** an app used once would look empty although data is saved.
- **A "delete all" button:** there are only a few maps, and each one can be deleted.
- **A UI test for the pages:** the pages only draw what the store returns. The store has unit tests,
  and the pages are checked on the phone.
