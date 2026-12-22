package com.nyx.nyxchat.desktop.di

import com.nyx.nyxchat.data.attachments.DesktopPickedSources
import com.nyx.nyxchat.data.attachments.export.DesktopAttachmentExport
import com.nyx.nyxchat.data.attachments.media.AvatarMaker
import com.nyx.nyxchat.data.attachments.media.ImageCodec
import com.nyx.nyxchat.data.attachments.media.SkiaAvatarMaker
import com.nyx.nyxchat.data.attachments.media.SkiaImageCodec
import com.nyx.nyxchat.data.attachments.media.ThumbnailMaker
import com.nyx.nyxchat.data.attachments.media.VoiceRecordingRepositoryImpl
import com.nyx.nyxchat.data.qr.DesktopQrImageDecoder
import com.nyx.nyxchat.data.qr.QrCodeGenerator
import com.nyx.nyxchat.data.repository.OutgoingAttachmentRepositoryImpl
import com.nyx.nyxchat.desktop.files.StagedPhotos
import com.nyx.nyxchat.desktop.media.DesktopVoicePlayback
import com.nyx.nyxchat.desktop.ports.NoCameraVideos
import com.nyx.nyxchat.desktop.ports.NoLinkPreviews
import com.nyx.nyxchat.desktop.shell.DesktopReminderAlarm
import com.nyx.nyxchat.desktop.shell.DesktopReminderNotifier
import com.nyx.nyxchat.desktop.shell.DesktopScheduledSendAlarm
import com.nyx.nyxchat.desktop.storage.DesktopReminderIndex
import com.nyx.nyxchat.domain.attachment.repository.AttachmentExportRepository
import com.nyx.nyxchat.domain.attachment.repository.CameraVideoRepository
import com.nyx.nyxchat.domain.attachment.repository.CapturedPhotoRepository
import com.nyx.nyxchat.domain.attachment.repository.OutgoingAttachmentRepository
import com.nyx.nyxchat.domain.attachment.repository.PickedSourceRepository
import com.nyx.nyxchat.domain.attachment.repository.VoiceRecordingRepository
import com.nyx.nyxchat.domain.linkpreview.LinkPreviewSource
import com.nyx.nyxchat.domain.message.schedule.ScheduledSendAlarm
import com.nyx.nyxchat.domain.qr.QrCodeRenderer
import com.nyx.nyxchat.domain.qr.QrImageDecoder
import com.nyx.nyxchat.domain.reminder.ReminderAlarm
import com.nyx.nyxchat.domain.reminder.ReminderIndex
import com.nyx.nyxchat.domain.reminder.ReminderNotifier
import com.nyx.nyxchat.ui.chat.VoicePlaybackFactory
import dagger.Binds
import dagger.Module

@Module
interface MediaModule {
    @Binds fun imageCodec(impl: SkiaImageCodec): ImageCodec

    @Binds fun thumbnailMaker(impl: SkiaImageCodec): ThumbnailMaker

    @Binds fun qrCodeRenderer(impl: QrCodeGenerator): QrCodeRenderer

    @Binds fun qrImageDecoder(impl: DesktopQrImageDecoder): QrImageDecoder

    @Binds fun avatarMaker(impl: SkiaAvatarMaker): AvatarMaker

    @Binds fun attachmentExport(impl: DesktopAttachmentExport): AttachmentExportRepository

    @Binds fun voicePlayback(impl: DesktopVoicePlayback): VoicePlaybackFactory

    @Binds fun voiceRecording(impl: VoiceRecordingRepositoryImpl): VoiceRecordingRepository

    @Binds fun outgoingAttachments(impl: OutgoingAttachmentRepositoryImpl): OutgoingAttachmentRepository

    @Binds fun pickedSources(impl: DesktopPickedSources): PickedSourceRepository

    @Binds fun capturedPhotos(impl: StagedPhotos): CapturedPhotoRepository

    @Binds fun cameraVideos(impl: NoCameraVideos): CameraVideoRepository

    @Binds fun linkPreviews(impl: NoLinkPreviews): LinkPreviewSource

    @Binds fun scheduledSendAlarm(impl: DesktopScheduledSendAlarm): ScheduledSendAlarm

    @Binds fun reminderAlarm(impl: DesktopReminderAlarm): ReminderAlarm

    @Binds fun reminderIndex(impl: DesktopReminderIndex): ReminderIndex

    @Binds fun reminderNotifier(impl: DesktopReminderNotifier): ReminderNotifier
}
