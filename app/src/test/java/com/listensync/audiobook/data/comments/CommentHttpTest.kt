package com.listensync.audiobook.data.comments

import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class CommentHttpTest {
    @Test
    fun refusesRedirectWithoutForwardingCustomHeaders() {
        MockWebServer().use { original ->
            MockWebServer().use { redirected ->
                original.enqueue(MockResponse().setResponseCode(302).addHeader("Location", redirected.url("/comments")))
                val request = Request.Builder().url(original.url("/comments")).header("X-Source-Key", "test-value").build()
                val http = CommentHttp(OkHttpClient(), "ListenSync/0.4.0")
                val failure = assertThrows(CommentSourceException::class.java) { runBlocking { http.execute(request) } }
                assertEquals(CommentFailure.RESPONSE, failure.failure)
                assertEquals("test-value", original.takeRequest().getHeader("X-Source-Key"))
                assertEquals(0, redirected.requestCount)
            }
        }
    }

    @Test
    fun stopsOnRateLimitAndReadsRetryAfter() {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setResponseCode(429).addHeader("Retry-After", "30"))
            val request = Request.Builder().url(server.url("/comments")).build()
            val http = CommentHttp(OkHttpClient(), "ListenSync/0.4.0")
            val failure = assertThrows(CommentSourceException::class.java) { runBlocking { http.execute(request) } }
            assertEquals(CommentFailure.RESTRICTED, failure.failure)
            assertEquals(30000L, failure.retryAfterMs)
            assertEquals(1, server.requestCount)
            assertEquals("ListenSync/0.4.0", server.takeRequest().getHeader("User-Agent"))
        }
    }
}
