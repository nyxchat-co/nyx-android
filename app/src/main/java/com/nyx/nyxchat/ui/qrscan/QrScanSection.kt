package com.nyx.nyxchat.ui.qrscan

import androidx.activity.compose.LocalActivity
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nyx.nyxchat.R
import com.nyx.nyxchat.domain.control.ScanIntake
import com.nyx.nyxchat.ui.components.FlatButton
import com.nyx.nyxchat.ui.modal.GlobalModalManager
import com.nyx.nyxchat.ui.modal.rememberGlobalModalManager
import com.nyx.nyxchat.ui.theme.BricolageGrotesque
import com.nyx.nyxchat.ui.theme.ButtonSize
import com.nyx.nyxchat.ui.theme.Dimensions
import com.nyx.nyxchat.ui.theme.Inter
import com.nyx.nyxchat.ui.theme.NyxTheme
import com.nyx.nyxchat.ui.theme.tracked

/**
 * QR Code scanning section component that replaces the "Coming Soon" section
 * in NewContactScreen when SCAN_CODE filter is selected.
 */
@Composable
fun QrScanSection(
    modifier: Modifier = Modifier,
    viewModel: QrScanViewModel = rememberScanFlowViewModel(),
    globalModalManager: GlobalModalManager = rememberGlobalModalManager(),
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    var showCodeEntry by remember { mutableStateOf(false) }

    val camera = rememberCameraAccess(onAnswered = viewModel::checkCameraPermission)

    CodeEntryHost(visible = showCodeEntry, onClose = { showCodeEntry = false }, viewModel = viewModel)

    // The view model outlives the tab, so each visit starts without the last scan's error
    val activity = LocalActivity.current
    DisposableEffect(viewModel) {
        viewModel.onScanScreenVisitChanged()
        onDispose {
            viewModel.onScanScreenVisitChanged()
            // A rotation rebuilds the screen, it does not close it
            if (activity?.isChangingConfigurations != true) viewModel.onScanScreenClosed()
        }
    }

    // Observe global modal states to control camera
    val inviteModalState by globalModalManager.inviteModalState.collectAsState()
    val acceptInvitationModalState by globalModalManager.acceptInvitationModalState.collectAsState()
    val contactExistsModalState by globalModalManager.contactExistsModalState.collectAsState()
    val isAnyModalVisible = inviteModalState.isVisible || acceptInvitationModalState.isVisible || contactExistsModalState.isVisible

    // Control camera based on modal visibility
    LaunchedEffect(isAnyModalVisible) {
        if (isAnyModalVisible) {
            viewModel.pauseScanning()
        } else {
            viewModel.resumeScanning()
        }
    }

    Column(modifier = modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
        // Scrolls, since a phone turned sideways has less height than the camera square
        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = Dimensions.qrSquareHorizontalPadding, vertical = 16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            // Title and subtitle section
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    text = stringResource(R.string.qr_scan_title),
                    fontSize = 24.sp,
                    fontFamily = BricolageGrotesque,
                    fontWeight = FontWeight.Normal,
                    color = NyxTheme.colors.content,
                    letterSpacing = tracked((-1.2).sp),
                    textAlign = TextAlign.Center,
                )

                Text(
                    text = stringResource(R.string.qr_scan_subtitle),
                    fontSize = 16.sp,
                    fontFamily = Inter,
                    fontWeight = FontWeight.Normal,
                    color = NyxTheme.colors.contentSecondary,
                    textAlign = TextAlign.Center,
                )
            }

            Box(
                modifier = Modifier
                    .widthIn(max = Dimensions.qrSquareMaxWidth)
                    .fillMaxWidth()
                    .aspectRatio(1f)
                    .clip(RoundedCornerShape(Dimensions.qrSquareCornerRadius)),
                contentAlignment = Alignment.Center,
            ) {
                when {
                    uiState.shouldRequestCameraPermission -> {
                        if (camera.prompt == CameraPrompt.NONE) QrScanFrameContent() else CameraPermissionSection(onClick = camera::ask)
                    }
                    uiState.shouldShowPermissionDenied -> {
                        PermissionDeniedSection()
                    }
                    uiState.shouldShowCameraPreview -> {
                        QrCameraPreview(
                            modifier = Modifier.fillMaxSize(),
                            viewModel = viewModel,
                        )
                    }
                    else -> {
                        // Show QR frame outline when not scanning
                        QrScanFrameContent()
                    }
                }
                if (uiState.isCheckingContact) {
                    CheckingContactOverlay()
                }
            }

            if (uiState.isProcessingCode && !uiState.isCheckingContact) {
                Text(
                    text = stringResource(R.string.qr_scan_processing),
                    fontSize = 16.sp,
                    fontFamily = Inter,
                    color = NyxTheme.colors.contentSecondary,
                    textAlign = TextAlign.Center,
                )
            }
        }

        Column(
            modifier = Modifier
                .navigationBarsPadding()
                .padding(horizontal = Dimensions.qrSquareHorizontalPadding, vertical = 16.dp)
                .widthIn(max = Dimensions.qrSquareMaxWidth)
                .fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            FlatButton(
                text = stringResource(R.string.word_code_enter),
                onClick = {
                    viewModel.onErrorDismissed()
                    showCodeEntry = true
                },
                size = ButtonSize.Medium,
                fillMaxWidth = true,
                fitOneLine = true,
            )
            QrScanErrorText(error = uiState.error)
        }
    }
}

@Composable
private fun CheckingContactOverlay() {
    val pulse = rememberInfiniteTransition(label = "checkingPulse")
    val textAlpha by pulse.animateFloat(
        initialValue = 1f,
        targetValue = 0.3f,
        animationSpec = infiniteRepeatable(tween(durationMillis = 900), RepeatMode.Reverse),
        label = "checkingTextAlpha",
    )
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(NyxTheme.colors.background.copy(alpha = 0.85f)),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
    ) {
        CircularProgressIndicator(color = NyxTheme.colors.content)
        Text(
            text = stringResource(R.string.qr_scan_checking_contact),
            fontSize = 16.sp,
            fontFamily = Inter,
            color = NyxTheme.colors.content,
            textAlign = TextAlign.Center,
            modifier = Modifier.graphicsLayer { alpha = textAlpha },
        )
    }
}

/**
 * The scanner's error line: the text of whichever [QrScanError] is set, under the camera and the
 * code button, and nothing when there is none.
 */
@Composable
internal fun QrScanErrorText(error: QrScanError?, modifier: Modifier = Modifier) {
    val message = error?.messageRes() ?: return
    Text(
        text = stringResource(message),
        modifier = modifier,
        fontSize = 14.sp,
        fontFamily = Inter,
        color = NyxTheme.colors.errorText,
        textAlign = TextAlign.Center,
    )
}

/**
 * QR scanning frame content without corner indicators
 */
@Composable
internal fun QrScanFrameContent(
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .fillMaxSize()
            .border(
                width = 2.dp,
                color = NyxTheme.colors.content.copy(alpha = 0.3f),
                shape = RoundedCornerShape(Dimensions.qrSquareCornerRadius),
            ),
        contentAlignment = Alignment.Center,
    ) {
        // Center scanning line or indicator (optional).
        // "QR" is an untranslated acronym and a watermark, not copy — it stays a literal.
        Text(
            text = "QR",
            fontSize = 24.sp,
            fontFamily = BricolageGrotesque,
            color = NyxTheme.colors.content.copy(alpha = 0.2f),
            textAlign = TextAlign.Center,
        )
    }
}

/**
 * Real camera preview with QR code detection using CameraX and ML Kit
 */
@Composable
private fun QrCameraPreview(
    modifier: Modifier = Modifier,
    viewModel: QrScanViewModel,
) {
    // Real camera preview with ML Kit QR detection (no overlay indicators)
    CameraPreview(
        modifier = modifier,
        onQrCodeDetected = { qrResult ->
            // Pass QR code detection to ViewModel for processing
            viewModel.onQrCodeScanned(qrResult.code, ScanIntake.CAMERA)
        },
        onError = { exception ->
            // Handle camera/scanning errors - could trigger error state in ViewModel
            // For now, we'll let the ViewModel handle errors through validation
        },
        onPermissionStateChanged = { isGranted ->
            // Notify ViewModel about permission changes
            if (isGranted) {
                // Permission granted - check permission state and start scanning
                viewModel.checkCameraPermission()
            } else {
                // Permission denied - refresh permission state to show appropriate UI
                viewModel.checkCameraPermission()
            }
        },
    )
}

/**
 * Permission denied section
 */
@Composable
private fun PermissionDeniedSection() {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            text = stringResource(R.string.qr_scan_camera_permission_denied),
            fontSize = 16.sp,
            fontFamily = Inter,
            color = NyxTheme.colors.errorText,
            textAlign = TextAlign.Center,
        )
    }
}
