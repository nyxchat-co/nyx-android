package com.nyx.nyxchat.ui.share

import android.app.Application
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import com.nyx.nyxchat.TestNyxChatApplication
import com.nyx.nyxchat.domain.onboarding.usecase.IsSetupCompleteUseCase
import com.nyx.nyxchat.domain.share.PendingShareStore
import com.nyx.nyxchat.domain.share.model.SharedContent
import com.nyx.nyxchat.ui.MainActivity
import dagger.hilt.android.testing.BindValue
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import javax.inject.Inject

/** What the share entry point does with an intent, and the launch it hands to the app. */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestNyxChatApplication::class)
class ShareIntakeTest {

    private val store = PendingShareStore()
    private val userRepository = mock<IsSetupCompleteUseCase>()

    private fun intake(testScope: kotlinx.coroutines.test.TestScope) = ShareIntake(store, userRepository, UnconfinedTestDispatcher(testScope.testScheduler))

    private fun send(uri: String) = Intent(Intent.ACTION_SEND).setType("image/*").putExtra(Intent.EXTRA_STREAM, Uri.parse(uri))

    private suspend fun ShareIntake.accept(intent: Intent, canRead: (Uri) -> Boolean = { true }) = accept(intent, "com.nyx.nyxchat", { null }, canRead, { false })

    @Test
    fun `should park a share on a device that is set up`() = runTest {
        whenever(userRepository.invoke()).thenReturn(true)

        val outcome = intake(this).accept(send("content://media/external/images/1"))

        assertTrue(outcome is ShareOutcome.Accepted)
        assertEquals(SharedContent(media = listOf("content://media/external/images/1")), store.awaitingTarget.first())
    }

    @Test
    fun `should make no offer on a device that is not set up`() = runTest {
        whenever(userRepository.invoke()).thenReturn(false)

        val outcome = intake(this).accept(send("content://media/external/images/1"))

        assertEquals(ShareOutcome.NotSetUp, outcome)
        assertNull(store.awaitingTarget.first())
    }

    @Test
    fun `should make no offer when the setup check fails`() = runTest {
        whenever(userRepository.invoke()).thenAnswer { throw IllegalStateException() }

        assertEquals(ShareOutcome.NotSetUp, intake(this).accept(send("content://media/external/images/1")))
        assertNull(store.awaitingTarget.first())
    }

    @Test
    fun `should refuse a share of a URI it holds no grant for, without asking about setup`() = runTest {
        val outcome = intake(this).accept(send("content://com.android.contacts/contacts/1"), canRead = { false })

        assertEquals(ShareOutcome.Refused, outcome)
        assertNull(store.awaitingTarget.first())
    }

    @Test
    fun `should hand the app a launch with exactly new task, clear top, single top and a read grant`() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val content = SharedContent(media = listOf("content://media/external/images/1"), documents = listOf("content://docs/2"))

        val launch = ShareIntake.launchOf(context, content)

        assertEquals(
            Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_GRANT_READ_URI_PERMISSION,
            launch.flags,
        )
        assertEquals(MainActivity::class.java.name, launch.component?.className)
        assertEquals(2, launch.clipData?.itemCount)
        assertEquals("content://media/external/images/1", launch.clipData?.getItemAt(0)?.uri.toString())
        assertEquals("content://docs/2", launch.clipData?.getItemAt(1)?.uri.toString())
    }

    @Test
    fun `should carry no clip and no grant for a share of text alone, nor for a dropped share`() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val plain = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP

        listOf(SharedContent(text = "hello"), null).forEach { content ->
            val launch = ShareIntake.launchOf(context, content)

            assertNull(launch.clipData)
            assertEquals(plain, launch.flags)
        }
    }

    @Test
    fun `should open the app in the share task when the chooser started the share as a task of its own`() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()

        val launch = ShareIntake.launchOf(context, SharedContent(text = "hello"), inShareTask = true)

        assertEquals(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP, launch.flags)
    }
}

/**
 * The exported entry point itself, run for real: which task `MainActivity` is opened in. Only the
 * share's own task counts, read from where the receiver sits and never from the flags a sender set.
 */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class)
class ShareReceiverActivityTest {

    @get:Rule
    val hilt = HiltAndroidRule(this)

    /** The stored flag sits behind the Keystore, which Robolectric lacks; which task opens does not depend on it. */
    @BindValue
    val isSetupComplete: IsSetupCompleteUseCase = mock { onBlocking { invoke() } doReturn true }

    @Inject
    lateinit var pendingShare: PendingShareStore

    private val context get() = ApplicationProvider.getApplicationContext<Application>()

    /** The flags the system chooser sets, which a sender can set as well without starting a task. */
    private val chooserFlags = Intent.FLAG_ACTIVITY_NEW_DOCUMENT or Intent.FLAG_ACTIVITY_MULTIPLE_TASK

    private fun share(flags: Int, taskRoot: Boolean): Intent? {
        val intent = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, "hello")
            .setClass(context, ShareReceiverActivity::class.java).addFlags(flags)
        val controller = Robolectric.buildActivity(ShareReceiverActivity::class.java, intent)
        shadowOf(controller.get()).setIsTaskRoot(taskRoot)
        controller.create()
        return awaitStartedActivity()
    }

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
    fun `a share in a sender's task opens the app in its own task, whatever flags the sender set`() {
        hilt.inject()

        val started = share(chooserFlags, taskRoot = false)

        assertEquals(MainActivity::class.java.name, started?.component?.className)
        assertTrue(started!!.flags and Intent.FLAG_ACTIVITY_NEW_TASK != 0)
    }

    /** The share a recreated receiver was started with: the first instance's work is cancelled with it, so it must be redone. */
    private fun shareRecreated(extras: Intent.() -> Unit, recreated: Boolean): Pair<Intent?, SharedContent?> {
        val intent = Intent(Intent.ACTION_SEND).setClass(context, ShareReceiverActivity::class.java).apply(extras)
        val controller = Robolectric.buildActivity(ShareReceiverActivity::class.java, intent)
        shadowOf(controller.get()).setIsTaskRoot(true)
        controller.create(if (recreated) Bundle() else null)
        val started = awaitStartedActivity()
        val parked = runBlocking { withTimeoutOrNull(1_000) { pendingShare.awaitingTarget.first { it != null } } }
        return started to parked
    }

    @Test
    fun `a text share reaches the picker whether or not the receiver was recreated`() {
        hilt.inject()
        listOf(false, true).forEach { recreated ->
            pendingShare.cancel()

            val (started, parked) = shareRecreated({ setType("text/plain").putExtra(Intent.EXTRA_TEXT, "hello") }, recreated)

            assertEquals("recreated=$recreated", MainActivity::class.java.name, started?.component?.className)
            assertEquals("recreated=$recreated", SharedContent(text = "hello"), parked)
        }
    }

    @Test
    fun `a share at the root of its own task opens the app inside that task`() {
        hilt.inject()

        val started = share(flags = 0, taskRoot = true)

        assertEquals(MainActivity::class.java.name, started?.component?.className)
        assertEquals(0, started!!.flags and Intent.FLAG_ACTIVITY_NEW_TASK)
    }
}
