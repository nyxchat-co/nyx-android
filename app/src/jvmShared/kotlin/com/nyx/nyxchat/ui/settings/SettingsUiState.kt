package com.nyx.nyxchat.ui.settings

import androidx.compose.runtime.Immutable
import com.nyx.nyxchat.domain.attachment.model.MediaQuality
import com.nyx.nyxchat.domain.model.AvatarRef
import com.nyx.nyxchat.domain.model.DoubleTapChoice
import com.nyx.nyxchat.domain.model.Language
import com.nyx.nyxchat.domain.model.MessageTextSize
import com.nyx.nyxchat.domain.push.model.GooglePush
import com.nyx.nyxchat.domain.security.AppLockTimeout
import com.nyx.nyxchat.domain.security.PresenceInterval
import com.nyx.nyxchat.domain.security.usecase.GetBiometricAvailabilityUseCase
import com.nyx.nyxchat.domain.tor.model.PrivacyLevel

/**
 * Everything the Settings tab renders.
 *
 * A single data class rather than a sealed phase hierarchy: the four render paths
 * ([isLoading] / [loadFailed] / loaded / the never-reachable empty case) are cheap booleans,
 * and every section can fail or refresh independently without the others losing their content.
 */
@Immutable
data class SettingsUiState(
    // Screen phase
    val isLoading: Boolean = true,
    val loadFailed: Boolean = false,

    // Profile
    val displayName: String = "",
    val avatarUrl: String? = null,
    val isEditingDisplayName: Boolean = false,
    val displayNameDraft: String = "",
    val isSavingDisplayName: Boolean = false,
    val pictureDraft: PictureDraft? = null,
    val displayNameError: DisplayNameError? = null,
    // Our profile picture while we have one, and the one-time notice shown before the first is picked
    val ownPicture: AvatarRef? = null,
    val showPictureNotice: Boolean = false,

    // Security
    val biometricAvailability: GetBiometricAvailabilityUseCase.Result =
        GetBiometricAvailabilityUseCase.Result.UNSUPPORTED,
    val isBiometricEnabled: Boolean = false,
    val showBiometricEnrollmentPrompt: Boolean = false,
    val biometricError: Boolean = false,
    // Neither the biometric-enrolment intent nor the security-settings fallback resolved, so
    // the user was sent nowhere and needs telling rather than being left staring at the row.
    val enrollmentLaunchFailed: Boolean = false,
    val lockTimeout: AppLockTimeout = AppLockTimeout.DEFAULT,
    val showLockTimeoutModal: Boolean = false,
    val lockTimeoutError: Boolean = false,
    // Whether the phone has a secure lock screen. True until read, so the warning row does not flash.
    val hasSecureLockScreen: Boolean = true,
    // The presence check's interval while it is on, null while it is off
    val presenceInterval: PresenceInterval? = null,

    // Privacy (`docs/protocols/push.md`, "Registration")
    val privacyLevel: PrivacyLevel = PrivacyLevel.STANDARD,
    // Neither Google's push nor a push app works here, so nothing wakes the closed app (the Maximum level has its own way).
    val isClosedAppDeliveryMissing: Boolean = false,
    // The build without Google's push names only a push app as the way to wake the closed app.
    val googlePush: GooglePush = GooglePush.AVAILABLE,
    // True until read, so the "allow notifications" row does not flash while the screen loads.
    val notificationsEnabled: Boolean = true,
    // A ring could not take the full screen (API 34+), so the row that opens Android's setting shows.
    val showFullScreenIntentOffer: Boolean = false,
    val showLockScreenCallsOffer: Boolean = false,
    // The phone kept a ring off its lock screen: that row then names and opens its notification switches
    val ringHidden: Boolean = false,
    // ColorOS stops a swiped-away app unless its "Auto launch" switch is on, and no app can read that switch.
    val onColorOs: Boolean = false,
    // Neither Android settings screen opened, so the user was sent nowhere and needs telling.
    val systemSettingsLaunchFailed: Boolean = false,
    // Whether this phone loads the pages the user links to build their previews; off by default.
    // It governs sending only: a preview that arrives is shown either way.
    val isLinkPreviewEnabled: Boolean = false,
    // Whether an ordinary chat's composer asks the keyboard to keep what is typed out of its
    // learning and not to autocorrect it; off by default. A whistle composer always does.
    val isIncognitoKeyboardEnabled: Boolean = false,
    // Whether the app blocks screenshots and screen recording and hides itself in recent apps;
    // on by default.
    val isScreenSecurityEnabled: Boolean = true,

    // Chats: the level photos and videos are encoded at when they are sent (`docs/protocols/attachments.md`, "On the device").
    // Whistle threads always send Standard.
    val mediaQuality: MediaQuality = MediaQuality.DEFAULT,
    val showMediaQualityModal: Boolean = false,

    // Privacy: the lifetime new chats start with, in seconds; 0 for off
    val defaultChatTimerSecs: Int = 0,
    val showDefaultChatTimerSheet: Boolean = false,

    // Chats: what a double tap on a message bubble does
    val doubleTap: DoubleTapChoice = DoubleTapChoice.DEFAULT,
    val showDoubleTapModal: Boolean = false,

    // Chats: how large the text of the message bubbles and the composer is
    val messageTextSize: MessageTextSize = MessageTextSize.DEFAULT,
    val showMessageTextSizeModal: Boolean = false,

    // Language
    // A plain List rather than an immutable-collections type: kotlinx-collections-immutable
    // is not a dependency here, and LanguageSelectionModal / WelcomeViewModel already speak
    // List<Language>. The @Immutable on this holder is what keeps the strong-skipping check
    // happy - pass the list down inside this state object, never as its own hoisted param.
    val availableLanguages: List<Language> = emptyList(),
    val currentLanguage: Language? = null,
    val showLanguageModal: Boolean = false,
) {
    /**
     * The screen has content worth showing. Settings is never genuinely empty — a signed-in
     * user always has a profile, a PIN and a version — so the "empty" render path collapses
     * into [loadFailed]: the only way to reach Settings with nothing to show is a failed read.
     */
    val hasContent: Boolean get() = !isLoading && !loadFailed

    /** Biometrics has hardware worth surfacing a row for. */
    val showBiometricRow: Boolean
        get() = biometricAvailability != GetBiometricAvailabilityUseCase.Result.UNSUPPORTED

    /** A call can ring by push here, so the "Auto launch" row has something to protect. */
    val showAutoLaunchOffer: Boolean
        get() = onColorOs && !isClosedAppDeliveryMissing && privacyLevel != PrivacyLevel.MAXIMUM

    /** Any modal is on screen, which the host uses to drive the blur behind it. */
    val isAnyModalVisible: Boolean
        get() = isEditingDisplayName || showLanguageModal || showLockTimeoutModal || showMediaQualityModal || showDefaultChatTimerSheet || showDoubleTapModal || showMessageTextSizeModal || showBiometricEnrollmentPrompt || showPictureNotice
}

/**
 * Why a display-name edit was rejected.
 *
 * An enum rather than a message: the ViewModel holds no Context, so the Composable resolves
 * the localized string.
 */
enum class DisplayNameError {
    EMPTY,
    TOO_LONG,
    SAVE_FAILED,
}

/** What saving the profile does to our picture; null in the state leaves it as it is. */
sealed interface PictureDraft {
    data class Chosen(val uri: String) : PictureDraft

    data object Removed : PictureDraft
}
