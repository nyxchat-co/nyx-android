package com.nyx.nyxchat.data.attachments.transfer

import com.nyx.nyxchat.data.network.ClearnetTraffic
import com.nyx.nyxchat.data.tor.MainOnionRoute
import com.nyx.nyxchat.data.tor.MediatorRouteStore
import com.nyx.nyxchat.data.tor.OnionHosts
import kotlinx.coroutines.sync.Semaphore
import java.io.File
import java.io.OutputStream
import java.util.concurrent.atomic.AtomicInteger
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The bytes of the main account's blobs (`docs/protocols/attachments.md`, "Mediator control frames and transport"): over the clearnet relay through
 * [BlobHttpClient] while the route is the clearnet, and through Tor to the mediator's onion relay
 * ([TorBlobTransfers], the isolation key of [MainOnionRoute.KEY_BLOB]) while "Use Tor for all chats"
 * is on. The route is read at each call, so a transfer that was running when the person changed it
 * sends its next range on the new one, and the clearnet client, which carries the
 * [com.nyx.nyxchat.data.network.security.ClearnetGate], sends nothing once the route is Tor.
 *
 * The grants are not here: they stay on the main socket ([com.nyx.nyxchat.data.attachments.control.BlobControl]),
 * and the socket changes route with the bytes. A grant is good on the relay of the route that issued it
 * and answers `401` on the other, which the transfer layer reads as a grant to ask for again
 * ([ItemUploader] forgets the stored target, [ItemDownloader] drops the kept one), so an item whose
 * route changed under it is granted anew rather than failed.
 *
 * Onion transfers take two places like a whistle account's ([TorBlobTransfers]), and run in the
 * background too, as the main account's platform jobs do, where a whistle's wait for the foreground.
 */
@Singleton
class RoutedBlobTransfers internal constructor(
    private val route: MediatorRouteStore,
    private val clearnet: BlobHttpClient,
    private val onion: TorBlobTransfers,
) : BlobUploads,
    BlobDownloads,
    ClearnetTraffic {

    @Inject
    constructor(
        route: MediatorRouteStore,
        clearnet: BlobHttpClient,
        onionRoute: MainOnionRoute,
        onionHosts: OnionHosts,
    ) : this(route, clearnet, onionTransfers(onionRoute, onionHosts))

    override suspend fun put(target: BlobTarget, ciphertextSize: Long, file: File, offset: Long, length: Long): BlobPutResult = if (route.isTor) {
        onion.put(target, ciphertextSize, file, offset, length)
    } else {
        clearnet.put(target, ciphertextSize, file, offset, length)
    }

    override suspend fun queryUpload(target: BlobTarget, ciphertextSize: Long): BlobPutResult = if (route.isTor) {
        onion.queryUpload(target, ciphertextSize)
    } else {
        clearnet.queryUpload(target, ciphertextSize)
    }

    override suspend fun get(target: BlobTarget, blobId: String, ciphertextSize: Long, offset: Long, sink: OutputStream): BlobGetResult = if (route.isTor) {
        onion.get(target, blobId, ciphertextSize, offset, sink)
    } else {
        clearnet.get(target, blobId, ciphertextSize, offset, sink)
    }

    /** Cancels the calls the clearnet client has in flight and closes its idle connections; the route was just turned to Tor. The calls end as network failures and are tried again over Tor. */
    override fun cancelInFlight() = clearnet.cancelInFlight()

    private companion object {
        fun onionTransfers(onionRoute: MainOnionRoute, onionHosts: OnionHosts): TorBlobTransfers {
            val hostIndex = AtomicInteger(0)
            return TorBlobTransfers(
                newClient = { onionRoute.blobClient() },
                urls = OnionBlobUrls(onionHosts, hostIndex),
                places = Semaphore(TorBlobTransfers.PLACES),
                foreground = { true },
                hostIndex = hostIndex,
            )
        }
    }
}
