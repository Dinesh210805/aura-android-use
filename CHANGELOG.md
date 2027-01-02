# Changelog

What changed in each release of the AURA Android app. The newest is at the top.
Download any version from [GitHub Releases](https://github.com/Dinesh210805/aura-android-use/releases);
each release page also lists the APK's SHA-256.

The desktop bridge, `aura-mcp-connect`, has its own versions on
[npm](https://www.npmjs.com/package/aura-mcp-connect).

## Unreleased

Work in progress on `main`. See the [roadmap](README.md#roadmap).

- **Talk with AURA like on a phone call.** With Gemini Live, AURA answers at once, you can talk over it,
  and you can keep talking while it works. Keep the microphone always open, open between tasks, or
  push to talk. The desktop app has the same call.
- **Watch AURA type.** AURA now has a keyboard you can see: the keys light up as it types, and a line shows
  what it copied. It can change one word, add a line, select, copy, cut, paste and undo instead of
  retyping the whole field. Pause, Mic and End call stay on it. Your own keyboard comes back right after.
- **AURA helps on a locked phone.** Say "Hey AURA" and ask for the torch, the volume, music, an alarm, a timer or a
  question. Calls to people you pick and reading notifications aloud are there too, once you turn them on in
  On-device agent → On the lock screen. Anything else asks for the unlock and then goes on.
- **The torch** is one step now, also on an unlocked phone.
- **Nothing private shows over a locked phone.** Tapping
  a notification asks for the unlock first, and a wake word no longer closes the chat you had open.
- **A tap or a message goes out once.** When the connection dropped at the wrong moment, AURA could send the same
  action up to three times. Now it sends it once and checks before trying again.
- **A service that stops answering no longer holds a task.** AURA gives up after two minutes and says so.
- **Connect any service.** Names with spaces, long tool lists and answers that are not plain text work now, and a
  sign-in that ends early renews itself.
- **Schedules keep their time when the clocks change**, a watch gets a last look when its time is up if AURA is running
  then, and the Scheduled tasks page says why it cannot add one.
- **When your model's provider is down, AURA tells you within a minute**, and says what is really wrong.
- **Web pages cannot make AURA read your own network.**
- **Two open AURA windows on a PC no longer undo each other's settings.**
- **See the computer that is connected.** A notification names it, with Disconnect, Open and Stop task.
- **Simpler approvals, in three modes.** AURA asks only about what a step does outside your phone.
  Ask shows a card before it sends, posts, buys, books or deletes. Auto skips the card for a message
  you asked for. Bypass never asks for permission. Pick one on the agent page.
- **Auto checks the screen before it sends**, so a message does not go to the wrong open chat.
- **Private text and websites.** AURA asks before it types something from your screen, messages or
  files into a web page.
- **No more card for reading your screen.** Asking ChatGPT or searching the web just runs.
- **Send all in this task**, and typing a change on the card ("say 10 minutes late") to have AURA fix
  the text and ask again.
- **AURA presses Send** when you asked for a message to be sent, instead of leaving it as a draft.
- AURA opens only web links that you or a search gave it.
- **A chat is kept when its task moves to the overlay.** The whole chat used to be deleted when the
  task ended.
- **Nothing you say mid-task is lost.** A message sent while AURA is finishing still reaches it, files
  included, and "continue" after a stop or a crash knows what may already have been sent.
- **Chats work side by side.** Writing in one no longer stops another, and only one task at a time
  uses the screen.
- **Every task stays in its chat**, also one you cancel before it starts. Under each finished task is
  **View log**, with "Stopped", "Failed" or "Interrupted" when it did not finish.
- **Stop means stop.** After you stop a task, your next message no longer makes AURA finish it as well.
  Say "continue" when you want it back.
- **Chats get a real name at once**, from what you asked, and a better one after the first task. Hold a
  chat to rename, pin or delete it, and search your chats by name or by what was said.
- **Voice tasks are chats too.** A follow-up goes on in the same chat; a new topic starts its own.
- **No more crash when a phone task ends quickly** while AURA is still looking something up on the web.
- **Watches survive a bad connection.** A failed check no longer counts as an answer and ends the watch.
- **App maps.** See the map AURA keeps of each app, and delete any you don't want, in
  On-device agent → App maps.
- **Task logs show every request to the model.** Requests whose reply types out as it arrives were missing.
- **AURA on the desktop (from source).** The same agent in a window or a terminal on your PC, with the
  phone too when it is connected through the bridge. It has the phone app's own chat, memory, skills,
  schedules, run logs, connectors and settings pages, a Windows installer you can build, and reads replies aloud in Windows' voice. See
  [its README](aura-android/desktop/README.md).
- **While a card waits for you, the status line says "Waiting for you"**, not that the step was done.
- **Adding an MCP server without a key** opens its sign-in page when it needs one.
- **The Model page starts on the model AURA is using.** Before you had ever saved one, it offered another.
- Attachments open in your default app without asking which one each time.

## 1.0.712 (2026-11-25)

- **A new AURA agent, with chat as Home.** It streams replies, reads images and documents,
  searches the web, and hands phone tasks to the overlay, where you can watch and pause them.
- **One-tap updates.** Tap Update and AURA downloads the new version, checks it is really AURA,
  and opens Android's install screen.
- **Memory and skills that learn.** AURA remembers facts you allow, shows where each came from,
  and suggests skills from tasks it has done. Edit or pin them in Settings → Memory.
- **Connected apps.** Sign in to Gmail, Calendar, Drive and more through Composio, and switch each
  app on or off.
- **Clearer safety.** Before anything leaves the phone, a card shows the exact text and the
  recipient. Allow it once or for the rest of the chat.
- **New "Hey AURA" wake word**, trained on more accents, and it triggers only on real speech.

On 1.0.592 or older, Update opens the download page one last time.

## 1.0.592 (2026-11-07)

- **Fixed:** agent runs work properly again. `run_steps` (several steps in one call) confused the
  agent, so it is switched off for AURA's agent and for MCP clients.
- On-device tasks now end with the same report card as remote tasks.
- The Logs screen shows the full record of a run, and exports include it. Exports can contain
  screen content, so check one before you share it.
- English is the default language. Add yours in Settings → Memory.

## 1.0.582 (2026-11-05)

- **See and stop AI apps driving your phone.** MCP clients get the same status strip and
  Pause/Stop buttons as AURA's own agent.
- A report card when a remote task ends: outcome, time, steps and the client's summary.
- On-device neural voices and on-device speech-to-text.
- Captions follow what AURA is saying.
- A pointer shows every tap and swipe.
- New MCP tools to set a toggle or field directly, use the clipboard and draw strokes. Taps on
  covered items are caught before they land.
- MCP clients can't read one-time codes, passwords or card numbers you copied.

## 1.0.573 (2026-10-13)

- **Breaking for the bridge:** pairing uses protocol 3. Update with
  `npm install -g aura-mcp-connect@latest` (0.11.0) and pair again. Bridges older than 0.10.0
  can't connect.
- Choose which tool groups each trusted computer can use.
- 56 look-alike MCP tools merged into 42, and each observation says what to do next.
- The safety gate runs inside the phone's tool server, so it applies to every MCP client.
- Safer link, web search, share and upload handling.
- The `aura-phone` skill ships with the bridge.
- Fixes for slow or busy Wi-Fi pairing.

## Before 1.0.573

Versions up to 1.0.534 are in the older
[`aura-releases`](https://github.com/Dinesh210805/aura-releases/releases) repository.
