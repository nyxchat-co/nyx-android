package com.nyx.nyxchat.domain.notification.usecase

import com.nyx.nyxchat.domain.NoParamsUseCase
import com.nyx.nyxchat.domain.notification.model.NotificationAccess
import com.nyx.nyxchat.domain.notification.repository.NotificationAccessRepository
import javax.inject.Inject

/**
 * What Android lets the app show, for Settings: whether notifications are allowed, and whether a
 * ring could take the full screen. Settings reads it again each time it is resumed, because the
 * user changes both in Android's own settings.
 */
class GetNotificationAccessUseCase
@Inject
constructor(
    private val repository: NotificationAccessRepository,
) : NoParamsUseCase<NotificationAccess> {
    override suspend fun invoke(): NotificationAccess = repository.getAccess()
}
