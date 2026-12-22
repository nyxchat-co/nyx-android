package com.nyx.nyxchat.data.wake

import com.nyx.nyxchat.constants.AppConstants
import java.nio.ByteBuffer

/**
 * One piece of the wake log: the entries of [day] from [firstIndex] on, each an 8-byte tag read as a
 * [Long]. The wire form is `u32be day, u32be first_index, u32be count, u32be 0`, then `count` tags,
 * the same for `GET /wake/v1/log` and for the frames of the stream.
 */
class WakeLogPage(val day: Long, val firstIndex: Long, val entries: LongArray) {
    val endIndex: Long get() = firstIndex + entries.size

    /** Whether this is the piece that was asked for: the server's header is not trusted to move the cursor anywhere else. */
    fun answers(day: Long, from: Long): Boolean = this.day == day && firstIndex == from

    companion object {
        /**
         * The index a reader asks the log from: [index] rounded down to a boundary every reader shares. An exact cursor would
         * be a number nearly no other phone sends, so the mediator could chain this phone's sessions and the mailboxes that
         * dial after them. [WakeHits] skips what lies before the stored cursor.
         */
        fun askFrom(index: Long): Long = index and FROM_ALIGN_MASK

        private const val FROM_ALIGN_MASK = 0xFFFL.inv()

        /** The page [bytes] hold, or null when they are not one: a short header, a reserved word that is not zero, or a count that does not fit. */
        fun parse(bytes: ByteArray): WakeLogPage? {
            if (bytes.size < AppConstants.Mailbox.LOG_HEADER_BYTES) return null
            val buffer = ByteBuffer.wrap(bytes)
            val day = buffer.getInt().toUInt().toLong()
            val first = buffer.getInt().toUInt().toLong()
            val count = buffer.getInt().toUInt().toLong()
            if (buffer.getInt() != 0) return null
            if (count > AppConstants.Mailbox.LOG_MAX_ENTRIES) return null
            if (bytes.size.toLong() != AppConstants.Mailbox.LOG_HEADER_BYTES + count * AppConstants.Mailbox.TAG_BYTES) return null
            return WakeLogPage(day, first, LongArray(count.toInt()) { buffer.getLong() })
        }
    }
}
