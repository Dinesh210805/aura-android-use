package com.aura.aura_ui.agent.llm

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.Interceptor
import okhttp3.ResponseBody.Companion.toResponseBody

/**
 * Keeps a tool call whose arguments the model wrote badly from ending the whole task.
 *
 * - Contract: arguments that are not a JSON object become an object with the one key [UNREADABLE], holding
 *   how they began. `ToolHub` answers such a call with an error and runs nothing. Empty arguments mean
 *   "no arguments" and become `{}`. Everything else is left as it was.
 * - Change together: only a caller that refuses [UNREADABLE] may ask for this (`ProviderRegistry.chatModel`). In the
 *   older loop in `agent/` a marked call would run as one without arguments.
 * - Why on the wire: Koog parses the arguments while it reads the reply and throws away the reply when
 *   it cannot. The bad text must not go back either: a strict provider refuses every later request.
 * - Fails: open; a reply of another shape passes unchanged.
 */
internal object ToolArguments {
    const val UNREADABLE = "_unreadable_arguments"
    private const val MAX_KEPT = 200

    fun readable(args: String): String = when {
        args.isBlank() -> "{}"
        parse(args) is JsonObject -> args
        else -> JsonObject(mapOf(UNREADABLE to JsonPrimitive(args.take(MAX_KEPT)))).toString()
    }

    fun interceptor(): Interceptor = Interceptor { chain ->
        val response = chain.proceed(chain.request())
        val type = response.body.contentType()
        if (!response.isSuccessful || type?.subtype?.contains("json", ignoreCase = true) != true) return@Interceptor response
        val text = response.body.string()
        // The old length would be checked against the new body.
        response.newBuilder().removeHeader("Content-Length").body((repaired(text) ?: text).toResponseBody(type)).build()
    }

    /** [body] with every call's arguments [readable], or null when nothing had to change. */
    fun repaired(body: String): String? {
        if ("\"tool_calls\"" !in body) return null
        val root = parse(body) as? JsonObject ?: return null
        val fixed = root.with("choices") { choice ->
            (choice as? JsonObject)?.let { c ->
                val message = (c["message"] as? JsonObject)?.with("tool_calls") { call ->
                    (call as? JsonObject)?.let { JsonObject(it + ("function" to (function(it["function"]) ?: return@let call))) } ?: call
                }
                message?.let { JsonObject(c + ("message" to it)) }
            } ?: choice
        }
        return fixed.takeIf { it != root }?.toString()
    }

    private fun function(element: Any?): JsonObject? {
        val function = element as? JsonObject ?: return null
        val args = (function["arguments"] as? JsonPrimitive)?.takeIf { it.isString } ?: return function
        return JsonObject(function + ("arguments" to JsonPrimitive(readable(args.content))))
    }

    private fun JsonObject.with(key: String, change: (kotlinx.serialization.json.JsonElement) -> kotlinx.serialization.json.JsonElement): JsonObject {
        val list = this[key] as? JsonArray ?: return this
        return JsonObject(this + (key to JsonArray(list.map(change))))
    }

    private fun parse(text: String) = runCatching { Json.parseToJsonElement(text) }.getOrNull()
}
