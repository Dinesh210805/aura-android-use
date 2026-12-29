package com.aura.desktop

import com.aura.aura_ui.agent.llm.LlmEndpointCatalog
import java.util.concurrent.ConcurrentLinkedQueue
import kotlinx.serialization.json.JsonPrimitive
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest

/**
 * A local server that answers like an OpenAI-compatible provider.
 * - Contract: a request that offers tools is a step of a turn and gets the next scripted reply; any
 *   other request is a side job (a title, a check) and gets [aside].
 */
class FakeProvider : AutoCloseable {
    private val replies = ConcurrentLinkedQueue<String>()
    private val server = MockWebServer()

    /** Bodies of the turns' requests, oldest first. */
    val requests = ConcurrentLinkedQueue<String>()

    @Volatile
    var aside: (body: String) -> String = { "ok" }

    init {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val body = request.body?.utf8().orEmpty()
                val message = if ("\"tools\"" in body) {
                    requests += body
                    replies.poll() ?: text("nothing scripted")
                } else {
                    text(aside(body))
                }
                return MockResponse.Builder().addHeader("Content-Type", "application/json").body(
                    """{"id":"1","object":"chat.completion","created":1,"model":"fake","choices":[{"index":0,"message":$message,"finish_reason":"stop"}],"usage":{"prompt_tokens":10,"completion_tokens":5,"total_tokens":15}}""",
                ).build()
            }
        }
        server.start()
    }

    fun says(text: String) = apply { replies += text(text) }

    fun calls(tool: String, args: String) = apply {
        replies += """{"role":"assistant","content":null,"tool_calls":[{"id":"c${replies.size}","type":"function","function":{"name":"$tool","arguments":${JsonPrimitive(args)}}}]}"""
    }

    private fun text(text: String) = """{"role":"assistant","content":${JsonPrimitive(text)}}"""

    /** Makes this server the model [core] uses. */
    fun useIn(core: DesktopCore) {
        val base = server.url("/").toString().trimEnd('/')
        core.endpoints.upsert(LlmEndpointCatalog.builtinById("openai")!!.copy(id = ID, displayName = "Fake", baseUrl = base, modelsUrl = "$base/models", isBuiltIn = false))
        core.keys.setKey(ID, KEY)
        core.keys.setSelectedEndpointId(ID)
        core.keys.setSelectedModel(ID, "fake")
    }

    override fun close() = server.close()

    companion object {
        const val ID = "custom:fake"
        const val KEY = "sk-this-is-a-test-key"
    }
}
