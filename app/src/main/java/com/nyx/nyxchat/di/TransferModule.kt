package com.nyx.nyxchat.di

import android.content.Context
import com.nyx.nyxchat.data.attachments.AttachmentFileStore
import com.nyx.nyxchat.data.attachments.AttachmentSources
import com.nyx.nyxchat.data.attachments.CameraVideos
import com.nyx.nyxchat.data.attachments.CapturedFrameSources
import com.nyx.nyxchat.data.attachments.CapturedFrames
import com.nyx.nyxchat.data.attachments.PickedSourceInspector
import com.nyx.nyxchat.data.attachments.control.BlobControl
import com.nyx.nyxchat.data.attachments.control.BlobGrants
import com.nyx.nyxchat.data.attachments.export.ExportDirectory
import com.nyx.nyxchat.data.attachments.export.ExportSweeper
import com.nyx.nyxchat.data.attachments.media.AudioRecordVoiceSource
import com.nyx.nyxchat.data.attachments.media.ImageCodec
import com.nyx.nyxchat.data.attachments.media.ImageReencoder
import com.nyx.nyxchat.data.attachments.media.MediaCodecVoiceEncoder
import com.nyx.nyxchat.data.attachments.media.PhotoEditRepositoryImpl
import com.nyx.nyxchat.data.attachments.media.ThumbnailMaker
import com.nyx.nyxchat.data.attachments.media.Thumbnailer
import com.nyx.nyxchat.data.attachments.media.TransformerVideoTranscoder
import com.nyx.nyxchat.data.attachments.media.VideoTranscoder
import com.nyx.nyxchat.data.attachments.media.VoiceMp4Writer
import com.nyx.nyxchat.data.attachments.media.VoiceRecorder
import com.nyx.nyxchat.data.attachments.media.VoiceRecordingRepositoryImpl
import com.nyx.nyxchat.data.attachments.transfer.AppForegroundStarts
import com.nyx.nyxchat.data.attachments.transfer.AttachmentDispatch
import com.nyx.nyxchat.data.attachments.transfer.BlobDownloads
import com.nyx.nyxchat.data.attachments.transfer.BlobUploads
import com.nyx.nyxchat.data.attachments.transfer.DownloadConditions
import com.nyx.nyxchat.data.attachments.transfer.DownloadStore
import com.nyx.nyxchat.data.attachments.transfer.ItemDownloader
import com.nyx.nyxchat.data.attachments.transfer.ItemPreparer
import com.nyx.nyxchat.data.attachments.transfer.ItemUploader
import com.nyx.nyxchat.data.attachments.transfer.LinkedAccount
import com.nyx.nyxchat.data.attachments.transfer.MailboxChats
import com.nyx.nyxchat.data.attachments.transfer.OutgoingAttachments
import com.nyx.nyxchat.data.attachments.transfer.OutgoingTransfers
import com.nyx.nyxchat.data.attachments.transfer.PlatformDownloadConditions
import com.nyx.nyxchat.data.attachments.transfer.PlatformTransferScheduler
import com.nyx.nyxchat.data.attachments.transfer.RoomLinkedAccount
import com.nyx.nyxchat.data.attachments.transfer.RoomMailboxChats
import com.nyx.nyxchat.data.attachments.transfer.RoomOutgoingAttachments
import com.nyx.nyxchat.data.attachments.transfer.RoutedBlobTransfers
import com.nyx.nyxchat.data.attachments.transfer.TappedDownloads
import com.nyx.nyxchat.data.attachments.transfer.TorWhistleBlobLanes
import com.nyx.nyxchat.data.attachments.transfer.TransferFailures
import com.nyx.nyxchat.data.attachments.transfer.TransferLockCleanup
import com.nyx.nyxchat.data.attachments.transfer.TransferManager
import com.nyx.nyxchat.data.attachments.transfer.TransferRunner
import com.nyx.nyxchat.data.attachments.transfer.TransferScheduler
import com.nyx.nyxchat.data.attachments.transfer.TransferStore
import com.nyx.nyxchat.data.attachments.transfer.WhistleBlobLanes
import com.nyx.nyxchat.data.attachments.transfer.WhistleLaneRunner
import com.nyx.nyxchat.data.attachments.transfer.WhistleTransferDriver
import com.nyx.nyxchat.data.attachments.transfer.WhistleTransfers
import com.nyx.nyxchat.data.attachments.transfer.whistleLaneRunner
import com.nyx.nyxchat.data.attachments.view.AttachmentPlaybackRepositoryImpl
import com.nyx.nyxchat.data.linkpreview.RoutedLinkPreviewSource
import com.nyx.nyxchat.data.local.preferences.AutoDownloadPreferences
import com.nyx.nyxchat.data.local.preferences.UserAutoDownloadPreferences
import com.nyx.nyxchat.data.repository.AutoDownloadSettingsRepositoryImpl
import com.nyx.nyxchat.data.repository.DefaultChatTimerRepositoryImpl
import com.nyx.nyxchat.data.repository.ForwardAttachmentRepositoryImpl
import com.nyx.nyxchat.data.repository.IncomingAttachmentRepositoryImpl
import com.nyx.nyxchat.data.repository.LinkPreviewSettingRepositoryImpl
import com.nyx.nyxchat.data.repository.MediaQualityRepositoryImpl
import com.nyx.nyxchat.data.repository.MessageRepositoryImpl
import com.nyx.nyxchat.data.repository.OutgoingAttachmentRepositoryImpl
import com.nyx.nyxchat.data.repository.PlaybackSpeedRepositoryImpl
import com.nyx.nyxchat.data.tor.TorController
import com.nyx.nyxchat.domain.attachment.repository.AttachmentPlaybackRepository
import com.nyx.nyxchat.domain.attachment.repository.AttachmentTransferRepository
import com.nyx.nyxchat.domain.attachment.repository.AutoDownloadSettingsRepository
import com.nyx.nyxchat.domain.attachment.repository.CameraVideoRepository
import com.nyx.nyxchat.domain.attachment.repository.CapturedPhotoRepository
import com.nyx.nyxchat.domain.attachment.repository.ForwardAttachmentRepository
import com.nyx.nyxchat.domain.attachment.repository.IncomingAttachmentRepository
import com.nyx.nyxchat.domain.attachment.repository.MediaQualityRepository
import com.nyx.nyxchat.domain.attachment.repository.OutgoingAttachmentRepository
import com.nyx.nyxchat.domain.attachment.repository.PhotoEditRepository
import com.nyx.nyxchat.domain.attachment.repository.PickedSourceRepository
import com.nyx.nyxchat.domain.attachment.repository.PlaybackSpeedRepository
import com.nyx.nyxchat.domain.attachment.repository.VoiceRecordingRepository
import com.nyx.nyxchat.domain.auth.AppLockCleanup
import com.nyx.nyxchat.domain.auth.SessionUsableCheck
import com.nyx.nyxchat.domain.linkpreview.LinkPreviewSettingRepository
import com.nyx.nyxchat.domain.linkpreview.LinkPreviewSource
import com.nyx.nyxchat.domain.message.AppVisibility
import com.nyx.nyxchat.domain.repository.DefaultChatTimerRepository
import com.nyx.nyxchat.domain.repository.WebSocketRepository
import com.nyx.nyxchat.ui.chat.Media3VoicePlayback
import com.nyx.nyxchat.ui.chat.VoicePlaybackFactory
import dagger.Binds
import dagger.Lazy
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import dagger.multibindings.IntoSet
import kotlinx.coroutines.CoroutineDispatcher
import javax.inject.Singleton

/**
 * Bindings of the transfer layer (`docs/protocols/attachments.md`, "On the device"): its ports, the platform scheduler,
 * the app's visibility that the outbox's replays wait on, the conditions automatic
 * downloads wait on, their settings and where those and the daily counts are kept, the receive
 * path's repository, the composer's voice-note recording, the playback port of the viewing
 * layer, and its part of the app lock.
 */
@Module
@InstallIn(SingletonComponent::class)
abstract class TransferModule {
    @Binds
    abstract fun bindAttachmentTransferRepository(manager: TransferManager): AttachmentTransferRepository

    @Binds
    abstract fun bindOutgoingTransfers(manager: TransferManager): OutgoingTransfers

    @Binds
    abstract fun bindAttachmentPlaybackRepository(repository: AttachmentPlaybackRepositoryImpl): AttachmentPlaybackRepository

    @Binds
    abstract fun bindVoicePlaybackFactory(factory: Media3VoicePlayback): VoicePlaybackFactory

    @Binds
    abstract fun bindOutgoingAttachmentRepository(repository: OutgoingAttachmentRepositoryImpl): OutgoingAttachmentRepository

    @Binds
    abstract fun bindForwardAttachmentRepository(repository: ForwardAttachmentRepositoryImpl): ForwardAttachmentRepository

    @Binds
    abstract fun bindOutgoingAttachments(attachments: RoomOutgoingAttachments): OutgoingAttachments

    @Binds
    abstract fun bindAttachmentDispatch(repository: MessageRepositoryImpl): AttachmentDispatch

    @Binds
    abstract fun bindTransferScheduler(scheduler: PlatformTransferScheduler): TransferScheduler

    @Binds
    abstract fun bindAppVisibility(starts: AppForegroundStarts): AppVisibility

    @Binds
    abstract fun bindExportSweeper(directory: ExportDirectory): ExportSweeper

    /** Provider URIs, the in-app camera's in-memory frames and its recordings, behind one port. */
    @Binds
    abstract fun bindAttachmentSources(sources: CapturedFrameSources): AttachmentSources

    @Binds
    abstract fun bindCapturedPhotoRepository(frames: CapturedFrames): CapturedPhotoRepository

    /** The app lock drops every kept camera frame, as it drops the voice-draft keys. */
    @Binds
    @IntoSet
    abstract fun bindCapturedFramesLockCleanup(frames: CapturedFrames): AppLockCleanup

    @Binds
    abstract fun bindImageCodec(reencoder: ImageReencoder): ImageCodec

    @Binds
    abstract fun bindThumbnailMaker(thumbnailer: Thumbnailer): ThumbnailMaker

    @Binds
    abstract fun bindPhotoEditRepository(photos: PhotoEditRepositoryImpl): PhotoEditRepository

    /** The app lock closes the media editor and drops its edits. */
    @Binds
    @IntoSet
    abstract fun bindPhotoEditLockCleanup(photos: PhotoEditRepositoryImpl): AppLockCleanup

    @Binds
    abstract fun bindCameraVideoRepository(videos: CameraVideos): CameraVideoRepository

    /** The app lock deletes every raw camera recording, as `tmp/` is emptied beside it. */
    @Binds
    @IntoSet
    abstract fun bindCameraVideosLockCleanup(videos: CameraVideos): AppLockCleanup

    @Binds
    abstract fun bindPickedSourceRepository(inspector: PickedSourceInspector): PickedSourceRepository

    @Binds
    abstract fun bindVoiceRecordingRepository(repository: VoiceRecordingRepositoryImpl): VoiceRecordingRepository

    @Binds
    abstract fun bindVideoTranscoder(transcoder: TransformerVideoTranscoder): VideoTranscoder

    @Binds
    abstract fun bindBlobGrants(control: BlobControl): BlobGrants

    @Binds
    abstract fun bindBlobUploads(transfers: RoutedBlobTransfers): BlobUploads

    @Binds
    abstract fun bindBlobDownloads(transfers: RoutedBlobTransfers): BlobDownloads

    /** Which chats are on a mailbox: they take the whistle lane's queue and blob lane. */
    @Binds
    abstract fun bindMailboxChats(chats: RoomMailboxChats): MailboxChats

    @Binds
    abstract fun bindLinkedAccount(account: RoomLinkedAccount): LinkedAccount

    /** The blob lane of the whistle threads and the mailbox chats: grants on the account's own link, bytes through Tor. */
    @Binds
    abstract fun bindWhistleBlobLanes(lanes: TorWhistleBlobLanes): WhistleBlobLanes

    /** The foreground-only transfers of the whistle threads, beside the platform jobs of the main account. */
    @Binds
    abstract fun bindWhistleTransferDriver(transfers: WhistleTransfers): WhistleTransferDriver

    @Binds
    abstract fun bindDownloadConditions(conditions: PlatformDownloadConditions): DownloadConditions

    @Binds
    abstract fun bindAutoDownloadSettingsRepository(repository: AutoDownloadSettingsRepositoryImpl): AutoDownloadSettingsRepository

    @Binds
    abstract fun bindPlaybackSpeedRepository(repository: PlaybackSpeedRepositoryImpl): PlaybackSpeedRepository

    @Binds
    abstract fun bindMediaQualityRepository(repository: MediaQualityRepositoryImpl): MediaQualityRepository

    @Binds
    abstract fun bindDefaultChatTimerRepository(repository: DefaultChatTimerRepositoryImpl): DefaultChatTimerRepository

    @Binds
    abstract fun bindLinkPreviewSettingRepository(repository: LinkPreviewSettingRepositoryImpl): LinkPreviewSettingRepository

    @Binds
    abstract fun bindLinkPreviewSource(source: RoutedLinkPreviewSource): LinkPreviewSource

    @Binds
    abstract fun bindAutoDownloadPreferences(preferences: UserAutoDownloadPreferences): AutoDownloadPreferences

    @Binds
    abstract fun bindIncomingAttachmentRepository(repository: IncomingAttachmentRepositoryImpl): IncomingAttachmentRepository

    @Binds
    @IntoSet
    abstract fun bindTransferLockCleanup(cleanup: TransferLockCleanup): AppLockCleanup

    companion object {
        /** The runner of the whistle lane: the main runner's own code over the queue of [TransferLane.WHISTLE]. */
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

        @Provides
        @Singleton
        fun provideVoiceRecorder(
            @ApplicationContext context: Context,
            files: AttachmentFileStore,
            @IoDispatcher ioDispatcher: CoroutineDispatcher,
        ): VoiceRecorder = VoiceRecorder(
            openSource = { AudioRecordVoiceSource.open(context) },
            newEncoder = { MediaCodecVoiceEncoder() },
            newTmpFile = files::newTmpFile,
            newWriter = ::VoiceMp4Writer,
            dispatcher = ioDispatcher,
        )
    }
}
