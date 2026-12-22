package com.nyx.nyxchat.data.diag

import com.nyx.nyxchat.di.ApplicationScope
import com.nyx.nyxchat.domain.auth.AuthenticationStateManager
import com.nyx.nyxchat.domain.diag.model.DIAG_RETENTION_DAYS
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import uniffi.navia_core.DiagCode
import uniffi.navia_core.DiagField
import uniffi.navia_core.DiagKey
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The diagnostic log in the encrypted database (`diagnostics-2026-12-12.md`, section 3). While a PIN has opened the
 * session, the ring of [DiagLog] is written to `diag_event` every [FLUSH_MS] or 50 events, the
 * crash the last run left is imported, and the table is swept to 7 days and [MAX_LINES] lines. Locked,
 * nothing is written and the ring keeps its last events.
 *
 * Every line is written by navia's `diag_line`, and one it refuses is counted in a `diag.dropped`
 * event, never stored. The DAO is behind `dagger.Lazy`: building this class builds no database, so a
 * push-woken process can hold it (`PrePinInjectionGraphTest`).
 */
@Singleton
class DiagStore @Inject constructor(
    private val dao: dagger.Lazy<DiagEventDao>,
    private val codec: DiagCodec,
    private val slot: CrashSlot,
    private val exits: ExitReasons,
    private val auth: AuthenticationStateManager,
    @ApplicationScope private val scope: CoroutineScope,
) {
    private val started = AtomicBoolean(false)
    private val writing = Mutex()
    private var lost = 0

    fun start() {
        if (!started.compareAndSet(false, true)) return
        scope.launch {
            try {
                codec.installPanicHook()
            } catch (e: LinkageError) {
                return@launch
            }
        }
        scope.launch {
            combine(auth.isAuthenticated, auth.isLocked) { authenticated, locked -> authenticated && !locked }
                .distinctUntilChanged()
                .collectLatest { open -> if (open) followSession() }
        }
    }

    private suspend fun followSession() {
        try {
            auth.waitUntilSessionOpen()
            importCrashes()
            while (true) {
                withTimeoutOrNull(FLUSH_MS) { DiagLog.filled.receive() }
                flush()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // The session closed under a write; the events of that batch are counted at the next flush
        }
    }

    private suspend fun importCrashes() {
        val records = listOfNotNull(slot.take()) + exits.unseen()
        val lines = records.mapNotNull { codec.crashLine(it.code, it.frames, 0, it.epochSeconds, 0, it.fields) }
        write(lines, records.size - lines.size)
    }

    /** Writes what the ring holds, with the panics navia recorded, and sweeps. */
    suspend fun flush() = writing.withLock {
        val (events, overflowed) = DiagLog.drain()
        val lines = events.mapNotNull { codec.line(it.code, it.fields, it.n, it.epochSeconds, it.sincePreviousMs, DiagLog.run) }
        val panics = codec.takePanics()
        val crashLines = if (panics.isEmpty()) emptyList() else listOfNotNull(codec.crashLine(DiagCode.NAVIA_PANIC, panics, 0, System.currentTimeMillis() / MS_PER_S, DiagLog.run))
        write(lines + crashLines, overflowed + events.size - lines.size)
    }

    private suspend fun write(lines: List<String>, dropped: Int) {
        val owed = lost + dropped
        val now = System.currentTimeMillis() / MS_PER_S
        val notice = if (owed > 0) codec.line(DiagCode.DIAG_DROPPED, listOf(DiagField(DiagKey.COUNT, owed.coerceAtMost(MAX_COUNT).toUShort())), 0, now, 0, DiagLog.run) else null
        val all = lines + listOfNotNull(notice)
        if (all.isEmpty()) return
        try {
            val table = dao.get()
            table.insert(all.map { DiagEventEntity(at = now / WINDOW_S * WINDOW_S, line = it) })
            table.sweep(now - RETENTION_S, MAX_LINES)
            lost = 0
        } catch (e: Exception) {
            lost = owed + lines.size
            throw e
        }
    }

    /** The stored lines, oldest first, after a flush. */
    suspend fun lines(): List<String> {
        flush()
        return dao.get().lines()
    }

    suspend fun clear() = dao.get().clear()

    private companion object {
        const val FLUSH_MS = 30_000L
        const val MAX_LINES = 1_500
        const val MAX_COUNT = 65_535
        const val RETENTION_S = DIAG_RETENTION_DAYS * 24 * 3_600L
        const val WINDOW_S = 600L
        const val MS_PER_S = 1_000L
    }
}
