package com.nyx.nyxchat.desktop.ports

import com.nyx.nyxchat.data.transfer.ClientReceiver
import com.nyx.nyxchat.data.transfer.LocalAddresses
import com.nyx.nyxchat.data.transfer.TransferClient
import com.nyx.nyxchat.domain.transfer.TransferReceiver
import com.nyx.nyxchat.domain.transfer.TransferSender
import com.nyx.nyxchat.domain.transfer.TransferSessions
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import javax.inject.Inject
import javax.inject.Singleton

/** The desktop is a linked device: it takes the history a main device sends over the local network and sends none. */
@Singleton
class DesktopTransferSessions @Inject constructor() : TransferSessions {
    override fun newSender(skipSas: Boolean): TransferSender = throw UnsupportedOperationException("A linked computer does not send a transfer")

    override fun newReceiver(skipSas: Boolean): TransferReceiver {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        return ClientReceiver(TransferClient(scope = scope, onFinished = { scope.cancel() }, skipSas = skipSas, networks = ::networks))
    }

    override fun hasLocalNetwork(): Boolean = networks().isNotEmpty()

    private fun networks() = LocalAddresses.networks(excludedInterfaces = ::emptySet)
}
