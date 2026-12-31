package com.nyx.nyxchat.desktop.ports

import com.nyx.nyxchat.data.security.RootDetector
import com.nyx.nyxchat.domain.auth.LockDeadlineCheck
import com.nyx.nyxchat.domain.model.CameraPermissionState
import com.nyx.nyxchat.domain.model.QrScanResult
import com.nyx.nyxchat.domain.model.Result
import com.nyx.nyxchat.domain.pay.PlanChoice
import com.nyx.nyxchat.domain.pay.PlayHolding
import com.nyx.nyxchat.domain.pay.PlayStore
import com.nyx.nyxchat.domain.pay.PurchaseHost
import com.nyx.nyxchat.domain.pay.PurchaseOutcome
import com.nyx.nyxchat.domain.pay.RestoreResult
import com.nyx.nyxchat.domain.push.model.GooglePush
import com.nyx.nyxchat.domain.push.repository.BackgroundDeliverySettingRepository
import com.nyx.nyxchat.domain.repository.BiometricsRepository
import com.nyx.nyxchat.domain.repository.QrScanRepository
import com.nyx.nyxchat.domain.security.DeviceLockState
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flowOf

/** A computer has no root to detect; the vault's own protection is what counts there. */
@Singleton
class NoRootDetector @Inject constructor() : RootDetector {
    override fun isDeviceRooted() = RootDetector.RootDetectionResult(isRooted = false, detectionMethods = emptyList(), confidence = 0f)
}

/** A lock starts a new process, so no deadline can pass while the app runs. */
@Singleton
class NoLockDeadline @Inject constructor() : LockDeadlineCheck {
    override fun lockIfDeadlinePassed(): Boolean = false
}

@Singleton
class NoBackgroundDelivery @Inject constructor() : BackgroundDeliverySettingRepository {
    override suspend fun isDeliveryPossible(): Boolean = false

    override suspend fun googlePush(): GooglePush = GooglePush.ABSENT

    override suspend fun isBatteryRestricted(): Boolean = false

    override suspend fun isOn(): Boolean = false

    override fun observeDistributorInstalled(): Flow<Boolean> = flowOf(false)

    override val turnedOn: Flow<Unit> = emptyFlow()
}

/** A computer has no camera to scan a code with; a code is typed in. */
@Singleton
class NoQrScan @Inject constructor() : QrScanRepository {
    override suspend fun getCameraPermissionState(): CameraPermissionState = CameraPermissionState.DENIED

    override suspend fun requestCameraPermission(): CameraPermissionState = CameraPermissionState.DENIED

    override fun startScanning(): Flow<Result<QrScanResult>> = emptyFlow()

    override suspend fun stopScanning() = Unit

    override suspend fun validateConnectionCode(code: String): Result<Boolean> = Result.Success(false)

    override suspend fun hasCameraHardware(): Boolean = false
}

/** The desktop is paid for through the main device's entitlement, never through a store of its own. */
@Singleton
class NoPlayStore @Inject constructor() : PlayStore {
    override suspend fun holdings(): List<PlayHolding> = emptyList()

    override suspend fun choices(): List<PlanChoice> = emptyList()

    override suspend fun purchase(activity: PurchaseHost, choice: PlanChoice, replace: Boolean): PurchaseOutcome = PurchaseOutcome.UNAVAILABLE

    override val changes: Flow<Unit> = emptyFlow()

    override suspend fun restore() = RestoreResult.NOTHING
}

/** A computer has no fingerprint or face to enrol, so the biometrics row is not offered. */
@Singleton
class NoBiometrics @Inject constructor() : BiometricsRepository {
    override suspend fun isBiometricAvailable(): Boolean = false

    override suspend fun canEnrollBiometric(): Boolean = false
}

/** The computer's own login stands in front of the vault, and no API says whether it is set, so the warning row is never shown. */
@Singleton
class OsLoginLockState @Inject constructor() : DeviceLockState {
    override fun hasSecureLockScreen(): Boolean = true

    override fun isKeyguardLocked(): Boolean = false

    override fun keyguardLocked(): Flow<Boolean> = flowOf(false)
}
