package com.nyx.nyxchat.ui.camera

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.ImageFormat
import android.view.Surface
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.video.FallbackStrategy
import androidx.camera.video.FileOutputOptions
import androidx.camera.video.Quality
import androidx.camera.video.QualitySelector
import androidx.camera.video.Recorder
import androidx.camera.video.Recording
import androidx.camera.video.VideoCapture
import androidx.camera.video.VideoRecordEvent
import androidx.camera.view.PreviewView
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.nyx.nyxchat.R
import com.nyx.nyxchat.domain.attachment.model.CameraVideoTarget
import com.nyx.nyxchat.ui.chat.components.AttachmentDefaults
import com.nyx.nyxchat.ui.chat.formatPlaybackTime
import com.nyx.nyxchat.ui.components.GlassButton
import com.nyx.nyxchat.ui.icons.NyxIcon
import com.nyx.nyxchat.ui.icons.NyxIcons
import com.nyx.nyxchat.ui.theme.ButtonSize
import com.nyx.nyxchat.ui.theme.Dimensions
import com.nyx.nyxchat.ui.theme.NyxTheme
import com.nyx.nyxchat.utils.logging.Logger
import kotlinx.coroutines.launch
import java.io.File

private const val TAG = "PhotoCapture"

/** How a finished recording counts: a stop, the length limit, a size limit and the camera going away in the background leave a usable file. */
private val USABLE_FINALIZE_ERRORS = setOf(
    VideoRecordEvent.Finalize.ERROR_NONE,
    VideoRecordEvent.Finalize.ERROR_SOURCE_INACTIVE,
    VideoRecordEvent.Finalize.ERROR_DURATION_LIMIT_REACHED,
    VideoRecordEvent.Finalize.ERROR_FILE_SIZE_LIMIT_REACHED,
)

private const val NANOS_PER_MILLI = 1_000_000L
private const val MILLIS_PER_SECOND = 1_000L

/**
 * The in-app camera (`docs/protocols/attachments.md`, "On the device"): a CameraX preview with a photo mode, `ImageCapture`
 * behind a shutter, and, where the conversation takes videos ([videoEnabled]), a video mode,
 * `VideoCapture` behind a record control; a flip between the back and front cameras, and a close
 * control.
 *
 * **Photos** never touch the disk. `takePicture` is called with an `OnImageCapturedCallback`, so
 * the JPEG arrives as an [ImageProxy] in memory; its bytes and the clockwise turn that makes it
 * upright go to [onCaptured], and the caller keeps them in memory until the item is encrypted.
 *
 * **Videos** ("Camera video") are recorded raw by CameraX's `Recorder` into the file
 * [newVideoTarget] makes under `noBackupFilesDir/tmp/`, at HD, with sound only once RECORD_AUDIO is
 * granted: the microphone is asked for when the video mode first opens, the camera way, and a
 * refusal records without sound and says so, with a way to ask again; the grant is read again on
 * every resume and as each recording starts ([MicrophoneAccess]). The record control shows
 * the elapsed time, and the recording stops on its own just short of 15 minutes
 * ([VideoRecordingController.RECORDING_LIMIT_MS]), so the preparer never refuses it as too long.
 * A finished recording goes to [onVideoRecorded] by its source URI; one that failed, or was under
 * way when the screen went (close, back, the chat leaving), goes to [onVideoDiscarded] so its file
 * is deleted. A recording the system cut short in the background, or one under way when the
 * activity is recreated for a configuration change (a rotation, a fold, a resize), is finished
 * and kept.
 *
 * There is no `MediaStore`, no `OutputFileOptions` and no third-party camera intent, which would
 * leave the original in the gallery and its cloud backup.
 *
 * The CAMERA permission is asked the way the QR scanner asks it: checked on entry, requested at
 * once when missing, and a refusal shows why it is needed with a way to ask again. Back closes the
 * screen like the close control does.
 */
@Composable
fun PhotoCaptureScreen(
    onCaptured: (jpeg: ByteArray, rotationDegrees: Int) -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
    videoEnabled: Boolean = false,
    newVideoTarget: suspend () -> CameraVideoTarget? = { null },
    onVideoRecorded: (sourceUri: String) -> Unit = {},
    onVideoDiscarded: (sourceUri: String) -> Unit = {},
) {
    BackHandler(onBack = onClose)

    val context = LocalContext.current
    var hasPermission by remember {
        mutableStateOf(ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED)
    }
    var permissionRefused by remember { mutableStateOf(false) }
    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        hasPermission = granted
        permissionRefused = !granted
    }
    LaunchedEffect(Unit) {
        if (!hasPermission) permissionLauncher.launch(Manifest.permission.CAMERA)
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background),
    ) {
        when {
            hasPermission -> CameraContent(
                onCaptured = onCaptured,
                onClose = onClose,
                videoEnabled = videoEnabled,
                newVideoTarget = newVideoTarget,
                onVideoRecorded = onVideoRecorded,
                onVideoDiscarded = onVideoDiscarded,
            )
            permissionRefused -> PermissionRefusedContent(
                onAllowClick = { permissionLauncher.launch(Manifest.permission.CAMERA) },
                onClose = onClose,
            )
            // The system's permission dialog is up: only the backdrop until it answers
        }
    }
}

/** The preview bound to the lifecycle, the capture or recording use case, and the controls over them. */
@Composable
private fun CameraContent(
    onCaptured: (ByteArray, Int) -> Unit,
    onClose: () -> Unit,
    videoEnabled: Boolean,
    newVideoTarget: suspend () -> CameraVideoTarget?,
    onVideoRecorded: (String) -> Unit,
    onVideoDiscarded: (String) -> Unit,
) {
    val context = LocalContext.current
    val activity = LocalActivity.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()
    var lensFacing by rememberSaveable { mutableIntStateOf(CameraSelector.LENS_FACING_BACK) }
    var chosenMode by rememberSaveable { mutableStateOf(CameraMode.PHOTO) }
    // A conversation that stops taking videos while the camera is up falls back to photos
    val mode = if (videoEnabled) chosenMode else CameraMode.PHOTO
    var canFlip by remember { mutableStateOf(false) }
    var isCapturing by remember { mutableStateOf(false) }
    var captureFailed by remember { mutableStateOf(false) }

    val recordedNow by rememberUpdatedState(onVideoRecorded)
    val discardedNow by rememberUpdatedState(onVideoDiscarded)
    val controller = remember { VideoRecordingController() }
    var recording by remember { mutableStateOf<Recording?>(null) }

    // The microphone, asked for when the video mode first opens; without it the video has no sound
    val microphone = rememberMicrophoneAccess()
    var audioAsked by rememberSaveable { mutableStateOf(false) }
    val audioLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission(), microphone::onPermissionResult)
    LaunchedEffect(mode) {
        if (mode == CameraMode.VIDEO && !microphone.granted && !audioAsked) {
            audioAsked = true
            audioLauncher.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    val previewView = remember {
        PreviewView(context).apply { scaleType = PreviewView.ScaleType.FILL_CENTER }
    }
    val imageCapture = remember {
        ImageCapture.Builder()
            .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
            .build()
    }
    // HD is what the transcoder makes of it anyway
    val videoCapture = remember {
        VideoCapture.withOutput(
            Recorder.Builder()
                .setQualitySelector(QualitySelector.from(Quality.HD, FallbackStrategy.lowerQualityOrHigherThan(Quality.HD)))
                .build(),
        )
    }

    /** Hands a finished recording on: kept, or deleted. */
    fun deliver(end: RecordingEnd?) {
        if (end != null) microphone.onRecordingEnd()
        when (end) {
            is RecordingEnd.Recorded -> recordedNow(end.sourceUri)
            is RecordingEnd.Failed -> end.sourceUri?.let(discardedNow)
            is RecordingEnd.Abandoned -> discardedNow(end.sourceUri)
            null -> Unit
        }
    }

    fun onRecorderEvent(event: VideoRecordEvent) {
        when (event) {
            is VideoRecordEvent.Start -> controller.onStarted()
            is VideoRecordEvent.Status -> {
                if (controller.onProgress(event.recordingStats.recordedDurationNanos / NANOS_PER_MILLI)) recording?.stop()
            }
            is VideoRecordEvent.Finalize -> {
                recording = null
                val usable = event.error in USABLE_FINALIZE_ERRORS
                // The code only: a cause can name the file
                if (!usable) Logger.w(TAG, "Recording failed: ${event.error}")
                deliver(controller.onFinalized(usable))
            }
            else -> Unit
        }
    }

    fun startRecording() {
        scope.launch {
            val target = newVideoTarget()
            if (!controller.onTarget(target?.sourceUri)) {
                // Made for a screen that went meanwhile: nothing records into it
                if (target != null) discardedNow(target.sourceUri)
                return@launch
            }
            val output = FileOutputOptions.Builder(File(requireNotNull(target).filePath))
                .setDurationLimitMillis(controller.limitMs)
                .build()
            try {
                val pending = videoCapture.output.prepareRecording(context, output)
                // Sound only with the microphone granted, read again now; the same reading decides
                // what the screen says about sound until the recording ends
                val withSound = if (microphone.onRecordingStart(hasAudioPermission(context))) {
                    pending.withAudioEnabled()
                } else {
                    pending
                }
                recording = withSound.start(ContextCompat.getMainExecutor(context)) { onRecorderEvent(it) }
            } catch (e: IllegalStateException) {
                Logger.w(TAG, "Recording not started: ${e.javaClass.simpleName}")
                deliver(controller.onStartFailed())
            } catch (e: SecurityException) {
                Logger.w(TAG, "Recording not started: ${e.javaClass.simpleName}")
                deliver(controller.onStartFailed())
            }
        }
    }

    // Rebinds when the lens or the mode changes; unbinds when the screen leaves, so the camera is
    // released with it rather than with the activity. One mode's use case at a time: a photo and a
    // video use case together are not bound on every device.
    DisposableEffect(lensFacing, mode) {
        var disposed = false
        var bound: ProcessCameraProvider? = null
        val providerFuture = ProcessCameraProvider.getInstance(context)
        providerFuture.addListener({
            if (disposed) return@addListener
            try {
                val provider = providerFuture.get()
                bound = provider
                canFlip = provider.hasCamera(CameraSelector.DEFAULT_BACK_CAMERA) && provider.hasCamera(CameraSelector.DEFAULT_FRONT_CAMERA)
                val preview = Preview.Builder().build().also { it.setSurfaceProvider(previewView.surfaceProvider) }
                val rotation = previewView.display?.rotation ?: Surface.ROTATION_0
                imageCapture.targetRotation = rotation
                videoCapture.targetRotation = rotation
                provider.unbindAll()
                provider.bindToLifecycle(
                    lifecycleOwner,
                    CameraSelector.Builder().requireLensFacing(lensFacing).build(),
                    preview,
                    if (mode == CameraMode.VIDEO) videoCapture else imageCapture,
                )
            } catch (e: Exception) {
                // The type only: a camera failure names no device detail in the log
                Logger.w(TAG, "Camera not bound: ${e.javaClass.simpleName}")
                captureFailed = true
            }
        }, ContextCompat.getMainExecutor(context))
        onDispose {
            disposed = true
            bound?.unbindAll()
        }
    }

    // A recording under way when the screen goes is stopped, and its file deleted once finished;
    // when it goes only because the activity is recreated for a configuration change, the file is
    // kept and joins the selection. The stop covers a recorder that started and has not reported
    // yet as well.
    DisposableEffect(Unit) {
        onDispose {
            if (activity?.isChangingConfigurations == true) controller.onConfigurationChange() else controller.onLeave()
            recording?.stop()
        }
    }

    AndroidView(factory = { previewView }, modifier = Modifier.fillMaxSize())

    PhotoCaptureControls(
        canFlip = canFlip && !controller.isActive,
        isCapturing = isCapturing,
        showCaptureFailed = captureFailed,
        onShutterClick = {
            if (isCapturing) return@PhotoCaptureControls
            isCapturing = true
            captureFailed = false
            imageCapture.takePicture(
                ContextCompat.getMainExecutor(context),
                object : ImageCapture.OnImageCapturedCallback() {
                    override fun onCaptureSuccess(image: ImageProxy) {
                        val jpeg = image.jpegBytes()
                        val rotationDegrees = image.imageInfo.rotationDegrees
                        image.close()
                        isCapturing = false
                        if (jpeg == null) {
                            captureFailed = true
                        } else {
                            onCaptured(jpeg, rotationDegrees)
                        }
                    }

                    override fun onError(exception: ImageCaptureException) {
                        Logger.w(TAG, "Capture failed: ${exception.imageCaptureError}")
                        isCapturing = false
                        captureFailed = true
                    }
                },
            )
        },
        onFlipClick = {
            lensFacing = if (lensFacing == CameraSelector.LENS_FACING_BACK) CameraSelector.LENS_FACING_FRONT else CameraSelector.LENS_FACING_BACK
        },
        onCloseClick = onClose,
        mode = mode,
        videoEnabled = videoEnabled,
        recordingState = controller.state,
        showRecordFailed = controller.failed,
        recordsWithoutSound = mode == CameraMode.VIDEO && microphone.recordsWithoutSound,
        onModeChange = { selected ->
            if (!controller.isActive && !isCapturing) {
                captureFailed = false
                chosenMode = selected
            }
        },
        onRecordClick = {
            when (controller.onRecordClick()) {
                RecorderCommand.START -> startRecording()
                RecorderCommand.STOP -> recording?.stop()
                RecorderCommand.NONE -> Unit
            }
        },
        onAllowMicrophoneClick = { audioLauncher.launch(Manifest.permission.RECORD_AUDIO) },
    )
}

/**
 * The JPEG bytes of an in-memory capture, copied out of its first plane, or null when the frame
 * is not a JPEG. `ImageCapture` delivers JPEG unless an output format was asked for, and none is.
 */
private fun ImageProxy.jpegBytes(): ByteArray? {
    if (format != ImageFormat.JPEG) return null
    val buffer = planes.firstOrNull()?.buffer ?: return null
    buffer.rewind()
    return ByteArray(buffer.remaining()).also { buffer.get(it) }
}

/**
 * The chrome over the preview: close at the top start; at the bottom centre the shutter, or in
 * the video mode the record control, with the flip control at its end, the photo/video switch
 * above them where the conversation takes videos, the elapsed time while a video records, and the
 * reason when a capture or a recording failed. Stateless, so it previews without a camera.
 *
 * While a video records, the mode switch and the flip are gone, so the recording keeps its camera.
 */
@Composable
fun PhotoCaptureControls(
    canFlip: Boolean,
    isCapturing: Boolean,
    showCaptureFailed: Boolean,
    onShutterClick: () -> Unit,
    onFlipClick: () -> Unit,
    onCloseClick: () -> Unit,
    modifier: Modifier = Modifier,
    mode: CameraMode = CameraMode.PHOTO,
    videoEnabled: Boolean = false,
    recordingState: VideoRecordingState = VideoRecordingState.Idle,
    showRecordFailed: Boolean = false,
    recordsWithoutSound: Boolean = false,
    onModeChange: (CameraMode) -> Unit = {},
    onRecordClick: () -> Unit = {},
    onAllowMicrophoneClick: () -> Unit = {},
) {
    val recordingActive = recordingState != VideoRecordingState.Idle
    Box(modifier = modifier.fillMaxSize()) {
        IconButton(
            onClick = onCloseClick,
            modifier = Modifier
                .align(Alignment.TopStart)
                .statusBarsPadding()
                .padding(Dimensions.paddingMedium)
                .size(Dimensions.minTouchTarget)
                .semantics { role = Role.Button },
        ) {
            NyxIcon(
                glyph = NyxIcons.X,
                contentDescription = stringResource(R.string.content_desc_camera_close),
                tint = MaterialTheme.colorScheme.onBackground,
                modifier = Modifier.size(Dimensions.iconSizeMedium),
            )
        }

        Column(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .background(MaterialTheme.colorScheme.background.copy(alpha = AttachmentDefaults.CAMERA_SCRIM_ALPHA))
                .padding(top = Dimensions.paddingLarge, bottom = Dimensions.cameraControlsBottomPadding),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(Dimensions.spacingMedium),
        ) {
            val failure = when {
                mode == CameraMode.PHOTO && showCaptureFailed -> R.string.attachment_error_capture_failed
                mode == CameraMode.VIDEO && (showRecordFailed || showCaptureFailed) -> R.string.attachment_error_record_failed
                else -> null
            }
            if (failure != null) {
                Text(
                    text = stringResource(failure),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    textAlign = TextAlign.Center,
                    // Raised by the shutter, which moves focus nowhere
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Assertive },
                )
            }

            if (mode == CameraMode.VIDEO && recordsWithoutSound) {
                WithoutSoundLine(onAllowMicrophoneClick = onAllowMicrophoneClick)
            }

            when (recordingState) {
                is VideoRecordingState.Recording -> RecordingTime(recordingState.elapsedMs)
                is VideoRecordingState.Stopping -> RecordingTime(recordingState.elapsedMs)
                else -> if (videoEnabled) {
                    CameraModeSwitch(mode = mode, enabled = !isCapturing, onModeChange = onModeChange)
                }
            }

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = Dimensions.paddingXLarge),
            ) {
                if (mode == CameraMode.VIDEO) {
                    RecordButton(
                        isRecording = recordingActive && recordingState != VideoRecordingState.Starting,
                        enabled = recordingState == VideoRecordingState.Idle || recordingState is VideoRecordingState.Recording,
                        onClick = onRecordClick,
                        modifier = Modifier.align(Alignment.Center),
                    )
                } else {
                    ShutterButton(
                        enabled = !isCapturing,
                        onClick = onShutterClick,
                        modifier = Modifier.align(Alignment.Center),
                    )
                }
                if (canFlip && !recordingActive) {
                    IconButton(
                        onClick = onFlipClick,
                        modifier = Modifier
                            .align(Alignment.CenterEnd)
                            .size(Dimensions.minTouchTarget)
                            .semantics { role = Role.Button },
                    ) {
                        NyxIcon(
                            glyph = NyxIcons.CameraRotate,
                            contentDescription = stringResource(R.string.content_desc_camera_flip),
                            tint = MaterialTheme.colorScheme.onBackground,
                            modifier = Modifier.size(Dimensions.iconSizeMedium),
                        )
                    }
                }
            }
        }
    }
}

/** The photo/video switch: two chips styled as the selection strip's, read as tabs. */
@Composable
private fun CameraModeSwitch(
    mode: CameraMode,
    enabled: Boolean,
    onModeChange: (CameraMode) -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier.selectableGroup(),
        horizontalArrangement = Arrangement.spacedBy(Dimensions.spacingSmall),
    ) {
        CameraModeChip(
            label = stringResource(R.string.camera_mode_photo),
            selected = mode == CameraMode.PHOTO,
            enabled = enabled,
            onClick = { onModeChange(CameraMode.PHOTO) },
        )
        CameraModeChip(
            label = stringResource(R.string.camera_mode_video),
            selected = mode == CameraMode.VIDEO,
            enabled = enabled,
            onClick = { onModeChange(CameraMode.VIDEO) },
        )
    }
}

@Composable
private fun CameraModeChip(
    label: String,
    selected: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .heightIn(min = Dimensions.minTouchTarget)
            .clip(CircleShape)
            .background(MaterialTheme.colorScheme.onBackground.copy(alpha = if (selected) AttachmentDefaults.CHIP_SELECTED_ALPHA else AttachmentDefaults.CHIP_ALPHA))
            // `selectable` with Role.Tab hands the screen reader both the action and the
            // selected state, as the bottom navigation's tabs do
            .selectable(selected = selected, enabled = enabled, role = Role.Tab, onClick = onClick)
            .padding(horizontal = Dimensions.paddingMedium),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onBackground.copy(alpha = if (selected) 1f else AttachmentDefaults.SUPPORTING_ALPHA),
        )
    }
}

/** The elapsed time of a recording, `m:ss`, beside a red dot; read as "Recording, m:ss". */
@Composable
private fun RecordingTime(
    elapsedMs: Long,
    modifier: Modifier = Modifier,
) {
    // Whole seconds only, so the time never runs ahead of the recording
    val shown = formatPlaybackTime(elapsedMs - elapsedMs % MILLIS_PER_SECOND)
    val description = stringResource(R.string.content_desc_camera_recording_time, shown)
    Row(
        modifier = modifier
            .heightIn(min = Dimensions.minTouchTarget)
            .semantics(mergeDescendants = true) { contentDescription = description },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Dimensions.spacingSmall),
    ) {
        Box(
            modifier = Modifier
                .size(Dimensions.cameraRecordingDotSize)
                .background(NyxTheme.colors.errorText, CircleShape),
        )
        Text(
            text = shown,
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onBackground,
        )
    }
}

/** The microphone was refused: the video has no sound, and the microphone can be asked for again. */
@Composable
private fun WithoutSoundLine(
    onAllowMicrophoneClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val allowLabel = stringResource(R.string.camera_allow_microphone)
    Row(
        modifier = modifier.padding(horizontal = Dimensions.paddingMedium),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Dimensions.spacingSmall),
    ) {
        Text(
            text = stringResource(R.string.camera_video_without_sound),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onBackground.copy(alpha = AttachmentDefaults.SUPPORTING_ALPHA),
        )
        Text(
            text = allowLabel,
            style = MaterialTheme.typography.bodySmall,
            color = NyxTheme.colors.content,
            modifier = Modifier
                .minimumInteractiveComponentSize()
                .clickable(onClickLabel = allowLabel, role = Role.Button, onClick = onAllowMicrophoneClick),
        )
    }
}

/** The shutter: a ring with a disc inside, dimmed while a capture is in flight. */
@Composable
private fun ShutterButton(
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val label = stringResource(R.string.content_desc_camera_shutter)
    Box(
        modifier = modifier
            .size(Dimensions.cameraShutterSize)
            .clip(CircleShape)
            .border(Dimensions.borderWidthThick, MaterialTheme.colorScheme.onBackground, CircleShape)
            .clickable(enabled = enabled, onClickLabel = label, role = Role.Button, onClick = onClick)
            .semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .size(Dimensions.cameraShutterInnerSize)
                .background(
                    MaterialTheme.colorScheme.onBackground.copy(alpha = if (enabled) 1f else AttachmentDefaults.DISABLED_ALPHA),
                    CircleShape,
                ),
        )
    }
}

/**
 * The record control: the shutter's ring around a red disc, which becomes a stop square while it
 * records; dimmed while the recorder starts or finishes.
 */
@Composable
private fun RecordButton(
    isRecording: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val label = stringResource(if (isRecording) R.string.content_desc_camera_stop else R.string.content_desc_camera_record)
    val fill = NyxTheme.colors.errorText.copy(alpha = if (enabled) 1f else AttachmentDefaults.DISABLED_ALPHA)
    Box(
        modifier = modifier
            .size(Dimensions.cameraShutterSize)
            .clip(CircleShape)
            .border(Dimensions.borderWidthThick, MaterialTheme.colorScheme.onBackground, CircleShape)
            .clickable(enabled = enabled, onClickLabel = label, role = Role.Button, onClick = onClick)
            .semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) {
        if (isRecording) {
            Box(
                modifier = Modifier
                    .size(Dimensions.cameraRecordStopSize)
                    .background(fill, RoundedCornerShape(Dimensions.cornerRadiusMedium)),
            )
        } else {
            Box(
                modifier = Modifier
                    .size(Dimensions.cameraShutterInnerSize)
                    .background(fill, CircleShape),
            )
        }
    }
}

/** The camera was refused: why it is needed, a way to ask again, and the close control. */
@Composable
private fun PermissionRefusedContent(
    onAllowClick: () -> Unit,
    onClose: () -> Unit,
) {
    Box(modifier = Modifier.fillMaxSize()) {
        IconButton(
            onClick = onClose,
            modifier = Modifier
                .align(Alignment.TopStart)
                .statusBarsPadding()
                .padding(Dimensions.paddingMedium)
                .size(Dimensions.minTouchTarget)
                .semantics { role = Role.Button },
        ) {
            NyxIcon(
                glyph = NyxIcons.X,
                contentDescription = stringResource(R.string.content_desc_camera_close),
                tint = MaterialTheme.colorScheme.onBackground,
                modifier = Modifier.size(Dimensions.iconSizeMedium),
            )
        }
        Column(
            modifier = Modifier
                .align(Alignment.Center)
                .padding(horizontal = Dimensions.screenPaddingHorizontal),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(Dimensions.spacingLarge),
        ) {
            Text(
                text = stringResource(R.string.camera_permission_message),
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onBackground,
                textAlign = TextAlign.Center,
            )
            GlassButton(
                text = stringResource(R.string.qr_permission_allow_camera),
                onClick = onAllowClick,
                icon = null,
                size = ButtonSize.Small,
            )
        }
    }
}
