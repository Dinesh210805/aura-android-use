# Gemma 4 E2B / E4B on the phone, with a device check

> **Status:** planned. **Written:** 2026-11-26. **Branch:** feat/local-gemma.

## Goal

AURA only runs on cloud models today. The user wants to run Google's small Gemma models,
**Gemma 4 E2B and E4B**, on the phone itself, so AURA can work offline and keep data on the device.
Not every phone can do this, so the app must first **check what the phone can do and recommend a
model**. If the phone is too weak for any local model, the app says so plainly: use a cloud model.

The local model has two jobs:
- **Side jobs** (the `ModelRole.FAST` role): chat titles, history summaries, goal checks, `/btw`
  answers. On by default once a model passes its test.
- **Running tasks** (the `ModelRole.MAIN` role): the agent that drives the phone. Off by default
  and marked experimental, because a 4B model is much weaker than cloud models at multi-step tasks.

If the local model fails, nothing is sent to the cloud without the user saying so.

### What the research found (2026-11)
- The models ship as LiteRT-LM files on Hugging Face (`litert-community`, Apache-2.0, not gated):
  `gemma-4-E2B-it.litertlm` (2,588,147,712 bytes) and `gemma-4-E4B-it.litertlm`
  (3,659,530,240 bytes). They run through the `com.google.ai.edge.litertlm:litertlm-android`
  library on a CPU or GPU backend. The agentcore README already says the local model must be
  LiteRT-LM, because ML Kit's Gemini Nano refuses to run in the background.
- Google's reference numbers (Galaxy S26 Ultra, GPU): E2B decodes about 52 tokens/s with about 0.7 GB
  peak memory; E4B decodes about 22 tokens/s. On CPU, E4B drops to about 18 tokens/s and about 3.3 GB.
- The GPU backend uses OpenCL. **The GPU name alone does not tell you whether it works:**
  - Adreno (Qualcomm) works.
  - Tensor G4 (Mali) works on recent library versions.
  - Xclipse 960 (Exynos S26) fails `Engine.initialize()` on GPU.
  - PowerVR (Tensor G5/G6) runs slowly.

  So the check has two parts: **read the specs to recommend, then really load the model and time
  it** before turning it on.
- Phones report less RAM than the box says: an "8 GB" phone reports about 7.3 GiB, and a "6 GB" one
  about 5.5 GiB. The test phone (CPH2661, Snapdragon 7+ Gen 3, Adreno 732) reports 11.0 GiB.

## End product

On the test phone, Settings › Models shows a new **On this phone** section:

```
On this phone
CPH2661 · 11.0 GB RAM · Qualcomm SM7675 · 46 GB free
Recommended: Gemma 4 E4B

Gemma 4 E4B   3.7 GB   Recommended   [Download]
Gemma 4 E2B   2.6 GB                  [Download]
```

The user taps Download on E4B. A progress bar runs; on mobile data the app asks first. When the
download finishes, the app runs a test automatically: "Testing… → Passed · GPU · 19 tokens/s".
Two switches appear:

- **Side jobs on this phone**: on.
- **Run tasks on this phone (experimental)**: off.

The user turns the second one on, puts the phone in airplane mode and types "Open the Clock app".
Clock opens. The run log shows every model call as "Gemma 4 E4B (this phone)".

If the local model then fails mid-task, the chat shows: "The on-device model failed: <reason>."
under it is a **Use cloud model** button. Tapping it turns off "Run tasks on this phone" and runs
the same message again on the saved cloud model.

On a weak phone (32-bit, or under 5.2 GiB reported RAM) the section says instead:
"This phone can't run on-device models well (<reason>). Use a cloud model." No download buttons
are shown.

## Out of scope

- **NPU builds** (`*_Google_Tensor_G5.litertlm` and the others): each needs a separate file per
  chip and is not tested on phones yet. GPU and CPU cover every phone.
- **Notification digest summaries** (`LocalModel` in `Ambient.kt`, used by the
  `AmbientCoordinator` built in `AgentCore.kt`): it keeps `NoLocalModel` and its rules-only lines.
  Plugging Gemma in is a small follow-up spec, once this one shows the model is reliable on side
  jobs. It needs its own check that a digest fires.
- **Token-by-token streaming** from the local model: the agent shows tool steps, not live text.
  `executeStreaming` sends the whole reply at the end.
- **Silent fallback to cloud**: it would break the offline promise. The user chooses, with the
  button.
- **Speculative decoding (MTP)**: it is a later speed-up, and the plain decode is fast enough to pass
  the test on the recommended phones.

## Steps

### - [ ] 1. Add the LiteRT-LM library

**What changes**
- `aura-android/gradle/libs.versions.toml`: `kotlin` 2.2.21 → the newest 2.3.x, `ksp` to its matching
  `2.3.x-<n>`, and a new `litertlm` entry pinned to the newest `litertlm-android` version on Google
  Maven (pinned exactly, never `latest.release`).
- `aura-android/app/build.gradle.kts`: `implementation(libs.litertlm.android)`. Add
  `noCompress.add("litertlm")` next to the `onnx` entry. The model is downloaded, not bundled, but
  this keeps the rule in one place.
- `aura-android/app/src/main/AndroidManifest.xml`: inside `<application>`, add
  `<uses-native-library android:name="libOpenCL.so" android:required="false"/>` and the same entry for
  `libvndksupport.so`.

**Logic**
- LiteRT-LM 0.17 and later need Kotlin 2.3, so Kotlin has to move first.
- If Koog 1.3.0, Hilt or Room break on 2.3, stop and ask. Don't pin an old LiteRT-LM that may not
  load Gemma 4 files.

**Done when**
- `./gradlew :app:assembleDebug :app:testDebugUnitTest :mcp-server:test` ends in
  `BUILD SUCCESSFUL`.
- On the test phone, the new debug build opens without a crash, which shows Hilt still injects.
- Sending "hi" in a new chat with the saved cloud model gets a reply, which shows the Koog path
  still works.
- The debug APK's size growth is reported in the step's update.

### - [ ] 2. The device check

**What changes**
- `agentcore/DeviceCheck.kt` (new).
  - `data class DeviceFacts(totalRamBytes: Long, is64Bit: Boolean, freeBytes: Long, socMaker: String?, socModel: String?, model: String)`
  - `enum class LocalGemmaModel(id: String, file: String, bytes: Long, label: String)`:
    - `E2B("gemma-4-E2B-it", "gemma-4-E2B-it.litertlm", 2_588_147_712, "Gemma 4 E2B")`
    - `E4B("gemma-4-E4B-it", "gemma-4-E4B-it.litertlm", 3_659_530_240, "Gemma 4 E4B")`
  - `sealed interface Verdict { Recommend(model: LocalGemmaModel); Cloud(reason: String) }`
  - `object DeviceCheck` with `recommend(f: DeviceFacts): Verdict`,
    `fitsStorage(f, m): Boolean`, `fastEnough(tokensPerSec: Double): Boolean` and
    `readFacts(context): DeviceFacts`.
- `app/src/test/java/com/aura/aura_ui/agentcore/DeviceCheckTest.kt` (new).
- `agentcore/README.md`: add `DeviceCheck` to the file map and bump **Last reviewed**.

**Logic**
```
GiB = 1024^3
recommend(f):
  if !f.is64Bit                       -> Cloud("32-bit phone")
  if f.totalRamBytes < 5.2 GiB        -> Cloud("less than 6 GB of memory")
  if f.totalRamBytes >= 7.0 GiB
     and f.socMaker == "QTI"          -> Recommend(E4B)
  else                                -> Recommend(E2B)
fitsStorage(f, m) = f.freeBytes >= m.bytes + 1 GiB
fastEnough(t)     = t >= 8.0
```
- `readFacts` reads the following:
  - `ActivityManager.MemoryInfo.totalMem` for RAM.
  - `Build.SUPPORTED_64_BIT_ABIS.isNotEmpty()` for 64-bit.
  - `context.filesDir.usableSpace` for free space.
  - `Build.SOC_MANUFACTURER` / `Build.SOC_MODEL` for the chip. These need API 31; below that they
    are null.
- Phones below API 31 have a null maker, so they get at most E2B.
- E4B is recommended only on Qualcomm, because that is the only GPU family with no known LiteRT-LM
  failures. Every other phone gets E2B, and step 5's real test has the last word.
- A user may still download the model that is not recommended. Only `Cloud` hides the downloads.
- `ponytail:` chip-maker rule. If test results show Tensor G4 or MediaTek phones passing E4B, widen
  the rule in this one function.

**Done when** `DeviceCheckTest` passes these cases:
- 32-bit → `Cloud`
- 5.0 GiB → `Cloud`
- 7.3 GiB on `QTI` → `E4B`
- 7.3 GiB on `Samsung` → `E2B`
- 11 GiB with a null maker → `E2B`
- 5.5 GiB on `QTI` → `E2B`
- `fitsStorage` false when free space is below file + 1 GiB
- `fastEnough(7.9)` false and `fastEnough(8.0)` true

### - [ ] 3. Resumable model downloads

**What changes**
- `voice/LocalVoiceModels.kt`:
  - `Model` gets two new fields: `root: String = "voice-models"`, used by `dir()`, and
    `bytes: Long? = null`, the exact size of a single-file model.
  - Inside the private `download()`:
    - When a `.part` file exists, send `Range: bytes=<part.length()>-`. Append on a `206` reply;
      start over on a `200`.
    - After the rename and before `.complete` is written: if `bytes != null` and the file's length
      differs, delete the file and throw "Download was incomplete". That ends in `State.Failed`,
      and the retry downloads the file again instead of skipping it.

**Logic**
- This helps every download, voice included. A 3.7 GB file must not restart from zero after a
  dropped connection.
- Progress counts the bytes already in the `.part` file.
- Voice models leave `bytes` null, so their check is unchanged.

**Done when** on the test phone:
1. In Voice settings, delete the Moonshine model (287 MB) and download it again.
2. Turn Wi-Fi off at about 50 %, turn it back on and tap Retry. Progress continues from about 50 %,
   not 0.
3. The model reaches Ready, and speech-to-text still works on a short dictation.

### - [ ] 4. "On this phone" section with download

**What changes**
- `agentcore/LocalGemma.kt` (new). `LocalGemmaModel.files` (new) returns
  `LocalVoiceModels.Model(dirName = id, repo = "litert-community/<id>-litert-lm", files = listOf(file), approxMb = (bytes / 1_000_000).toInt(), root = "local-models", bytes = bytes)`.
  It also has `modelFile(context, m): File`.
- `agentcore/README.md`: add `LocalGemma` to the map. `presentation/README.md`: add
  `LocalModelSection`. Bump both **Last reviewed** dates.
- `presentation/screens/LocalModelSection.kt` (new): the `LocalModelSection()` composable.
- `presentation/screens/ProviderSettingsScreen.kt`: show `LocalModelSection()` in
  `ProviderSettingsScreen`.

**Logic**
- The section shows `DeviceFacts` in one line and the `Verdict`, then one row per model:
  - size, with the "Recommended" badge on the recommended model
  - state from `LocalVoiceModels.state()`, with Download, progress, Delete and Retry on failure
- If `ConnectivityManager.isActiveNetworkMetered`, Download first asks: "Download 3.7 GB on mobile
  data?"
- If `!fitsStorage`, Download is disabled and the row says "Needs <n> GB free".
- The size check from step 3 runs because `bytes` is set, so a short file shows as Failed with
  Retry.
- This step only downloads. The test run and the switches come in step 5, so a finished download
  shows "Downloaded" and nothing else for now.

**Done when** on the test phone:
1. The section reads "Recommended: Gemma 4 E4B".
2. Download E4B on Wi-Fi.
3. When it finishes,
   `adb shell run-as <debug package> stat -c %s files/local-models/gemma-4-E4B-it/gemma-4-E4B-it.litertlm`
   prints `3659530240`.
4. Delete removes the folder. Download again before step 5.

### - [ ] 5. Load the model and run the test

**What changes**
- `agentcore/LocalGemma.kt`, all of these new:
  - `object LocalGemmaEngine` with `suspend fun get(context): Engine` and `fun close()`.
  - `suspend fun selfTest(context, m): TestResult`.
  - `data class TestResult(backend: String, tokensPerSec: Double, toolsOk: Boolean, passed: Boolean, error: String?)`.
  - `class LocalGemmaPrefs(context)`, a SharedPreferences file `local_gemma` holding the active
    model id, the last `TestResult`, `sideJobs: Boolean` and `mainTasks: Boolean`.
  - `const val NOTICE_TAG = "local-model"`. Step 8 marks chat notices with it.
  - `private const val TAG = "LocalGemma"`, for logcat.
  - `class LocalModelError(reason: String) : Exception(reason)`.
- `LocalModelSection.kt` shows the test state and a "Test again" action.
- `agentcore/README.md`: describe the engine and the test in the `LocalGemma` entry.

**Logic**
- `get` loads the active model once and keeps it.
  - It first checks `modelFile(context, m).exists()`. If the file is gone, it throws
    `LocalModelError("model file missing")`.
  - Any `Throwable` from `initialize()` is rethrown as `LocalModelError(<message>)`.
  - A `Mutex` guards loading.
  - `EngineConfig(modelPath, backend, visionBackend = same backend, cacheDir = context.cacheDir.path)`
    is built with the backend from the saved `TestResult`.
  - `close()` runs on Delete and on switching models.
- `selfTest`:
  - Try `Backend.GPU()`. If `initialize()` or the prompt throws, try `Backend.CPU()`. Catch
    `Throwable`, not `Exception`, because a missing native library raises `UnsatisfiedLinkError`,
    which is an `Error`.
  - Send the fixed prompt "Count from 1 to 60, separated by commas." and time from the first streamed
    chunk to the last.
  - `tokensPerSec = (chars / 4) / seconds`.
  - `passed = DeviceCheck.fastEnough(tokensPerSec)`.
  - Rule: keep GPU when it passes, and don't time CPU then, because GPU uses far less memory.
    Try CPU only when GPU fails or is too slow.
  - On the kept backend, run a tool probe. Open a conversation with one `OpenApiTool` `get_time`
    (no parameters) and `automaticToolCalling = false`, then send "What time is it? Use the tool."
    - `toolsOk = reply.toolCalls.any { it.name == "get_time" }`.
    - This also proves the pinned library's tool API before step 6 is written against it.
- The test runs on its own after a download finishes. When it passes, `sideJobs` turns on.
- If neither backend passes, the row says "Too slow on this phone (<n> tokens/s). Use a cloud model."
  Both switches stay hidden.
- "Run tasks on this phone" is offered only when `toolsOk` is true.
- Delete, or a failed re-test, closes the engine, clears the saved `TestResult` and turns both
  switches off.
- `ponytail:` chars / 4 estimates tokens because the API has no token count. It is good enough for an
  8 tokens/s floor. Use the real count if LiteRT-LM exposes one.

**Done when**
- On the test phone, after the step 4 download, the row shows "Passed · GPU · <n> tokens/s" with
  n ≥ 8.
- `adb logcat -s LocalGemma` shows
  `selfTest backend=GPU tokensPerSec=<n> toolsOk=true passed=true`.
- If `toolsOk=false`, stop and ask before step 6: tasks on the phone would need a different tool
  format.

### - [ ] 6. A Koog client for the local model

**What changes**
- `agentcore/LocalGemmaClient.kt` (new):
  - `class LocalGemmaClient(context) : LLMClient()`. It extends the abstract class the same way
    `FallbackClient` does in `ModelGateway.kt`, overriding `llmProvider`, `execute`,
    `executeStreaming`, `moderate` and `close`.
  - `object LocalGemmaMapper` with pure functions `toConversation(prompt, tools)`,
    `toolJson(ToolDescriptor): String` and `toResponses(Message): List<Message.Response>`.
- `app/src/test/java/com/aura/aura_ui/agentcore/LocalGemmaMapperTest.kt` (new).
- `agentcore/README.md`: add `LocalGemmaClient` to the map.

**Logic**
- `execute(prompt, model, tools)` takes one call at a time, behind a `Mutex`.
  1. `LocalGemmaMapper.toConversation` turns the Koog prompt into a `ConversationConfig`:
     - system messages go into `systemInstruction`.
     - earlier user, assistant and tool messages go into `initialMessages` as `Message.user`,
       `Message.model` and `Message.tool`.
     - image attachments become `Content.ImageBytes`.
     - each Koog `ToolDescriptor` becomes an `OpenApiTool` whose schema is `toolJson`.
     - `automaticToolCalling = false`.
  2. It creates a conversation, sends the last message, and closes the conversation.
  3. `toResponses` turns the reply's `toolCalls` into `Message.Tool.Call` and its text into
     `Message.Assistant`.
- Any engine or JNI error is rethrown as `LocalModelError(reason)`.
- `executeStreaming` runs `execute` and emits the result as frames. `moderate` throws
  `UnsupportedOperationException`, as `FallbackClient` does.
- A `LocalModelError` from `executeStreaming` may be retried once by the engine's existing "ask
  again without streaming" path. That repeats the same local call. It costs one more failure's
  time and never reaches the cloud.
- The model label is "Gemma 4 E4B (this phone)". `contextWindow` is 8,192 tokens, so the existing
  compaction in `ContextAssembler` keeps prompts short.
- `ponytail:` a new conversation per call means the whole history is prefilled on every step. That
  is about 6 s for 8k tokens on E4B GPU. Reusing one conversation across a turn is the upgrade if
  steps feel slow.

**Done when** `LocalGemmaMapperTest` passes:
- A system + user + assistant(tool call) + tool result + user prompt maps to the right
  `systemInstruction`, 3 `initialMessages` in order, and the last user message.
- A descriptor with a required string and an optional int maps to the expected JSON, compared as
  parsed JSON.
- A reply with one tool call maps to one `Message.Tool.Call` with the same name and arguments.

### - [ ] 7. Use it for side jobs and tasks

**What changes**
- `agentcore/ModelGateway.kt`:
  - `SavedSettingsModelProvider.resolve` changes as below.
  - A new `local()` helper returns null when no saved `TestResult` has passed. Otherwise it returns
    `ResolvedModel` with these fields:
    - `model = OpenAiCompatProvider.modelFor(m.id, visionCapable = true)`. This is how every
      non-Claude model is built; the provider tag only routes inside the one-client executor.
    - `client = LocalGemmaClient(context)`
    - `label = "<m.label> (this phone)"`
    - `contextWindow = 8192`
    - `vision = true`
    - `params = LLMParams()`
  - The class KDoc line saying `ModelRole.LOCAL` resolves to null changes to describe the new rule.
- `LocalModelSection.kt`: the two switches.

**Logic**
```
local = local()   // non-null whenever a test passed; does NOT check the file exists
MAIN     -> if prefs.mainTasks: local          else cloud (as today)
FAST     -> if prefs.sideJobs or prefs.mainTasks: local ?: cloud-fast   else cloud-fast
LOCAL    -> local
FALLBACK -> if prefs.mainTasks: null           else as today
```
- With "Run tasks on this phone" on, side jobs also run locally, and that switch shows as on and
  locked. Otherwise a task that runs offline would still send its transcript to the cloud for the
  title.
- `FALLBACK` is null so `executorFor` in `AgentEngine` never moves a local task to the cloud.
- Side jobs need no new failure path. `ResolvedModel.ask` already returns null on error, and every
  caller has an answer that works without the model.
- `prefs.mainTasks` can only be on while a test has passed (step 5 turns it off otherwise), so MAIN
  is never null because of this switch.
- A model file that disappears behind the app's back is caught when the engine loads. The client
  then throws `LocalModelError("model file missing")`, and step 8 shows the error and the button.
  MAIN never quietly falls back to the "set up a model" path.

**Done when** on the test phone, with E4B passed:
1. **Side jobs:** with "Side jobs" on and a cloud MAIN, send "hi" in a new chat. The thread gets a
   title, and the run log's side-job call is labelled "Gemma 4 E4B (this phone)".
2. **Tasks:** turn "Run tasks on this phone" on, switch to airplane mode and send "Open the Clock
   app". Clock opens, the turn ends without an error, and every model call in the run log is
   labelled "Gemma 4 E4B (this phone)".

### - [ ] 8. Failure notice with "Use cloud model"

**What changes**
- `agentcore/AgentEngine.kt`:
  - New `localFailure(e): LocalModelError?` walks the cause chain
    (`generateSequence<Throwable>(e) { it.cause }`), as `failureMessage` already does. A wrapped
    error is still found.
  - `failureMessage` checks `localFailure(e)` first: "The on-device model failed: <reason>."
  - The `catch (e: Exception)` in the turn appends the notice with
    `tool = LocalGemma.NOTICE_TAG` when `localFailure(e) != null`.
- `agentcore/ChatUi.kt`:
  - The private `ItemView` gets a new `onUseCloud: () -> Unit` parameter, passed down from the
    composable that holds `ChatViewModel`.
  - A `NOTICE` row whose `tool == LocalGemma.NOTICE_TAG` shows a **Use cloud model** button that
    calls it.
  - New `ChatViewModel.useCloud()`:
    1. set `LocalGemmaPrefs.mainTasks = false`
    2. clear edit mode (`editing = false`), because `send()` in edit mode would call
       `redo(text)` and undo the turn instead
    3. call `send(text, emptyList())` with the text of the thread's last `USER` row, found the same
       way as `lastAsked` in `ChatUi.kt`
- `agentcore/README.md`: replace the "A local model" line under "Not built yet" with what now
  exists, and bump **Last reviewed**.

**Logic**
- The button appears only on local-model failures, never on cloud ones.
- It sends the message again rather than calling `regenerate()`. `regenerate()` undoes the last
  turn, and a turn that already tapped or sent something has no undo (`ThreadStore`), so it
  would do nothing after a mid-task failure.
- The new turn runs on the saved cloud model. If none is set up, it takes the normal "set up a
  model" path.
- Attachments on the original message are not sent again. The user re-attaches them if needed.

**Done when** on the test phone, with "Run tasks on this phone" on:
1. Run `adb shell am force-stop <debug package>`.
2. Run `adb shell run-as <debug package> rm files/local-models/gemma-4-E4B-it/gemma-4-E4B-it.litertlm`.
3. Send "Open the Clock app". The chat shows "The on-device model failed: …" with the button.
4. With Wi-Fi on and a cloud model saved, tap **Use cloud model**. The same message is sent again,
   Clock opens, and the run log shows the cloud model's label.

## Left out on purpose

- **Matching GPU names against a list of known-good GPUs:** the same GPU can pass or fail with a
  different driver or library version. The real test run is the only reliable answer.
- **Android's `DownloadManager`:** `LocalVoiceModels` already downloads from Hugging Face with
  progress in-app. A second downloader would split the code for no gain.
- **Moving `LocalVoiceModels` out of `voice/`:** the new `root` parameter is enough. Rename it when a
  third kind of model needs it.
- **Closing the engine on low memory (`onTrimMemory`):** a later spec if 8 GB phones show the app
  being killed. Until then the engine stays loaded while a switch is on.
- **Letting the user pick CPU or GPU:** the test keeps GPU when it passes and CPU otherwise. A
  manual choice only adds a wrong option.
- **A separate "local model" entry in the chat model picker (`ModelSheet`):** the "Run tasks on
  this phone" switch is the one place to choose, so the two can't disagree.
