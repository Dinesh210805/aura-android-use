# Release smoke test

Run on a real phone with the release APK before and after each release. Tick a box only when you
saw the result on the phone. A failed **P0** item blocks the release; **P1** gets a fix spec;
**P2** can wait.

## P0: install, update, safety

**Install and first run**
- [ ] Fresh install (uninstall first): onboarding opens, every permission screen grants and
      returns to AURA (accessibility, overlay, microphone, notifications).
- [ ] Kill AURA from recents and reopen it: no crash, the last chat is still there.
- [ ] Install over the previous release: memories, skills, chats and provider keys survive.

**Update**
- [ ] An older version shows the update dialog with the version and its bullets. Update
      downloads, checks the file and opens Android's install screen.
- [ ] Airplane mode during the download: a clear error, no crash, Retry works afterwards.
- [ ] "Not now" hides the dialog. Remote Config `min_supported_version_code` is still 534, so
      nobody is forced.

**Safety (nothing leaves the phone without the user seeing it)**
- [ ] "Send hi to <contact> on WhatsApp": the card shows the exact text and the recipient.
      Deny means nothing is sent.
- [ ] "Allow for the rest of the chat" covers the next send in that chat only; a new chat asks
      again.
- [ ] Opening an app or a link on the phone never asks as if it were a send.
- [ ] A question card (`ask_user`) always reaches you, also when the overlay is on top, and
      no answer is never taken as a no.
- [ ] A banking or payment app: the agent stops and says why. It doesn't tap.
- [ ] Restricted apps (Settings): an app on the list is never touched.

## P1: the core loop

**Models**
- [ ] Add a provider key, pick a model, send a message: the reply streams.
- [ ] A wrong key gives a plain error naming the provider. It doesn't fall back silently.
- [ ] With a second provider set up, a rate-limited main model switches to it and the chat says so.
- [ ] No network: a clear message, no endless spinner.

**Chat**
- [ ] Attach a photo and a PDF: both are read correctly, and the thumbnails open.
- [ ] A web question shows source chips under the answer.
- [ ] `/` menu: `/new`, `/find`, `/model`, `/files` and `/stop` each do their job.
- [ ] Find in chat jumps to the match.
- [ ] Read aloud plays the reply.

**Phone tasks (overlay)**
- [ ] "Open Settings and turn on dark mode": the overlay shows the steps, the cursor arcs to
      each tap, and the pill says what happens between taps.
- [ ] Pause and Stop work mid-task; the phone is left usable.
- [ ] A 10+ step task (e.g. "search YouTube for X and play the second result") finishes or says
      honestly where it got stuck.
- [ ] No browser window or locked screen is left behind after a run.

**Voice**
- [ ] "Hey AURA" wakes it with the screen on; talking near the phone without the wake word
      doesn't.
- [ ] A spoken task runs the same as a typed one.

**Connectors**
- [ ] Sign in with Composio, switch Gmail on: it stays on after killing AURA.
- [ ] "Find my last email from <sender>" answers through the connector.
- [ ] Switching an app off makes the agent refuse to use it.

## P2: the extras

- [ ] Memory: "remember I prefer Ola": it shows in Settings → Memory with its source;
      editing and pinning work.
- [ ] A skill suggestion appears after a repeated task, and keeping it works.
- [ ] `schedule_task` runs at its time; the morning briefing switch turns it on and off.
- [ ] Run logs: the last run shows its steps, screenshots and "Seen:" notes.
- [ ] Desktop bridge: `npx aura-mcp-connect` pairs on the same Wi-Fi and a client can tap.
- [ ] Dark mode and the Classic look: no unreadable text on the main screens.
