package com.nyx.nyxchat.data.whistle

import com.nyx.nyxchat.data.devices.LinkedPairSecrets
import com.nyx.nyxchat.data.gcall.GroupRingKeys
import com.nyx.nyxchat.data.repository.DidRebindScheduler
import com.nyx.nyxchat.data.wake.MailboxScheduler
import com.nyx.nyxchat.di.WebSocketScope
import com.nyx.nyxchat.domain.pay.PaySession
import com.nyx.nyxchat.domain.whistle.WhistleSession
import com.nyx.nyxchat.utils.logging.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton

/** The life of every link that is not the main socket's within a session: the whistle links and the mailbox links start and end together. */
@Singleton
class AccountSession @Inject internal constructor(
    private val whistles: WhistleLinks,
    private val mailboxes: MailboxLinks,
    private val scheduler: MailboxScheduler,
    private val rebinds: dagger.Lazy<DidRebindScheduler>,
    private val renewals: dagger.Lazy<MailboxFundRenewal>,
    private val wiring: dagger.Lazy<MailboxSessionWiring>,
    private val pay: dagger.Lazy<PaySession>,
    private val pairSecrets: dagger.Lazy<LinkedPairSecrets>,
    private val ringKeys: dagger.Lazy<GroupRingKeys>,
    @WebSocketScope private val scope: CoroutineScope,
) : WhistleSession {

    private var payJob: Job? = null

    /** The rebind scheduler and the renewal read the database, so they are built only once a session has opened. */
    @Volatile private var rebindsStarted = false

    override fun onSessionOpen() {
        whistles.onSessionOpen()
        mailboxes.onSessionOpen()
        scheduler.start()
        rebinds.get().start()
        renewals.get().start()
        wiring.get().start()
        ringKeys.get().start()
        rebindsStarted = true
        scope.launch { pairSecrets.get().forget() }
        startPay()
    }

    /**
     * The month's tokens are fetched once per session and at each turn of the month, from here, so a phone with mailboxes only, which never opens the main
     * socket, still pays. Not again on a mailbox's connect: an issuer request beside each mailbox's authentication would tie that mailbox to the wallet.
     */
    private fun startPay() {
        if (payJob != null) return
        payJob = scope.launch {
            launch { guarded { pay.get().followMonths { renewals.get().renewOpen() } } }
            guarded { pay.get().run() }
        }
    }

    private suspend fun guarded(work: suspend () -> Unit) {
        try {
            work()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // The type only: a throwable passed to Logger skips its sanitiser.
            Logger.e(TAG, "Token issue ended: ${e.javaClass.simpleName}")
        }
    }

    override suspend fun onSessionClosed() {
        payJob?.cancel()
        payJob = null
        if (rebindsStarted) {
            rebinds.get().stop()
            renewals.get().stop()
            ringKeys.get().stop()
            // Before the links end: the follower gives its hold on Tor back first
            wiring.get().stop()
        }
        rebindsStarted = false
        scheduler.stop()
        mailboxes.onSessionClosed()
        whistles.onSessionClosed()
    }

    private companion object {
        const val TAG = "AccountSession"
    }
}
