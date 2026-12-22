package com.nyx.nyxchat.domain.linkpreview.usecase

import com.nyx.nyxchat.domain.SyncUseCase
import com.nyx.nyxchat.domain.linkpreview.LinkPreviewSettingRepository
import javax.inject.Inject
import javax.inject.Singleton

/** Turns link previews of the links the user sends on or off. */
@Singleton
class SetLinkPreviewEnabledUseCase @Inject constructor(
    private val repository: LinkPreviewSettingRepository,
) : SyncUseCase<Boolean, Unit> {
    override operator fun invoke(params: Boolean) = repository.setEnabled(params)
}
