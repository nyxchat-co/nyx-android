package com.nyx.nyxchat.data.network.interceptor

import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okio.Buffer
import okio.BufferedSink
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File

/**
 * [LoggingInterceptor] is for debug builds and never touches a binary body: an image or a blob goes
 * through byte for byte, and a text response is peeked so the caller reads the original.
 */
class LoggingInterceptorTest {

    private lateinit var server: MockWebServer
    private val client = OkHttpClient.Builder().addInterceptor(LoggingInterceptor()).build()

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
    }

    @After
    fun tearDown() {
        server.close()
    }

    @Test
    fun `should treat text, json, xml and form types as text and nothing else`() {
        listOf("text/plain", "text/html; charset=utf-8", "application/json", "application/problem+json", "application/xml", "application/atom+xml", "application/x-www-form-urlencoded").forEach {
            assertTrue(it, LoggingInterceptor.isTextual(it.toMediaType()))
        }
        listOf("image/png", "image/jpeg", "application/octet-stream", "application/pdf", "video/mp4", "audio/ogg").forEach {
            assertFalse(it, LoggingInterceptor.isTextual(it.toMediaType()))
        }
        assertFalse(LoggingInterceptor.isTextual(null))
    }

    @Test
    fun `should hand back a binary response body byte for byte`() {
        val bytes = ByteArray(4_096) { (it * 31).toByte() }
        server.enqueue(MockResponse.Builder().code(200).addHeader("Content-Type", "image/png").body(Buffer().write(bytes)).build())

        val read = client.newCall(Request.Builder().url(server.url("/logo")).build()).execute().use { it.body.bytes() }

        assertArrayEquals(bytes, read)
    }

    @Test
    fun `should hand back a text response body whole after logging it`() {
        server.enqueue(MockResponse.Builder().code(200).addHeader("Content-Type", "application/json").body("""{"ok":true}""").build())

        val read = client.newCall(Request.Builder().url(server.url("/x")).build()).execute().use { it.body.string() }

        assertEquals("""{"ok":true}""", read)
    }

    @Test
    fun `should send a binary request body untouched, even one that can be written once`() {
        val bytes = ByteArray(1_024) { it.toByte() }
        var writes = 0
        val oneShot = object : RequestBody() {
            override fun contentType() = "application/octet-stream".toMediaType()

            override fun contentLength() = bytes.size.toLong()

            override fun isOneShot() = true

            override fun writeTo(sink: BufferedSink) {
                writes++
                sink.write(bytes)
            }
        }
        server.enqueue(MockResponse.Builder().code(200).build())

        client.newCall(Request.Builder().url(server.url("/put")).put(oneShot).build()).execute().close()

        assertEquals("a one-shot body is written once", 1, writes)
        assertArrayEquals(bytes, server.takeRequest().body?.toByteArray())
    }

    @Test
    fun `should send a text request body whole`() {
        server.enqueue(MockResponse.Builder().code(200).build())

        client.newCall(Request.Builder().url(server.url("/post")).post("hello".toRequestBody("text/plain".toMediaType())).build()).execute().close()

        assertEquals("hello", server.takeRequest().body?.utf8())
    }

    @Test
    fun `should be installed by the shared client in debug builds only`() {
        val source = File("src/jvmShared/kotlin/com/nyx/nyxchat/data/network/ClearnetClient.kt").readText()

        assertTrue(source.contains("if (debug) builder.addInterceptor(LoggingInterceptor())"))
        assertEquals("one place installs it", 1, Regex("LoggingInterceptor\\(\\)").findAll(source).count())
    }
}
