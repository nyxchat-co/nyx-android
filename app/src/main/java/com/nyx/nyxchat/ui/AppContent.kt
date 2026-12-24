package com.nyx.nyxchat.ui

import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Scaffold
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.BlurredEdgeTreatment
import androidx.compose.ui.draw.blur
import androidx.compose.ui.unit.dp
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
                        .then(
                            if (modalHaze.openCount > 0) Modifier.blur(20.dp, BlurredEdgeTreatment.Unbounded) else Modifier,
                        ),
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
            if (showSecurityWarning && !state.isSecure) {
                // Outside the provider above, the warning would open without blurring the app
                CompositionLocalProvider(LocalModalHaze provides modalHaze) {
                    SecurityWarningDialog(
                        securityState = state,
                        onAcknowledge = appViewModel::acknowledgeSecurityRisk,
                        onDismiss = appViewModel::dismissSecurityWarning,
                        onExitApp = { activity?.finish() },
                    )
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
    private val _securityState = MutableStateFlow<DeviceIntegrity?>(null)
    val securityState: StateFlow<DeviceIntegrity?> = _securityState.asStateFlow()

    private val _showSecurityWarning = MutableStateFlow(false)
    val showSecurityWarning: StateFlow<Boolean> = _showSecurityWarning.asStateFlow()

    init {
        collectSecurityState()
    }

    private fun collectSecurityState() {
        viewModelScope.launch {
            observeDeviceIntegrityUseCase().collect { status ->
                _securityState.value = status.integrity

                // Show warning if insecure and user hasn't acknowledged
                if (status.requiresWarning) {
                    _showSecurityWarning.value = true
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

    fun acknowledgeSecurityRisk() {
        acknowledgeDeviceIntegrityRiskUseCase()
        _showSecurityWarning.value = false
    }

    fun dismissSecurityWarning() {
        // Only allow dismiss for low/medium threats
        val state = _securityState.value
        if (state != null && state.threatLevel <= DeviceIntegrity.ThreatLevel.MEDIUM) {
            _showSecurityWarning.value = false
        }
    }
}
