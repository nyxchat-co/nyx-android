package com.nyx.nyxchat.data.backup

import java.io.DataOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

/** The record types of an archive body. */
internal object RecordType {
    const val MANIFEST = 0x01
    const val ROWS = 0x02
    const val NAVIA = 0x03
    const val PREFS = 0x04
    const val MEDIA = 0x05
    const val END = 0xFF
}

/**
 * Writes the records of an archive body onto [out], which is already the encrypting stream.
 *
 * A record is `u8 type | u32 len | payload`. Nothing is buffered beyond one record: a media file
 * streams through [writeMedia] byte for byte. [finish] ends the body with the END record that
 * carries the count of records before it, then closes [out], which writes the last AEAD segment.
 * A stream that never reaches [finish] is rejected by the reader, so an aborted write cannot pass
 * for a complete archive.
 */
internal class ArchiveWriter(out: OutputStream) {
    private val data = DataOutputStream(out)

    /** Records written so far, END not included. */
    var recordCount: Long = 0
        private set

    fun writeRecord(type: Int, payload: ByteArray) {
        require(type in 0..0xFF && type != RecordType.END) { "Bad record type" }
        require(payload.size.toLong() <= MAX_DATA_RECORD_BYTES) { "Record too large" }
        writeFrame(type, payload.size.toLong())
        data.write(payload)
        recordCount++
    }

    /**
     * Writes one media record: `u16 name length | name | u64 size | the file's bytes`.
     *
     * @throws IOException when [content] ends before [size] bytes, so a file that shrank under the
     *   export fails the archive instead of writing a record whose length lies
     */
    fun writeMedia(name: String, size: Long, content: InputStream) {
        val nameBytes = name.toByteArray(Charsets.UTF_8)
        require(nameBytes.size in 1..0xFFFF) { "Bad media name" }
        require(size >= 0 && fitsRecord(nameBytes.size, size)) { "Media too large for one record" }
        writeFrame(RecordType.MEDIA, MEDIA_FIXED_BYTES + nameBytes.size + size)
        data.writeShort(nameBytes.size)
        data.write(nameBytes)
        data.writeLong(size)
        val buffer = ByteArray(COPY_BUFFER_BYTES)
        var remaining = size
        try {
            while (remaining > 0) {
                val read = content.read(buffer, 0, minOf(buffer.size.toLong(), remaining).toInt())
                if (read < 0) throw IOException("Media file is shorter than its size")
                data.write(buffer, 0, read)
                remaining -= read
            }
        } finally {
            buffer.fill(0)
        }
        recordCount++
    }

    /** Writes END and closes the stream. */
    fun finish() {
        writeFrame(RecordType.END, 8)
        data.writeLong(recordCount)
        data.flush()
        data.close()
    }

    /** Closes without END, for a write that failed. */
    fun abort() {
        try {
            data.close()
        } catch (_: IOException) {
        }
    }

    private fun writeFrame(type: Int, length: Long) {
        data.writeByte(type)
        data.writeInt(length.toInt())
    }

    companion object {
        /** A non-media record is read whole, so this caps what a reader holds. */
        const val MAX_DATA_RECORD_BYTES = 4L * 1024 * 1024
        const val MEDIA_FIXED_BYTES = 2L + 8L
        const val COPY_BUFFER_BYTES = 64 * 1024
        private const val MAX_U32 = 0xFFFF_FFFFL

        /** Whether a media file of [size] bytes under a name of [nameBytes] bytes fits one record. */
        fun fitsRecord(nameBytes: Int, size: Long): Boolean = MEDIA_FIXED_BYTES + nameBytes + size <= MAX_U32
    }
}
