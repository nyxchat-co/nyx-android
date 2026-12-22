package com.nyx.nyxchat.domain.attachment.repository

import com.nyx.nyxchat.domain.attachment.model.PeerAttachmentSupport
import kotlinx.coroutines.flow.Flow
import org.json.JSONObject

/**
 * What a whistle thread's attachments go by (`docs/protocols/attachments.md`), per thread: what its
 * organisation takes from the source, and whether the source has sent an image there yet.
 *
 * What the organisation takes is one record per thread, `whistle_features`: whether it lists
 * `attachments/1`, its `receive` kinds and its `max_bytes`. The accept fills it ([storeFromAccept]);
 * it goes with its conversation. Reads give it as a [PeerAttachmentSupport]:
 * [PeerAttachmentSupport.Unknown] while nothing is stored (a thread still pending),
 * [PeerAttachmentSupport.Unsupported] when the organisation lists no `attachments/1`, and
 * [PeerAttachmentSupport.Supported] with its kinds and size otherwise.
 */
interface WhistleAttachmentsRepository {

    /** What [conversationId]'s organisation takes, now and on every change. */
    fun observeSupport(conversationId: String): Flow<PeerAttachmentSupport>

    /** What [conversationId]'s organisation takes now. */
    suspend fun support(conversationId: String): PeerAttachmentSupport

    /**
     * Records what the accept that bound [conversationId]'s thread DID says: its `features` and
     * `attachments` members, read by the rules of a features body. An accept that lists no
     * `attachments/1`, or whose members break those rules, records that the organisation takes none.
     * Other members of [acceptBody] are ignored.
     */
    suspend fun storeFromAccept(conversationId: String, acceptBody: JSONObject)

    /**
     * Whether this device has sent an image in [conversationId] yet, in any state: the warning of
     * the attachments protocol comes before the first one.
     */
    suspend fun hasSentImage(conversationId: String): Boolean
}
