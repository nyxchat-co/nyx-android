package com.nyx.nyxchat.ui.invite

import android.app.Application
import android.content.Intent
import android.net.Uri
import android.os.Looper
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import com.nyx.nyxchat.TestNyxChatApplication
import com.nyx.nyxchat.domain.control.VerifyLinkCodec
import com.nyx.nyxchat.domain.invite.InviteLinkCodec
import com.nyx.nyxchat.domain.invite.PendingInviteStore
import com.nyx.nyxchat.domain.invite.PendingVerifyLinkStore
import com.nyx.nyxchat.ui.MainActivity
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import javax.inject.Inject

@RunWith(RobolectricTestRunner::class)
@Config(application = TestNyxChatApplication::class)
class InviteLinkIntakeTest {

    private val store = PendingInviteStore()
    private val verifyLinks = PendingVerifyLinkStore()
    private val qr = """{"did":"did:peer:2.EzScannedContact","nonce":"9f86d081884c7d659a2feaa0c55ad015","name":"Bojana"}"""

    private fun intake(scope: kotlinx.coroutines.test.TestScope) = InviteLinkIntake(store, verifyLinks, UnconfinedTestDispatcher(scope.testScheduler))

    private fun view(url: String) = Intent(Intent.ACTION_VIEW, Uri.parse(url))

    @Test
    fun `a good link offers its code`() = runTest {
        val outcome = intake(this).accept(view(InviteLinkCodec.encode(qr)))

        assertEquals(InviteLinkOutcome.Accepted, outcome)
        assertEquals(qr, store.awaiting.first())
    }

    @Test
    fun `a verification link is parked for its own sheet, not for the scan screen`() = runTest {
        val link = VerifyLinkCodec.encode("did:peer:2.Ez6LSmine", "did:peer:2.Ez6LStheirs")

        val outcome = intake(this).accept(view(link))

        assertEquals(InviteLinkOutcome.Accepted, outcome)
        assertEquals(link, verifyLinks.awaiting.first())
        assertNull(store.awaiting.first())
    }

    @Test
    fun `a malformed verification link is refused and parks nothing`() = runTest {
        val intake = intake(this)

        assertEquals(InviteLinkOutcome.Refused, intake.accept(view("https://${InviteLinkCodec.INVITE_HOST}/v#short")))
        assertEquals(InviteLinkOutcome.Refused, intake.accept(view("https://evil.example/v#" + "A".repeat(87))))
        assertNull(verifyLinks.awaiting.first())
    }

    @Test
    fun `a bad link is refused and the store stays empty`() = runTest {
        val intake = intake(this)

        assertEquals(InviteLinkOutcome.Refused, intake.accept(view("https://evil.example/i#abc")))
        assertEquals(InviteLinkOutcome.Refused, intake.accept(view("https://${InviteLinkCodec.INVITE_HOST}/i#%%%")))
        assertEquals(InviteLinkOutcome.Refused, intake.accept(Intent(Intent.ACTION_SEND)))
        assertEquals(InviteLinkOutcome.Refused, intake.accept(null))
        assertNull(store.awaiting.first())
    }
}

/** The exported entry point itself, run for real: the activity, Hilt and the intent it starts. */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class)
class InviteLinkActivityTest {

    @get:Rule
    val hilt = HiltAndroidRule(this)

    @Inject
    lateinit var store: PendingInviteStore

    private val qr = """{"did":"did:peer:2.EzScannedContact","nonce":"9f86d081884c7d659a2feaa0c55ad015","name":"Bojana"}"""

    private val context get() = ApplicationProvider.getApplicationContext<Application>()

    private fun open(url: String) = ActivityScenario.launch<InviteLinkActivity>(
        Intent(Intent.ACTION_VIEW, Uri.parse(url)).setClass(context, InviteLinkActivity::class.java),
    )

    /** The intake runs on the IO dispatcher and hands back to the main looper: wait for both. */
    private fun awaitStartedActivity(): Intent? {
        val deadline = System.nanoTime() + 10_000_000_000L
        while (System.nanoTime() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            shadowOf(context).nextStartedActivity?.let { return it }
            Thread.sleep(20)
        }
        return null
    }

    @Test
    fun `a good link offers its code and opens the app the way a notification tap does`() {
        hilt.inject()

        open(InviteLinkCodec.encode(qr)).use {
            val started = awaitStartedActivity()

            assertNotNull(started)
            assertEquals(MainActivity::class.java.name, started!!.component?.className)
            val expected = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
            assertTrue(started.flags and expected == expected)
            assertEquals(qr, runBlocking { store.awaiting.first() })
        }
    }

    @Test
    fun `a bad link offers nothing and opens the app only so the notice is seen`() {
        hilt.inject()

        open("https://evil.example/i#abc").use {
            val started = awaitStartedActivity()

            assertEquals(MainActivity::class.java.name, started?.component?.className)
            assertNull(runBlocking { store.awaiting.first() })
        }
    }
}
