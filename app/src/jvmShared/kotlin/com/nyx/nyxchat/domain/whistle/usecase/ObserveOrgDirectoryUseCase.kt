package com.nyx.nyxchat.domain.whistle.usecase

import com.nyx.nyxchat.domain.whistle.model.OrgDirectory
import com.nyx.nyxchat.domain.whistle.repository.OrgDirectoryRepository
import kotlinx.coroutines.flow.Flow
import javax.inject.Inject

/** Streams the last verified organisation directory (null until first load). */
class ObserveOrgDirectoryUseCase @Inject constructor(
    private val orgDirectoryRepository: OrgDirectoryRepository,
) {
    operator fun invoke(): Flow<OrgDirectory?> = orgDirectoryRepository.observeDirectory()
}
