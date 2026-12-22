package com.nyx.nyxchat.data.attachments.control

import com.nyx.nyxchat.data.attachments.transfer.BlobTarget
import com.nyx.nyxchat.data.attachments.transfer.BlobTransport
import com.nyx.nyxchat.data.whistle.ControlReply
import com.nyx.nyxchat.data.whistle.WhistleControl
import com.nyx.nyxchat.domain.websocket.model.ControlResult
import com.nyx.nyxchat.domain.websocket.model.MediatorFeature
import com.nyx.nyxchat.domain.websocket.model.NackCode
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * [WhistleBlobControl] (`docs/protocols/attachments.md`): the `blob-*` requests of a whistle account
 * go to [WhistleControl], the account's own link, with the organisation as `target`; the answers
 * are read as the main account's are ([BlobGrantCodec]); the two-connection rule is the account's.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class WhistleBlobControlTest {

    private companion object {
        const val WHISTLE_DID = "did:peer:2.EzWhistleOwnAccount"
        const val OPENER_DID = "did:peer:2.EzOpener"
        const val THREAD_DID = "did:peer:2.EzThread"
        const val BLOB = "0m2JeFP9JgrI1NtrYYWwSg"
        const val HANDLE = "Zq3k_9LmNoPqRsTuVwXy12"
        const val TOKEN = "ls4mZPN6trddg7k7TcC_39Rly5d0VH5zWJ1BNJo8lEo"
        const val CT_SIZE = 483_528L
        const val TYPE_UPLOAD = "https://didcomm.org/navia/1.0/blob-upload"
        const val TYPE_DOWNLOAD = "https://didcomm.org/navia/1.0/blob-download"
        const val TYPE_DELETE = "https://didcomm.org/navia/1.0/blob-delete"
        const val TYPE_UPLOAD_GRANT = "https://didcomm.org/navia/1.0/blob-upload-grant"
        const val TYPE_DOWNLOAD_GRANT = "https://didcomm.org/navia/1.0/blob-download-grant"
        const val TYPE_DELETED = "https://didcomm.org/navia/1.0/blob-deleted"
    }

    private class Asked(val whistleDid: String, val type: String, val requires: Set<MediatorFeature>, val members: JSONObject)

    private class FakeControl : WhistleControl {
        val asked = mutableListOf<Asked>()
        val answers = ArrayDeque<ControlReply>()
        override val authentications: SharedFlow<String> = MutableSharedFlow()

        override suspend fun request(whistleDid: String, type: String, requires: Set<MediatorFeature>, members: org.json.JSONObject, timeoutMs: Long): ControlReply {
            asked += Asked(whistleDid, type, requires, JSONObject(members.toString()))
            return answers.removeFirst()
        }
    }

    private val control = FakeControl()
    private val judge = BlobFeatureJudge()
    private var target: String? = OPENER_DID
    private var open = true

    private fun blobControl() = WhistleBlobControl(WHISTLE_DID, { open }, { target }, control, judge, timeoutMs = 1_000)

    private fun uploadGrant() = JSONObject()
        .put("blob", BLOB).put("transport", "relay").put("url", "/blob/v1/$HANDLE").put("token", TOKEN)
        .put("valid_for", 86_400).put("retention_days", 30)

    private fun downloadGrant() = JSONObject()
        .put("blob", BLOB).put("transport", "relay").put("url", "/blob/v1/$HANDLE").put("token", TOKEN)
        .put("ct_size", CT_SIZE).put("valid_for", 1_800).put("expires_in", 86_400)

    private fun replied(type: String, body: JSONObject, connection: Int = 1) = ControlReply(ControlResult.Replied(type, body.toString()), connection)

    private fun failure(result: BlobControlResult<*>) = (result as BlobControlResult.Failed).failure

    // what is asked, and where

    @Test
    fun `should ask an upload grant on the account's own link, for blob_1, with the organisation as target`() = runBlocking {
        control.answers += replied(TYPE_UPLOAD_GRANT, uploadGrant())

        val result = blobControl().requestUpload(CT_SIZE, listOf(BlobTransport.RELAY))

        val asked = control.asked.single()
        assertEquals(WHISTLE_DID, asked.whistleDid)
        assertEquals(TYPE_UPLOAD, asked.type)
        assertEquals(setOf(MediatorFeature.BLOB), asked.requires)
        assertEquals(OPENER_DID, asked.members.getString("target"))
        assertEquals(CT_SIZE, asked.members.getLong("ct_size"))
        assertEquals("relay", asked.members.getJSONArray("transports").getString(0))
        val grant = (result as BlobControlResult.Success).value
        assertEquals(BLOB, grant.blobId)
        val relay = grant.target as BlobTarget.Relay
        assertEquals(HANDLE, relay.handle)
        assertEquals(TOKEN, relay.token)
    }

    @Test
    fun `should name the thread DID once the thread has one, read at each request`() = runBlocking {
        control.answers += replied(TYPE_DOWNLOAD_GRANT, downloadGrant())
        control.answers += replied(TYPE_DOWNLOAD_GRANT, downloadGrant())
        val blobControl = blobControl()

        blobControl.requestDownload(BLOB, CT_SIZE, listOf(BlobTransport.RELAY))
        target = THREAD_DID
        blobControl.requestDownload(BLOB, CT_SIZE, listOf(BlobTransport.RELAY))

        assertEquals(listOf(OPENER_DID, THREAD_DID), control.asked.map { it.members.getString("target") })
        assertEquals(BLOB, control.asked[0].members.getString("blob"))
    }

    @Test
    fun `should send nothing for an upload or a download when the thread has no organisation`() = runBlocking {
        target = null

        val upload = blobControl().requestUpload(CT_SIZE, listOf(BlobTransport.RELAY))
        val download = blobControl().requestDownload(BLOB, CT_SIZE, listOf(BlobTransport.RELAY))

        assertEquals(BlobControlFailure.InvalidRequest, failure(upload))
        assertEquals(BlobControlFailure.InvalidRequest, failure(download))
        assertTrue(control.asked.isEmpty())
    }

    @Test
    fun `should ask nothing of the link for a whistle that is closed, whatever the request`() = runBlocking {
        // Given - the whistle was closed, and the link of its account retired
        open = false

        // When
        val upload = blobControl().requestUpload(CT_SIZE, listOf(BlobTransport.RELAY))
        val download = blobControl().requestDownload(BLOB, CT_SIZE, listOf(BlobTransport.RELAY))
        val delete = blobControl().delete(BLOB)

        // Then - each is refused on the device: no call reached the link, which would have made it anew and dialled as the closed account
        assertEquals(BlobControlFailure.InvalidRequest, failure(upload))
        assertEquals(BlobControlFailure.InvalidRequest, failure(download))
        assertEquals(BlobControlFailure.InvalidRequest, failure(delete))
        assertTrue(control.asked.isEmpty())
    }

    @Test
    fun `should read whether the whistle is open at each request, so one closed meanwhile is refused`() = runBlocking {
        control.answers += replied(TYPE_DELETED, JSONObject().put("blob", BLOB))
        val blobControl = blobControl()

        val first = blobControl.delete(BLOB)
        open = false
        val second = blobControl.delete(BLOB)

        assertTrue(first is BlobControlResult.Success)
        assertEquals(BlobControlFailure.InvalidRequest, failure(second))
        assertEquals(1, control.asked.size)
    }

    @Test
    fun `should delete a blob on the link with no target`() = runBlocking {
        control.answers += replied(TYPE_DELETED, JSONObject().put("blob", BLOB))

        val result = blobControl().delete(BLOB)

        assertTrue(result is BlobControlResult.Success)
        val asked = control.asked.single()
        assertEquals(TYPE_DELETE, asked.type)
        assertEquals(BLOB, asked.members.getString("blob"))
        assertTrue(!asked.members.has("target"))
    }

    @Test
    fun `should refuse a request that breaks the shape before it reaches the link`() = runBlocking {
        val tooSmall = blobControl().requestUpload(10, listOf(BlobTransport.RELAY))
        val badBlob = blobControl().delete("not-a-blob")

        assertEquals(BlobControlFailure.InvalidRequest, failure(tooSmall))
        assertEquals(BlobControlFailure.InvalidRequest, failure(badBlob))
        assertTrue(control.asked.isEmpty())
    }

    // what comes back

    @Test
    fun `should read a refusal as the mediator's code, with its wait`() = runBlocking {
        control.answers += ControlReply(ControlResult.Nacked(NackCode.RATE_LIMITED, 3_600), 1)

        val result = blobControl().requestUpload(CT_SIZE, listOf(BlobTransport.RELAY))

        assertEquals(BlobControlFailure.Refused(NackCode.RATE_LIMITED, 3_600), failure(result))
    }

    @Test
    fun `should read a reply of another type as a bad reply`() = runBlocking {
        control.answers += replied(TYPE_DOWNLOAD_GRANT, uploadGrant())

        val result = blobControl().requestUpload(CT_SIZE, listOf(BlobTransport.RELAY))

        assertTrue(failure(result) is BlobControlFailure.BadReply)
    }

    @Test
    fun `should tell an unanswered request from a connection that was lost under it`() = runBlocking {
        control.answers += ControlReply(ControlResult.TimedOut, 1)
        control.answers += ControlReply(ControlResult.ConnectionLost, 1)

        assertEquals(BlobControlFailure.Unanswered(connectionLost = false), failure(blobControl().delete(BLOB)))
        assertEquals(BlobControlFailure.Unanswered(connectionLost = true), failure(blobControl().delete(BLOB)))
    }

    @Test
    fun `should pass on why a request was not sent`() = runBlocking {
        control.answers += ControlReply(ControlResult.NotSent(ControlResult.NotSent.Reason.NOT_CONNECTED), 0)

        val result = blobControl().delete(BLOB)

        assertEquals(BlobControlFailure.NotSent(ControlResult.NotSent.Reason.NOT_CONNECTED), failure(result))
    }

    // the two-connection rule

    @Test
    fun `should fail for good only when two connections in a row lack blob_1`() = runBlocking {
        control.answers += ControlReply(ControlResult.NotSent(ControlResult.NotSent.Reason.FEATURE_NOT_LISTED), 1)
        control.answers += ControlReply(ControlResult.NotSent(ControlResult.NotSent.Reason.FEATURE_NOT_LISTED), 1)
        control.answers += ControlReply(ControlResult.NotSent(ControlResult.NotSent.Reason.FEATURE_NOT_LISTED), 2)
        val blobControl = blobControl()

        // The same connection twice is still one connection
        assertEquals(BlobControlFailure.FeatureMissing(permanent = false), failure(blobControl.delete(BLOB)))
        assertEquals(BlobControlFailure.FeatureMissing(permanent = false), failure(blobControl.delete(BLOB)))
        assertEquals(BlobControlFailure.FeatureMissing(permanent = true), failure(blobControl.delete(BLOB)))
    }

    @Test
    fun `should break the run of lacking connections when one serves a request`() = runBlocking {
        control.answers += ControlReply(ControlResult.NotSent(ControlResult.NotSent.Reason.FEATURE_NOT_LISTED), 1)
        control.answers += replied(TYPE_DELETED, JSONObject().put("blob", BLOB), connection = 2)
        control.answers += ControlReply(ControlResult.NotSent(ControlResult.NotSent.Reason.FEATURE_NOT_LISTED), 3)
        val blobControl = blobControl()

        blobControl.delete(BLOB)
        blobControl.delete(BLOB)

        assertEquals(BlobControlFailure.FeatureMissing(permanent = false), failure(blobControl.delete(BLOB)))
    }
}
