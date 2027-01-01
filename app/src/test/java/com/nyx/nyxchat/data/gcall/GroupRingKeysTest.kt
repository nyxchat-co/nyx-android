package com.nyx.nyxchat.data.gcall

import com.nyx.nyxchat.data.call.CallDevices
import com.nyx.nyxchat.data.local.database.dao.GroupMemberDao
import com.nyx.nyxchat.data.local.database.dao.GroupRingKeyDao
import com.nyx.nyxchat.data.navia.MediatorAuthAdvertiser
import com.nyx.nyxchat.data.ratchet.RatchetService
import com.nyx.nyxchat.data.ratchet.SessionReady
import com.nyx.nyxchat.data.tor.MediatorRouteStore
import com.nyx.nyxchat.domain.push.repository.PushRegistrationRepository
import com.nyx.nyxchat.domain.repository.ControlOutboxRepository
import com.nyx.nyxchat.domain.tor.model.PrivacyLevel
import com.nyx.nyxchat.domain.whistle.MailboxDids
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.doSuspendableAnswer
import org.mockito.kotlin.mock

/** When the ring keys of our groups are reconciled, advertised and taken back (`docs/protocols/group-calls.md`, "Ring wake"). */
@OptIn(ExperimentalCoroutinesApi::class)
class GroupRingKeysTest {

    private companion object {
        const val SETTLED = 1_001L
    }

    private val rosters = MutableStateFlow(listOf("g1 a"))
    private val owedAgain = MutableStateFlow(emptyList<String>())
    private val sessions = MutableSharedFlow<SessionReady>()
    private val level = MutableStateFlow(PrivacyLevel.STANDARD)

    /** Every reconcile, advertise and withdrawal, in order. */
    private val done = mutableListOf<String>()
    private var renews = true

    /** The groups each reconcile was told its pass is over. */
    private val among = mutableSetOf<List<String>>()

    /** A pass waits for this inside its write, which a cancel does not stop. */
    private var writing: CompletableDeferred<Unit>? = null

    /** [seat] is the DID this install speaks as where a group names a root of ours; [boxed] is the one of them on a mailbox. */
    private fun TestScope.started(push: Boolean = true, boxed: String = "did of boxed", seat: (String) -> String? = { it }) = GroupRingKeys(
        keys = {
            mock<GroupRingKeyDao> {
                on { observeRosters() } doReturn rosters
                on { observeOwedAgain() } doReturn owedAgain
                onBlocking { clearSent(any()) } doAnswer { if (it.getArgument<String>(0) == "known") 1 else 0 }
                onBlocking { withdraw() } doAnswer {
                    done += "withdraw"
                    1
                }
            }
        },
        members = {
            mock<GroupMemberDao> {
                onBlocking { getOurGroups() } doReturn listOf("g1", "boxed", "unfiled")
                onBlocking { getOurGroupDid(any()) } doAnswer { "did of ${it.getArgument<String>(0)}" }
                onBlocking { getAllOurGroupDids() } doReturn listOf("did of g1", "did of boxed", "did of unfiled")
            }
        },
        outbox = {
            mock<ControlOutboxRepository> {
                onBlocking { reconcileGroupRingKey(any(), any()) } doSuspendableAnswer {
                    val group = it.getArgument<String>(0)
                    among += it.getArgument<List<String>>(1)
                    withContext(NonCancellable) {
                        writing?.await()
                        done += "reconcile $group"
                    }
                    renews
                }
            }
        },
        advertiser = { mock<MediatorAuthAdvertiser> { on { advertiseLater(any()) } doAnswer { done += "advertise ${it.getArgument<String>(0)}" } } },
        ratchet = { mock<RatchetService> { on { sessionReady } doReturn sessions } },
        mailboxes = mock<MailboxDids> { onBlocking { isMailboxOrUnknown(any()) } doAnswer { it.getArgument<String>(0) == boxed } },
        devices = {
            object : CallDevices by CallDevices.None {
                override suspend fun ownDevice(ourRoot: String): String? = seat(ourRoot).takeUnless { ourRoot == "did of unfiled" }
            }
        },
        push = { mock<PushRegistrationRepository> { on { isAvailable } doReturn push } },
        route = mock<MediatorRouteStore> { on { level } doReturn this@GroupRingKeysTest.level },
        scope = backgroundScope,
    ).also {
        it.start()
        runCurrent()
    }

    private fun taken(): List<String> = done.toList().also { done.clear() }

    @Test
    fun `a session, a roster, a new session with a DID that holds the key and a new key of a member reconcile the groups off a mailbox, a changed key is advertised`() = runTest {
        val keys = started()
        advanceTimeBy(SETTLED)
        assertEquals(listOf("reconcile g1", "advertise did of g1"), taken())
        assertEquals("a raise goes to one of the groups the pass reconciles", setOf(listOf("g1")), among)

        renews = false
        rosters.value = listOf("g1 a", "g1 b")
        advanceTimeBy(500)
        rosters.value = listOf("g1 a", "g1 b", "g1 c")
        advanceTimeBy(SETTLED)
        assertEquals("a roster that changes twice settles into one pass", listOf("reconcile g1"), taken())

        sessions.emit(SessionReady("ours", "stranger"))
        sessions.emit(SessionReady("ours", "known"))
        runCurrent()
        assertEquals(listOf("reconcile g1"), taken())

        // What the call's room made is announced late, its sent mark cleared when it was made
        sessions.emit(SessionReady("ours", "stranger", wasHeld = true))
        runCurrent()
        assertEquals(listOf("reconcile g1"), taken())

        // A session made of what came over a link pair sends nothing of its own
        sessions.emit(SessionReady("ours", "stranger", quiet = true))
        runCurrent()
        assertEquals(emptyList<String>(), taken())

        owedAgain.value = listOf("g1 b")
        runCurrent()
        assertEquals("a member handed us a new key", listOf("reconcile g1"), taken())
        owedAgain.value = emptyList()
        runCurrent()
        assertEquals(emptyList<String>(), taken())

        keys.stop()
        rosters.value = emptyList()
        advanceTimeBy(SETTLED)
        assertEquals(emptyList<String>(), taken())
    }

    @Test
    fun `at Maximum the keys are taken back and advertised as gone, and the way down makes them again`() = runTest {
        level.value = PrivacyLevel.MAXIMUM
        started()
        advanceTimeBy(SETTLED)
        rosters.value = listOf("g1 a", "g1 b")
        advanceTimeBy(SETTLED)
        assertEquals(listOf("withdraw", "advertise did of g1"), taken())

        level.value = PrivacyLevel.TOR
        advanceTimeBy(SETTLED)
        assertEquals(listOf("reconcile g1", "advertise did of g1"), taken())
    }

    @Test
    fun `a level that goes up while a key is being written has it taken back once the write is done`() = runTest {
        val gate = CompletableDeferred<Unit>()
        writing = gate
        started()
        advanceTimeBy(SETTLED)

        level.value = PrivacyLevel.MAXIMUM
        runCurrent()
        assertEquals(emptyList<String>(), taken())

        gate.complete(Unit)
        runCurrent()
        assertEquals(listOf("reconcile g1", "withdraw"), taken().filterNot { it.startsWith("advertise") })
    }

    @Test
    fun `a linked device keeps keys under its own DIDs, and asks of them what the main one asks of the roots`() = runTest {
        started(boxed = "own did of boxed", seat = { "own $it" })
        advanceTimeBy(SETTLED)
        assertEquals("none for a mailbox of its own, nor where it has no DID yet", listOf("reconcile g1", "advertise own did of g1"), taken())

        level.value = PrivacyLevel.MAXIMUM
        runCurrent()
        assertEquals(listOf("withdraw", "advertise own did of g1"), taken())
    }

    @Test
    fun `a platform no push can wake makes no key`() = runTest {
        started(push = false)
        advanceTimeBy(SETTLED)
        assertEquals(emptyList<String>(), taken())
    }
}
