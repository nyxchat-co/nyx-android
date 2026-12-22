package com.nyx.nyxchat.domain.transfer.usecase

import com.nyx.nyxchat.domain.repository.AccountSupersededRepository
import kotlinx.coroutines.flow.StateFlow
import javax.inject.Inject

/** Whether the account moved to another phone, so this one is blocked until it is erased. */
class ObserveAccountSupersededUseCase @Inject constructor(
    private val repository: AccountSupersededRepository,
) {
    operator fun invoke(): StateFlow<Boolean> = repository.isSuperseded
}
