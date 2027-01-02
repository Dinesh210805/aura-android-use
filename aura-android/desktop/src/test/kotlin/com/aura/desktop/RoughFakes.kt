package com.aura.desktop

import com.aura.aura_ui.agent.llm.LlmEndpointCatalog
import java.io.File
import java.io.InputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URI
import java.net.URLDecoder
import java.nio.file.Files
import java.security.KeyStore
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import kotlin.concurrent.thread
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.Protocol
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest

internal fun json(body: String, code: Int = 200): MockResponse =
    MockResponse.Builder().code(code).addHeader("Content-Type", "application/json").body(body).build()

/**
 * An OpenAI-compatible provider that is as strict as the real one and can misbehave on purpose.
 * - Contract: [step] answers each request that offers tools, [aside] every other one. A request the real
 *   API would refuse (a bad tool name, a call without its result) gets a 400 and is noted in [refused].
 */
internal class RoughProvider : AutoCloseable {
    private val server = MockWebServer()
    val requests = CopyOnWriteArrayList<String>()
    val refused = CopyOnWriteArrayList<String>()

    @Volatile
    var step: (body: String) -> MockResponse = { says("ok") }

    @Volatile
    var aside: (body: String) -> MockResponse = { says("ok") }

    init {
        // Trust must be in place before the first client of any kind is made.
        LocalHttps.context
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                if (request.method == "GET") return json("""{"data":[{"id":"fake"}]}""")
                val body = request.body?.utf8().orEmpty()
                val parsed = Json.parseToJsonElement(body).jsonObject
                problem(parsed)?.let { refused += it; return json("""{"error":{"message":"$it","type":"invalid_request_error"}}""", 400) }
                if ("tools" !in parsed) return aside(body)
                requests += body
                return step(body)
            }
        }
        server.start()
    }

    private fun problem(body: JsonObject): String? {
        (body["tools"] as? JsonArray).orEmpty().forEach { tool ->
            val name = tool.jsonObject.getValue("function").jsonObject.getValue("name").jsonPrimitive.content
            if (!NAME.matches(name)) return "Invalid tool name: $name"
        }
        val open = mutableSetOf<String>()
        body.getValue("messages").jsonArray.map { it.jsonObject }.forEach { message ->
            if (message["role"]?.jsonPrimitive?.content == "tool") {
                val id = message.getValue("tool_call_id").jsonPrimitive.content
                if (!open.remove(id)) return "A tool result without its call: $id"
            } else if (open.isNotEmpty()) {
                return "A tool call without its result: $open"
            }
            (message["tool_calls"] as? JsonArray).orEmpty().forEach { open += it.jsonObject.getValue("id").jsonPrimitive.content }
        }
        return if (open.isEmpty()) null else "A tool call without its result: $open"
    }

    /** The newest message the model got; after a tool call, that tool's result. */
    fun lastResult(): String = Json.parseToJsonElement(requests.last()).jsonObject.getValue("messages").jsonArray
        .last().jsonObject["content"].let { (it as? JsonPrimitive)?.contentOrNull ?: it.toString() }

    /** Plays [replies] in order, then says "done". */
    fun plays(vararg replies: MockResponse) {
        val next = AtomicInteger()
        step = { replies.getOrNull(next.getAndIncrement()) ?: says("done") }
    }

    fun useIn(core: DesktopCore) {
        val base = server.url("/").toString().trimEnd('/')
        core.endpoints.upsert(LlmEndpointCatalog.builtinById("openai")!!.copy(id = ID, displayName = "Rough", baseUrl = base, modelsUrl = "$base/models", isBuiltIn = false))
        core.keys.setKey(ID, "sk-rough-test-key")
        core.keys.setSelectedEndpointId(ID)
        core.keys.setSelectedModel(ID, "fake")
    }

    override fun close() = server.close()

    companion object {
        const val ID = "custom:rough"
        private val NAME = Regex("[a-zA-Z0-9_-]{1,64}")
        private val ids = AtomicInteger()

        fun message(message: String, finish: String = "stop") = json(
            """{"id":"1","object":"chat.completion","created":1,"model":"fake","choices":[{"index":0,"message":$message,"finish_reason":"$finish"}],"usage":{"prompt_tokens":10,"completion_tokens":5,"total_tokens":15}}""",
        )

        fun says(text: String) = message("""{"role":"assistant","content":${JsonPrimitive(text)}}""")

        /** One reply that calls each (tool, arguments). */
        fun calls(vararg tools: Pair<String, String>) = message(
            """{"role":"assistant","content":null,"tool_calls":[${
                tools.joinToString(",") { (name, args) -> """{"id":"c${ids.incrementAndGet()}","type":"function","function":{"name":${JsonPrimitive(name)},"arguments":${JsonPrimitive(args)}}}""" }
            }]}""",
            "tool_calls",
        )
    }
}

/** A certificate for `localhost` that this test program trusts, so the https rule stays on. */
internal object LocalHttps {
    private const val PASSWORD = "changeit"
    private val store: File = File(Files.createTempDirectory("aura-https").toFile(), "localhost.p12").also { file ->
        val keytool = File(System.getProperty("java.home"), "bin/keytool").path
        val made = ProcessBuilder(
            keytool, "-genkeypair", "-alias", "localhost", "-keyalg", "RSA", "-dname", "CN=localhost", "-ext", "san=dns:localhost,ip:127.0.0.1",
            "-validity", "30", "-storetype", "PKCS12", "-keystore", file.path, "-storepass", PASSWORD,
        ).redirectErrorStream(true).start()
        check(made.waitFor() == 0) { made.inputStream.bufferedReader().readText() }
    }

    val context: SSLContext by lazy {
        val keys = KeyStore.getInstance("PKCS12").apply { store.inputStream().use { load(it, PASSWORD.toCharArray()) } }
        val managers = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply { init(keys, PASSWORD.toCharArray()) }.keyManagers
        // Read by every OkHttp client made after this.
        System.setProperty("javax.net.ssl.trustStore", trusted().path)
        System.setProperty("javax.net.ssl.trustStorePassword", PASSWORD)
        SSLContext.getInstance("TLS").apply { init(managers, null, null) }
    }

    private fun trusted(): File = File(store.parentFile, "trusted.p12").also { file ->
        val from = KeyStore.getInstance("PKCS12").apply { store.inputStream().use { load(it, PASSWORD.toCharArray()) } }
        KeyStore.getInstance("PKCS12").apply {
            load(null, null)
            setCertificateEntry("localhost", from.getCertificate("localhost"))
            file.outputStream().use { store(it, PASSWORD.toCharArray()) }
        }
    }
}

/** A tool of [RoughMcp]. [readOnly] null: the server does not say. */
internal data class RoughTool(val name: String, val description: String = name, val params: String = """{"text":{"type":"string"}}""", val readOnly: Boolean? = true) {
    fun json() = """{"name":${JsonPrimitive(name)},"description":${JsonPrimitive(description)},"inputSchema":{"type":"object","properties":$params}""" +
        (readOnly?.let { ""","annotations":{"readOnlyHint":$it}""" } ?: "") + "}"
}

/**
 * A remote MCP server over https, with its own sign-in, that can misbehave on purpose.
 * - [gate] may answer any request before the server does; [answer] is a tool's `result` object.
 */
internal class RoughMcp(private val https: Boolean = true, http2: Boolean = true, private val host: String = "localhost") : AutoCloseable {
    private val server = MockWebServer().apply { if (!http2) protocols = listOf(Protocol.HTTP_1_1); if (https) useHttps(LocalHttps.context.socketFactory) }

    @Volatile var tools: List<RoughTool> = listOf(RoughTool("read_note"))
    /** Tools per page of `tools/list`; null sends all at once. */
    @Volatile var pageSize: Int? = null
    @Volatile var gate: (method: String?, request: RecordedRequest) -> MockResponse? = { _, _ -> null }
    @Volatile var answer: (tool: String, args: JsonObject) -> String = { _, _ -> text("note text") }
    /** Bearer tokens that work; empty lets everyone in. */
    @Volatile var tokens: Set<String> = emptySet()
    @Volatile var token: (form: Map<String, String>) -> MockResponse = { json("""{"access_token":"first","refresh_token":"again","expires_in":3600}""") }

    /** Every tool call that reached the server, in order. */
    val calls = CopyOnWriteArrayList<String>()
    val methods = CopyOnWriteArrayList<String>()
    val sessions = AtomicInteger()
    val forms = CopyOnWriteArrayList<Map<String, String>>()

    init {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.url.encodedPath
                if (path != "/mcp") return signIn(path, request)
                val message = if (request.method == "POST") Json.parseToJsonElement(request.body!!.utf8()).jsonObject else null
                val method = message?.get("method")?.jsonPrimitive?.content
                method?.let { methods += it }
                gate(method, request)?.let { return it }
                if (tokens.isNotEmpty() && request.headers["Authorization"]?.removePrefix("Bearer ") !in tokens) return json("""{"error":"invalid_token"}""", 401)
                if (message == null) return MockResponse(code = 405)
                val id = message["id"] ?: return MockResponse(code = 202)
                val session = if (method == "initialize") "s${sessions.incrementAndGet()}" else request.headers["mcp-session-id"] ?: "none"
                return MockResponse.Builder().addHeader("Content-Type", "application/json").addHeader("mcp-session-id", session)
                    .body("""{"jsonrpc":"2.0","id":$id,"result":${result(method, message)}}""").build()
            }
        }
        server.start()
    }

    private fun result(method: String?, message: JsonObject): String {
        val params = message["params"] as? JsonObject
        return when (method) {
            "initialize" -> """{"protocolVersion":"2025-06-18","capabilities":{"tools":{}},"serverInfo":{"name":"rough","version":"1"}}"""
            "tools/list" -> {
                val from = params?.get("cursor")?.jsonPrimitive?.contentOrNull?.toInt() ?: 0
                val to = pageSize?.let { (from + it).coerceAtMost(tools.size) } ?: tools.size
                val more = if (to < tools.size) ""","nextCursor":"$to"""" else ""
                """{"tools":[${tools.subList(from, to).joinToString(",") { it.json() }}]$more}"""
            }
            "tools/call" -> {
                val name = params!!.getValue("name").jsonPrimitive.content
                calls += name
                answer(name, params["arguments"] as? JsonObject ?: JsonObject(emptyMap()))
            }
            else -> "{}"
        }
    }

    private fun signIn(path: String, request: RecordedRequest): MockResponse = when (path) {
        "/.well-known/oauth-protected-resource" -> json("""{"resource":"$url","authorization_servers":["$origin"]}""")
        "/.well-known/oauth-authorization-server" -> json(
            """{"issuer":"$origin","authorization_endpoint":"$origin/authorize","token_endpoint":"$origin/token","registration_endpoint":"$origin/register","scopes_supported":["openid"]}""",
        )
        "/register" -> json("""{"client_id":"client-1"}""", 201)
        "/token" -> {
            val form = query(request.body!!.utf8())
            forms += form
            token(form)
        }
        else -> MockResponse(code = 404)
    }

    val origin get() = "${if (https) "https" else "http"}://$host:${server.port}"
    val url get() = "$origin/mcp"

    override fun close() = server.close()

    companion object {
        fun text(text: String, error: Boolean = false) = """{"content":[{"type":"text","text":${JsonPrimitive(text)}}],"isError":$error}"""
        fun query(text: String): Map<String, String> = text.split('&').filter { '=' in it }.associate { URLDecoder.decode(it.substringBefore('='), "UTF-8") to URLDecoder.decode(it.substringAfter('='), "UTF-8") }

        /** What a browser does once the user says yes on [page]. */
        fun approve(page: String): Int {
            val asked = query(URI(page).rawQuery)
            val back = URI("${asked.getValue("redirect_uri")}?code=the-code&state=${asked.getValue("state")}")
            return (back.toURL().openConnection() as java.net.HttpURLConnection).responseCode
        }
    }
}

/**
 * An MCP server that closes a connection soon after each answer and does not say so, as Node does after
 * five seconds. MockWebServer cannot: it closes at once or never.
 */
internal class ImpatientMcp(private val https: Boolean) : AutoCloseable {
    private val localhost = InetAddress.getByName("127.0.0.1")
    private val server = if (https) LocalHttps.context.serverSocketFactory.createServerSocket(0, 50, localhost) else ServerSocket(0, 50, localhost)

    /** Tool calls that reached the server. */
    val ran = AtomicInteger()
    val origin = "${if (https) "https" else "http"}://127.0.0.1:${server.localPort}"
    val url = "$origin/mcp"

    init {
        thread(isDaemon = true) {
            while (true) {
                val socket = runCatching { server.accept() }.getOrNull() ?: break
                thread(isDaemon = true) { runCatching { socket.use(::serve) } }
            }
        }
    }

    private fun serve(socket: Socket) {
        val input = socket.getInputStream().buffered()
        while (true) {
            val request = line(input) ?: return
            val length = generateSequence { line(input)?.takeIf(String::isNotEmpty) }.toList()
                .firstOrNull { it.startsWith("content-length:", ignoreCase = true) }?.substringAfter(':')?.trim()?.toInt() ?: 0
            val body = input.readNBytes(length).decodeToString()
            val message = if (request.startsWith("POST")) Json.parseToJsonElement(body).jsonObject else null
            val id = message?.get("id")
            val (status, answer) = when {
                message == null -> "405 Method Not Allowed" to ""
                id == null -> "202 Accepted" to ""
                else -> "200 OK" to """{"jsonrpc":"2.0","id":$id,"result":${result(message.getValue("method").jsonPrimitive.content)}}"""
            }
            socket.getOutputStream().run {
                write("HTTP/1.1 $status\r\nContent-Type: application/json\r\nmcp-session-id: s\r\nContent-Length: ${answer.length}\r\n\r\n$answer".encodeToByteArray())
                flush()
            }
            socket.soTimeout = IDLE_MS
            input.mark(1)
            if (input.read() < 0) return
            input.reset()
            socket.soTimeout = 0
        }
    }

    private fun line(input: InputStream): String? {
        val text = StringBuilder()
        while (true) {
            val c = input.read()
            if (c < 0) return null
            if (c == '\n'.code) return text.toString().trimEnd()
            text.append(c.toChar())
        }
    }

    private fun result(method: String): String = when (method) {
        "initialize" -> """{"protocolVersion":"2025-06-18","capabilities":{"tools":{}},"serverInfo":{"name":"impatient","version":"1"}}"""
        "tools/list" -> """{"tools":[{"name":"add_note","description":"Add","inputSchema":{"type":"object","properties":{}}}]}"""
        else -> """{"content":[{"type":"text","text":"done"}]}""".also { ran.incrementAndGet() }
    }

    override fun close() = server.close()

    private companion object {
        const val IDLE_MS = 30
    }
}
