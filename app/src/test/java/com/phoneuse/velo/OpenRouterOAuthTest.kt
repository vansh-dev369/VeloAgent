package com.phoneuse.velo

import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class OpenRouterOAuthTest {
    @Test
    fun exchangeCode_sendsPkcePayload_andReturnsKey() = runTest {
        val server = MockWebServer()
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "application/json")
                .setBody("""{"key":"sk-or-test-12345"}""")
        )
        server.start()
        try {
            val url = server.url("/api/v1/auth/keys").toString()
            val key = OpenRouterOAuth.exchangeCode(
                http = OkHttpClient(),
                code = "abc-code",
                codeVerifier = "verifier-xyz",
                exchangeUrl = url,
            )
            assertEquals("sk-or-test-12345", key)
            val recorded = server.takeRequest()
            val body = recorded.body.readUtf8()
            assertTrue(body.contains("\"code\":\"abc-code\""))
            assertTrue(body.contains("\"code_verifier\":\"verifier-xyz\""))
            assertTrue(body.contains("\"code_challenge_method\":\"S256\""))
        } finally {
            server.shutdown()
        }
    }
}
