package com.nyx.nyxchat.data.attachments.transfer

import com.nyx.nyxchat.data.tor.OnionHosts
import com.nyx.nyxchat.data.tor.TorEngineException
import com.nyx.nyxchat.data.tor.TorNotRunningException
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import java.io.File
import java.io.OutputStream
import java.util.concurrent.atomic.AtomicInteger

/**
 * Where the relay object of a grant is on the mediator's onion service: `http://<onion host>/blob/v1/<handle>`,
 * on the host the lane is using now ([hostIndex], in the order the build lists the hosts). The handle
 * is checked against its pattern first, and the host is never taken from a grant, as for the
 * clearnet relay ([BlobUrlPolicy]); the client's own guard then admits only a baked onion host on
 * port 80.
 */
internal class OnionBlobUrls(
    private val hosts: OnionHosts,
    private val hostIndex: AtomicInteger,
) : BlobRelayUrls {
    override fun relayUrl(handle: String): HttpUrl? {
        if (!BlobUrlPolicy.isRelayHandle(handle)) return null
        val listed = hosts.hosts
        if (listed.isEmpty()) return null
        return HttpUrl.Builder().scheme("http").host(listed[Math.floorMod(hostIndex.get(), listed.size)]).encodedPath("/blob/v1/$handle").build()
    }
}

/**
 * The blob transfers of one whistle account (`docs/protocols/attachments.md`): the calls of
 * [BlobHttpClient], made through Tor to the mediator's onion relay and never on the clearnet
 * [BlobHttpClient] the main account uses.
 *
 * - **Only Tor.** Each call builds a client from [newClient], which is `TorHttp`'s for the whistle's
 *   isolation key in the app: a SOCKS port of Tor, a throwing DNS, no redirect, fixed headers and a
 *   guard that lets only a baked onion host through. A Tor that does not run is a network failure
 *   of that call, not a fallback to another route.
 * - **At most [PLACES] in flight.** The onion relay gives an account 2 places, an upload and a
 *   download, and answers a third `503` (`DEPLOYMENT.md`, "Blobs on the onion listener"). Every call
 *   takes one of [places] for as long as it runs, so no more than two transfers of this account are
 *   in flight, whatever the items and passes above ask.
 * - **Only while the whistle is open.** [isOpen] is read at every call, again once a place is taken:
 *   a whistle that is closed, or gone, sends nothing and is [BlobHttpFailure.Refused], for good, whatever
 *   target an item stored or grant it holds. The call would otherwise build a client for the account
 *   the whistle retired, which opens a Tor port for it and dials as it.
 * - **Only in the foreground.** A call made while [foreground] says the app is hidden sends
 *   nothing and fails as a network failure, which the transfer layer reads as a try for later; the
 *   pass that makes the calls is stopped by the background anyway.
 * - **A dead host is left.** A network failure or a timeout moves the lane to the next onion host
 *   ([hostIndex]), so a host that does not answer is followed by the one that may.
 */
internal class TorBlobTransfers(
    private val newClient: suspend () -> OkHttpClient,
    private val urls: BlobRelayUrls,
    private val places: Semaphore,
    private val foreground: () -> Boolean,
    private val hostIndex: AtomicInteger,
    private val isOpen: suspend () -> Boolean = { true },
) : BlobUploads,
    BlobDownloads {

    override suspend fun put(target: BlobTarget, ciphertextSize: Long, file: File, offset: Long, length: Long): BlobPutResult = placed({ BlobPutResult.Failed(it) }, ::putFailure) { client ->
        client.put(target, ciphertextSize, file, offset, length)
    }

    override suspend fun queryUpload(target: BlobTarget, ciphertextSize: Long): BlobPutResult = placed({ BlobPutResult.Failed(it) }, ::putFailure) { client ->
        client.queryUpload(target, ciphertextSize)
    }

    override suspend fun get(target: BlobTarget, blobId: String, ciphertextSize: Long, offset: Long, sink: OutputStream): BlobGetResult = placed({ BlobGetResult.Failed(it) }, ::getFailure) { client ->
        client.get(target, blobId, ciphertextSize, offset, sink)
    }

    private fun putFailure(result: BlobPutResult): BlobHttpFailure? = (result as? BlobPutResult.Failed)?.failure

    private fun getFailure(result: BlobGetResult): BlobHttpFailure? = (result as? BlobGetResult.Failed)?.failure

    private suspend fun <T> placed(failed: (BlobHttpFailure) -> T, failureOf: (T) -> BlobHttpFailure?, call: suspend (BlobHttpClient) -> T): T {
        if (!isOpen()) return failed(BlobHttpFailure.Refused)
        if (!foreground()) return failed(BlobHttpFailure.Network)
        return places.withPermit {
            // The whistle may have been closed while the call waited for a place
            if (!isOpen()) return@withPermit failed(BlobHttpFailure.Refused)
            // A call that waited for a place may find the app hidden by now
            if (!foreground()) return@withPermit failed(BlobHttpFailure.Network)
            val client = try {
                newClient()
            } catch (e: TorNotRunningException) {
                return@withPermit failed(BlobHttpFailure.Network)
            } catch (e: TorEngineException) {
                return@withPermit failed(BlobHttpFailure.Network)
            }
            try {
                call(BlobHttpClient(client, urls)).also { result ->
                    if (failureOf(result).let { it == BlobHttpFailure.Network || it == BlobHttpFailure.Timeout }) hostIndex.incrementAndGet()
                }
            } finally {
                client.dispatcher.executorService.shutdown()
                client.connectionPool.evictAll()
            }
        }
    }

    companion object {
        /** The transfers an onion account may have in flight: an upload and a download. */
        const val PLACES = 2
    }
}
