package com.nyx.nyxchat.data.attachments.control

import com.nyx.nyxchat.data.attachments.control.BlobControlFailure.BadReply.Problem
import com.nyx.nyxchat.data.attachments.transfer.BlobTransport
import com.nyx.nyxchat.data.websocket.control.MediatorConnection
import com.nyx.nyxchat.data.websocket.control.MediatorControlClient
import com.nyx.nyxchat.di.WebSocketScope
import com.nyx.nyxchat.domain.websocket.model.ControlResult
import com.nyx.nyxchat.domain.websocket.model.MediatorFeature
import com.nyx.nyxchat.domain.websocket.model.NackCode
import com.nyx.nyxchat.utils.logging.Logger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import org.json.JSONObject
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The `blob-*` requests of `docs/protocols/attachments.md`, "Mediator control frames and transport" over the one control client
 * ([MediatorControlClient]): an upload grant, a download grant, and a delete.
 *
 * Each call is one attempt. It goes out only on a connection whose session lists `blob/1`
 * ([MediatorFeature.BLOB]), so a mediator without the feature, and every mediator before
 * The mediator 1.2.8, is sent nothing. The body is exactly what the attachments protocol writes, with `session` set by
 * the control client, under a fresh UUID v4 id. The answer is read strictly: the reply type the
 * request expects, then the members [BlobGrantCodec] checks. A member the attachments protocol does not name is ignored.
 *
 * Every failure comes back as a [BlobControlFailure], whose [BlobControlFailure.retry] says what the
 * caller does next; only a cancellation is thrown. Waiting for a connection, retrying and backing
 * off belong to the transfer layer.
 *
 * **The two-connection rule**. A connection whose AUTH ACK carried
 * no session, whose session does not list `blob/1`, or whose mediator ACKed a `blob-*` request as an
 * unknown type, lacks `blob/1`. That is transient, as a rollout can leave a client on an old
 * revision for up to an hour, so [BlobControlFailure.FeatureMissing] is permanent only when this
 * connection and the one before it both lacked it. This class follows every authenticated
 * connection from the moment it is built, on [scope], so a connection that served `blob/1` between
 * two that lacked it breaks the run even when nothing was asked on it. A connection that lists
 * `blob/1` counts as serving it until a request on it is ACKed as unknown.
 *
 * No blob id, URL, handle, token, nonce or request id reaches a log line or a [toString]: the
 * results name transports, times, codes and the member a reply broke.
 */
@Singleton
class BlobControl @Inject constructor(
    private val controlClient: MediatorControlClient,
    @WebSocketScope scope: CoroutineScope,
) : BlobGrants {
    private companion object {
        const val TAG = "BlobControl"

        /** How many connections in a row must lack `blob/1` before an item fails. */
        const val CONNECTIONS_BEFORE_FAILING = 2
    }

    private val lock = Any()

    /** The newest connection judged, by id, or null before the first. */
    private var judgedConnectionId: Int? = null

    /** Whether that connection lacks `blob/1`; a listing connection can still turn out to lack it. */
    private var judgedLacking = false

    /** How many connections in a row lacked `blob/1` right before the one judged. */
    private var lackingBefore = 0

    init {
        scope.launch { controlClient.connection.collect(::observe) }
    }

    /**
     * Asks for a grant to upload an object of [ciphertextSize] bytes, the exact `ct_size`, over
     * [transports] in order of preference: `[relay]` for every conversation.
     */
    override suspend fun requestUpload(ciphertextSize: Long, transports: List<BlobTransport>): BlobControlResult<BlobUploadGrant> {
        val members = BlobGrantCodec.uploadMembers(ciphertextSize, transports) ?: return invalidRequest()
        return request(BlobGrantCodec.TYPE_UPLOAD, members, BlobGrantCodec.TYPE_UPLOAD_GRANT) { body -> BlobGrantCodec.uploadGrantOf(body, transports) }
    }

    /**
     * Asks for a grant to download [blobId], whose descriptor says it is [ciphertextSize] bytes,
     * over [transports] in order of preference. A grant whose `ct_size` is not [ciphertextSize] is
     * refused. `gone` comes back as [BlobControlFailure.Refused] with [NackCode.GONE]: the item has
     * expired.
     */
    override suspend fun requestDownload(blobId: String, ciphertextSize: Long, transports: List<BlobTransport>): BlobControlResult<BlobDownloadGrant> {
        val members = BlobGrantCodec.downloadMembers(blobId, ciphertextSize, transports) ?: return invalidRequest()
        return request(BlobGrantCodec.TYPE_DOWNLOAD, members, BlobGrantCodec.TYPE_DOWNLOAD_GRANT) { body -> BlobGrantCodec.downloadGrantOf(body, blobId, ciphertextSize, transports) }
    }

    /**
     * Deletes [blobId], which this account uploaded. Deleting is idempotent on the
     * mediator; a `gone` comes back as [BlobControlFailure.Refused] with [NackCode.GONE], and the blob
     * is gone either way.
     */
    override suspend fun delete(blobId: String): BlobControlResult<Unit> {
        val members = BlobGrantCodec.deleteMembers(blobId) ?: return invalidRequest()
        return request(BlobGrantCodec.TYPE_DELETE, members, BlobGrantCodec.TYPE_DELETED) { body -> BlobGrantCodec.deletedOf(body, blobId) }
    }

    /**
     * Sends [members] as one control frame of [type] that needs `blob/1`, and reads the answer: a
     * content reply of [replyType] through [read], a NACK, or what the control client reports.
     */
    private suspend fun <T> request(type: String, members: JSONObject, replyType: String, read: (JSONObject) -> T): BlobControlResult<T> {
        observe(controlClient.connection.value)
        val connectionId = controlClient.connection.value?.id
        val outcome: BlobControlResult<T> = when (val result = controlClient.request(type, setOf(MediatorFeature.BLOB), members)) {
            is ControlResult.Replied -> if (result.type == replyType) BlobGrantCodec.readReply(result.body, read) else badReply(Problem.TYPE)
            is ControlResult.Nacked -> failed(BlobControlFailure.Refused(BlobGrantCodec.codeOf(result.code), result.retryAfterSeconds))
            ControlResult.Acked -> {
                // A mediator that ACKs the type serves it no more than one that does not list it
                if (connectionId != null) markLacking(connectionId)
                failed(featureMissing())
            }
            is ControlResult.NotSent -> when (result.reason) {
                ControlResult.NotSent.Reason.NO_SESSION, ControlResult.NotSent.Reason.FEATURE_NOT_LISTED -> {
                    observe(controlClient.connection.value)
                    failed(featureMissing())
                }
                else -> failed(BlobControlFailure.NotSent(result.reason))
            }
            ControlResult.TimedOut -> failed(BlobControlFailure.Unanswered(connectionLost = false))
            ControlResult.ConnectionLost -> failed(BlobControlFailure.Unanswered(connectionLost = true))
        }
        Logger.d(TAG, "${type.substringAfterLast('/')}: $outcome")
        return outcome
    }

    /** Judges [connection] when it is newer than the one judged last. */
    private fun observe(connection: MediatorConnection?) {
        if (connection == null) return
        synchronized(lock) {
            val judged = judgedConnectionId
            if (judged != null && connection.id <= judged) return
            lackingBefore = if (judged != null && judgedLacking) lackingBefore + 1 else 0
            judgedConnectionId = connection.id
            judgedLacking = !connection.lists(MediatorFeature.BLOB)
        }
    }

    /** The connection [connectionId] ACKed a `blob-*` request as an unknown type: it lacks `blob/1`. */
    private fun markLacking(connectionId: Int) = synchronized(lock) {
        if (connectionId == judgedConnectionId) judgedLacking = true
    }

    private fun featureMissing() = synchronized(lock) {
        BlobControlFailure.FeatureMissing(permanent = judgedLacking && lackingBefore + 1 >= CONNECTIONS_BEFORE_FAILING)
    }

    private fun invalidRequest(): BlobControlResult<Nothing> = failed(BlobControlFailure.InvalidRequest)

    private fun badReply(problem: Problem): BlobControlResult<Nothing> = BlobGrantCodec.badReply(problem)

    private fun failed(failure: BlobControlFailure) = BlobControlResult.Failed(failure)
}
