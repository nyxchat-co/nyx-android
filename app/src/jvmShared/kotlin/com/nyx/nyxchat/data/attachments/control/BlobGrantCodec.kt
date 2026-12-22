package com.nyx.nyxchat.data.attachments.control

import com.nyx.nyxchat.data.attachments.BlobId
import com.nyx.nyxchat.data.attachments.control.BlobControlFailure.BadReply.Problem
import com.nyx.nyxchat.data.attachments.transfer.BlobTarget
import com.nyx.nyxchat.data.attachments.transfer.BlobTransport
import com.nyx.nyxchat.data.attachments.transfer.BlobUrlPolicy
import com.nyx.nyxchat.domain.websocket.model.NackCode
import com.nyx.nyxchat.utils.Base64Url
import com.nyx.nyxchat.utils.logging.Logger
import org.json.JSONArray
import org.json.JSONObject

/**
 * The bodies of the `blob-*` requests and the strict reading of their answers
 * (`docs/protocols/attachments.md`, "Mediator control frames and transport"), the part [BlobControl] (the main account, over its socket) and the
 * whistle accounts' control (over their onion links) have in common. What differs is only who
 * sends the frame: the request bodies are the same, plus a `target` for an onion account.
 *
 * An answer is read strictly: a body that is a JSON object; each member the attachments protocol names present and of
 * its type, integers as JSON integers; the blob the request named; a transport the request listed; a
 * relay `url` that is exactly `/blob/v1/<handle>`; a relay token of 32 bytes; a download's `ct_size`
 * equal to the descriptor's. A member the attachments protocol does not name is ignored. No blob id, URL, handle or
 * token reaches a log line.
 */
internal object BlobGrantCodec {
    private const val TAG = "BlobControl"

    const val TYPE_UPLOAD = "https://didcomm.org/navia/1.0/blob-upload"
    const val TYPE_DOWNLOAD = "https://didcomm.org/navia/1.0/blob-download"
    const val TYPE_DELETE = "https://didcomm.org/navia/1.0/blob-delete"
    const val TYPE_UPLOAD_GRANT = "https://didcomm.org/navia/1.0/blob-upload-grant"
    const val TYPE_DOWNLOAD_GRANT = "https://didcomm.org/navia/1.0/blob-download-grant"
    const val TYPE_DELETED = "https://didcomm.org/navia/1.0/blob-deleted"

    private const val FIELD_CT_SIZE = "ct_size"
    private const val FIELD_TRANSPORTS = "transports"
    private const val FIELD_BLOB = "blob"
    private const val FIELD_TRANSPORT = "transport"
    private const val FIELD_URL = "url"
    private const val FIELD_TOKEN = "token"
    private const val FIELD_VALID_FOR = "valid_for"
    private const val FIELD_RETENTION_DAYS = "retention_days"
    private const val FIELD_EXPIRES_IN = "expires_in"

    /** The organisation an onion account's grant is for: an opener DID or a thread DID (`DEPLOYMENT.md`, "Blobs on the onion listener"). */
    private const val FIELD_TARGET = "target"

    /** The smallest object, an empty plaintext, and the largest, 100 MiB padded. */
    private const val MIN_CT_SIZE = 88L
    private const val MAX_CT_SIZE = 104_883_272L

    /** The longest a grant can last: one week. */
    private const val MAX_VALID_FOR_SECONDS = 604_800L

    private const val SECONDS_PER_DAY = 86_400L
    private const val TOKEN_BYTES = 32

    /**
     * The members of a `blob-upload` for an object of [ciphertextSize] bytes over [transports]
     * (and for [target], the organisation, when the sender is an onion account); null when the
     * request breaks the attachments protocol and is not to be sent.
     */
    fun uploadMembers(ciphertextSize: Long, transports: List<BlobTransport>, target: String? = null): JSONObject? {
        if (ciphertextSize !in MIN_CT_SIZE..MAX_CT_SIZE || !isTransportList(transports)) return null
        return JSONObject()
            .put(FIELD_CT_SIZE, ciphertextSize)
            .put(FIELD_TRANSPORTS, transportsOf(transports))
            .also { members -> target?.let { members.put(FIELD_TARGET, it) } }
    }

    /** The members of a `blob-download` for [blobId] of [ciphertextSize] bytes; null when the request breaks the attachments protocol. */
    fun downloadMembers(blobId: String, ciphertextSize: Long, transports: List<BlobTransport>, target: String? = null): JSONObject? {
        if (!BlobId.isValid(blobId) || ciphertextSize !in MIN_CT_SIZE..MAX_CT_SIZE || !isTransportList(transports)) return null
        return JSONObject()
            .put(FIELD_BLOB, blobId)
            .put(FIELD_TRANSPORTS, transportsOf(transports))
            .also { members -> target?.let { members.put(FIELD_TARGET, it) } }
    }

    /** The members of a `blob-delete` of [blobId]; null when it is not a blob id. */
    fun deleteMembers(blobId: String): JSONObject? = if (BlobId.isValid(blobId)) JSONObject().put(FIELD_BLOB, blobId) else null

    /** The upload grant [body] makes, for a request that listed [transports]. */
    fun uploadGrantOf(body: JSONObject, transports: List<BlobTransport>): BlobUploadGrant {
        val blobId = blobOf(body)
        val transport = transportOf(body, transports)
        val target = targetOf(body, transport)
        val validFor = validForOf(body)
        val retentionDays = body.integer(FIELD_RETENTION_DAYS)?.takeIf { it in 1..Int.MAX_VALUE } ?: reject(Problem.VALIDITY)
        return BlobUploadGrant(blobId, target, validFor, retentionDays.toInt())
    }

    /** The download grant [body] makes, for a request for [blobId] of [ciphertextSize] bytes that listed [transports]. */
    fun downloadGrantOf(body: JSONObject, blobId: String, ciphertextSize: Long, transports: List<BlobTransport>): BlobDownloadGrant {
        if (blobOf(body) != blobId) reject(Problem.BLOB)
        val transport = transportOf(body, transports)
        val target = targetOf(body, transport)
        if (body.integer(FIELD_CT_SIZE) != ciphertextSize) reject(Problem.CIPHERTEXT_SIZE)
        val validFor = validForOf(body)
        val expiresIn = body.integer(FIELD_EXPIRES_IN)?.takeIf { it >= 0 && it % SECONDS_PER_DAY == 0L } ?: reject(Problem.VALIDITY)
        return BlobDownloadGrant(blobId, target, ciphertextSize, validFor, expiresIn)
    }

    /** Checks that [body] is the `blob-deleted` of [blobId]. */
    fun deletedOf(body: JSONObject, blobId: String) {
        if (blobOf(body) != blobId) reject(Problem.BLOB)
    }

    /** Reads [body] as a JSON object and hands it to [read]: its value, or the [BlobControlFailure.BadReply] it breaks. */
    fun <T> readReply(body: String, read: (JSONObject) -> T): BlobControlResult<T> {
        val fields = try {
            JSONObject(body)
        } catch (e: Exception) {
            return badReply(Problem.BODY)
        }
        return try {
            BlobControlResult.Success(read(fields))
        } catch (e: Rejected) {
            badReply(e.problem)
        } catch (e: Exception) {
            // Type only: a parser's message can quote the reply
            Logger.w(TAG, "Mediator reply could not be read (${e.javaClass.simpleName})")
            badReply(Problem.BODY)
        }
    }

    fun badReply(problem: Problem): BlobControlResult.Failed {
        Logger.w(TAG, "Mediator reply refused: $problem")
        return BlobControlResult.Failed(BlobControlFailure.BadReply(problem))
    }

    /** `not_callable` is a calls code the mediator never sends for `blob-*`, read like a code the type does not define. */
    fun codeOf(code: NackCode): NackCode = if (code == NackCode.NOT_CALLABLE) NackCode.UNAVAILABLE else code

    private fun blobOf(body: JSONObject): String = body.string(FIELD_BLOB)?.takeIf(BlobId::isValid) ?: reject(Problem.BLOB)

    private fun transportOf(body: JSONObject, listed: List<BlobTransport>): BlobTransport = BlobTransport.fromWire(body.string(FIELD_TRANSPORT))?.takeIf { it in listed } ?: reject(Problem.TRANSPORT)

    /** The grant's target: for the relay the handle of a `url` that is exactly `/blob/v1/<handle>`, and its 32-byte `token`. */
    private fun targetOf(body: JSONObject, transport: BlobTransport): BlobTarget {
        val url = body.string(FIELD_URL) ?: reject(Problem.URL)
        return when (transport) {
            BlobTransport.RELAY -> {
                val handle = BlobUrlPolicy.relayHandleOf(url) ?: reject(Problem.URL)
                val token = body.string(FIELD_TOKEN)?.takeIf { Base64Url.decode(it, TOKEN_BYTES) != null } ?: reject(Problem.TOKEN)
                BlobTarget.Relay(handle, token)
            }
        }
    }

    private fun validForOf(body: JSONObject): Long = body.integer(FIELD_VALID_FOR)?.takeIf { it in 1..MAX_VALID_FOR_SECONDS } ?: reject(Problem.VALIDITY)

    private fun isTransportList(transports: List<BlobTransport>) = transports.isNotEmpty() && transports.distinct().size == transports.size

    private fun transportsOf(transports: List<BlobTransport>) = JSONArray(transports.map { it.wire })

    /** The member [name] when it is a string; JSON `null` and every other type read as absent. */
    private fun JSONObject.string(name: String): String? = opt(name) as? String

    /** The member [name] when it is a JSON integer that fits a `Long`. */
    private fun JSONObject.integer(name: String): Long? = when (val value = opt(name)) {
        is Int -> value.toLong()
        is Long -> value
        else -> null
    }

    private fun reject(problem: Problem): Nothing = throw Rejected(problem)

    /** Carries a broken member out of a reply's reader; no stack trace, it is not an error. */
    private class Rejected(val problem: Problem) : Exception(null, null, false, false)
}
