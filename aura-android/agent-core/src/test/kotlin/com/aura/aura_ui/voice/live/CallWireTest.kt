package com.aura.aura_ui.voice.live

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CallWireTest {
    private fun json(text: String) = Json.parseToJsonElement(text).jsonObject
    private operator fun JsonObject.div(key: String) = getValue(key).jsonObject
    private fun setup(handle: String? = null, words: List<String> = emptyList()) =
        json(CallWire.setup(CallWire.Setup(LiveModel.GEMINI_LIVE_1, "Achird", "Be AURA.", words, handle))) / "setup"

    @Test fun `the setup has the chosen model, the tools and no thinking level`() {
        val setup = setup()
        assertEquals("models/gemini-live-1", setup.getValue("model").jsonPrimitive.content)
        assertFalse("thinkingConfig" in setup / "generationConfig")
        val tools = setup.getValue("tools").jsonArray.single().jsonObject.getValue("functionDeclarations").jsonArray.map { it.jsonObject }
        assertEquals(listOf("start_task", "change_task", "task_status", "control_task", "answer_question", "ask_agent", "end_call"), tools.map { it.getValue("name").jsonPrimitive.content })
        assertTrue(tools.all { it.getValue("behavior").jsonPrimitive.content == "NON_BLOCKING" })
    }

    @Test fun `resumption is asked for on the first connect, and the handle goes out later`() {
        assertTrue((setup() / "sessionResumption").isEmpty())
        assertEquals("h1", (setup("h1") / "sessionResumption").getValue("handle").jsonPrimitive.content)
    }

    @Test fun `expected words are left out when there are none`() {
        assertFalse("customVocabulary" in setup() / "inputAudioTranscription")
        assertEquals(1, (setup(words = listOf("Spotify")) / "inputAudioTranscription").getValue("customVocabulary").jsonArray.size)
    }

    @Test fun `two tool calls in a frame are two events, and odd arguments do no harm`() {
        val events = CallWire.parse("""{"toolCall":{"functionCalls":[{"id":"1","name":"start_task","args":{"request":"Play jazz"}},{"id":"2","name":"control_task","args":{"action":{"odd":1}}},7]}}""")
        assertEquals(listOf(CallEvent.ToolCall("1", "start_task", mapOf("request" to "Play jazz")), CallEvent.ToolCall("2", "control_task", emptyMap())), events)
    }

    @Test fun `every sound of a frame is kept, beside its words`() {
        val events = CallWire.parse("""{"usageMetadata":{"totalTokenCount":12},"serverContent":{"modelTurn":{"parts":[{"inlineData":{"data":"AAA="}},{"inlineData":{"data":"AQE="}}]},"outputTranscription":{"text":"Hi"},"turnComplete":true}}""")
        assertEquals(2, events.count { it is CallEvent.Audio })
        assertTrue(CallEvent.Said("Hi") in events && CallEvent.ReplyEnded in events)
    }

    @Test fun `a handle that cannot be resumed is not kept, and garbage gives nothing`() {
        assertEquals(emptyList<CallEvent>(), CallWire.parse("""{"sessionResumptionUpdate":{"newHandle":"h","resumable":false}}"""))
        assertEquals(listOf(CallEvent.Handle("h")), CallWire.parse("""{"sessionResumptionUpdate":{"newHandle":"h","resumable":true}}"""))
        listOf("not json", "{}", "[]", """{"serverContent":7,"toolCall":[]}""").forEach { assertEquals(emptyList<CallEvent>(), CallWire.parse(it)) }
    }

    @Test fun `a tool's result carries its call's id and whether to speak`() {
        val sent = (json(CallWire.toolResponse(CallEvent.ToolCall("9", "start_task", emptyMap()), "Started.", silent = true)) / "toolResponse").getValue("functionResponses").jsonArray.single().jsonObject
        assertEquals(listOf("9", "start_task", "SILENT"), listOf("id", "name", "scheduling").map { sent.getValue(it).jsonPrimitive.content })
    }
}
