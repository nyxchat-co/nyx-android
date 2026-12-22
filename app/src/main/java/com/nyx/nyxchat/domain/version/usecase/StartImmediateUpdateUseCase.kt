package com.nyx.nyxchat.domain.version.usecase

import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.IntentSenderRequest
import com.nyx.nyxchat.domain.version.repository.InAppUpdateRepository
import javax.inject.Inject

/**
 * Use case for starting Play's immediate update of this app ([InAppUpdateRepository]).
 */
class StartImmediateUpdateUseCase @Inject constructor(
    private val inAppUpdateRepository: InAppUpdateRepository,
) {
    /** True when Play took the flow; false when it offers none, and the store link is the way. */
    suspend operator fun invoke(launcher: ActivityResultLauncher<IntentSenderRequest>): Boolean = inAppUpdateRepository.startImmediateUpdate(launcher)
}
