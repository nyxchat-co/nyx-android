package com.nyx.nyxchat.domain.notification.usecase

import com.nyx.nyxchat.domain.UseCase
import com.nyx.nyxchat.domain.notification.NotificationPermissionPrompter
import com.nyx.nyxchat.domain.notification.repository.NotificationAccessRepository
import com.nyx.nyxchat.domain.push.repository.BackgroundDeliverySettingRepository
import javax.inject.Inject

/**
 * The one POST_NOTIFICATIONS flow shared by `docs/protocols/push.md`, `docs/protocols/attachments.md` and
 * `docs/protocols/calls.md` (`docs/protocols/push.md`, "Registration").
 *
 * The system dialog is requested once per install: the first time Home shows while background delivery
 * is on, and otherwise at the first transfer, call or reminder, which call this with their own
 * [Trigger]. Where the permission needs no request (below API 33, or already granted) nothing is
 * shown and nothing is recorded, so an OS update to API 33 still gets its request. The request is
 * recorded before the dialog is raised, so a process death in between never asks twice.
 */
class RequestNotificationPermissionUseCase
@Inject
constructor(
    private val accessRepository: NotificationAccessRepository,
    private val backgroundDeliverySetting: BackgroundDeliverySettingRepository,
    private val prompter: NotificationPermissionPrompter,
) : UseCase<RequestNotificationPermissionUseCase.Params, RequestNotificationPermissionUseCase.Result> {
    enum class Trigger {
        /** Home shows, with setup and the subscription offer behind the person; the first time asks. */
        HOME,

        /** The first attachment transfer (`docs/protocols/attachments.md` A7a). */
        FIRST_TRANSFER,

        /** The first call (`docs/protocols/calls.md`, "On the device"). */
        FIRST_CALL,

        /** The first reminder set on a note. */
        FIRST_REMINDER,
    }

    data class Params(
        val trigger: Trigger,
    )

    sealed class Result {
        /** The dialog was raised. */
        data object Requested : Result()

        /** This install asked before; the system remembers the answer. */
        data object AlreadyRequested : Result()

        /** Below API 33, or the user already allows notifications. */
        data object NotNeeded : Result()

        /** Home with background delivery off; the first transfer or call asks instead. */
        data object BackgroundDeliveryOff : Result()
    }

    override suspend fun invoke(params: Params): Result {
        if (accessRepository.wasPermissionRequested()) return Result.AlreadyRequested
        if (!accessRepository.isPermissionRequestNeeded()) return Result.NotNeeded
        if (params.trigger == Trigger.HOME && !backgroundDeliverySetting.isOn()) return Result.BackgroundDeliveryOff

        accessRepository.markPermissionRequested()
        prompter.requestNotificationPermission()
        return Result.Requested
    }
}
