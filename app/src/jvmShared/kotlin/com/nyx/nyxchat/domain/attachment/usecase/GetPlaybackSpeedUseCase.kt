package com.nyx.nyxchat.domain.attachment.usecase

import com.nyx.nyxchat.domain.NoParamsSyncUseCase
import com.nyx.nyxchat.domain.attachment.repository.PlaybackSpeedRepository
import javax.inject.Inject
import javax.inject.Singleton

/** Reads the speed the user left voice notes at, or null if they never changed it (`docs/protocols/attachments.md`, "On the device"). */
@Singleton
class GetPlaybackSpeedUseCase @Inject constructor(
    private val repository: PlaybackSpeedRepository,
) : NoParamsSyncUseCase<Float?> {
    override operator fun invoke(): Float? = repository.speed()
}
