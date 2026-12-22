package com.nyx.nyxchat.data.diag

import kotlinx.coroutines.channels.Channel
import uniffi.navia_core.DiagCode
import uniffi.navia_core.DiagField
import uniffi.navia_core.DiagKey
import java.security.SecureRandom

/** An event as the ring holds it, until [DiagStore] writes its line. */
internal class DiagEvent(
    val code: DiagCode,
    val fields: List<DiagField>,
    val n: Int,
    val epochSeconds: Long,
    val sincePreviousMs: Long,
)

/**
 * The diagnostic log's front door (`diagnostics-2026-12-12.md`, section 3). An event is a code from navia's
 * table and integers, so a name, an address or a message has no parameter to travel in. The ring
 * lives in memory and holds the last [CAPACITY] events; [DiagStore] writes them to the encrypted
 * database once the PIN has opened it. Nothing here touches a file, a key or the network, so a call is
 * safe in any process state and in a unit test.
 *
 * `diagLine` is called from `data/diag` alone (`DiagGuardTest`), and no logger feeds this object.
 */
object DiagLog {
    private const val CAPACITY = 1_500
    private const val BATCH = 50
    private const val MAX_VALUE = 65_535
    private const val MAX_BUCKET = 40
    private const val NANOS_PER_MS = 1_000_000L
    private const val MS_PER_S = 1_000L

    private val ring = ArrayDeque<DiagEvent>()
    private var next = 0
    private var overflowed = 0
    private var lastNanos = 0L

    /** The process run, so the lines of two runs are told apart. Navia numbers them from 0 at the seal. */
    internal val run: Int = SecureRandom().nextInt(MAX_VALUE + 1)

    /** Signals that [BATCH] events wait for a flush. */
    internal val filled = Channel<Unit>(Channel.CONFLATED)

    fun event(code: DiagCode, vararg fields: Pair<DiagKey, Int>) {
        val now = System.nanoTime()
        val full = synchronized(ring) {
            val since = if (lastNanos == 0L) 0L else (now - lastNanos) / NANOS_PER_MS
            lastNanos = now
            if (ring.size == CAPACITY) {
                ring.removeFirst()
                overflowed++
            }
            ring.addLast(DiagEvent(code, fields.map { (key, value) -> DiagField(key, value.coerceIn(0, MAX_VALUE).toUShort()) }, next++, System.currentTimeMillis() / MS_PER_S, since))
            ring.size % BATCH == 0
        }
        if (full) filled.trySend(Unit)
    }

    /** The log2 bucket of a size, count or duration, as the table's `bucket` fields want it: 0 for 0, 1 for 1, 2 for 2 to 3, and so on to 40. */
    fun bucket(value: Long): Int = (Long.SIZE_BITS - java.lang.Long.numberOfLeadingZeros(value.coerceAtLeast(0))).coerceAtMost(MAX_BUCKET)

    /** The events waiting, oldest first, and how many the ring lost to its size since the last call. */
    internal fun drain(): Pair<List<DiagEvent>, Int> = synchronized(ring) {
        val taken = ring.toList() to overflowed
        ring.clear()
        overflowed = 0
        taken
    }
}
