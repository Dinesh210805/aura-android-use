package com.aura.desktop

import com.aura.aura_ui.agent.llm.LlmEndpointCatalog
import java.io.File
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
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
    private val released = CountDownLatch(1)

    /** Bodies of the turns' requests, oldest first. */
    val requests = ConcurrentLinkedQueue<String>()

    @Volatile
    var aside: (body: String) -> String = { "ok" }

    init {
        // Trust must be in place before the first client of any kind is made.
        LocalHttps.context
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                if (request.method == "GET") {
                    return MockResponse.Builder().addHeader("Content-Type", "application/json").body("""{"data":[{"id":"fake"},{"id":"fake-large"}]}""").build()
                }
                val body = request.body?.utf8().orEmpty()
                val message = if ("\"tools\"" in body) {
                    requests += body
                    replies.poll() ?: text("nothing scripted")
                } else {
                    text(aside(body))
                }
                if ("\"stream\":true" in body) return streamed(message)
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

    /** The next step gets no answer until [close]. */
    fun hangs() = apply { replies += HANG }

    private fun streamed(message: String): MockResponse {
        if (message == HANG) runCatching { released.await() }
        fun chunk(delta: String, finish: String) =
            """data: {"id":"1","object":"chat.completion.chunk","created":1,"model":"fake","choices":[{"index":0,"delta":$delta,"finish_reason":$finish}]}""" + "\n\n"
        val delta = message.replace("\"tool_calls\":[{", "\"tool_calls\":[{\"index\":0,")
        val finish = if ("tool_calls" in message) "tool_calls" else "stop"
        return MockResponse.Builder().addHeader("Content-Type", "text/event-stream")
            .body(chunk(if (message == HANG) "{}" else delta, "null") + chunk("{}", "\"$finish\"") + "data: [DONE]\n\n").build()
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

    override fun close() {
        released.countDown()
        server.close()
    }

    companion object {
        private const val HANG = "hang"
        const val ID = "custom:fake"
        const val KEY = "sk-this-is-a-test-key"
    }
}

/**
 * The desktop's core on [root], with no phone.
 * - Why every test uses it: the default address is where a real `aura-mcp-connect` listens on this PC,
 *   and a test must never reach the user's phone.
 */
fun testCore(root: File, env: Map<String, String> = emptyMap()) = DesktopCore(root, env, bridgeUrl = "http://127.0.0.1:1")
