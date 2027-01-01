package com.nyx.nyxchat.ui.login

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nyx.nyxchat.R
import com.nyx.nyxchat.domain.auth.model.PinPolicy
import com.nyx.nyxchat.ui.Destinations
import com.nyx.nyxchat.ui.components.BlueMist
import com.nyx.nyxchat.ui.components.InfoModal
import com.nyx.nyxchat.ui.components.PinEntryBody
import com.nyx.nyxchat.ui.components.PinHeader
import com.nyx.nyxchat.ui.components.ScrollingScreenColumn
import com.nyx.nyxchat.ui.icons.NyxIcon
import com.nyx.nyxchat.ui.icons.NyxIcons
import com.nyx.nyxchat.ui.navigation.NavigationHandler
import com.nyx.nyxchat.ui.platform.rememberIsChangingConfigurations
import com.nyx.nyxchat.ui.theme.BricolageGrotesque
import com.nyx.nyxchat.ui.theme.Dimensions
import com.nyx.nyxchat.ui.theme.Inter
import com.nyx.nyxchat.ui.theme.NyxTheme
import com.nyx.nyxchat.ui.theme.tracked
import com.nyx.nyxchat.utils.rememberPlatformContext
import java.util.Calendar

/** The greeting of the hour, with no name: the screen is drawn before the PIN opens the data keys. */
@Composable
internal fun getTimeBasedGreeting(): String {
    val hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
    return when (hour) {
        in 5..11 -> stringResource(R.string.greeting_good_morning)
        in 12..16 -> stringResource(R.string.greeting_good_afternoon)
        else -> stringResource(R.string.greeting_good_evening)
    }
}

@Composable
fun LogInScreen(
    navigationHandler: NavigationHandler,
    viewModel: LogInViewModel = hiltViewModel(),
    onUpdate: () -> Unit = {},
    routeToResume: () -> String?,
    // A window's own pad, in place of the phone's with its notice before the last try and its lockout
    pinScreen: (@Composable (LogInUiState, LogInViewModel) -> Unit)? = null,
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val context = rememberPlatformContext()
    val isChangingConfigurations = rememberIsChangingConfigurations()

    LaunchedEffect(Unit) {
        viewModel.loadUserData()
    }

    // Back from the background onto this screen (not a rotation): offer the fingerprint prompt again
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        var leftForBackground = false
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_STOP -> if (!isChangingConfigurations()) {
                    // In the view model, which a recreation keeps; the flag here is only for the reload
                    viewModel.rearmBiometricPrompt()
                    leftForBackground = true
                }
                // Another window's pad, as a call's, may have been in front meanwhile
                Lifecycle.Event.ON_RESUME -> viewModel.onPadInFront()
                Lifecycle.Event.ON_START -> if (leftForBackground) {
                    leftForBackground = false
                    viewModel.loadUserData()
                }
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    LaunchedEffect(uiState.loginSuccess) {
        if (uiState.loginSuccess) {
            if (uiState.joinPending) return@LaunchedEffect navigationHandler.navigateAndClearStack(Destinations.LINK_JOIN)
            navigationHandler.navigateAndClearStack(Destinations.HOME)
            // A transfer or backup that ran through the lock: back onto its screen, over Home
            routeToResume()?.let { route -> navigationHandler.navigate(route) { launchSingleTop = true } }
        }
    }

    // Handle biometric prompt. Its CryptoObject carries the cipher the view model prepared, and the
    // cipher that comes back authorised opens the key vault.
    val biometricCipher = uiState.biometricCipher
    LaunchedEffect(uiState.showBiometricPrompt, biometricCipher) {
        if (uiState.showBiometricPrompt) {
            val title = context.getString(if (uiState.biometricRetry) R.string.biometrics_prompt_retry else R.string.biometrics_unlock_title)
            if (biometricCipher == null || showBiometricPrompt(context, biometricCipher, title, viewModel::onBiometricSuccess, viewModel::onBiometricCancelled) == null) {
                viewModel.onBiometricCancelled()
            }
        }
    }

    // The one enrolment prompt after a PIN login on an install with no biometric block yet
    val enrolCipher = uiState.biometricEnrolCipher
    LaunchedEffect(enrolCipher) {
        if (enrolCipher != null) {
            val title = context.getString(R.string.biometrics_prompt_title)
            if (showBiometricPrompt(context, enrolCipher, title, viewModel::onBiometricEnrolSuccess, viewModel::onBiometricEnrolDeclined) == null) {
                viewModel.onBiometricEnrolDeclined()
            }
        }
    }

    PhoneUnlockEffect(uiState.phoneUnlockDue, viewModel)

    if (uiState.isLoading) {
        Box(
            modifier =
            Modifier
                .fillMaxSize()
                .background(NyxTheme.colors.background),
            contentAlignment = Alignment.Center,
        ) {
            CircularProgressIndicator(color = NyxTheme.colors.content)
        }
        return
    }

    // Nyx is blurred behind the system's fingerprint sheet, as behind its own dialogs
    val isBehindDialog = uiState.showWrongPinModal || uiState.isBiometricSheetOpen

    // Switch between fingerprint and PIN screens
    if (uiState.showPinInput && pinScreen != null) {
        pinScreen(uiState, viewModel)
    } else if (uiState.showPinInput) {
        // PIN Input Screen - completely different layout, no logo, no blur effect
        PinInputSection(
            isError = uiState.showError,
            errorMessage = uiState.errorMessage,
            isLockedOut = uiState.isLockedOut,
            lockoutMessage = uiState.lockoutMessage,
            shouldResetPin = uiState.shouldResetPin,
            initialPin = viewModel.typedPin,
            onPinChange = { viewModel.onPinChange(it) },
            onPinResetHandled = { viewModel.onPinResetHandled() },
            subtitle = stringResource(if (uiState.pinFirst) R.string.login_pin_first else R.string.login_enter_passcode_instruction),
            onFingerprintClick = if (uiState.offersFingerprint) viewModel::requestBiometricAuthentication else null,
            modifier = if (isBehindDialog) Modifier.blur(20.dp) else Modifier,
        )
    } else {
        // Fingerprint Screen - original design with logo and blur effect
        Box(
            modifier =
            Modifier
                .fillMaxSize()
                .background(NyxTheme.colors.background)
                .blur(if (isBehindDialog) 20.dp else 0.dp),
        ) {
            // Background gradient effect
            BlueMist(
                modifier = Modifier.align(Alignment.Center),
            )

            FingerprintColumn(
                onUsePinClick = { viewModel.switchToPin() },
                onFingerprintClick = { viewModel.requestBiometricAuthentication() },
            )
        }
    }

    // Wrong PIN Modal - show on PIN validation errors using universal InfoModal
    InfoModal(
        isVisible = uiState.showWrongPinModal && pinScreen == null,
        blursOwnContent = true,
        title = if (uiState.isLockedOut) stringResource(R.string.login_account_locked) else stringResource(R.string.security_warning_title),
        message = if (uiState.isLockedOut) {
            stringResource(R.string.modal_account_locked_message, uiState.lockoutTimeOnly)
        } else {
            stringResource(R.string.modal_warning_last_attempt)
        },
        primaryButtonText = stringResource(R.string.modal_i_understand),
        onPrimaryClick = {
            if (uiState.isLockedOut) {
                // Close app when locked out
                kotlin.system.exitProcess(0)
            } else {
                viewModel.onWrongPinModalDismissed()
            }
        },
        onDismiss = { viewModel.onWrongPinModalDismissed() },
        isError = true,
        isDismissible = !uiState.isLockedOut, // Prevent dismissal when app is locked
    )

    InfoModal(
        isVisible = uiState.chatsUnreadable,
        blursOwnContent = true,
        title = stringResource(R.string.update_required_title),
        message = stringResource(R.string.chats_unreadable),
        primaryButtonText = stringResource(R.string.update_required_action),
        onPrimaryClick = onUpdate,
        onDismiss = viewModel::onChatsUnreadableDismissed,
        isError = true,
    )

    InfoModal(
        isVisible = uiState.chatsDamaged,
        blursOwnContent = true,
        title = stringResource(R.string.chats_damaged_title),
        message = stringResource(R.string.chats_damaged),
        primaryButtonText = stringResource(R.string.modal_i_understand),
        onPrimaryClick = viewModel::onChatsDamagedDismissed,
        onDismiss = viewModel::onChatsDamagedDismissed,
        isError = true,
    )
}

/** The fingerprint unlock page: the greeting, the way to the PIN pad and the sensor button. */
@Composable
internal fun FingerprintColumn(
    onUsePinClick: () -> Unit,
    onFingerprintClick: () -> Unit,
) {
    // Scrolls when a sideways phone is shorter than the column, so "Use PIN instead" stays reachable
    ScrollingScreenColumn(
        modifier =
        Modifier
            .fillMaxSize()
            .padding(40.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        // Status bar spacer
        Spacer(modifier = Modifier.height(53.dp))

        // Logo section
        Icon(
            painter = painterResource(id = R.drawable.logo),
            contentDescription = stringResource(R.string.content_desc_nyx_logo),
            modifier = Modifier.size(80.dp),
            tint = NyxTheme.colors.content,
        )

        Spacer(modifier = Modifier.height(40.dp))

        Text(
            text = getTimeBasedGreeting(),
            fontFamily = BricolageGrotesque,
            fontWeight = FontWeight.Normal,
            fontSize = 36.sp,
            color = NyxTheme.colors.content,
            textAlign = TextAlign.Center,
            letterSpacing = tracked((-1.8).sp),
            lineHeight = 40.sp,
        )

        // Instructions section
        Column(
            modifier = Modifier.fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(20.dp),
        ) {
            Spacer(modifier = Modifier.height(20.dp))

            // Instruction text
            Text(
                text = stringResource(R.string.login_touch_fingerprint_instruction),
                fontFamily = Inter,
                fontWeight = FontWeight.Normal,
                fontSize = 16.sp,
                color = NyxTheme.colors.contentSecondary, // rgba(255,255,255,0.75)
                textAlign = TextAlign.Center,
                lineHeight = 20.sp,
                // Lines of like length, so no word is left on one of its own
                style = LocalTextStyle.current.copy(lineBreak = LineBreak.Heading),
            )

            // Use PIN instead button.
            // `clickable` is chained before `defaultMinSize` so the touch bounds cover
            // the reserved 48dp rather than the ~20dp line box. The text keeps its
            // position: the spacer below absorbs the slack, so the extra height pushes nothing.
            Text(
                text = stringResource(R.string.login_use_pin_instead),
                fontFamily = Inter,
                fontWeight = FontWeight.Normal,
                fontSize = 16.sp,
                color = NyxTheme.colors.content,
                modifier = Modifier
                    .clickable(role = Role.Button, onClick = onUsePinClick)
                    .defaultMinSize(minHeight = Dimensions.minTouchTarget),
            )
        }

        // Takes the room the instructions leave, so the fingerprint sits at the bottom
        Spacer(modifier = Modifier.weight(1f))

        // Fingerprint section - bigger icon without background circle
        IconButton(
            onClick = onFingerprintClick,
            modifier = Modifier.size(80.dp),
        ) {
            NyxIcon(
                glyph = NyxIcons.Fingerprint,
                contentDescription = stringResource(R.string.content_desc_fingerprint_button),
                modifier = Modifier.size(64.dp),
                tint = NyxTheme.colors.content.copy(alpha = 0.8f),
            )
        }

        Spacer(modifier = Modifier.height(93.dp))
    }
}

@Composable
internal fun PinInputSection(
    isError: Boolean,
    errorMessage: String,
    isLockedOut: Boolean,
    lockoutMessage: String,
    shouldResetPin: Boolean,
    initialPin: String,
    onPinChange: (String) -> Unit,
    onPinResetHandled: () -> Unit,
    modifier: Modifier = Modifier,
    subtitle: String = stringResource(R.string.login_enter_passcode_instruction),
    onFingerprintClick: (() -> Unit)? = null,
) {
    var currentPin by remember { mutableStateOf(initialPin) }

    // Handle PIN reset when shouldResetPin is true
    LaunchedEffect(shouldResetPin) {
        if (shouldResetPin) {
            currentPin = ""
            onPinResetHandled()
        }
    }

    val title = getTimeBasedGreeting()

    Box(
        modifier =
        modifier
            .fillMaxSize()
            .background(NyxTheme.colors.background),
    ) {
        if (isLockedOut) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = Dimensions.pinScreenGutter)
                    .verticalScroll(rememberScrollState()),
            ) {
                PinHeader(title = title, subtitle = lockoutMessage)
            }
        } else {
            PinEntryBody(
                title = title,
                subtitle = subtitle,
                enteredPin = currentPin,
                isError = errorMessage.isNotEmpty(),
                onDigitPressed = { digit ->
                    if (currentPin.length < PinPolicy.LENGTH) {
                        currentPin += digit
                        onPinChange(currentPin)
                    }
                },
                onBackspacePressed = {
                    if (currentPin.isNotEmpty()) {
                        currentPin = currentPin.dropLast(1)
                        onPinChange(currentPin)
                    }
                },
                modifier = Modifier.fillMaxSize(),
                errorMessage = errorMessage,
                onFingerprintClick = onFingerprintClick,
            )
        }
    }
}
