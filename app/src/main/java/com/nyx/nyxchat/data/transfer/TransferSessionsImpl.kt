package com.nyx.nyxchat.data.transfer

import android.content.Context
import com.nyx.nyxchat.domain.transfer.TransferForeground
import com.nyx.nyxchat.domain.transfer.TransferReceiver
import com.nyx.nyxchat.domain.transfer.TransferSender
import com.nyx.nyxchat.domain.transfer.TransferSessions
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import javax.inject.Inject
import javax.inject.Singleton

/**
 * [TransferSessions] over [TransferServer] and [TransferClient]. Each session runs in a scope of
 * its own and starts [TransferService] when it is made; the service stops and the scope is
 * cancelled when the session finishes.
 */
@Singleton
class TransferSessionsImpl @Inject constructor(
    @ApplicationContext private val context: Context,
) : TransferSessions {
    override fun newSender(skipSas: Boolean): TransferSender {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        TransferService.start(context, sending = true)
        val server = TransferServer(
            scope = scope,
            addressSource = PhoneAddresses.source(context),
            onFinished = { finish(scope) },
            skipSas = skipSas,
        )
        return ServerSender(server)
    }

    override fun newReceiver(skipSas: Boolean): TransferReceiver {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        TransferService.start(context, sending = false)
        val client = TransferClient(scope = scope, onFinished = { finish(scope) }, skipSas = skipSas)
        return ClientReceiver(client)
    }

    private fun finish(scope: CoroutineScope) {
        TransferService.stop(context)
        // The scope's jobs are the session's own; the stream the caller holds is not one of them.
        scope.cancel()
    }
}

/** [TransferForeground] over [TransferService]. */
@Singleton
class TransferForegroundImpl @Inject constructor(
    @ApplicationContext private val context: Context,
) : TransferForeground {
    override fun start(sending: Boolean): Boolean = TransferService.start(context, sending)

    override fun stop() = TransferService.stop(context)
}
