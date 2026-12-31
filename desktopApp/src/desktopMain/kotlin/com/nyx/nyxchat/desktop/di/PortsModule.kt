package com.nyx.nyxchat.desktop.di

import com.nyx.nyxchat.data.attachments.AttachmentSources
import com.nyx.nyxchat.data.attachments.DecryptedMedia
import com.nyx.nyxchat.data.attachments.export.ExportSweeper
import com.nyx.nyxchat.data.attachments.media.VideoTranscoder
import com.nyx.nyxchat.data.attachments.transfer.AttachmentDispatch
import com.nyx.nyxchat.data.attachments.transfer.BlobDownloads
import com.nyx.nyxchat.data.attachments.transfer.BlobUploads
import com.nyx.nyxchat.data.attachments.transfer.DownloadConditions
import com.nyx.nyxchat.data.attachments.transfer.RoutedBlobTransfers
import com.nyx.nyxchat.data.attachments.transfer.DownloadStore
import com.nyx.nyxchat.data.attachments.transfer.ItemDownloader
import com.nyx.nyxchat.data.attachments.transfer.ItemPreparer
import com.nyx.nyxchat.data.attachments.transfer.ItemUploader
import com.nyx.nyxchat.data.attachments.transfer.TappedDownloads
import com.nyx.nyxchat.data.attachments.transfer.TransferFailures
import com.nyx.nyxchat.data.attachments.transfer.TransferRunner
import com.nyx.nyxchat.data.attachments.transfer.TransferStore
import com.nyx.nyxchat.data.attachments.transfer.WhistleLaneRunner
import com.nyx.nyxchat.data.attachments.transfer.WhistleTransferDriver
import com.nyx.nyxchat.data.attachments.transfer.whistleLaneRunner
import com.nyx.nyxchat.data.tor.TorController
import com.nyx.nyxchat.domain.repository.WebSocketRepository
import com.nyx.nyxchat.data.attachments.transfer.WhistleTransfers
import com.nyx.nyxchat.data.repository.AutoDownloadSettingsRepositoryImpl
import com.nyx.nyxchat.data.repository.MessageRepositoryImpl
import com.nyx.nyxchat.domain.attachment.repository.AutoDownloadSettingsRepository
import com.nyx.nyxchat.data.attachments.transfer.OutgoingTransfers
import com.nyx.nyxchat.data.attachments.transfer.TransferManager
import com.nyx.nyxchat.data.attachments.transfer.TransferScheduler
import com.nyx.nyxchat.data.backup.DesktopLinkArchive
import com.nyx.nyxchat.data.backup.DesktopRestoreRecovery
import com.nyx.nyxchat.data.push.PushKeystore
import com.nyx.nyxchat.data.security.RootDetector
import com.nyx.nyxchat.data.wake.WakeLogScheduler
import com.nyx.nyxchat.desktop.files.FileSources
import com.nyx.nyxchat.desktop.media.DesktopVideoTranscoder
import com.nyx.nyxchat.desktop.ports.DesktopDecryptedMedia
import com.nyx.nyxchat.desktop.ports.DesktopLinkDevice
import com.nyx.nyxchat.desktop.ports.DesktopTransferSessions
import com.nyx.nyxchat.desktop.ports.LinkedDesktopCapabilities
import com.nyx.nyxchat.desktop.ports.DesktopDownloadConditions
import com.nyx.nyxchat.desktop.ports.DesktopTransferLockCleanup
import com.nyx.nyxchat.desktop.ports.DesktopTransferScheduler
import com.nyx.nyxchat.desktop.ports.NoExports
import com.nyx.nyxchat.desktop.ports.NoBackgroundDelivery
import com.nyx.nyxchat.desktop.ports.NoBackupArchive
import com.nyx.nyxchat.desktop.ports.NoBiometricVault
import com.nyx.nyxchat.desktop.ports.NoBiometrics
import com.nyx.nyxchat.desktop.ports.NoLockDeadline
import com.nyx.nyxchat.desktop.ports.NoPlayStore
import com.nyx.nyxchat.desktop.ports.NoPush
import com.nyx.nyxchat.desktop.ports.NoQrScan
import com.nyx.nyxchat.desktop.ports.NoRootDetector
import com.nyx.nyxchat.desktop.ports.NoStayConnected
import com.nyx.nyxchat.desktop.ports.NoWakeLogScheduler
import com.nyx.nyxchat.desktop.ports.OpenSessionCheck
import com.nyx.nyxchat.desktop.ports.OsLoginLockState
import com.nyx.nyxchat.desktop.ports.TrayNotificationAccess
import com.nyx.nyxchat.desktop.security.DesktopPushKeystore
import com.nyx.nyxchat.desktop.storage.DesktopDatabaseLock
import com.nyx.nyxchat.domain.attachment.repository.AttachmentTransferRepository
import com.nyx.nyxchat.domain.auth.AppLockCleanup
import com.nyx.nyxchat.domain.auth.BiometricVault
import com.nyx.nyxchat.domain.auth.DatabaseLock
import com.nyx.nyxchat.domain.auth.LockDeadlineCheck
import com.nyx.nyxchat.domain.auth.AuthenticationStateManager
import com.nyx.nyxchat.domain.auth.SessionOpenWaiting
import com.nyx.nyxchat.domain.auth.SessionUsableCheck
import com.nyx.nyxchat.domain.backup.BackupArchive
import com.nyx.nyxchat.domain.backup.LinkArchive
import com.nyx.nyxchat.domain.backup.RestoreRecovery
import com.nyx.nyxchat.domain.devices.LinkDevice
import com.nyx.nyxchat.domain.devices.PlatformCapabilities
import com.nyx.nyxchat.domain.notification.repository.NotificationAccessRepository
import com.nyx.nyxchat.domain.pay.FreeMonth
import com.nyx.nyxchat.domain.pay.PlayStore
import com.nyx.nyxchat.domain.push.repository.BackgroundDeliverySettingRepository
import com.nyx.nyxchat.domain.push.repository.DistributorConsentRepository
import com.nyx.nyxchat.domain.push.repository.PushRegistrationRepository
import com.nyx.nyxchat.domain.repository.BiometricsRepository
import com.nyx.nyxchat.domain.repository.QrScanRepository
import com.nyx.nyxchat.domain.security.DeviceLockState
import com.nyx.nyxchat.domain.transfer.TransferSessions
import com.nyx.nyxchat.domain.wake.repository.StayConnectedRepository
import dagger.Binds
import dagger.Lazy
import dagger.Module
import dagger.Provides
import dagger.multibindings.IntoSet
import javax.inject.Singleton

/** What the phone gets from its platform and the desktop does without: no biometrics, no push. */
@Module
interface PortsModule {
    @Binds fun biometricVault(impl: NoBiometricVault): BiometricVault

    @Binds fun databaseLock(impl: DesktopDatabaseLock): DatabaseLock

    @Binds fun pushRegistration(impl: NoPush): PushRegistrationRepository

    @Binds fun distributorConsent(impl: NoPush): DistributorConsentRepository

    @Binds fun stayConnected(impl: NoStayConnected): StayConnectedRepository

    @Binds fun notificationAccess(impl: TrayNotificationAccess): NotificationAccessRepository

    @Binds fun attachmentTransfers(impl: TransferManager): AttachmentTransferRepository

    @Binds fun outgoingTransfers(impl: TransferManager): OutgoingTransfers

    @Binds fun attachmentDispatch(impl: MessageRepositoryImpl): AttachmentDispatch

    @Binds fun blobUploads(impl: RoutedBlobTransfers): BlobUploads

    @Binds fun blobDownloads(impl: RoutedBlobTransfers): BlobDownloads

    @Binds fun whistleTransferDriver(impl: WhistleTransfers): WhistleTransferDriver

    @Binds fun autoDownloadSettings(impl: AutoDownloadSettingsRepositoryImpl): AutoDownloadSettingsRepository

    @Binds fun transferScheduler(impl: DesktopTransferScheduler): TransferScheduler

    @Binds fun downloadConditions(impl: DesktopDownloadConditions): DownloadConditions

    @Binds fun exportSweeper(impl: NoExports): ExportSweeper

    @Binds fun videoTranscoder(impl: DesktopVideoTranscoder): VideoTranscoder

    @Binds @IntoSet fun transferLockCleanup(impl: DesktopTransferLockCleanup): AppLockCleanup

    @Binds fun rootDetector(impl: NoRootDetector): RootDetector

    @Binds fun lockDeadline(impl: NoLockDeadline): LockDeadlineCheck

    @Binds fun backgroundDelivery(impl: NoBackgroundDelivery): BackgroundDeliverySettingRepository

    @Binds fun qrScan(impl: NoQrScan): QrScanRepository

    @Binds fun playStore(impl: NoPlayStore): PlayStore

    @Binds fun transferSessions(impl: DesktopTransferSessions): TransferSessions

    @Binds fun attachmentSources(impl: FileSources): AttachmentSources

    @Binds fun decryptedMedia(impl: DesktopDecryptedMedia): DecryptedMedia

    @Binds fun backupArchive(impl: NoBackupArchive): BackupArchive

    @Binds fun linkArchive(impl: DesktopLinkArchive): LinkArchive

    @Binds fun restoreRecovery(impl: DesktopRestoreRecovery): RestoreRecovery

    @Binds fun wakeLogScheduler(impl: NoWakeLogScheduler): WakeLogScheduler

    @Binds fun pushKeystore(impl: DesktopPushKeystore): PushKeystore

    @Binds fun platformCapabilities(impl: LinkedDesktopCapabilities): PlatformCapabilities

    @Binds fun linkDevice(impl: DesktopLinkDevice): LinkDevice

    @Binds fun sessionUsable(impl: OpenSessionCheck): SessionUsableCheck

    @Binds fun sessionOpenWaiting(manager: AuthenticationStateManager): SessionOpenWaiting

    @Binds fun biometricsRepository(impl: NoBiometrics): BiometricsRepository

    @Binds fun deviceLockState(impl: OsLoginLockState): DeviceLockState

    companion object {
        @Provides
        fun provideFreeMonth(): FreeMonth = FreeMonth.None

        @Provides
        @Singleton
        @WhistleLaneRunner
        fun provideWhistleLaneRunner(
            session: SessionUsableCheck,
            store: Lazy<TransferStore>,
            preparer: Lazy<ItemPreparer>,
            uploader: Lazy<ItemUploader>,
            dispatch: Lazy<AttachmentDispatch>,
            webSocketRepository: Lazy<WebSocketRepository>,
            downloads: Lazy<DownloadStore>,
            downloader: Lazy<ItemDownloader>,
            tapped: TappedDownloads,
            failures: TransferFailures,
            tor: TorController,
        ): TransferRunner = whistleLaneRunner(session, store, preparer, uploader, dispatch, webSocketRepository, downloads, downloader, tapped, failures, tor)
    }
}
