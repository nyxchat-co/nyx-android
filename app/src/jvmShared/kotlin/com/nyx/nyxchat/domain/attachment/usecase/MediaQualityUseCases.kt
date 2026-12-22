package com.nyx.nyxchat.domain.attachment.usecase

import com.nyx.nyxchat.domain.NoParamsSyncUseCase
import com.nyx.nyxchat.domain.SyncUseCase
import com.nyx.nyxchat.domain.attachment.model.MediaQuality
import com.nyx.nyxchat.domain.attachment.repository.MediaQualityRepository
import javax.inject.Inject
import javax.inject.Singleton

/** The media quality Settings shows: what photos and videos are encoded at from now on. */
@Singleton
class GetMediaQualityUseCase @Inject constructor(
    private val repository: MediaQualityRepository,
) : NoParamsSyncUseCase<MediaQuality> {
    override operator fun invoke(): MediaQuality = repository.quality()
}

/** Chooses the media quality of the photos and videos prepared from now on. */
@Singleton
class SetMediaQualityUseCase @Inject constructor(
    private val repository: MediaQualityRepository,
) : SyncUseCase<MediaQuality, Unit> {
    override operator fun invoke(params: MediaQuality) = repository.setQuality(params)
}
