package com.nyx.nyxchat.di

import com.nyx.nyxchat.data.attachments.AndroidDecryptedMedia
import com.nyx.nyxchat.data.attachments.DecryptedMedia
import com.nyx.nyxchat.data.attachments.media.AvatarMaker
import com.nyx.nyxchat.data.attachments.media.BitmapAvatarMaker
import com.nyx.nyxchat.data.control.NaviaControlWire
import com.nyx.nyxchat.data.local.preferences.UserPreferences
import com.nyx.nyxchat.data.local.preferences.UserPreferencesInterface
import com.nyx.nyxchat.data.localization.LocaleManager
import com.nyx.nyxchat.data.localization.LocaleManagerInterface
import com.nyx.nyxchat.data.qr.QrCodeGenerator
import com.nyx.nyxchat.data.repository.BiometricsRepositoryImpl
import com.nyx.nyxchat.data.repository.ContactRepositoryImpl
import com.nyx.nyxchat.data.repository.ContactVerificationRepositoryImpl
import com.nyx.nyxchat.data.repository.ControlOutboxRepositoryImpl
import com.nyx.nyxchat.data.repository.DeviceIntegrityRepositoryImpl
import com.nyx.nyxchat.data.repository.DoubleTapRepositoryImpl
import com.nyx.nyxchat.data.repository.GroupCatchUp
import com.nyx.nyxchat.data.repository.GroupRepositoryImpl
import com.nyx.nyxchat.data.repository.IncognitoKeyboardSettingRepositoryImpl
import com.nyx.nyxchat.data.repository.InviteRepositoryImpl
import com.nyx.nyxchat.data.repository.LanguageRepositoryImpl
import com.nyx.nyxchat.data.repository.MediatorEndpointRepositoryImpl
import com.nyx.nyxchat.data.repository.MessageControlRepositoryImpl
import com.nyx.nyxchat.data.repository.MessageDeletionRepositoryImpl
import com.nyx.nyxchat.data.repository.MessageLifetimeRepositoryImpl
import com.nyx.nyxchat.data.repository.MessagePinRepositoryImpl
import com.nyx.nyxchat.data.repository.MessageReactionRepositoryImpl
import com.nyx.nyxchat.data.repository.MessageRepositoryImpl
import com.nyx.nyxchat.data.repository.MessageTextSizeRepositoryImpl
import com.nyx.nyxchat.data.repository.NetworkConnectivityRepositoryImpl
import com.nyx.nyxchat.data.repository.OnboardingRepositoryImpl
import com.nyx.nyxchat.data.repository.ProfilePictureRepositoryImpl
import com.nyx.nyxchat.data.repository.QrScanRepositoryImpl
import com.nyx.nyxchat.data.repository.RecentContactsRepositoryImpl
import com.nyx.nyxchat.data.repository.ScreenSecurityRepositoryImpl
import com.nyx.nyxchat.data.repository.SecurityRepositoryImpl
import com.nyx.nyxchat.data.repository.ThemeModeRepositoryImpl
import com.nyx.nyxchat.data.repository.UserRepositoryImpl
import com.nyx.nyxchat.data.repository.WhistleAttachmentsRepositoryImpl
import com.nyx.nyxchat.data.repository.WhistleVoiceWarningRepositoryImpl
import com.nyx.nyxchat.domain.attachment.WhistleVoiceWarningRepository
import com.nyx.nyxchat.domain.attachment.repository.WhistleAttachmentsRepository
import com.nyx.nyxchat.domain.control.ControlWire
import com.nyx.nyxchat.domain.control.PeerFrameFollower
import com.nyx.nyxchat.domain.group.GroupCatchUpSchedule
import com.nyx.nyxchat.domain.invite.repository.InviteRepository
import com.nyx.nyxchat.domain.keyboard.IncognitoKeyboardSettingRepository
import com.nyx.nyxchat.domain.qr.QrCodeRenderer
import com.nyx.nyxchat.domain.repository.BiometricsRepository
import com.nyx.nyxchat.domain.repository.ContactRepository
import com.nyx.nyxchat.domain.repository.ContactVerificationRepository
import com.nyx.nyxchat.domain.repository.ControlOutboxRepository
import com.nyx.nyxchat.domain.repository.DoubleTapRepository
import com.nyx.nyxchat.domain.repository.GroupRepository
import com.nyx.nyxchat.domain.repository.LanguageRepository
import com.nyx.nyxchat.domain.repository.MediatorEndpointRepository
import com.nyx.nyxchat.domain.repository.MessageControlRepository
import com.nyx.nyxchat.domain.repository.MessageDeletionRepository
import com.nyx.nyxchat.domain.repository.MessageLifetimeRepository
import com.nyx.nyxchat.domain.repository.MessagePinRepository
import com.nyx.nyxchat.domain.repository.MessageReactionRepository
import com.nyx.nyxchat.domain.repository.MessageRepository
import com.nyx.nyxchat.domain.repository.MessageTextSizeRepository
import com.nyx.nyxchat.domain.repository.NetworkConnectivityRepository
import com.nyx.nyxchat.domain.repository.OnboardingRepository
import com.nyx.nyxchat.domain.repository.QrScanRepository
import com.nyx.nyxchat.domain.repository.RecentContactsRepository
import com.nyx.nyxchat.domain.repository.ScreenSecurityRepository
import com.nyx.nyxchat.domain.repository.SecurityRepository
import com.nyx.nyxchat.domain.repository.ThemeModeRepository
import com.nyx.nyxchat.domain.repository.UserRepository
import com.nyx.nyxchat.domain.security.repository.DeviceIntegrityRepository
import com.nyx.nyxchat.domain.user.ProfilePictureRepository
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

/**
 * Hilt module for repository bindings
 */
@Module
@InstallIn(SingletonComponent::class)
abstract class RepositoryModule {

    @Binds
    @Singleton
    abstract fun bindUserRepository(userRepositoryImpl: UserRepositoryImpl): UserRepository

    @Binds
    @Singleton
    abstract fun bindSecurityRepository(securityRepositoryImpl: SecurityRepositoryImpl): SecurityRepository

    @Binds
    @Singleton
    abstract fun bindDeviceIntegrityRepository(
        deviceIntegrityRepositoryImpl: DeviceIntegrityRepositoryImpl,
    ): DeviceIntegrityRepository

    @Binds
    @Singleton
    abstract fun bindOnboardingRepository(onboardingRepositoryImpl: OnboardingRepositoryImpl): OnboardingRepository

    @Binds
    @Singleton
    abstract fun bindBiometricsRepository(biometricsRepositoryImpl: BiometricsRepositoryImpl): BiometricsRepository

    @Binds
    @Singleton
    abstract fun bindLanguageRepository(languageRepositoryImpl: LanguageRepositoryImpl): LanguageRepository

    @Binds
    @Singleton
    abstract fun bindDoubleTapRepository(doubleTapRepositoryImpl: DoubleTapRepositoryImpl): DoubleTapRepository

    @Binds
    @Singleton
    abstract fun bindMessageTextSizeRepository(messageTextSizeRepositoryImpl: MessageTextSizeRepositoryImpl): MessageTextSizeRepository

    @Binds
    @Singleton
    abstract fun bindScreenSecurityRepository(screenSecurityRepositoryImpl: ScreenSecurityRepositoryImpl): ScreenSecurityRepository

    @Binds
    @Singleton
    abstract fun bindThemeModeRepository(themeModeRepositoryImpl: ThemeModeRepositoryImpl): ThemeModeRepository

    @Binds
    @Singleton
    abstract fun bindMessageRepository(messageRepositoryImpl: MessageRepositoryImpl): MessageRepository

    /**
     * Binds the receive side of the `chat-timer`, `reaction`, `pin` and `message-edit` frames.
     */
    @Binds
    @Singleton
    abstract fun bindMessageControlRepository(repository: MessageControlRepositoryImpl): MessageControlRepository

    /** Binds the control outbox: the chat timer, reactions, pins and edits owed to each recipient until the mediator ACKs them. */
    @Binds
    @Singleton
    abstract fun bindControlOutboxRepository(repository: ControlOutboxRepositoryImpl): ControlOutboxRepository

    @Binds
    abstract fun bindPeerFrameFollower(repository: ControlOutboxRepositoryImpl): PeerFrameFollower

    /** Binds our profile picture: made from a picked photo and shown from its table. */
    @Binds
    @Singleton
    abstract fun bindProfilePictureRepository(repository: ProfilePictureRepositoryImpl): ProfilePictureRepository

    /** Binds the reactions held on a chat's messages. */
    @Binds
    @Singleton
    abstract fun bindMessageReactionRepository(repository: MessageReactionRepositoryImpl): MessageReactionRepository

    /** Binds the pins held on a chat's messages. */
    @Binds
    @Singleton
    abstract fun bindMessagePinRepository(repository: MessagePinRepositoryImpl): MessagePinRepository

    /** Binds the lifetimes of messages: disappearing-messages expiry and view-once consumption. */
    @Binds
    @Singleton
    abstract fun bindMessageLifetimeRepository(repository: MessageLifetimeRepositoryImpl): MessageLifetimeRepository

    /** Binds deleting messages: what a `message-delete` frame does here, delete for me and delete for everyone. */
    @Binds
    @Singleton
    abstract fun bindMessageDeletionRepository(repository: MessageDeletionRepositoryImpl): MessageDeletionRepository

    /** Binds the path a control frame takes to the mediator: the ratchet pack and the confirmed send. */
    @Binds
    @Singleton
    abstract fun bindControlWire(wire: NaviaControlWire): ControlWire

    /**
     * Binds the receive side of the `contact-confirm` frame.
     */
    @Binds
    @Singleton
    abstract fun bindContactVerificationRepository(repository: ContactVerificationRepositoryImpl): ContactVerificationRepository

    @Binds
    @Singleton
    abstract fun bindRecentContactsRepository(recentContactsRepositoryImpl: RecentContactsRepositoryImpl): RecentContactsRepository

    @Binds
    @Singleton
    abstract fun bindNetworkConnectivityRepository(
        networkConnectivityRepositoryImpl: NetworkConnectivityRepositoryImpl,
    ): NetworkConnectivityRepository

    @Binds
    @Singleton
    abstract fun bindUserPreferences(userPreferences: UserPreferences): UserPreferencesInterface

    @Binds
    @Singleton
    abstract fun bindLocaleManager(localeManager: LocaleManager): LocaleManagerInterface

    @Binds
    @Singleton
    abstract fun bindContactRepository(contactRepositoryImpl: ContactRepositoryImpl): ContactRepository

    @Binds
    @Singleton
    abstract fun bindQrScanRepository(qrScanRepositoryImpl: QrScanRepositoryImpl): QrScanRepository

    @Binds
    @Singleton
    abstract fun bindInviteRepository(inviteRepositoryImpl: InviteRepositoryImpl): InviteRepository

    /** The mediator's https origin, the service endpoint written into pairwise and group DIDs. */
    @Binds
    @Singleton
    abstract fun bindMediatorEndpointRepository(impl: MediatorEndpointRepositoryImpl): MediatorEndpointRepository

    @Binds
    @Singleton
    abstract fun bindGroupRepository(groupRepositoryImpl: GroupRepositoryImpl): GroupRepository

    @Binds
    abstract fun bindGroupCatchUpSchedule(impl: GroupCatchUp): GroupCatchUpSchedule

    @Binds
    abstract fun bindPendingGroupFrames(pendingGroupFrames: com.nyx.nyxchat.data.repository.PendingGroupFrames): com.nyx.nyxchat.domain.group.PendingGroupFrameBuffer

    @Binds
    @Singleton
    abstract fun bindQrCodeRenderer(qrCodeGenerator: QrCodeGenerator): QrCodeRenderer

    @Binds
    @Singleton
    abstract fun bindWhistleAttachmentsRepository(whistleAttachmentsRepositoryImpl: WhistleAttachmentsRepositoryImpl): WhistleAttachmentsRepository

    @Binds
    @Singleton
    abstract fun bindIncognitoKeyboardSettingRepository(repository: IncognitoKeyboardSettingRepositoryImpl): IncognitoKeyboardSettingRepository

    @Binds
    @Singleton
    abstract fun bindWhistleVoiceWarningRepository(repository: WhistleVoiceWarningRepositoryImpl): WhistleVoiceWarningRepository

    @Binds
    abstract fun bindDecryptedMedia(impl: AndroidDecryptedMedia): DecryptedMedia

    @Binds
    abstract fun bindAvatarMaker(impl: BitmapAvatarMaker): AvatarMaker
}
