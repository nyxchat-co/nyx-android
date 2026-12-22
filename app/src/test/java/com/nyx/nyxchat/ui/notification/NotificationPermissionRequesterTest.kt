package com.nyx.nyxchat.ui.notification

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Pins what the permission launcher's answer does (`docs/protocols/push.md`, "Registration"): each grant
 * reaches [NotificationPermissionRequester.grants], which `WebSocketInitializer` turns into another
 * pass of the push registration, and a denial reaches nothing.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class NotificationPermissionRequesterTest {

    @Test
    fun `should hand on each grant and no denial`() = runTest {
        // Given
        val requester = NotificationPermissionRequester()
        val grants = mutableListOf<Unit>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { requester.grants.toList(grants) }

        // When
        requester.onResult(false)
        requester.onResult(true)
        requester.onResult(false)
        requester.onResult(true)

        // Then
        assertEquals(2, grants.size)
    }

    @Test
    fun `should keep a request apart from the answers`() = runTest {
        // Given
        val requester = NotificationPermissionRequester()
        val grants = mutableListOf<Unit>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { requester.grants.toList(grants) }

        // When - a request, with no answer yet
        requester.requestNotificationPermission()

        // Then
        assertEquals(emptyList<Unit>(), grants)
    }
}
