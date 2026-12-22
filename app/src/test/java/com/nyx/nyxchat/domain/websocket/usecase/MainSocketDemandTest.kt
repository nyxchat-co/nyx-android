package com.nyx.nyxchat.domain.websocket.usecase

import com.nyx.nyxchat.domain.devices.DeviceReceiveDids
import com.nyx.nyxchat.domain.invite.repository.InviteRepository
import com.nyx.nyxchat.domain.push.repository.PushRegistrationRepository
import com.nyx.nyxchat.domain.repository.MediatorRoutingRepository
import com.nyx.nyxchat.domain.whistle.MailboxDids
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever

class MainSocketDemandTest {
    private val push: PushRegistrationRepository = mock()

    private class Case(val name: String, val mailboxes: Set<String>, val conversations: List<String>, val invites: List<String>, val demand: Boolean, val rebinding: Boolean = false)

    private class HeldMailboxes(private val held: Set<String>, private val rebinding: Boolean = false) : MailboxDids {
        override suspend fun isMailbox(did: String): Boolean = did in held
        override suspend fun withoutMailboxes(dids: List<String>): List<String> = dids.filter { it !in held }
        override suspend fun hasAny(): Boolean = held.isNotEmpty()
        override suspend fun anyRebinding(): Boolean = rebinding
    }

    @Test
    fun `the main socket is wanted by a device with no mailbox, and by a mailbox device only while a DID is bound to it`() = runTest {
        whenever(push.isUnregisterOwed()).thenReturn(false)
        val cases = listOf(
            Case("no mailbox keeps the socket always", emptySet(), emptyList(), emptyList(), true),
            Case("mailboxes only", setOf(BOX), listOf(BOX), emptyList(), false),
            Case("a mailbox invite is no demand", setOf(BOX), emptyList(), listOf(BOX), false),
            Case("a normal conversation", setOf(BOX), listOf(BOX, MAIN), emptyList(), true),
            Case("a normal invite", setOf(BOX), listOf(BOX), listOf(MAIN), true),
            Case("an old DID still to be closed on the mediator", setOf(BOX), listOf(BOX), emptyList(), true, rebinding = true),
        )
        cases.forEach { case ->
            val invites: InviteRepository = mock()
            val routing: MediatorRoutingRepository = mock()
            whenever(routing.conversationReceiveDids()).thenReturn(case.conversations)
            whenever(invites.pendingInviteDids()).thenReturn(case.invites)

            assertEquals(case.name, case.demand, MainSocketDemand(invites, routing, HeldMailboxes(case.mailboxes, case.rebinding), push)())
        }
    }

    @Test
    fun `a mailbox device with no main-bound DID keeps the main socket while a push unregister is owed`() = runTest {
        val invites: InviteRepository = mock()
        val routing: MediatorRoutingRepository = mock()
        whenever(routing.conversationReceiveDids()).thenReturn(listOf(BOX))
        whenever(invites.pendingInviteDids()).thenReturn(emptyList())
        val mailboxes = HeldMailboxes(setOf(BOX))
        whenever(push.isUnregisterOwed()).thenReturn(false)

        assertEquals(false, MainSocketDemand(invites, routing, mailboxes, push)())

        whenever(push.isUnregisterOwed()).thenReturn(true)

        assertEquals(true, MainSocketDemand(invites, routing, mailboxes, push)())
    }

    @Test
    fun `a linked device at Maximum counts the mailboxes it minted, not the roots they stand for`() = runTest {
        val invites: InviteRepository = mock()
        val routing: MediatorRoutingRepository = mock()
        whenever(push.isUnregisterOwed()).thenReturn(false)
        whenever(routing.conversationReceiveDids()).thenReturn(listOf(MAIN))
        whenever(invites.pendingInviteDids()).thenReturn(emptyList())
        val linked = object : DeviceReceiveDids {
            override suspend fun linkDids() = emptyList<String>()

            override suspend fun speakingAs(dids: List<String>) = dids.map { if (it == MAIN) BOX else it }
        }

        assertEquals(false, MainSocketDemand(invites, routing, HeldMailboxes(setOf(BOX)), push, linked)())
        assertEquals(true, MainSocketDemand(invites, routing, HeldMailboxes(setOf(BOX)), push)())
    }

    @Test
    fun `a source that cannot be read keeps the socket`() = runTest {
        val invites: InviteRepository = mock()
        val routing: MediatorRoutingRepository = mock()
        whenever(push.isUnregisterOwed()).thenReturn(false)
        whenever(routing.conversationReceiveDids()).thenThrow(IllegalStateException("unreadable"))

        assertEquals(true, MainSocketDemand(invites, routing, HeldMailboxes(setOf(BOX)), push)())
    }

    private companion object {
        const val BOX = "did:peer:2.EzBox"
        const val MAIN = "did:peer:2.EzMain"
    }
}
