package com.nyx.nyxchat.domain.linkpreview.usecase

import com.nyx.nyxchat.domain.NoParamsSyncUseCase
import com.nyx.nyxchat.domain.linkpreview.LinkPreviewSettingRepository
import javax.inject.Inject
import javax.inject.Singleton

/** Whether this phone builds link previews of the links the user sends; off until they turn it on. */
@Singleton
class GetLinkPreviewEnabledUseCase @Inject constructor(
    private val repository: LinkPreviewSettingRepository,
) : NoParamsSyncUseCase<Boolean> {
    override operator fun invoke(): Boolean = repository.isEnabled()
}
