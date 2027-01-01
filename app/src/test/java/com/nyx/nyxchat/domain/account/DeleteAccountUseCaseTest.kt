package com.nyx.nyxchat.domain.account

import com.nyx.nyxchat.domain.account.DeleteAccountUseCase.Outcome
import com.nyx.nyxchat.domain.devices.AccountDeleteNotice
import com.nyx.nyxchat.domain.devices.DeviceReceiveDids
import com.nyx.nyxchat.domain.invite.repository.InviteRepository
import com.nyx.nyxchat.domain.repository.MediatorRoutingRepository
import com.nyx.nyxchat.domain.transfer.RetireDeviceUseCase
import com.nyx.nyxchat.domain.whistle.MailboxDids
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.doSuspendableAnswer
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever

@OptIn(ExperimentalCoroutinesApi::class)
class DeleteAccountUseCaseTest {
    private val steps = mutableListOf<String>()
    private val pages = mutableListOf<Pair<List<String>, Boolean>>()
    private val invites: InviteRepository = mock()
    private val routing: MediatorRoutingRepository = mock()
    private val retire: RetireDeviceUseCase = mock()
    private val handOver: HandOverGroupsUseCase = mock()
    private val mailboxes = object : MailboxDids {
        var held: Set<String> = emptySet()
        override suspend fun isMailbox(did: String): Boolean = did in held
        override suspend fun withoutMailboxes(dids: List<String>): List<String> = dids.filter { it !in held }
        override suspend fun hasAny(): Boolean = held.isNotEmpty()
    }
    private val channel = object : AccountCloseChannel {
        var connects = true

        /** The answers to successive pages, true when nothing is left. */
        val answers = ArrayDeque<Boolean>()
        override suspend fun connect(): Boolean {
            steps += "connect"
            return connects
        }

        override suspend fun sendPage(dids: List<String>, last: Boolean): Boolean {
            steps += if (last) "last" else "page"
            pages += dids to last
            return answers.removeFirstOrNull() ?: true
        }

        override fun expectClose(expected: Boolean) {
            steps += "expect:$expected"
        }

        override fun stopAdvertising(stopped: Boolean) {
            steps += "stop:$stopped"
        }
    }

    private suspend fun stub(
        invite: List<String> = emptyList(),
        conversation: List<String> = emptyList(),
        agedOut: List<String> = emptyList(),
        expired: List<String> = emptyList(),
        ended: List<String> = emptyList(),
        planned: List<AdminGroup> = emptyList(),
    ) {
        whenever(invites.pendingInviteDidsStrict()).thenReturn(invite)
        whenever(invites.expiredInviteDidsStrict()).thenReturn(expired)
        whenever(routing.conversationReceiveDids()).thenReturn(conversation)
        whenever(routing.agedOutPendingDids()).thenReturn(agedOut)
        whenever(routing.endedGroupReceiveDids()).thenReturn(ended)
        whenever(handOver.plan()).thenReturn(planned)
        whenever(handOver.anyLeft(any())).thenReturn(false)
        whenever(retire.invoke(null)).doSuspendableAnswer { steps += "retire" }
        whenever(handOver.invoke(any())).doSuspendableAnswer { steps += "hand-over" }
    }

    private fun TestScope.useCase(
        devices: DeviceReceiveDids = DeviceReceiveDids.None,
        otherDevices: AccountDeleteNotice = AccountDeleteNotice.None,
    ) = DeleteAccountUseCase(
        invites,
        routing,
        mailboxes,
        channel,
        retire,
        handOver,
        CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler)),
        devices,
        otherDevices,
    )

    private fun dids(count: Int, prefix: String = "d") = List(count) { "$prefix$it" }

    @Test
    fun `sends pages of 64 and then the last page, and wipes the phone only after it`() = runTest {
        stub(conversation = dids(130))

        val outcome = useCase()()

        assertEquals(Outcome.Deleted, outcome)
        assertEquals(listOf(64, 64, 2), pages.map { it.first.size })
        assertEquals(listOf(false, false, true), pages.map { it.second })
        assertEquals(listOf("stop:true", "connect", "hand-over", "page", "page", "expect:true", "last", "retire"), steps)
    }

    @Test
    fun `the device DIDs stand for the roots and the link DIDs are named with the rest`() = runTest {
        stub(conversation = listOf("root-1", "root-2"))
        val devices = object : DeviceReceiveDids {
            override suspend fun linkDids() = listOf("link-1")

            override suspend fun speakingAs(dids: List<String>) = dids.map { "device-of-$it" }
        }

        useCase(devices = devices)()

        assertEquals(listOf("device-of-root-1", "device-of-root-2", "link-1"), pages.single().first)
    }

    @Test
    fun `the other devices are told the account is deleted before the first page goes`() = runTest {
        stub(conversation = dids(70))

        useCase(otherDevices = AccountDeleteNotice { steps += "account-delete" })()

        assertEquals(listOf("stop:true", "connect", "account-delete", "hand-over", "page", "expect:true", "last", "retire"), steps)
    }

    @Test
    fun `an account with no DIDs sends one empty last page`() = runTest {
        stub()

        assertEquals(Outcome.Deleted, useCase()())

        assertEquals(listOf(emptyList<String>() to true), pages)
    }

    @Test
    fun `the DIDs of invites and conversations are deduped and mailboxes are left out`() = runTest {
        stub(invite = listOf("a", "b", "mb"), conversation = listOf("b", "c", "mb", ""))
        mailboxes.held = setOf("mb")

        useCase()()

        assertEquals(listOf("a", "b", "c"), pages.single().first)
    }

    @Test
    fun `a page that is refused three times fails and wipes nothing`() = runTest {
        stub(conversation = dids(70))
        repeat(3) { channel.answers.add(false) }

        assertEquals(Outcome.Failed, useCase()())

        assertEquals(listOf("stop:true", "connect", "hand-over", "page", "connect", "page", "connect", "page", "stop:false"), steps)
    }

    @Test
    fun `a page that fails once is sent again and the delete goes on`() = runTest {
        stub(conversation = dids(3))
        channel.answers.add(false)

        assertEquals(Outcome.Deleted, useCase()())

        assertEquals(listOf("stop:true", "connect", "hand-over", "expect:true", "last", "expect:false", "connect", "expect:true", "last", "retire"), steps)
    }

    @Test
    fun `a last page that fails takes the expected close back and wipes nothing`() = runTest {
        stub(conversation = dids(3))
        repeat(3) { channel.answers.add(false) }

        assertEquals(Outcome.Failed, useCase()())

        val tryOnce = listOf("expect:true", "last", "expect:false")
        assertEquals(listOf("stop:true", "connect", "hand-over") + tryOnce + "connect" + tryOnce + "connect" + tryOnce + "stop:false", steps)
    }

    @Test
    fun `no socket fails before any page and wipes nothing`() = runTest {
        stub(conversation = dids(3))
        channel.connects = false

        assertEquals(Outcome.Failed, useCase()())

        assertEquals(listOf("stop:true", "connect", "stop:false"), steps)
    }

    @Test
    fun `DIDs that cannot be read fail the delete and wipe nothing`() = runTest {
        whenever(invites.pendingInviteDidsStrict()).thenThrow(IllegalStateException("store"))

        assertEquals(Outcome.Failed, useCase()())

        assertEquals(listOf("stop:true", "stop:false"), steps)
    }

    @Test
    fun `advertising stops before the first page and stays stopped after a delete`() = runTest {
        stub(conversation = dids(65))

        assertEquals(Outcome.Deleted, useCase()())

        assertEquals("stop:true", steps.first())
        assertTrue("stop:false" !in steps)
    }

    @Test
    fun `aged out and expired invite DIDs are named too, once, with mailboxes left out`() = runTest {
        stub(invite = listOf("a"), conversation = listOf("b"), agedOut = listOf("c", "a", "mb"), expired = listOf("d", "c"))
        mailboxes.held = setOf("mb")

        useCase()()

        assertEquals(listOf("a", "b", "c", "d"), pages.single().first)
    }

    @Test
    fun `a wipe that throws after the last page ACK is a wipe failure and advertising stays stopped`() = runTest {
        stub()
        whenever(retire.invoke(null)).thenThrow(IllegalStateException("db"))
        steps.clear()

        assertEquals(Outcome.WipeFailed, useCase()())

        assertEquals(listOf("stop:true", "connect", "hand-over", "expect:true", "last"), steps)
    }

    @Test
    fun `a handover that hangs or fails never keeps the delete from going on`() = runTest {
        val cases = listOf<Pair<String, suspend () -> Unit>>(
            // A leave that has begun is not stopped by a cancel
            "hangs" to { withContext(NonCancellable) { delay(10 * DeleteAccountUseCase.HAND_OVER_WAIT_MS) } },
            "fails" to { throw IllegalStateException("store") },
        )
        for ((what, handing) in cases) {
            steps.clear()
            stub(conversation = dids(3))
            whenever(handOver.invoke(any())).doSuspendableAnswer { handing() }
            val began = testScheduler.currentTime

            assertEquals(what, Outcome.Deleted, useCase()())

            assertTrue(what, testScheduler.currentTime - began <= DeleteAccountUseCase.HAND_OVER_WAIT_MS)
            assertEquals(what, "retire", steps.last())
        }
    }

    @Test
    fun `the DIDs of groups left whose keys remain are named with the rest`() = runTest {
        stub(conversation = listOf("here"), ended = listOf("left", "here"))

        useCase()()

        assertEquals(listOf("here", "left"), pages.single().first)
    }

    @Test
    fun `a failure says that groups were left only when one the screen lists was`() = runTest {
        val shown = AdminGroup("shown", "Projekat", "did:b", "Bob", hidden = false)
        val hidden = shown.copy(groupId = "hidden", hidden = true)
        val staying = shown.copy(groupId = "staying", successor = null)
        val cases = listOf(
            Triple("handed over", listOf(shown, hidden, staying), Outcome.FailedHandedOver),
            Triple("only a hidden one", listOf(hidden), Outcome.Failed),
            Triple("nobody to take over", listOf(staying), Outcome.Failed),
        )
        for ((what, planned, outcome) in cases) {
            channel.answers.addAll(listOf(false, false, false))
            stub(planned = planned)
            whenever(handOver.anyLeft(any())).doSuspendableAnswer { it.getArgument<List<AdminGroup>>(0) == listOf(shown) }

            assertEquals(what, outcome, useCase()())
            assertEquals("$what: advertising goes on", "stop:false", steps.last())
        }
    }

    @Test
    fun `erase only wipes the phone with no frame`() = runTest {
        stub()

        useCase().eraseOnly()

        assertEquals(listOf("retire"), steps)
        verify(handOver, never()).invoke(any())
    }
}
