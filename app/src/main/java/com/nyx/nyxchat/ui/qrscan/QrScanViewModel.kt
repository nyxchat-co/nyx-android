package com.nyx.nyxchat.ui.qrscan

import androidx.annotation.VisibleForTesting
import androidx.lifecycle.viewModelScope
import com.nyx.nyxchat.domain.auth.AuthenticationStateManager
import com.nyx.nyxchat.domain.auth.unlessLocked
import com.nyx.nyxchat.domain.control.ScanIntake
import com.nyx.nyxchat.domain.conversation.usecase.CreateConversationUseCase
import com.nyx.nyxchat.domain.conversation.usecase.DeleteConversationUseCase
import com.nyx.nyxchat.domain.devices.LinkItems
import com.nyx.nyxchat.domain.devices.RootAccess
import com.nyx.nyxchat.domain.devices.RootRequests
import com.nyx.nyxchat.domain.invite.InviteKeyUnavailableException
import com.nyx.nyxchat.domain.invite.PendingInviteStore
import com.nyx.nyxchat.domain.invite.WordCode
import com.nyx.nyxchat.domain.invite.WordCodeParse
import com.nyx.nyxchat.domain.invite.model.CodeTake
import com.nyx.nyxchat.domain.invite.model.pendingDirectConversation
import com.nyx.nyxchat.domain.invite.usecase.AwaitInviteConnectionUseCase
import com.nyx.nyxchat.domain.invite.usecase.ConfirmInPersonUseCase
import com.nyx.nyxchat.domain.invite.usecase.GeneratePairwiseDidUseCase
import com.nyx.nyxchat.domain.invite.usecase.GetMediatorServiceEndpointUseCase
import com.nyx.nyxchat.domain.invite.usecase.PrepareScanVerificationUseCase
import com.nyx.nyxchat.domain.invite.usecase.RecogniseCodeUseCase
import com.nyx.nyxchat.domain.invite.usecase.SendAuthMessageUseCase
import com.nyx.nyxchat.domain.invite.usecase.SendInviteMessageUseCase
import com.nyx.nyxchat.domain.invite.usecase.TakeInviteCodeUseCase
import com.nyx.nyxchat.domain.model.InviteKeys
import com.nyx.nyxchat.domain.model.Result
import com.nyx.nyxchat.domain.pay.PaymentRequiredException
import com.nyx.nyxchat.domain.pay.PaywallReason
import com.nyx.nyxchat.domain.pay.PaywallRequests
import com.nyx.nyxchat.domain.qr.usecase.CheckCameraHardwareUseCase
import com.nyx.nyxchat.domain.qr.usecase.GetCameraPermissionStateUseCase
import com.nyx.nyxchat.domain.qr.usecase.RequestCameraPermissionUseCase
import com.nyx.nyxchat.domain.qr.usecase.StartQrScanningUseCase
import com.nyx.nyxchat.domain.qr.usecase.StopQrScanningUseCase
import com.nyx.nyxchat.domain.qr.usecase.ValidateConnectionCodeUseCase
import com.nyx.nyxchat.domain.user.usecase.GetUserProfileUseCase
import com.nyx.nyxchat.domain.websocket.model.SendUnconfirmedException
import com.nyx.nyxchat.domain.websocket.usecase.GetServerDidUseCase
import com.nyx.nyxchat.domain.websocket.usecase.ObserveWebSocketConnectionUseCase
import com.nyx.nyxchat.domain.whistle.ReceiveDidFactory
import com.nyx.nyxchat.ui.base.BaseViewModel
import com.nyx.nyxchat.utils.DisplayNameSanitizer
import com.nyx.nyxchat.utils.logging.Logger
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.security.MessageDigest
import java.security.SecureRandom
import javax.inject.Inject

/**
 * ViewModel for QR code scanning screen
 * Handles camera permissions, QR scanning, and code validation
 */
@HiltViewModel
class QrScanViewModel @Inject constructor(
    private val checkCameraHardwareUseCase: CheckCameraHardwareUseCase,
    private val getCameraPermissionStateUseCase: GetCameraPermissionStateUseCase,
    private val requestCameraPermissionUseCase: RequestCameraPermissionUseCase,
    private val startQrScanningUseCase: StartQrScanningUseCase,
    private val stopQrScanningUseCase: StopQrScanningUseCase,
    private val validateConnectionCodeUseCase: ValidateConnectionCodeUseCase,
    private val sendAuthMessageUseCase: SendAuthMessageUseCase,
    private val sendInviteMessageUseCase: SendInviteMessageUseCase,
    private val generatePairwiseDidUseCase: GeneratePairwiseDidUseCase,
    private val getUserProfileUseCase: GetUserProfileUseCase,
    private val observeWebSocketConnectionUseCase: ObserveWebSocketConnectionUseCase,
    private val getServerDidUseCase: GetServerDidUseCase,
    private val createConversationUseCase: CreateConversationUseCase,
    private val deleteConversationUseCase: DeleteConversationUseCase,
    private val getMediatorServiceEndpointUseCase: GetMediatorServiceEndpointUseCase,
    private val pendingInvites: PendingInviteStore,
    private val prepareScanVerificationUseCase: PrepareScanVerificationUseCase,
    private val recogniseCodeUseCase: RecogniseCodeUseCase,
    private val confirmInPersonUseCase: ConfirmInPersonUseCase,
    private val authState: AuthenticationStateManager,
    private val receiveDids: ReceiveDidFactory,
    private val wordCode: WordCode,
    private val takeInviteCodeUseCase: TakeInviteCodeUseCase,
    private val paywall: PaywallRequests,
    private val roots: RootAccess,
    private val awaitInviteConnection: AwaitInviteConnectionUseCase,
) : BaseViewModel() {

    companion object {
        private const val TAG = "INVITE_FLOW"
        private const val MAX_NOTE = 140
        private const val CLAIM_BYTES = 16

        /** How long a code's claim, receive DID and opened invite are kept to resume a failed request; the server serves the same claim for 600 s. */
        private const val ATTEMPT_TTL_MS = 10 * 60 * 1_000L

        /** How long an attempt that waits for a subscription is kept: a code lives a day. */
        private const val UNPAID_ATTEMPT_TTL_MS = 24 * 60 * 60 * 1_000L

        /** The errors that say what this device lacks, not how the last scan went. */
        private val DEVICE_ERRORS = setOf(QrScanError.NO_CAMERA, QrScanError.CAMERA_CHECK_FAILED, QrScanError.PERMISSION_CHECK_FAILED)
    }

    /**
     * Get the server DID used for WebSocket authentication
     */
    private suspend fun getServerDid(): String? = getServerDidUseCase()

    private val _uiState = MutableStateFlow(QrScanUiState())
    val uiState: StateFlow<QrScanUiState> = _uiState.asStateFlow()

    /**
     * The codes whose flow is still running: from the scan until the invite modal is asked for, an
     * error, or a cancel. Read and written on the main thread only, where the camera hands codes in.
     */
    private val codesInFlight = mutableSetOf<String>()

    /** A code whose flow ran, and when the camera last read it. */
    private class AnsweredCode(val code: String, var lastReadAtMs: Long)

    /**
     * The code the last flow was for. The camera keeps reading a code that stays in view, also while
     * a modal is up and after it closes, so a camera read of it is not taken again until the camera
     * has not read it for [QrScanUiState.scanCooldownMs]. Main thread only.
     */
    private var answeredCode: AnsweredCode? = null

    /** The wall clock, for the scan cooldown. */
    @VisibleForTesting
    internal var currentTimeMillis: () -> Long = System::currentTimeMillis

    /** How the code of the flow that runs or ran last reached this device (`ScanIntake`). */
    private var flowIntake: String? = null

    private val _linkFlowErrors = MutableSharedFlow<QrScanError>(extraBufferCapacity = 1)

    /**
     * What went wrong with a flow that started from an invite link: the person is not looking at
     * this screen then, so it is told as a notice, and [QrScanUiState.error] stays empty.
     */
    val linkFlowErrors: SharedFlow<QrScanError> = _linkFlowErrors.asSharedFlow()

    /** What a code's request has made so far, kept in memory to resume it: the claim the mediator stored, our receive DID and the invite the slot held. */
    private class CodeAttempt(val claim: ByteArray) {
        var myDid: String? = null
        var taken: CodeTake.Taken? = null
        var expiry: Job? = null

        /** The INVITE was refused for payment. The code is used up by then, so the attempt outlives the sheet and a lock while the person subscribes. */
        var unpaid = false
    }

    /**
     * The requests that did not finish, by a salted digest of their code. Main thread only; never saved, wiped on success, dismiss, lock and
     * after [ATTEMPT_TTL_MS], and an unpaid one only on success and after [UNPAID_ATTEMPT_TTL_MS].
     */
    private val codeAttempts = mutableMapOf<String, CodeAttempt>()
    private val attemptSalt = ByteArray(CLAIM_BYTES).also(SecureRandom()::nextBytes)

    init {
        checkCameraHardware()
        observeWebSocketConnection()
        routeLinkFlowErrors()
        clearOnLock()
    }

    /** The flow of a scanned code, which a lock ends. */
    private var scanJob: Job? = null

    /** The request of the last one-time code. */
    private var codeJob: Job? = null

    /** The link of a flow that waits for a connection, which a lock that ends the wait puts back. */
    private var waitingLink: String? = null

    /** Waits for the connection a scan's flow needs: null when a frame can leave, else why not. */
    private suspend fun connectionProblem(): QrScanError? {
        waitingLink = _uiState.value.scannedCode.takeIf { flowIntake == ScanIntake.LINK }
        val outcome = awaitInviteConnection { _uiState.value = _uiState.value.copy(isConnecting = it) }
        // Left set when the wait is cancelled
        waitingLink = null
        return when (outcome) {
            AwaitInviteConnectionUseCase.Outcome.CONNECTED -> null
            AwaitInviteConnectionUseCase.Outcome.NO_NETWORK -> QrScanError.NO_INTERNET
            AwaitInviteConnectionUseCase.Outcome.UNREACHABLE -> QrScanError.NO_CONNECTION
        }
    }

    /**
     * A link was taken from its store when the person tapped Add, so a flow that could not send puts it back: "Add <name>?" shows
     * again and the link need not be opened a second time. A newer link that waits there is left.
     */
    private fun keepLink() {
        if (flowIntake == ScanIntake.LINK) putBack(_uiState.value.scannedCode)
    }

    private fun putBack(link: String) {
        if (link.isNotEmpty() && pendingInvites.waiting() == null) pendingInvites.offer(link)
    }

    /**
     * The Scan screen was closed: a camera or image scan and a typed code that still wait for a connection end, with nothing sent.
     * A link's flow is not this screen's.
     */
    fun onScanScreenClosed() {
        if (_uiState.value.isConnecting && flowIntake != ScanIntake.LINK) scanJob?.cancel()
        if (_uiState.value.codeEntry.isConnecting) codeJob?.cancel()
    }

    /**
     * This view model is kept by the activity, so it outlives a lock. A scanned code, a running flow
     * and the answered code are of the session that ended: none may be there when the PIN opens the next one.
     */
    private fun clearOnLock() {
        viewModelScope.launch {
            authState.isLocked.collect { locked ->
                if (!locked) return@collect
                waitingLink?.let(::putBack)
                waitingLink = null
                val running = listOfNotNull(scanJob, codeJob)
                running.forEach { it.cancel() }
                scanJob = null
                codesInFlight.clear()
                answeredCode = null
                flowIntake = null
                _uiState.value = _uiState.value.copy(
                    scannedCode = "",
                    isValidCode = false,
                    isProcessingCode = false,
                    isConnecting = false,
                    scannedQrData = null,
                    myDidForContact = null,
                    isSendingAuth = false,
                    isSendingInvite = false,
                    isCheckingContact = false,
                    knownContact = null,
                    connectionFlowComplete = false,
                    lastScannedTime = 0L,
                    showInviteModal = false,
                    scannedContactName = "",
                    error = _uiState.value.error?.takeIf { it in DEVICE_ERRORS },
                    codeEntry = CodeEntryState(),
                )
                // A request past its take runs to its INVITE whatever the lock; its attempt is wiped after that
                running.forEach { it.join() }
                forgetOpenAttempts()
            }
        }
    }

    private fun routeLinkFlowErrors() {
        viewModelScope.launch {
            _uiState.map { it.error }.distinctUntilChanged().collect { error ->
                if (error != null && flowIntake == ScanIntake.LINK && error !in DEVICE_ERRORS) {
                    _linkFlowErrors.tryEmit(error)
                    _uiState.value = _uiState.value.copy(error = null)
                }
            }
        }
    }

    /**
     * Observe WebSocket connection state
     */
    private fun observeWebSocketConnection() {
        viewModelScope.launch {
            observeWebSocketConnectionUseCase().collect { isConnected ->
                _uiState.value = _uiState.value.copy(isWebSocketConnected = isConnected)
            }
        }
    }

    /**
     * Check if device has camera hardware, then check permissions
     */
    private fun checkCameraHardware() {
        viewModelScope.launch {
            _uiState.value = _uiState.value.copy(isLoading = true)

            when (val result = checkCameraHardwareUseCase(Unit)) {
                is CheckCameraHardwareUseCase.Result.Success -> {
                    if (result.hasCameraHardware) {
                        // Device has camera - check permissions
                        checkCameraPermission()
                    } else {
                        // Device has no camera - show alternative UI
                        _uiState.value = _uiState.value.copy(
                            isLoading = false,
                            hasCameraHardware = false,
                            error = QrScanError.NO_CAMERA,
                        )
                    }
                }
                is CheckCameraHardwareUseCase.Result.Error -> {
                    // If hardware check fails, assume no camera for safety
                    _uiState.value = _uiState.value.copy(
                        isLoading = false,
                        hasCameraHardware = false,
                        error = QrScanError.CAMERA_CHECK_FAILED,
                    )
                }
            }
        }
    }

    /**
     * Check current camera permission state
     */
    fun checkCameraPermission() {
        viewModelScope.launch {
            _uiState.value = _uiState.value.copy(isLoading = true)

            when (val result = getCameraPermissionStateUseCase(Unit)) {
                is GetCameraPermissionStateUseCase.Result.Success -> {
                    _uiState.value = _uiState.value.copy(
                        isLoading = false,
                        cameraPermissionState = result.permissionState,
                    )

                    // If permission is granted, mark as ready for scanning
                    if (result.permissionState == com.nyx.nyxchat.domain.model.CameraPermissionState.GRANTED) {
                        _uiState.value = _uiState.value.copy(isScanning = true)
                    }
                }
                is GetCameraPermissionStateUseCase.Result.Error -> {
                    _uiState.value = _uiState.value.copy(
                        isLoading = false,
                        error = QrScanError.PERMISSION_CHECK_FAILED,
                    )
                }
            }
        }
    }

    /**
     * Request camera permission from user
     */
    fun onCameraPermissionRequested() {
        // The camera preview issues the actual permission request
        _uiState.value = _uiState.value.copy(
            hasRequestedPermission = true,
        )
    }

    /**
     * Start QR code scanning
     */
    private fun startScanning() {
        viewModelScope.launch {
            when (val result = startQrScanningUseCase(Unit)) {
                is StartQrScanningUseCase.Result.Success -> {
                    _uiState.value = _uiState.value.copy(isScanning = true)

                    // Observe scan results
                    result.scanResults.onEach { scanResult ->
                        when (scanResult) {
                            is Result.Success -> {
                                val code = scanResult.data.code
                                onQrCodeScanned(code, ScanIntake.CAMERA)
                            }
                            is Result.Error -> {
                                _uiState.value = _uiState.value.copy(
                                    error = QrScanError.SCAN_FAILED,
                                )
                            }
                            is Result.Loading -> {
                                // Loading state - do nothing, keep scanning
                            }
                        }
                    }.launchIn(viewModelScope)
                }
                is StartQrScanningUseCase.Result.Error -> {
                    _uiState.value = _uiState.value.copy(
                        error = QrScanError.START_FAILED,
                    )
                }
            }
        }
    }

    /**
     * Handle scanned QR code - called from CameraPreview when QR code is detected
     * Implements the complete QR scan flow: parse QR → generate DID → send AUTH → send INVITE
     *
     * A code is taken at most once every [QrScanUiState.scanCooldownMs], and a code whose flow is
     * still running is not taken again until that flow ends: the invite modal asked for, an error,
     * or a cancel. The camera keeps reading the code it points at, so without that a slow AUTH
     * would let the same code start a second flow once the cooldown passed.
     *
     * [intake] is how the code reached this device (`ScanIntake`). It travels with the scan to its
     * PENDING row, where it decides whether the contact can be verified, so there is no default.
     */
    fun onQrCodeScanned(code: String, intake: String) {
        // While "Add <name>?" waits, or a flow waits for a connection, a camera or image code starts no flow behind it
        if (intake != ScanIntake.LINK && (pendingInvites.waiting() != null || _uiState.value.isConnecting)) return

        // The scanned payload carries an invitation DID and its routing keys. It is never
        // logged — a logcat reader would otherwise be able to impersonate the invite.

        val currentTime = currentTimeMillis()
        val currentState = _uiState.value

        // Not a read of the code a flow was just for: it is still in front of the camera
        val answered = answeredCode
        if (intake == ScanIntake.CAMERA && answered != null && answered.code == code && currentTime - answered.lastReadAtMs < currentState.scanCooldownMs) {
            answered.lastReadAtMs = currentTime
            return
        }

        // The cooldown is against the camera reading again; a link was confirmed by the person and, already
        // taken out of the store, would be lost with no word if a scan a moment ago refused it
        if (intake != ScanIntake.LINK && currentTime - currentState.lastScannedTime < currentState.scanCooldownMs) {
            return
        }

        if (code == currentState.scannedCode && currentState.isProcessingCode) {
            return
        }

        // The guard above ends once the code is parsed; this one holds until the flow ends
        if (code in codesInFlight) return
        codesInFlight += code
        answeredCode = AnsweredCode(code, currentTime)
        flowIntake = intake

        scanJob = viewModelScope.launch {
            var cameraStopped = false
            try {
                _uiState.value = _uiState.value.copy(
                    scannedCode = code,
                    isProcessingCode = true,
                    lastScannedTime = currentTime,
                    // The last attempt's failure is old news once another starts; what the device
                    // lacks (a camera, its permission) is not about an attempt and stays
                    error = _uiState.value.error?.takeIf { it in DEVICE_ERRORS },
                )

                // Validate the code format first
                when (val result = validateConnectionCodeUseCase(code)) {
                    is ValidateConnectionCodeUseCase.Result.Success -> {
                        if (result.isValid) {
                            // Stop scanning when valid code is found
                            stopScanning()
                            cameraStopped = true

                            // A linked device holds no root key: its main device takes the code
                            if (roots.isMain()) parseQrCodeAndStartFlow(code, intake) else requestQrThroughMainDevice(code)
                        } else {
                            _uiState.value = _uiState.value.copy(
                                isProcessingCode = false,
                                error = QrScanError.INVALID_FORMAT,
                            )
                        }
                    }
                    is ValidateConnectionCodeUseCase.Result.Error -> {
                        _uiState.value = _uiState.value.copy(
                            isProcessingCode = false,
                            error = QrScanError.VALIDATION_FAILED,
                        )
                    }
                }
            } finally {
                // The flow ends with this job, whichever way it leaves
                codesInFlight -= code
                answeredCode?.takeIf { it.code == code }?.lastReadAtMs = currentTimeMillis()
            }
            // A flow that stopped the camera (a valid code does) and ended in an error, not at the
            // invite modal, has nothing else to bring it back: the person looks at the error with a
            // dead preview. The modal's own close resumes it otherwise.
            val after = _uiState.value
            if (cameraStopped && after.error != null && !after.showInviteModal) resumeScanning()
        }
    }

    /**
     * Parse QR code JSON and start the complete connection flow
     */
    private suspend fun parseQrCodeAndStartFlow(qrCode: String, intake: String) {
        // Only the parse is guarded: a failure further on is not a bad payload
        val scannedData = try {
            // Parse QR JSON: {did, nonce, name, rk: {ik, otk, caps, kh}}
            val qrJson = JSONObject(qrCode)
            ScannedQrData(
                did = qrJson.getString("did"),
                nonce = qrJson.getString("nonce"),
                name = qrJson.getString("name"),
                keys = requireNotNull(InviteKeys.decode(qrJson.getJSONObject("rk"))) { "Bad bundle" },
                intake = intake,
            )
        } catch (e: CancellationException) {
            // The screen went away or the job was cancelled: not a parse failure, and the
            // cancellation has to keep unwinding.
            throw e
        } catch (e: Exception) {
            _uiState.value = _uiState.value.copy(
                isProcessingCode = false,
                // No text: org.json's message can quote the scanned payload
                error = QrScanError.PARSE_FAILED,
            )
            return
        }

        _uiState.value = _uiState.value.copy(
            scannedQrData = scannedData,
            isProcessingCode = false,
        )

        generateDidForContact(scannedData)
    }

    /**
     * Step 1: Get server DID and generate pairwise DID for the scanned contact
     * Following the correct DIDComm pairing protocol:
     * - Server DID (no routing keys) for receiving messages
     * - Pairwise DID (with routing keys) for this specific contact
     */
    private suspend fun generateDidForContact(scannedData: ScannedQrData) {
        when (val minted = mintReceiveDid()) {
            is MintedDid.Failed -> {
                keepLink()
                _uiState.value = _uiState.value.copy(error = minted.error)
            }
            is MintedDid.Ready -> {
                _uiState.value = _uiState.value.copy(myDidForContact = minted.did)
                sendAuthMessage(minted.did, scannedData)
            }
        }
    }

    /** A linked device holds no root key, so the main device takes the scanned code and sends the INVITE (protocol 7.7, `ask` with `take-code`). Nobody names the contact: the chat takes the name the code carries. */
    private suspend fun requestQrThroughMainDevice(qr: String) {
        if (roots.refusedHere(LinkItems.OP_TAKE_CODE)) {
            _uiState.value = _uiState.value.copy(isProcessingCode = false, error = QrScanError.MAIN_DEVICE_ONLY)
            return
        }
        connectionProblem()?.let { problem ->
            keepLink()
            _uiState.value = _uiState.value.copy(isProcessingCode = false, error = problem)
            return
        }
        val reply = roots.ask(LinkItems.OP_TAKE_CODE, JSONObject().put("code", qr))
        _uiState.value = when (reply) {
            is RootRequests.Reply.Done -> _uiState.value.copy(isProcessingCode = false, connectionFlowComplete = true)
            RootRequests.Reply.TimedOut, RootRequests.Reply.NoMainDevice -> {
                keepLink()
                _uiState.value.copy(isProcessingCode = false, error = QrScanError.MAIN_DEVICE_AWAY)
            }
            is RootRequests.Reply.Failed -> _uiState.value.copy(
                isProcessingCode = false,
                error = when (reply.error) {
                    RootRequests.ERROR_INVALID -> QrScanError.INVALID_FORMAT
                    RootRequests.ERROR_KNOWN -> QrScanError.ALREADY_CONTACT
                    RootRequests.ERROR_MAIN_ONLY -> QrScanError.MAIN_DEVICE_ONLY
                    else -> QrScanError.INVITATION_SEND_FAILED
                },
            )
        }
    }

    private sealed interface MintedDid {
        class Ready(val did: String) : MintedDid

        class Failed(val error: QrScanError) : MintedDid
    }

    /** A new receive DID for a contact: a scanned code's and an entered word code's flows both start from it. */
    private suspend fun mintReceiveDid(): MintedDid {
        // The mediator DID that MediatorDidRepository keeps and the dial authenticates with
        val myServerDid = try {
            getServerDid()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // The type only: the message can name a Keystore alias, and a throwable passed to
            // Logger skips its sanitiser.
            Logger.e(TAG, "[SENDER] ❌ Server DID could not be read: ${e.javaClass.simpleName}")
            null
        }
        if (myServerDid == null) return MintedDid.Failed(QrScanError.SERVER_DID_UNAVAILABLE)

        Logger.d(TAG, "[SENDER] Server DID loaded")

        // Generate pairwise DID with routing key pointing to mediator's fixed DID only. The
        // service endpoint is the mediator's own origin (https://host), from the build's mediator URL.
        val serviceEndpoint = getMediatorServiceEndpointUseCase()
        if (serviceEndpoint == null) {
            Logger.e(TAG, "[SENDER] ❌ Mediator origin is not configured")
            return MintedDid.Failed(QrScanError.DID_GENERATION_FAILED)
        }
        return when (
            val result = generatePairwiseDidUseCase(
                serviceEndpoint = serviceEndpoint,
                routingKeys = listOf(com.nyx.nyxchat.BuildConfig.FIXED_MEDIATOR_DID),
            )
        ) {
            is com.nyx.nyxchat.domain.model.Result.Success -> {
                Logger.d(TAG, "[SENDER] Pairwise DID generated")
                MintedDid.Ready(result.data)
            }
            // No text: Navia's message can quote DIDs
            is com.nyx.nyxchat.domain.model.Result.Error -> MintedDid.Failed(QrScanError.DID_GENERATION_FAILED)
            // This shouldn't happen for DID generation
            is com.nyx.nyxchat.domain.model.Result.Loading -> MintedDid.Failed(QrScanError.UNEXPECTED_STATE)
        }
    }

    private fun attemptKey(code: ByteArray): String = MessageDigest.getInstance("SHA-256").run {
        update(attemptSalt)
        digest(code).joinToString("") { "%02x".format(it) }
    }

    /** Wipes the attempt of [key]; its receive DID is withdrawn too when [withdraw], for an attempt that sent nothing and will not be resumed. */
    private fun forgetAttempt(key: String, withdraw: Boolean) {
        val attempt = codeAttempts.remove(key) ?: return
        attempt.expiry?.cancel()
        attempt.claim.fill(0)
        attempt.taken?.kem?.fill(0)
        val did = attempt.myDid
        if (withdraw && did != null) viewModelScope.launch(NonCancellable) { withdraw(did) }
    }

    /** An attempt can run out behind the lock, where the database is closed: the withdrawal it refuses goes out after the next unlock. */
    private suspend fun withdraw(did: String) {
        while (
            !unlessLocked(false) {
                takeInviteCodeUseCase.withdraw(did)
                true
            }
        ) {
            authState.isLocked.first { it }
            authState.isLocked.first { !it }
        }
    }

    /** Wipes every attempt but the unpaid ones. */
    private fun forgetOpenAttempts() {
        codeAttempts.filterValues { !it.unpaid }.keys.forEach { forgetAttempt(it, withdraw = true) }
    }

    private fun expireAfter(ttlMs: Long, key: String, attempt: CodeAttempt) {
        attempt.expiry?.cancel()
        attempt.expiry = viewModelScope.launch {
            delay(ttlMs)
            forgetAttempt(key, withdraw = true)
        }
    }

    /**
     * Sends a request for the one-time word code in [text] (`docs/protocols/word-codes.md`): nothing leaves this device
     * before the person taps send, and the whole exchange runs here. The text is read locally (a bad word or a bad check
     * ends it with no network), a new receive DID is made, the slot is taken from that DID's own link, and the
     * INVITE goes out with the profile's display name and [note]. There is nothing to recognise, and no name of the
     * owner is known: the PENDING row has none until the accept.
     *
     * A request that fails after the mediator stored its claim is resumed by sending the same code again: it reuses the
     * claim, the receive DID and the invite already taken, as the server serves the same claim again but burns the code
     * for any other.
     */
    fun onCodeSubmitted(text: String, note: String) {
        if (_uiState.value.codeEntry.isSending) return
        val code = when (val parsed = wordCode.parse(text)) {
            is WordCodeParse.Valid -> parsed.code
            is WordCodeParse.UnknownWord -> return codeProblem(CodeEntryProblem.UnknownWord(parsed.position))
            WordCodeParse.Checksum -> return codeProblem(CodeEntryProblem.Checksum)
            WordCodeParse.Length -> return codeProblem(CodeEntryProblem.Length)
        }
        _uiState.value = _uiState.value.copy(codeEntry = CodeEntryState(isSending = true))
        codeJob = viewModelScope.launch {
            try {
                if (!roots.isMain() && roots.refusedHere(LinkItems.OP_TAKE_CODE)) return@launch codeProblem(CodeEntryProblem.MainDeviceOnly)
                when (awaitInviteConnection { _uiState.value = _uiState.value.copy(codeEntry = _uiState.value.codeEntry.copy(isConnecting = it)) }) {
                    AwaitInviteConnectionUseCase.Outcome.NO_NETWORK -> codeProblem(CodeEntryProblem.NoInternet)
                    AwaitInviteConnectionUseCase.Outcome.UNREACHABLE -> codeProblem(CodeEntryProblem.NoConnection)
                    AwaitInviteConnectionUseCase.Outcome.CONNECTED ->
                        if (roots.isMain()) requestWithCode(code, DisplayNameSanitizer.cut(note.trim(), MAX_NOTE)) else requestThroughMainDevice(code)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // The type only: a throwable passed to Logger skips its sanitiser
                Logger.e(TAG, "[SENDER] ❌ Code request failed: ${e.javaClass.simpleName}")
                codeProblem(CodeEntryProblem.Failed)
            } finally {
                code.fill(0)
                _uiState.value = _uiState.value.copy(codeEntry = _uiState.value.codeEntry.copy(isSending = false))
            }
        }
    }

    /** A linked device holds no root key, so the main device takes the code and sends the INVITE (protocol 7.7, `ask` with `take-code`). The note stays on this device. */
    private suspend fun requestThroughMainDevice(code: ByteArray) {
        val words = wordCode.words(code).joinToString(" ")
        when (val reply = roots.ask(LinkItems.OP_TAKE_CODE, JSONObject().put("code", words))) {
            is RootRequests.Reply.Done -> _uiState.value = _uiState.value.copy(codeEntry = CodeEntryState(sent = true))
            RootRequests.Reply.TimedOut, RootRequests.Reply.NoMainDevice -> codeProblem(CodeEntryProblem.MainDeviceAway)
            is RootRequests.Reply.Failed -> {
                codeProblem(if (reply.error == RootRequests.ERROR_MAIN_ONLY) CodeEntryProblem.MainDeviceOnly else CodeEntryProblem.Failed)
                Logger.d(TAG, "[SENDER] The code was refused: ${reply.error}")
            }
        }
    }

    private suspend fun requestWithCode(code: ByteArray, note: String) {
        // Before anything is taken: a profile that cannot be read must not burn a code
        val myName = ownName() ?: return codeProblem(CodeEntryProblem.Failed)
        val key = attemptKey(code)
        val attempt = codeAttempts.getOrPut(key) {
            CodeAttempt(ByteArray(CLAIM_BYTES).also(SecureRandom()::nextBytes)).also { expireAfter(ATTEMPT_TTL_MS, key, it) }
        }
        // From the take to the INVITE the request is not cancelled: a lock or a closed screen must not leave a taken code unsent
        withContext(NonCancellable) { resumeRequest(code, key, attempt, myName, note) }
    }

    private suspend fun resumeRequest(code: ByteArray, key: String, attempt: CodeAttempt, myName: String, note: String) {
        val myDid = attempt.myDid ?: when (val minted = mintReceiveDid()) {
            is MintedDid.Ready -> minted.did
            is MintedDid.Failed -> {
                forgetAttempt(key, withdraw = false)
                return codeProblem(CodeEntryProblem.Failed)
            }
        }
        if (attempt.myDid == null) {
            // The mediator routes the accept to our DID only once it is advertised
            if (sendAuthMessageUseCase.advertise(myDid).isFailure) {
                takeInviteCodeUseCase.withdraw(myDid)
                forgetAttempt(key, withdraw = false)
                return codeProblem(CodeEntryProblem.Failed)
            }
            attempt.myDid = myDid
        } else if (attempt.unpaid && sendAuthMessageUseCase.advertise(myDid).isFailure) {
            // The connection it was advertised on may have ended since
            return codeProblem(CodeEntryProblem.Failed)
        }

        val taken = attempt.taken ?: when (val result = takeInviteCodeUseCase(code, myDid, attempt.claim)) {
            is CodeTake.Taken -> result.also { attempt.taken = it }
            CodeTake.Invalid -> {
                forgetAttempt(key, withdraw = true)
                return codeProblem(CodeEntryProblem.Invalid)
            }
            // The attempt stays: the same claim asks again for the same slot
            is CodeTake.RateLimited -> return codeProblem(CodeEntryProblem.RateLimited(result.retryAfterS))
            CodeTake.Unavailable -> return codeProblem(CodeEntryProblem.Failed)
        }

        val pendingRow = pendingDirectConversation(taken.did, myDid, myName, contactName = "")
        if (createConversationUseCase(pendingRow).isFailure) {
            Logger.e(TAG, "[SENDER] ❌ Failed to create PENDING conversation")
            return codeProblem(CodeEntryProblem.Failed)
        }
        val result = sendInviteMessageUseCase(
            myDid,
            taken.did,
            taken.nonce,
            myName,
            taken.keys,
            kem = taken.kem,
            note = note.ifBlank { null },
        )
        if (result.isSuccess || result.exceptionOrNull() is SendUnconfirmedException) {
            // Written, and maybe not answered: the PENDING row stays, as for a scanned code
            forgetAttempt(key, withdraw = false)
            _uiState.value = _uiState.value.copy(codeEntry = CodeEntryState(sent = true))
            Logger.i(TAG, "[SENDER] ✅ Code request sent")
        } else {
            // The INVITE never left, so its row goes; the taken invite and the DID stay for the next try of this code
            deleteConversationUseCase(pendingRow.id)
            if (result.exceptionOrNull() is PaymentRequiredException) {
                if (!attempt.unpaid) {
                    attempt.unpaid = true
                    expireAfter(UNPAID_ATTEMPT_TTL_MS, key, attempt)
                }
                paywall.open(PaywallReason.FIRST_CONTACT)
            }
            codeProblem(CodeEntryProblem.Failed)
        }
    }

    /** The name the INVITE carries, or null when the profile cannot be read. */
    private suspend fun ownName(): String? = try {
        (getUserProfileUseCase() as? GetUserProfileUseCase.Result.Success)?.user?.displayName
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Logger.e(TAG, "[SENDER] ❌ Profile could not be read: ${e.javaClass.simpleName}")
        null
    }

    /** What is wrong with [text] as a code, read locally as the person types: a word that is not one, or a check that fails. Nothing for an unfinished code. */
    fun previewCode(text: String): CodeEntryProblem? = when (val parsed = wordCode.parse(text)) {
        is WordCodeParse.Valid -> null.also { parsed.code.fill(0) }
        is WordCodeParse.UnknownWord -> CodeEntryProblem.UnknownWord(parsed.position)
        WordCodeParse.Checksum -> CodeEntryProblem.Checksum
        WordCodeParse.Length -> null
    }

    private fun codeProblem(problem: CodeEntryProblem) {
        _uiState.value = _uiState.value.copy(codeEntry = CodeEntryState(problem = problem))
    }

    /** The sheet was closed or its sent notice was shown. While the request still waits for a connection, closing ends it. */
    fun onCodeEntryDismissed() {
        val entry = _uiState.value.codeEntry
        if (entry.isSending && !entry.isConnecting) return
        if (entry.isConnecting) codeJob?.cancel()
        forgetOpenAttempts()
        _uiState.value = _uiState.value.copy(codeEntry = CodeEntryState())
    }

    /**
     * Step 2: Send AUTH message to establish connection
     */
    private suspend fun sendAuthMessage(myDid: String, scannedData: ScannedQrData) {
        connectionProblem()?.let { problem ->
            keepLink()
            _uiState.value = _uiState.value.copy(error = problem)
            discardMinted(myDid)
            return
        }

        if (recogniseContact(myDid, scannedData)) {
            discardMinted(myDid)
            return
        }

        _uiState.value = _uiState.value.copy(isSendingAuth = true)

        val result = sendAuthMessageUseCase(myDid, scannedData.did)
        if (result.isSuccess) {
            _uiState.value = _uiState.value.copy(isSendingAuth = false)

            sendInviteMessage(myDid, scannedData)
        } else {
            keepLink()
            _uiState.value = _uiState.value.copy(
                isSendingAuth = false,
                // No text: the failure's message can quote DIDs
                error = QrScanError.AUTH_SEND_FAILED,
            )
            discardMinted(myDid)
        }
    }

    /**
     * Step 1b: looks for a chat of this device in the set the scanned code's owner published. A set
     * that cannot be read or names no chat is not an error: the invite modal follows. On a match the
     * scan ends here and sends nothing: no AUTH, no PENDING row and no INVITE, only the "already in
     * your contacts" modal the host raises.
     *
     * @return whether the code was a contact's
     */
    private suspend fun recogniseContact(myDid: String, scannedData: ScannedQrData): Boolean {
        _uiState.value = _uiState.value.copy(isCheckingContact = true)
        val chat = try {
            recogniseCodeUseCase(scannedData.did, scannedData.nonce, via = myDid)
        } finally {
            _uiState.value = _uiState.value.copy(isCheckingContact = false)
        }
        if (chat == null) return false
        _uiState.value = _uiState.value.copy(
            scannedQrData = null,
            myDidForContact = null,
            scannedCode = "",
            knownContact = KnownContactFound(chat.conversationId, chat.contactName, scannedData.did, scannedData.nonce, verifiable = scannedData.intake == ScanIntake.CAMERA),
        )
        Logger.d(TAG, "[SENDER] The scanned code is a contact's - scan reset")
        return true
    }

    /** The host has shown the "already in your contacts" modal for [QrScanUiState.knownContact]. */
    fun onKnownContactShown() {
        _uiState.value = _uiState.value.copy(knownContact = null)
    }

    /** The person tapped "verified in person" on the modal of [contact]: the chat is marked and the contact is told. */
    fun onVerifiedInPerson(contact: KnownContactFound) {
        viewModelScope.launch {
            try {
                confirmInPersonUseCase(contact.conversationId, contact.codeDid, contact.nonce)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.w(TAG, "[SENDER] Verified in person not recorded: ${e.javaClass.simpleName}")
            }
        }
    }

    /**
     * Step 3: Send INVITE message with nonce and my name
     */
    private suspend fun sendInviteMessage(myDid: String, scannedData: ScannedQrData) {
        connectionProblem()?.let { problem ->
            keepLink()
            _uiState.value = _uiState.value.copy(error = problem)
            discardMinted(myDid)
            return
        }

        _uiState.value = _uiState.value.copy(isSendingInvite = true)

        // Get my profile to send my name. A profile that cannot be read is no profile: the flow
        // ends with an error and the invite is no longer being sent.
        val profileResult = try {
            getUserProfileUseCase()
        } catch (e: CancellationException) {
            _uiState.value = _uiState.value.copy(isSendingInvite = false)
            throw e
        } catch (e: Exception) {
            // The type only, as above
            Logger.e(TAG, "[SENDER] ❌ Profile could not be read: ${e.javaClass.simpleName}")
            GetUserProfileUseCase.Result.NoUser
        }
        when (profileResult) {
            is com.nyx.nyxchat.domain.user.usecase.GetUserProfileUseCase.Result.Success -> {
                val myName = profileResult.user.displayName

                // After successful AUTH, show invite modal to let user name this contact
                _uiState.value = _uiState.value.copy(
                    isSendingInvite = false,
                    showInviteModal = true,
                    scannedContactName = scannedData.name, // Pre-fill with scanned name
                )
                Logger.d(TAG, "[SENDER] 📱 Showing invite modal for the scanned contact")
            }
            is com.nyx.nyxchat.domain.user.usecase.GetUserProfileUseCase.Result.NoUser -> {
                _uiState.value = _uiState.value.copy(
                    isSendingInvite = false,
                    error = QrScanError.NO_PROFILE,
                )
                discardMinted(myDid)
            }
        }
    }

    /**
     * Handle when user completes the invite from the modal
     * This will be called when the GlobalModalManager processes the invite
     *
     * The PENDING conversation is written before the INVITE goes out. The INVITE-ACCEPT can only
     * be matched to a row that already exists, and an accept that arrived before its row would be
     * dropped for good, leaving the inviter ACTIVE and this side with nothing. So a row that cannot
     * be created stops the flow before anything is sent, and a row whose INVITE could not be sent
     * is deleted again: nothing will ever answer it.
     */
    fun onInviteCompleted(contactName: String): Job = viewModelScope.launch {
        val currentState = _uiState.value
        val scannedData = currentState.scannedQrData
        val myDid = currentState.myDidForContact

        if (scannedData != null && myDid != null) {
            // Get my profile to send my name. A profile that cannot be read is no profile: the
            // flow stops before anything is written or sent.
            val profileResult = try {
                getUserProfileUseCase()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // The type only, as in sendInviteMessage
                Logger.e(TAG, "[SENDER] ❌ Profile could not be read: ${e.javaClass.simpleName}")
                GetUserProfileUseCase.Result.NoUser
            }
            when (profileResult) {
                is com.nyx.nyxchat.domain.user.usecase.GetUserProfileUseCase.Result.Success -> {
                    val myName = profileResult.user.displayName
                    val pendingRow = pendingDirectConversation(scannedData.did, myDid, myName, contactName)

                    // Create PENDING conversation in database (listed as waiting until the accept, then expired)
                    val createResult = createConversationUseCase(pendingRow)
                    if (createResult.isFailure) {
                        // The type only: a throwable passed to Logger skips its sanitiser.
                        val failure = createResult.exceptionOrNull()?.javaClass?.simpleName
                        Logger.e(TAG, "[SENDER] ❌ Failed to create PENDING conversation: $failure")
                        // No text: an exception message is not for the UI.
                        _uiState.value = _uiState.value.copy(error = QrScanError.CONVERSATION_CREATE_FAILED)
                        discardMinted(myDid)
                        return@launch
                    }
                    Logger.i(TAG, "[SENDER] ✅ PENDING conversation created")

                    // What the scan keeps for verification; a failure there only leaves it unverifiable
                    prepareScanVerificationUseCase(pendingRow.id, scannedData.intake, scannedData.nonce)

                    // Send INVITE message with the user-provided contact name
                    Logger.i(TAG, "[SENDER] 📤 Sending INVITE")
                    val result = sendInviteMessageUseCase(
                        myDid,
                        scannedData.did,
                        scannedData.nonce,
                        myName,
                        scannedData.keys,
                    )
                    if (result.isSuccess) {
                        _uiState.value = _uiState.value.copy(
                            connectionFlowComplete = true,
                            showInviteModal = false,
                            scannedContactName = "",
                        )
                        Logger.i(TAG, "[SENDER] ✅ Invite sent successfully")
                    } else if (result.exceptionOrNull() is SendUnconfirmedException) {
                        // Written, and the mediator's answer did not come: the inviter may
                        // already have the INVITE and accept it, and an accept that finds no
                        // PENDING row is dropped for good. The row stays and the flow ends
                        // like a sent invite; if the INVITE never arrived, the PENDING row
                        // expires like any unanswered one.
                        _uiState.value = _uiState.value.copy(
                            connectionFlowComplete = true,
                            showInviteModal = false,
                            scannedContactName = "",
                        )
                        Logger.w(TAG, "[SENDER] Invite written, not confirmed - the PENDING conversation stays")
                    } else {
                        // Nothing will answer an INVITE that never left, so its row goes too.
                        val deleted = deleteConversationUseCase(pendingRow.id)
                        if (deleted is DeleteConversationUseCase.Result.Error) {
                            Logger.w(TAG, "[SENDER] Could not remove the PENDING conversation of an unsent INVITE: ${deleted.errorType}")
                        }
                        // No key from the mediator, or not the one the code names, is a code that is no longer
                        // valid; a failure that may pass leaves Add usable
                        val failure = result.exceptionOrNull()
                        val error = when {
                            // The paywall says it; Add stays usable for the next try
                            failure is PaymentRequiredException -> null.also { paywall.open(PaywallReason.FIRST_CONTACT) }
                            failure is InviteKeyUnavailableException && failure.permanent -> QrScanError.CODE_NO_LONGER_VALID
                            else -> QrScanError.INVITATION_SEND_FAILED
                        }
                        _uiState.value = _uiState.value.copy(error = error)
                    }
                }
                is com.nyx.nyxchat.domain.user.usecase.GetUserProfileUseCase.Result.NoUser -> {
                    _uiState.value = _uiState.value.copy(
                        error = QrScanError.NO_PROFILE,
                    )
                }
            }
        }
    }

    /**
     * A scan that fails before the person names the contact leaves its receive DID unused: a mailbox is closed on the
     * mediator and forgotten, and the state no longer names it. A scan that is dropped at the naming modal is left to
     * the orphan sweep: the host closes that modal's callback as soon as it opens, so nothing here can tell a dismissal from a wait.
     */
    private fun discardMinted(did: String) {
        if (_uiState.value.myDidForContact == did) _uiState.value = _uiState.value.copy(myDidForContact = null)
        viewModelScope.launch(NonCancellable) { receiveDids.discard(did) }
    }

    /**
     * Dismiss the invite modal
     */
    fun onInviteModalDismissed() {
        _uiState.value = _uiState.value.copy(
            showInviteModal = false,
            scannedContactName = "",
        )
    }

    /** The scanner has told the person the invite went out. */
    fun onConnectionFlowAcknowledged() {
        _uiState.value = _uiState.value.copy(connectionFlowComplete = false)
    }

    /**
     * The Scan tab is entered or left: the last scan's inline error is old news, while what the
     * device lacks stays. A flow that still runs keeps its state.
     */
    fun onScanScreenVisitChanged() {
        if (codesInFlight.isNotEmpty()) return
        _uiState.value = _uiState.value.copy(error = _uiState.value.error?.takeIf { it in DEVICE_ERRORS })
    }

    /**
     * Clear the error
     */
    fun onErrorDismissed() {
        _uiState.value = _uiState.value.copy(error = null)
    }

    /**
     * Pause QR scanning temporarily (e.g., when modal is shown)
     */
    fun pauseScanning() {
        viewModelScope.launch {
            stopQrScanningUseCase(Unit)
            _uiState.value = _uiState.value.copy(isScanning = false)
            Logger.d(TAG, "[SENDER] 📷 Camera scanning paused")
        }
    }

    /**
     * Resume QR scanning (e.g., when modal is hidden)
     */
    fun resumeScanning() {
        // Only resume if we have camera permission and hardware
        val currentState = _uiState.value
        answeredCode?.lastReadAtMs = currentTimeMillis()
        if (currentState.shouldShowCameraPreview) {
            startScanning()
            Logger.d(TAG, "[SENDER] 📷 Camera scanning resumed")
        }
    }

    /**
     * Stop QR scanning when leaving screen
     */
    fun stopScanning() {
        viewModelScope.launch {
            stopQrScanningUseCase(Unit)
            _uiState.value = _uiState.value.copy(isScanning = false)
        }
    }

    override fun onCleared() {
        super.onCleared()
        stopScanning()
    }
}
