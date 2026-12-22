package com.nyx.nyxchat.domain.whistle.usecase

import com.nyx.nyxchat.domain.model.Result
import com.nyx.nyxchat.domain.whistle.model.OrgDirectory
import com.nyx.nyxchat.domain.whistle.repository.OrgDirectoryRepository
import javax.inject.Inject

/** Revalidates the organisation directory; [force] bypasses the 15-minute throttle. */
class RefreshOrgDirectoryUseCase @Inject constructor(
    private val orgDirectoryRepository: OrgDirectoryRepository,
) {
    suspend operator fun invoke(force: Boolean = false): Result<OrgDirectory> = orgDirectoryRepository.refresh(force)
}
