package com.nyx.nyxchat.ui.qrscan

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.util.Size
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.AspectRatio
import androidx.camera.core.CameraSelector
import androidx.camera.core.ExperimentalGetImage
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import com.nyx.nyxchat.domain.model.QrScanResult
import java.util.concurrent.Executors

private val PREVIEW_BOUND = Size(1280, 720)
private val ANALYSIS_BOUND = Size(1920, 1080)
private const val ANALYSIS_ASPECT = AspectRatio.RATIO_16_9

private fun analysisAndPreviewSelector(bound: Size, aspect: Int) = ResolutionSelector.Builder()
    .setAspectRatioStrategy(AspectRatioStrategy(aspect, AspectRatioStrategy.FALLBACK_RULE_AUTO))
    .setResolutionStrategy(ResolutionStrategy(bound, ResolutionStrategy.FALLBACK_RULE_CLOSEST_LOWER_THEN_HIGHER))
    .build()

/** Pinch changes the zoom and a tap focuses and meters where it lands. */
@SuppressLint("ClickableViewAccessibility")
private fun pinchAndTapToFocus(context: Context, previewView: PreviewView, assist: QrCameraAssist): View.OnTouchListener {
    val pinch = ScaleGestureDetector(
        context,
        object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScale(detector: ScaleGestureDetector): Boolean {
                assist.pinch(detector.scaleFactor)
                return true
            }
        },
    )
    val tap = GestureDetector(
        context,
        object : GestureDetector.SimpleOnGestureListener() {
            override fun onSingleTapUp(e: MotionEvent): Boolean {
                assist.focusAt(previewView.meteringPointFactory.createPoint(e.x, e.y))
                return true
            }
        },
    )
    return View.OnTouchListener { view, event ->
        pinch.onTouchEvent(event)
        tap.onTouchEvent(event)
        if (event.actionMasked == MotionEvent.ACTION_UP) view.performClick()
        true
    }
}

/**
 * Camera preview composable for QR code scanning using CameraX and zxing-cpp
 */
@Composable
fun CameraPreview(
    modifier: Modifier = Modifier,
    onQrCodeDetected: (QrScanResult) -> Unit = {},
    onError: (Exception) -> Unit = {},
    onPermissionStateChanged: (Boolean) -> Unit = {},
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

    var hasCameraPermission by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.CAMERA,
            ) == android.content.pm.PackageManager.PERMISSION_GRANTED,
        )
    }

    val launcher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { isGranted ->
        hasCameraPermission = isGranted
        onPermissionStateChanged(isGranted)
    }

    LaunchedEffect(Unit) {
        if (!hasCameraPermission) {
            launcher.launch(Manifest.permission.CAMERA)
        }
    }

    if (hasCameraPermission) {
        CameraContent(
            modifier = modifier,
            lifecycleOwner = lifecycleOwner,
            onQrCodeDetected = onQrCodeDetected,
            onError = onError,
        )
    }
}

@androidx.annotation.OptIn(ExperimentalGetImage::class)
@Composable
private fun CameraContent(
    modifier: Modifier = Modifier,
    lifecycleOwner: LifecycleOwner,
    onQrCodeDetected: (QrScanResult) -> Unit,
    onError: (Exception) -> Unit,
) {
    val context = LocalContext.current
    val cameraExecutor = remember { Executors.newSingleThreadExecutor() }
    val decoder = remember { QrFrameDecoder() }

    Box(modifier = modifier.fillMaxSize()) {
        AndroidView(
            factory = { ctx ->
                val previewView = PreviewView(ctx).apply {
                    setBackgroundColor(android.graphics.Color.BLACK)
                    scaleType = PreviewView.ScaleType.FILL_CENTER
                    setPadding(0, 0, 0, 0)
                    // Disable any elevation or shadow
                    elevation = 0f
                }
                val cameraProviderFuture = ProcessCameraProvider.getInstance(ctx)
                val mainExecutor = androidx.core.content.ContextCompat.getMainExecutor(ctx)

                cameraProviderFuture.addListener({
                    try {
                        val cameraProvider = cameraProviderFuture.get()

                        // Preview use case
                        val preview = Preview.Builder()
                            .setResolutionSelector(analysisAndPreviewSelector(PREVIEW_BOUND, ANALYSIS_ASPECT))
                            .build().also {
                                it.setSurfaceProvider(previewView.surfaceProvider)
                            }

                        // Image analysis for QR detection
                        val imageAnalysis = ImageAnalysis.Builder()
                            .setResolutionSelector(analysisAndPreviewSelector(ANALYSIS_BOUND, ANALYSIS_ASPECT))
                            .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                            .build()

                        // Camera selector
                        val cameraSelector = CameraSelector.DEFAULT_BACK_CAMERA

                        // Unbind all use cases before rebinding
                        cameraProvider.unbindAll()

                        // Bind use cases to camera
                        val camera = cameraProvider.bindToLifecycle(
                            lifecycleOwner,
                            cameraSelector,
                            preview,
                            imageAnalysis,
                        )
                        val assist = QrCameraAssist(camera)
                        previewView.setOnTouchListener(pinchAndTapToFocus(ctx, previewView, assist))

                        imageAnalysis.setAnalyzer(cameraExecutor) { imageProxy ->
                            try {
                                // Decoded contents are invitation material: pass them on, never log them.
                                // The view models are confined to the main thread, so the result goes there
                                val code = decoder.decode(imageProxy)
                                assist.onFrame(decoded = code != null)
                                code?.let {
                                    val result = QrScanResult(code = it, timestamp = System.currentTimeMillis())
                                    mainExecutor.execute { onQrCodeDetected(result) }
                                }
                            } finally {
                                imageProxy.close()
                            }
                        }
                    } catch (e: Exception) {
                        onError(e)
                    }
                }, ContextCompat.getMainExecutor(ctx))

                previewView
            },
            modifier = Modifier
                .fillMaxSize(),
            // Removed hardcoded clip - let parent control clipping
        )
    }

    DisposableEffect(lifecycleOwner) {
        onDispose {
            cameraExecutor.shutdown()
        }
    }
}
