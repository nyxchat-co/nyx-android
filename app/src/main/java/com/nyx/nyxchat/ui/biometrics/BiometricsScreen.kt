package com.nyx.nyxchat.ui.biometrics

import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import com.nyx.nyxchat.R
import com.nyx.nyxchat.ui.Destinations
import com.nyx.nyxchat.ui.components.BottomActionBar
import com.nyx.nyxchat.ui.components.FlatButton
import com.nyx.nyxchat.ui.components.GlassButton
import com.nyx.nyxchat.ui.components.InfoModal
import com.nyx.nyxchat.ui.components.ScrollingScreenColumn
import com.nyx.nyxchat.ui.icons.NyxIcon
import com.nyx.nyxchat.ui.icons.NyxIcons
import com.nyx.nyxchat.ui.navigation.NavigationHandler
import com.nyx.nyxchat.ui.theme.BricolageGrotesque
import com.nyx.nyxchat.ui.theme.ButtonSize
import com.nyx.nyxchat.ui.theme.Dimensions
import com.nyx.nyxchat.ui.theme.Inter
import com.nyx.nyxchat.ui.theme.NyxTheme
import com.nyx.nyxchat.ui.theme.tracked
import com.nyx.nyxchat.utils.logging.Logger

// Helper function to find FragmentActivity from Context
private fun Context.findActivity(): FragmentActivity? {
    var context = this
    while (context is ContextWrapper) {
        if (context is FragmentActivity) return context
        context = context.baseContext
    }
    return null
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BiometricsScreen(
    navigationHandler: NavigationHandler,
    modifier: Modifier = Modifier,
    viewModel: BiometricsViewModel = hiltViewModel(),
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()

    var loading by remember { mutableStateOf(false) }
    var errorMessage by remember { mutableStateOf<String?>(null) }
    var showSettingsModal by rememberSaveable { mutableStateOf(false) }

    // Resolved during composition - the prompt callbacks and helpers below are not composable
    val authenticationFailedMessage = stringResource(R.string.biometric_error_authentication_failed)
    val unableToOpenSettingsMessage = stringResource(R.string.error_unable_to_open_settings)
    val biometricNotAvailableMessage = stringResource(R.string.biometric_error_not_available)
    val biometricUnsupportedMessage = stringResource(R.string.biometrics_unsupported_device)
    val biometricStartFailedMessage = stringResource(R.string.biometric_error_start_failed)

    // Navigate when setup is complete
    LaunchedEffect(uiState.setupComplete) {
        if (uiState.setupComplete) {
            navigationHandler.navigate(Destinations.ABOUT_YOU) {
                popUpTo(Destinations.BIOMETRICS) { inclusive = true }
            }
        }
    }

    val biometricManager = BiometricManager.from(context)
    var biometricStatus by remember {
        mutableStateOf(biometricManager.canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_STRONG))
    }
    val isEnrolled = biometricStatus == BiometricManager.BIOMETRIC_SUCCESS

    // Auto-skip if no biometric hardware available
    LaunchedEffect(biometricStatus) {
        if (biometricStatus == BiometricManager.BIOMETRIC_ERROR_NO_HARDWARE) {
            // Skip this screen if no biometric hardware
            viewModel.skipBiometrics()
        }
    }

    // Re-check biometric availability when returning from settings
    LaunchedEffect(lifecycleOwner) {
        lifecycleOwner.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            biometricStatus = biometricManager.canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_STRONG)
        }
    }

    // BiometricPrompt setup
    val activity = context.findActivity()
    val executor = ContextCompat.getMainExecutor(context)

    val biometricPrompt =
        remember(activity) {
            activity?.let { fragmentActivity ->
                try {
                    BiometricPrompt(
                        fragmentActivity,
                        executor,
                        object : BiometricPrompt.AuthenticationCallback() {
                            override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                                super.onAuthenticationSucceeded(result)
                                loading = false
                                errorMessage = null
                                viewModel.onEnrolmentSucceeded(result.cryptoObject?.cipher)
                            }

                            override fun onAuthenticationError(
                                errorCode: Int,
                                errString: CharSequence,
                            ) {
                                super.onAuthenticationError(errorCode, errString)
                                loading = false
                                viewModel.onEnrolmentEnded()
                                // Only show error if it's not user cancellation
                                if (errorCode != BiometricPrompt.ERROR_USER_CANCELED &&
                                    errorCode != BiometricPrompt.ERROR_NEGATIVE_BUTTON
                                ) {
                                    errorMessage = errString.toString()
                                }
                            }

                            override fun onAuthenticationFailed() {
                                super.onAuthenticationFailed()
                                errorMessage = authenticationFailedMessage
                            }
                        },
                    )
                } catch (e: Exception) {
                    Logger.w("BiometricsScreen", "Biometric prompt could not be built", e)
                    null
                }
            }
        }

    val promptInfo =
        BiometricPrompt.PromptInfo.Builder()
            .setTitle(stringResource(R.string.biometrics_prompt_title))
            .setSubtitle(stringResource(R.string.biometrics_prompt_subtitle))
            .setNegativeButtonText(stringResource(R.string.biometrics_prompt_cancel))
            .setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_STRONG)
            .build()

    // The enrolment prompt: its CryptoObject carries the cipher the view model prepared
    val enrolCipher = uiState.enrolCipher
    LaunchedEffect(enrolCipher) {
        if (enrolCipher != null && biometricPrompt != null) {
            try {
                biometricPrompt.authenticate(promptInfo, BiometricPrompt.CryptoObject(enrolCipher))
            } catch (e: Exception) {
                loading = false
                viewModel.onEnrolmentEnded()
                // The class name of the exception is for the log, not for the person looking at the screen
                errorMessage = biometricStartFailedMessage
            }
        }
    }
    LaunchedEffect(uiState.enrolFailed) {
        if (uiState.enrolFailed) {
            loading = false
            errorMessage = if (uiState.enrolUnsupported) biometricUnsupportedMessage else biometricNotAvailableMessage
        }
    }

    fun openDeviceSettings() {
        try {
            val intent =
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    Intent(Settings.ACTION_BIOMETRIC_ENROLL).apply {
                        putExtra(
                            Settings.EXTRA_BIOMETRIC_AUTHENTICATORS_ALLOWED,
                            BiometricManager.Authenticators.BIOMETRIC_STRONG,
                        )
                    }
                } else {
                    Intent(Settings.ACTION_SECURITY_SETTINGS)
                }
            context.startActivity(intent)
        } catch (e: Exception) {
            // Fallback to general security settings
            try {
                val intent = Intent(Settings.ACTION_SECURITY_SETTINGS)
                context.startActivity(intent)
            } catch (e2: Exception) {
                errorMessage = unableToOpenSettingsMessage
            }
        }
    }

    fun handleBiometricsDialog() {
        loading = true
        errorMessage = null

        when {
            !isEnrolled -> {
                // Show modal first, then open settings
                loading = false
                showSettingsModal = true
            }
            biometricPrompt == null -> {
                loading = false
                errorMessage = biometricNotAvailableMessage
            }
            else -> {
                // isEnrolled && biometricPrompt != null: the view model prepares the encrypt cipher
                // the prompt authorises, and the effect below raises it
                viewModel.requestEnrolment()
            }
        }
    }

    // Prevent back navigation during biometrics setup
    BackHandler(enabled = true) {
        // Do nothing - prevent going back
    }

    ScrollingScreenColumn(
        modifier = modifier
            .fillMaxSize()
            .background(NyxTheme.colors.background)
            .blur(if (showSettingsModal) 20.dp else 0.dp), // Blur background when modal is open
        verticalArrangement = Arrangement.spacedBy(40.dp),
    ) {
        Spacer(modifier = Modifier.height(20.dp))

        // Text section
        Column(
            modifier = Modifier.fillMaxWidth().padding(horizontal = Dimensions.bottomActionHorizontal),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = stringResource(R.string.biometrics_title_main),
                fontFamily = BricolageGrotesque,
                fontSize = 36.sp,
                fontWeight = FontWeight.Normal,
                color = NyxTheme.colors.content,
                lineHeight = 40.sp,
                letterSpacing = tracked((-1.8).sp),
                modifier = Modifier.fillMaxWidth(),
            )

            Text(
                text = stringResource(R.string.biometrics_subtitle_main),
                fontFamily = Inter,
                fontSize = 16.sp,
                fontWeight = FontWeight.Normal,
                color = NyxTheme.colors.contentSecondary,
                modifier = Modifier.fillMaxWidth(),
            )
        }

        // Dynamic biometric icon section
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = Dimensions.bottomActionHorizontal)
                .border(
                    width = 1.dp,
                    color = NyxTheme.colors.content.copy(alpha = 0.25f),
                    shape = RoundedCornerShape(20.dp),
                )
                .padding(horizontal = 40.dp, vertical = 20.dp),
        ) {
            Column(
                modifier = Modifier.fillMaxWidth(),
                horizontalAlignment = androidx.compose.ui.Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                // Show both biometric icons side by side
                Row(
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                    verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
                ) {
                    NyxIcon(
                        glyph = NyxIcons.Fingerprint,
                        contentDescription = stringResource(R.string.biometric_type_fingerprint),
                        modifier = Modifier.size(40.dp),
                        tint = NyxTheme.colors.content,
                    )
                    NyxIcon(
                        glyph = NyxIcons.FaceId,
                        contentDescription = stringResource(R.string.biometric_type_face_recognition),
                        modifier = Modifier.size(40.dp),
                        tint = NyxTheme.colors.content,
                    )
                }

                // Show "Biometric" text since we can't reliably detect specific types
                Text(
                    text = stringResource(R.string.biometric_type_biometric),
                    fontFamily = BricolageGrotesque,
                    fontSize = 20.sp,
                    fontWeight = FontWeight.Normal,
                    color = NyxTheme.colors.content,
                    letterSpacing = tracked((-1.0).sp),
                )
            }
        }

        Spacer(modifier = Modifier.weight(1f))

        // Error message display
        errorMessage?.let { error ->
            Text(
                text = error,
                fontFamily = Inter,
                fontSize = 16.sp,
                fontWeight = FontWeight.Normal,
                color = NyxTheme.colors.errorText,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = Dimensions.bottomActionHorizontal, end = Dimensions.bottomActionHorizontal, bottom = 16.dp),
            )
        }

        // Actions section
        BottomActionBar {
            // Allow button (primary with glow)
            GlassButton(
                text = if (isEnrolled) stringResource(R.string.biometrics_button_allow) else stringResource(R.string.biometrics_button_go_to_settings),
                onClick = { handleBiometricsDialog() },
                fillMaxWidth = true,
                icon = null,
                size = ButtonSize.Large,
            )

            // Maybe later button (secondary)
            FlatButton(
                text = stringResource(R.string.biometrics_maybe_later),
                onClick = { viewModel.skipBiometrics() },
                fillMaxWidth = true,
                size = ButtonSize.Large,
            )
        }
    }

    // Biometric Settings Modal
    InfoModal(
        isVisible = showSettingsModal,
        blursOwnContent = true,
        title = stringResource(R.string.biometric_settings_modal_title),
        message = stringResource(R.string.biometric_settings_modal_message),
        primaryButtonText = stringResource(R.string.biometric_settings_modal_ok),
        secondaryButtonText = stringResource(R.string.biometric_settings_modal_cancel),
        onPrimaryClick = {
            showSettingsModal = false
            openDeviceSettings()
        },
        onSecondaryClick = {
            showSettingsModal = false
        },
        onDismiss = {
            showSettingsModal = false
        },
        isError = false,
    )
}
