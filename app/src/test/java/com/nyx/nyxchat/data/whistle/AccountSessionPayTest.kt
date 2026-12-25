package com.nyx.nyxchat.data.whistle

import com.nyx.nyxchat.data.devices.LinkedPairSecrets
import com.nyx.nyxchat.data.gcall.GroupRingKeys
import com.nyx.nyxchat.data.repository.DidRebindScheduler
import com.nyx.nyxchat.data.wake.MailboxScheduler
import com.nyx.nyxchat.domain.pay.PayFunding
import com.nyx.nyxchat.domain.pay.PaySession
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever

/** A phone with mailboxes only never opens the main socket, so the payment pass starts with the account session. */
@OptIn(ExperimentalCoroutinesApi::class)
class AccountSessionPayTest {

    @Test
    fun `the payment pass runs once when the session opens, and a mailbox link that authenticates starts no other`() = runTest {
        val authentications = MutableSharedFlow<String>()
        val mailboxes: MailboxLinks = mock()
        whenever(mailboxes.authentications).thenReturn(authentications)
        var passes = 0
        val session = AccountSession(
            whistles = mock(),
            mailboxes = mailboxes,
            scheduler = mock<MailboxScheduler>(),
            rebinds = dagger.Lazy { mock<DidRebindScheduler>() },
            renewals = dagger.Lazy { mock<MailboxFundRenewal>() },
            wiring = dagger.Lazy { mock<MailboxSessionWiring>() },
            pay = dagger.Lazy { PaySession { passes++ } },
            pairSecrets = dagger.Lazy { mock<LinkedPairSecrets>() },
            ringKeys = dagger.Lazy { mock<GroupRingKeys>() },
            scope = backgroundScope,
        )

        session.onSessionOpen()
        runCurrent()
        assertEquals(1, passes)

        authentications.emit("did:peer:2.EzBox")
        runCurrent()
        assertEquals(1, passes)
    }

    @Test
    fun `a month that turns in an open session renews the marks of the mailbox links that are open`() = runTest {
        val mailboxes: MailboxLinks = mock()
        whenever(mailboxes.authentications).thenReturn(MutableSharedFlow())
        whenever(mailboxes.open()).thenReturn(listOf("did:peer:2.EzBox"))
        val funding: PayFunding = mock()
        val turn = CompletableDeferred<Unit>()
        val pay = object : PaySession {
            override suspend fun run() = Unit

            override suspend fun followMonths(turned: () -> Unit) {
                turn.await()
                turned()
            }
        }
        val renewals = MailboxFundRenewal(mailboxes, funding, backgroundScope)
        val session = AccountSession(
            whistles = mock(),
            mailboxes = mailboxes,
            scheduler = mock<MailboxScheduler>(),
            rebinds = dagger.Lazy { mock<DidRebindScheduler>() },
            renewals = dagger.Lazy { renewals },
            wiring = dagger.Lazy { mock<MailboxSessionWiring>() },
            pay = dagger.Lazy { pay },
            pairSecrets = dagger.Lazy { mock<LinkedPairSecrets>() },
            ringKeys = dagger.Lazy { mock<GroupRingKeys>() },
            scope = backgroundScope,
        )

        session.onSessionOpen()
        runCurrent()
        verify(funding, never()).renewVia(any())

        turn.complete(Unit)
        runCurrent()
        verify(funding).renewVia("did:peer:2.EzBox")
    }
}
