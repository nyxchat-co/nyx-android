package com.nyx.nyxchat.data.attachments.export

import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.Instant
import java.time.ZoneOffset
import java.util.Locale

class ShareFileNameTest {

    private val now = Instant.parse("2026-12-16T19:58:00Z")

    private fun name(filename: String?, extension: String?) = ShareFileName.of(filename, extension, "Nyx photo", now, ZoneOffset.UTC, Locale.ROOT, "yyyy/MM/dd HH:mm")

    @Test
    fun `should name a copy by its sanitised file name, or by kind and share time without one`() {
        val cases = listOf(
            Triple("report.pdf", "pdf", "report.pdf"),
            Triple("report", "pdf", "report.pdf"),
            Triple(null, "jpg", "Nyx photo 2026-12-16 19.58.jpg"),
            Triple("   ", "jpg", "Nyx photo 2026-12-16 19.58.jpg"),
            Triple(null, null, "Nyx photo 2026-12-16 19.58"),
            Triple("../../etc/pa\u0000ss\nwd.txt", "txt", ".._.._etc_passwd.txt".trimStart('.')),
            Triple("a/b\\c:d.pdf", "pdf", "a_b_c_d.pdf"),
            Triple("x".repeat(300) + ".pdf", "pdf", "x".repeat(124) + ".pdf"),
        )
        cases.forEach { (filename, extension, expected) ->
            assertEquals("$filename", expected, name(filename, extension))
        }
    }
}
