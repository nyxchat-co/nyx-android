package com.nyx.nyxchat.domain.group.usecase

import com.nyx.nyxchat.domain.control.usecase.FlushControlOutboxUseCase
import com.nyx.nyxchat.domain.repository.FlushCause
import com.nyx.nyxchat.domain.repository.GroupRepository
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
 *
 * The group's admin may name a [successor], the group DID of the member who takes over
 * (`docs/protocols/groups.md`, "Handing the group over").
 */
class LeaveGroupUseCase @Inject constructor(
    private val groupRepository: GroupRepository,
    private val flushControlOutbox: FlushControlOutboxUseCase,
) {
    suspend operator fun invoke(groupId: String, successor: String? = null): Result<Unit> {
        if (groupId.isBlank()) {
            return Result.failure(IllegalArgumentException("Group ID cannot be empty"))
        }
        // What the person did here and is still queued goes first, on the group's own link: the leave drops it
        withTimeoutOrNull(FLUSH_TIMEOUT_MS) { flushControlOutbox(FlushCause.Chat(groupId)) }
        return groupRepository.leaveGroup(groupId, successor = successor).map { }
    }

    private companion object {
        /** How long the leave waits for the control outbox to go out. */
        const val FLUSH_TIMEOUT_MS = 5_000L
    }
}
