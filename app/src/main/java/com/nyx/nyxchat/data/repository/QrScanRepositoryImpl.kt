package com.nyx.nyxchat.data.repository

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import androidx.core.content.ContextCompat
import com.nyx.nyxchat.constants.AppConstants
import com.nyx.nyxchat.domain.model.AppError
import com.nyx.nyxchat.domain.model.CameraPermissionState
import com.nyx.nyxchat.domain.model.InviteKeys
import com.nyx.nyxchat.domain.model.QrScanResult
import com.nyx.nyxchat.domain.model.Result
import com.nyx.nyxchat.domain.repository.QrScanRepository
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import org.json.JSONException
import org.json.JSONObject
import javax.inject.Inject
import javax.inject.Singleton

/**
 * A nonce is 16 random bytes rendered as **lower-case** hex, so exactly 32 characters.
 *
 * Lower-case only is deliberate: the nonce is the literal storage key for the pending-connection
 * record, so an upper-case variant would pass validation and then never resolve to a record.
 */
private val NONCE_PATTERN = Regex("^[0-9a-f]{${AppConstants.Invite.NONCE_HEX_LENGTH}}$")

/**
 * Real implementation of QrScanRepository focusing on permissions and validation
 * Camera management is handled by the UI layer (CameraPreview composable)
 */
@Singleton
class QrScanRepositoryImpl @Inject constructor(
    @ApplicationContext private val context: Context,
) : QrScanRepository {

    private var isScanning = false

    override suspend fun getCameraPermissionState(): CameraPermissionState = when (ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA)) {
        PackageManager.PERMISSION_GRANTED -> CameraPermissionState.GRANTED
        PackageManager.PERMISSION_DENIED -> {
            // The rationale check needs an Activity; the UI decides what DENIED means
            CameraPermissionState.DENIED
        }
        else -> CameraPermissionState.NOT_REQUESTED
    }

    override suspend fun requestCameraPermission(): CameraPermissionState {
        // Note: Actual permission request is handled by CameraPreview composable
        // using rememberLauncherForActivityResult. This method returns current state
        // after the request flow is triggered by the UI layer.
        return getCameraPermissionState()
    }

    override fun startScanning(): Flow<Result<QrScanResult>> = callbackFlow {
        // For the real implementation, the camera management is handled by the UI layer (CameraPreview composable)
        // This method now serves as a bridge to indicate scanning state
        // The actual QR detection results will come from the CameraPreview composable

        // Emit loading state to indicate scanning has started
        trySend(Result.Loading)

        // In a real implementation, this would establish communication with the camera
        // but since CameraPreview handles camera directly, we keep this simple

        awaitClose {
            isScanning = false
            // Camera cleanup is handled by the CameraPreview composable
        }
    }

    override suspend fun stopScanning() {
        isScanning = false
        // Camera cleanup is handled by the CameraPreview composable
    }

    /**
     * Validates that a scanned string is a Nyx connection payload.
     *
     * The payload is the JSON object written by `InviteRepositoryImpl.generateInviteLink`:
     * `{"did": "did:peer:…", "nonce": "<32 hex chars>", "name": "<display name>", "rk": {"ik", "otk", "caps", "kh"}}`,
     * where `rk` holds the inviter's two 32-byte keys, the capability byte and the SHA-256 of its ML-KEM key.
     *
     * Every field is checked before the scan flow acts on it — the DID is fed straight into
     * DIDComm packing and the nonce is echoed back to the inviter, so an arbitrary string that
     * merely happens to be 8 characters long has no business getting that far.
     */
    override suspend fun validateConnectionCode(code: String): Result<Boolean> = try {
        Result.Success(isValidConnectionPayload(code))
    } catch (e: Exception) {
        Result.Error(AppError.ValidationError("Connection code validation failed", cause = e))
    }

    private fun isValidConnectionPayload(code: String): Boolean {
        if (code.isBlank()) return false
        // A code to link a device belongs to the Linked devices scanner alone
        if (com.nyx.nyxchat.domain.devices.LinkCodec.isLink(code)) return false

        val json = try {
            JSONObject(code)
        } catch (e: JSONException) {
            return false
        }

        val did = json.optString("did")
        if (!did.startsWith(AppConstants.Invite.DID_PEER_PREFIX)) return false
        if (did.length <= AppConstants.Invite.DID_PEER_PREFIX.length) return false

        val nonce = json.optString("nonce")
        if (!NONCE_PATTERN.matches(nonce)) return false

        val name = json.optString("name")
        if (name.isBlank() || name.length > AppConstants.Invite.MAX_QR_NAME_LENGTH) return false

        // The keys the Olm session starts from: two 32-byte keys, the capability byte and the 32-byte fingerprint of the ML-KEM key
        if (InviteKeys.decode(json.optJSONObject("rk")) == null) return false

        return true
    }

    override suspend fun hasCameraHardware(): Boolean = try {
        context.packageManager.hasSystemFeature(PackageManager.FEATURE_CAMERA_ANY) ||
            context.packageManager.hasSystemFeature(PackageManager.FEATURE_CAMERA) ||
            context.packageManager.hasSystemFeature(PackageManager.FEATURE_CAMERA_FRONT)
    } catch (e: Exception) {
        // If there's an error checking hardware features, assume no camera for safety
        false
    }
}
