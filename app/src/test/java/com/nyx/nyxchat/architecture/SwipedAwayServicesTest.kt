package com.nyx.nyxchat.architecture

import android.app.Service
import android.content.Intent
import com.nyx.nyxchat.TestNyxChatApplication
import com.nyx.nyxchat.data.attachments.transfer.PrepareService
import com.nyx.nyxchat.data.attachments.transfer.TransferJob
import com.nyx.nyxchat.data.attachments.transfer.TransferNotifications
import com.nyx.nyxchat.data.transfer.TransferService
import com.nyx.nyxchat.data.wake.WakeLogFollower
import com.nyx.nyxchat.data.wake.WakeStreamService
import com.nyx.nyxchat.ui.notification.AppLanguageStrings
import com.nyx.nyxchat.ui.notification.NotificationChannelRegistry
import com.nyx.nyxchat.ui.notification.NotificationChannelSpec
import kotlinx.coroutines.awaitCancellation
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.doSuspendableAnswer
import org.mockito.kotlin.mock
import org.mockito.kotlin.timeout
import org.mockito.kotlin.verifyBlocking
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * A swipe that kills the process makes the system give the next one `onTaskRemoved` and no `onStartCommand`, under the
 * notification of the old service. The call service's own case is in `CallServiceRingTest`.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestNyxChatApplication::class)
class SwipedAwayServicesTest {
    private val app = RuntimeEnvironment.getApplication()
    private val texts = AppLanguageStrings(app)
    private val stream: WakeLogFollower = mock { onBlocking { follow() } doSuspendableAnswer { awaitCancellation() } }

    private fun <T : Service> service(type: Class<T>, inject: T.() -> Unit): T = Robolectric.buildService(type).get().apply(inject)

    @Test
    fun `a service that a killed process left behind works on or stops, and a living one does not notice the swipe`() {
        NotificationChannelRegistry(app, texts).register()
        val job: TransferJob = mock { onBlocking { run(any(), any()) } doSuspendableAnswer { awaitCancellation() } }
        val preparing: TransferNotifications = mock { on { preparing() } doReturn NotificationChannelSpec.TRANSFERS.builder(app).build() }
        class Case(val goesOn: Boolean, val make: () -> Service)
        listOf(
            Case(goesOn = true) {
                service(WakeStreamService::class.java) {
                    follower = stream
                    strings = texts
                }
            },
            Case(goesOn = false) { service(TransferService::class.java) { strings = texts } },
            Case(goesOn = false) {
                service(PrepareService::class.java) {
                    transferJob = dagger.Lazy { job }
                    notifications = dagger.Lazy { preparing }
                }
            },
        ).forEach { case ->
            val left = case.make()
            left.onTaskRemoved(Intent())
            assertEquals("${left.javaClass.simpleName}, left behind", !case.goesOn, shadowOf(left).isStoppedBySelf)
            if (case.goesOn) verifyBlocking(stream, timeout(5_000).times(1)) { follow() }

            val living = case.make()
            living.onStartCommand(Intent(), 0, 1)
            living.onTaskRemoved(Intent())
            assertEquals("${living.javaClass.simpleName}, at work", false, shadowOf(living).isStoppedBySelf)
            if (case.goesOn) verifyBlocking(stream, timeout(5_000).times(2)) { follow() }
        }
    }
}
