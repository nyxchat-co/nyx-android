package com.nyx.nyxchat.data.whistle

import com.nyx.nyxchat.di.WebSocketScope
import com.nyx.nyxchat.domain.pay.PayFunding
import com.nyx.nyxchat.utils.logging.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Renews a mailbox's marks at that mailbox's own connect (`docs/protocols/mailboxes.md`, "Pay"): each
 * time a mailbox link authenticates, its pay renewal gets its turn, on that link and no other.
 */
@Singleton
class MailboxFundRenewal @Inject internal constructor(
    private val links: MailboxLinks,
    private val pay: PayFunding,
    @WebSocketScope private val scope: CoroutineScope,
) {
    private var job: Job? = null

    fun start() {
        if (job?.isActive == true) return
        job = scope.launch {
            links.authentications.collect { did ->
                try {
                    pay.renewVia(did)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Logger.w(TAG, "A mailbox renewal failed (${e.javaClass.simpleName})")
                }
            }
        }
    }

    fun stop() {
        job?.cancel()
        job = null
    }

    private companion object {
        const val TAG = "MailboxFundRenewal"
    }
}
