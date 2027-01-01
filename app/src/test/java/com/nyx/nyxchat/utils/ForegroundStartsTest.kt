package com.nyx.nyxchat.utils

import android.app.Service
import android.content.ComponentName
import android.content.ContextWrapper
import android.content.Intent
import com.nyx.nyxchat.TestNyxChatApplication
import com.nyx.nyxchat.data.transfer.TransferService
import com.nyx.nyxchat.data.wake.WakeStreamService
import com.nyx.nyxchat.ui.notification.AppLanguageStrings
import com.nyx.nyxchat.ui.notification.NotificationChannelRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** A stop never reaches a foreground service that has been asked to start and has not gone foreground: Android ends the app then. */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestNyxChatApplication::class)
class ForegroundStartsTest {
    private val app = RuntimeEnvironment.getApplication()
    private val strings = AppLanguageStrings(app)

    private class Case(val name: String, val start: () -> Boolean, val stop: () -> Unit, val service: () -> Service)

    private val cases = listOf(
        Case("transfer", { TransferService.start(app, TransferService.Kind.SENDING) }, { TransferService.stop(app) }) {
            Robolectric.buildService(TransferService::class.java).get().also { it.strings = strings }
        },
        Case("stay connected", { WakeStreamService.start(app) }, { WakeStreamService.stop(app) }) {
            Robolectric.buildService(WakeStreamService::class.java).get().also { it.strings = strings }
        },
    )

    @Before
    fun setUp() {
        NotificationChannelRegistry(app, strings).register()
        // What earlier tests asked for and no service answered
        repeat(8) {
            TransferService.starts.answered()
            WakeStreamService.starts.answered()
        }
    }

    @Test
    fun `a stop that comes first waits for the service to go foreground, which then stops itself`() {
        for (case in cases) {
            assertTrue(case.name, case.start())
            case.stop()
            assertNull(case.name, shadowOf(app).nextStoppedService)

            val service = case.service()
            assertEquals(case.name, Service.START_NOT_STICKY, service.onStartCommand(shadowOf(app).nextStartedService, 0, 1))

            assertNotNull(case.name, shadowOf(service).lastForegroundNotification)
            assertTrue(case.name, shadowOf(service).isStoppedBySelf)

            // With every start answered a stop goes at once
            case.stop()
            assertNotNull(case.name, shadowOf(app).nextStoppedService)
        }
    }

    @Test
    fun `a start the platform refused, by throwing or by answering nothing, owes nothing`() {
        val refusals = mapOf<String, () -> ComponentName?>(
            "thrown" to { throw IllegalStateException("not allowed from the background") },
            "answered with null" to { null },
        )
        for ((name, refusal) in refusals) {
            var stopped = 0
            val background = object : ContextWrapper(app) {
                override fun startForegroundService(service: Intent): ComponentName? = refusal()

                override fun stopService(name: Intent): Boolean {
                    stopped++
                    return true
                }
            }

            assertFalse(name, TransferService.start(background, TransferService.Kind.SENDING))
            TransferService.stop(background)

            assertEquals(name, 1, stopped)
        }
    }
}
