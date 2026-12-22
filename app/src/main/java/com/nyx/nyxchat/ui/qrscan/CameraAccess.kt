package com.nyx.nyxchat.ui.qrscan

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.nyx.nyxchat.R
import com.nyx.nyxchat.ui.components.GlassButton
import com.nyx.nyxchat.ui.platform.openAppSettings
import com.nyx.nyxchat.ui.theme.BricolageGrotesque
import com.nyx.nyxchat.ui.theme.ButtonSize
import com.nyx.nyxchat.ui.theme.Dimensions
import com.nyx.nyxchat.ui.theme.NyxTheme

/** What the scan frame offers when the camera is not allowed. */
internal enum class CameraPrompt { NONE, ALLOW, OPEN_SETTINGS }

/**
 * The system's dialog comes as the screen opens, so no button shows until it has been answered.
 * After a refusal the button asks again, or opens the app's settings once the system no longer
 * shows its dialog.
 */
internal fun cameraPrompt(askedOnOpen: Boolean, granted: Boolean, dialogBlocked: Boolean): CameraPrompt = when {
    !askedOnOpen || granted -> CameraPrompt.NONE
    dialogBlocked -> CameraPrompt.OPEN_SETTINGS
    else -> CameraPrompt.ALLOW
}

/**
 * The system stops showing its dialog after two refusals. A first dialog that is dismissed also
 * comes back refused without a rationale, so only a repeated launch tells the two apart.
 */
internal fun dialogBlocked(granted: Boolean, rationaleShown: Boolean, launches: Int): Boolean = !granted && !rationaleShown && launches >= 2

/** Whether the camera may be used, and what a tap on "Allow Camera" does while it may not. */
internal class CameraAccess(val granted: Boolean, val prompt: CameraPrompt, private val onAsk: () -> Unit) {
    fun ask() = onAsk()
}

/**
 * Asks for the camera as the screen opens, and reads it again on the way back from the system
 * settings. [onAnswered] follows every answer.
 */
@Composable
internal fun rememberCameraAccess(onAnswered: () -> Unit = {}): CameraAccess {
    val context = LocalContext.current
    val activity = LocalActivity.current
    val answered by rememberUpdatedState(onAnswered)
    var askedOnOpen by remember { mutableStateOf(false) }
    var granted by remember { mutableStateOf(context.cameraGranted()) }
    var blocked by remember { mutableStateOf(false) }
    var launches by rememberSaveable { mutableIntStateOf(0) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { isGranted ->
        granted = isGranted
        blocked = dialogBlocked(
            isGranted,
            activity != null && ActivityCompat.shouldShowRequestPermissionRationale(activity, Manifest.permission.CAMERA),
            launches,
        )
        askedOnOpen = true
        answered()
    }
    val launch = {
        launches++
        launcher.launch(Manifest.permission.CAMERA)
    }
    LifecycleResumeEffect(Unit) {
        val nowGranted = context.cameraGranted()
        if (nowGranted != granted) {
            granted = nowGranted
            answered()
        }
        onPauseOrDispose {}
    }
    LaunchedEffect(Unit) {
        if (granted) askedOnOpen = true else launch()
    }
    val prompt = cameraPrompt(askedOnOpen, granted, blocked)
    return CameraAccess(granted, prompt) {
        if (prompt == CameraPrompt.OPEN_SETTINGS) openAppSettings(context) else launch()
    }
}

private fun Context.cameraGranted(): Boolean = ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED

/** The scan square of the transfer and the linked devices: the camera, or the way to allow it. */
@Composable
fun QrCodeSquare(onCode: (String) -> Unit, modifier: Modifier = Modifier) {
    val camera = rememberCameraAccess()
    Box(
        modifier = modifier
            .widthIn(max = Dimensions.qrSquareMaxWidth)
            .fillMaxWidth()
            .aspectRatio(1f)
            .clip(RoundedCornerShape(Dimensions.qrSquareCornerRadius)),
        contentAlignment = Alignment.Center,
    ) {
        when {
            camera.granted -> CameraPreview(onQrCodeDetected = { onCode(it.code) })
            camera.prompt == CameraPrompt.NONE -> QrScanFrameContent()
            else -> CameraPermissionSection(onClick = camera::ask)
        }
    }
}

@Composable
internal fun CameraPermissionSection(
    onClick: () -> Unit,
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            text = stringResource(R.string.qr_permission_camera_needed),
            fontSize = 16.sp,
            fontFamily = BricolageGrotesque,
            color = NyxTheme.colors.content,
            textAlign = TextAlign.Center,
        )

        GlassButton(
            text = stringResource(R.string.qr_permission_allow_camera),
            onClick = onClick,
            icon = null,
            size = ButtonSize.Small,
        )
    }
}
