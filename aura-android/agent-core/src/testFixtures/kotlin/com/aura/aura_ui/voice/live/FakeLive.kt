package com.aura.aura_ui.voice.live

import java.util.Base64
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener

/** A local server that plays Google's part in a call. Each [line] is the next connection it will take. */
class FakeLive : AutoCloseable {
    val server = MockWebServer().also { it.start() }
    val url: String get() = server.url("/live").toString()

    /** With [ready] false the setup gets no answer. */
    fun line(ready: Boolean = true) = Line(ready).also { server.enqueue(MockResponse.Builder().webSocketUpgrade(it).build()) }

    override fun close() = server.close()

    class Line(private val ready: Boolean) : WebSocketListener() {
        val sent = LinkedBlockingQueue<String>()
        lateinit var socket: WebSocket

        override fun onOpen(webSocket: WebSocket, response: Response) { socket = webSocket }
        override fun onMessage(webSocket: WebSocket, text: String) {
            sent += text
            if ("\"setup\"" in text && ready) webSocket.send("""{"setupComplete":{}}""")
        }
        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) { webSocket.close(1000, null) }

        /** The next message with [part] in it, dropping those before it. */
        fun waitFor(part: String): String {
            val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(20)
            while (System.nanoTime() < end) sent.poll(50, TimeUnit.MILLISECONDS)?.let { if (part in it) return it }
            throw AssertionError("nothing sent with $part")
        }

        fun heard(words: String) = socket.send("""{"serverContent":{"inputTranscription":{"text":"$words"}}}""")

        fun says(words: String, ends: Boolean = true) {
            socket.send("""{"serverContent":{"modelTurn":{"parts":[{"inlineData":{"data":"${Base64.getEncoder().encodeToString(ByteArray(4))}"}}]},"outputTranscription":{"text":"$words"}}}""")
            if (ends) socket.send("""{"serverContent":{"turnComplete":true}}""")
        }

        fun calls(tool: String, vararg args: Pair<String, String>) =
            socket.send("""{"toolCall":{"functionCalls":[{"id":"c1","name":"$tool","args":{${args.joinToString { "\"${it.first}\":\"${it.second}\"" }}}}]}}""")
    }
}

/** A microphone and speaker that only remember. */
class FakeCallAudio : CallAudio {
    @Volatile var mic: ((ByteArray) -> Unit)? = null
    @Volatile var closed = false
    val played = CopyOnWriteArrayList<ByteArray>()
    override fun openMic(onAudio: (ByteArray) -> Unit): Boolean { mic = onAudio; return true }
    override fun closeMic() { mic = null }
    override fun play(pcm: ByteArray) { played += pcm }
    override fun drain() = Unit
    override fun cut() = Unit
    override fun close() { closed = true }
}
