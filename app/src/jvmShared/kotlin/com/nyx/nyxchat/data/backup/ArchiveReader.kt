package com.nyx.nyxchat.data.backup

import java.io.DataInputStream
import java.io.EOFException
import java.io.IOException
import java.io.InputStream

/**
 * Reads the records of an archive body from [input], which is already the decrypting stream.
 *
 * Every structural problem, and a stream that ends before its END record, is an
 * [ArchiveCorruptException]. An [IOException] of the decrypting stream passes through as it is:
 * the caller knows whether the source or the cipher raised it. Records of an unknown type are
 * skipped, the reader rule that lets a newer writer add types a version-1 reader ignores.
 */
internal class ArchiveReader(input: InputStream) {
    private val data = DataInputStream(input)
    private var current: MediaStream? = null
    private var ended = false

    /** Records seen so far, unknown ones included, END not included. */
    var recordCount: Long = 0
        private set

    sealed interface Record {
        class Data(val type: Int, val payload: ByteArray) : Record

        /** A file's bytes: [content] is valid until the next [next] call, which skips what is left. */
        class Media(val name: String, val size: Long, val content: InputStream) : Record

        /** The end of the archive, with the record count its writer wrote. */
        class End(val declaredCount: Long) : Record
    }

    /** The next known record. After [Record.End] the stream must be at its end, or this throws. */
    fun next(): Record {
        check(!ended) { "Archive already ended" }
        current?.let { it.skipRest() }
        current = null
        while (true) {
            val type = try {
                data.readUnsignedByte()
            } catch (e: EOFException) {
                throw ArchiveCorruptException("Archive ends without its end record", e)
            }
            val length = try {
                data.readInt().toLong() and 0xFFFF_FFFFL
            } catch (e: EOFException) {
                throw ArchiveCorruptException("Record header is cut short", e)
            }
            when (type) {
                RecordType.MEDIA -> {
                    recordCount++
                    return readMediaHeader(length)
                }
                RecordType.END -> {
                    if (length != 8L) throw ArchiveCorruptException("Bad end record")
                    val declared = try {
                        data.readLong()
                    } catch (e: EOFException) {
                        throw ArchiveCorruptException("End record is cut short", e)
                    }
                    if (declared != recordCount) throw ArchiveCorruptException("Record count differs")
                    if (data.read() != -1) throw ArchiveCorruptException("Bytes after the end record")
                    ended = true
                    return Record.End(declared)
                }
                RecordType.MANIFEST, RecordType.ROWS, RecordType.NAVIA, RecordType.PREFS -> {
                    if (length > ArchiveWriter.MAX_DATA_RECORD_BYTES) throw ArchiveCorruptException("Record too large")
                    val payload = ByteArray(length.toInt())
                    try {
                        data.readFully(payload)
                    } catch (e: EOFException) {
                        throw ArchiveCorruptException("Record is cut short", e)
                    }
                    recordCount++
                    return Record.Data(type, payload)
                }
                else -> {
                    skipFully(length)
                    recordCount++
                }
            }
        }
    }

    private fun readMediaHeader(length: Long): Record.Media {
        if (length < ArchiveWriter.MEDIA_FIXED_BYTES + 1) throw ArchiveCorruptException("Bad media record")
        try {
            val nameLength = data.readUnsignedShort()
            if (nameLength == 0 || ArchiveWriter.MEDIA_FIXED_BYTES + nameLength > length) throw ArchiveCorruptException("Bad media name")
            val name = ByteArray(nameLength).also { data.readFully(it) }.toString(Charsets.UTF_8)
            val size = data.readLong()
            if (size < 0 || ArchiveWriter.MEDIA_FIXED_BYTES + nameLength + size != length) throw ArchiveCorruptException("Media size differs")
            return MediaStream(size).also { current = it }.let { Record.Media(name, size, it) }
        } catch (e: EOFException) {
            throw ArchiveCorruptException("Media record is cut short", e)
        }
    }

    private fun skipFully(count: Long) {
        var remaining = count
        val scratch = ByteArray(ArchiveWriter.COPY_BUFFER_BYTES)
        while (remaining > 0) {
            val read = data.read(scratch, 0, minOf(scratch.size.toLong(), remaining).toInt())
            if (read < 0) throw ArchiveCorruptException("Record is cut short")
            remaining -= read
        }
    }

    /** The bytes of one media record; a read past its end is EOF and a stream that ends early is corrupt. */
    private inner class MediaStream(private var remaining: Long) : InputStream() {
        override fun read(): Int {
            if (remaining <= 0) return -1
            val b = data.read()
            if (b < 0) throw ArchiveCorruptException("Media is cut short")
            remaining--
            return b
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (len == 0) return 0
            if (remaining <= 0) return -1
            val read = data.read(b, off, minOf(len.toLong(), remaining).toInt())
            if (read < 0) throw ArchiveCorruptException("Media is cut short")
            remaining -= read
            return read
        }

        fun skipRest() {
            if (remaining > 0) {
                skipFully(remaining)
                remaining = 0
            }
        }
    }
}
