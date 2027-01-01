package com.nyx.nyxchat.ui.settings

import androidx.lifecycle.viewModelScope
import com.nyx.nyxchat.domain.devices.DeclareLostUseCase
import com.nyx.nyxchat.domain.devices.LinkCode
import com.nyx.nyxchat.domain.devices.LinkDeviceUseCase
import com.nyx.nyxchat.domain.devices.LinkRefusal
import com.nyx.nyxchat.domain.devices.LinkStage
import com.nyx.nyxchat.domain.devices.LinkedDevices
import com.nyx.nyxchat.domain.devices.RelinkAtMaximum
import com.nyx.nyxchat.domain.devices.RemovalState
import com.nyx.nyxchat.domain.devices.UnlinkDeviceUseCase
import com.nyx.nyxchat.domain.tor.usecase.ObservePrivacyLevelUseCase
import com.nyx.nyxchat.ui.base.BaseViewModel
import com.nyx.nyxchat.ui.security.PinStepUp
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import javax.inject.Inject

/** One linked device in the list. [pending] is a device that has been scanned and has not answered yet. */
data class LinkedDeviceRow(
    val id: String,
    val name: String,
    val platform: String,
    val pending: Boolean,
    val linkedBelowMaximum: Boolean = false,
    /** It has given no closing of its DIDs. */
    val cannotBeCut: Boolean = false,
)

enum class LinkedDevicesNotice { LINKED, FAILED, NOT_A_LINK_CODE, UNREACHED_ON_REMOVE }

data class LinkedDevicesUiState(
    val isMain: Boolean = true,
    val devices: List<LinkedDeviceRow> = emptyList(),
    val scanning: Boolean = false,
    val refusal: LinkRefusal? = null,
    val notice: LinkedDevicesNotice? = null,
    val removing: LinkedDeviceRow? = null,
    val busy: Boolean = false,
    /** A link is under way: from the scan until the new device is ready, ended by it failing, a timeout or Cancel. */
    val linking: Boolean = false,
    /** The account is at Maximum, where cutting a device off costs something else. */
    val maximum: Boolean = false,
    /** Contacts that have not been told of a removed device yet. */
    val untold: Int = 0,
    /** The closings of a removed device are held. */
    val held: Boolean = false,
    /** A contact not told yet waits for the next frame to it. */
    val waiting: Boolean = false,
    /** The choice of "lost or stolen" for a device already removed is open. */
    val declaring: Boolean = false,
) {
    /** Whether saying that a removed device was lost or stolen would still send something. */
    val mayDeclare: Boolean get() = held || waiting
}

/** Settings -> Linked devices: the main device's list of linked devices, the scanner that links a new one and the removal of one. */
@HiltViewModel
class LinkedDevicesViewModel @Inject constructor(
    private val devices: LinkedDevices,
    private val link: LinkDeviceUseCase,
    private val unlink: UnlinkDeviceUseCase,
    private val declareLost: DeclareLostUseCase,
    pinStepUp: PinStepUp,
    private val relink: RelinkAtMaximum,
    level: ObservePrivacyLevelUseCase,
    removals: RemovalState,
) : BaseViewModel() {

    val stepUp = pinStepUp.prompt(viewModelScope)

    private val _uiState = MutableStateFlow(LinkedDevicesUiState())
    val uiState: StateFlow<LinkedDevicesUiState> = _uiState.asStateFlow()

    private var linkJob: Job? = null

    init {
        launchWithErrorHandling(showGlobalBanner = false) { link.dropStale() }
        combine(devices.observe(), level(), removals.observeUncuttable()) { rows, at, uncuttable -> Triple(rows, at, uncuttable) }.onEach { (rows, at, uncuttable) ->
            val main = devices.isMain()
            val below = if (main) relink.atMaximum().devices.map { it.id }.toSet() else emptySet()
            _uiState.value = _uiState.value.copy(
                isMain = main,
                maximum = at.maxAnonymity,
                devices = rows.filter { !it.main }.map {
                    LinkedDeviceRow(it.id, it.name, it.platform, pending = it.pending, linkedBelowMaximum = it.id in below, cannotBeCut = it.id in uncuttable)
                },
            )
        }.launchIn(viewModelScope)
        removals.observeUntold().onEach { _uiState.value = _uiState.value.copy(untold = it) }.launchIn(viewModelScope)
        removals.observeHeld().onEach { _uiState.value = _uiState.value.copy(held = it) }.launchIn(viewModelScope)
        removals.observeWaiting().onEach { _uiState.value = _uiState.value.copy(waiting = it) }.launchIn(viewModelScope)
        link.stage.onEach { stage ->
            _uiState.value = _uiState.value.copy(
                linking = stage.active,
                notice = if (stage == LinkStage.FAILED) LinkedDevicesNotice.FAILED else _uiState.value.notice,
            )
            if (stage == LinkStage.FAILED) link.failureShown()
        }.launchIn(viewModelScope)
    }

    fun onLinkClicked() {
        _uiState.value = _uiState.value.copy(scanning = true, refusal = null, notice = null)
    }

    fun onScanCancelled() {
        _uiState.value = _uiState.value.copy(scanning = false)
    }

    /** A code was read by the camera. A refusal or a bad code ends the scan with the reason; a good one asks for the PIN. */
    fun onCodeScanned(text: String) {
        if (!_uiState.value.scanning) return
        _uiState.value = _uiState.value.copy(scanning = false)
        launchWithErrorHandling {
            when (val checked = link.check(text)) {
                LinkDeviceUseCase.Check.NotACode -> _uiState.value = _uiState.value.copy(notice = LinkedDevicesNotice.NOT_A_LINK_CODE)
                is LinkDeviceUseCase.Check.Refused -> _uiState.value = _uiState.value.copy(refusal = checked.reason)
                is LinkDeviceUseCase.Check.Ok -> stepUp.require { startLink(checked.code) }
            }
        }
    }

    private fun startLink(code: LinkCode) {
        _uiState.value = _uiState.value.copy(busy = true)
        linkJob = launchWithErrorHandling(onError = { _uiState.value = _uiState.value.copy(busy = false) }) {
            val outcome = link.link(code)
            _uiState.value = _uiState.value.copy(
                busy = false,
                refusal = (outcome as? LinkDeviceUseCase.Outcome.Refused)?.reason,
                notice = when (outcome) {
                    LinkDeviceUseCase.Outcome.Linked -> LinkedDevicesNotice.LINKED
                    LinkDeviceUseCase.Outcome.Failed -> LinkedDevicesNotice.FAILED
                    is LinkDeviceUseCase.Outcome.Refused -> null
                },
            )
        }
    }

    /** Cancel while a link is under way: the pair is dropped, nothing more is sent and the screen is back to its link button. */
    fun onLinkCancelled() {
        linkJob?.cancel()
        _uiState.value = _uiState.value.copy(busy = false, notice = null)
        launchWithErrorHandling { link.cancel() }
    }

    fun onRemoveClicked(row: LinkedDeviceRow) {
        _uiState.value = _uiState.value.copy(removing = row)
    }

    fun onRemoveDismissed() {
        _uiState.value = _uiState.value.copy(removing = null)
    }

    fun onRemoveConfirmed() = remove(lost = false)

    /** The same removal, of a device the person says was lost or stolen. */
    fun onLostOrStolen() = remove(lost = true)

    private fun remove(lost: Boolean) {
        val row = _uiState.value.removing ?: return
        _uiState.value = _uiState.value.copy(removing = null)
        stepUp.require {
            launchWithErrorHandling {
                val outcome = unlink(row.id, lost)
                if (outcome == UnlinkDeviceUseCase.Outcome.RemovedUnreached) {
                    _uiState.value = _uiState.value.copy(notice = LinkedDevicesNotice.UNREACHED_ON_REMOVE)
                }
            }
        }
    }

    fun onRemovedClicked() {
        if (_uiState.value.mayDeclare) _uiState.value = _uiState.value.copy(declaring = true)
    }

    fun onRemovedDismissed() {
        _uiState.value = _uiState.value.copy(declaring = false)
    }

    /** A device removed before was lost or stolen. */
    fun onRemovedLost() {
        if (!_uiState.value.declaring) return
        _uiState.value = _uiState.value.copy(declaring = false)
        stepUp.require { launchWithErrorHandling { declareLost() } }
    }

    fun onNoticeDismissed() {
        _uiState.value = _uiState.value.copy(notice = null, refusal = null)
    }
}
