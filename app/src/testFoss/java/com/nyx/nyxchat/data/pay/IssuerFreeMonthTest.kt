package com.nyx.nyxchat.data.pay

import com.nyx.nyxchat.data.attachments.transfer.InMemoryAutoDownloadPreferences
import com.nyx.nyxchat.data.local.database.entity.PayCodeEntity
import com.nyx.nyxchat.domain.pay.CodeSource
import com.nyx.nyxchat.domain.pay.CodeStore
import com.nyx.nyxchat.domain.pay.FamilySlots
import com.nyx.nyxchat.domain.pay.FreeMonthState
import com.nyx.nyxchat.domain.pay.IssueNow
import com.nyx.nyxchat.domain.pay.IssueResult
import com.nyx.nyxchat.domain.pay.MemoryState
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

@OptIn(ExperimentalCoroutinesApi::class)
class IssuerFreeMonthTest {
    private val code = "code-of-this-install"
    private val h = FamilySlots.hashHex(code)
    private val events = mutableListOf<String>()
    private val posts = mutableListOf<Pair<String, Long>>()
    private val replies = ArrayDeque<TrialReply>()
    private val rows = mutableListOf<Pair<String, String>>()
    private var issueCalls = 0
    private var issueAnswer = IssueResult.ISSUED
    private var clockNow = 1_000_000L
    private var refreshes = 0
    private val prefs = InMemoryAutoDownloadPreferences()
    private val state = MemoryState()

    private val transport = TrialTransport { h, nonce ->
        events += "post"
        posts += h to nonce
        replies.removeFirstOrNull() ?: TrialReply.Later
    }

    private val store = object : CodeStore {
        override suspend fun put(kind: String, code: String) {
            events += "put"
            rows += kind to code
        }

        override suspend fun drop(kind: String, code: String) {
            rows -= kind to code
        }

        override suspend fun has(kind: String) = rows.any { it.first == kind }
    }

    private fun TestScope.month(pause: suspend (Long) -> Unit = { awaitCancellation() }) = IssuerFreeMonth(
        transport = transport,
        state = state,
        prefs = prefs,
        codes = { store },
        issueNow = { IssueNow { issueCalls++.let { issueAnswer } } },
        refresh = { refreshes++ },
        scope = backgroundScope,
        newCode = CodeSource { code },
        clock = { clockNow },
        pause = pause,
        random = Random(7),
        solver = UnconfinedTestDispatcher(testScheduler),
        startBits = BITS,
    )

    private class Case(val name: String, val replies: List<TrialReply>, val state: FreeMonthState, val row: Boolean, val posts: Int, val later: Boolean)

    @Test
    fun `what the issuer answers decides what the install ends with`() = runTest {
        listOf(
            Case("kept", listOf(TrialReply.Started), FreeMonthState.NONE, row = true, posts = 1, later = false),
            Case("asks for more work, then keeps", listOf(TrialReply.MoreWork(BITS + 2), TrialReply.Started), FreeMonthState.NONE, row = true, posts = 2, later = false),
            Case("asks for more work than the app will do", listOf(TrialReply.MoreWork(29)), FreeMonthState.STARTING, row = false, posts = 1, later = true),
            Case("asks for no more than was done", listOf(TrialReply.MoreWork(BITS)), FreeMonthState.STARTING, row = false, posts = 1, later = true),
            Case("has no free month", listOf(TrialReply.Gone), FreeMonthState.NONE, row = false, posts = 1, later = false),
            Case("limited, or unreachable", listOf(TrialReply.Later), FreeMonthState.STARTING, row = false, posts = 1, later = true),
        ).forEach { case ->
            events.clear()
            posts.clear()
            rows.clear()
            prefs.values.clear()
            state.notBefores.clear()
            replies.clear()
            replies += case.replies
            val month = month()
            assertEquals(case.name, FreeMonthState.AVAILABLE, month.state())

            month.start()
            runCurrent()

            assertEquals(case.name, case.state, month.state())
            assertEquals(case.name, case.row, rows.contains(PayCodeEntity.TRIAL to code))
            assertEquals(case.name, case.posts, posts.size)
            assertEquals(case.name, case.later, state.notBefore(IssuerFreeMonth.NOT_BEFORE_KEY) != null)
        }
    }

    @Test
    fun `the row is stored only after the issuer kept the hash, and the engine is then asked to issue`() = runTest {
        replies += TrialReply.Started
        val month = month()

        month.start()
        runCurrent()

        assertEquals(listOf("post", "put"), events)
        assertEquals(1, issueCalls)
        assertEquals(h, posts.single().first)
        assertTrue(TrialWork.holds(TrialSearch(h).digest(posts.single().second), BITS))
        assertNull(prefs.getString(IssuerFreeMonth.KEY_CODE)?.takeIf { it.isNotEmpty() })
    }

    @Test
    fun `a request that did not get through is sent again with the same code and work, after ten to sixty minutes waited in steps of a minute at most`() = runTest {
        replies += TrialReply.Later
        replies += TrialReply.Started
        val waits = mutableListOf<Long>()
        val month = month(pause = {
            waits += it
            clockNow += it
        })

        month.start()
        runCurrent()

        assertEquals(2, posts.size)
        assertEquals(posts[0], posts[1])
        assertTrue(waits.all { it <= IssuerFreeMonth.STEP_MS })
        val total = waits.sum()
        assertTrue("$total", total >= IssuerFreeMonth.RETRY_MIN_MS && total <= IssuerFreeMonth.RETRY_MIN_MS + IssuerFreeMonth.RETRY_SPREAD_MS)
        assertTrue(rows.contains(PayCodeEntity.TRIAL to code))
    }

    @Test
    fun `a date set further off than the longest wait is pulled in, as after the clock was set back`() = runTest {
        replies += TrialReply.Started
        prefs.putString(IssuerFreeMonth.KEY_CODE, code)
        state.setNotBefore(IssuerFreeMonth.NOT_BEFORE_KEY, clockNow + 24L * 60 * 60 * 1000)
        val waits = mutableListOf<Long>()
        val month = month(pause = {
            waits += it
            clockNow += it
        })

        month.resume()
        runCurrent()

        assertTrue(waits.sum() <= IssuerFreeMonth.RETRY_MIN_MS + IssuerFreeMonth.RETRY_SPREAD_MS)
        assertEquals(1, posts.size)
    }

    @Test
    fun `a connection that finds the wait over does not wait for the sleeping job`() = runTest {
        replies += TrialReply.Later
        replies += TrialReply.Started
        val month = month()
        month.start()
        runCurrent()
        assertEquals(1, posts.size)

        month.resume()
        runCurrent()
        assertEquals("the wait is not over", 1, posts.size)

        clockNow += IssuerFreeMonth.RETRY_MIN_MS + IssuerFreeMonth.RETRY_SPREAD_MS
        month.resume()
        runCurrent()

        assertEquals(2, posts.size)
        assertTrue(rows.contains(PayCodeEntity.TRIAL to code))
    }

    @Test
    fun `an engine that could not issue leaves the row and the month started`() = runTest {
        replies += TrialReply.Started
        issueAnswer = IssueResult.UNKNOWN
        val month = month()

        month.start()
        runCurrent()

        assertEquals(1, issueCalls)
        assertEquals(listOf(PayCodeEntity.TRIAL to code), rows)
        assertEquals(FreeMonthState.NONE, month.state())
        assertEquals(1, posts.size)
    }

    @Test
    fun `a start left unfinished is taken up at the next connection, and a refusal keeps it from coming back`() = runTest {
        prefs.putString(IssuerFreeMonth.KEY_CODE, code)
        replies += TrialReply.Gone
        val month = month()
        assertEquals(FreeMonthState.STARTING, month.state())

        month.resume()
        runCurrent()
        month.start()
        month.resume()
        runCurrent()

        assertEquals(1, posts.size)
        assertEquals(FreeMonthState.NONE, month.state())
        assertEquals("", prefs.getString(IssuerFreeMonth.KEY_CODE))
        assertTrue(refreshes > 0)
    }

    @Test
    fun `a free month that was started before is never started again`() = runTest {
        rows += PayCodeEntity.TRIAL to "earlier"
        prefs.putString(IssuerFreeMonth.KEY_CODE, code)
        val month = month()

        month.resume()
        runCurrent()

        assertEquals(FreeMonthState.NONE, month.state())
        assertTrue(posts.isEmpty())
        assertEquals(listOf(PayCodeEntity.TRIAL to "earlier"), rows)
    }

    private companion object {
        const val BITS = 4
    }
}
