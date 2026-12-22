package com.nyx.nyxchat.ui.qrscan

import android.os.SystemClock
import androidx.camera.core.Camera
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.MeteringPoint
import androidx.camera.core.SurfaceOrientedMeteringPointFactory
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt

/**
 * What a phone held up to another phone's screen needs from the camera: a zoom that lets the user
 * stand back from the close-focus distance, focus and exposure metered on the middle of the view,
 * and a darker exposure to try when a bright screen clips white. Nothing is locked, there is no
 * torch, and a decoded code puts everything back.
 */
class QrCameraAssist(
    private val camera: Camera,
    private val now: () -> Long = SystemClock::elapsedRealtime,
) {
    private var lastDecode = now()
    private var lastFocus = lastDecode
    private var lastExposureSwitch = lastDecode
    private var darker = false

    init {
        setZoom(AUTO_ZOOM)
        focusAt(centre())
    }

    /** Called for every analysed frame; [decoded] says whether it held a code. */
    fun onFrame(decoded: Boolean) {
        val time = now()
        if (decoded) {
            lastDecode = time
            if (darker) setDarker(false)
            return
        }
        if (time - lastFocus >= REFOCUS_MS) focusAt(centre())
        if (time - lastDecode >= EXPOSURE_FALLBACK_MS && time - lastExposureSwitch >= EXPOSURE_FALLBACK_MS) setDarker(!darker)
    }

    fun pinch(scale: Float) {
        val zoom = camera.cameraInfo.zoomState.value ?: return
        setZoom(zoom.zoomRatio * scale)
    }

    fun focusAt(point: MeteringPoint) {
        lastFocus = now()
        val both = FocusMeteringAction.Builder(point, FocusMeteringAction.FLAG_AF or FocusMeteringAction.FLAG_AE)
            .setAutoCancelDuration(AUTO_CANCEL_SECONDS, TimeUnit.SECONDS)
            .build()
        val action = if (camera.cameraInfo.isFocusMeteringSupported(both)) {
            both
        } else {
            FocusMeteringAction.Builder(point, FocusMeteringAction.FLAG_AF).setAutoCancelDuration(AUTO_CANCEL_SECONDS, TimeUnit.SECONDS).build()
        }
        camera.cameraControl.startFocusAndMetering(action)
    }

    private fun centre(): MeteringPoint = SurfaceOrientedMeteringPointFactory(1f, 1f).createPoint(0.5f, 0.5f)

    private fun setZoom(ratio: Float) {
        val zoom = camera.cameraInfo.zoomState.value ?: return
        camera.cameraControl.setZoomRatio(ratio.coerceIn(zoom.minZoomRatio, zoom.maxZoomRatio))
    }

    private fun setDarker(value: Boolean) {
        lastExposureSwitch = now()
        val exposure = camera.cameraInfo.exposureState
        if (!exposure.isExposureCompensationSupported) return
        val step = exposure.exposureCompensationStep.toFloat()
        if (step <= 0f) return
        darker = value
        val index = if (value) (DARKER_EV / step).roundToInt().coerceIn(exposure.exposureCompensationRange.lower, 0) else 0
        camera.cameraControl.setExposureCompensationIndex(index)
    }
}

private const val AUTO_ZOOM = 2f
private const val REFOCUS_MS = 3_000L
private const val EXPOSURE_FALLBACK_MS = 2_000L
private const val AUTO_CANCEL_SECONDS = 3L
private const val DARKER_EV = -1f
