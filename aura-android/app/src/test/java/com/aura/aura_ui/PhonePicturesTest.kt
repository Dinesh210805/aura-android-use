package com.aura.aura_ui

import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.activity.ComponentActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.lifecycle.ViewModelProvider
import com.aura.aura_ui.agent.conversation.CompanionConfig
import com.aura.aura_ui.agentcore.AgentChatScreen
import com.aura.aura_ui.agentcore.AgentCore
import com.aura.aura_ui.agentcore.AgentCoreDatabase
import com.aura.aura_ui.agentcore.AllChatsPage
import com.aura.aura_ui.agentcore.Attachment
import com.aura.aura_ui.agentcore.ChatCard
import com.aura.aura_ui.agentcore.ChatViewModel
import com.aura.aura_ui.agentcore.ConnectorsPage
import com.aura.aura_ui.agentcore.ItemKind
import com.aura.aura_ui.agentcore.ItemRow
import com.aura.aura_ui.agentcore.JobRow
import com.aura.aura_ui.agentcore.LogKeepPage
import com.aura.aura_ui.agentcore.MemoryPage
import com.aura.aura_ui.agentcore.MemoryRow
import com.aura.aura_ui.agentcore.RunDetailPage
import com.aura.aura_ui.agentcore.RunLogsPage
import com.aura.aura_ui.agentcore.RunMode
import com.aura.aura_ui.agentcore.SchedulesPage
import com.aura.aura_ui.agentcore.SkillsPage
import com.aura.aura_ui.agentcore.ThreadRow
import com.aura.aura_ui.agentcore.TurnState
import com.aura.aura_ui.mcp.bridge.ProviderKeyStore
import com.aura.aura_ui.presentation.screens.CompanionScreen
import com.aura.aura_ui.presentation.screens.ProviderSettingsScreen
import com.aura.aura_ui.presentation.screens.VoiceSettingsScreen
import com.aura.aura_ui.presentation.screens.agent.AgentHubScreen
import com.aura.aura_ui.presentation.screens.legal.LicensesScreen
import com.aura.aura_ui.presentation.screens.legal.PrivacyPolicyScreen
import com.aura.aura_ui.presentation.screens.settings.ApiKeysScreen
import com.aura.aura_ui.presentation.screens.settings.AppearanceScreen
import com.aura.aura_ui.presentation.screens.settings.MonoSettingsScreen
import com.aura.aura_ui.ui.theme.AccentChoice
import com.aura.aura_ui.ui.theme.AuraUITheme
import com.aura.aura_ui.ui.theme.LocalAura
import com.aura.aura_ui.ui.theme.SkyPalette
import com.aura.aura_ui.ui.theme.StyleChoice
import com.aura.aura_ui.ui.theme.auraColors
import org.robolectric.Shadows.shadowOf
import com.aura.aura_ui.agentcore.LockedContact
import com.aura.aura_ui.presentation.screens.agent.LockedUseScreen
import com.aura.aura_ui.services.LockedTalkContent
import com.aura.aura_ui.voice.LockedTalk
import com.aura.aura_ui.voice.VoiceLoop
import java.io.File
import java.time.LocalDate
import java.util.TimeZone
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.GlobalScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Draws the phone's pages, with the same made-up data each time, to `app/build/pages/<name>-<look>.png`,
 * so a change to shared code can be compared with how they looked before (`shared-ui/compare_pages.py`).
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w411dp-h1100dp-xhdpi")
class PhonePicturesTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    private enum class Look(val dark: Boolean, val style: StyleChoice) { LIGHT(false, StyleChoice.CLASSIC), DARK(true, StyleChoice.CLASSIC) }

    /** One process runs all the tests, each with its own empty files folder; what an earlier one opened must go. */
    @Before
    fun forgetEarlierTests() {
        FakeKeystore.install()
        TimeZone.setDefault(TimeZone.getTimeZone("UTC"))
        listOf(AgentCore::class.java, AgentCoreDatabase::class.java).forEach { type ->
            type.getDeclaredField("instance").apply { isAccessible = true }.set(null, null)
        }
    }

    private fun picture(name: String, act: () -> Unit = {}, page: @Composable () -> Unit) {
        var look by mutableStateOf(Look.LIGHT)
        rule.setContent { AuraUITheme(darkTheme = look.dark, styleOverride = look.style) { page() } }
        settle()
        act()
        Look.entries.forEach {
            look = it
            settle()
            save("$name-${it.name.lowercase()}")
        }
    }

    /** Pages load from disk on other threads; wait until the picture has not changed for a second. */
    private fun settle() {
        var last = draw()
        var same = 0
        repeat(100) {
            Thread.sleep(200)
            val now = draw()
            same = if (now.sameAs(last)) same + 1 else 0
            if (same == 5) return
            last = now
        }
        error("The page never came to rest.")
    }

    private fun draw(): Bitmap {
        rule.waitForIdle()
        // Not captureToImage: it waits for the display to redraw, and there is no display.
        val view = rule.activity.window.decorView
        val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        rule.runOnUiThread { view.draw(Canvas(bitmap)) }
        return bitmap
    }

    private fun save(name: String) {
        val file = File("build/pages/$name.png").apply { parentFile!!.mkdirs() }
        file.outputStream().use { draw().compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    // A fixed day, so no page says "Today".
    private val at = 1_760_000_000_000L
    private val app get() = rule.activity.application
    private val dao get() = AgentCoreDatabase.get(app).dao()

    private fun chat() = runBlocking {
        dao.upsertThread(ThreadRow("goa", "Weekend in Goa", at, at + 60_000, pinned = true))
        dao.upsertThread(ThreadRow("rent", "Rent reminder", at, at, voice = true))
        var row = 0L
        suspend fun add(kind: ItemKind, text: String, tool: String? = null, ok: Boolean? = null) {
            dao.insertItem(ItemRow(threadId = "goa", atMs = at + 1_000 * row++, kind = kind.name, text = text, tool = tool, ok = ok))
        }
        add(ItemKind.USER, "Find me a hotel near the beach")
        add(ItemKind.TOOL, "", "web_search", true)
        add(ItemKind.TOOL, "", "web_extract", false)
        add(ItemKind.PROMPT, "Which dates?")
        add(ItemKind.ASSISTANT, "# Two good ones\n- **Sea View**, 200 m from the sand\n- Palm Court, cheaper\n\nTo compare:\n```\nsea 5400\npalm 3900\n```")
        add(ItemKind.CARD, ChatCard.Sources(listOf(ChatCard.Link("Sea View", "https://www.example.com/sea"))).encode())
        add(ItemKind.CARD, ChatCard.Contacts(listOf(ChatCard.Person(1, "Asha", "+91 90000 00001"), ChatCard.Person(2, "Asha Rao", "+91 90000 00002")), choose = true).encode())
        add(ItemKind.CARD, ChatCard.Result("Done", listOf("Asked the hotel", "Waiting for a reply"), "WhatsApp").encode())
        add(ItemKind.NOTICE, "Gemini is busy, so I continued with Groq.")
        add(ItemKind.RUN, "run-1", "FAILED")
        dao.insertItem(ItemRow(threadId = "rent", atMs = at, kind = ItemKind.USER.name, text = "Remind me about rent"))
    }

    private fun runs() {
        val traces = File(app.filesDir, "agentcore/traces").apply { mkdirs() }
        val end = at + 9_000
        File(traces, "steps-${LocalDate.now()}.jsonl").writeText(
            """
            {"run":"run-1","atMs":$at,"type":"start","text":"Find me a hotel near the beach","detail":"Gemini / flash"}
            {"run":"run-1","atMs":${at + 1_000},"type":"say","text":"I'll search first."}
            {"run":"run-1","atMs":${at + 2_000},"type":"tool","tool":"web_search","args":"{\"query\":\"goa beach hotel\"}","result":"{\"results\":[]}","durationMs":800}
            {"run":"run-1","atMs":${at + 4_000},"type":"note","text":"","detail":"Press check: harmless"}
            {"run":"run-1","atMs":$end,"type":"end","text":"No hotel answered.","detail":"FAILED","ok":false}
            """.trimIndent() + "\n",
        )
    }

    private fun openChat(id: String?) = rule.runOnUiThread { ViewModelProvider(rule.activity)[ChatViewModel::class.java].chat.open(id) }

    @Test fun chat_open() { chat(); picture("chat", { openChat("goa") }) { AgentChatScreen() } }

    private fun key() {
        ProviderKeyStore(app).run {
            setKey("gemini", "a-key-for-tests")
            setSelectedEndpointId("gemini")
            setSelectedModel("gemini", "gemini-flash")
        }
    }

    @Test fun chat_ready() { key(); chat(); picture("chat-ready", { openChat("rent") }) { AgentChatScreen(onVoice = {}) } }

    @Test fun api_keys_saved() { key(); picture("api-keys-saved") { ApiKeysScreen(AgentCore.get(app)) } }

    /** Files in a message and in a card, and a card that waits for a yes. */
    @OptIn(DelicateCoroutinesApi::class)
    @Test fun chat_waiting() {
        chat()
        runBlocking {
            val sent = listOf(Attachment("content://gone/1", "application/pdf", "Tickets.pdf", 90_000), Attachment("content://gone/2", "image/png", "Beach.png", 1_000))
            dao.insertItem(ItemRow(threadId = "rent", atMs = at + 1, kind = ItemKind.USER.name, text = "Which of these is the lease?", attachmentsJson = Json.encodeToString(ListSerializer(Attachment.serializer()), sent)))
            val found = listOf(
                ChatCard.FileItem("content://gone/3", "Front door.jpg", "image/jpeg"),
                ChatCard.FileItem("content://gone/4", "Lease 2025.pdf", "application/pdf", sizeBytes = 1_234_567, modifiedMs = at),
                ChatCard.FileItem("content://gone/5", "Voice note.m4a", "audio/mp4", sizeBytes = 900, modifiedMs = at),
            )
            dao.insertItem(ItemRow(threadId = "rent", atMs = at + 2, kind = ItemKind.CARD.name, text = ChatCard.Files(found).encode()))
        }
        val broker = AgentCore.get(app).broker
        val waiting = GlobalScope.launch {
            broker.ask(TurnState("rent", RunMode.FOREGROUND, sink = {}), "Send this to Asha?\n\"The lease is attached.\"", listOf("Send", "Cancel"), confirm = true, canChange = true)
        }
        picture("chat-waiting", { openChat("rent") }) { AgentChatScreen() }
        waiting.cancel()
    }

    @Test fun drawer() { chat(); picture("drawer", { openChat("goa"); settle(); rule.onNodeWithContentDescription("Chats and places").performClick() }) { AgentChatScreen() } }

    @Test fun find() { chat(); picture("find", { openChat("goa"); settle(); rule.onNodeWithContentDescription("Find in chat").performClick() }) { AgentChatScreen() } }

    @Test fun chats() { chat(); picture("chats") { AllChatsPage({}) } }

    @Test fun run_logs() { runs(); picture("run-logs") { RunLogsPage({}, {}) } }

    @Test fun run_detail() { runs(); picture("run-detail") { RunDetailPage("run-1", {}) } }

    @Test fun log_keep() = picture("log-keep") { LogKeepPage() }

    @Test fun schedules() {
        runBlocking { dao.insertJob(JobRow(prompt = "Tell me the top news", dailyAtMinute = 480, nextRunMs = at)) }
        picture("schedules") { SchedulesPage() }
    }

    @Test fun memory() {
        runBlocking {
            dao.insertMemory(MemoryRow(kind = "USER", text = "Prefers tea over coffee", createdAtMs = at, pinned = true))
            dao.insertMemory(MemoryRow(kind = "NOTES", text = "The gate code changes monthly", createdAtMs = at, source = "LEARNED"))
            dao.insertMemory(MemoryRow(kind = "USER", text = "Works in Goa in January", createdAtMs = at, staged = true))
        }
        picture("memory") { MemoryPage() }
    }

    @Test fun skills() {
        AgentCore.get(app).skills.save("book-a-cab", "Books a cab home", "1. Open the cab app\n2. Pick home")
        AgentCore.get(app).learning.drafts.save("pay-the-bill", "Pays the power bill", "1. Open the power app")
        picture("skills") { SkillsPage() }
    }

    @Test fun connectors() = picture("connectors") { ConnectorsPage() }

    @Test fun agent() = picture("agent") { AgentHubScreen({}) }

    @Test fun locked() {
        shadowOf(app).grantPermissions(android.Manifest.permission.CALL_PHONE)
        AgentCore.get(app).lockedUse.apply {
            calls = true
            add(LockedContact("Mom", "+91 98000 00000"))
        }
        picture("locked") { LockedUseScreen() }
    }

    @Test fun locked_talk() = picture("locked-talk") {
        LockedTalkContent(LockedTalk.Look("turn on the torch", "The torch is on."), VoiceLoop.Phase.LISTENING, { 0.3f }, "", {})
    }

    @Test fun model() = picture("model") { ProviderSettingsScreen(AgentCore.get(app), {}) }

    @Test fun api_keys() = picture("api-keys", ::assertNoScreenshots) { ApiKeysScreen(AgentCore.get(app)) }

    private fun assertNoScreenshots() =
        org.junit.Assert.assertTrue("keys could be in a screenshot", rule.activity.window.attributes.flags and android.view.WindowManager.LayoutParams.FLAG_SECURE != 0)

    @Test fun appearance() = picture("appearance") { AppearanceScreen() }

    /** The Sky look at noon; the real one follows the clock. */
    @Test fun sky() = picture("sky") {
        CompositionLocalProvider(LocalAura provides auraColors(dark = false, AccentChoice.DEFAULT, StyleChoice.SKY, SkyPalette.at(12.0, dark = false))) { AppearanceScreen() }
    }

    @Test fun settings() = picture("settings") { MonoSettingsScreen({}) }

    @Test fun voice() {
        key()
        CompanionConfig(app).useGeminiLive = true
        picture("voice") { CompanionScreen({}, {}) }
    }

    @Test fun voice_live() {
        key()
        CompanionConfig(app).useGeminiLive = true
        picture("voice-live") { VoiceSettingsScreen() }
    }

    @Test fun privacy() = picture("privacy") { PrivacyPolicyScreen({}) }

    @Test fun licences() = picture("licences") { LicensesScreen({}) }
}
