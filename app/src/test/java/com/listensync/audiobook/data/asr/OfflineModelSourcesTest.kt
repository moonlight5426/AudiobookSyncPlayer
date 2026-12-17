package com.listensync.audiobook.data.asr

import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class OfflineModelSourcesTest {
    @get:Rule val temporary = TemporaryFolder()
    private val server = MockWebServer()
    private val client = OkHttpClient.Builder().readTimeout(2, TimeUnit.SECONDS).build()
    private val dir by lazy { temporary.newFolder() }
    private val data = archive("tokens.txt" to testTokens, "model.int8.onnx" to onnx())

    @After fun close() = server.shutdown()

    private fun endpoint(name: String, direct: Boolean = false, official: Boolean = false) =
        ModelEndpoint(name, server.url("/$name").toString(), direct, official)

    private fun body(bytes: ByteArray) = MockResponse().setBody(Buffer().write(bytes))

    private fun download(vararg sources: ModelEndpoint) = runBlocking {
        downloadModel(client, dir, sources.toList()) {}
    }

    @Test fun automaticOrderAndManualIsolation() {
        val automatic = endpoints(ModelMirror.AUTO)
        assertEquals(listOf("HF-Mirror", "GitHub 官方"), automatic.map { it.label })
        assertEquals(listOf(true, false), automatic.map { it.direct })
        assertEquals(endpoints(ModelMirror.HF) + endpoints(ModelMirror.GITHUB), automatic)
        for (choice in ModelMirror.entries.drop(1)) assertEquals(choice.label, endpoints(choice).single().label)
    }

    @Test fun invalidHfDigestRetriesOfficialArchive() {
        val sources = endpoints(ModelMirror.AUTO)
        server.enqueue(body(testTokens))
        server.enqueue(body(data))
        download(
            sources.first().copy(url = server.url("/hf").toString()),
            sources.last().copy(url = server.url("/github").toString(), official = false),
        )
        assertEquals("/hf/tokens.txt", server.takeRequest().path)
        assertEquals("/github", server.takeRequest().path)
        assertEquals(OfflineModelKind.SENSE_VOICE, OfflineModelFiles.validate(dir).kind)
    }

    @Test fun checksCustomUrlCredentialsAndProtocol() {
        assertNotNull(modelUrl(server.url("/file.tar.bz2?key=abc").toString()))
        assertNotNull(modelUrl("https://example.com/a.tar.bz2"))
        for (url in listOf("file:///tmp/model", "ftp://example.org", "https://", "https://a:b@example.org", "http://x@host")) {
            assertNull(modelUrl(url))
        }
    }

    @Test fun httpFailureFallsBackAndStopsAfterSuccess() {
        server.enqueue(MockResponse().setResponseCode(503))
        server.enqueue(body(data))
        download(endpoint("one"), endpoint("two"), endpoint("three"))
        assertEquals(2, server.requestCount)
        assertEquals(OfflineModelKind.SENSE_VOICE, OfflineModelFiles.validate(dir).kind)
    }

    @Test fun wrongArchiveLengthAndWrongTokenDigestFallBack() {
        server.enqueue(body(data))
        server.enqueue(body(testTokens))
        server.enqueue(body(data))
        download(endpoint("one", official = true), endpoint("hf", true, true), endpoint("last"))
        assertEquals("/one", server.takeRequest().path)
        assertEquals("/hf/tokens.txt", server.takeRequest().path)
        assertEquals("/last", server.takeRequest().path)
        assertEquals(2, dir.list()!!.size)
    }

    @Test fun directFilesSupportChunkedResponses() {
        server.enqueue(MockResponse().setChunkedBody(Buffer().write(testTokens), 2))
        server.enqueue(body(onnx()))
        download(endpoint("hf", true), endpoint("github"))
        assertEquals(2, server.requestCount)
        assertEquals("/hf/tokens.txt", server.takeRequest().path)
        assertEquals("/hf/model.int8.onnx", server.takeRequest().path)
        assertEquals(OfflineModelKind.SENSE_VOICE, OfflineModelFiles.validate(dir).kind)
    }

    @Test fun directSecondFileFailureCleansUpBeforeFallback() {
        server.enqueue(body(testTokens))
        server.enqueue(MockResponse().setResponseCode(404))
        server.enqueue(body(data))
        download(endpoint("hf", true), endpoint("last"))
        assertEquals(3, server.requestCount)
        assertEquals(2, dir.list()!!.size)
    }

    @Test fun reportsEachFailureAndLocalAlternatives() {
        server.enqueue(MockResponse().setResponseCode(404))
        server.enqueue(body(byteArrayOf(1)))
        server.enqueue(MockResponse().setResponseCode(500))
        val failure = assertThrows(IOException::class.java) {
            download(endpoint("one"), endpoint("two"), endpoint("three"))
        }
        for (part in listOf("one：HTTP 404", "two：压缩包", "three：HTTP 500", "自定义直链", "本地压缩包")) {
            assertTrue(failure.message.orEmpty().contains(part))
        }
        assertTrue(dir.list()!!.isEmpty())
    }

    @Test fun timeoutFallsBackToNextMirror() {
        server.enqueue(body(data).setHeadersDelay(400, TimeUnit.MILLISECONDS))
        server.enqueue(body(data))
        val short = client.newBuilder().readTimeout(150, TimeUnit.MILLISECONDS).build()
        runBlocking { downloadModel(short, dir, listOf(endpoint("slow"), endpoint("next"))) {} }
        assertEquals(2, server.requestCount)
    }

    @Test fun truncatedDirectResponseFallsBack() {
        server.enqueue(body(testTokens).setHeader("Content-Length", testTokens.size + 1)
            .setSocketPolicy(okhttp3.mockwebserver.SocketPolicy.DISCONNECT_AT_END))
        server.enqueue(body(data))
        download(endpoint("hf", true), endpoint("last"))
        assertEquals(2, server.requestCount)
    }

    @Test fun cancellationDoesNotStartNextMirror() = runBlocking {
        server.enqueue(body(data).setHeadersDelay(1, TimeUnit.SECONDS))
        val job = launch { downloadModel(client, dir, listOf(endpoint("first"), endpoint("next"))) {} }
        yield()
        assertNotNull(server.takeRequest(2, TimeUnit.SECONDS))
        job.cancelAndJoin()
        assertEquals(1, server.requestCount)
    }
}
