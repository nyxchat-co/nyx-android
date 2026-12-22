package com.nyx.nyxchat.data.diag

import com.nyx.nyxchat.domain.auth.AuthenticationStateManager
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.mockito.kotlin.mock
import uniffi.navia_core.DiagCode
import uniffi.navia_core.DiagField
import uniffi.navia_core.DiagKey

class DiagStoreTest {

    @get:Rule
    val folder = TemporaryFolder()

    private val rows = mutableListOf<DiagEventEntity>()
    private var failWrites = 0
    private val dao = object : DiagEventDao {
        override suspend fun insert(rows: List<DiagEventEntity>) {
            if (failWrites > 0) {
                failWrites--
                error("the database is closed")
            }
            this@DiagStoreTest.rows += rows
        }

        override suspend fun lines(): List<String> = rows.map { it.line }
        override suspend fun count(): Int = rows.size
        override suspend fun sweep(cutoff: Long, keep: Int) = Unit
        override suspend fun clear() = rows.clear()
    }
    private val panics = mutableListOf<String>()
    private val codec = object : DiagCodec {
        override fun line(code: DiagCode, fields: List<DiagField>, n: Int, epochSeconds: Long, sincePreviousMs: Long, run: Int): String? = if (fields.any { it.value.toInt() == REFUSED }) null else "${code.name}${fields.map { it.value }}"

        override fun crashLine(code: DiagCode, frames: List<String>, n: Int, epochSeconds: Long, run: Int, fields: List<DiagField>): String? = "${code.name}$frames"

        override fun seal(platform: Int, build: Int, os: Int, level: Int, lines: List<String>): SealedReport = error("not under test")

        override fun installPanicHook() = Unit

        override fun takePanics(): List<String> = panics.toList().also { panics.clear() }
    }
    private lateinit var store: DiagStore

    @Before
    fun build() {
        DiagLog.drain()
        store = DiagStore(
            dao = dagger.Lazy { dao },
            codec = codec,
            slot = CrashSlot(folder.root.resolve("crash")),
            exits = ExitReasons(mock(), folder.root.resolve("exits")),
            auth = mock<AuthenticationStateManager>(),
            scope = TestScope(),
        )
    }

    @Test
    fun `a flush stores the line navia wrote for each event and empties the ring`() = runTest {
        DiagLog.event(DiagCode.WS_CLOSE, DiagKey.CLOSE to 1006, DiagKey.BY to 0)
        DiagLog.event(DiagCode.WS_OPEN)

        store.flush()

        assertEquals(listOf("WS_CLOSE[1006, 0]", "WS_OPEN[]"), rows.map { it.line })
        store.flush()
        assertEquals(2, rows.size)
    }

    @Test
    fun `a line navia refuses is never stored and is counted in a dropped event`() = runTest {
        DiagLog.event(DiagCode.WS_CLOSE, DiagKey.CLOSE to REFUSED, DiagKey.BY to 0)
        DiagLog.event(DiagCode.WS_OPEN)

        store.flush()

        assertEquals(listOf("WS_OPEN[]", "DIAG_DROPPED[1]"), rows.map { it.line })
    }

    @Test
    fun `events the ring lost to its size are counted`() = runTest {
        repeat(1_503) { DiagLog.event(DiagCode.WS_OPEN) }

        store.flush()

        assertEquals("DIAG_DROPPED[3]", rows.last().line)
        assertEquals(1_501, rows.size)
    }

    @Test
    fun `a write that fails loses its batch, and the next flush says how many`() = runTest {
        DiagLog.event(DiagCode.WS_OPEN)
        DiagLog.event(DiagCode.WS_OPEN)
        failWrites = 1

        runCatching { store.flush() }
        DiagLog.event(DiagCode.NET_OFFLINE)
        store.flush()

        assertEquals(listOf("NET_OFFLINE[]", "DIAG_DROPPED[2]"), rows.map { it.line })
    }

    @Test
    fun `a panic navia recorded becomes a crash line with its frames`() = runTest {
        panics += "rust/navia-core/src/ffi/diag.rs:12"

        store.flush()

        assertEquals(listOf("NAVIA_PANIC[rust/navia-core/src/ffi/diag.rs:12]"), rows.map { it.line })
    }

    @Test
    fun `the stored lines come back oldest first after a flush of what waits`() = runTest {
        DiagLog.event(DiagCode.WS_OPEN)
        store.flush()
        DiagLog.event(DiagCode.NET_OFFLINE)

        assertEquals(listOf("WS_OPEN[]", "NET_OFFLINE[]"), store.lines())
    }

    private companion object {
        const val REFUSED = 999
    }
}
