package com.nyx.nyxchat.ui.qrgenerate

import androidx.test.core.app.ApplicationProvider
import com.nyx.nyxchat.R
import com.nyx.nyxchat.TestNyxChatApplication
import com.nyx.nyxchat.domain.invite.InviteLinkCodec
import com.nyx.nyxchat.domain.invite.usecase.CreateInviteCodeUseCase
import com.nyx.nyxchat.domain.invite.usecase.GenerateInviteQrCodeWithRetryUseCase
import com.nyx.nyxchat.domain.invite.usecase.InviteConnectionRig
import com.nyx.nyxchat.domain.invite.usecase.MarkInviteExportedUseCase
import com.nyx.nyxchat.domain.invite.usecase.RevokeInviteCodeUseCase
import com.nyx.nyxchat.domain.qr.QrMatrix
import com.nyx.nyxchat.domain.user.usecase.GetUserProfileUseCase
import com.nyx.nyxchat.domain.websocket.usecase.ObserveWebSocketConnectionUseCase
import com.nyx.nyxchat.testUser
import com.nyx.nyxchat.ui.error.QrErrorProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.mock
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.BitSet

/** The invite link the generate screen shares. */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestNyxChatApplication::class)
class QrGenerateInviteShareTest {

    private val qrData = """{"did":"did:peer:2.EzMine","nonce":"9f86d081884c7d659a2feaa0c55ad015","name":"John"}"""
    private val generate = mock<GenerateInviteQrCodeWithRetryUseCase>()
    private val profile = mock<GetUserProfileUseCase>()
    private val connection = mock<ObserveWebSocketConnectionUseCase>()
    private val errors = mock<QrErrorProvider>()
    private val markExported = mock<MarkInviteExportedUseCase>()
    private val createCode = mock<CreateInviteCodeUseCase>()
    private val revokeCode = mock<RevokeInviteCodeUseCase>()

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private suspend fun generatedViewModel(): QrGenerateViewModel {
        whenever(connection.invoke()).thenReturn(MutableStateFlow(true))
        whenever(connection.canSend()).thenReturn(false)
        whenever(generate.mainDeviceOnly()).thenReturn(false)
        whenever(profile()).thenReturn(GetUserProfileUseCase.Result.Success(testUser("John")))
        whenever(generate("John")).thenReturn(
            GenerateInviteQrCodeWithRetryUseCase.Result.Success(QrMatrix(1, BitSet()), qrData),
        )
        return QrGenerateViewModel(generate, profile, connection, errors, markExported, createCode, revokeCode, UnconfinedTestDispatcher(), InviteConnectionRig(connection).await)
    }

    @Test
    fun `the state keeps the payload, and sharing the link marks the code exported first`() = runTest {
        val viewModel = generatedViewModel()
        whenever(markExported(qrData)).thenReturn(true)

        assertEquals(qrData, viewModel.uiState.value.qrData)
        assertNull("no link before the user shares", viewModel.uiState.value.linkToShare)

        viewModel.onShareLink()

        val link = viewModel.uiState.value.linkToShare
        assertEquals(qrData, InviteLinkCodec.decode(link!!))
        verify(markExported).invoke(qrData)
        assertEquals("QrGenerateUiState", viewModel.uiState.value.toString())

        viewModel.onLinkShareHandled()
        assertNull(viewModel.uiState.value.linkToShare)
    }

    @Test
    fun `a link whose mark cannot be written does not leave the screen`() = runTest {
        val viewModel = generatedViewModel()
        whenever(markExported(qrData)).thenReturn(false)

        viewModel.onShareLink()

        assertNull(viewModel.uiState.value.linkToShare)
        assertFalse(viewModel.uiState.value.isPreparingShare)
        verify(errors).showQrError(any())
    }

    @Test
    fun `the share text is the template plus the link`() = runTest {
        val link = InviteLinkCodec.encode(qrData)
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()

        val text = context.getString(R.string.invite_link_share_text, link)

        assertEquals(
            "Open this link in Nyx to connect with me: $link\n\n" +
                "It works once and expires in 24 hours. Don't forward it.",
            text,
        )
    }
}
