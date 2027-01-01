package com.nyx.nyxchat.data.transfer

import android.content.Intent
import com.nyx.nyxchat.TestNyxChatApplication
import com.nyx.nyxchat.domain.transfer.TransferState
import com.nyx.nyxchat.ui.notification.AppLanguageStrings
import com.nyx.nyxchat.ui.notification.NotificationChannelRegistry
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** When the service of a transfer runs, and what it says for one nobody started. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = TestNyxChatApplication::class)
class ServiceHoldTest {
    private val app = RuntimeEnvironment.getApplication()

    private fun started(): Intent? = shadowOf(app).nextStartedService

    // What earlier tests asked for and no service answered, which would hold back a stop
    @Before
    fun setUp() = repeat(8) { TransferService.starts.answered() }

    @Test
    fun `a link session shows nothing until the two devices have met, and nothing at all when they do not`() = runTest {
        TransferSessionsImpl(app).newSender(skipSas = true).cancel()
        assertNull(started())
        assertNull("another job's service is left alone", shadowOf(app).nextStoppedService)

        val state = MutableStateFlow<TransferState>(TransferState.Listening("code"))
        val hold = ServiceHold(app)
        backgroundScope.launch { hold.takeOnceMet(state) }
        runCurrent()
        assertNull(started())
        state.value = TransferState.Streaming(0)
        runCurrent()
        assertNotNull(started())
        // The service went foreground
        TransferService.starts.answered()
        hold.release()
        assertNotNull(shadowOf(app).nextStoppedService)

        val late = ServiceHold(app)
        late.release()
        late.take(TransferService.Kind.LINKED)
        assertNull(started())
    }

    @Test
    fun `a transfer the person started is held from the beginning`() {
        TransferSessionsImpl(app).newReceiver().cancel()

        assertNotNull(started())
    }

    @Test
    fun `the notification of a link names neither messages nor another device`() {
        val strings = AppLanguageStrings(app)
        NotificationChannelRegistry(app, strings).register()
        val service = Robolectric.buildService(TransferService::class.java).get().apply { this.strings = strings }

        service.onStartCommand(TransferService.intent(app, TransferService.Kind.LINKED), 0, 1)

        assertEquals("Nyx is staying connected", shadowOf(service).lastForegroundNotification.extras.getString("android.title"))
    }
}
