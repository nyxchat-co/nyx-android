package com.nyx.nyxchat.ui.settings.tor

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.nyx.nyxchat.di.ApplicationScope
import com.nyx.nyxchat.domain.auth.isLockRefusal
import com.nyx.nyxchat.domain.devices.RelinkAtMaximum
import com.nyx.nyxchat.domain.devices.RelinkNeed
import com.nyx.nyxchat.domain.push.model.GooglePush
import com.nyx.nyxchat.domain.push.usecase.GetBackgroundDeliverySettingUseCase
import com.nyx.nyxchat.domain.push.usecase.ObserveDistributorInstalledUseCase
import com.nyx.nyxchat.domain.tor.model.InvalidTorBridgesException
import com.nyx.nyxchat.domain.tor.model.PrivacyLevel
import com.nyx.nyxchat.domain.tor.model.TorBridgeConfig
import com.nyx.nyxchat.domain.tor.model.TorRouteState
import com.nyx.nyxchat.domain.tor.model.TorScreen
import com.nyx.nyxchat.domain.tor.model.TorState
import com.nyx.nyxchat.domain.tor.usecase.ApplyTorBridgesUseCase
import com.nyx.nyxchat.domain.tor.usecase.GetRebindProgressUseCase
import com.nyx.nyxchat.domain.tor.usecase.GetTorBridgesUseCase
import com.nyx.nyxchat.domain.tor.usecase.IsTorForAllAvailableUseCase
import com.nyx.nyxchat.domain.tor.usecase.ObservePrivacyLevelUseCase
import com.nyx.nyxchat.domain.tor.usecase.ObserveTorRouteUseCase
import com.nyx.nyxchat.domain.tor.usecase.ObserveTorStateUseCase
import com.nyx.nyxchat.domain.tor.usecase.PrivacyLevelResult
import com.nyx.nyxchat.domain.tor.usecase.ReleaseTorUseCase
import com.nyx.nyxchat.domain.tor.usecase.ResetTorUseCase
import com.nyx.nyxchat.domain.tor.usecase.SetPrivacyLevelUseCase
import com.nyx.nyxchat.domain.tor.usecase.StartTorUseCase
import com.nyx.nyxchat.ui.security.PinStepUp
import com.nyx.nyxchat.ui.security.PinStepUpPrompt
import com.nyx.nyxchat.utils.logging.Logger
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import javax.inject.Inject
import kotlin.coroutines.cancellation.CancellationException

/** What a finished action tells the person. */
enum class TorSettingsNotice {
    /** The webtunnel lines are saved, and a running Tor moved to them. */
    LINES_SAVED,

    /** The webtunnel lines are gone; Nyx uses Snowflake when it needs a bridge. */
    LINES_REMOVED,

    /** Tor's saved state is deleted. */
    RESET,

    /** The action did not finish. */
    FAILED,

    /** Going to a lower privacy level could not be stored, so the level stays as it was. */
    ROUTE_NOT_CHANGED,

    /** The new level holds for this run of the app, but could not be stored: a restart would start on the old one. */
    ROUTE_NOT_SAVED,
}

/**
 * What the Tor screen shows. [webtunnelLines] is the text of the field and is a draft: it is saved
 * only by Apply, which shows while [linesDirty]. [hasSavedLines] is
 * whether saved webtunnel lines exist, for the way back to Snowflake. [toString] leaves the lines
 * out, since a bridge address is not for a log line.
 */
data class TorSettingsUiState(
    val torState: TorState = TorState.Off,
    val route: TorRouteState = TorRouteState(),
    val webtunnelLines: String = "",
    /** The draft, trimmed, differs from the saved text, trimmed. */
    val linesDirty: Boolean = false,
    val hasSavedLines: Boolean = false,
    /** The text of the field was refused by Apply and has not changed since. */
    val linesInvalid: Boolean = false,
    val isApplying: Boolean = false,
    val showResetConfirm: Boolean = false,
    val isResetting: Boolean = false,
    val notice: TorSettingsNotice? = null,
    /** The level in force. */
    val privacyLevel: PrivacyLevel = PrivacyLevel.STANDARD,
    /** This build carries a mediator onion address, so the levels above standard can be offered; without one the selector is hidden. */
    val torForAllAvailable: Boolean = false,
    /** A change of the level is being made. */
    val isSwitchingRoute: Boolean = false,
    /** The level waiting for a confirmation: only a move into or out of maximum asks. */
    val pendingLevel: PrivacyLevel? = null,
    /** What the move to Maximum that waits asks of the devices linked below it. */
    val relink: RelinkNeed = RelinkNeed(),
    /** A linked device picked a level below its main device's: the screen says where to lower it first. */
    val showLowerOnMain: Boolean = false,
    /** The Maximum level was entered and the system may freeze the app: the screen sends the person to the app's settings once. */
    val batteryPromptPending: Boolean = false,
    /** How many of the existing direct chats have moved, how many there are, and how many wait for the contact to answer; [chatsQuiet] says the rest are tried on without one, [chatsBack] says the move is back to the main account. */
    val chatsMoved: Int = 0,
    val chatsTotal: Int = 0,
    val chatsWaiting: Int = 0,
    val chatsQuiet: Boolean = false,
    val chatsBack: Boolean = false,
    /** A UnifiedPush app is installed; until that is known the screen does not say it is missing. */
    val distributorInstalled: Boolean = true,
    /** What Google's push can do here; until that is known the screen does not say how notifications arrive without a UnifiedPush app. */
    val googlePush: GooglePush? = null,
) {
    override fun toString(): String = "TorSettingsUiState(torState=$torState, route=$route, lines=${webtunnelLines.lineSequence().count { it.isNotBlank() }}, linesInvalid=$linesInvalid, " +
        "isApplying=$isApplying, showResetConfirm=$showResetConfirm, isResetting=$isResetting, notice=$notice, " +
        "privacyLevel=$privacyLevel, torForAllAvailable=$torForAllAvailable, isSwitchingRoute=$isSwitchingRoute)"
}

/**
 * Settings, Advanced, Tor: Tor's status, the bridge choice and Reset Tor.
 *
 * Opening the screen is one of the reasons Tor starts. Direct first is the policy and the main
 * account already runs Tor above the standard level, so opening starts it there. At the standard
 * level nothing runs over Tor, so the screen starts nothing and shows no status; a change of level
 * while it is open starts Tor or ends the hold to match. The bridge section is the webtunnel field;
 * Apply saves the lines and shows only while the draft differs from them. A start from here is the screen's own hold:
 * leaving the screen releases it ([ReleaseTorUseCase]), which stops a Tor that nothing else needs
 * and leaves one a whistle that is not closed, or the organisations' list, still asks for.
 * Apply and a confirmed Reset run in the application scope: the person has asked for them, and
 * leaving the screen must not stop one half way. Every Tor call goes through [torCalls], one at a
 * time, and the release is the last of them: a start that had not run by then is skipped, and one
 * that was running ends with a release of its own. The draft of the bridge lines lives here, not in
 * saved instance state, since it holds bridge addresses.
 *
 * The privacy level is picked from a selector; the change runs in the application scope for the same
 * reason as Apply, and the level itself is held by [SetPrivacyLevelUseCase], not by the screen:
 * leaving the screen changes nothing.
 */
@HiltViewModel
class TorSettingsViewModel @Inject constructor(
    private val observeState: ObserveTorStateUseCase,
    private val observeRoute: ObserveTorRouteUseCase,
    private val getBridges: GetTorBridgesUseCase,
    private val applyBridges: ApplyTorBridgesUseCase,
    private val startTor: StartTorUseCase,
    private val releaseTor: ReleaseTorUseCase,
    private val resetTor: ResetTorUseCase,
    private val observePrivacyLevel: ObservePrivacyLevelUseCase,
    isTorForAllAvailable: IsTorForAllAvailableUseCase,
    private val setPrivacyLevel: SetPrivacyLevelUseCase,
    private val relinkAtMaximum: RelinkAtMaximum,
    pinStepUp: PinStepUp,
    private val getRebindProgress: GetRebindProgressUseCase,
    private val getBackgroundDelivery: GetBackgroundDeliverySettingUseCase,
    observeDistributorInstalled: ObserveDistributorInstalledUseCase,
    @ApplicationScope private val appScope: CoroutineScope,
) : ViewModel() {

    private val _uiState = MutableStateFlow(
        getBridges().let { saved ->
            TorSettingsUiState(
                webtunnelLines = saved.webtunnelLines,
                hasSavedLines = saved.webtunnelLines.isNotBlank(),
                torForAllAvailable = isTorForAllAvailable(),
            )
        },
    )
    val uiState: StateFlow<TorSettingsUiState> = _uiState.asStateFlow()

    /** Asks for the PIN in front of a raise that unlinks a device, as removing one does. */
    val stepUp: PinStepUpPrompt = pinStepUp.prompt(viewModelScope)

    /** The Tor calls of this screen, one at a time and in the order they were asked. */
    private val torCalls = Mutex()

    /** The saved webtunnel text; the screen's field is a draft of it. */
    private var savedLines = getBridges().webtunnelLines

    private val screen = TorScreen()

    /** The screen was left: nothing started from now on keeps Tor running. */
    @Volatile private var left = false

    /** A start or an Apply asked Tor to run for the screen, and its hold is not released yet. Read and written with [torCalls] held. */
    private var holding = false

    init {
        observeState().onEach { state -> _uiState.update { it.copy(torState = state) } }.launchIn(viewModelScope)
        observeRoute().onEach { route -> _uiState.update { it.copy(route = route) } }.launchIn(viewModelScope)
        observeDistributorInstalled().onEach { installed -> _uiState.update { it.copy(distributorInstalled = installed) } }.launchIn(viewModelScope)
        viewModelScope.launch {
            runCatching { getBackgroundDelivery().googlePush }.onSuccess { push -> _uiState.update { it.copy(googlePush = push) } }
        }
        setPrivacyLevel.switching.onEach { busy -> _uiState.update { it.copy(isSwitchingRoute = busy) } }.launchIn(viewModelScope)
        observePrivacyLevel().onEach { level ->
            _uiState.update { it.copy(privacyLevel = level) }
            refreshProgress()
            appScope.launch { torCalls.withLock { matchHold(level) } }
        }.launchIn(viewModelScope)
    }

    /**
     * Makes the screen's hold on Tor fit the level: above standard it starts Tor, as opening always did;
     * at standard nothing runs over Tor, so the hold ends. Called with [torCalls] held.
     */
    private suspend fun matchHold(level: PrivacyLevel) {
        if (!level.torForAll) {
            releaseHold()
            return
        }
        try {
            if (!left && !holding) {
                holding = true
                startTor(screen)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.w(TAG, "Tor could not be asked to start (${e.javaClass.simpleName})")
        } finally {
            releaseIfLeft()
        }
    }

    /** The screen is left: its hold on Tor ends, after the call in flight. A later call ends its own ([releaseIfLeft]). */
    public override fun onCleared() {
        left = true
        appScope.launch { torCalls.withLock { releaseIfLeft() } }
        super.onCleared()
    }

    /** Ends the screen's hold on Tor once the screen is gone and something asked for one; a no-op while it is on show. Called with [torCalls] held. */
    private suspend fun releaseIfLeft() {
        if (left) releaseHold()
    }

    /** Ends the screen's hold on Tor, if it has one. Called with [torCalls] held. */
    private suspend fun releaseHold() {
        if (!holding) return
        holding = false
        withContext(NonCancellable) {
            try {
                releaseTor(screen)
            } catch (e: Exception) {
                Logger.w(TAG, "Tor was not released (${e.javaClass.simpleName})")
            }
        }
    }

    fun onLinesChanged(text: String) {
        _uiState.update { it.copy(webtunnelLines = text, linesDirty = text.trim() != savedLines.trim(), linesInvalid = false, notice = null) }
    }

    /** After a failed apply the screen shows what the store holds: a choice may have been saved before the failure. */
    private fun readBack() {
        val stored = getBridges()
        savedLines = stored.webtunnelLines.trim()
        _uiState.update { it.copy(hasSavedLines = savedLines.isNotEmpty(), linesDirty = it.webtunnelLines.trim() != savedLines) }
    }

    /** Drops the saved webtunnel lines, so Snowflake is the bridge again. For lines that could not be reached. */
    fun onUseSnowflakeClicked() {
        _uiState.update { it.copy(webtunnelLines = "") }
        onApplyClicked()
    }

    /** Saves the lines and moves a running Tor to them. Ignored while an earlier Apply runs. */
    fun onApplyClicked() {
        val state = _uiState.value
        if (state.isApplying) return
        _uiState.update { it.copy(isApplying = true, linesInvalid = false, notice = null) }
        val draft = state.webtunnelLines
        appScope.launch {
            torCalls.withLock {
                val config = TorBridgeConfig(draft)
                try {
                    applyBridges(config)
                    savedLines = config.webtunnelLines.trim()
                    val removed = savedLines.isEmpty()
                    _uiState.update {
                        it.copy(
                            webtunnelLines = savedLines,
                            linesDirty = false,
                            hasSavedLines = !removed,
                            notice = if (removed) TorSettingsNotice.LINES_REMOVED else TorSettingsNotice.LINES_SAVED,
                        )
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: InvalidTorBridgesException) {
                    _uiState.update { it.copy(linesInvalid = true) }
                } catch (e: Exception) {
                    Logger.w(TAG, "The bridge choice was not applied (${e.javaClass.simpleName})")
                    readBack()
                    _uiState.update { it.copy(notice = TorSettingsNotice.FAILED) }
                } finally {
                    _uiState.update { it.copy(isApplying = false) }
                    releaseIfLeft()
                }
            }
        }
    }

    /** The screen sent the person to the app's settings. */
    fun onBatteryPromptShown() {
        _uiState.update { it.copy(batteryPromptPending = false) }
    }

    /** A level of the selector was pressed. A move into or out of maximum asks first; the others change at once. */
    fun onPrivacyLevelSelected(level: PrivacyLevel) {
        val state = _uiState.value
        if (state.isSwitchingRoute || level == state.privacyLevel) return
        if (level.torForAll && !state.torForAllAvailable) return
        if (level.maxAnonymity || state.privacyLevel.maxAnonymity) {
            askToConfirm(level)
            return
        }
        applyLevel(level)
    }

    /** The sheet that asks before a move into or out of maximum; a linked device that may not go that low is told why instead. */
    private fun askToConfirm(level: PrivacyLevel) {
        viewModelScope.launch {
            try {
                val belowMain = setPrivacyLevel.isBelowMain(level)
                // Named before the level changes: what a move into Maximum unlinks
                val relink = if (level.maxAnonymity) relinkAtMaximum.need() else RelinkNeed()
                _uiState.update { it.copy(pendingLevel = level.takeUnless { belowMain }, relink = relink, showLowerOnMain = belowMain, notice = null) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (e.isLockRefusal()) return@launch
                Logger.w(TAG, "The level of the main device was not read (${e.javaClass.simpleName})")
                _uiState.update { it.copy(notice = TorSettingsNotice.FAILED) }
            }
        }
    }

    fun onLowerOnMainDismissed() {
        _uiState.update { it.copy(showLowerOnMain = false) }
    }

    fun onLevelDismissed() {
        _uiState.update { it.copy(pendingLevel = null) }
    }

    fun onLevelConfirmed() {
        val level = _uiState.value.pendingLevel ?: return
        val unlink = _uiState.value.relink.devices.map { it.id }
        // Closed without the PIN, the sheet stays and the level is as it was
        if (unlink.isEmpty()) confirmed(level, unlink) else stepUp.require { confirmed(level, unlink) }
    }

    private fun confirmed(level: PrivacyLevel, unlink: List<String>) {
        _uiState.update { it.copy(pendingLevel = null) }
        if (_uiState.value.isSwitchingRoute || level == _uiState.value.privacyLevel) return
        applyLevel(level, unlink)
    }

    /** The change runs in the application scope, so leaving the screen does not cut it short. */
    private fun applyLevel(level: PrivacyLevel, unlink: List<String> = emptyList()) {
        _uiState.update { it.copy(notice = null) }
        appScope.launch {
            try {
                val result = setPrivacyLevel(level, unlink)
                val notice = when (result) {
                    PrivacyLevelResult.APPLIED, PrivacyLevelResult.BELOW_MAIN -> null
                    PrivacyLevelResult.NOT_SAVED -> TorSettingsNotice.ROUTE_NOT_SAVED
                    PrivacyLevelResult.NOT_CHANGED -> TorSettingsNotice.ROUTE_NOT_CHANGED
                    PrivacyLevelResult.FAILED -> TorSettingsNotice.FAILED
                }
                val entered = level.maxAnonymity && (result == PrivacyLevelResult.APPLIED || result == PrivacyLevelResult.NOT_SAVED)
                val promptBattery = entered && runCatching { getBackgroundDelivery().batteryRestricted }.getOrDefault(false)
                _uiState.update { it.copy(notice = notice, batteryPromptPending = promptBattery, showLowerOnMain = result == PrivacyLevelResult.BELOW_MAIN) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.w(TAG, "The privacy level was not changed (${e.javaClass.simpleName})")
                _uiState.update { it.copy(notice = TorSettingsNotice.FAILED) }
            }
        }
    }

    /** Reads where the move of the existing chats stands; the screen asks again while it shows the move, since a contact's answer moves it at any time. */
    fun refreshProgress() {
        viewModelScope.launch {
            try {
                val progress = getRebindProgress()
                _uiState.update { it.copy(chatsMoved = progress.moved, chatsTotal = progress.total, chatsWaiting = progress.waiting, chatsQuiet = progress.onlyQuiet, chatsBack = progress.back) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.w(TAG, "The progress of the chat move was not read (${e.javaClass.simpleName})")
            }
        }
    }

    fun onResetClicked() {
        _uiState.update { it.copy(showResetConfirm = true) }
    }

    fun onResetDismissed() {
        _uiState.update { it.copy(showResetConfirm = false) }
    }

    /** Deletes Tor's saved state, once the person has confirmed. Ignored while an earlier Reset runs. */
    fun onResetConfirmed() {
        if (_uiState.value.isResetting) return
        _uiState.update { it.copy(showResetConfirm = false, isResetting = true, notice = null) }
        appScope.launch {
            torCalls.withLock {
                try {
                    resetTor()
                    _uiState.update { it.copy(notice = TorSettingsNotice.RESET) }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Logger.w(TAG, "Tor was not reset (${e.javaClass.simpleName})")
                    _uiState.update { it.copy(notice = TorSettingsNotice.FAILED) }
                } finally {
                    _uiState.update { it.copy(isResetting = false) }
                }
            }
        }
    }

    private companion object {
        const val TAG = "TorSettingsViewModel"
    }
}
