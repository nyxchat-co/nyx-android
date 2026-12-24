package com.nyx.nyxchat.data.wake

import java.util.Base64

/**
 * One mailbox as the closed app knows it: the [id] of its wake key (the first 8 bytes of
 * `HMAC-SHA256(key, "nyx-wake-slot/1")`, base64url without padding) and until when it is muted, in
 * epoch milliseconds. It holds no key, no kind, no DID and no conversation id: the app that has the
 * database maps an id back to its mailbox.
 */
data class WakeSlot(val id: String, val muteUntilMs: Long = 0L) {
    companion object {
        /** The id of the wake [key], base64url without padding. */
        fun id(key: String): String = WakeTags.slotId(Base64.getUrlDecoder().decode(key))
    }
}

/** A wake key as the open app hands it to the store: the key itself and until when its mailbox is muted. */
data class WakeKey(val key: String, val muteUntilMs: Long = 0L)

/** The first log position not read yet: entry [index] of [day]. */
data class WakeCursor(val day: Long, val index: Long)

/** The tags of every slot for one day, [bytes] long `slots × 48 × 8`, in slot order. */
class DayTags(val bytes: ByteArray) {
    override fun equals(other: Any?): Boolean = other is DayTags && bytes.contentEquals(other.bytes)

    override fun hashCode(): Int = bytes.contentHashCode()
}

/**
 * What a closed app may read before the PIN (`docs/protocols/mailboxes.md`, "The wake log"): the
 * slots, the tags they give for the days from the cursor to a week ahead, the log cursor and the
 * slots that hit and are not yet dialled. No key and no kind: an image of the phone gives arrival
 * times for the window and the mailbox count rounded up, nothing that opens a mailbox.
 */
data class WakeState(
    val slots: List<WakeSlot> = emptyList(),
    val days: Map<Long, DayTags> = emptyMap(),
    val cursor: WakeCursor? = null,
    val pending: Set<String> = emptySet(),
    /** When the daily main connection is due, epoch millis; 0 before the first was drawn. Drawn whether or not anything waits for it. */
    val mainDialAt: Long = 0L,
) {
    /** [toString] holds counts only. */
    override fun toString(): String = "WakeState(slots=${slots.size}, days=${days.size}, pending=${pending.size})"
}
