package com.nyx.nyxchat.ui.qrscan

import android.util.Log
import com.nyx.nyxchat.BuildConfig
import com.nyx.nyxchat.TEST_PEER_BUNDLE
import com.nyx.nyxchat.TestNyxChatApplication
import com.nyx.nyxchat.constants.AppConstants
import com.nyx.nyxchat.domain.auth.KeyGate
import com.nyx.nyxchat.domain.auth.KeyGateClosedException
import com.nyx.nyxchat.domain.backup.Bip39Words
import com.nyx.nyxchat.domain.backup.TestRecoveryWordlist
import com.nyx.nyxchat.domain.control.KnownChat
import com.nyx.nyxchat.domain.control.ScanIntake
import com.nyx.nyxchat.domain.conversation.usecase.CreateConversationUseCase
import com.nyx.nyxchat.domain.conversation.usecase.DeleteConversationUseCase
import com.nyx.nyxchat.domain.devices.RootAccess
import com.nyx.nyxchat.domain.invite.InviteKeyUnavailableException
import com.nyx.nyxchat.domain.invite.PendingInviteStore
import com.nyx.nyxchat.domain.invite.WordCode
import com.nyx.nyxchat.domain.invite.model.CodeTake
import com.nyx.nyxchat.domain.invite.usecase.ConfirmInPersonUseCase
import com.nyx.nyxchat.domain.invite.usecase.GeneratePairwiseDidUseCase
import com.nyx.nyxchat.domain.invite.usecase.GetMediatorServiceEndpointUseCase
import com.nyx.nyxchat.domain.invite.usecase.PrepareScanVerificationUseCase
import com.nyx.nyxchat.domain.invite.usecase.RecogniseCodeUseCase
import com.nyx.nyxchat.domain.invite.usecase.SendAuthMessageUseCase
import com.nyx.nyxchat.domain.invite.usecase.SendInviteMessageUseCase
import com.nyx.nyxchat.domain.invite.usecase.TakeInviteCodeUseCase
import com.nyx.nyxchat.domain.model.AppError
import com.nyx.nyxchat.domain.model.CameraPermissionState
import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.model.ConversationStatus
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.model.NetworkStatus
import com.nyx.nyxchat.domain.model.Result
import com.nyx.nyxchat.domain.pay.PaymentRequiredException
import com.nyx.nyxchat.domain.qr.usecase.CheckCameraHardwareUseCase
import com.nyx.nyxchat.domain.qr.usecase.GetCameraPermissionStateUseCase
import com.nyx.nyxchat.domain.qr.usecase.RequestCameraPermissionUseCase
import com.nyx.nyxchat.domain.qr.usecase.StartQrScanningUseCase
import com.nyx.nyxchat.domain.qr.usecase.StopQrScanningUseCase
import com.nyx.nyxchat.domain.qr.usecase.ValidateConnectionCodeUseCase
import com.nyx.nyxchat.domain.repository.MediatorEndpointRepository
import com.nyx.nyxchat.domain.user.usecase.GetUserProfileUseCase
import com.nyx.nyxchat.domain.websocket.model.SendUnconfirmedException
import com.nyx.nyxchat.domain.websocket.usecase.GetServerDidUseCase
import com.nyx.nyxchat.domain.websocket.usecase.ObserveWebSocketConnectionUseCase
import com.nyx.nyxchat.testUser
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mock
import org.mockito.MockitoAnnotations
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.argThat
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.doSuspendableAnswer
import org.mockito.kotlin.eq
import org.mockito.kotlin.inOrder
import org.mockito.kotlin.never
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLog

/**
 * Unit tests for QrScanViewModel
 * Tests user actions and business logic outcomes (not implementation details)
 *
 * Robolectric supplies a working `org.json`, which the scanned payload is parsed with.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = TestNyxChatApplication::class)
class QrScanViewModelTest {

    @Mock
    private lateinit var checkCameraHardwareUseCase: CheckCameraHardwareUseCase

    @Mock
    private lateinit var getCameraPermissionStateUseCase: GetCameraPermissionStateUseCase

    @Mock
    private lateinit var requestCameraPermissionUseCase: RequestCameraPermissionUseCase

    @Mock
    private lateinit var startQrScanningUseCase: StartQrScanningUseCase

    @Mock
    private lateinit var stopQrScanningUseCase: StopQrScanningUseCase

    @Mock
    private lateinit var validateConnectionCodeUseCase: ValidateConnectionCodeUseCase

    @Mock
    private lateinit var sendAuthMessageUseCase: SendAuthMessageUseCase

    @Mock
    private lateinit var sendInviteMessageUseCase: SendInviteMessageUseCase

    @Mock
    private lateinit var generatePairwiseDidUseCase: GeneratePairwiseDidUseCase

    @Mock
    private lateinit var getUserProfileUseCase: GetUserProfileUseCase

    @Mock
    private lateinit var observeWebSocketConnectionUseCase: ObserveWebSocketConnectionUseCase

    @Mock
    private lateinit var getServerDidUseCase: GetServerDidUseCase

    @Mock
    private lateinit var createConversationUseCase: CreateConversationUseCase

    @Mock
    private lateinit var deleteConversationUseCase: DeleteConversationUseCase

    @Mock
    private lateinit var prepareScanVerificationUseCase: PrepareScanVerificationUseCase

    @Mock
    private lateinit var recogniseCodeUseCase: RecogniseCodeUseCase

    @Mock
    private lateinit var confirmInPersonUseCase: ConfirmInPersonUseCase

    private val receiveDids: com.nyx.nyxchat.domain.whistle.ReceiveDidFactory = org.mockito.kotlin.mock()

    @Mock
    private lateinit var takeInviteCodeUseCase: TakeInviteCodeUseCase

    private val pendingInvites = PendingInviteStore()
    private val paywall = com.nyx.nyxchat.domain.pay.PaywallRequests()
    private val rootRequests: com.nyx.nyxchat.domain.devices.RootRequests = org.mockito.kotlin.mock()
    private val deviceDirectory: com.nyx.nyxchat.domain.devices.LinkedDevices = org.mockito.kotlin.mock()
    private var canMintRoots = true
    private val capabilities = object : com.nyx.nyxchat.domain.devices.PlatformCapabilities {
        override val canMintRoots get() = this@QrScanViewModelTest.canMintRoots
    }

    private lateinit var viewModel: QrScanViewModel
    private lateinit var connectionRig: com.nyx.nyxchat.domain.invite.usecase.InviteConnectionRig
    private lateinit var connectionStateFlow: MutableStateFlow<Boolean>
    private val testDispatcher = UnconfinedTestDispatcher()
    private val locked = MutableStateFlow(false)
    private val authState: com.nyx.nyxchat.domain.auth.AuthenticationStateManager = org.mockito.kotlin.mock()

    @Before
    fun setUp() {
        MockitoAnnotations.openMocks(this)
        Dispatchers.setMain(testDispatcher)

        // Setup WebSocket connection state
        connectionStateFlow = MutableStateFlow(true)
        whenever(observeWebSocketConnectionUseCase.invoke()).thenReturn(connectionStateFlow)
        kotlinx.coroutines.runBlocking { whenever(observeWebSocketConnectionUseCase.canSend()).thenReturn(false) }
        whenever(authState.isLocked).thenReturn(locked)
        connectionRig = com.nyx.nyxchat.domain.invite.usecase.InviteConnectionRig(observeWebSocketConnectionUseCase, locked)
        kotlinx.coroutines.runBlocking { whenever(deviceDirectory.isMain()).thenReturn(true) }
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun createViewModel(origin: String? = MEDIATOR_ORIGIN): QrScanViewModel = QrScanViewModel(
        checkCameraHardwareUseCase,
        getCameraPermissionStateUseCase,
        requestCameraPermissionUseCase,
        startQrScanningUseCase,
        stopQrScanningUseCase,
        validateConnectionCodeUseCase,
        sendAuthMessageUseCase,
        sendInviteMessageUseCase,
        generatePairwiseDidUseCase,
        getUserProfileUseCase,
        observeWebSocketConnectionUseCase,
        getServerDidUseCase,
        createConversationUseCase,
        deleteConversationUseCase,
        GetMediatorServiceEndpointUseCase(mediatorEndpointRepository(origin)),
        pendingInvites,
        prepareScanVerificationUseCase,
        recogniseCodeUseCase,
        confirmInPersonUseCase,
        authState,
        receiveDids,
        WordCode(Bip39Words(TestRecoveryWordlist.file.readLines())),
        takeInviteCodeUseCase,
        paywall,
        RootAccess(deviceDirectory, { rootRequests }, capabilities),
        connectionRig.await,
    )

    @Test
    fun `initial state shows camera permission not requested`() = runTest(testDispatcher) {
        // Given - Permission state use case returns not requested
        whenever(checkCameraHardwareUseCase(Unit))
            .thenReturn(CheckCameraHardwareUseCase.Result.Success(true))
        whenever(getCameraPermissionStateUseCase(Unit))
            .thenReturn(GetCameraPermissionStateUseCase.Result.Success(CameraPermissionState.NOT_REQUESTED))

        // When - ViewModel is created
        viewModel = createViewModel()

        // Then - State should reflect permission not requested
        val state = viewModel.uiState.value
        assertTrue("Should request camera permission", state.shouldRequestCameraPermission)
        assertFalse("Should not show camera preview", state.shouldShowCameraPreview)
        verify(getCameraPermissionStateUseCase)(Unit)
    }

    // Paste functionality removed - tests deleted

    @Test
    fun `error dismissed clears error message`() = runTest(testDispatcher) {
        // Given - ViewModel with error state
        whenever(checkCameraHardwareUseCase(Unit))
            .thenReturn(CheckCameraHardwareUseCase.Result.Success(true))
        whenever(getCameraPermissionStateUseCase(Unit))
            .thenReturn(GetCameraPermissionStateUseCase.Result.Error(GetCameraPermissionStateUseCase.Result.ErrorType.PERMISSION_CHECK_FAILED))

        viewModel = createViewModel()
        assertEquals(QrScanError.PERMISSION_CHECK_FAILED, viewModel.uiState.value.error)

        // When - User dismisses error
        viewModel.onErrorDismissed()

        // Then - Should clear error message
        val state = viewModel.uiState.value
        assertNull("Error should be cleared", state.error)
    }

    // pairwise DID for the contact

    private val scannedQr = """{"did":"did:peer:2.EzScannedContact","nonce":"9f86d081884c7d659a2feaa0c55ad015","name":"Bojana","rk":${TEST_PEER_BUNDLE.inviteKeys().encoded()}}"""

    /** Camera ready, the scanned payload valid, and a server DID on file. */
    private suspend fun stubScanReady() {
        whenever(checkCameraHardwareUseCase(Unit)).thenReturn(CheckCameraHardwareUseCase.Result.Success(true))
        whenever(getCameraPermissionStateUseCase(Unit))
            .thenReturn(GetCameraPermissionStateUseCase.Result.Success(CameraPermissionState.GRANTED))
        whenever(validateConnectionCodeUseCase(scannedQr)).thenReturn(ValidateConnectionCodeUseCase.Result.Success(true))
        whenever(stopQrScanningUseCase(Unit)).thenReturn(StopQrScanningUseCase.Result.Success)
        whenever(startQrScanningUseCase(Unit)).thenReturn(StartQrScanningUseCase.Result.Success(flowOf()))
        whenever(getServerDidUseCase()).thenReturn("did:peer:2.EzServerDid")
    }

    @Test
    fun `scanning a valid code generates a pairwise DID routed through the mediator`() = runTest(testDispatcher) {
        // Given - the socket is down, so the flow stops right after the DID is generated
        stubScanReady()
        connectionStateFlow.value = false
        whenever(generatePairwiseDidUseCase(any(), any())).thenReturn(Result.Success("did:peer:2.EzPairwise"))
        viewModel = createViewModel()

        // When
        viewModel.onQrCodeScanned(scannedQr, ScanIntake.CAMERA)
        advanceTimeBy(AFTER_THE_WAIT_MS)

        // Then
        verify(generatePairwiseDidUseCase)(
            MEDIATOR_ORIGIN,
            listOf(BuildConfig.FIXED_MEDIATOR_DID),
        )
        val state = viewModel.uiState.value
        assertEquals(QrScanError.NO_INTERNET, state.error)
        verify(sendAuthMessageUseCase, never()).invoke(any(), any())
        // The DID the scan made belongs to no chat: it goes, a mailbox with it
        assertEquals(null, state.myDidForContact)
        verify(receiveDids).discard("did:peer:2.EzPairwise")
    }

    @Test
    fun `a linked device sends the scanned code to its main device and mints nothing itself`() = runTest(testDispatcher) {
        stubScanReady()
        whenever(deviceDirectory.isMain()).thenReturn(false)
        val args = argumentCaptor<org.json.JSONObject>()
        whenever(rootRequests.ask(eq("take-code"), args.capture(), any())).thenReturn(com.nyx.nyxchat.domain.devices.RootRequests.Reply.Done(org.json.JSONObject().put("conv", "chat-1")))
        viewModel = createViewModel()

        viewModel.onQrCodeScanned(scannedQr, ScanIntake.CAMERA)

        assertEquals(scannedQr, args.firstValue.getString("code"))
        assertTrue(viewModel.uiState.value.connectionFlowComplete)
        assertEquals(null, viewModel.uiState.value.error)
        verify(generatePairwiseDidUseCase, never()).invoke(any(), any())
    }

    @Test
    fun `a device that cannot mint roots asks its main device for the code even when its book calls it main`() = runTest(testDispatcher) {
        stubScanReady()
        canMintRoots = false
        whenever(rootRequests.ask(eq("take-code"), any(), any())).thenReturn(com.nyx.nyxchat.domain.devices.RootRequests.Reply.Done(org.json.JSONObject().put("conv", "chat-1")))
        viewModel = createViewModel()

        viewModel.onQrCodeScanned(scannedQr, ScanIntake.CAMERA)

        assertTrue(viewModel.uiState.value.connectionFlowComplete)
        verify(generatePairwiseDidUseCase, never()).invoke(any(), any())
    }

    @Test
    fun `a linked device shows why its main device refused the code, or that it did not answer`() = runTest(testDispatcher) {
        val cases = mapOf(
            com.nyx.nyxchat.domain.devices.RootRequests.Reply.Failed(com.nyx.nyxchat.domain.devices.RootRequests.ERROR_INVALID) to QrScanError.INVALID_FORMAT,
            com.nyx.nyxchat.domain.devices.RootRequests.Reply.Failed(com.nyx.nyxchat.domain.devices.RootRequests.ERROR_KNOWN) to QrScanError.ALREADY_CONTACT,
            com.nyx.nyxchat.domain.devices.RootRequests.Reply.Failed(com.nyx.nyxchat.domain.devices.RootRequests.ERROR_FAILED) to QrScanError.INVITATION_SEND_FAILED,
            com.nyx.nyxchat.domain.devices.RootRequests.Reply.TimedOut to QrScanError.MAIN_DEVICE_AWAY,
            com.nyx.nyxchat.domain.devices.RootRequests.Reply.Failed(com.nyx.nyxchat.domain.devices.RootRequests.ERROR_MAIN_ONLY) to QrScanError.MAIN_DEVICE_ONLY,
        )
        for ((reply, error) in cases) {
            stubScanReady()
            whenever(deviceDirectory.isMain()).thenReturn(false)
            whenever(rootRequests.ask(eq("take-code"), any(), any())).thenReturn(reply)
            viewModel = createViewModel()

            viewModel.onQrCodeScanned(scannedQr, ScanIntake.CAMERA)

            assertEquals(error, viewModel.uiState.value.error)
            assertFalse(viewModel.uiState.value.connectionFlowComplete)
        }
    }

    @Test
    fun `a phone with only mailbox links up still scans, and a failed AUTH closes the DID it made`() = runTest(testDispatcher) {
        stubScanReady()
        connectionStateFlow.value = false
        whenever(observeWebSocketConnectionUseCase.canSend()).thenReturn(true)
        whenever(generatePairwiseDidUseCase(any(), any())).thenReturn(Result.Success("did:peer:2.EzPairwise"))
        whenever(sendAuthMessageUseCase(any(), any())).thenReturn(kotlin.Result.failure(IllegalStateException("refused")))
        viewModel = createViewModel()

        viewModel.onQrCodeScanned(scannedQr, ScanIntake.CAMERA)

        verify(sendAuthMessageUseCase).invoke(any(), any())
        assertEquals(QrScanError.AUTH_SEND_FAILED, viewModel.uiState.value.error)
        verify(receiveDids).discard("did:peer:2.EzPairwise")
    }

    @Test
    fun `scanning with no mediator origin configured generates no DID and reports it`() = runTest(testDispatcher) {
        // Given
        stubScanReady()
        viewModel = createViewModel(origin = null)

        // When
        viewModel.onQrCodeScanned(scannedQr, ScanIntake.CAMERA)

        // Then
        verify(generatePairwiseDidUseCase, never()).invoke(any(), any())
        assertEquals(QrScanError.DID_GENERATION_FAILED, viewModel.uiState.value.error)
        assertNull(viewModel.uiState.value.myDidForContact)
        verify(sendAuthMessageUseCase, never()).invoke(any(), any())
    }

    @Test
    fun `a failed DID generation reports the error and sends nothing`() = runTest(testDispatcher) {
        // Given
        stubScanReady()
        whenever(generatePairwiseDidUseCase(any(), any()))
            .thenReturn(Result.Error(AppError.CryptoError("navia unavailable")))
        viewModel = createViewModel()

        // When
        viewModel.onQrCodeScanned(scannedQr, ScanIntake.CAMERA)

        // Then
        val state = viewModel.uiState.value
        assertNull(state.myDidForContact)
        // No text: Navia's text can quote DIDs
        assertEquals(QrScanError.DID_GENERATION_FAILED, state.error)
        verify(sendAuthMessageUseCase, never()).invoke(any(), any())
    }

    @Test
    fun `a code that passes validation but does not parse reports a parse failure, never the payload`() = runTest(testDispatcher) {
        // Given a code with no nonce: org.json's text would quote the scanned payload
        val missingNonce = """{"did":"did:peer:2.EzScannedContact","name":"Bojana"}"""
        stubScanReady()
        whenever(validateConnectionCodeUseCase(missingNonce)).thenReturn(ValidateConnectionCodeUseCase.Result.Success(true))
        viewModel = createViewModel()

        // When
        viewModel.onQrCodeScanned(missingNonce, ScanIntake.CAMERA)

        // Then
        assertEquals(QrScanError.PARSE_FAILED, viewModel.uiState.value.error)
        verify(generatePairwiseDidUseCase, never()).invoke(any(), any())
    }

    @Test
    fun `a failed AUTH reports a send failure, never the failure's text`() = runTest(testDispatcher) {
        // Given the AUTH fails with text naming a DID
        stubScanReady()
        whenever(generatePairwiseDidUseCase(any(), any())).thenReturn(Result.Success("did:peer:2.EzPairwise"))
        whenever(sendAuthMessageUseCase(any(), any()))
            .thenReturn(kotlin.Result.failure(IllegalStateException("AUTH refused for did:peer:2.EzPairwise")))
        viewModel = createViewModel()

        // When
        viewModel.onQrCodeScanned(scannedQr, ScanIntake.CAMERA)

        // Then
        assertEquals(QrScanError.AUTH_SEND_FAILED, viewModel.uiState.value.error)
    }

    @Test
    fun `a flow that fails after the camera stopped brings the camera back, so the next code can be scanned`() = runTest(testDispatcher) {
        // Given a valid code whose AUTH fails: the valid code stopped the camera
        stubScanReady()
        whenever(generatePairwiseDidUseCase(any(), any())).thenReturn(Result.Success("did:peer:2.EzPairwise"))
        whenever(sendAuthMessageUseCase(any(), any())).thenReturn(kotlin.Result.failure(IllegalStateException("AUTH refused")))
        viewModel = createViewModel()
        advanceUntilIdle() // the camera and permission checks of init have answered

        // When
        viewModel.onQrCodeScanned(scannedQr, ScanIntake.CAMERA)

        // Then the error is on the screen and the scanner runs again
        assertEquals(QrScanError.AUTH_SEND_FAILED, viewModel.uiState.value.error)
        verify(stopQrScanningUseCase).invoke(Unit)
        verify(startQrScanningUseCase).invoke(Unit)
        assertTrue(viewModel.uiState.value.isScanning)
    }

    @Test
    fun `a code that does not parse brings the camera back`() = runTest(testDispatcher) {
        // Given a code that passes validation and has no nonce
        stubScanReady()
        val missingNonce = """{"did":"did:peer:2.EzScannedContact","name":"Bojana","rk":{"ik":"AQEB","otk":"AgIC"}}"""
        whenever(validateConnectionCodeUseCase(missingNonce)).thenReturn(ValidateConnectionCodeUseCase.Result.Success(true))
        viewModel = createViewModel()
        advanceUntilIdle() // the camera and permission checks of init have answered

        // When
        viewModel.onQrCodeScanned(missingNonce, ScanIntake.CAMERA)

        // Then
        assertEquals(QrScanError.PARSE_FAILED, viewModel.uiState.value.error)
        verify(startQrScanningUseCase).invoke(Unit)
    }

    @Test
    fun `a flow that reaches the invite modal leaves the camera stopped for the modal to resume`() = runTest(testDispatcher) {
        // Given a scan through AUTH: the invite modal is asked for
        viewModel = scanThroughAuth()

        // Then no error, the modal is up, and nothing restarted the camera behind it
        assertNull(viewModel.uiState.value.error)
        assertTrue(viewModel.uiState.value.showInviteModal)
        verify(startQrScanningUseCase, never()).invoke(Unit)
    }

    @Test
    fun `a new scan clears the last failure but not what the device lacks`() = runTest(testDispatcher) {
        // Given a failed flow
        stubScanReady()
        whenever(generatePairwiseDidUseCase(any(), any())).thenReturn(Result.Success("did:peer:2.EzPairwise"))
        whenever(sendAuthMessageUseCase(any(), any())).thenReturn(kotlin.Result.failure(IllegalStateException("AUTH refused")))
        viewModel = createViewModel()
        var now = 10_000L
        viewModel.currentTimeMillis = { now }
        viewModel.onQrCodeScanned(scannedQr, ScanIntake.CAMERA)
        assertEquals(QrScanError.AUTH_SEND_FAILED, viewModel.uiState.value.error)

        // When another code is scanned, and this time the AUTH goes through
        now += 3_001L
        whenever(sendAuthMessageUseCase(any(), any())).thenReturn(kotlin.Result.success("auth-id"))
        whenever(getUserProfileUseCase()).thenReturn(GetUserProfileUseCase.Result.NoUser)
        viewModel.onQrCodeScanned(scannedQr, ScanIntake.CAMERA)

        // Then the old failure is not what the screen shows (the new attempt ended on its own, no profile)
        assertEquals(QrScanError.NO_PROFILE, viewModel.uiState.value.error)
    }

    @Test
    fun `every scan error has a message of its own to show`() {
        QrScanError.entries.forEach { error ->
            val res = error.messageRes()
            val text = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>().getString(res)
            assertTrue("$error has no text", text.isNotBlank())
        }
    }

    @Test
    fun `an invite the mediator wants paid for opens the paywall for first contact, with no error text`() = runTest(testDispatcher) {
        viewModel = scanThroughAuth()
        whenever(createConversationUseCase(any())).thenAnswer { kotlin.Result.success(it.arguments[0] as Conversation) }
        whenever(sendInviteMessageUseCase(any(), any(), any(), any(), any(), anyOrNull(), anyOrNull()))
            .thenReturn(kotlin.Result.failure(PaymentRequiredException()))

        viewModel.onInviteCompleted("Bojana sa posla").join()

        assertEquals(com.nyx.nyxchat.domain.pay.PaywallReason.FIRST_CONTACT, paywall.pending.value)
        assertNull(viewModel.uiState.value.error)
        assertFalse(viewModel.uiState.value.connectionFlowComplete)
    }

    @Test
    fun `the person is told once that the invite went out`() = runTest(testDispatcher) {
        // Given an invite that was sent
        viewModel = scanThroughAuth()
        whenever(createConversationUseCase(any())).thenAnswer { kotlin.Result.success(it.arguments[0] as Conversation) }
        whenever(sendInviteMessageUseCase(any(), any(), any(), any(), any(), anyOrNull(), anyOrNull())).thenReturn(kotlin.Result.success("invite-id"))
        viewModel.onInviteCompleted("Bojana sa posla").join()
        assertTrue(viewModel.uiState.value.connectionFlowComplete)

        // When the screen has shown it
        viewModel.onConnectionFlowAcknowledged()

        // Then it is not shown again by a recomposition
        assertFalse(viewModel.uiState.value.connectionFlowComplete)
    }

    @Test
    fun `no DID is created without a server DID`() = runTest(testDispatcher) {
        // Given
        stubScanReady()
        whenever(getServerDidUseCase()).thenReturn(null)
        viewModel = createViewModel()

        // When
        viewModel.onQrCodeScanned(scannedQr, ScanIntake.CAMERA)

        // Then
        assertEquals(QrScanError.SERVER_DID_UNAVAILABLE, viewModel.uiState.value.error)
        verify(generatePairwiseDidUseCase, never()).invoke(any(), any())
    }

    @Test
    fun `a cancellation during the flow sets no error and frees the code`() = runTest(testDispatcher) {
        // Given the AUTH send is cancelled, inside the parse step's try
        stubScanReady()
        whenever(generatePairwiseDidUseCase(any(), any())).thenReturn(Result.Success("did:peer:2.EzPairwise"))
        whenever(sendAuthMessageUseCase(any(), any())).doSuspendableAnswer { throw CancellationException("screen left") }
        viewModel = createViewModel()
        var now = 10_000L
        viewModel.currentTimeMillis = { now }

        // When
        viewModel.onQrCodeScanned(scannedQr, ScanIntake.CAMERA)

        // Then the cancellation is not reported as a parse failure
        assertNull(viewModel.uiState.value.error)
        // and the code can be taken again once the cooldown has passed
        now += 3_001L
        viewModel.onQrCodeScanned(scannedQr, ScanIntake.CAMERA)
        verify(sendAuthMessageUseCase, times(2)).invoke(any(), any())
    }

    @Test
    fun `a cancellation while generating the DID sets no error`() = runTest(testDispatcher) {
        // Given
        stubScanReady()
        whenever(generatePairwiseDidUseCase(any(), any())).doSuspendableAnswer { throw CancellationException("screen left") }
        viewModel = createViewModel()

        // When
        viewModel.onQrCodeScanned(scannedQr, ScanIntake.CAMERA)

        // Then
        assertNull(viewModel.uiState.value.error)
        verify(sendAuthMessageUseCase, never()).invoke(any(), any())
    }

    @Test
    fun `a server DID read that throws reports the DID as unavailable, not a parse failure`() = runTest(testDispatcher) {
        // Given the preferences behind the server DID fail, e.g. a Keystore error whose text names a key
        stubScanReady()
        whenever(getServerDidUseCase()).thenThrow(IllegalStateException("Keystore failure for alias nyx-prefs-key"))
        ShadowLog.clear()
        viewModel = createViewModel()

        // When
        viewModel.onQrCodeScanned(scannedQr, ScanIntake.CAMERA)

        // Then it is not the payload that failed
        val state = viewModel.uiState.value
        assertEquals(QrScanError.SERVER_DID_UNAVAILABLE, state.error)
        assertFalse(state.isProcessingCode)
        verify(generatePairwiseDidUseCase, never()).invoke(any(), any())
        // and the log carries the exception's type only
        val errors = ShadowLog.getLogsForTag("INVITE_FLOW").filter { it.type == Log.ERROR }
        assertEquals(listOf("[SENDER] ❌ Server DID could not be read: IllegalStateException"), errors.map { it.msg })
        assertTrue("Expected no throwable on $errors", errors.all { it.throwable == null })
    }

    @Test
    fun `a cancellation while reading the server DID sets no error`() = runTest(testDispatcher) {
        // Given
        stubScanReady()
        whenever(getServerDidUseCase()).thenThrow(CancellationException("screen left"))
        viewModel = createViewModel()

        // When
        viewModel.onQrCodeScanned(scannedQr, ScanIntake.CAMERA)

        // Then
        assertNull(viewModel.uiState.value.error)
        verify(generatePairwiseDidUseCase, never()).invoke(any(), any())
    }

    @Test
    fun `a profile read that throws reports no profile and stops sending the invite`() = runTest(testDispatcher) {
        // Given the AUTH went out, then the preferences behind the profile fail
        stubScanReady()
        whenever(generatePairwiseDidUseCase(any(), any())).thenReturn(Result.Success(myPairwiseDid))
        whenever(sendAuthMessageUseCase(any(), any())).thenReturn(kotlin.Result.success("auth-id"))
        whenever(getUserProfileUseCase()).thenThrow(IllegalStateException("Keystore failure for alias nyx-prefs-key"))
        ShadowLog.clear()
        viewModel = createViewModel()

        // When
        viewModel.onQrCodeScanned(scannedQr, ScanIntake.CAMERA)

        // Then
        val state = viewModel.uiState.value
        assertEquals(QrScanError.NO_PROFILE, state.error)
        assertFalse("isSendingInvite must not stay set", state.isSendingInvite)
        assertFalse(state.showInviteModal)
        val errors = ShadowLog.getLogsForTag("INVITE_FLOW").filter { it.type == Log.ERROR }
        assertEquals(listOf("[SENDER] ❌ Profile could not be read: IllegalStateException"), errors.map { it.msg })
        assertTrue("Expected no throwable on $errors", errors.all { it.throwable == null })
    }

    @Test
    fun `a cancellation while reading the profile sets no error`() = runTest(testDispatcher) {
        // Given
        stubScanReady()
        whenever(generatePairwiseDidUseCase(any(), any())).thenReturn(Result.Success(myPairwiseDid))
        whenever(sendAuthMessageUseCase(any(), any())).thenReturn(kotlin.Result.success("auth-id"))
        whenever(getUserProfileUseCase()).thenThrow(CancellationException("screen left"))
        viewModel = createViewModel()

        // When
        viewModel.onQrCodeScanned(scannedQr, ScanIntake.CAMERA)

        // Then
        assertNull(viewModel.uiState.value.error)
        assertFalse(viewModel.uiState.value.showInviteModal)
        assertFalse(viewModel.uiState.value.isSendingInvite)
    }

    @Test
    fun `a profile that cannot be read when the invite is completed reports no profile and sends nothing`() = runTest(testDispatcher) {
        // Given a flow through AUTH, then a Keystore failure on the second profile read
        viewModel = scanThroughAuth()
        whenever(getUserProfileUseCase()).thenThrow(IllegalStateException("Keystore failure for alias nyx-prefs-key"))

        // When
        viewModel.onInviteCompleted("Bojana sa posla")

        // Then - the flow stops before anything is written or sent, with a typed error
        assertEquals(QrScanError.NO_PROFILE, viewModel.uiState.value.error)
        assertFalse(viewModel.uiState.value.connectionFlowComplete)
        verify(createConversationUseCase, never()).invoke(any())
        verify(sendInviteMessageUseCase, never()).invoke(any(), any(), any(), any(), any(), anyOrNull(), anyOrNull())
    }

    // one flow per code

    @Test
    fun `the same code read again after the cooldown during a slow AUTH starts no second flow`() = runTest(testDispatcher) {
        // Given a scanned code whose AUTH has not come back yet
        stubScanReady()
        whenever(generatePairwiseDidUseCase(any(), any())).thenReturn(Result.Success(myPairwiseDid))
        val authDone = CompletableDeferred<kotlin.Result<String>>()
        whenever(sendAuthMessageUseCase(any(), any())).doSuspendableAnswer { authDone.await() }
        viewModel = createViewModel()
        var now = 10_000L
        viewModel.currentTimeMillis = { now }
        viewModel.onQrCodeScanned(scannedQr, ScanIntake.CAMERA)

        // When the camera, still pointed at it, reads it again once the cooldown has passed
        now += 3_001L
        viewModel.onQrCodeScanned(scannedQr, ScanIntake.CAMERA)

        // Then the flow ran once: one DID, one AUTH
        verify(validateConnectionCodeUseCase, times(1)).invoke(scannedQr)
        verify(generatePairwiseDidUseCase, times(1)).invoke(any(), any())
        verify(sendAuthMessageUseCase, times(1)).invoke(any(), any())
        authDone.complete(kotlin.Result.failure(IllegalStateException("socket closed")))
    }

    @Test
    fun `a lock ends the flow that runs and forgets the code, so the next session starts clean`() = runTest(testDispatcher) {
        stubScanReady()
        whenever(generatePairwiseDidUseCase(any(), any())).thenReturn(Result.Success(myPairwiseDid))
        val authDone = CompletableDeferred<kotlin.Result<String>>()
        whenever(sendAuthMessageUseCase(any(), any())).doSuspendableAnswer { authDone.await() }
        viewModel = createViewModel()
        var now = 10_000L
        viewModel.currentTimeMillis = { now }
        viewModel.onQrCodeScanned(scannedQr, ScanIntake.CAMERA)
        assertEquals(scannedQr, viewModel.uiState.value.scannedCode)

        locked.value = true
        locked.value = false

        val state = viewModel.uiState.value
        assertEquals("", state.scannedCode)
        assertFalse(state.isProcessingCode)
        assertEquals(null, state.myDidForContact)
        // The same code, read at once after the unlock, is taken as a new one
        now += 1
        viewModel.onQrCodeScanned(scannedQr, ScanIntake.CAMERA)
        verify(validateConnectionCodeUseCase, times(2)).invoke(scannedQr)
    }

    @Test
    fun `a link taken a moment after a scan is not refused by the scan cooldown`() = runTest(testDispatcher) {
        stubScanReady()
        whenever(generatePairwiseDidUseCase(any(), any())).thenReturn(Result.Success(myPairwiseDid))
        whenever(sendAuthMessageUseCase(any(), any())).doSuspendableAnswer { CompletableDeferred<kotlin.Result<String>>().await() }
        whenever(validateConnectionCodeUseCase("another code")).thenReturn(ValidateConnectionCodeUseCase.Result.Success(false))
        viewModel = createViewModel()
        var now = 10_000L
        viewModel.currentTimeMillis = { now }
        viewModel.onQrCodeScanned("another code", ScanIntake.CAMERA)
        now += 500

        viewModel.onQrCodeScanned(scannedQr, ScanIntake.LINK)

        verify(validateConnectionCodeUseCase, times(1)).invoke(scannedQr)
    }

    @Test
    fun `the same code is taken again once its flow has ended`() = runTest(testDispatcher) {
        // Given a scanned code whose flow ended in an error
        stubScanReady()
        whenever(generatePairwiseDidUseCase(any(), any()))
            .thenReturn(Result.Error(AppError.CryptoError("navia unavailable")))
        viewModel = createViewModel()
        var now = 10_000L
        viewModel.currentTimeMillis = { now }
        viewModel.onQrCodeScanned(scannedQr, ScanIntake.CAMERA)

        // When the user points the camera at it again after the cooldown
        now += 3_001L
        viewModel.onQrCodeScanned(scannedQr, ScanIntake.CAMERA)

        // Then it runs again
        verify(generatePairwiseDidUseCase, times(2)).invoke(any(), any())
    }

    // PENDING row before the INVITE

    private val myPairwiseDid = "did:peer:2.EzPairwise"

    /** Scans [scannedQr] through AUTH, so the invite modal is up and [QrScanViewModel.onInviteCompleted] can run. */
    private suspend fun scanThroughAuth(intake: String = ScanIntake.CAMERA): QrScanViewModel {
        stubScanReady()
        whenever(generatePairwiseDidUseCase(any(), any())).thenReturn(Result.Success(myPairwiseDid))
        whenever(sendAuthMessageUseCase(any(), any())).thenReturn(kotlin.Result.success("auth-id"))
        whenever(getUserProfileUseCase()).thenReturn(
            GetUserProfileUseCase.Result.Success(
                testUser("Sara"),
            ),
        )
        return createViewModel().also { it.onQrCodeScanned(scannedQr, intake) }
    }

    @Test
    fun `the host's call order, the modal's dismissal at once and the name after, still sends the invite and closes nothing`() = runTest(testDispatcher) {
        viewModel = scanThroughAuth()
        assertTrue(viewModel.uiState.value.showInviteModal)
        whenever(createConversationUseCase(any())).thenAnswer { kotlin.Result.success(it.arguments[0] as Conversation) }
        whenever(sendInviteMessageUseCase(any(), any(), any(), any(), any(), anyOrNull(), anyOrNull())).thenReturn(kotlin.Result.success("invite-id"))

        // InviteLinkHost shows the modal, which does not suspend, and calls this straight away; the person names the contact later
        viewModel.onInviteModalDismissed()
        viewModel.onInviteCompleted("Bojana sa posla").join()

        verify(sendInviteMessageUseCase).invoke(eq(myPairwiseDid), any(), any(), any(), any(), anyOrNull(), anyOrNull())
        verify(receiveDids, never()).discard(any())
    }

    @Test
    fun `the PENDING conversation is created before the INVITE is sent`() = runTest(testDispatcher) {
        // Given - an accept can only be matched to a row that already exists
        viewModel = scanThroughAuth()
        whenever(createConversationUseCase(any())).thenAnswer { kotlin.Result.success(it.arguments[0] as Conversation) }
        whenever(sendInviteMessageUseCase(any(), any(), any(), any(), any(), anyOrNull(), anyOrNull())).thenReturn(kotlin.Result.success("invite-id"))

        // When
        viewModel.onInviteCompleted("Bojana sa posla")

        // Then
        val created = argumentCaptor<Conversation>()
        inOrder(createConversationUseCase, sendInviteMessageUseCase) {
            verify(createConversationUseCase).invoke(created.capture())
            verify(sendInviteMessageUseCase).invoke(
                eq(myPairwiseDid),
                eq("did:peer:2.EzScannedContact"),
                eq("9f86d081884c7d659a2feaa0c55ad015"),
                eq("Sara"),
                eq(TEST_PEER_BUNDLE.inviteKeys()),
                anyOrNull(),
                anyOrNull(),
            )
        }
        val row = created.firstValue
        assertEquals(ConversationType.DIRECT, row.type)
        assertEquals(ConversationStatus.PENDING, row.status)
        assertEquals(myPairwiseDid, row.participants.single { it.isCurrentUser }.userId)
        assertEquals("did:peer:2.EzScannedContact", row.participants.single { !it.isCurrentUser }.userId)
        assertTrue(viewModel.uiState.value.connectionFlowComplete)
        verify(deleteConversationUseCase, never()).invoke(any(), any(), anyOrNull())
    }

    @Test
    fun `a camera scan hands its intake and nonce to the verification step before the INVITE`() = runTest(testDispatcher) {
        // Given
        viewModel = scanThroughAuth(ScanIntake.CAMERA)
        whenever(createConversationUseCase(any())).thenAnswer { kotlin.Result.success(it.arguments[0] as Conversation) }
        whenever(sendInviteMessageUseCase(any(), any(), any(), any(), any(), anyOrNull(), anyOrNull())).thenReturn(kotlin.Result.success("invite-id"))

        // When
        viewModel.onInviteCompleted("Bojana sa posla")

        // Then - the row exists before it is marked
        val created = argumentCaptor<Conversation>()
        verify(createConversationUseCase).invoke(created.capture())
        inOrder(createConversationUseCase, prepareScanVerificationUseCase, sendInviteMessageUseCase) {
            verify(createConversationUseCase).invoke(any())
            verify(prepareScanVerificationUseCase).invoke(eq(created.firstValue.id), eq(ScanIntake.CAMERA), eq("9f86d081884c7d659a2feaa0c55ad015"))
            verify(sendInviteMessageUseCase).invoke(any(), any(), any(), any(), any(), anyOrNull(), anyOrNull())
        }
    }

    @Test
    fun `a scan that is not from the camera says so to the verification step`() = runTest(testDispatcher) {
        for (intake in listOf(ScanIntake.LINK, ScanIntake.LINK)) {
            // Given
            viewModel = scanThroughAuth(intake)
            whenever(createConversationUseCase(any())).thenAnswer { kotlin.Result.success(it.arguments[0] as Conversation) }
            whenever(sendInviteMessageUseCase(any(), any(), any(), any(), any(), anyOrNull(), anyOrNull())).thenReturn(kotlin.Result.success("invite-id"))

            // When
            viewModel.onInviteCompleted("Bojana sa posla")

            // Then
            verify(prepareScanVerificationUseCase).invoke(any(), eq(intake), any())
            org.mockito.kotlin.clearInvocations(prepareScanVerificationUseCase)
        }
    }

    @Test
    fun `no log line of the scan and invite flow carries a DID, the nonce or a name`() = runTest(testDispatcher) {
        // Given - the whole flow runs: scan, server DID, pairwise DID, AUTH, modal, INVITE
        ShadowLog.clear()
        viewModel = scanThroughAuth()
        whenever(createConversationUseCase(any())).thenAnswer { kotlin.Result.success(it.arguments[0] as Conversation) }
        whenever(sendInviteMessageUseCase(any(), any(), any(), any(), any(), anyOrNull(), anyOrNull())).thenReturn(kotlin.Result.success("invite-id"))

        // When
        viewModel.onInviteCompleted("Bojana sa posla")
        assertTrue(viewModel.uiState.value.connectionFlowComplete)

        // Then the events are logged (debug only: Logger.d is silent in release), but none of the
        // values: not even a DID's truncated prefix
        val lines = ShadowLog.getLogsForTag("INVITE_FLOW").map { it.msg }
        if (BuildConfig.DEBUG) assertTrue("Expected the flow's events in the log", lines.isNotEmpty())
        val values = listOf("did:", "EzServerDid", "EzPairwise", "EzScannedContact", "9f86d081", "Bojana", "Sara")
        val leaks = lines.filter { line -> values.any { line.contains(it) } }
        assertTrue("Expected no identifier or name in $leaks", leaks.isEmpty())
    }

    @Test
    fun `a failed INVITE removes its PENDING conversation and reports the error`() = runTest(testDispatcher) {
        // Given
        viewModel = scanThroughAuth()
        whenever(createConversationUseCase(any())).thenAnswer { kotlin.Result.success(it.arguments[0] as Conversation) }
        whenever(sendInviteMessageUseCase(any(), any(), any(), any(), any(), anyOrNull(), anyOrNull()))
            .thenReturn(kotlin.Result.failure(IllegalStateException("socket closed")))
        whenever(deleteConversationUseCase(any(), any(), anyOrNull())).thenReturn(DeleteConversationUseCase.Result.Success)

        // When
        viewModel.onInviteCompleted("Bojana sa posla")

        // Then - nothing will ever answer that row, so it goes
        val created = argumentCaptor<Conversation>()
        verify(createConversationUseCase).invoke(created.capture())
        verify(deleteConversationUseCase).invoke(created.firstValue.id, false)
        // A typed error: the exception's message never reaches the UI
        assertEquals(QrScanError.INVITATION_SEND_FAILED, viewModel.uiState.value.error)
        assertFalse(viewModel.uiState.value.connectionFlowComplete)
    }

    @Test
    fun `a missing invite key maps to its own error and removes the PENDING conversation, and a passing one leaves Add usable`() = runTest(testDispatcher) {
        for ((permanent, expected) in listOf(true to QrScanError.CODE_NO_LONGER_VALID, false to QrScanError.INVITATION_SEND_FAILED)) {
            viewModel = scanThroughAuth()
            whenever(createConversationUseCase(any())).thenAnswer { kotlin.Result.success(it.arguments[0] as Conversation) }
            whenever(sendInviteMessageUseCase(any(), any(), any(), any(), any(), anyOrNull(), anyOrNull()))
                .thenReturn(kotlin.Result.failure(InviteKeyUnavailableException(permanent)))
            whenever(deleteConversationUseCase(any(), any(), anyOrNull())).thenReturn(DeleteConversationUseCase.Result.Success)

            viewModel.onInviteCompleted("Bojana sa posla")

            assertEquals(expected, viewModel.uiState.value.error)
            assertFalse(viewModel.uiState.value.connectionFlowComplete)
        }
        verify(deleteConversationUseCase, org.mockito.kotlin.times(2)).invoke(any(), any(), anyOrNull())
    }

    @Test
    fun `an INVITE written but not confirmed keeps its PENDING conversation and ends like a sent one`() = runTest(testDispatcher) {
        // Given the inviter may already have the INVITE, and an accept that finds no row is dropped for good
        viewModel = scanThroughAuth()
        whenever(createConversationUseCase(any())).thenAnswer { kotlin.Result.success(it.arguments[0] as Conversation) }
        whenever(sendInviteMessageUseCase(any(), any(), any(), any(), any(), anyOrNull(), anyOrNull()))
            .thenReturn(kotlin.Result.failure(SendUnconfirmedException("The mediator did not answer in time")))

        // When
        viewModel.onInviteCompleted("Bojana sa posla")

        // Then
        verify(deleteConversationUseCase, never()).invoke(any(), any(), anyOrNull())
        assertNull(viewModel.uiState.value.error)
        assertTrue(viewModel.uiState.value.connectionFlowComplete)
    }

    @Test
    fun `no INVITE is sent when the PENDING conversation cannot be created`() = runTest(testDispatcher) {
        // Given
        viewModel = scanThroughAuth()
        whenever(createConversationUseCase(any())).thenReturn(kotlin.Result.failure(IllegalStateException("disk full")))

        // When
        viewModel.onInviteCompleted("Bojana sa posla")

        // Then
        verify(sendInviteMessageUseCase, never()).invoke(any(), any(), any(), any(), any(), anyOrNull(), anyOrNull())
        verify(deleteConversationUseCase, never()).invoke(any(), any(), anyOrNull())
        // A typed error: the exception's message never reaches the UI
        assertEquals(QrScanError.CONVERSATION_CREATE_FAILED, viewModel.uiState.value.error)
        assertFalse(viewModel.uiState.value.connectionFlowComplete)
        // and the log carries the exception's type only. Logger.e is kept in release builds, and
        // with a throwable attached a debug build would print the message and stack unsanitised.
        val errors = ShadowLog.getLogsForTag("INVITE_FLOW").filter { it.type == Log.ERROR }
        assertEquals(listOf("[SENDER] ❌ Failed to create PENDING conversation: IllegalStateException"), errors.map { it.msg })
        assertTrue("Expected no throwable on $errors", errors.all { it.throwable == null })
    }

    // invite links and images

    @Test
    fun `a link accepted by the host makes the calls a scan makes`() = runTest(testDispatcher) {
        stubScanReady()
        connectionStateFlow.value = false
        whenever(generatePairwiseDidUseCase(any(), any())).thenReturn(Result.Success("did:peer:2.EzPairwise"))
        viewModel = createViewModel()

        viewModel.onQrCodeScanned(scannedQr, ScanIntake.LINK)

        verify(validateConnectionCodeUseCase).invoke(scannedQr)
        verify(generatePairwiseDidUseCase)(MEDIATOR_ORIGIN, listOf(BuildConfig.FIXED_MEDIATOR_DID))
        verify(sendAuthMessageUseCase, never()).invoke(any(), any())
    }

    @Test
    fun `a camera code while a link waits starts no flow`() = runTest(testDispatcher) {
        stubScanReady()
        viewModel = createViewModel()
        pendingInvites.offer(scannedQr)

        viewModel.onQrCodeScanned("""{"did":"did:peer:2.EzOther","nonce":"1","name":"Other","rk":${TEST_PEER_BUNDLE.inviteKeys().encoded()}}""", ScanIntake.CAMERA)

        verify(validateConnectionCodeUseCase, never()).invoke(any())
    }

    @Test
    fun `re-entering the scan tab clears the last scan error`() = runTest(testDispatcher) {
        stubScanReady()
        whenever(validateConnectionCodeUseCase("junk")).thenReturn(ValidateConnectionCodeUseCase.Result.Success(false))
        viewModel = createViewModel()
        viewModel.onQrCodeScanned("junk", ScanIntake.CAMERA)
        assertEquals(QrScanError.INVALID_FORMAT, viewModel.uiState.value.error)

        viewModel.onScanScreenVisitChanged()

        assertNull(viewModel.uiState.value.error)
    }

    @Test
    fun `a failure of a flow that came from a link is told as a notice, not inline`() = runTest(testDispatcher) {
        stubScanReady()
        connectionStateFlow.value = false
        whenever(generatePairwiseDidUseCase(any(), any())).thenReturn(Result.Success("did:peer:2.EzPairwise"))
        viewModel = createViewModel()
        val notices = mutableListOf<QrScanError>()
        backgroundScope.launch(testDispatcher) { viewModel.linkFlowErrors.toList(notices) }

        viewModel.onQrCodeScanned(scannedQr, ScanIntake.LINK)
        advanceTimeBy(AFTER_THE_WAIT_MS)

        assertEquals(listOf(QrScanError.NO_INTERNET), notices)
        assertNull(viewModel.uiState.value.error)
    }

    private fun mediatorEndpointRepository(origin: String?): MediatorEndpointRepository = object : MediatorEndpointRepository {
        override fun getServiceEndpoint(): String? = origin
    }

    private companion object {
        const val MEDIATOR_ORIGIN = "https://mediator.example.org"
        const val AFTER_THE_WAIT_MS = AppConstants.WebSocket.SEND_WAIT_FOR_AUTH_MS + 1
    }

    // the contact probe

    @Test
    fun `a scan that names a contact ends before AUTH, with no invite modal, no PENDING row and nothing sent`() = runTest(testDispatcher) {
        stubScanReady()
        whenever(generatePairwiseDidUseCase(any(), any())).thenReturn(Result.Success(myPairwiseDid))
        whenever(recogniseCodeUseCase(any(), any(), any())).thenReturn(KnownChat("chat-1", "Sara"))
        viewModel = createViewModel()

        viewModel.onQrCodeScanned(scannedQr, ScanIntake.CAMERA)

        verify(recogniseCodeUseCase).invoke(eq("did:peer:2.EzScannedContact"), eq("9f86d081884c7d659a2feaa0c55ad015"), eq(myPairwiseDid))
        val state = viewModel.uiState.value
        assertFalse(state.showInviteModal)
        assertFalse(state.isCheckingContact)
        assertNull(state.scannedQrData)
        assertNull(state.error)
        assertEquals("chat-1", state.knownContact?.conversationId)
        assertTrue("a camera scan may be called verified in person", state.knownContact!!.verifiable)
        verify(sendAuthMessageUseCase, never()).invoke(any(), any())
        verify(createConversationUseCase, never()).invoke(any())
        verify(sendInviteMessageUseCase, never()).invoke(any(), any(), any(), any(), any(), anyOrNull(), anyOrNull())
        verify(confirmInPersonUseCase, never()).invoke(any(), any(), any())
    }

    @Test
    fun `a link scan of a contact's code is shown as known but cannot be verified in person, and the tap alone confirms`() = runTest(testDispatcher) {
        stubScanReady()
        whenever(generatePairwiseDidUseCase(any(), any())).thenReturn(Result.Success(myPairwiseDid))
        whenever(recogniseCodeUseCase(any(), any(), any())).thenReturn(KnownChat("chat-1", "Sara"))
        viewModel = createViewModel()

        viewModel.onQrCodeScanned(scannedQr, ScanIntake.LINK)

        val known = viewModel.uiState.value.knownContact!!
        assertFalse(known.verifiable)
        viewModel.onKnownContactShown()
        assertNull(viewModel.uiState.value.knownContact)

        viewModel.onVerifiedInPerson(known)
        verify(confirmInPersonUseCase).invoke("chat-1", "did:peer:2.EzScannedContact", "9f86d081884c7d659a2feaa0c55ad015")
    }

    @Test
    fun `no match shows the invite modal and sends AUTH`() = runTest(testDispatcher) {
        for (intake in listOf(ScanIntake.CAMERA, ScanIntake.LINK)) {
            viewModel = scanThroughAuth(intake)

            assertTrue(intake, viewModel.uiState.value.showInviteModal)
            assertNull(intake, viewModel.uiState.value.knownContact)
            verify(recogniseCodeUseCase).invoke(any(), any(), any())
            org.mockito.kotlin.clearInvocations(recogniseCodeUseCase)
        }
    }

    @Test
    fun `a payload the camera keeps reading is not taken again until it was not read for the cooldown`() = runTest(testDispatcher) {
        stubScanReady()
        whenever(generatePairwiseDidUseCase(any(), any())).thenReturn(Result.Success(myPairwiseDid))
        whenever(sendAuthMessageUseCase(any(), any())).thenReturn(kotlin.Result.success("auth-id"))
        whenever(recogniseCodeUseCase(any(), any(), any())).thenReturn(KnownChat("chat-1", "Sara"))
        viewModel = createViewModel()
        var now = 10_000L
        viewModel.currentTimeMillis = { now }
        viewModel.onQrCodeScanned(scannedQr, ScanIntake.CAMERA)

        // The code stays in view for a minute while the "already your contact" modal is up and closes
        repeat(60) {
            now += 1_000L
            viewModel.onQrCodeScanned(scannedQr, ScanIntake.CAMERA)
        }
        verify(generatePairwiseDidUseCase, times(1)).invoke(any(), any())

        // The camera looks away and comes back
        now += 3_001L
        viewModel.onQrCodeScanned(scannedQr, ScanIntake.CAMERA)
        verify(generatePairwiseDidUseCase, times(2)).invoke(any(), any())
    }

    @Test
    fun `a link or an image of the code just answered is not held off`() = runTest(testDispatcher) {
        stubScanReady()
        whenever(generatePairwiseDidUseCase(any(), any())).thenReturn(Result.Success(myPairwiseDid))
        whenever(sendAuthMessageUseCase(any(), any())).thenReturn(kotlin.Result.success("auth-id"))
        whenever(recogniseCodeUseCase(any(), any(), any())).thenReturn(KnownChat("chat-1", "Sara"))
        viewModel = createViewModel()
        var now = 10_000L
        viewModel.currentTimeMillis = { now }
        viewModel.onQrCodeScanned(scannedQr, ScanIntake.CAMERA)

        now += 3_001L
        viewModel.onQrCodeScanned(scannedQr, ScanIntake.LINK)

        verify(generatePairwiseDidUseCase, times(2)).invoke(any(), any())
    }

    // entering a one-time word code

    private val codeText = WordCode(Bip39Words(TestRecoveryWordlist.file.readLines())).words(ByteArray(10) { (it + 1).toByte() }).joinToString(" ")

    private fun taken() = CodeTake.Taken("did:peer:2.EzOwner", "a".repeat(32), TEST_PEER_BUNDLE.inviteKeys(), TEST_PEER_BUNDLE.kem.copyOf())

    private suspend fun codeRig(): QrScanViewModel {
        stubScanReady()
        whenever(generatePairwiseDidUseCase(any(), any())).thenReturn(Result.Success(myPairwiseDid))
        whenever(sendAuthMessageUseCase.advertise(any())).thenReturn(kotlin.Result.success("auth-id"))
        whenever(getUserProfileUseCase()).thenReturn(GetUserProfileUseCase.Result.Success(testUser("Sara")))
        whenever(createConversationUseCase(any())).thenAnswer { kotlin.Result.success(it.arguments[0] as Conversation) }
        return createViewModel()
    }

    private suspend fun stubInviteSend(first: kotlin.Result<String>, then: kotlin.Result<String> = first) {
        whenever(sendInviteMessageUseCase(any(), any(), any(), any(), any(), anyOrNull(), anyOrNull()))
            .thenReturn(first, then)
    }

    @Test
    fun `a code is taken from a new receive DID with a claim, and the INVITE carries the profile name and note and recognises nothing`() = runTest(testDispatcher) {
        viewModel = codeRig()
        whenever(takeInviteCodeUseCase(any(), any(), any())).thenReturn(taken())
        stubInviteSend(kotlin.Result.success("invite-id"))

        viewModel.onCodeSubmitted(codeText, "hi")

        verify(takeInviteCodeUseCase).invoke(any(), eq(myPairwiseDid), argThat { size == 16 })
        verify(sendInviteMessageUseCase).invoke(eq(myPairwiseDid), eq("did:peer:2.EzOwner"), eq("a".repeat(32)), eq("Sara"), any(), anyOrNull(), eq("hi"))
        verify(recogniseCodeUseCase, never()).invoke(any(), any(), any())
        assertTrue(viewModel.uiState.value.codeEntry.sent)
    }

    @Test
    fun `a linked device sends the code to its main device and takes nothing itself`() = runTest(testDispatcher) {
        viewModel = codeRig()
        whenever(deviceDirectory.isMain()).thenReturn(false)
        val args = argumentCaptor<org.json.JSONObject>()
        whenever(rootRequests.ask(eq("take-code"), args.capture(), any())).thenReturn(com.nyx.nyxchat.domain.devices.RootRequests.Reply.Done(org.json.JSONObject().put("conv", "chat-1")))

        viewModel.onCodeSubmitted(codeText, "hi")

        assertEquals(codeText, args.firstValue.getString("code"))
        verify(takeInviteCodeUseCase, never()).invoke(any(), any(), any())
        verify(generatePairwiseDidUseCase, never()).invoke(any(), any())
        assertTrue(viewModel.uiState.value.codeEntry.sent)
    }

    @Test
    fun `a device that cannot mint roots sends the typed code to its main device and takes nothing itself`() = runTest(testDispatcher) {
        viewModel = codeRig()
        canMintRoots = false
        whenever(rootRequests.ask(eq("take-code"), any(), any())).thenReturn(com.nyx.nyxchat.domain.devices.RootRequests.Reply.Done(org.json.JSONObject().put("conv", "chat-1")))

        viewModel.onCodeSubmitted(codeText, "hi")

        verify(takeInviteCodeUseCase, never()).invoke(any(), any(), any())
        verify(generatePairwiseDidUseCase, never()).invoke(any(), any())
        assertTrue(viewModel.uiState.value.codeEntry.sent)
    }

    @Test
    fun `a linked device whose main device does not answer says so`() = runTest(testDispatcher) {
        viewModel = codeRig()
        whenever(deviceDirectory.isMain()).thenReturn(false)
        whenever(rootRequests.ask(any(), any(), any())).thenReturn(com.nyx.nyxchat.domain.devices.RootRequests.Reply.TimedOut)

        viewModel.onCodeSubmitted(codeText, "")

        assertEquals(CodeEntryProblem.MainDeviceAway, viewModel.uiState.value.codeEntry.problem)
    }

    @Test
    fun `a linked device told that only the main device takes a typed code says so`() = runTest(testDispatcher) {
        viewModel = codeRig()
        whenever(deviceDirectory.isMain()).thenReturn(false)
        whenever(rootRequests.ask(any(), any(), any())).thenReturn(com.nyx.nyxchat.domain.devices.RootRequests.Reply.Failed(com.nyx.nyxchat.domain.devices.RootRequests.ERROR_MAIN_ONLY))

        viewModel.onCodeSubmitted(codeText, "")

        assertEquals(CodeEntryProblem.MainDeviceOnly, viewModel.uiState.value.codeEntry.problem)
    }

    @Test
    fun `what only the main device takes is refused without waiting for a connection`() = runTest(testDispatcher) {
        viewModel = codeRig()
        whenever(deviceDirectory.isMain()).thenReturn(false)
        whenever(rootRequests.refusedHere("take-code")).thenReturn(true)
        connectionStateFlow.value = false
        connectionRig.network.value = NetworkStatus.CONNECTED

        viewModel.onQrCodeScanned(scannedQr, ScanIntake.CAMERA)
        assertEquals(QrScanError.MAIN_DEVICE_ONLY, viewModel.uiState.value.error)

        viewModel.onCodeSubmitted(codeText, "")
        assertEquals(CodeEntryProblem.MainDeviceOnly, viewModel.uiState.value.codeEntry.problem)
        assertFalse(viewModel.uiState.value.codeEntry.isSending)
    }

    @Test
    fun `a take that did not answer is resumed with the same claim and receive DID`() = runTest(testDispatcher) {
        viewModel = codeRig()
        val claims = mutableListOf<List<Byte>>()
        val answers = ArrayDeque(listOf(CodeTake.Unavailable, taken()))
        whenever(takeInviteCodeUseCase(any(), any(), any())).thenAnswer {
            claims += (it.arguments[2] as ByteArray).toList()
            answers.removeFirst()
        }
        stubInviteSend(kotlin.Result.success("invite-id"))

        viewModel.onCodeSubmitted(codeText, "")
        assertEquals(CodeEntryProblem.Failed, viewModel.uiState.value.codeEntry.problem)
        verify(takeInviteCodeUseCase, never()).withdraw(any())
        viewModel.onCodeSubmitted(codeText, "")

        assertEquals(2, claims.size)
        assertEquals(claims[0], claims[1])
        verify(generatePairwiseDidUseCase, times(1)).invoke(any(), any())
        assertTrue(viewModel.uiState.value.codeEntry.sent)
    }

    @Test
    fun `an INVITE that did not leave is retried with the invite already taken, not a second take`() = runTest(testDispatcher) {
        viewModel = codeRig()
        whenever(takeInviteCodeUseCase(any(), any(), any())).thenReturn(taken())
        stubInviteSend(kotlin.Result.failure(IllegalStateException("down")), kotlin.Result.success("invite-id"))

        viewModel.onCodeSubmitted(codeText, "")
        viewModel.onCodeSubmitted(codeText, "")

        verify(takeInviteCodeUseCase, times(1)).invoke(any(), any(), any())
        verify(sendInviteMessageUseCase, times(2)).invoke(eq(myPairwiseDid), any(), any(), any(), any(), anyOrNull(), anyOrNull())
        assertTrue(viewModel.uiState.value.codeEntry.sent)
    }

    @Test
    fun `an INVITE refused for payment keeps the invite taken past the sheet and a lock, for a day`() = runTest(testDispatcher) {
        viewModel = codeRig()
        whenever(takeInviteCodeUseCase(any(), any(), any())).thenReturn(taken())
        stubInviteSend(kotlin.Result.failure(PaymentRequiredException()), kotlin.Result.success("invite-id"))

        viewModel.onCodeSubmitted(codeText, "")
        viewModel.onCodeEntryDismissed()
        locked.value = true
        locked.value = false
        advanceTimeBy(23 * 60 * 60 * 1_000L)
        viewModel.onCodeSubmitted(codeText, "")

        verify(takeInviteCodeUseCase, times(1)).invoke(any(), any(), any())
        verify(sendAuthMessageUseCase, times(2)).advertise(myPairwiseDid)
        verify(sendInviteMessageUseCase, times(2)).invoke(eq(myPairwiseDid), eq("did:peer:2.EzOwner"), any(), any(), any(), anyOrNull(), anyOrNull())
        assertTrue(viewModel.uiState.value.codeEntry.sent)
        verify(takeInviteCodeUseCase, never()).withdraw(any())
    }

    @Test
    fun `an unpaid code is given up after a day`() = runTest(testDispatcher) {
        viewModel = codeRig()
        whenever(takeInviteCodeUseCase(any(), any(), any())).thenReturn(taken())
        stubInviteSend(kotlin.Result.failure(PaymentRequiredException()))
        viewModel.onCodeSubmitted(codeText, "")

        advanceTimeBy(24 * 60 * 60 * 1_000L + 1)

        verify(takeInviteCodeUseCase).withdraw(myPairwiseDid)
    }

    @Test
    fun `an unpaid code that runs out behind the lock withdraws its receive DID after the unlock`() = runTest(testDispatcher) {
        viewModel = codeRig()
        whenever(takeInviteCodeUseCase(any(), any(), any())).thenReturn(taken())
        stubInviteSend(kotlin.Result.failure(PaymentRequiredException()))
        val withdrawn = mutableListOf<String>()
        whenever(takeInviteCodeUseCase.withdraw(any())).doSuspendableAnswer {
            if (locked.value) throw KeyGateClosedException(KeyGate.Site.DATABASE_PASSPHRASE)
            withdrawn += it.getArgument<String>(0)
        }
        viewModel.onCodeSubmitted(codeText, "")
        locked.value = true
        advanceTimeBy(24 * 60 * 60 * 1_000L + 1)
        assertEquals(emptyList<String>(), withdrawn)

        locked.value = false
        runCurrent()

        assertEquals(listOf(myPairwiseDid), withdrawn)
    }

    @Test
    fun `a code that is not valid withdraws the receive DID, and so does closing the sheet after a failure`() = runTest(testDispatcher) {
        viewModel = codeRig()
        whenever(takeInviteCodeUseCase(any(), any(), any())).thenReturn(CodeTake.Invalid, CodeTake.Unavailable)

        viewModel.onCodeSubmitted(codeText, "")
        assertEquals(CodeEntryProblem.Invalid, viewModel.uiState.value.codeEntry.problem)
        verify(takeInviteCodeUseCase, times(1)).withdraw(myPairwiseDid)

        viewModel.onCodeSubmitted(codeText, "")
        verify(takeInviteCodeUseCase, times(1)).withdraw(myPairwiseDid)
        viewModel.onCodeEntryDismissed()
        verify(takeInviteCodeUseCase, times(2)).withdraw(myPairwiseDid)
    }

    @Test
    fun `a code is entered with only mailbox links up, and not with none`() = runTest(testDispatcher) {
        viewModel = codeRig()
        connectionStateFlow.value = false
        whenever(takeInviteCodeUseCase(any(), any(), any())).thenReturn(taken())
        stubInviteSend(kotlin.Result.success("invite-id"))

        viewModel.onCodeSubmitted(codeText, "")
        advanceTimeBy(AFTER_THE_WAIT_MS)
        assertEquals(CodeEntryProblem.NoInternet, viewModel.uiState.value.codeEntry.problem)
        verify(takeInviteCodeUseCase, never()).invoke(any(), any(), any())

        whenever(observeWebSocketConnectionUseCase.canSend()).thenReturn(true)
        viewModel.onCodeSubmitted(codeText, "")
        assertTrue(viewModel.uiState.value.codeEntry.sent)
    }

    // waiting for the socket

    /** A link tapped while the socket is still connecting, the person on no particular screen. */
    private suspend fun linkTappedWhileConnecting(): QrScanViewModel {
        connectionStateFlow.value = false
        return scanThroughAuth(ScanIntake.LINK)
    }

    @Test
    fun `should open the invite sheet for a link whose socket connects three seconds after the tap`() = runTest(testDispatcher) {
        viewModel = linkTappedWhileConnecting()
        assertTrue(viewModel.uiState.value.isConnecting)
        verify(sendAuthMessageUseCase, never()).invoke(any(), any())

        advanceTimeBy(3_000L)
        connectionStateFlow.value = true

        assertTrue(viewModel.uiState.value.showInviteModal)
        assertFalse(viewModel.uiState.value.isConnecting)
        assertNull(pendingInvites.waiting())
    }

    @Test
    fun `should say why a link could not connect and keep the link for another try`() = runTest(testDispatcher) {
        viewModel = linkTappedWhileConnecting()
        val notices = mutableListOf<QrScanError>()
        backgroundScope.launch(testDispatcher) { viewModel.linkFlowErrors.toList(notices) }
        connectionRig.network.value = NetworkStatus.CONNECTED

        advanceTimeBy(AFTER_THE_WAIT_MS)

        assertEquals(listOf(QrScanError.NO_CONNECTION), notices)
        assertEquals(scannedQr, pendingInvites.waiting())
        verify(sendAuthMessageUseCase, never()).invoke(any(), any())
    }

    @Test
    fun `should start no camera scan behind a flow that waits for a connection`() = runTest(testDispatcher) {
        viewModel = linkTappedWhileConnecting()

        viewModel.onQrCodeScanned(scannedQr, ScanIntake.CAMERA)

        verify(generatePairwiseDidUseCase, times(1)).invoke(any(), any())
    }

    @Test
    fun `should send nothing for a scan whose screen is closed while it waits, and go on with a link's`() = runTest(testDispatcher) {
        connectionStateFlow.value = false
        viewModel = scanThroughAuth(ScanIntake.CAMERA)

        viewModel.onScanScreenClosed()
        connectionStateFlow.value = true

        verify(sendAuthMessageUseCase, never()).invoke(any(), any())
        assertFalse(viewModel.uiState.value.isConnecting)

        connectionStateFlow.value = false
        viewModel.onQrCodeScanned(scannedQr, ScanIntake.LINK)
        viewModel.onScanScreenClosed()
        connectionStateFlow.value = true

        verify(sendAuthMessageUseCase).invoke(any(), any())
    }

    @Test
    fun `should send nothing for a code whose sheet is closed while it waits`() = runTest(testDispatcher) {
        viewModel = codeRig()
        connectionStateFlow.value = false
        viewModel.onCodeSubmitted(codeText, "")
        assertTrue(viewModel.uiState.value.codeEntry.isConnecting)

        viewModel.onCodeEntryDismissed()
        connectionStateFlow.value = true

        verify(sendAuthMessageUseCase, never()).advertise(any())
        verify(takeInviteCodeUseCase, never()).invoke(any(), any(), any())
        assertEquals(CodeEntryState(), viewModel.uiState.value.codeEntry)
    }

    @Test
    fun `should ask about a link again after the PIN when a lock ends it while it connects`() = runTest(testDispatcher) {
        viewModel = linkTappedWhileConnecting()

        locked.value = true
        locked.value = false
        connectionStateFlow.value = true

        assertEquals(scannedQr, pendingInvites.waiting())
        verify(sendAuthMessageUseCase, never()).invoke(any(), any())
    }

    @Test
    fun `should not put back a link whose request already went when a lock ends the flow`() = runTest(testDispatcher) {
        whenever(observeWebSocketConnectionUseCase.canSend()).thenReturn(true)
        viewModel = scanThroughAuth(ScanIntake.LINK)
        assertTrue(viewModel.uiState.value.showInviteModal)

        locked.value = true
        locked.value = false

        assertNull(pendingInvites.waiting())
    }

    @Test
    fun `should keep a link for another try when no receive DID could be made`() = runTest(testDispatcher) {
        stubScanReady()
        whenever(generatePairwiseDidUseCase(any(), any())).thenReturn(Result.Error(AppError.CryptoError("navia unavailable")))
        viewModel = createViewModel()

        viewModel.onQrCodeScanned(scannedQr, ScanIntake.LINK)

        assertEquals(scannedQr, pendingInvites.waiting())
    }

    @Test
    fun `should end a waiting scan when the screen closes, a code entered after it as well`() = runTest(testDispatcher) {
        viewModel = codeRig()
        connectionStateFlow.value = false
        viewModel.onQrCodeScanned(scannedQr, ScanIntake.CAMERA)
        viewModel.onCodeSubmitted(codeText, "")

        viewModel.onScanScreenClosed()
        connectionStateFlow.value = true

        verify(sendAuthMessageUseCase, never()).invoke(any(), any())
        verify(takeInviteCodeUseCase, never()).invoke(any(), any(), any())
    }
}
