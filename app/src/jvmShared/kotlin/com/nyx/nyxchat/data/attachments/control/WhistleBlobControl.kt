package com.nyx.nyxchat.data.attachments.control

import com.nyx.nyxchat.constants.AppConstants
import com.nyx.nyxchat.data.attachments.control.BlobControlFailure.BadReply.Problem
import com.nyx.nyxchat.data.attachments.transfer.BlobTransport
import com.nyx.nyxchat.data.whistle.WhistleControl
import com.nyx.nyxchat.domain.websocket.model.ControlResult
import com.nyx.nyxchat.domain.websocket.model.MediatorFeature
import com.nyx.nyxchat.utils.logging.Logger
import org.json.JSONObject

/**
 * The `blob-*` requests of one whistle account (`docs/protocols/attachments.md`), asked on that
 * account's own link to the mediator's onion service ([WhistleControl]) and on no other: never the
 * main socket, never [BlobControl]. The bodies and the strict reading of the answers are the main
 * account's ([BlobGrantCodec]); what differs is who sends the frame and the `target`.
 *
 * An onion account may hold a blob only with an organisation, so every `blob-upload` and
 * `blob-download` names it in `target` (`DEPLOYMENT.md`, "Blobs on the onion listener"): the
 * organisation's opener DID while the whistle is pending, the thread DID the gateway bound
 * afterwards. [target] is read for each request, so a thread that was accepted meanwhile asks for the
 * thread DID. A `blob-delete` names none, and only the owner of the blob may do it. With no target
 * (the thread has no organisation participant) the request is [BlobControlFailure.InvalidRequest],
 * sent nowhere. A mailbox's blobs ([needsTarget] false) name no target: a mailbox is no organisation's account.
 *
 * **A whistle that is over asks nothing.** [isOpen] is read before every request: a thread that is
 * closed, or gone, is [BlobControlFailure.InvalidRequest], sent nowhere, so the request does not
 * reach the link, which would make one anew for the account the whistle retired and dial as it. The
 * caller settles the item on that answer.
 *
 * **The two-connection rule** (`docs/protocols/attachments.md`, "Mediator control frames and transport") holds per account, over its link's sockets: a
 * socket whose session does not list `blob/1`, or whose mediator ACKed a `blob-*` request as an
 * unknown type, lacks it, which is [BlobControlFailure.FeatureMissing] and permanent only when this
 * socket and the one before it both lacked it. [featureJudge] is the account's, so it outlives this
 * object.
 *
 * No blob id, URL, handle, token, nonce, target or request id reaches a log line.
 */
internal class WhistleBlobControl(
    private val whistleDid: String,
    private val isOpen: suspend () -> Boolean,
    private val target: suspend () -> String?,
    private val control: WhistleControl,
    private val featureJudge: BlobFeatureJudge,
    private val timeoutMs: Long = AppConstants.Whistle.SEND_CONFIRM_TIMEOUT_MS,
    private val needsTarget: Boolean = true,
) : BlobGrants {

    override suspend fun requestUpload(ciphertextSize: Long, transports: List<BlobTransport>): BlobControlResult<BlobUploadGrant> {
        if (!isOpen()) return failed(BlobControlFailure.InvalidRequest)
        val organisation = target() ?: if (needsTarget) return failed(BlobControlFailure.InvalidRequest) else null
        val members = BlobGrantCodec.uploadMembers(ciphertextSize, transports, organisation) ?: return failed(BlobControlFailure.InvalidRequest)
        return request(BlobGrantCodec.TYPE_UPLOAD, members, BlobGrantCodec.TYPE_UPLOAD_GRANT) { body -> BlobGrantCodec.uploadGrantOf(body, transports) }
    }

    override suspend fun requestDownload(blobId: String, ciphertextSize: Long, transports: List<BlobTransport>): BlobControlResult<BlobDownloadGrant> {
        if (!isOpen()) return failed(BlobControlFailure.InvalidRequest)
        val organisation = target() ?: if (needsTarget) return failed(BlobControlFailure.InvalidRequest) else null
        val members = BlobGrantCodec.downloadMembers(blobId, ciphertextSize, transports, organisation) ?: return failed(BlobControlFailure.InvalidRequest)
        return request(BlobGrantCodec.TYPE_DOWNLOAD, members, BlobGrantCodec.TYPE_DOWNLOAD_GRANT) { body -> BlobGrantCodec.downloadGrantOf(body, blobId, ciphertextSize, transports) }
    }

    override suspend fun delete(blobId: String): BlobControlResult<Unit> {
        if (!isOpen()) return failed(BlobControlFailure.InvalidRequest)
        val members = BlobGrantCodec.deleteMembers(blobId) ?: return failed(BlobControlFailure.InvalidRequest)
        return request(BlobGrantCodec.TYPE_DELETE, members, BlobGrantCodec.TYPE_DELETED) { body -> BlobGrantCodec.deletedOf(body, blobId) }
    }

    private suspend fun <T> request(type: String, members: JSONObject, replyType: String, read: (JSONObject) -> T): BlobControlResult<T> {
        val reply = control.request(whistleDid, type, setOf(MediatorFeature.BLOB), members, timeoutMs)
        val connectionId = reply.connectionId
        val outcome: BlobControlResult<T> = when (val result = reply.result) {
            is ControlResult.Replied -> if (result.type == replyType) {
                featureJudge.served(connectionId)
                BlobGrantCodec.readReply(result.body, read)
            } else {
                BlobGrantCodec.badReply(Problem.TYPE)
            }
            is ControlResult.Nacked -> {
                featureJudge.served(connectionId)
                failed(BlobControlFailure.Refused(BlobGrantCodec.codeOf(result.code), result.retryAfterSeconds))
            }
            // A mediator that ACKs the type serves it no more than one that does not list it
            ControlResult.Acked -> failed(BlobControlFailure.FeatureMissing(featureJudge.lacking(connectionId)))
            is ControlResult.NotSent -> when (result.reason) {
                ControlResult.NotSent.Reason.NO_SESSION, ControlResult.NotSent.Reason.FEATURE_NOT_LISTED ->
                    failed(BlobControlFailure.FeatureMissing(featureJudge.lacking(connectionId)))
                else -> failed(BlobControlFailure.NotSent(result.reason))
            }
            ControlResult.TimedOut -> failed(BlobControlFailure.Unanswered(connectionLost = false))
            ControlResult.ConnectionLost -> failed(BlobControlFailure.Unanswered(connectionLost = true))
        }
        Logger.d(TAG, "${type.substringAfterLast('/')}: $outcome")
        return outcome
    }

    private fun failed(failure: BlobControlFailure) = BlobControlResult.Failed(failure)

    private companion object {
        const val TAG = "WhistleBlobControl"
    }
}

/**
 * The two-connection rule for one whistle account: whether `blob/1` is lacking for good. A socket
 * that lacks it is transient, as a rollout can leave a mediator on an old revision for up to an
 * hour; the item fails only when the socket and the one before it both lacked it. A socket that
 * served a `blob-*` request breaks the run.
 */
internal class BlobFeatureJudge {
    private val lock = Any()
    private var lackingConnection = 0
    private var lackingRun = 0

    /** A request on [connectionId] was answered as a mediator that serves `blob/1` answers. */
    fun served(connectionId: Int) = synchronized(lock) {
        if (connectionId != 0) lackingRun = 0
    }

    /** [connectionId] lacks `blob/1`; true when this and the socket before it both did. */
    fun lacking(connectionId: Int): Boolean = synchronized(lock) {
        if (connectionId != 0 && connectionId != lackingConnection) {
            lackingRun += 1
            lackingConnection = connectionId
        }
        lackingRun >= CONNECTIONS_BEFORE_FAILING
    }

    private companion object {
        /** How many connections in a row must lack `blob/1` before an item fails. */
        const val CONNECTIONS_BEFORE_FAILING = 2
    }
}
