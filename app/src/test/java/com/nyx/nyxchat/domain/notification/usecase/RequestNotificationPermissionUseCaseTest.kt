package com.nyx.nyxchat.domain.notification.usecase

import com.nyx.nyxchat.domain.notification.NotificationPermissionPrompter
import com.nyx.nyxchat.domain.notification.model.NotificationAccess
import com.nyx.nyxchat.domain.notification.repository.NotificationAccessRepository
import com.nyx.nyxchat.domain.notification.usecase.RequestNotificationPermissionUseCase.Params
import com.nyx.nyxchat.domain.notification.usecase.RequestNotificationPermissionUseCase.Result
import com.nyx.nyxchat.domain.notification.usecase.RequestNotificationPermissionUseCase.Trigger
import com.nyx.nyxchat.domain.push.FakeBackgroundDeliverySettingRepository
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pins the one POST_NOTIFICATIONS flow (`docs/protocols/push.md`, "Registration"): the system dialog is
 * requested once per install, the first time Home shows while background delivery is on, and otherwise
 * at the first transfer or the first call. On API levels without the runtime permission, or once it
 * is granted, nothing is requested and nothing is recorded.
 */
class RequestNotificationPermissionUseCaseTest {

    private val access = FakeNotificationAccessRepository()
    private val setting = FakeBackgroundDeliverySettingRepository()
    private val prompter = RecordingPrompter()
    private val useCase = RequestNotificationPermissionUseCase(access, setting, prompter)

    @Test
    fun `should ask when Home shows while background delivery is on`() = runTest {
        // When
        val result = useCase(Params(Trigger.HOME))

        // Then
        assertEquals(Result.Requested, result)
        assertEquals(1, prompter.requests)
        assertTrue(access.requested)
    }

    @Test
    fun `should ask only once`() = runTest {
        // Given
        useCase(Params(Trigger.HOME))

        // When - the next PIN, the first transfer and the first call
        val results = listOf(Trigger.HOME, Trigger.FIRST_TRANSFER, Trigger.FIRST_CALL).map { useCase(Params(it)) }

        // Then
        assertEquals(listOf(Result.AlreadyRequested, Result.AlreadyRequested, Result.AlreadyRequested), results)
        assertEquals(1, prompter.requests)
    }

    @Test
    fun `should not ask at Home while background delivery is off`() = runTest {
        // Given
        setting.on = false

        // When
        val result = useCase(Params(Trigger.HOME))

        // Then - nothing is recorded, so the first transfer or call still asks
        assertEquals(Result.BackgroundDeliveryOff, result)
        assertEquals(0, prompter.requests)
        assertFalse(access.requested)
    }

    @Test
    fun `should ask at the first transfer when Home did not`() = runTest {
        // Given
        setting.on = false
        useCase(Params(Trigger.HOME))

        // When
        val result = useCase(Params(Trigger.FIRST_TRANSFER))

        // Then
        assertEquals(Result.Requested, result)
        assertEquals(1, prompter.requests)
    }

    @Test
    fun `should ask at the first call when Home did not`() = runTest {
        // Given
        setting.on = false
        useCase(Params(Trigger.HOME))

        // When
        val result = useCase(Params(Trigger.FIRST_CALL))

        // Then
        assertEquals(Result.Requested, result)
        assertEquals(1, prompter.requests)
    }

    @Test
    fun `should not ask where the permission needs no request`() = runTest {
        // Given - below API 33, or the user already allowed notifications
        access.requestNeeded = false

        // When
        val results = Trigger.entries.map { useCase(Params(it)) }

        // Then - and records nothing, so an OS update to API 33 still gets its request
        assertEquals(List(Trigger.entries.size) { Result.NotNeeded }, results)
        assertEquals(0, prompter.requests)
        assertFalse(access.requested)
    }

    @Test
    fun `should record the request before it shows the dialog`() = runTest {
        // Given
        prompter.onRequest = { assertTrue("the dialog came before the record", access.requested) }

        // When
        useCase(Params(Trigger.HOME))

        // Then
        assertEquals(1, prompter.requests)
    }

    private class FakeNotificationAccessRepository : NotificationAccessRepository {
        var requestNeeded = true
        var requested = false

        override suspend fun isPermissionRequestNeeded() = requestNeeded

        override suspend fun wasPermissionRequested() = requested

        override suspend fun markPermissionRequested() {
            requested = true
        }

        override suspend fun getAccess() = NotificationAccess(notificationsEnabled = true, fullScreenIntentBlocked = false)
    }

    private class RecordingPrompter : NotificationPermissionPrompter {
        var requests = 0
        var onRequest: () -> Unit = {}

        override val grants: Flow<Unit> = emptyFlow()

        override fun requestNotificationPermission() {
            onRequest()
            requests++
        }
    }
}
