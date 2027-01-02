package com.aura.desktop

import com.aura.aura_ui.agent.mcpbridge.client.McpOAuthCoordinator
import com.aura.aura_ui.agent.mcpbridge.client.McpOAuthFlow
import com.aura.aura_ui.agentcore.McpOAuth
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import java.net.InetAddress
import java.net.InetSocketAddress
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Waits on this computer for the browser to come back from one sign-in.
 *
 * - Contract: listens on 127.0.0.1 only, on a free port, until [close]. [code] gives the first
 *   redirect that belongs to the sign-in in progress; one with another `state` is refused and does
 *   not end the wait, so a page that guesses the port cannot cancel or steal a sign-in.
 */
class SignInRedirect : AutoCloseable {
    private val result = CompletableDeferred<Result<McpOAuthCoordinator.AuthCode>>()
    private val server = HttpServer.create(InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0), 0)

    val uri: String = "http://127.0.0.1:${server.address.port}/callback"

    init {
        server.createContext("/callback", ::answer)
        server.start()
    }

    private fun answer(exchange: HttpExchange) {
        val done = McpOAuthCoordinator.completeRedirect(uri + "?" + exchange.requestURI.rawQuery.orEmpty())
        val belongs = done.exceptionOrNull() !is McpOAuthFlow.StateMismatch
        val page = when {
            done.isSuccess -> "Signed in. You can close this page and go back to AURA."
            belongs -> "The sign-in was not completed. Go back to AURA and try again."
            else -> "This page does not belong to a sign-in AURA started."
        }.toByteArray()
        exchange.responseHeaders.add("Content-Type", "text/plain; charset=utf-8")
        exchange.sendResponseHeaders(if (done.isSuccess) 200 else 400, page.size.toLong())
        exchange.responseBody.use { it.write(page) }
        if (belongs) result.complete(done)
    }

    /** The code, a failure, or null when nobody came back in [timeoutMs]. */
    suspend fun code(timeoutMs: Long = WAIT_MS): Result<McpOAuthCoordinator.AuthCode>? = withTimeoutOrNull(timeoutMs) { result.await() }

    override fun close() = server.stop(0)

    private companion object {
        const val WAIT_MS = 5 * 60_000L
    }
}

/**
 * Signs in to the MCP server at [url] in the browser and adds it as the connector called [name].
 * - Contract: returns null when it worked, else why not, in words for the user.
 */
suspend fun signIn(oauth: McpOAuth, name: String, url: String, openPage: (String) -> Unit): String? = SignInRedirect().use { redirect ->
    val page = oauth.start(name, url, redirect.uri).getOrElse { return@use oauth.status.value ?: it.message ?: "Could not start sign-in." }
    openPage(page)
    val code = redirect.code() ?: return@use "Nobody signed in within five minutes. Try again."
    oauth.finish(code)
    oauth.status.value
}
