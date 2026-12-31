package com.nyx.nyxchat.data.transfer

import android.content.Context
import com.nyx.nyxchat.domain.transfer.TransferForeground
import com.nyx.nyxchat.domain.transfer.TransferReceiver
import com.nyx.nyxchat.domain.transfer.TransferSender
import com.nyx.nyxchat.domain.transfer.TransferSessions
import com.nyx.nyxchat.domain.transfer.TransferState
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton

/**
 * [TransferSessions] over [TransferServer] and [TransferClient]. Each session runs in a scope of
 * its own and holds [TransferService] ([ServiceHold]); the service stops and the scope is cancelled
 * when the session finishes.
 */
@Singleton
class TransferSessionsImpl @Inject constructor(
    @ApplicationContext private val context: Context,
) : TransferSessions {
    private val networks = PhoneAddresses.networks(context)

    override fun newSender(skipSas: Boolean): TransferSender {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val hold = ServiceHold(context)
        if (!skipSas) hold.take(TransferService.Kind.SENDING)
        val server = TransferServer(
            scope = scope,
            addressSource = PhoneAddresses.source(context),
            onFinished = { finish(scope, hold) },
            skipSas = skipSas,
        )
        if (skipSas) scope.launch { hold.takeOnceMet(server.state) }
        return ServerSender(server)
    }

    override fun newReceiver(skipSas: Boolean): TransferReceiver {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val hold = ServiceHold(context)
        if (!skipSas) hold.take(TransferService.Kind.RECEIVING)
        val client = TransferClient(scope = scope, onFinished = { finish(scope, hold) }, skipSas = skipSas, networks = networks.takeIf { skipSas })
        if (skipSas) scope.launch { hold.takeOnceMet(client.state) }
        return ClientReceiver(client)
    }

    override fun hasLocalNetwork(): Boolean = networks().isNotEmpty()

    private fun finish(scope: CoroutineScope, hold: ServiceHold) {
        hold.release()
        // The scope's jobs are the session's own; the stream the caller holds is not one of them.
        scope.cancel()
    }
}

/** One session's hold on [TransferService]: it stops only a service it started, and starts none after its end. */
internal class ServiceHold(private val context: Context) {
    private var taken = false
    private var over = false

    /**
     * Takes the service when the two devices of a link have met. Nobody started such a session, and most end with the other device out of
     * reach: a notification for each would come up again and again.
     */
    suspend fun takeOnceMet(state: Flow<TransferState>) {
        state.first { it is TransferState.Paired || it is TransferState.Confirmed || it is TransferState.Streaming }
        take(TransferService.Kind.LINKED)
    }

    @Synchronized
    fun take(kind: TransferService.Kind) {
        if (taken || over) return
        taken = true
        TransferService.start(context, kind)
    }

    @Synchronized
    fun release() {
        over = true
        if (taken) TransferService.stop(context)
    }
}

/** [TransferForeground] over [TransferService]. */
@Singleton
class TransferForegroundImpl @Inject constructor(
    @ApplicationContext private val context: Context,
) : TransferForeground {
    override fun start(sending: Boolean): Boolean = TransferService.start(context, if (sending) TransferService.Kind.SENDING else TransferService.Kind.RECEIVING)

    override fun stop() = TransferService.stop(context)
}
