package com.nyx.nyxchat.desktop.ports

import com.nyx.nyxchat.domain.attachment.model.AttachmentSendFailure
import com.nyx.nyxchat.domain.attachment.model.OutboxReplay
import com.nyx.nyxchat.data.attachments.transfer.OutgoingTransfers
import com.nyx.nyxchat.data.local.database.dao.AttachmentDao
import com.nyx.nyxchat.data.attachments.transfer.ResendStep
import com.nyx.nyxchat.domain.auth.BiometricUnsupportedException
import com.nyx.nyxchat.domain.auth.BiometricVault
import com.nyx.nyxchat.domain.notification.model.NotificationAccess
import com.nyx.nyxchat.domain.notification.repository.NotificationAccessRepository
import com.nyx.nyxchat.domain.push.model.DistributorConsentRequest
import com.nyx.nyxchat.domain.push.repository.DistributorConsentRepository
import com.nyx.nyxchat.domain.push.repository.PushRegistrationRepository
import com.nyx.nyxchat.domain.wake.repository.StayConnectedRepository
import dagger.Lazy
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.emptyFlow
import javax.crypto.Cipher
import javax.inject.Inject
import javax.inject.Singleton

/** Desktop has no biometric sensor: no block is ever held and none can be made. */
@Singleton
class NoBiometricVault @Inject constructor() : BiometricVault {
    override suspend fun hasBlock(): Boolean = false

    override suspend fun pinComesFirst(): Boolean = false

    override suspend fun onPinCameFirst() = Unit

    override suspend fun prepareUnlock(): BiometricVault.UnlockCipher = BiometricVault.UnlockCipher.Unavailable

    override suspend fun unlock(cipher: Cipher): BiometricVault.UnlockResult = BiometricVault.UnlockResult.ERROR

    override suspend fun prepareEnrol(): Cipher = throw BiometricUnsupportedException()

    override suspend fun enrol(cipher: Cipher) = throw BiometricUnsupportedException()

    override suspend fun scheduleRekeyWithoutStrongBox() = Unit

    override suspend fun removeBlock() = Unit

    override suspend fun unsupportedOnThisBuild(): Boolean = true
}

/** No push on desktop: the mediator keeps the queue until the socket is up. */
@Singleton
class NoPush @Inject constructor() : PushRegistrationRepository, DistributorConsentRepository {
    override val request: StateFlow<DistributorConsentRequest?> = MutableStateFlow<DistributorConsentRequest?>(null).asStateFlow()

    override suspend fun syncOnConnection() = Unit

    override suspend fun selectTransport() = Unit

    // A desktop is woken by no ring, so it never asks for a dismiss
    override suspend fun withdrawRingDismiss() = Unit

    override fun endRingDismissWithdrawal() = Unit

    override suspend fun unregisterOnMediator() = Unit

    override suspend fun isUnregisterOwed(): Boolean = false

    override suspend fun removeRegistration() = Unit

    override suspend fun approve(packageName: String) = Unit

    override suspend fun decline(packageName: String) = Unit
}

/** The app stays up in the tray while it is unlocked, so there is nothing to stay connected for. */
@Singleton
class NoStayConnected @Inject constructor() : StayConnectedRepository {
    override suspend fun set(enabled: Boolean) = Unit

    override suspend fun forget() = Unit
}

/** The notification sink is the tray, which needs no permission. */
@Singleton
class TrayNotificationAccess @Inject constructor() : NotificationAccessRepository {
    override suspend fun isPermissionRequestNeeded(): Boolean = false

    override suspend fun wasPermissionRequested(): Boolean = true

    override suspend fun markPermissionRequested() = Unit

    override suspend fun getAccess(): NotificationAccess = NotificationAccess(notificationsEnabled = true, fullScreenIntentBlocked = false)
}
