package com.nyx.nyxchat.domain.push.usecase

import com.nyx.nyxchat.domain.push.model.DistributorConsentRequest
import com.nyx.nyxchat.domain.push.repository.DistributorConsentRepository
import kotlinx.coroutines.flow.StateFlow
import javax.inject.Inject

/** The UnifiedPush app the person has not yet answered for, now and on every change. */
class ObserveDistributorConsentUseCase @Inject constructor(private val repository: DistributorConsentRepository) {
    operator fun invoke(): StateFlow<DistributorConsentRequest?> = repository.request
}

/** The person allows [packageName] to wake this phone; it is stored with its signing certificate and selected. */
class ApproveDistributorUseCase @Inject constructor(private val repository: DistributorConsentRepository) {
    suspend operator fun invoke(packageName: String) = repository.approve(packageName)
}

/** The person turns [packageName] down; the privacy level's normal rule applies. */
class DeclineDistributorUseCase @Inject constructor(private val repository: DistributorConsentRepository) {
    suspend operator fun invoke(packageName: String) = repository.decline(packageName)
}
