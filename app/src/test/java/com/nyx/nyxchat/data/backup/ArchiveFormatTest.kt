package com.nyx.nyxchat.data.backup

import com.nyx.nyxchat.domain.crypto.Argon2Params
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream

class ArchiveFormatTest {

    private fun header(mode: Int = ArchiveHeader.MODE_PASSPHRASE, params: Argon2Params = Argon2Params(65536, 3, 1)) = ArchiveHeader(1, mode, ByteArray(16) { 1 }, params, ByteArray(16) { 2 })

    @Test
    fun `should write the header as 86 bytes and read the same one back`() {
        val written = header()
        val bytes = written.toBytes()
        assertEquals(ArchiveHeader.SIZE, bytes.size)
        assertEquals(86, bytes.size)
        assertEquals("NYXARCH1", String(bytes, 0, 8, Charsets.US_ASCII))

        val (read, raw) = ArchiveHeader.read(ByteArrayInputStream(bytes + byteArrayOf(9, 9)))

        assertEquals(1, read.format)
        assertEquals(ArchiveHeader.MODE_PASSPHRASE, read.mode)
        assertEquals(Argon2Params(65536, 3, 1), read.argon2)
        assertArrayEquals(bytes, raw)
    }

    @Test
    fun `should refuse a header with the wrong magic or a short one`() {
        val bytes = header().toBytes()
        bytes[0] = 'X'.code.toByte()
        try {
            ArchiveHeader.read(ByteArrayInputStream(bytes))
            fail()
        } catch (_: ArchiveCorruptException) {
        }
        try {
            ArchiveHeader.read(ByteArrayInputStream(bytes.copyOf(20)))
            fail()
        } catch (_: ArchiveCorruptException) {
        }
    }

    @Test
    fun `should accept a key cost up to 128 MiB and refuse a record above the cap`() {
        ArchiveHeader.read(ByteArrayInputStream(header(params = Argon2Params(100 * 1024, 3, 1)).toBytes()))
        ArchiveHeader.read(ByteArrayInputStream(header(params = Argon2Params(128 * 1024, 3, 1)).toBytes()))
        assertEquals(128 * 1024, ArchiveHeader.MAX_MEMORY_KIB)
        try {
            ArchiveWriter(ByteArrayOutputStream()).writeRecord(RecordType.ROWS, ByteArray(4 * 1024 * 1024 + 1))
            fail()
        } catch (_: IllegalArgumentException) {
        }
    }

    @Test
    fun `should refuse a key cost under the floor of Navia's Argon2, 64 MiB and three passes, and accept the floor itself`() {
        assertEquals(64 * 1024, ArchiveHeader.MIN_MEMORY_KIB)
        assertEquals(3, ArchiveHeader.MIN_ITERATIONS)
        ArchiveHeader.read(ByteArrayInputStream(header(params = Argon2Params(64 * 1024, 3, 1)).toBytes()))

        for (params in listOf(Argon2Params(32 * 1024, 3, 1), Argon2Params(64 * 1024 - 1, 3, 1), Argon2Params(64 * 1024, 2, 1), Argon2Params(64 * 1024, 1, 1))) {
            try {
                ArchiveHeader.read(ByteArrayInputStream(header(params = params).toBytes()))
                fail("$params must be refused")
            } catch (_: ArchiveCorruptException) {
            }
        }
    }

    @Test
    fun `should refuse a newer format and a key cost beyond the caps`() {
        val newer = header().toBytes().also { it[8] = 2 }
        try {
            ArchiveHeader.read(ByteArrayInputStream(newer))
            fail()
        } catch (_: ArchiveTooNewException) {
        }
        val hostile = header(params = Argon2Params(ArchiveHeader.MAX_MEMORY_KIB + 1, 3, 1)).toBytes()
        try {
            ArchiveHeader.read(ByteArrayInputStream(hostile))
            fail()
        } catch (_: ArchiveCorruptException) {
        }
    }

    @Test
    fun `should round trip records and stream a media file, skipping a record of an unknown type`() {
        val out = ByteArrayOutputStream()
        val writer = ArchiveWriter(out)
        writer.writeRecord(RecordType.MANIFEST, "m".toByteArray())
        writer.writeRecord(0x42, ByteArray(10) { 1 })
        val media = ByteArray(200_000) { (it % 256).toByte() }
        writer.writeMedia("a.nyxb", media.size.toLong(), ByteArrayInputStream(media))
        writer.writeRecord(RecordType.PREFS, "p".toByteArray())
        writer.finish()

        val reader = ArchiveReader(ByteArrayInputStream(out.toByteArray()))
        val first = reader.next() as ArchiveReader.Record.Data
        assertEquals(RecordType.MANIFEST, first.type)
        val m = reader.next() as ArchiveReader.Record.Media
        assertEquals("a.nyxb", m.name)
        assertEquals(media.size.toLong(), m.size)
        assertArrayEquals(media, m.content.readBytes())
        assertEquals(RecordType.PREFS, (reader.next() as ArchiveReader.Record.Data).type)
        val end = reader.next() as ArchiveReader.Record.End
        assertEquals(4, end.declaredCount)
    }

    @Test
    fun `should skip the unread rest of a media record`() {
        val out = ByteArrayOutputStream()
        val writer = ArchiveWriter(out)
        writer.writeMedia("a.nyxb", 1000, ByteArrayInputStream(ByteArray(1000)))
        writer.writeRecord(RecordType.PREFS, "p".toByteArray())
        writer.finish()

        val reader = ArchiveReader(ByteArrayInputStream(out.toByteArray()))
        reader.next()
        assertEquals(RecordType.PREFS, (reader.next() as ArchiveReader.Record.Data).type)
    }

    @Test
    fun `should fail a stream that ends before its end record`() {
        val out = ByteArrayOutputStream()
        val writer = ArchiveWriter(out)
        writer.writeRecord(RecordType.MANIFEST, "m".toByteArray())
        writer.abort()

        val reader = ArchiveReader(ByteArrayInputStream(out.toByteArray()))
        reader.next()
        try {
            reader.next()
            fail()
        } catch (_: ArchiveCorruptException) {
        }
    }

    @Test
    fun `should fail a record cut short and bytes after the end`() {
        val out = ByteArrayOutputStream()
        val writer = ArchiveWriter(out)
        writer.writeRecord(RecordType.MANIFEST, ByteArray(50))
        writer.finish()
        val bytes = out.toByteArray()

        try {
            ArchiveReader(ByteArrayInputStream(bytes.copyOf(20))).next()
            fail()
        } catch (_: ArchiveCorruptException) {
        }
        val reader = ArchiveReader(ByteArrayInputStream(bytes + byteArrayOf(0)))
        reader.next()
        try {
            reader.next()
            fail()
        } catch (_: ArchiveCorruptException) {
        }
    }

    @Test
    fun `should fail a writer whose media file is shorter than its size`() {
        val writer = ArchiveWriter(ByteArrayOutputStream())
        assertThrows(java.io.IOException::class.java) {
            writer.writeMedia("a.nyxb", 100, ByteArrayInputStream(ByteArray(10)))
        }
    }

    @Test
    fun `should fail an end record whose count differs`() {
        val out = ByteArrayOutputStream()
        val writer = ArchiveWriter(out)
        writer.writeRecord(RecordType.MANIFEST, "m".toByteArray())
        writer.writeRecord(RecordType.PREFS, "p".toByteArray())
        writer.finish()
        val bytes = out.toByteArray()
        bytes[bytes.size - 1] = 9 // the count's last byte

        val reader = ArchiveReader(ByteArrayInputStream(bytes))
        reader.next()
        reader.next()
        try {
            reader.next()
            fail()
        } catch (_: ArchiveCorruptException) {
        }
    }
}
