package com.nyx.nyxchat.ui.whistles.directory

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import com.nyx.nyxchat.domain.model.Result
import com.nyx.nyxchat.domain.whistle.model.OrgDirectory
import com.nyx.nyxchat.domain.whistle.usecase.ObserveOrgDirectoryUseCase
import com.nyx.nyxchat.domain.whistle.usecase.RefreshOrgDirectoryUseCase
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
 * One organisation, read out of the verified directory already on the device.
 *
 * **This screen issues no network request of its own, and must not start doing so.** A
 * `GET /orgs/{id}` here would tell the mediator, at the moment the user opened this screen,
 * exactly which organisation their device is interested in — the linkage `docs/protocols/whistles.md`, "Signed directory" and
 * `docs/protocols/whistles.md`, "Signed directory" exist to prevent. The whole list is fetched and verified as one
 * document; picking one entry out of it costs nothing and reveals nothing.
 *
 * The single-entry re-fetch still happens, but inside the repository at open time, where the
 * request is indistinguishable from actually opening the whistle.
 */
@HiltViewModel
class OrgDetailViewModel @Inject constructor(
    private val observeOrgDirectoryUseCase: ObserveOrgDirectoryUseCase,
    private val refreshOrgDirectoryUseCase: RefreshOrgDirectoryUseCase,
    private val navigationHandler: NavigationHandler,
    savedStateHandle: SavedStateHandle,
) : BaseViewModel() {

    private val orgId: String = savedStateHandle.get<String>(ARG_ORG_ID).orEmpty()

    private val _uiState = MutableStateFlow(OrgDetailUiState())
    val uiState: StateFlow<OrgDetailUiState> = _uiState.asStateFlow()

    /** Guards the one unforced revalidation this screen may trigger while the cache is empty. */
    private var directoryRequested = false

    init {
        if (orgId.isBlank()) {
            _uiState.update { it.copy(isLoading = false, error = WhistleError.GENERIC) }
        } else {
            observeDirectory()
        }
    }

    private fun observeDirectory() {
        viewModelScope.launch {
            observeOrgDirectoryUseCase().collectDirectory(
                TAG,
                onFailure = { _uiState.update { it.copy(isLoading = false, error = WhistleError.GENERIC) } },
                onDirectory = ::onDirectory,
            )
        }
    }

    private fun onDirectory(directory: OrgDirectory?) {
        // Null means nothing has verified on this device yet, which is a loading state rather
        // than a missing organisation. Ask for the document once and keep the spinner up.
        if (directory == null) {
            requestDirectory(force = false)
            return
        }

        val organization = directory.orgs.firstOrNull { it.id == orgId }
        if (organization == null) {
            // The entry was in the list the user tapped and is not in the list now — it was
            // withdrawn, or this build is looking at a different directory. Either way there is
            // nothing verified to render, and rendering a stale copy is the one thing that must
            // not happen.
            Logger.w(TAG, "Organisation is absent from the verified directory")
            _uiState.update {
                it.copy(
                    isLoading = false,
                    organization = null,
                    error = WhistleError.ORG_NOT_LISTED,
                )
            }
            return
        }

        _uiState.update {
            it.copy(isLoading = false, organization = organization.toDetailUi(), error = null)
        }
    }

    /**
     * Revalidates the whole directory — never a single entry.
     *
     * A failure only takes over the screen when there is nothing to show; with an organisation
     * already rendered, a failed revalidation changes nothing the user can act on.
     */
    private fun requestDirectory(force: Boolean) {
        if (!force && directoryRequested) return
        directoryRequested = true

        viewModelScope.launch {
            when (val result = refreshOrgDirectoryUseCase(force)) {
                is Result.Error -> {
                    Logger.w(TAG, "Directory refresh failed")
                    _uiState.update { state ->
                        if (state.organization != null) {
                            state
                        } else {
                            state.copy(isLoading = false, error = result.exception.toWhistleError())
                        }
                    }
                }
                // Fed through directly rather than waiting on the stream. A 304, or a byte
                // identical document, leaves the cache's `MutableStateFlow` holding an equal
                // value, which emits nothing — and the spinner this retry raised would never
                // come down.
                is Result.Success -> onDirectory(result.data)
                Result.Loading -> Unit
            }
        }
    }

    fun onRetry() {
        if (orgId.isBlank()) return
        _uiState.update { it.copy(isLoading = true, error = null) }
        requestDirectory(force = true)
    }

    /**
     * Opens the form. The organisation is re-fetched and its DID re-checked inside
     * `OpenWhistleUseCase`, so a disabled button here is a courtesy rather than the check that
     * matters.
     */
    fun onStartWhistleClicked() {
        if (!_uiState.value.canStartWhistle || orgId.isBlank()) return
        navigationHandler.navigate(Destinations.startWhistleRoute(orgId)) { launchSingleTop = true }
    }

    /**
     * A policy or website link was tapped.
     *
     * Nothing is opened yet: following it leaves the app and hands the organisation's own server
     * the source's IP address, which is exactly the kind of thing a whistle is trying not to
     * give away. The dialog states that before the browser ever starts.
     *
     * Non-https URLs are dropped rather than confirmed — the directory only ever publishes https,
     * so anything else is a malformed entry, not a user choice.
     */
    fun onLinkClicked(url: String) {
        if (!url.startsWith(HTTPS_PREFIX)) {
            Logger.w(TAG, "Refusing a directory link that is not https")
            return
        }
        _uiState.update { it.copy(pendingLinkUrl = url) }
    }

    fun onLinkDismissed() {
        _uiState.update { it.copy(pendingLinkUrl = null) }
    }

    fun onBackClicked() {
        navigationHandler.navigateUp()
    }

    companion object {
        const val ARG_ORG_ID = "orgId"
        private const val TAG = "OrgDetailViewModel"
        private const val HTTPS_PREFIX = "https://"
    }
}
