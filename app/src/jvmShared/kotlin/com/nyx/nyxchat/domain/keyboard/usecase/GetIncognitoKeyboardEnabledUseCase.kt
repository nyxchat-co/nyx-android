package com.nyx.nyxchat.domain.keyboard.usecase

import com.nyx.nyxchat.domain.NoParamsSyncUseCase
import com.nyx.nyxchat.domain.keyboard.IncognitoKeyboardSettingRepository
import javax.inject.Inject
import javax.inject.Singleton

/** Whether an ordinary chat's composer asks the keyboard to be incognito; off until the user turns it on. */
@Singleton
class GetIncognitoKeyboardEnabledUseCase @Inject constructor(
    private val repository: IncognitoKeyboardSettingRepository,
) : NoParamsSyncUseCase<Boolean> {
    override operator fun invoke(): Boolean = repository.isEnabled()
}
