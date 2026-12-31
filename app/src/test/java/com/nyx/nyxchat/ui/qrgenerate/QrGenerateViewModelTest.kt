package com.nyx.nyxchat.ui.qrgenerate

import com.nyx.nyxchat.R
import com.nyx.nyxchat.TestNyxChatApplication
import com.nyx.nyxchat.constants.AppConstants
import com.nyx.nyxchat.domain.invite.model.InviteCode
import com.nyx.nyxchat.domain.invite.usecase.CodeMade
import com.nyx.nyxchat.domain.invite.usecase.CreateInviteCodeUseCase
import com.nyx.nyxchat.domain.invite.usecase.GenerateInviteQrCodeWithRetryUseCase
import com.nyx.nyxchat.domain.invite.usecase.InviteConnectionRig
import com.nyx.nyxchat.domain.invite.usecase.MarkInviteExportedUseCase
import com.nyx.nyxchat.domain.invite.usecase.RevokeInviteCodeUseCase
import com.nyx.nyxchat.domain.model.NetworkStatus
import com.nyx.nyxchat.domain.qr.QrMatrix
import com.nyx.nyxchat.domain.user.usecase.GetUserProfileUseCase
import com.nyx.nyxchat.domain.websocket.usecase.ObserveWebSocketConnectionUseCase
import com.nyx.nyxchat.testUser
import com.nyx.nyxchat.ui.error.BannerMessage
import com.nyx.nyxchat.ui.error.QrErrorProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mock
import org.mockito.MockitoAnnotations
import org.mockito.kotlin.any
import org.mockito.kotlin.doSuspendableAnswer
import org.mockito.kotlin.never
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.BitSet

/**
 * Unit tests for QrGenerateViewModel
 * Tests business logic for QR code generation screen state management
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = TestNyxChatApplication::class)
class QrGenerateViewModelTest {

    @Mock
    private lateinit var generateInviteQrCodeWithRetryUseCase: GenerateInviteQrCodeWithRetryUseCase

    @Mock
    private lateinit var getUserProfileUseCase: GetUserProfileUseCase

    @Mock
    private lateinit var observeWebSocketConnectionUseCase: ObserveWebSocketConnectionUseCase

    @Mock
    private lateinit var qrErrorProvider: QrErrorProvider

    @Mock
    private lateinit var markInviteExportedUseCase: MarkInviteExportedUseCase

    @Mock
    private lateinit var createInviteCodeUseCase: CreateInviteCodeUseCase

    @Mock
    private lateinit var revokeInviteCodeUseCase: RevokeInviteCodeUseCase

    private lateinit var viewModel: QrGenerateViewModel
    private lateinit var connectionRig: InviteConnectionRig
    private lateinit var connectionStateFlow: MutableStateFlow<Boolean>
    private val testDispatcher = UnconfinedTestDispatcher()

    @Before
    fun setUp() {
        MockitoAnnotations.openMocks(this)
        Dispatchers.setMain(testDispatcher)
        // Start with connected state to trigger auto-generation
        connectionStateFlow = MutableStateFlow(true)
        whenever(observeWebSocketConnectionUseCase.invoke()).thenReturn(connectionStateFlow)
        kotlinx.coroutines.runBlocking { whenever(observeWebSocketConnectionUseCase.canSend()).thenReturn(false) }
        kotlinx.coroutines.runBlocking { whenever(generateInviteQrCodeWithRetryUseCase.mainDeviceOnly()).thenReturn(false) }
        connectionRig = InviteConnectionRig(observeWebSocketConnectionUseCase)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `generateDidAndQrCode shows error when user profile not found`() = runTest(testDispatcher) {
        // Given - User profile not found
        whenever(getUserProfileUseCase()).thenReturn(GetUserProfileUseCase.Result.NoUser)

        // When - ViewModel created with connected state (triggers auto-generation)
        viewModel = QrGenerateViewModel(
            generateInviteQrCodeWithRetryUseCase,
            getUserProfileUseCase,
            observeWebSocketConnectionUseCase,
            qrErrorProvider,
            markInviteExportedUseCase,
            createInviteCodeUseCase,
            revokeInviteCodeUseCase,
            testDispatcher,
            connectionRig.await,
        )

        // Then - Should have error state
        val state = viewModel.uiState.value
        assertTrue("Should show error", state.shouldShowError)
        assertFalse("Should not be loading", state.isLoading)
        verify(qrErrorProvider).showQrError(BannerMessage.Resource(R.string.qr_generate_error_no_profile))
    }

    @Test
    fun `generateDidAndQrCode shows error when QR generation fails`() = runTest(testDispatcher) {
        // Given - User profile succeeds but QR generation fails
        val user = testUser("Test User")
        whenever(getUserProfileUseCase()).thenReturn(GetUserProfileUseCase.Result.Success(user))
        whenever(generateInviteQrCodeWithRetryUseCase("Test User")).thenReturn(
            GenerateInviteQrCodeWithRetryUseCase.Result.Error(errorType = "IllegalStateException", attemptsUsed = 3),
        )

        // When - ViewModel created with connected state (triggers auto-generation)
        viewModel = QrGenerateViewModel(
            generateInviteQrCodeWithRetryUseCase,
            getUserProfileUseCase,
            observeWebSocketConnectionUseCase,
            qrErrorProvider,
            markInviteExportedUseCase,
            createInviteCodeUseCase,
            revokeInviteCodeUseCase,
            testDispatcher,
            connectionRig.await,
        )

        // Then - Should have error state
        val state = viewModel.uiState.value
        assertTrue("Should show error", state.shouldShowError)
        assertFalse("Should not be loading", state.isLoading)
        // A localized string with the attempt count; the failure's type is never shown
        verify(qrErrorProvider).showQrError(BannerMessage.Resource(R.string.invite_error_qr_generation_failed, listOf(3)))
    }

    @Test
    fun `a code only the main device may show is said at once`() = runTest(testDispatcher) {
        whenever(getUserProfileUseCase()).thenReturn(GetUserProfileUseCase.Result.Success(testUser("Test User")))
        whenever(generateInviteQrCodeWithRetryUseCase("Test User")).thenReturn(GenerateInviteQrCodeWithRetryUseCase.Result.MainDeviceOnly)

        viewModel = QrGenerateViewModel(
            generateInviteQrCodeWithRetryUseCase,
            getUserProfileUseCase,
            observeWebSocketConnectionUseCase,
            qrErrorProvider,
            markInviteExportedUseCase,
            createInviteCodeUseCase,
            revokeInviteCodeUseCase,
            testDispatcher,
            connectionRig.await,
        )

        assertFalse("Should not be loading", viewModel.uiState.value.isLoading)
        verify(qrErrorProvider).showQrError(BannerMessage.Resource(R.string.maximum_from_main_device))
    }

    @Test
    fun `a code only the main device shows is refused without waiting for a connection`() = runTest(testDispatcher) {
        connectionStateFlow.value = false
        connectionRig.network.value = com.nyx.nyxchat.domain.model.NetworkStatus.CONNECTED
        whenever(generateInviteQrCodeWithRetryUseCase.mainDeviceOnly()).thenReturn(true)
        viewModel = QrGenerateViewModel(
            generateInviteQrCodeWithRetryUseCase,
            getUserProfileUseCase,
            observeWebSocketConnectionUseCase,
            qrErrorProvider,
            markInviteExportedUseCase,
            createInviteCodeUseCase,
            revokeInviteCodeUseCase,
            testDispatcher,
            connectionRig.await,
        )

        assertFalse(viewModel.uiState.value.isConnecting)
        verify(qrErrorProvider).showQrError(BannerMessage.Resource(R.string.maximum_from_main_device))
    }

    @Test
    fun `an unexpected failure shows the generic error string, never the failure's text`() = runTest(testDispatcher) {
        // Given - the profile read throws with text naming a DID
        whenever(getUserProfileUseCase()).thenAnswer { throw IllegalStateException("no profile row for did:peer:2.EzOurs") }

        // When - ViewModel created with connected state (triggers auto-generation)
        viewModel = QrGenerateViewModel(
            generateInviteQrCodeWithRetryUseCase,
            getUserProfileUseCase,
            observeWebSocketConnectionUseCase,
            qrErrorProvider,
            markInviteExportedUseCase,
            createInviteCodeUseCase,
            revokeInviteCodeUseCase,
            testDispatcher,
            connectionRig.await,
        )

        // Then
        verify(qrErrorProvider).showQrError(BannerMessage.Resource(R.string.error_unknown_error))
        assertFalse("Should not be loading", viewModel.uiState.value.isLoading)
    }

    @Test
    fun `a cancelled generation shows no error`() = runTest(testDispatcher) {
        // Given - the profile read is cancelled
        whenever(getUserProfileUseCase()).thenAnswer { throw CancellationException("left the screen") }

        // When - ViewModel created with connected state (triggers auto-generation)
        viewModel = QrGenerateViewModel(
            generateInviteQrCodeWithRetryUseCase,
            getUserProfileUseCase,
            observeWebSocketConnectionUseCase,
            qrErrorProvider,
            markInviteExportedUseCase,
            createInviteCodeUseCase,
            revokeInviteCodeUseCase,
            testDispatcher,
            connectionRig.await,
        )

        // Then - a cancellation is not a failure
        verify(qrErrorProvider, never()).showQrError(any())
    }

    @Test
    fun `a socket that connects three seconds after the screen opens makes the code, and the screen says it is connecting meanwhile`() = runTest(testDispatcher) {
        connectionStateFlow.value = false
        viewModel = openedScreen()
        assertTrue(viewModel.uiState.value.isConnecting)
        verify(generateInviteQrCodeWithRetryUseCase, never()).invoke("Test User")

        advanceTimeBy(3_000L)
        connectionStateFlow.value = true

        assertFalse(viewModel.uiState.value.isConnecting)
        verify(generateInviteQrCodeWithRetryUseCase, times(1)).invoke("Test User")
        verify(qrErrorProvider, never()).showQrError(any())
    }

    @Test
    fun `a socket that never connects gives the text for a phone with or without a network, and a later one makes the code`() = runTest(testDispatcher) {
        connectionStateFlow.value = false
        viewModel = openedScreen()
        advanceTimeBy(AppConstants.WebSocket.SEND_WAIT_FOR_AUTH_MS + 1)
        verify(qrErrorProvider).showQrError(BannerMessage.Resource(R.string.error_no_internet))
        assertFalse("Should not be loading", viewModel.uiState.value.isLoading)

        connectionRig.network.value = NetworkStatus.CONNECTED
        viewModel.onRefreshCode()
        advanceTimeBy(AppConstants.WebSocket.SEND_WAIT_FOR_AUTH_MS + 1)
        verify(qrErrorProvider).showQrError(BannerMessage.Resource(R.string.error_needs_connection))
        verify(generateInviteQrCodeWithRetryUseCase, never()).invoke("Test User")

        connectionStateFlow.value = true
        verify(generateInviteQrCodeWithRetryUseCase, times(1)).invoke("Test User")
    }

    @Test
    fun `the lock ends the wait with no error and nothing made`() = runTest(testDispatcher) {
        connectionStateFlow.value = false
        viewModel = openedScreen()

        connectionRig.locked.value = true
        connectionStateFlow.value = true

        verify(generateInviteQrCodeWithRetryUseCase, never()).invoke("Test User")
        verify(qrErrorProvider, never()).showQrError(any())
        assertFalse(viewModel.uiState.value.isLoading)
    }

    @Test
    fun `a phone with only mailbox links up still makes a code`() = runTest(testDispatcher) {
        // Given - the main socket is closed, a mailbox route can send
        connectionStateFlow.value = false
        whenever(observeWebSocketConnectionUseCase.canSend()).thenReturn(true)
        whenever(getUserProfileUseCase()).thenReturn(GetUserProfileUseCase.Result.NoUser)
        viewModel = QrGenerateViewModel(
            generateInviteQrCodeWithRetryUseCase,
            getUserProfileUseCase,
            observeWebSocketConnectionUseCase,
            qrErrorProvider,
            markInviteExportedUseCase,
            createInviteCodeUseCase,
            revokeInviteCodeUseCase,
            testDispatcher,
            connectionRig.await,
        )

        // When
        viewModel.onRefreshCode()

        // Then - the flow went past the connection gate to the profile
        verify(getUserProfileUseCase, org.mockito.kotlin.atLeastOnce()).invoke()
        verify(qrErrorProvider, never()).showQrError(BannerMessage.Resource(R.string.error_no_internet))
    }

    // Copy DID functionality removed - test deleted

    @Test
    fun `loading states are updated correctly during generation`() = runTest(testDispatcher) {
        // Given - Use cases that we can control timing
        val user = testUser("Test User")
        val qrData = """{"did":"test_did","nonce":"test_nonce","name":"Test User"}"""

        whenever(getUserProfileUseCase()).thenReturn(GetUserProfileUseCase.Result.Success(user))
        whenever(generateInviteQrCodeWithRetryUseCase("Test User")).thenReturn(
            GenerateInviteQrCodeWithRetryUseCase.Result.Success(QrMatrix(1, BitSet()), qrData),
        )

        // When - ViewModel created with connected state (triggers auto-generation)
        viewModel = QrGenerateViewModel(
            generateInviteQrCodeWithRetryUseCase,
            getUserProfileUseCase,
            observeWebSocketConnectionUseCase,
            qrErrorProvider,
            markInviteExportedUseCase,
            createInviteCodeUseCase,
            revokeInviteCodeUseCase,
            testDispatcher,
            connectionRig.await,
        )

        // Then - Loading should be complete
        val finalState = viewModel.uiState.value
        assertFalse("Should not be loading", finalState.isLoading)
        assertFalse("Should not be generating DID", finalState.isGeneratingDid)
        assertFalse("Should not be generating QR code", finalState.isGeneratingQrCode)
    }

    private suspend fun openedScreen(): QrGenerateViewModel {
        whenever(getUserProfileUseCase()).thenReturn(GetUserProfileUseCase.Result.Success(testUser("Test User")))
        whenever(generateInviteQrCodeWithRetryUseCase("Test User")).thenReturn(
            GenerateInviteQrCodeWithRetryUseCase.Result.Success(QrMatrix(1, BitSet()), """{"did":"test_did","nonce":"test_nonce","name":"Test User"}"""),
        )
        whenever(createInviteCodeUseCase()).thenReturn(CodeMade.Made(InviteCode("n1", List(8) { "word" })))
        return QrGenerateViewModel(
            generateInviteQrCodeWithRetryUseCase,
            getUserProfileUseCase,
            observeWebSocketConnectionUseCase,
            qrErrorProvider,
            markInviteExportedUseCase,
            createInviteCodeUseCase,
            revokeInviteCodeUseCase,
            testDispatcher,
            connectionRig.await,
        )
    }

    @Test
    fun `opening the screen makes a code and revokes none, and a refresh revokes the last one then makes another`() = runTest(testDispatcher) {
        viewModel = openedScreen()

        verify(createInviteCodeUseCase, times(1)).invoke()
        verify(revokeInviteCodeUseCase, never()).invoke()

        viewModel.onRefreshCode()

        verify(revokeInviteCodeUseCase, times(1)).invoke()
        verify(createInviteCodeUseCase, times(2)).invoke()
    }

    @Test
    fun `at the limit of live codes the line says to try later and nothing spins`() = runTest(testDispatcher) {
        viewModel = openedScreen()
        whenever(createInviteCodeUseCase()).thenReturn(CodeMade.LimitReached)

        viewModel.onRefreshCode()

        val state = viewModel.uiState.value
        assertTrue(state.codeLimited)
        assertFalse(state.codeFailed)
        assertFalse(state.isGeneratingCode)
        assertTrue(state.wordCode.isEmpty())
    }

    @Test
    fun `a refresh revokes the code shown last even when the QR code cannot be made`() = runTest(testDispatcher) {
        viewModel = openedScreen()
        whenever(generateInviteQrCodeWithRetryUseCase("Test User")).thenReturn(GenerateInviteQrCodeWithRetryUseCase.Result.NeedsConnection)

        viewModel.onRefreshCode()

        verify(revokeInviteCodeUseCase, times(1)).invoke()
        verify(createInviteCodeUseCase, times(1)).invoke()
    }

    @Test
    fun `a refresh while a code is being made is ignored`() = runTest(testDispatcher) {
        viewModel = openedScreen()
        val made = CompletableDeferred<CodeMade>()
        whenever(createInviteCodeUseCase()).doSuspendableAnswer { made.await() }

        viewModel.onRefreshCode()
        viewModel.onRefreshCode()

        verify(revokeInviteCodeUseCase, times(1)).invoke()
        made.complete(CodeMade.Made(InviteCode("n2", List(8) { "word" })))
    }
}
