package com.nyx.nyxchat.data.attachments.control

import com.nyx.nyxchat.BuildConfig
import com.nyx.nyxchat.constants.AppConstants
import com.nyx.nyxchat.data.attachments.control.BlobControlFailure.BadReply.Problem
import com.nyx.nyxchat.data.attachments.transfer.BlobTarget
import com.nyx.nyxchat.data.attachments.transfer.BlobTransport
import com.nyx.nyxchat.data.navia.NaviaClosedException
import com.nyx.nyxchat.data.navia.NaviaManager
import com.nyx.nyxchat.data.websocket.WebSocketManager
import com.nyx.nyxchat.data.websocket.control.ControlCorrelator
import com.nyx.nyxchat.data.websocket.control.MediatorControlClient
import com.nyx.nyxchat.data.websocket.control.MediatorSession
import com.nyx.nyxchat.domain.repository.MediatorDidRepository
import com.nyx.nyxchat.domain.websocket.model.ControlResult.NotSent.Reason
import com.nyx.nyxchat.domain.websocket.model.FrameTooLargeException
import com.nyx.nyxchat.domain.websocket.model.MediatorFeature
import com.nyx.nyxchat.domain.websocket.model.NackCode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.doSuspendableAnswer
import org.mockito.kotlin.doThrow
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLog
import java.util.UUID

/**
 * Tests for [BlobControl] (`docs/protocols/attachments.md`, "Mediator control frames and transport"): the three request bodies as the protocol writes
 * them, sent only on a connection whose session lists `blob/1` and under a fresh id per attempt;
 * the strict reading of the three replies; every NACK code and every [com.nyx.nyxchat.domain.websocket.model.ControlResult]
 * mapped to a [BlobControlFailure]; the two-connection rule; and nothing of a grant in a log line
 * or a string.
 *
 * The control plane is real ([MediatorControlClient] over a [ControlCorrelator]); Navia's pack
 * and the socket write are mocked, as in `MediatorControlClientTest`. Robolectric supplies the real
 * `org.json`.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class BlobControlTest {

    private companion object {
        const val SOCKET_DID = "did:peer:2.EzSocketDid"
        const val NONCE = "nxOV5L-Q5IU1RQVVwZqaVg"
        const val PACKED = "packed-control-frame"
        const val MEDIATOR = "https://mediator.nyxchat.co"

        const val TYPE_UPLOAD = "https://didcomm.org/navia/1.0/blob-upload"
        const val TYPE_DOWNLOAD = "https://didcomm.org/navia/1.0/blob-download"
        const val TYPE_DELETE = "https://didcomm.org/navia/1.0/blob-delete"
        const val TYPE_UPLOAD_GRANT = "https://didcomm.org/navia/1.0/blob-upload-grant"
        const val TYPE_DOWNLOAD_GRANT = "https://didcomm.org/navia/1.0/blob-download-grant"
        const val TYPE_DELETED = "https://didcomm.org/navia/1.0/blob-deleted"

        const val BLOB = "0m2JeFP9JgrI1NtrYYWwSg"
        const val OTHER_BLOB = "iy7Z1u_E9jHEhjwiMU7tpg"
        const val HANDLE = "Zq3k_9LmNoPqRsTuVwXy12"
        const val TOKEN = "ls4mZPN6trddg7k7TcC_39Rly5d0VH5zWJ1BNJo8lEo"
        const val CT_SIZE = 483_528L

        val RELAY_ONLY = listOf(BlobTransport.RELAY)

        const val RAW_OPEN = "<raw:"
        const val RAW_CLOSE = ":raw>"
    }

    private val naviaManager: NaviaManager = mock()
    private val mediatorDidRepository: MediatorDidRepository = mock()
    private val webSocketManager: WebSocketManager = mock()
    private val correlator = ControlCorrelator()
    private var sessionClosing = false

    private val controlClient = MediatorControlClient(
        correlator = correlator,
        webSocketManager = dagger.Lazy { webSocketManager },
        naviaManager = naviaManager,
        mediatorDidRepository = mediatorDidRepository,
        lockDeadlineCheck = { sessionClosing },
    )

    /** The plaintexts handed to Navia's pack, in order. */
    private val packed = mutableListOf<JSONObject>()

    private var connectionId = 0

    private fun TestScope.blobControl() = BlobControl(controlClient, backgroundScope)

    /** A new authenticated connection whose session lists [features], or that has no session; the pack and the write succeed. */
    private suspend fun TestScope.connect(features: Set<MediatorFeature>? = setOf(MediatorFeature.BLOB)) {
        if (connectionId > 0) correlator.onConnectionEnded(connectionId)
        connectionId += 2
        correlator.onAuthenticated(connectionId, features?.let { MediatorSession(nonce = NONCE, features = it) })
        // doReturn and doAnswer, so a stub that throws from an earlier step is never run here
        doReturn(SOCKET_DID).whenever(mediatorDidRepository).getOwnMediatorDid()
        doAnswer { invocation ->
            JSONObject(invocation.getArgument<String>(0)).also { packed += it }
            PACKED
        }.whenever(naviaManager).packDirectIfOpen(any(), any(), any())
        doReturn(true).whenever(webSocketManager).sendOnConnection(any(), any())
        runCurrent()
    }

    private fun lastId(): String = packed.last().getString("id")

    private fun lastBody(): JSONObject = packed.last().getJSONObject("body")

    /** Starts [block] and runs it up to its wait for the answer. */
    private fun <T> TestScope.started(block: suspend () -> T) = async { block() }.also { runCurrent() }

    /**
     * The mediator answers the last request with a content reply of [type] whose body is [body]
     * plus its `request_id`. A string member written as [raw] goes into the text as the number it
     * spells, as Android's org.json writes a whole double such as `30.0` as `30`.
     */
    private fun TestScope.reply(type: String, body: JSONObject) {
        val text = JSONObject(body.toString()).put("request_id", lastId()).toString().replace("\"$RAW_OPEN", "").replace("$RAW_CLOSE\"", "")
        correlator.onReply(connectionId, lastId(), type, text)
        runCurrent()
    }

    private fun raw(number: String) = "$RAW_OPEN$number$RAW_CLOSE"

    private fun TestScope.nack(code: NackCode, retryAfter: Long? = null) {
        correlator.onNack(connectionId, listOf(lastId()), code, retryAfter)
        runCurrent()
    }

    private fun relayUploadGrant() = JSONObject()
        .put("blob", BLOB)
        .put("transport", "relay")
        .put("url", "/blob/v1/$HANDLE")
        .put("token", TOKEN)
        .put("valid_for", 86_400)
        .put("retention_days", 30)

    private fun relayDownloadGrant() = JSONObject()
        .put("blob", BLOB)
        .put("transport", "relay")
        .put("url", "/blob/v1/$HANDLE")
        .put("token", TOKEN)
        .put("ct_size", CT_SIZE)
        .put("valid_for", 1_800)
        .put("expires_in", 86_400)

    private fun failure(result: BlobControlResult<*>): BlobControlFailure = (result as BlobControlResult.Failed).failure

    private suspend fun verifyNothingPackedOrWritten() {
        verify(naviaManager, never()).packDirectIfOpen(any(), any(), any())
        verify(webSocketManager, never()).sendOnConnection(any(), any())
    }

    // the requests

    @Test
    fun `should send blob-upload with the session, ct_size and transports only, from the socket DID to the mediator`() = runTest {
        val control = blobControl()
        connect()

        started { control.requestUpload(CT_SIZE, RELAY_ONLY) }

        val message = packed.single()
        assertEquals(TYPE_UPLOAD, message.getString("type"))
        assertEquals(SOCKET_DID, message.getString("from"))
        assertEquals(listOf(BuildConfig.FIXED_MEDIATOR_DID), message.getJSONArray("to").let { to -> List(to.length()) { to.getString(it) } })
        assertEquals(4, UUID.fromString(message.getString("id")).version())
        val body = message.getJSONObject("body")
        assertEquals(setOf("session", "ct_size", "transports"), body.keys().asSequence().toSet())
        assertEquals(NONCE, body.getString("session"))
        assertEquals(CT_SIZE, body.getLong("ct_size"))
        assertEquals("""["relay"]""", body.getJSONArray("transports").toString())
        verify(webSocketManager).sendOnConnection(connectionId, PACKED)
    }

    @Test
    fun `should list only the relay for a whistle upload`() = runTest {
        val control = blobControl()
        connect()

        started { control.requestUpload(CT_SIZE, RELAY_ONLY) }

        assertEquals("""["relay"]""", lastBody().getJSONArray("transports").toString())
    }

    @Test
    fun `should send blob-download with the session, the blob and transports only`() = runTest {
        val control = blobControl()
        connect()

        started { control.requestDownload(BLOB, CT_SIZE, RELAY_ONLY) }

        assertEquals(TYPE_DOWNLOAD, packed.single().getString("type"))
        assertEquals(setOf("session", "blob", "transports"), lastBody().keys().asSequence().toSet())
        assertEquals(BLOB, lastBody().getString("blob"))
        assertEquals("""["relay"]""", lastBody().getJSONArray("transports").toString())
    }

    @Test
    fun `should send blob-delete with the session and the blob only`() = runTest {
        val control = blobControl()
        connect()

        started { control.delete(BLOB) }

        assertEquals(TYPE_DELETE, packed.single().getString("type"))
        assertEquals(setOf("session", "blob"), lastBody().keys().asSequence().toSet())
        assertEquals(BLOB, lastBody().getString("blob"))
    }

    @Test
    fun `should mint a fresh id for every attempt`() = runTest {
        val control = blobControl()
        connect()

        started { control.requestUpload(CT_SIZE, RELAY_ONLY) }
        val first = lastId()
        nack(NackCode.REPLAYED)
        started { control.requestUpload(CT_SIZE, RELAY_ONLY) }
        val second = lastId()

        assertNotEquals(first, second)
        assertEquals(4, UUID.fromString(second).version())
    }

    @Test
    fun `should send nothing for a request that breaks §4_7`() = runTest {
        val control = blobControl()
        connect()

        listOf(
            control.requestUpload(87, RELAY_ONLY),
            control.requestUpload(104_883_273, RELAY_ONLY),
            control.requestUpload(CT_SIZE, emptyList()),
            control.requestUpload(CT_SIZE, listOf(BlobTransport.RELAY, BlobTransport.RELAY)),
            control.requestDownload("not-a-blob", CT_SIZE, RELAY_ONLY),
            control.requestDownload("0m2JeFP9JgrI1NtrYYWwSh", CT_SIZE, RELAY_ONLY),
            control.requestDownload(BLOB, 87, RELAY_ONLY),
            control.requestDownload(BLOB, CT_SIZE, emptyList()),
            control.delete(BLOB.dropLast(1)),
        ).forEach { assertEquals(BlobControlFailure.InvalidRequest, failure(it)) }

        verifyNothingPackedOrWritten()
    }

    @Test
    fun `should send the smallest and the largest object size`() = runTest {
        val control = blobControl()
        connect()

        started { control.requestUpload(88, RELAY_ONLY) }
        started { control.requestUpload(104_883_272, RELAY_ONLY) }

        assertEquals(listOf(88L, 104_883_272L), packed.map { it.getJSONObject("body").getLong("ct_size") })
    }

    // the blob/1 gate

    @Test
    fun `should send nothing without a connection`() = runTest {
        val control = blobControl()

        assertEquals(BlobControlFailure.NotSent(Reason.NOT_CONNECTED), failure(control.requestUpload(CT_SIZE, RELAY_ONLY)))
        verifyNothingPackedOrWritten()
    }

    @Test
    fun `should send nothing on a connection whose AUTH ACK carried no session, an old mediator`() = runTest {
        val control = blobControl()
        connect(features = null)

        assertEquals(BlobControlFailure.FeatureMissing(permanent = false), failure(control.requestUpload(CT_SIZE, RELAY_ONLY)))
        assertEquals(BlobControlFailure.FeatureMissing(permanent = false), failure(control.requestDownload(BLOB, CT_SIZE, RELAY_ONLY)))
        assertEquals(BlobControlFailure.FeatureMissing(permanent = false), failure(control.delete(BLOB)))
        verifyNothingPackedOrWritten()
    }

    @Test
    fun `should send nothing on a session that lists no feature, as today's production does, or lists others`() = runTest {
        val control = blobControl()
        connect(features = emptySet())
        assertEquals(BlobControlFailure.FeatureMissing(permanent = false), failure(control.requestUpload(CT_SIZE, RELAY_ONLY)))

        connect(features = setOf(MediatorFeature.PUSH, MediatorFeature.CALL, MediatorFeature.ICE_SERVERS))
        assertTrue(failure(control.requestDownload(BLOB, CT_SIZE, RELAY_ONLY)) is BlobControlFailure.FeatureMissing)

        verifyNothingPackedOrWritten()
    }

    // the two-connection rule

    @Test
    fun `should fail for good only once two connections in a row lacked blob 1`() = runTest {
        val control = blobControl()

        connect(features = emptySet())
        val first = failure(control.requestUpload(CT_SIZE, RELAY_ONLY))
        connect(features = null)
        val second = failure(control.requestUpload(CT_SIZE, RELAY_ONLY))

        assertEquals(BlobControlFailure.FeatureMissing(permanent = false), first)
        assertEquals(BlobRetry.NEXT_CONNECTION, first.retry)
        assertEquals(BlobControlFailure.FeatureMissing(permanent = true), second)
        assertEquals(BlobRetry.NEVER, second.retry)
    }

    @Test
    fun `should count a connection once, however often it is asked`() = runTest {
        val control = blobControl()
        connect(features = emptySet())

        val failures = List(3) { failure(control.requestUpload(CT_SIZE, RELAY_ONLY)) }

        assertEquals(List(3) { BlobControlFailure.FeatureMissing(permanent = false) }, failures)
    }

    @Test
    fun `should start counting again after a connection that lists blob 1, even one it never sent on`() = runTest {
        val control = blobControl()

        connect(features = emptySet())
        control.requestUpload(CT_SIZE, RELAY_ONLY)
        connect(features = setOf(MediatorFeature.BLOB))
        connect(features = emptySet())

        assertEquals(BlobControlFailure.FeatureMissing(permanent = false), failure(control.requestUpload(CT_SIZE, RELAY_ONLY)))
    }

    @Test
    fun `should count the connections it saw before the first request`() = runTest {
        val control = blobControl()

        connect(features = emptySet())
        connect(features = emptySet())

        assertEquals(BlobControlFailure.FeatureMissing(permanent = true), failure(control.delete(BLOB)))
    }

    @Test
    fun `should read a plain ACK as a mediator that does not serve the type, and count its connection as lacking blob 1`() = runTest {
        val control = blobControl()

        connect()
        val first = started { control.requestUpload(CT_SIZE, RELAY_ONLY) }
        correlator.onAck(connectionId, listOf(lastId()))
        runCurrent()
        connect()
        val second = started { control.requestDownload(BLOB, CT_SIZE, RELAY_ONLY) }
        correlator.onAck(connectionId, listOf(lastId()))
        runCurrent()

        assertEquals(BlobControlFailure.FeatureMissing(permanent = false), failure(first.await()))
        assertEquals(BlobControlFailure.FeatureMissing(permanent = true), failure(second.await()))
    }

    @Test
    fun `should not count a connection that served a grant`() = runTest {
        val control = blobControl()

        connect(features = emptySet())
        connect()
        val granted = started { control.requestUpload(CT_SIZE, RELAY_ONLY) }
        reply(TYPE_UPLOAD_GRANT, relayUploadGrant())
        connect(features = emptySet())

        assertTrue(granted.await() is BlobControlResult.Success)
        assertEquals(BlobControlFailure.FeatureMissing(permanent = false), failure(control.requestUpload(CT_SIZE, RELAY_ONLY)))
    }

    // the replies

    @Test
    fun `should read a relay upload grant, its handle from the relay path and its token`() = runTest {
        val control = blobControl()
        connect()

        val request = started { control.requestUpload(CT_SIZE, RELAY_ONLY) }
        reply(TYPE_UPLOAD_GRANT, relayUploadGrant())

        val grant = (request.await() as BlobControlResult.Success).value
        val target = grant.target as BlobTarget.Relay
        assertEquals(HANDLE, target.handle)
        assertEquals(TOKEN, target.token)
        assertEquals(86_400L, grant.validForSeconds)
    }

    @Test
    fun `should read a relay download grant`() = runTest {
        val control = blobControl()
        connect()

        val relay = started { control.requestDownload(BLOB, CT_SIZE, RELAY_ONLY) }
        reply(TYPE_DOWNLOAD_GRANT, relayDownloadGrant())

        val relayGrant = (relay.await() as BlobControlResult.Success).value
        assertEquals(BLOB, relayGrant.blobId)
        assertEquals(CT_SIZE, relayGrant.ciphertextSize)
        assertEquals(HANDLE, (relayGrant.target as BlobTarget.Relay).handle)
        assertEquals(1_800L, relayGrant.validForSeconds)
        assertEquals(86_400L, relayGrant.expiresInSeconds)
    }

    @Test
    fun `should read blob-deleted for the blob it deleted`() = runTest {
        val control = blobControl()
        connect()

        val request = started { control.delete(BLOB) }
        reply(TYPE_DELETED, JSONObject().put("blob", BLOB))

        assertEquals(BlobControlResult.Success(Unit), request.await())
    }

    @Test
    fun `should refuse a reply of another type`() = runTest {
        val control = blobControl()
        connect()

        val upload = started { control.requestUpload(CT_SIZE, RELAY_ONLY) }
        reply(TYPE_DOWNLOAD_GRANT, relayUploadGrant())
        val delete = started { control.delete(BLOB) }
        reply("https://didcomm.org/navia/1.0/ice-servers", JSONObject().put("blob", BLOB))

        assertEquals(BlobControlFailure.BadReply(Problem.TYPE), failure(upload.await()))
        assertEquals(BlobControlFailure.BadReply(Problem.TYPE), failure(delete.await()))
    }

    @Test
    fun `should refuse a reply body that is not a JSON object`() = runTest {
        val control = blobControl()
        connect()

        val request = started { control.requestUpload(CT_SIZE, RELAY_ONLY) }
        correlator.onReply(connectionId, lastId(), TYPE_UPLOAD_GRANT, "[\"request_id\"]")
        runCurrent()

        assertEquals(BlobControlFailure.BadReply(Problem.BODY), failure(request.await()))
    }

    /** Asks for an upload over [transports] and answers with [grant]; the failure it came to. */
    private suspend fun TestScope.uploadAnswered(control: BlobControl, grant: JSONObject, transports: List<BlobTransport> = RELAY_ONLY): BlobControlFailure {
        val request = started { control.requestUpload(CT_SIZE, transports) }
        reply(TYPE_UPLOAD_GRANT, grant)
        return failure(request.await())
    }

    @Test
    fun `should refuse an upload grant that breaks §4_7, naming the member`() = runTest {
        val control = blobControl()
        connect()

        val cases = listOf(
            relayUploadGrant().apply { remove("blob") } to Problem.BLOB,
            relayUploadGrant().put("blob", JSONObject.NULL) to Problem.BLOB,
            relayUploadGrant().put("blob", BLOB.dropLast(1)) to Problem.BLOB,
            relayUploadGrant().put("blob", "0m2JeFP9JgrI1NtrYYWwSh") to Problem.BLOB,
            relayUploadGrant().put("blob", 12) to Problem.BLOB,
            relayUploadGrant().apply { remove("transport") } to Problem.TRANSPORT,
            relayUploadGrant().put("transport", "gcs") to Problem.TRANSPORT,
            relayUploadGrant().put("transport", "RELAY") to Problem.TRANSPORT,
            relayUploadGrant().put("transport", "s3") to Problem.TRANSPORT,
            relayUploadGrant().apply { remove("url") } to Problem.URL,
            relayUploadGrant().put("url", "https://evil.example/blob/v1/$HANDLE") to Problem.URL,
            relayUploadGrant().put("url", "http://mediator.nyxchat.co/blob/v1/$HANDLE") to Problem.URL,
            relayUploadGrant().put("url", "https://storage.googleapis.com/upload/storage/v1/b/nyx-blobs/o?uploadType=resumable") to Problem.URL,
            relayUploadGrant().put("valid_for", 0) to Problem.VALIDITY,
            relayUploadGrant().put("valid_for", -1) to Problem.VALIDITY,
            relayUploadGrant().put("valid_for", 604_801) to Problem.VALIDITY,
            relayUploadGrant().put("valid_for", "120") to Problem.VALIDITY,
            relayUploadGrant().put("valid_for", 120.5) to Problem.VALIDITY,
            relayUploadGrant().apply { remove("valid_for") } to Problem.VALIDITY,
            relayUploadGrant().apply { remove("retention_days") } to Problem.VALIDITY,
            relayUploadGrant().put("retention_days", 0) to Problem.VALIDITY,
            relayUploadGrant().put("retention_days", raw("30.0")) to Problem.VALIDITY,
            relayUploadGrant().put("valid_for", raw("1e3")) to Problem.VALIDITY,
        )
        cases.forEach { (grant, problem) ->
            assertEquals(grant.toString(), BlobControlFailure.BadReply(problem), uploadAnswered(control, grant))
        }
    }

    @Test
    fun `should refuse a grant for the retired gcs transport`() = runTest {
        val control = blobControl()
        connect()

        assertEquals(BlobControlFailure.BadReply(Problem.TRANSPORT), uploadAnswered(control, relayUploadGrant().put("transport", "gcs")))
    }

    @Test
    fun `should refuse a relay grant whose url is anything but the relay path, or whose token is not 32 bytes`() = runTest {
        val control = blobControl()
        connect()

        val cases = listOf(
            relayUploadGrant().put("url", "$MEDIATOR/blob/v1/$HANDLE") to Problem.URL,
            relayUploadGrant().put("url", "https://evil.example/blob/v1/$HANDLE") to Problem.URL,
            relayUploadGrant().put("url", "/blob/v1/${HANDLE.drop(1)}") to Problem.URL,
            relayUploadGrant().put("url", "/blob/v1/$HANDLE?x=1") to Problem.URL,
            relayUploadGrant().put("url", "/blob/v1/../orgs/abcdefghijklmn") to Problem.URL,
            relayUploadGrant().apply { remove("token") } to Problem.TOKEN,
            relayUploadGrant().put("token", TOKEN.dropLast(1)) to Problem.TOKEN,
            relayUploadGrant().put("token", TOKEN.dropLast(1) + "p") to Problem.TOKEN,
            relayUploadGrant().put("token", "${TOKEN.dropLast(2)}\r\n") to Problem.TOKEN,
        )
        cases.forEach { (grant, problem) ->
            assertEquals(grant.toString(), BlobControlFailure.BadReply(problem), uploadAnswered(control, grant, RELAY_ONLY))
        }
    }

    @Test
    fun `should refuse a download grant for another blob, another size or an expiry that is not whole days`() = runTest {
        val control = blobControl()
        connect()

        val cases = listOf(
            relayDownloadGrant().put("blob", OTHER_BLOB) to Problem.BLOB,
            relayDownloadGrant().put("url", "https://storage.googleapis.com/nyx-blobs/b/$BLOB?X-Goog-Algorithm=GOOG4-RSA-SHA256") to Problem.URL,
            relayDownloadGrant().put("ct_size", CT_SIZE + 1) to Problem.CIPHERTEXT_SIZE,
            relayDownloadGrant().put("ct_size", raw("$CT_SIZE.0")) to Problem.CIPHERTEXT_SIZE,
            relayDownloadGrant().apply { remove("ct_size") } to Problem.CIPHERTEXT_SIZE,
            relayDownloadGrant().put("expires_in", 86_401) to Problem.VALIDITY,
            relayDownloadGrant().put("expires_in", -86_400) to Problem.VALIDITY,
            relayDownloadGrant().apply { remove("expires_in") } to Problem.VALIDITY,
            relayDownloadGrant().put("valid_for", 0) to Problem.VALIDITY,
            relayDownloadGrant().apply { remove("token") } to Problem.TOKEN,
        )
        cases.forEach { (grant, problem) ->
            val request = started { control.requestDownload(BLOB, CT_SIZE, RELAY_ONLY) }
            reply(TYPE_DOWNLOAD_GRANT, grant)
            assertEquals(grant.toString(), BlobControlFailure.BadReply(problem), failure(request.await()))
        }
    }

    @Test
    fun `should accept a download grant whose blob expires within the day`() = runTest {
        val control = blobControl()
        connect()

        val request = started { control.requestDownload(BLOB, CT_SIZE, RELAY_ONLY) }
        reply(TYPE_DOWNLOAD_GRANT, relayDownloadGrant().put("expires_in", 0))

        assertEquals(0L, (request.await() as BlobControlResult.Success).value.expiresInSeconds)
    }

    @Test
    fun `should refuse blob-deleted for another blob`() = runTest {
        val control = blobControl()
        connect()

        val request = started { control.delete(BLOB) }
        reply(TYPE_DELETED, JSONObject().put("blob", OTHER_BLOB))

        assertEquals(BlobControlFailure.BadReply(Problem.BLOB), failure(request.await()))
    }

    // NACK codes

    @Test
    fun `should map every NACK code, with its retry, and read not_callable as unavailable`() = runTest {
        val control = blobControl()
        connect()

        NackCode.entries.forEach { code ->
            val retryAfter = if (code.mayCarryRetryAfter) 30L else null
            val request = started { control.requestDownload(BLOB, CT_SIZE, RELAY_ONLY) }
            nack(code, retryAfter)

            val expected = if (code == NackCode.NOT_CALLABLE) NackCode.UNAVAILABLE else code
            assertEquals(code.wire, BlobControlFailure.Refused(expected, retryAfter), failure(request.await()))
        }
    }

    @Test
    fun `should tell the caller what each NACK code means for the item`() {
        val expected = mapOf(
            NackCode.INVALID to BlobRetry.NEVER,
            NackCode.STALE_SESSION to BlobRetry.NEXT_CONNECTION,
            NackCode.REPLAYED to BlobRetry.LATER,
            NackCode.FORBIDDEN to BlobRetry.NEVER,
            NackCode.TOO_LARGE to BlobRetry.NEVER,
            NackCode.RATE_LIMITED to BlobRetry.LATER,
            NackCode.GONE to BlobRetry.NEVER,
            NackCode.NOT_CALLABLE to BlobRetry.LATER,
            NackCode.UPDATE_REQUIRED to BlobRetry.LATER,
            NackCode.PAYMENT_REQUIRED to BlobRetry.LATER,
            NackCode.UNAVAILABLE to BlobRetry.LATER,
        )

        assertEquals(NackCode.entries.toSet(), expected.keys)
        expected.forEach { (code, retry) -> assertEquals(code.wire, retry, BlobControlFailure.Refused(code, null).retry) }
        assertEquals(BlobRetry.LATER, BlobControlFailure.Refused(NackCode.RATE_LIMITED, 60).retry)
        assertEquals(BlobRetry.NEVER, BlobControlFailure.Refused(NackCode.RATE_LIMITED, 61).retry)
        assertEquals(BlobRetry.NEVER, BlobControlFailure.Refused(NackCode.RATE_LIMITED, 3_600).retry)
        assertEquals(BlobRetry.LATER, BlobControlFailure.Refused(NackCode.UNAVAILABLE, 3_600).retry)
    }

    // the other control results

    @Test
    fun `should report a request with no answer within 10 s, and one whose connection ended`() = runTest {
        val control = blobControl()
        connect()

        val timedOut = started { control.requestUpload(CT_SIZE, RELAY_ONLY) }
        advanceTimeBy(AppConstants.Mediator.CONTROL_REPLY_TIMEOUT_MS + 1)
        runCurrent()
        val lost = started { control.requestUpload(CT_SIZE, RELAY_ONLY) }
        correlator.onConnectionEnded(connectionId)
        runCurrent()

        val unanswered = failure(timedOut.await())
        assertEquals(BlobControlFailure.Unanswered(connectionLost = false), unanswered)
        assertEquals(BlobRetry.LATER, unanswered.retry)
        val ended = failure(lost.await())
        assertEquals(BlobControlFailure.Unanswered(connectionLost = true), ended)
        assertEquals(BlobRetry.NEXT_CONNECTION, ended.retry)
    }

    @Test
    fun `should hand back each reason nothing was written`() = runTest {
        val control = blobControl()

        connect()
        sessionClosing = true
        assertEquals(BlobControlFailure.NotSent(Reason.SESSION_CLOSING), failure(control.requestUpload(CT_SIZE, RELAY_ONLY)))
        sessionClosing = false

        doThrow(NaviaClosedException()).whenever(naviaManager).packDirectIfOpen(any(), any(), any())
        assertEquals(BlobControlFailure.NotSent(Reason.NAVIA_CLOSED), failure(control.requestUpload(CT_SIZE, RELAY_ONLY)))

        connect()
        doSuspendableAnswer<String> { throw IllegalStateException("pack failed") }.whenever(naviaManager).packDirectIfOpen(any(), any(), any())
        assertEquals(BlobControlFailure.NotSent(Reason.PACK_FAILED), failure(control.requestUpload(CT_SIZE, RELAY_ONLY)))

        connect()
        whenever(mediatorDidRepository.getOwnMediatorDid()).thenReturn(null)
        assertEquals(BlobControlFailure.NotSent(Reason.NO_SOCKET_DID), failure(control.requestUpload(CT_SIZE, RELAY_ONLY)))

        connect()
        whenever(webSocketManager.sendOnConnection(any(), any())).thenReturn(false)
        assertEquals(BlobControlFailure.NotSent(Reason.SOCKET_REFUSED), failure(control.requestUpload(CT_SIZE, RELAY_ONLY)))

        connect()
        whenever(webSocketManager.sendOnConnection(any(), any())).thenThrow(FrameTooLargeException(800_000, 786_432))
        assertEquals(BlobControlFailure.NotSent(Reason.FRAME_TOO_LARGE), failure(control.requestUpload(CT_SIZE, RELAY_ONLY)))

        connect()
        doSuspendableAnswer {
            correlator.onConnectionEnded(connectionId)
            correlator.onAuthenticated(connectionId + 1, MediatorSession(nonce = "next", features = setOf(MediatorFeature.BLOB)))
            PACKED
        }.whenever(naviaManager).packDirectIfOpen(any(), any(), any())
        assertEquals(BlobControlFailure.NotSent(Reason.CONNECTION_CHANGED), failure(control.requestUpload(CT_SIZE, RELAY_ONLY)))
    }

    @Test
    fun `should tell the caller what each reason nothing was written means`() {
        val expected = mapOf(
            Reason.NOT_CONNECTED to BlobRetry.NEXT_CONNECTION,
            Reason.NO_SESSION to BlobRetry.NEXT_CONNECTION,
            Reason.FEATURE_NOT_LISTED to BlobRetry.NEXT_CONNECTION,
            Reason.SESSION_CLOSING to BlobRetry.NEXT_CONNECTION,
            Reason.NO_SOCKET_DID to BlobRetry.NEXT_CONNECTION,
            Reason.NAVIA_CLOSED to BlobRetry.NEXT_CONNECTION,
            Reason.CONNECTION_CHANGED to BlobRetry.NEXT_CONNECTION,
            Reason.PACK_FAILED to BlobRetry.LATER,
            Reason.ID_IN_USE to BlobRetry.LATER,
            Reason.SOCKET_REFUSED to BlobRetry.LATER,
            Reason.FRAME_TOO_LARGE to BlobRetry.NEVER,
        )

        assertEquals(Reason.entries.toSet(), expected.keys)
        expected.forEach { (reason, retry) -> assertEquals(reason.name, retry, BlobControlFailure.NotSent(reason).retry) }
        assertEquals(BlobRetry.LATER, BlobControlFailure.BadReply(Problem.URL).retry)
        assertEquals(BlobRetry.NEVER, BlobControlFailure.InvalidRequest.retry)
    }

    @Test
    fun `should hand a cancelled caller its cancellation and leave no waiter`() = runTest {
        val control = blobControl()
        connect()

        val waiting = started { control.requestUpload(CT_SIZE, RELAY_ONLY) }
        assertEquals(1, correlator.pendingCount)
        waiting.cancel()
        runCurrent()

        assertTrue(waiting.isCancelled)
        assertTrue(runCatching { waiting.await() }.exceptionOrNull() is CancellationException)
        assertEquals(0, correlator.pendingCount)

        val packing = CompletableDeferred<Unit>()
        doSuspendableAnswer<String> {
            packing.complete(Unit)
            CompletableDeferred<String>().await()
        }.whenever(naviaManager).packDirectIfOpen(any(), any(), any())
        val packingRequest = started { control.delete(BLOB) }
        assertTrue(packing.isCompleted)
        packingRequest.cancel()
        runCurrent()
        assertTrue(runCatching { packingRequest.await() }.exceptionOrNull() is CancellationException)
    }

    // logs and strings

    @Test
    fun `should keep blob ids, URLs, handles, tokens, the nonce and request ids out of every log line and string`() = runTest {
        ShadowLog.clear()
        val control = blobControl()
        connect()

        val results = mutableListOf<BlobControlResult<*>>()
        val ids = mutableListOf<String>()
        listOf(relayUploadGrant() to RELAY_ONLY, relayUploadGrant() to RELAY_ONLY).forEach { (grant, transports) ->
            val request = started { control.requestUpload(CT_SIZE, transports) }
            ids += lastId()
            reply(TYPE_UPLOAD_GRANT, grant)
            results += request.await()
        }
        val download = started { control.requestDownload(BLOB, CT_SIZE, RELAY_ONLY) }
        ids += lastId()
        reply(TYPE_DOWNLOAD_GRANT, relayDownloadGrant())
        results += download.await()
        val bad = started { control.requestUpload(CT_SIZE, RELAY_ONLY) }
        ids += lastId()
        reply(TYPE_UPLOAD_GRANT, relayUploadGrant().put("url", "https://evil.example/$TOKEN"))
        results += bad.await()

        val lines = ShadowLog.getLogs().map { it.msg }
        val strings = results.map { it.toString() } + results.filterIsInstance<BlobControlResult.Success<*>>().map { it.value.toString() }
        (listOf(BLOB, "storage.googleapis.com", "evil.example", HANDLE, TOKEN, NONCE) + ids).forEach { secret ->
            assertFalse("$secret reached the log: $lines", lines.any { secret in it })
            assertFalse("$secret in a string: $strings", strings.any { secret in it })
        }
    }

    @Test
    fun `should build each body as a copy, leaving nothing of one request in the next`() = runTest {
        val control = blobControl()
        connect()

        started { control.requestUpload(CT_SIZE, RELAY_ONLY) }
        started { control.delete(BLOB) }

        assertFalse(packed[1].getJSONObject("body").has("ct_size"))
        assertEquals(JSONArray().put("relay").toString(), packed[0].getJSONObject("body").getJSONArray("transports").toString())
    }
}
