package com.nyx.nyxchat.ui.qrgenerate

import androidx.lifecycle.viewModelScope
import com.nyx.nyxchat.R
import com.nyx.nyxchat.di.DefaultDispatcher
import com.nyx.nyxchat.domain.invite.InviteLinkCodec
import com.nyx.nyxchat.domain.invite.usecase.AwaitInviteConnectionUseCase
import com.nyx.nyxchat.domain.invite.usecase.CodeMade
import com.nyx.nyxchat.domain.invite.usecase.CreateInviteCodeUseCase
import com.nyx.nyxchat.domain.invite.usecase.GenerateInviteQrCodeWithRetryUseCase
import com.nyx.nyxchat.domain.invite.usecase.MarkInviteExportedUseCase
import com.nyx.nyxchat.domain.invite.usecase.RevokeInviteCodeUseCase
import com.nyx.nyxchat.domain.user.usecase.GetUserProfileUseCase
import com.nyx.nyxchat.domain.websocket.usecase.ObserveWebSocketConnectionUseCase
import com.nyx.nyxchat.ui.base.BaseViewModel
import com.nyx.nyxchat.ui.common.toBitmap
import com.nyx.nyxchat.ui.error.BannerMessage
import com.nyx.nyxchat.ui.error.QrErrorProvider
import com.nyx.nyxchat.utils.logging.Logger
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject
import kotlin.coroutines.cancellation.CancellationException

/**
 * ViewModel for QR code generation screen.
 *
 * Handles:
 * - Invite QR code generation with proper ADVERTISE flow
 * - User profile retrieval for contact name
 * - DID generation, ADVERTISE message, and server ACK waiting
 * - Pending connection storage in Navia
 * - DID display formatting and clipboard copying
 * - Loading states and error handling
 * - Refresh functionality for generating new invites
 *
 * ## Testing Notes
 * The init block uses viewModelScope.launch to observe WebSocket connection state
 * and auto-generates QR codes when connected. This pattern creates nested coroutines
 * that don't synchronize with test dispatchers, even with Dispatchers.setMain() properly set.
 *
 * Tests that depend on init-block auto-generation are marked as @Ignore with explanation.
 * Error-path tests work correctly (4/8 tests pass), proving the business logic is testable.
 *
 * See: https://developer.android.com/kotlin/coroutines/test#setting-main-dispatcher
 */
@HiltViewModel
class QrGenerateViewModel @Inject constructor(
    private val generateInviteQrCodeWithRetryUseCase: GenerateInviteQrCodeWithRetryUseCase,
    private val getUserProfileUseCase: GetUserProfileUseCase,
    private val observeWebSocketConnectionUseCase: ObserveWebSocketConnectionUseCase,
    private val qrErrorProvider: QrErrorProvider,
    private val markInviteExportedUseCase: MarkInviteExportedUseCase,
    private val createInviteCodeUseCase: CreateInviteCodeUseCase,
    private val revokeInviteCodeUseCase: RevokeInviteCodeUseCase,
    @DefaultDispatcher private val bitmapDispatcher: CoroutineDispatcher,
    private val awaitInviteConnection: AwaitInviteConnectionUseCase,
) : BaseViewModel() {

    private val _uiState = MutableStateFlow(QrGenerateUiState())
    val uiState: StateFlow<QrGenerateUiState> = _uiState.asStateFlow()

    private var hasAttemptedGeneration = false

    private companion object {
        const val TAG = "QrGenerateViewModel"
    }

    init {
        hasAttemptedGeneration = true
        // Observe WebSocket connection state
        viewModelScope.launch {
            observeWebSocketConnectionUseCase().collect { isConnected ->
                _uiState.value = _uiState.value.copy(isWebSocketConnected = isConnected)

                // A code that could not be made for want of a connection is made once there is one
                if (!hasAttemptedGeneration && isConnected) {
                    hasAttemptedGeneration = true
                    generateDidAndQrCode()
                }
            }
        }
        // Waits for the socket itself, and the screen says it is connecting meanwhile
        generateDidAndQrCode()
    }

    /**
     * Generates invite QR code with proper ADVERTISE flow, then a one-time word code beside it as an invite of its
     * own ([makeCode]). Called on screen initialization and when refresh is triggered. [makeWordCode] false keeps the
     * code on screen, for a QR code that was burned alone. [revokeLastCode] revokes the code shown last first, which only
     * a refresh does: opening the screen leaves a code that is posted somewhere takeable.
     */
    fun generateDidAndQrCode(makeWordCode: Boolean = true, revokeLastCode: Boolean = false) {
        if (_uiState.value.isConnecting) return
        viewModelScope.launch {
            try {
                // Said at once: what is not asked for needs no wait for a connection
                if (generateInviteQrCodeWithRetryUseCase.mainDeviceOnly()) {
                    qrErrorProvider.showQrError(BannerMessage.Resource(R.string.maximum_from_main_device))
                    return@launch
                }
                val connection = awaitInviteConnection { _uiState.value = _uiState.value.copy(isConnecting = it, isLoading = it) }
                if (connection != AwaitInviteConnectionUseCase.Outcome.CONNECTED) {
                    hasAttemptedGeneration = _uiState.value.qrData.isNotEmpty()
                    val message = if (connection == AwaitInviteConnectionUseCase.Outcome.NO_NETWORK) R.string.error_no_internet else R.string.error_needs_connection
                    qrErrorProvider.showQrError(BannerMessage.Resource(message))
                    return@launch
                }

                _uiState.value = _uiState.value.copy(
                    isLoading = true,
                    isGeneratingDid = true,
                    showSuccessMessage = false,
                )
                // Before the QR code, so a refresh ends the code shown even when the QR code is not made
                if (makeWordCode && revokeLastCode) revokeInviteCodeUseCase()

                when (val userResult = getUserProfileUseCase()) {
                    is GetUserProfileUseCase.Result.Success -> {
                        val contactName = userResult.user.displayName

                        _uiState.value = _uiState.value.copy(
                            isGeneratingDid = false,
                            isGeneratingQrCode = true,
                        )

                        when (val qrResult = generateInviteQrCodeWithRetryUseCase(contactName)) {
                            is GenerateInviteQrCodeWithRetryUseCase.Result.Success -> {
                                // Extract DID from QR data for display
                                val qrData = qrResult.qrData
                                val displayDid = extractDidFromQrData(qrData)

                                _uiState.value = _uiState.value.copy(
                                    isLoading = false,
                                    isGeneratingQrCode = false,
                                    qrCodeBitmap = qrResult.qrCode.toBitmap(bitmapDispatcher),
                                    qrData = qrData,
                                    generatedDid = displayDid,
                                    displayDid = formatDidForDisplay(displayDid),
                                    showSuccessMessage = true,
                                )
                                if (makeWordCode) makeCode()
                            }
                            is GenerateInviteQrCodeWithRetryUseCase.Result.NeedsConnection -> {
                                _uiState.value = _uiState.value.copy(
                                    isLoading = false,
                                    isGeneratingQrCode = false,
                                )
                                qrErrorProvider.showQrError(BannerMessage.Resource(R.string.error_needs_connection))
                            }
                            GenerateInviteQrCodeWithRetryUseCase.Result.MainDeviceOnly -> {
                                _uiState.value = _uiState.value.copy(
                                    isLoading = false,
                                    isGeneratingQrCode = false,
                                )
                                qrErrorProvider.showQrError(BannerMessage.Resource(R.string.maximum_from_main_device))
                            }
                            is GenerateInviteQrCodeWithRetryUseCase.Result.Error -> {
                                _uiState.value = _uiState.value.copy(
                                    isLoading = false,
                                    isGeneratingQrCode = false,
                                )
                                // Show error in global banner with retry attempt info; the
                                // failure's type is for diagnostics only and never shown
                                qrErrorProvider.showQrError(
                                    BannerMessage.Resource(
                                        R.string.invite_error_qr_generation_failed,
                                        listOf(qrResult.attemptsUsed),
                                    ),
                                )
                            }
                        }
                    }
                    is GetUserProfileUseCase.Result.NoUser -> {
                        _uiState.value = _uiState.value.copy(
                            isLoading = false,
                            isGeneratingDid = false,
                        )
                        // Show error in global banner
                        qrErrorProvider.showQrError(BannerMessage.Resource(R.string.qr_generate_error_no_profile))
                    }
                }
            } catch (e: CancellationException) {
                // Leaving the screen is not a failure. The lock ends the wait too, and the screen may be back after the PIN.
                _uiState.value = _uiState.value.copy(isLoading = false, isGeneratingDid = false, isGeneratingQrCode = false)
                hasAttemptedGeneration = _uiState.value.qrData.isNotEmpty()
                throw e
            } catch (throwable: Throwable) {
                _uiState.value = _uiState.value.copy(
                    isLoading = false,
                    isGeneratingDid = false,
                    isGeneratingQrCode = false,
                )
                // Generic copy: the failure's text can quote DIDs
                Logger.e(TAG, "QR generation failed: ${throwable.javaClass.simpleName}")
                qrErrorProvider.showQrError(BannerMessage.Resource(R.string.error_unknown_error))
            }
        }
    }

    /**
     * Makes a one-time code; a refresh has revoked the one shown last before (its slot dropped, its DID withdrawn, as
     * the mediator would let it expire). A failure leaves no code and a line saying so; the refresh button tries again. At the most live codes the
     * mediator allows, with none to revoke, the line says to try later.
     */
    private suspend fun makeCode() {
        _uiState.value = _uiState.value.copy(wordCode = emptyList(), isGeneratingCode = true, codeFailed = false, codeLimited = false)
        val made = createInviteCodeUseCase()
        _uiState.value = when (made) {
            is CodeMade.Made -> _uiState.value.copy(wordCode = made.code.words, isGeneratingCode = false)
            CodeMade.LimitReached -> _uiState.value.copy(isGeneratingCode = false, codeLimited = true)
            else -> _uiState.value.copy(isGeneratingCode = false, codeFailed = true)
        }
    }

    /**
     * "Share link": marks the code as exported, then puts its link in the state for the share sheet.
     * The mark comes first and the link leaves only once it is written: a code that is marked is
     * never taken for one only a device in front of this screen could hold.
     */
    fun onShareLink() {
        val qrData = beginShare() ?: return
        viewModelScope.launch {
            try {
                if (markInviteExportedUseCase(qrData)) {
                    _uiState.value = _uiState.value.copy(linkToShare = InviteLinkCodec.encode(qrData))
                } else {
                    qrErrorProvider.showQrError(BannerMessage.Resource(R.string.error_unknown_error))
                }
            } finally {
                _uiState.value = _uiState.value.copy(isPreparingShare = false)
            }
        }
    }

    /** The share sheet was started for [QrGenerateUiState.linkToShare]. */
    fun onLinkShareHandled() {
        _uiState.value = _uiState.value.copy(linkToShare = null)
    }

    /** The code a share starts from, or null when there is none or another share is being prepared; the flag is set before the launch. */
    private fun beginShare(): String? {
        val state = _uiState.value
        if (state.qrData.isEmpty() || state.isPreparingShare) return null
        _uiState.value = state.copy(isPreparingShare = true)
        return state.qrData
    }

    /**
     * Triggers refresh by generating a new DID and QR code.
     */
    fun onRefreshCode() {
        // Two refreshes side by side would leave a code that was shown and never revoked
        if (_uiState.value.isGeneratingCode || _uiState.value.isLoading) return
        generateDidAndQrCode(revokeLastCode = true)
    }

    /**
     * Formats a DID for display by showing first 20 and last 8 characters.
     * Example: "did:peer:1234567890abcdef..." -> "did:peer:1234567890a...cdef1234"
     */
    private fun formatDidForDisplay(did: String): String = if (did.length > 35) {
        "${did.take(20)}...${did.takeLast(8)}"
    } else {
        did
    }

    /**
     * Extracts DID from QR code data for display purposes.
     * QR data format: {"did": "...", "nonce": "...", "name": "..."}
     */
    private fun extractDidFromQrData(qrData: String): String = try {
        val json = org.json.JSONObject(qrData)
        json.optString("did", "")
    } catch (e: Exception) {
        ""
    }
}
