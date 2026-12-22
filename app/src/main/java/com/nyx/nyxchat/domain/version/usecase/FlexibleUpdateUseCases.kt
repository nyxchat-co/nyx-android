package com.nyx.nyxchat.domain.version.usecase

import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.IntentSenderRequest
import com.nyx.nyxchat.domain.version.model.FlexibleUpdate
import com.nyx.nyxchat.domain.version.model.SoftUpdate
import com.nyx.nyxchat.domain.version.model.UpdateChannel
import com.nyx.nyxchat.domain.version.repository.FlexibleUpdateDismissals
import com.nyx.nyxchat.domain.version.repository.FlexibleUpdateRepository
import com.nyx.nyxchat.domain.version.repository.UpdateChannelProvider
import kotlinx.coroutines.flow.StateFlow
import javax.inject.Inject

/** What Play last said about a newer build ([FlexibleUpdateRepository.flexibleUpdate]). */
class ObserveFlexibleUpdateUseCase @Inject constructor(
    private val repository: FlexibleUpdateRepository,
) {
    operator fun invoke(): StateFlow<FlexibleUpdate> = repository.flexibleUpdate
}

/** Sets the banner's state from what the mediator announced, asking Play where it may be ([FlexibleUpdateRepository.checkFlexibleUpdate]). */
class CheckFlexibleUpdateUseCase @Inject constructor(
    private val repository: FlexibleUpdateRepository,
) {
    suspend operator fun invoke(soft: SoftUpdate?) = repository.checkFlexibleUpdate(soft)
}

/** Starts Play's flexible flow ([FlexibleUpdateRepository.startFlexibleUpdate]). */
class StartFlexibleUpdateUseCase @Inject constructor(
    private val repository: FlexibleUpdateRepository,
) {
    suspend operator fun invoke(launcher: ActivityResultLauncher<IntentSenderRequest>): Boolean = repository.startFlexibleUpdate(launcher)
}

/** Installs the downloaded update ([FlexibleUpdateRepository.completeUpdate]). */
class CompleteFlexibleUpdateUseCase @Inject constructor(
    private val repository: FlexibleUpdateRepository,
) {
    suspend operator fun invoke() = repository.completeUpdate()
}

/** The newest version code whose banner was dismissed; 0 while none was. */
class GetDismissedUpdateVersionUseCase @Inject constructor(
    private val dismissals: FlexibleUpdateDismissals,
) {
    operator fun invoke(): Int = dismissals.dismissedVersionCode()
}

/** Remembers that the banner of [versionCode] was dismissed. */
class DismissUpdateVersionUseCase @Inject constructor(
    private val dismissals: FlexibleUpdateDismissals,
) {
    operator fun invoke(versionCode: Int) = dismissals.dismiss(versionCode)
}

/** The channel this install came from ([UpdateChannelProvider.channel]). */
class GetUpdateChannelUseCase @Inject constructor(
    private val provider: UpdateChannelProvider,
) {
    operator fun invoke(): UpdateChannel = provider.channel()
}
