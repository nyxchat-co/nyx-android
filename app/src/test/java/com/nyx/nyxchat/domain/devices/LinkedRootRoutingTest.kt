package com.nyx.nyxchat.domain.devices

import com.nyx.nyxchat.domain.group.GroupFailure
import com.nyx.nyxchat.domain.group.usecase.AcceptGroupInviteUseCase
import com.nyx.nyxchat.domain.group.usecase.CreateGroupUseCase
import com.nyx.nyxchat.domain.group.usecase.SendGroupInviteUseCase
import com.nyx.nyxchat.domain.invite.repository.InviteRepository
import com.nyx.nyxchat.domain.invite.usecase.GenerateInviteQrCodeWithRetryUseCase
import com.nyx.nyxchat.domain.model.IncomingGroupInvite
import com.nyx.nyxchat.domain.qr.QrCodeRenderer
import com.nyx.nyxchat.domain.qr.QrMatrix
import com.nyx.nyxchat.domain.repository.GroupRepository
import com.nyx.nyxchat.domain.repository.UserRepository
import com.nyx.nyxchat.domain.repository.WebSocketRepository
import com.nyx.nyxchat.domain.websocket.usecase.RequireConnectionUseCase
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoInteractions
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.BitSet

/** A linked device holds no root key: what makes a root goes through the main device and mints nothing here (protocol 7.7, `ask`). */
@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class LinkedRootRoutingTest {

    private val groups: GroupRepository = mock()
    private val users: UserRepository = mock()
    private val invites: InviteRepository = mock()
    private val renderer: QrCodeRenderer = mock()
    private val requests: RootRequests = mock()
    private val socket: WebSocketRepository = mock { onBlocking { awaitConnected(any()) } doReturn true }
    private val connection = RequireConnectionUseCase(socket, mock())
    private val linked = rootAccess(main = false, requests = requests)
    private val desktop = rootAccess(main = true, mints = false, requests = requests)

    @Test
    fun `a linked device asks the main device to create a group and makes none itself`() = runTest {
        val args = argumentCaptor<JSONObject>()
        whenever(requests.askOnce(eq("create-group"), args.capture(), any(), any(), anyOrNull())).thenReturn(RootRequests.Reply.Done(JSONObject().put("group_id", "g1")))

        val result = CreateGroupUseCase(groups, connection, mock(), mock(), linked)("Friends")

        assertTrue(result.exceptionOrNull() is GroupFailure.DoneOnMainDevice)
        assertEquals("Friends", args.firstValue.getString("name"))
        verifyNoInteractions(groups)
    }

    @Test
    fun `a linked device sends the chosen contacts with the group it asks for`() = runTest {
        val args = argumentCaptor<JSONObject>()
        whenever(requests.askOnce(eq("create-group"), args.capture(), any(), any(), anyOrNull())).thenReturn(RootRequests.Reply.Done(JSONObject().put("group_id", "g1")))
        val create = CreateGroupUseCase(groups, connection, mock(), mock(), linked)

        create("Friends", members = listOf("did:peer:ana", "did:peer:ben"))
        create("Friends")

        assertEquals(listOf("""["did:peer:ana","did:peer:ben"]""", "[]"), args.allValues.map { it.getJSONArray("members").toString() })
    }

    @Test
    fun `an ask refused as main only is told as that, and a code is not asked for again`() = runTest {
        val refused = RootRequests.Reply.Failed(RootRequests.ERROR_MAIN_ONLY)
        whenever(requests.askOnce(any(), any(), any(), any(), anyOrNull())).thenReturn(refused)
        whenever(requests.ask(any(), any(), any())).thenReturn(refused)

        assertTrue(CreateGroupUseCase(groups, connection, mock(), mock(), linked)("Friends").exceptionOrNull() is GroupFailure.MainDeviceOnly)
        assertTrue(AcceptGroupInviteUseCase(groups, users, connection, linked)("invite-1").exceptionOrNull() is GroupFailure.MainDeviceOnly)
        assertEquals(GenerateInviteQrCodeWithRetryUseCase.Result.MainDeviceOnly, GenerateInviteQrCodeWithRetryUseCase(invites, renderer, connection, linked)("Ana"))
        verify(requests).ask(eq("show-code"), any(), any())
        verify(groups, never()).createGroup(any())
        verify(groups, never()).acceptIncomingInvite(any(), any())
        verifyNoInteractions(invites)
    }

    @Test
    fun `a linked device whose clock the main device refuses says the clocks differ`() = runTest {
        whenever(requests.askOnce(any(), any(), any(), any(), anyOrNull())).thenReturn(RootRequests.Reply.Failed(RootRequests.ERROR_STALE))

        assertTrue(CreateGroupUseCase(groups, connection, mock(), mock(), linked)("Friends").exceptionOrNull() is GroupFailure.DeviceClocksDiffer)
    }

    @Test
    fun `a linked device whose main device does not answer creates no group`() = runTest {
        whenever(requests.askOnce(any(), any(), any(), any(), anyOrNull())).thenReturn(RootRequests.Reply.TimedOut)

        val result = CreateGroupUseCase(groups, connection, mock(), mock(), linked)("Friends")

        assertTrue(result.exceptionOrNull() is GroupFailure.MainDeviceAway)
        verifyNoInteractions(groups)
    }

    @Test
    fun `a linked device asks the main device to accept a group invite, naming it by group and inviter, and mints no group DID`() = runTest {
        val args = argumentCaptor<JSONObject>()
        whenever(groups.getIncomingInvite("invite-1")).thenReturn(IncomingGroupInvite("g1", "did:peer:ana-in-g1", "did:peer:ana", "Ana", "nonce", 1, id = "invite-1"))
        whenever(requests.ask(eq("accept-group"), args.capture(), any())).thenReturn(RootRequests.Reply.Done(JSONObject()))

        val result = AcceptGroupInviteUseCase(groups, users, connection, linked)("invite-1")

        assertTrue(result.exceptionOrNull() is GroupFailure.DoneOnMainDevice)
        assertEquals(listOf("invite-1", "g1", "did:peer:ana-in-g1"), listOf("group_id", "group", "inviter").map { args.firstValue.optString(it) })
        verify(groups, never()).acceptIncomingInvite(any(), any())
    }

    @Test
    fun `a linked device has the main device send a group invite and makes no nonce or bundle itself`() = runTest {
        val args = argumentCaptor<JSONObject>()
        val answers = listOf(
            RootRequests.Reply.Done(JSONObject()) to GroupFailure.DoneOnMainDevice::class,
            RootRequests.Reply.Failed(RootRequests.ERROR_UNSUPPORTED) to GroupFailure.MainDeviceOutdated::class,
            RootRequests.Reply.Failed(RootRequests.ERROR_MAIN_ONLY) to GroupFailure.InviteOnMainDevice::class,
            RootRequests.Reply.Failed(RootRequests.ERROR_STALE) to GroupFailure.DeviceClocksDiffer::class,
            RootRequests.Reply.Failed(RootRequests.ERROR_FAILED) to GroupFailure.UnexpectedResult::class,
            RootRequests.Reply.TimedOut to GroupFailure.MainDeviceAway::class,
        )
        for ((reply, failure) in answers) {
            whenever(requests.ask(eq("invite-group"), args.capture(), any())).thenReturn(reply)

            assertEquals(failure, SendGroupInviteUseCase(groups, connection, linked)("g1", "did:peer:ana", "Ana").exceptionOrNull()!!::class)
        }

        assertEquals("g1", args.firstValue.getString("group_id"))
        assertEquals("did:peer:ana", args.firstValue.getJSONArray("members").getString(0))
        assertTrue(args.firstValue.getLong("at") > 0)
        verifyNoInteractions(groups)
    }

    @Test
    fun `a linked device refuses an invite its main device would refuse, before anything is sent, and the main device sends its own`() = runTest {
        whenever(requests.refusedHere("invite-group")).thenReturn(true)

        val refused = SendGroupInviteUseCase(groups, connection, linked)("g1", "did:peer:ana", "Ana")

        assertTrue(refused.exceptionOrNull() is GroupFailure.InviteOnMainDevice)
        verify(requests, never()).ask(any(), any(), any())
        verifyNoInteractions(groups, socket)

        SendGroupInviteUseCase(groups, connection, rootAccess())("g1", "did:peer:ana", "Ana")
        verify(groups).sendGroupInvite("g1", "did:peer:ana", "Ana")
    }

    @Test
    fun `a linked device shows the code the main device made and makes no invite itself`() = runTest {
        whenever(requests.ask(eq("show-code"), any(), any())).thenReturn(RootRequests.Reply.Done(JSONObject().put("code", "the-code")))
        whenever(renderer.render(eq("the-code"), any())).thenReturn(QrMatrix(1, BitSet()))

        val result = GenerateInviteQrCodeWithRetryUseCase(invites, renderer, connection, linked)("Ana")

        assertEquals("the-code", (result as GenerateInviteQrCodeWithRetryUseCase.Result.Success).qrData)
        verifyNoInteractions(invites)
    }

    @Test
    fun `a platform that mints no roots asks for a group even when its book calls it main`() = runTest {
        whenever(requests.askOnce(eq("create-group"), any(), any(), any(), anyOrNull())).thenReturn(RootRequests.Reply.Done(JSONObject().put("group_id", "g1")))

        val result = CreateGroupUseCase(groups, connection, mock(), mock(), desktop)("Friends")

        assertTrue(result.exceptionOrNull() is GroupFailure.DoneOnMainDevice)
        verifyNoInteractions(groups)
    }

    @Test
    fun `a platform that mints no roots asks for a group invite to be accepted even when its book calls it main`() = runTest {
        whenever(requests.ask(eq("accept-group"), any(), any())).thenReturn(RootRequests.Reply.Done(JSONObject()))

        val result = AcceptGroupInviteUseCase(groups, users, connection, desktop)("invite-1")

        assertTrue(result.exceptionOrNull() is GroupFailure.DoneOnMainDevice)
        verify(groups, never()).acceptIncomingInvite(any(), any())
    }

    @Test
    fun `a platform that mints no roots shows the code its main device made even when its book calls it main`() = runTest {
        whenever(requests.ask(eq("show-code"), any(), any())).thenReturn(RootRequests.Reply.Done(JSONObject().put("code", "the-code")))
        whenever(renderer.render(eq("the-code"), any())).thenReturn(QrMatrix(1, BitSet()))

        val result = GenerateInviteQrCodeWithRetryUseCase(invites, renderer, connection, desktop)("Ana")

        assertEquals("the-code", (result as GenerateInviteQrCodeWithRetryUseCase.Result.Success).qrData)
        verifyNoInteractions(invites)
    }
}
