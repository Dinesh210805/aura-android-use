package com.aura.desktop

import com.aura.aura_ui.agent.mcpbridge.client.McpAuthConfig
import com.aura.aura_ui.agent.mcpbridge.client.McpOAuthCoordinator
import java.net.HttpURLConnection
import java.net.URI
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DesktopConnectorsTest {
    private val redirect = SignInRedirect()

    @After
    fun stop() {
        redirect.close()
        McpOAuthCoordinator.reset()
    }

    private fun begin(): String {
        val config = McpAuthConfig.OAuth("https://auth.example.com/authorize", "https://auth.example.com/token", "client", listOf("openid"))
        return McpOAuthCoordinator.begin("example", config, "https://mcp.example.com", redirect.uri).getOrThrow()
    }

    private fun visit(query: String): Int = (URI("${redirect.uri}?$query").toURL().openConnection() as HttpURLConnection).responseCode

    @Test
    fun `a sign-in with the wrong state is refused`() = runBlocking {
        val state = begin().substringAfter("state=").substringBefore('&')
        assertEquals(400, visit("code=stolen&state=forged"))
        assertNull("still waiting for the real one", redirect.code(timeoutMs = 50))
        assertEquals(200, visit("code=real&state=$state"))
        assertEquals("real", redirect.code()!!.getOrThrow().code)
    }

    @Test
    fun `a refused sign-in ends the wait`() = runBlocking {
        val state = begin().substringAfter("state=").substringBefore('&')
        visit("error=access_denied&state=$state")
        assertTrue(redirect.code()!!.isFailure)
    }

    @Test
    fun `the sign-in page sends the browser back to this computer`() {
        assertTrue("redirect_uri=http%3A%2F%2F127.0.0.1%3A" in begin())
    }
}
