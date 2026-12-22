package com.nyx.nyxchat.domain.keyboard.usecase

import com.nyx.nyxchat.domain.SyncUseCase
import com.nyx.nyxchat.domain.keyboard.IncognitoKeyboardSettingRepository
import javax.inject.Inject
import javax.inject.Singleton

/** Turns the incognito keyboard of ordinary chats on or off. */
@Singleton
class SetIncognitoKeyboardEnabledUseCase @Inject constructor(
    private val repository: IncognitoKeyboardSettingRepository,
) : SyncUseCase<Boolean, Unit> {
    override operator fun invoke(params: Boolean) = repository.setEnabled(params)
}
