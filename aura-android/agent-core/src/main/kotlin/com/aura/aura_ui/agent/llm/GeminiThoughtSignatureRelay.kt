package com.aura.aura_ui.agent.llm

import com.aura.aura_ui.AuraLog
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.Interceptor
import okhttp3.RequestBody.Companion.toRequestBody
import okio.Buffer

/**
 * Wire-level relay for **Gemini 3 thought signatures** over the OpenAI-compat surface.
 *
 * Gemini 3.x are *thinking* models. When they return a `functionCall`, they attach an
 * opaque per-call `thought_signature` and then **require** that signature to be echoed
 * back on the matching assistant tool-call in the next request. Omitting it fails the
 * whole turn with `400 INVALID_ARGUMENT`:
 *
 * > "Function call is missing a thought_signature in functionCall parts … function call
 * > `default_api:lookup_app`, position 2."
 *
 * On Gemini's `/v1beta/openai/chat/completions` surface the signature rides on the
 * tool-call as `tool_calls[].extra_content.google.thought_signature`. Koog's
 * [ai.koog.prompt.executor.clients.openai.OpenAILLMClient] has no model field for it,
 * so it is silently dropped on the round-trip — exactly the class of OpenAI-compat gap
 * the sibling [KoogOpenAiToolArgRepair] patches. We repair it the same way: capture the
 * `extra_content` off each response tool-call (keyed by its `id`) and re-inject it into
 * the matching assistant tool-call on the next request.
 *
 * Keying by tool-call `id` is exact: the OpenAI wire round-trips that id (the `tool`
 * result message references it via `tool_call_id`), and Gemini's ids are unique per call.
 *
 * A call with no signature on record came from another model: AURA switches provider in the middle of a
 * turn when the main one is down, and a restart empties the map. [FOREIGN_CALL] is the value Google
 * documents for such history; without it the switch itself fails the turn. It goes on the first call of a
 * message only, because Gemini signs just the first of parallel calls.
 *
 * Gemini-only by nature — Groq/OpenRouter never emit `extra_content`, so for them the
 * capture map stays empty and injection is a no-op. The [interceptor] still gates on the
 * Gemini host to skip parsing other providers' bodies. Both transforms **fail open**.
 *
 * The relay is stateful across the two HTTP calls of a turn via a small bounded map;
 * the OkHttp client is reused for every call within an agent run, so capture-then-replay
 * works without threading state through Koog.
 */
internal object GeminiThoughtSignatureRelay {

    private const val TAG = "AuraAgentHttp"
    private const val GEMINI_HOST = "generativelanguage.googleapis.com"
    private const val MAX_ENTRIES = 128

    /** `extra_content` for a call Gemini did not make itself. */
    private val FOREIGN_CALL = JsonObject(
        mapOf("google" to JsonObject(mapOf("thought_signature" to JsonPrimitive("skip_thought_signature_validator")))),
    )

    private val json = Json { ignoreUnknownKeys = true }

    /** toolCallId → its `extra_content` object. Bounded LRU; access is synchronized. */
    private val signatures = object : LinkedHashMap<String, JsonElement>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, JsonElement>) =
            size > MAX_ENTRIES
    }

    /**
     * Single interceptor that does both legs: inject captured signatures into the outgoing
     * request, then capture fresh ones off the response. Only runs for the Gemini host.
     */
    fun interceptor(): Interceptor = Interceptor { chain ->
        val request = chain.request()
        if (request.url.host != GEMINI_HOST) return@Interceptor chain.proceed(request)

        val outgoing = runCatching {
            val original = request.body ?: return@runCatching request
            val mediaType = original.contentType()
            if (mediaType?.subtype?.contains("json", ignoreCase = true) != true) return@runCatching request
            val text = Buffer().also { original.writeTo(it) }.readUtf8()
            val patched = injectIntoRequest(text) ?: return@runCatching request
            request.newBuilder().method(request.method, patched.toRequestBody(mediaType)).build()
        }.getOrDefault(request)

        val response = chain.proceed(outgoing)
        runCatching {
            val body = response.peekBody(Long.MAX_VALUE).string()
            captureFromResponse(body)
        }
        response
    }

    /** Records every tool-call signature in [responseBody]. Fails open (no throw). */
    fun captureFromResponse(responseBody: String) {
        val sigs = extractToolCallSignatures(responseBody)
        if (sigs.isEmpty()) return
        synchronized(signatures) { sigs.forEach { (id, sig) -> signatures[id] = sig } }
        if (AuraLog.debug) AuraLog.i(TAG, "Captured ${sigs.size} Gemini thought-signature(s)")
    }

    /** Re-injects stored signatures into [requestBody]; null when nothing changes. */
    fun injectIntoRequest(requestBody: String): String? {
        val snapshot = synchronized(signatures) { HashMap(signatures) }
        return injectToolCallSignatures(requestBody, snapshot)?.also {
            if (AuraLog.debug) AuraLog.i(TAG, "Re-injected Gemini thought-signature(s)")
        }
    }

    // ── Pure transforms (unit-tested) ──────────────────────────────────────────

    /**
     * Maps `toolCallId → extra_content` for every response tool-call that carries one.
     * Reads OpenAI's non-streaming shape (`choices[].message.tool_calls[]`) and a streamed
     * body (`data:` lines, `choices[].delta.tool_calls[]`). Fails open to an empty map on any
     * parse failure.
     */
    fun extractToolCallSignatures(responseBody: String): Map<String, JsonElement> {
        val out = LinkedHashMap<String, JsonElement>()
        val chunks = if (responseBody.trimStart().startsWith("data:")) {
            responseBody.lineSequence().filter { it.startsWith("data:") }.map { it.removePrefix("data:").trim() }
        } else {
            sequenceOf(responseBody)
        }
        chunks.forEach { chunk ->
            val root = runCatching { json.parseToJsonElement(chunk) as? JsonObject }.getOrNull() ?: return@forEach
            val choices = root["choices"] as? JsonArray ?: return@forEach
            choices.forEach { choice ->
                val c = choice as? JsonObject ?: return@forEach
                val message = (c["message"] ?: c["delta"]) as? JsonObject ?: return@forEach
                val calls = message["tool_calls"] as? JsonArray ?: return@forEach
                calls.forEach { call ->
                    val o = call as? JsonObject ?: return@forEach
                    val id = (o["id"] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return@forEach
                    val extra = o["extra_content"] as? JsonObject ?: return@forEach
                    out[id] = extra
                }
            }
        }
        return out
    }

    /**
     * Adds the stored `extra_content` to each assistant tool-call in [requestBody] whose
     * `id` is in [sigs] and that does not already carry one, and [FOREIGN_CALL] to the first call of a
     * message that then has none. Returns the rewritten body, or null when nothing changed (so the caller
     * leaves the request untouched).
     */
    fun injectToolCallSignatures(requestBody: String, sigs: Map<String, JsonElement>): String? {
        if ("tool_calls" !in requestBody) return null
        val root = runCatching { json.parseToJsonElement(requestBody) as? JsonObject }.getOrNull() ?: return null
        val messages = root["messages"] as? JsonArray ?: return null

        var changed = false
        val newMessages = JsonArray(
            messages.map { message ->
                val msg = message as? JsonObject ?: return@map message
                val calls = msg["tool_calls"] as? JsonArray ?: return@map message
                val signed = calls.map { call ->
                    val c = call as? JsonObject ?: return@map call
                    if (c["extra_content"] != null) return@map call
                    val id = (c["id"] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return@map call
                    val sig = sigs[id] ?: return@map call
                    changed = true
                    JsonObject(c + ("extra_content" to sig))
                }
                val first = signed.firstOrNull() as? JsonObject
                val newCalls = if (first != null && signed.none { (it as? JsonObject)?.get("extra_content") != null }) {
                    changed = true
                    listOf(JsonObject(first + ("extra_content" to FOREIGN_CALL))) + signed.drop(1)
                } else {
                    signed
                }
                JsonObject(msg + ("tool_calls" to JsonArray(newCalls)))
            },
        )

        if (!changed) return null
        return json.encodeToString(JsonObject(root + ("messages" to newMessages)))
    }
}
