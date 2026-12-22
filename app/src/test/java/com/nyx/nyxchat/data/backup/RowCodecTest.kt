package com.nyx.nyxchat.data.backup

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class RowCodecTest {
    private val bytes = ByteArray(100) { (it * 7 + 3).toByte() }
    private val padded = java.util.Base64.getEncoder().encodeToString(bytes)

    private fun decode(text: String): ByteArray {
        val payload = """{"t":"contacts","rows":[{"x":{"b":"$text"}}]}""".toByteArray()
        return RowCodec.decodeRecord(payload).rows.single()["x"] as ByteArray
    }

    @Test
    fun `should read padded, unpadded and whitespace-wrapped blobs`() {
        val accepted = mapOf(
            "padded" to padded,
            "unpadded" to padded.trimEnd('='),
            "wrapped every 76 characters" to padded.chunked(76).joinToString("\n"),
            "wrapped with carriage returns" to padded.chunked(76).joinToString("\r\n"),
            "with spaces and a tab" to padded.chunked(10).joinToString(" \t"),
        )
        for ((name, text) in accepted) assertArrayEquals(name, bytes, decode(text))
    }

    @Test
    fun `should refuse any other byte outside the alphabet, which the Android decoder skipped`() {
        for (text in listOf("*bad*", "a", padded.replace('+', '-').replace('/', '_').takeIf { '-' in it || '_' in it } ?: "-_-_")) {
            assertThrows(text, ArchiveCorruptException::class.java) { decode(text) }
        }
    }

    @Test
    fun `should write a blob in one unwrapped padded line`() {
        val written = RowCodec.encodeRow(mapOf("x" to bytes)).getJSONObject("x").getString("b")
        assertEquals(padded, written)
    }
}
