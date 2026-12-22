package com.nyx.nyxchat.ui.update

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.nyx.nyxchat.R
import com.nyx.nyxchat.TestNyxChatApplication
import com.nyx.nyxchat.domain.version.model.FlexibleUpdate
import com.nyx.nyxchat.ui.ComposeSemanticsHost
import com.nyx.nyxchat.ui.theme.MyApplicationTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The lines and buttons of the chat list's update banner for each state Play can be in, and of the
 * strip that gives the read-only state its way back to the store.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestNyxChatApplication::class)
class FlexibleUpdateBannerTest {

    private val context: Context = ApplicationProvider.getApplicationContext()
    private fun text(id: Int) = context.getString(id)

    private class Taps {
        var update = 0
        var restart = 0
        var dismiss = 0
    }

    private fun show(update: FlexibleUpdate, taps: Taps, block: (ComposeSemanticsHost) -> Unit) {
        ComposeSemanticsHost {
            MyApplicationTheme {
                FlexibleUpdateBanner(
                    update = update,
                    onUpdate = { taps.update++ },
                    onRestart = { taps.restart++ },
                    onDismiss = { taps.dismiss++ },
                )
            }
        }.use(block)
    }

    @Test
    fun `an available update says so and offers Update`() {
        val taps = Taps()
        show(FlexibleUpdate.Available(58), taps) { host ->
            assertTrue(host.hasText(text(R.string.update_flexible_available)))

            host.click(host.nodeWithText(text(R.string.update_required_action)))

            assertEquals(1, taps.update)
        }
    }

    @Test
    fun `a running download says so and has no button but the close`() {
        show(FlexibleUpdate.Downloading(58), Taps()) { host ->
            assertTrue(host.hasText(text(R.string.update_flexible_downloading)))
            assertFalse(host.hasText(text(R.string.update_required_action)))
            assertFalse(host.hasText(text(R.string.update_flexible_restart)))
        }
    }

    @Test
    fun `a downloaded update offers Restart to update`() {
        val taps = Taps()
        show(FlexibleUpdate.Downloaded(58), taps) { host ->
            assertTrue(host.hasText(text(R.string.update_flexible_ready)))

            host.click(host.nodeWithText(text(R.string.update_flexible_restart)))

            assertEquals(1, taps.restart)
        }
    }

    @Test
    fun `the close button dismisses the banner in every state and presses nothing else`() {
        listOf(FlexibleUpdate.Available(58), FlexibleUpdate.Downloading(58), FlexibleUpdate.Downloaded(58)).forEach { update ->
            val taps = Taps()
            show(update, taps) { host ->
                host.click(host.nodeWithContentDescription(text(R.string.update_flexible_dismiss)))

                assertEquals("$update dismiss", 1, taps.dismiss)
                assertEquals("$update update", 0, taps.update)
                assertEquals("$update restart", 0, taps.restart)
            }
        }
    }

    @Test
    fun `no update draws nothing`() {
        show(FlexibleUpdate.None, Taps()) { host ->
            assertFalse(host.hasText(text(R.string.update_flexible_available)))
            assertFalse(host.hasText(text(R.string.update_required_action)))
        }
    }

    @Test
    fun `the strip of the read-only state opens the store`() {
        var opened = 0
        ComposeSemanticsHost {
            MyApplicationTheme { UpdateReadOnlyBanner(onUpdate = { opened++ }) }
        }.use { host ->
            assertTrue(host.hasText(text(R.string.update_required_composer_line)))

            host.click(host.nodeWithText(text(R.string.update_required_action)))

            assertEquals(1, opened)
        }
    }
}
