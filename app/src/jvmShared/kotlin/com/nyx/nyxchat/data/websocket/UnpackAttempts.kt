package com.nyx.nyxchat.data.websocket

import com.nyx.nyxchat.constants.AppConstants
import java.security.MessageDigest

/**
 * Counts, per frame, the deliveries that failed to unpack with a failure that may be transient,
 * so [WebSocketManager] can settle a frame that fails the same way on every delivery.
 *
 * The count is per frame, keyed on [MediatorEnvelope.Inbound.redeliveryKey], because the mediator
 * mints a new random `delivery_id` for every delivery of the same stored message, reclaims
 * included. A count keyed on the delivery id would start again at one on every delivery and stay
 * below any cap. The mediator still accepts an ACK for any delivery id it issued for that entry,
 * so the delivery that reaches the cap is ACKed by its own id.
 *
 * Only the SHA-256 digest of the key is kept: recognising a frame takes its digest, and the frame
 * text stays with the delivery that carried it. Logs built from this class carry counts only.
 *
 * An entry stays after its frame has been ACKed. When that ACK is lost, the mediator delivers the
 * frame again, its count is already at the cap, and that delivery is ACKed at once rather than
 * starting a fresh count.
 *
 * The map is bounded at [capacity] digests. When it is full, the entry recorded least recently
 * makes room, so a frame that keeps coming back keeps its count while frames that have stopped
 * failing age out. The mediator has at most ten deliveries in flight per consumer, so the bound
 * sits far above the frames that can be failing at one time; it keeps a long-lived process from
 * growing the map without end.
 *
 * The counterpart of the organisation gateway's `UnpackAttempts` (`settle_unpack_failure` in
 * `src/mediator/client.rs`): both count per frame digest and settle a stuck frame at the same
 * delivery. They keep a key-store failure out of the count in different ways. The gateway leaves
 * The messaging library's `IoError` uncounted by its error kind; the app, whose Navia 1.5.0 FFI
 * hands it a store failure and the frame-fault residual alike as
 * `DidCommException.DatabaseException`, probes the store and records only while it answers
 * ([FrameDecoder]'s `settleUnpackFailure`).
 *
 * Thread-safe. The main decode stage records from a single coroutine whose dispatcher may resume it on
 * another thread between frames; the lock covers plain map operations only and is released before
 * the caller suspends again.
 */
internal class UnpackAttempts(
    private val capacity: Int = AppConstants.WebSocket.UNPACK_ATTEMPTS_CAPACITY,
) {
    init {
        require(capacity > 0) { "capacity must be positive" }
    }

    private val lock = Any()

    /** Failure counts by hex SHA-256 of the redelivery key, least recently recorded first. */
    private val counts =
        object : LinkedHashMap<String, Int>(INITIAL_MAP_CAPACITY, LOAD_FACTOR, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Int>?): Boolean = this.size > capacity
        }

    /** How many frames are counted right now, for logs and tests. */
    val size: Int
        get() = synchronized(lock) { counts.size }

    /**
     * Records one transient unpack failure of the frame [redeliveryKey] identifies and returns the
     * number of failures recorded for that frame, this one included.
     */
    fun record(redeliveryKey: String): Int {
        val digest = sha256Hex(redeliveryKey)
        return synchronized(lock) {
            val failures = (counts[digest] ?: 0) + 1
            counts[digest] = failures
            failures
        }
    }

    private companion object {
        const val INITIAL_MAP_CAPACITY = 16
        const val LOAD_FACTOR = 0.75f
        val HEX_DIGITS = "0123456789abcdef".toCharArray()

        fun sha256Hex(text: String): String {
            val digest = MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8))
            val hex = CharArray(digest.size * 2)
            digest.forEachIndexed { index, byte ->
                val value = byte.toInt() and 0xff
                hex[index * 2] = HEX_DIGITS[value ushr 4]
                hex[index * 2 + 1] = HEX_DIGITS[value and 0x0f]
            }
            return String(hex)
        }
    }
}
