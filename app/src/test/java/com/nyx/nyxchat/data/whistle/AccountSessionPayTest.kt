package com.nyx.nyxchat.data.whistle

import com.nyx.nyxchat.data.devices.LinkedPairSecrets
import com.nyx.nyxchat.data.repository.DidRebindScheduler
import com.nyx.nyxchat.data.wake.MailboxScheduler
import com.nyx.nyxchat.domain.pay.PaySession
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test
import org.mockito.kotlin.mock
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
            scope = backgroundScope,
        )

        session.onSessionOpen()
        runCurrent()
        assertEquals(1, passes)

        authentications.emit("did:peer:2.EzBox")
        runCurrent()
        assertEquals(1, passes)
    }
}
