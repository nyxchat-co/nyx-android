package com.nyx.nyxchat.domain.group.usecase

import com.nyx.nyxchat.domain.control.usecase.FlushControlOutboxUseCase
import com.nyx.nyxchat.domain.repository.GroupRepository
import com.nyx.nyxchat.domain.sync.SentSync
import kotlinx.coroutines.withTimeoutOrNull
import javax.inject.Inject

/**
 * Leaves a group (`docs/protocols/groups.md`, "Leaving and removal"): the conversation becomes CLOSED and keeps its history,
 * and every other member is told through the leave outbox.
 *
 * Success means the leave is recorded on this device. The `group-leave` frames that did not go
 * out at once are replayed by [RetryPendingGroupFramesUseCase] on the next authenticated
 * connection, so the caller has nothing to wait for.
 *
 * The leave closes the conversation, and a closed conversation owes its members no control frame,
 * so the deletes for everyone still queued for the group's members are sent first, for up to
 * [FLUSH_TIMEOUT_MS]; what has not gone by then is dropped with the leave.
 */
class LeaveGroupUseCase @Inject constructor(
    private val groupRepository: GroupRepository,
    private val flushControlOutbox: FlushControlOutboxUseCase,
    private val sync: dagger.Lazy<SentSync> = dagger.Lazy { SentSync.None },
) {
    suspend operator fun invoke(groupId: String): Result<Unit> {
        if (groupId.isBlank()) {
            return Result.failure(IllegalArgumentException("Group ID cannot be empty"))
        }
        withTimeoutOrNull(FLUSH_TIMEOUT_MS) { flushControlOutbox() }
        return groupRepository.leaveGroup(groupId).onSuccess { sync.get().groupLeft(groupId, erase = false) }.map { }
    }

    private companion object {
        /** How long the leave waits for the control outbox to go out. */
        const val FLUSH_TIMEOUT_MS = 5_000L
    }
}
