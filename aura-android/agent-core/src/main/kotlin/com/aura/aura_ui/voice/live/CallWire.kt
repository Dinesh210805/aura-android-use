package com.aura.aura_ui.voice.live

import java.util.Base64
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

/**
 * The Gemini Live wire format (`BidiGenerateContent`) for a call.
 *
 * - Contract: pure. [parse] never throws; a frame it does not know gives no events. One frame can carry
 *   several, so they come as a list, in order.
 * - Why no thinking level is sent: unset is the fast one on every [LiveModel].
 */
object CallWire {
    const val ENDPOINT =
        "https://generativelanguage.googleapis.com/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent"

    /** Mic audio in: 16 kHz mono 16-bit little-endian PCM. AURA's voice out: the same at 24 kHz. */
    const val INPUT_RATE = 16_000
    const val OUTPUT_RATE = 24_000

    private val json = Json { ignoreUnknownKeys = true }

    data class Setup(
        val model: LiveModel,
        val voice: String,
        val instruction: String,
        /** Words the transcriber should expect, such as app names. Empty when the server refused them. */
        val vocabulary: List<String> = emptyList(),
        val resumeHandle: String? = null,
    )

    fun setup(s: Setup): String = buildJsonObject {
        putJsonObject("setup") {
            put("model", "models/${s.model.id}")
            putJsonObject("systemInstruction") { putJsonArray("parts") { add(buildJsonObject { put("text", s.instruction) }) } }
            putJsonArray("tools") { add(buildJsonObject { put("functionDeclarations", CallTools.DECLARATIONS) }) }
            putJsonObject("generationConfig") {
                putJsonArray("responseModalities") { add("AUDIO") }
                putJsonObject("speechConfig") {
                    putJsonObject("voiceConfig") { putJsonObject("prebuiltVoiceConfig") { put("voiceName", s.voice) } }
                }
            }
            putJsonObject("realtimeInputConfig") {
                putJsonObject("automaticActivityDetection") {
                    // Start eagerly, end patiently: a pause inside a sentence is not its end.
                    put("startOfSpeechSensitivity", "START_SENSITIVITY_HIGH")
                    put("endOfSpeechSensitivity", "END_SENSITIVITY_LOW")
                    put("prefixPaddingMs", PREFIX_PADDING_MS)
                    put("silenceDurationMs", SILENCE_MS)
                }
                put("activityHandling", "START_OF_ACTIVITY_INTERRUPTS")
            }
            putJsonObject("inputAudioTranscription") {
                if (s.vocabulary.isNotEmpty()) putJsonArray("customVocabulary") { s.vocabulary.take(MAX_VOCABULARY).forEach { add(it) } }
            }
            putJsonObject("outputAudioTranscription") {}
            putJsonObject("contextWindowCompression") {
                put("triggerTokens", TRIGGER_TOKENS)
                putJsonObject("slidingWindow") { put("targetTokens", TARGET_TOKENS) }
            }
            // Sent on the first connect too: without it the server never gives a handle to resume with.
            putJsonObject("sessionResumption") { s.resumeHandle?.let { put("handle", it) } }
        }
    }.toString()

    fun audio(pcm16k: ByteArray): String = realtime {
        putJsonObject("audio") {
            put("mimeType", "audio/pcm;rate=$INPUT_RATE")
            put("data", Base64.getEncoder().encodeToString(pcm16k))
        }
    }

    /** The mic closed: the server ends the person's turn now instead of waiting for silence. */
    fun audioStreamEnd(): String = realtime { put("audioStreamEnd", true) }

    private fun realtime(body: JsonObjectBuilder.() -> Unit) = buildJsonObject { putJsonObject("realtimeInput", body) }.toString()

    /** One finished text turn, which the model answers aloud. */
    fun text(text: String): String = content(text, answered = true)

    /** Something the model should know and not speak about: an unfinished turn, which it does not answer. */
    fun note(text: String): String = content(text, answered = false)

    private fun content(text: String, answered: Boolean): String = buildJsonObject {
        putJsonObject("clientContent") {
            putJsonArray("turns") {
                add(buildJsonObject {
                    put("role", "user")
                    putJsonArray("parts") { add(buildJsonObject { put("text", text) }) }
                })
            }
            put("turnComplete", answered)
        }
    }.toString()

    /** With [silent] the model takes note and says nothing; otherwise it speaks once it is idle. */
    fun toolResponse(call: CallEvent.ToolCall, result: String, silent: Boolean): String = buildJsonObject {
        putJsonObject("toolResponse") {
            putJsonArray("functionResponses") {
                add(buildJsonObject {
                    put("id", call.id)
                    put("name", call.name)
                    putJsonObject("response") { put("result", result) }
                    put("scheduling", if (silent) "SILENT" else "WHEN_IDLE")
                })
            }
        }
    }.toString()

    fun parse(frame: String): List<CallEvent> = runCatching {
        val root = json.parseToJsonElement(frame).jsonObject
        buildList {
            if ("setupComplete" in root) add(CallEvent.Ready)
            root.obj("serverContent")?.let { addAll(content(it)) }
            root.obj("toolCall")?.get("functionCalls")?.jsonArray?.forEach { call ->
                val c = call as? JsonObject ?: return@forEach
                add(CallEvent.ToolCall(c.str("id").orEmpty(), c.str("name").orEmpty(), arguments(c["args"])))
            }
            root.obj("sessionResumptionUpdate")?.let { u -> u.str("newHandle")?.takeIf { u.flag("resumable") }?.let { add(CallEvent.Handle(it)) } }
            if ("goAway" in root) add(CallEvent.GoAway)
        }
    }.getOrDefault(emptyList())

    private fun content(sc: JsonObject): List<CallEvent> = buildList {
        sc.obj("modelTurn")?.get("parts")?.jsonArray?.forEach { part ->
            val data = (part as? JsonObject)?.obj("inlineData")?.str("data") ?: return@forEach
            runCatching { Base64.getDecoder().decode(data) }.getOrNull()?.let { add(CallEvent.Audio(it)) }
        }
        sc.obj("inputTranscription")?.str("text")?.let { add(CallEvent.Heard(it)) }
        sc.obj("outputTranscription")?.str("text")?.let { add(CallEvent.Said(it)) }
        if (sc.flag("interrupted")) add(CallEvent.Interrupted)
        if (sc.flag("generationComplete") || sc.flag("turnComplete")) add(CallEvent.ReplyEnded)
    }

    private fun arguments(args: JsonElement?): Map<String, String> =
        (args as? JsonObject).orEmpty().mapNotNull { (key, value) -> (value as? JsonPrimitive)?.contentOrNull?.let { key to it } }.toMap()

    private fun JsonObject.obj(key: String): JsonObject? = this[key] as? JsonObject
    private fun JsonObject.str(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull
    private fun JsonObject.flag(key: String): Boolean = (this[key] as? JsonPrimitive)?.booleanOrNull == true

    /** The longest silence Google recommends (500 to 800 ms). */
    const val SILENCE_MS = 800

    /** Enough leading audio that the first consonant is not clipped. */
    const val PREFIX_PADDING_MS = 200

    /** The whole history is counted, and paid for, on every turn. This is still dozens of turns. */
    const val TRIGGER_TOKENS = 16_000
    const val TARGET_TOKENS = 8_000

    /** Google takes 1,000 words and recognises best with up to 100. */
    const val MAX_VOCABULARY = 100
}

/** One thing the Live server told us. */
sealed interface CallEvent {
    data object Ready : CallEvent
    class Audio(val pcm24k: ByteArray) : CallEvent

    /** The next piece of what the person said, or of what AURA says. */
    data class Heard(val text: String) : CallEvent
    data class Said(val text: String) : CallEvent
    data object Interrupted : CallEvent

    /** Everything of this reply has been sent; it may still be playing. */
    data object ReplyEnded : CallEvent
    data class ToolCall(val id: String, val name: String, val args: Map<String, String>) : CallEvent
    data class Handle(val value: String) : CallEvent
    data object GoAway : CallEvent
}
