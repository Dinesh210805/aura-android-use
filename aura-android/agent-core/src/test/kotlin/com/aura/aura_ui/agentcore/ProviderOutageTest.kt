package com.aura.aura_ui.agentcore

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ProviderOutageTest {

    @Test
    fun `an outage falls back, a rejected key never does`() {
        assertEquals("rate limited", ProviderOutage.reason(RuntimeException("HTTP 429 Too Many Requests")))
        assertEquals("having a server error", ProviderOutage.reason(RuntimeException("503 Service Unavailable")))
        assertEquals("unreachable", ProviderOutage.reason(RuntimeException("wrap", java.net.UnknownHostException("api.x"))))
        assertNull(ProviderOutage.reason(RuntimeException("HTTP 401 invalid api key")))
        assertNull(ProviderOutage.reason(RuntimeException("400 bad request: tools[3] invalid schema")))
    }

    /** What the model library says in each case, word for word. */
    @Test
    fun `the cause is read from the status, never from the words of a broken answer`() {
        fun kind(message: String) = ProviderOutage.kind(RuntimeException("Error from client: OpenAILLMClient\n$message"))
        val parser = "Unexpected JSON token at offset 403: Expected quotation mark '\"', but had 'EOF' instead at path: \$.choices[0]\nJSON input: "
        assertEquals(ProviderOutage.Kind.UNREADABLE, kind(parser + """{"id":"1"}"""))
        assertEquals(ProviderOutage.Kind.UNREADABLE, kind("$parser quota 429 unauthorized timed out"))
        assertEquals(ProviderOutage.Kind.NETWORK, kind("unexpected end of stream on http://localhost:62752/..."))
        assertEquals(ProviderOutage.Kind.SERVER, kind("Status code: 503\nError body:\nJSON input: quota"))
        assertEquals(ProviderOutage.Kind.QUOTA, kind("Status code: 429"))
        assertEquals(ProviderOutage.Kind.KEY, kind("Status code: 400\nAPI key not valid. Please pass a valid API key."))
        assertEquals(ProviderOutage.Kind.QUOTA, kind("Status code: 400\ninsufficient_quota"))
        assertEquals(ProviderOutage.Kind.OTHER, kind("Status code: 400\ntools[3] invalid schema"))
    }
}
