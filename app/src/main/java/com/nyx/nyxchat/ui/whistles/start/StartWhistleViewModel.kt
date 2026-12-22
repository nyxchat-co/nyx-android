package com.nyx.nyxchat.ui.whistles.start

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import com.nyx.nyxchat.domain.model.MessageText
import com.nyx.nyxchat.domain.model.Result
import com.nyx.nyxchat.domain.websocket.usecase.ObserveUpdateRequiredUseCase
import com.nyx.nyxchat.domain.whistle.model.OrgDirectory
import com.nyx.nyxchat.domain.whistle.usecase.ObserveOrgDirectoryUseCase
import com.nyx.nyxchat.domain.whistle.usecase.OpenWhistleUseCase
import com.nyx.nyxchat.domain.whistle.usecase.RefreshOrgDirectoryUseCase
import com.nyx.nyxchat.domain.whistle.usecase.WhistleThreadLinkUseCase
import com.nyx.nyxchat.ui.Destinations
import com.nyx.nyxchat.ui.base.BaseViewModel
import com.nyx.nyxchat.ui.navigation.NavigationHandler
import com.nyx.nyxchat.ui.whistles.WhistleError
import com.nyx.nyxchat.ui.whistles.collectDirectory
import com.nyx.nyxchat.ui.whistles.toWhistleError
import com.nyx.nyxchat.utils.logging.Logger
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * The form that opens a whistle.
 *
 * Deliberately thin on inputs: an organisation id, and some text. Every
 * additional field would be another thing the organisation, or the mediator, could use to narrow
 * down who wrote it — so `docs/protocols/whistles.md`, "Handshake messages" puts nothing else in the message, and this
 * screen has nothing else to put there.
 *
 * Like the detail screen, it reads the organisation out of the verified directory already on the
 * device and issues no request of its own; a `GET /orgs/{id}` from here would announce to the
 * mediator which organisation this device is about to whistle to, *before* it does
 * (`docs/protocols/whistles.md`, "Signed directory").
 *
 * **The draft is held in memory only.** It would be easy to mirror it into [SavedStateHandle] so
 * it survives a background kill, and that is deliberately not done: saved state is written to the
 * system's process-death bundle on disk, outside SQLCipher, where the one thing this screen
 * handles — an unsent account of what someone is about to report — would sit in the clear. Losing
 * a draft to a background kill is the better failure.
 */
@HiltViewModel
class StartWhistleViewModel @Inject constructor(
    private val observeOrgDirectoryUseCase: ObserveOrgDirectoryUseCase,
    private val refreshOrgDirectoryUseCase: RefreshOrgDirectoryUseCase,
    private val openWhistleUseCase: OpenWhistleUseCase,
    private val whistleThreadLinkUseCase: WhistleThreadLinkUseCase,
    private val navigationHandler: NavigationHandler,
    observeUpdateRequiredUseCase: ObserveUpdateRequiredUseCase,
    savedStateHandle: SavedStateHandle,
) : BaseViewModel() {

    private val orgId: String = savedStateHandle.get<String>(ARG_ORG_ID).orEmpty()

    private val _uiState = MutableStateFlow(StartWhistleUiState())
    val uiState: StateFlow<StartWhistleUiState> = _uiState.asStateFlow()

    /** Guards the one unforced revalidation this screen may trigger while the cache is empty. */
    private var directoryRequested = false

    init {
        if (orgId.isBlank()) {
            _uiState.update { it.copy(isLoadingOrganization = false, loadError = WhistleError.GENERIC) }
        } else {
            observeDirectory()
            // Tor takes a while to build its circuits: it starts while the report is being written,
            // so the send is not behind it. Nothing is dialled for it before the report is sent.
            whistleThreadLinkUseCase.warmUp()
        }
        viewModelScope.launch {
            observeUpdateRequiredUseCase().collect { required ->
                _uiState.update { it.copy(updateRequired = required != null) }
            }
        }
    }

    private fun observeDirectory() {
        viewModelScope.launch {
            observeOrgDirectoryUseCase().collectDirectory(
                TAG,
                onFailure = {
                    _uiState.update {
                        it.copy(isLoadingOrganization = false, loadError = WhistleError.GENERIC)
                    }
                },
                onDirectory = ::onDirectory,
            )
        }
    }

    private fun onDirectory(directory: OrgDirectory?) {
        if (directory == null) {
            requestDirectory(force = false)
            return
        }

        val organization = directory.orgs.firstOrNull { it.id == orgId }
        if (organization == null) {
            Logger.w(TAG, "Organisation is absent from the verified directory")
            _uiState.update {
                it.copy(
                    isLoadingOrganization = false,
                    organizationDid = "",
                    organizationActive = false,
                    loadError = WhistleError.ORG_NOT_LISTED,
                )
            }
            return
        }

        _uiState.update {
            it.copy(
                isLoadingOrganization = false,
                organizationName = organization.name,
                organizationDid = organization.did,
                organizationActive = organization.active,
                loadError = null,
            )
        }
    }

    private fun requestDirectory(force: Boolean) {
        if (!force && directoryRequested) return
        directoryRequested = true

        viewModelScope.launch {
            when (val result = refreshOrgDirectoryUseCase(force)) {
                is Result.Error -> {
                    Logger.w(TAG, "Directory refresh failed")
                    _uiState.update { state ->
                        if (state.organizationDid.isNotBlank()) {
                            state
                        } else {
                            state.copy(
                                isLoadingOrganization = false,
                                loadError = result.exception.toWhistleError(),
                            )
                        }
                    }
                }
                // Fed through directly: an unchanged document leaves the cache's StateFlow
                // holding an equal value, which emits nothing, and the retry spinner would
                // hang forever waiting for it.
                is Result.Success -> onDirectory(result.data)
                Result.Loading -> Unit
            }
        }
    }

    fun onRetryLoad() {
        if (orgId.isBlank()) return
        _uiState.update { it.copy(isLoadingOrganization = true, loadError = null) }
        requestDirectory(force = true)
    }

    /**
     * Typing clears whatever the last attempt complained about — the message on screen should
     * describe what is there now, not what was there when Send was last pressed.
     */
    fun onMessageChanged(message: String) {
        _uiState.update { it.copy(message = message, validation = null, sendError = null) }
    }

    /**
     * Validates locally, then hands off.
     *
     * The same two checks live in [OpenWhistleUseCase]; repeating them here is what lets the form
     * say which field is wrong instead of surfacing a generic failure. Both measure the draft as
     * [MessageText.sendable] leaves it, U+0000 removed and then trimmed, so a draft of nothing but
     * U+0000 and whitespace is EMPTY here and U+0000 never leaves the device.
     */
    fun onSendClicked() {
        val state = _uiState.value
        if (state.isSending) return

        val message = MessageText.sendable(state.message)
        val validation = when {
            message.isEmpty() -> StartWhistleValidation.EMPTY
            message.length > OpenWhistleUseCase.MAX_FIRST_MESSAGE_LENGTH -> StartWhistleValidation.TOO_LONG
            else -> null
        }
        if (validation != null) {
            _uiState.update { it.copy(validation = validation, sendError = null) }
            return
        }

        if (!state.organizationActive || state.organizationDid.isBlank()) {
            _uiState.update { it.copy(sendError = WhistleError.ORG_INACTIVE) }
            return
        }

        viewModelScope.launch {
            _uiState.update { it.copy(isSending = true, sendError = null, validation = null) }

            // expectedDid pins the whistle to the entry the user actually read. The repository
            // re-fetches and refuses to open if the DID has moved underneath us, so a directory
            // swapped between browsing and sending cannot silently redirect the whistle.
            val result = openWhistleUseCase(
                orgId = orgId,
                expectedDid = state.organizationDid,
                firstMessage = message,
            )

            when (result) {
                is Result.Success -> onWhistleOpened(result.data)
                is Result.Error -> {
                    // No organisation id and no message content: this log line runs on the exact
                    // path where either would be the most damaging thing in Logcat.
                    Logger.w(TAG, "Opening the whistle failed")
                    val error = result.exception.toWhistleError()
                    _uiState.update { it.copy(isSending = false, sendError = error) }
                    // The entry moved underneath the form: pull the fresh one so the screen shows
                    // it and the next Send pins to its DID. The draft stays as typed.
                    if (error == WhistleError.ENTRY_CHANGED) requestDirectory(force = true)
                }
                Result.Loading -> _uiState.update { it.copy(isSending = true) }
            }
        }
    }

    /**
     * The whistle exists now, so the three screens that led here are gone from the back stack:
     * backing out of the conversation returns to the Whistles tab, not to the form that would
     * open a second whistle to the same organisation.
     *
     * The draft is dropped at the same time — it has been sent, and keeping a second copy of it
     * in memory serves nothing.
     */
    private fun onWhistleOpened(conversationId: String) {
        _uiState.update { it.copy(isSending = false, message = "") }

        navigationHandler.navigate(Destinations.chatRoute(conversationId)) {
            popUpTo(Destinations.ORG_DIRECTORY) { inclusive = true }
            launchSingleTop = true
        }
    }

    fun onBackClicked() {
        navigationHandler.navigateUp()
    }

    companion object {
        const val ARG_ORG_ID = "orgId"
        private const val TAG = "StartWhistleViewModel"
    }
}
