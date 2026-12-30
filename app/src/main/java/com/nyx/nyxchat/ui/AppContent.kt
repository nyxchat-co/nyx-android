package com.nyx.nyxchat.ui

import androidx.activity.compose.LocalActivity
import androidx.annotation.VisibleForTesting
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Scaffold
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.nyx.nyxchat.domain.security.model.DeviceIntegrity
import com.nyx.nyxchat.domain.security.usecase.AcknowledgeDeviceIntegrityRiskUseCase
import com.nyx.nyxchat.domain.security.usecase.CheckDeviceIntegrityUseCase
import com.nyx.nyxchat.domain.security.usecase.ObserveDeviceIntegrityUseCase
import com.nyx.nyxchat.ui.backup.SupersededScreen
import com.nyx.nyxchat.ui.backup.SupersededViewModel
import com.nyx.nyxchat.ui.components.GlassBackdrop
import com.nyx.nyxchat.ui.components.GlassScene
import com.nyx.nyxchat.ui.components.LocalModalHaze
import com.nyx.nyxchat.ui.components.ModalHazeHost
import com.nyx.nyxchat.ui.components.blurBehindModals
import com.nyx.nyxchat.ui.devices.MainReplacedScreen
import com.nyx.nyxchat.ui.devices.MainReplacedViewModel
import com.nyx.nyxchat.ui.inapp.InAppNotifications
import com.nyx.nyxchat.ui.inapp.InAppNotifierViewModel
import com.nyx.nyxchat.ui.inapp.LocalInAppNotifier
import com.nyx.nyxchat.ui.inapp.NyxNotificationHost
import com.nyx.nyxchat.ui.navigation.LocalAppLocked
import com.nyx.nyxchat.ui.security.SecurityWarningDialog
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * Root app content that includes error handling and security checks
 */
@Composable
fun AppContent(appViewModel: AppViewModel = hiltViewModel()) {
    val securityState by appViewModel.securityState.collectAsStateWithLifecycle()
    val showSecurityWarning by appViewModel.showSecurityWarning.collectAsStateWithLifecycle()
    val pendingFindings by appViewModel.pendingFindings.collectAsStateWithLifecycle()
    val activity = LocalActivity.current

    val modalHaze = remember { ModalHazeHost() }

    InAppNotifications {
        Scaffold { paddingValues ->
            CompositionLocalProvider(LocalModalHaze provides modalHaze) {
                androidx.compose.foundation.layout.Column(
                    modifier =
                    Modifier
                        .fillMaxSize()
                        .padding(paddingValues)
                        .blurBehindModals(modalHaze),
                ) {
                    AppBanners()

                    GlassScene {
                        Box(modifier = Modifier.weight(1f)) {
                            var noticeShowing by remember { mutableStateOf(false) }
                            GlassBackdrop(Modifier.fillMaxSize(), recording = noticeShowing) {
                                // A phone whose account moved to another one is blocked until it is erased (close 4001).
                                val supersededViewModel: SupersededViewModel = hiltViewModel()
                                val superseded by supersededViewModel.isSuperseded.collectAsStateWithLifecycle()
                                // A linked device whose main device showed another key waits for the user to confirm or unlink.
                                val mainReplacedViewModel: MainReplacedViewModel = hiltViewModel()
                                val mainReplaced by mainReplacedViewModel.isReplaced.collectAsStateWithLifecycle()
                                if (superseded) {
                                    SupersededScreen(viewModel = supersededViewModel)
                                } else if (mainReplaced) {
                                    MainReplacedScreen(viewModel = mainReplacedViewModel)
                                } else {
                                    val navigationViewModel: NavigationViewModel = hiltViewModel()
                                    val isLocked by navigationViewModel.isLocked.collectAsState()
                                    CompositionLocalProvider(LocalAppLocked provides isLocked) { MainNavigation(navigationViewModel) }
                                }
                            }
                            NyxNotificationHost(
                                LocalInAppNotifier.current,
                                modifier = Modifier.align(Alignment.TopCenter),
                                controller = hiltViewModel<InAppNotifierViewModel>().controller,
                                onShowingChange = { noticeShowing = it },
                            )
                        }
                    }
                }
            }
        }

        securityState?.let { state ->
            val finding = pendingFindings.firstOrNull()
            if (showSecurityWarning && !state.isSecure && finding != null) {
                // Outside the provider above, the warning would open without blurring the app
                CompositionLocalProvider(LocalModalHaze provides modalHaze) {
                    key(finding) {
                        SecurityWarningDialog(
                            securityState = state,
                            finding = finding,
                            onAcknowledge = { appViewModel.acknowledgeSecurityRisk(finding) },
                            onDismiss = appViewModel::dismissSecurityWarning,
                            onExitApp = { activity?.finish() },
                        )
                    }
                }
            }
        }
    }

    // Check security on resume
    DisposableEffect(Unit) {
        appViewModel.checkSecurity()
        onDispose { }
    }
}

/**
 * App-level ViewModel for the device integrity warning
 */
@HiltViewModel
class AppViewModel
@Inject
constructor(
    private val observeDeviceIntegrityUseCase: ObserveDeviceIntegrityUseCase,
    private val checkDeviceIntegrityUseCase: CheckDeviceIntegrityUseCase,
    private val acknowledgeDeviceIntegrityRiskUseCase: AcknowledgeDeviceIntegrityRiskUseCase,
) : ViewModel() {
    companion object {
        /** "I Understand" is ignored for this long after the finding on screen changes, against a tap meant for the last one. */
        const val ACKNOWLEDGE_DEBOUNCE_MS = 500L
        private const val NANOS_PER_MS = 1_000_000L
    }

    private val _securityState = MutableStateFlow<DeviceIntegrity?>(null)
    val securityState: StateFlow<DeviceIntegrity?> = _securityState.asStateFlow()

    private val _showSecurityWarning = MutableStateFlow(false)
    val showSecurityWarning: StateFlow<Boolean> = _showSecurityWarning.asStateFlow()

    private val _pendingFindings = MutableStateFlow<List<DeviceIntegrity.Finding>>(emptyList())

    /** What the warning has still to tell, the first one on screen. */
    val pendingFindings: StateFlow<List<DeviceIntegrity.Finding>> = _pendingFindings.asStateFlow()

    /** A monotonic clock, for the debounce. */
    @VisibleForTesting
    internal var elapsedMs: () -> Long = { System.nanoTime() / NANOS_PER_MS }

    /** When the finding on screen last changed. */
    private var findingShownAtMs = 0L

    init {
        collectSecurityState()
    }

    private fun collectSecurityState() {
        viewModelScope.launch {
            observeDeviceIntegrityUseCase().collect { status ->
                updateWarning {
                    _securityState.value = status.integrity
                    _pendingFindings.value = status.pendingFindings
                    _showSecurityWarning.value = status.requiresWarning
                }
            }
        }
    }

    /**
     * Starts a device integrity check. It runs on the IO dispatcher, and its result arrives
     * through [collectSecurityState].
     */
    fun checkSecurity() {
        viewModelScope.launch {
            checkDeviceIntegrityUseCase()
        }
    }

    fun acknowledgeSecurityRisk(finding: DeviceIntegrity.Finding) {
        if (elapsedMs() - findingShownAtMs < ACKNOWLEDGE_DEBOUNCE_MS) return
        acknowledgeDeviceIntegrityRiskUseCase(finding)
        updateWarning {
            val rest = _pendingFindings.value - finding
            _pendingFindings.value = rest
            if (rest.isEmpty()) _showSecurityWarning.value = false
        }
    }

    private fun updateWarning(update: () -> Unit) {
        val before = findingOnScreen()
        update()
        if (findingOnScreen() != before) findingShownAtMs = elapsedMs()
    }

    private fun findingOnScreen() = _pendingFindings.value.firstOrNull().takeIf { _showSecurityWarning.value }

    fun dismissSecurityWarning() {
        // Only allow dismiss for low/medium threats
        val state = _securityState.value
        if (state != null && state.threatLevel <= DeviceIntegrity.ThreatLevel.MEDIUM) {
            _showSecurityWarning.value = false
        }
    }
}
