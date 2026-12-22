package com.nyx.nyxchat.domain.attachment.usecase

import com.nyx.nyxchat.domain.SyncUseCase
import com.nyx.nyxchat.domain.attachment.repository.PlaybackSpeedRepository
import javax.inject.Inject
import javax.inject.Singleton

/** Remembers the speed the user picked for voice notes, for every note after it (`docs/protocols/attachments.md`, "On the device"). */
@Singleton
class SetPlaybackSpeedUseCase @Inject constructor(
    private val repository: PlaybackSpeedRepository,
) : SyncUseCase<Float, Unit> {
    override operator fun invoke(params: Float) = repository.setSpeed(params)
}
