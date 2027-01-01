package com.nyx.nyxchat.ui.settings.tor

import com.nyx.nyxchat.TestNyxChatApplication
import com.nyx.nyxchat.domain.devices.RelinkNeed
import com.nyx.nyxchat.domain.push.model.GooglePush
import com.nyx.nyxchat.domain.tor.model.PrivacyLevel
import com.nyx.nyxchat.domain.tor.model.TorFailure
import com.nyx.nyxchat.domain.tor.model.TorRouteState
import com.nyx.nyxchat.domain.tor.model.TorState
import com.nyx.nyxchat.domain.tor.model.TorVia
import com.nyx.nyxchat.ui.ComposeSemanticsHost
import com.nyx.nyxchat.ui.isDisabled
import com.nyx.nyxchat.ui.stateDescription
import com.nyx.nyxchat.ui.theme.MyApplicationTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The privacy level screen: the level selector, Advanced with the bridge choice and its field, Apply and Reset behind its confirmation, and what it says for each state of Tor. */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestNyxChatApplication::class)
class TorSettingsScreenTest {

    private class Calls {
        var back = 0
        var useSnowflake = 0
        val lines = mutableListOf<String>()
        var apply = 0
        var reset = 0
        var resetConfirm = 0
        var resetDismiss = 0
        val levels = mutableListOf<PrivacyLevel>()
        var levelConfirm = 0
        var levelDismiss = 0
        var advanced = 0
    }

    private fun screen(state: TorSettingsUiState, calls: Calls = Calls(), block: (ComposeSemanticsHost) -> Unit) {
        ComposeSemanticsHost {
            MyApplicationTheme {
                TorSettingsContent(
                    state = state,
                    onBack = { calls.back++ },
                    onUseSnowflake = { calls.useSnowflake++ },
                    onPrivacyLevelSelected = { calls.levels += it },
                    onLevelConfirm = { calls.levelConfirm++ },
                    onLevelDismiss = { calls.levelDismiss++ },
                    onAdvancedClick = { calls.advanced++ },
                )
            }
        }.use(block)
    }

    private fun advanced(state: TorSettingsUiState, calls: Calls = Calls(), block: (ComposeSemanticsHost) -> Unit) {
        ComposeSemanticsHost {
            MyApplicationTheme {
                TorAdvancedContent(
                    state = state,
                    onBack = { calls.back++ },
                    onLinesChanged = { calls.lines += it },
                    onApply = { calls.apply++ },
                    onReset = { calls.reset++ },
                    onResetConfirm = { calls.resetConfirm++ },
                    onResetDismiss = { calls.resetDismiss++ },
                )
            }
        }.use(block)
    }

    // the privacy level

    @Test
    fun `should offer the three levels, each with what it gains and gives up, and say which one holds`() {
        val calls = Calls()
        screen(TorSettingsUiState(torForAllAvailable = true, privacyLevel = PrivacyLevel.TOR, googlePush = GooglePush.AVAILABLE), calls) { host ->
            listOf(
                "Fastest. Notifications arrive instantly. The server sees your IP address.",
                "Your messages and contacts go over Tor. Notifications still wake the phone through Google, or through your UnifiedPush app if you have one; they carry no message content.",
                "Everything in Medium, plus a separate mailbox for each contact, so the server cannot link who talks to whom. No push notifications, and slower. Nyx shows a quiet \"Nyx is staying connected\" notification and asks once to run without battery limits.",
            ).forEach { line -> assertTrue("the selector says '$line'", host.hasText(line)) }
            assertEquals("Not selected", host.nodeWithText("Standard").stateDescription)
            assertTrue(host.hasText("Medium"))
            assertEquals("Selected", host.nodeWithText("Your messages and contacts go over Tor. Notifications still wake the phone through Google, or through your UnifiedPush app if you have one; they carry no message content.").stateDescription)

            host.click(host.nodeWithText("Maximum"))
            host.click(host.nodeWithText("Standard"))
        }
        assertEquals(listOf(PrivacyLevel.MAXIMUM, PrivacyLevel.STANDARD), calls.levels)
    }

    @Test
    fun `should say on a linked device that it moves no chat itself`() {
        ComposeSemanticsHost {
            MyApplicationTheme { MaxAnonymityOptions(entering = true, onConfirm = {}, onCancel = {}, relink = RelinkNeed(asksByChat = true)) }
        }.use { host ->
            assertTrue(host.hasText("This device does not move your chats, your main device does. A chat it moves stops working here until you set it up again from its options. Servers may already have seen your chats together."))
        }
    }

    @Test
    fun `should name what Maximum costs in its sheet, and confirm or cancel once`() {
        var confirmed = 0
        var cancelled = 0
        ComposeSemanticsHost {
            MyApplicationTheme { MaxAnonymityOptions(entering = true, onConfirm = { confirmed++ }, onCancel = { cancelled++ }) }
        }.use { host ->
            assertTrue(host.hasText("Uses more battery and data."))
            host.click(host.nodeWithText("Turn on"))
            host.click(host.nodeWithText("Cancel"))
        }
        assertEquals(1, confirmed)
        assertEquals(1, cancelled)
    }

    @Test
    fun `should say what stays when Maximum is left`() {
        ComposeSemanticsHost {
            MyApplicationTheme { MaxAnonymityOptions(entering = false, onConfirm = {}, onCancel = {}) }
        }.use { host ->
            assertTrue(host.hasText("New contacts will use the normal mode. Your chats move back to your main account one at a time while Nyx is open, and get notifications and background calls again. Nyx servers will again be able to see that these contacts belong to one account. Whistles stay as they are."))
            assertTrue(host.hasText("Turn off"))
        }
    }

    @Test
    fun `should say under Medium how notifications arrive while no push app is installed, and that they go through Google only where Google can send them`() {
        val google = "Notifications go through Google. For notifications without Google, install a UnifiedPush app such as ntfy."
        val ownConnection = "Without a UnifiedPush app, Nyx delivers messages only while it can keep its own connection. Install a UnifiedPush app such as ntfy to get notifications without Google."
        listOf(
            Triple(GooglePush.AVAILABLE, false, google),
            Triple(GooglePush.NO_PLAY_SERVICES, false, ownConnection),
            Triple(GooglePush.ABSENT, false, ownConnection),
        ).forEach { (googlePush, installed, hint) ->
            screen(TorSettingsUiState(torForAllAvailable = true, privacyLevel = PrivacyLevel.STANDARD, distributorInstalled = installed, googlePush = googlePush)) { host ->
                assertTrue("$googlePush", host.hasText(hint))
                assertFalse("$googlePush", host.hasText(if (hint == google) ownConnection else google))
            }
        }
        listOf(
            TorSettingsUiState(torForAllAvailable = true, privacyLevel = PrivacyLevel.TOR, distributorInstalled = true, googlePush = GooglePush.AVAILABLE),
            TorSettingsUiState(torForAllAvailable = true, privacyLevel = PrivacyLevel.TOR, distributorInstalled = false, googlePush = null),
        ).forEach { state ->
            screen(state) { host ->
                assertFalse(host.hasText(google))
                assertFalse(host.hasText(ownConnection))
            }
        }
    }

    @Test
    fun `should describe the levels without Google where Google's push is absent or not yet known`() {
        val standardGoogle = "Fastest. Notifications arrive instantly. The server sees your IP address."
        val standardPushApp = "Fastest. With a UnifiedPush app, notifications arrive instantly. The server sees your IP address."
        val mediumGoogle = "Your messages and contacts go over Tor. Notifications still wake the phone through Google, or through your UnifiedPush app if you have one; they carry no message content."
        val mediumPushApp = "Your messages and contacts go over Tor. Notifications wake the phone through your UnifiedPush app if you have one; they carry no message content."
        listOf(
            GooglePush.AVAILABLE to (standardGoogle to mediumGoogle),
            GooglePush.NO_PLAY_SERVICES to (standardGoogle to mediumGoogle),
            GooglePush.ABSENT to (standardPushApp to mediumPushApp),
            null to (standardPushApp to mediumPushApp),
        ).forEach { (googlePush, texts) ->
            screen(TorSettingsUiState(torForAllAvailable = true, googlePush = googlePush)) { host ->
                val (standard, medium) = texts
                val other = listOf(standardGoogle, standardPushApp, mediumGoogle, mediumPushApp) - standard - medium
                assertTrue("$googlePush", host.hasText(standard) && host.hasText(medium))
                other.forEach { assertFalse("$googlePush $it", host.hasText(it)) }
            }
        }
    }

    @Test
    fun `should offer no selector when the build has no onion address`() = screen(TorSettingsUiState(torForAllAvailable = false)) { host ->
        assertFalse(host.hasText("Maximum"))
    }

    @Test
    fun `should show the move card until every chat moved, onto mailboxes or back, with why the rest has not`() {
        data class Case(val level: PrivacyLevel, val back: Boolean, val moved: Int, val total: Int, val waiting: Int, val lines: List<String>)
        val count = "0 of 1 chats moved"
        val countBack = "0 of 1 chats moved back"
        val waiting = "Waiting for the other person to open Nyx."
        val next = "The rest move one at a time over the coming days."
        val nextBack = "The rest move back one at a time while Nyx is open."
        listOf(
            Case(PrivacyLevel.MAXIMUM, back = false, moved = 0, total = 1, waiting = 1, lines = listOf(count, waiting)),
            Case(PrivacyLevel.MAXIMUM, back = false, moved = 0, total = 1, waiting = 0, lines = listOf(count, next)),
            Case(PrivacyLevel.MAXIMUM, back = false, moved = 1, total = 1, waiting = 0, lines = emptyList()),
            Case(PrivacyLevel.TOR, back = true, moved = 0, total = 1, waiting = 1, lines = listOf(countBack, waiting)),
            Case(PrivacyLevel.TOR, back = true, moved = 0, total = 1, waiting = 0, lines = listOf(countBack, nextBack)),
            Case(PrivacyLevel.TOR, back = true, moved = 1, total = 1, waiting = 0, lines = emptyList()),
        ).forEach { case ->
            screen(TorSettingsUiState(torForAllAvailable = true, privacyLevel = case.level, chatsMoved = case.moved, chatsTotal = case.total, chatsWaiting = case.waiting, chatsBack = case.back)) { host ->
                val shown = listOf(count, countBack, "1 of 1 chats moved", waiting, next, nextBack).filter { host.hasText(it) }
                assertEquals("$case", case.lines, shown)
            }
        }
    }

    // Advanced

    @Test
    fun `should open the Advanced screen by the tap on its row, without the bridges on this one`() {
        val calls = Calls()
        screen(TorSettingsUiState(torForAllAvailable = true, privacyLevel = PrivacyLevel.TOR), calls) { host ->
            assertFalse(host.hasText("Webtunnel bridge lines"))
            assertFalse(host.hasText("Reset Tor"))

            host.click(host.nodeWithText("Advanced"))
        }
        assertEquals(1, calls.advanced)
    }

    @Test
    fun `should show the Advanced row only for Tor and Maximum`() {
        listOf(
            PrivacyLevel.STANDARD to false,
            PrivacyLevel.TOR to true,
            PrivacyLevel.MAXIMUM to true,
        ).forEach { (level, shown) ->
            screen(TorSettingsUiState(torForAllAvailable = true, privacyLevel = level)) { host ->
                assertEquals("$level", shown, host.hasText("Advanced"))
            }
        }
    }

    // what Tor is doing

    @Test
    fun `should say that whistles always use maximum protection, whatever the level`() = screen(TorSettingsUiState()) { host ->
        assertTrue(host.hasText("How Nyx reaches the network, and what it hides"))
        assertTrue(host.hasText("Whistles always use maximum protection, at every level."))
    }

    @Test
    fun `should show the Tor status above Standard only`() {
        screen(TorSettingsUiState(privacyLevel = PrivacyLevel.STANDARD, torState = TorState.Connected)) { host ->
            assertFalse(host.hasText("Connected"))
        }
        screen(TorSettingsUiState(privacyLevel = PrivacyLevel.TOR, torState = TorState.Connected)) { host ->
            assertTrue(host.hasText("Connected"))
        }
    }

    @Test
    fun `should show each state of Tor in its own words`() {
        val expected = listOf(
            TorState.Off to "Off",
            TorState.Connecting(0) to "Connecting, 0%",
            TorState.Connecting(63) to "Connecting, 63%",
            TorState.Connected to "Connected",
            TorState.Failed(TorFailure.OFFLINE) to "Not connected",
        )

        expected.forEach { (state, text) ->
            screen(TorSettingsUiState(privacyLevel = PrivacyLevel.TOR, torState = state)) { host ->
                assertTrue("$state reads as '$text'", host.hasText(text))
            }
        }
    }

    @Test
    fun `should say which route Tor connects through`() {
        listOf(
            Triple(TorState.Connecting(30), TorRouteState(TorVia.SNOWFLAKE), "Connecting through Snowflake, 30%"),
            Triple(TorState.Connecting(30), TorRouteState(TorVia.WEBTUNNEL), "Connecting through webtunnel, 30%"),
            Triple(TorState.Connected, TorRouteState(TorVia.SNOWFLAKE), "Connected through Snowflake (automatic)"),
            Triple(TorState.Connected, TorRouteState(TorVia.WEBTUNNEL), "Connected through webtunnel (automatic)"),
        ).forEach { (state, route, text) ->
            screen(TorSettingsUiState(privacyLevel = PrivacyLevel.TOR, torState = state, route = route)) { host ->
                assertTrue("$route reads as '$text'", host.hasText(text))
            }
        }
    }

    @Test
    fun `should give a person something to do for each way Tor fails`() {
        val expected = listOf(
            Triple(TorFailure.OFFLINE, TorRouteState(offline = true), "This phone has no internet connection."),
            Triple(TorFailure.BLOCKED, TorRouteState(), "Tor seems to be blocked on this network. Nyx keeps trying other ways to connect."),
            Triple(TorFailure.CLOCK_SKEWED, TorRouteState(), "The date or time on this phone is wrong. Correct it in the phone's settings."),
            Triple(TorFailure.BRIDGE, TorRouteState(TorVia.SNOWFLAKE), "The bridge could not start. If you saved bridge lines, check them or remove them."),
            Triple(TorFailure.UNAVAILABLE, TorRouteState(), "Tor could not start on this phone."),
            Triple(TorFailure.OTHER, TorRouteState(), "Something went wrong. Try again in a moment."),
        )

        expected.forEach { (failure, route, text) ->
            screen(TorSettingsUiState(privacyLevel = PrivacyLevel.TOR, torState = TorState.Failed(failure), route = route)) { host ->
                assertTrue("$failure says '$text'", host.hasText(text))
            }
        }
    }

    @Test
    fun `should say when no route reached Tor, by whether the person has saved lines`() {
        listOf(
            Pair(false, "Nyx could not reach Tor, directly or through Snowflake. It keeps trying."),
            Pair(true, "Nyx could not reach Tor, directly or through your webtunnel bridges. Check the bridge lines. It keeps trying."),
        ).forEach { (lines, text) ->
            val state = TorSettingsUiState(privacyLevel = PrivacyLevel.TOR, torState = TorState.Connecting(5), route = TorRouteState(unreachable = true), hasSavedLines = lines)
            screen(state) { host -> assertTrue("lines=$lines says '$text'", host.hasText(text)) }
        }
    }

    @Test
    fun `should give no reason for a state that did not fail`() = screen(TorSettingsUiState(privacyLevel = PrivacyLevel.TOR, torState = TorState.Connected)) { host ->
        assertFalse(host.hasText("Something went wrong. Try again in a moment."))
        assertFalse(host.hasText("This phone has no internet connection."))
    }

    // bridges

    @Test
    fun `should always show the field for pasted lines, with what it does`() {
        advanced(TorSettingsUiState(privacyLevel = PrivacyLevel.TOR)) { host ->
            assertTrue(host.hasText("Webtunnel bridge lines"))
            assertTrue(host.hasText("Optional. If you add webtunnel lines, Nyx uses them instead of Snowflake."))
            assertTrue("An empty field shows its hint", host.hasText("One bridge line per row"))
            assertFalse("no switch, no bridge status", host.hasText("Always use a bridge") || host.hasText("Not in use"))
        }
    }

    @Test
    fun `should show the error under the field only when the lines were refused`() {
        val error = "These are not webtunnel bridge lines. Paste one line per row, each starting with \"webtunnel\"."

        advanced(TorSettingsUiState(privacyLevel = PrivacyLevel.TOR, webtunnelLines = "x", linesInvalid = true)) { host ->
            assertTrue(host.hasText(error))
        }
        advanced(TorSettingsUiState(privacyLevel = PrivacyLevel.TOR, webtunnelLines = "x", linesInvalid = false)) { host ->
            assertFalse(host.hasText(error))
        }
    }

    @Test
    fun `should show Apply only while the lines differ from the saved ones`() {
        advanced(TorSettingsUiState(privacyLevel = PrivacyLevel.TOR, linesDirty = false)) { host -> assertFalse(host.hasText("Apply")) }
        advanced(TorSettingsUiState(privacyLevel = PrivacyLevel.TOR, linesDirty = true)) { host -> assertTrue(host.hasText("Apply")) }
    }

    @Test
    fun `should offer Snowflake instead only when saved lines could not be reached`() {
        val calls = Calls()
        screen(TorSettingsUiState(privacyLevel = PrivacyLevel.TOR, torState = TorState.Connecting(5), hasSavedLines = true, route = TorRouteState(unreachable = true)), calls) { host ->
            host.click(host.nodeWithText("Use Snowflake instead"))
        }
        assertEquals(1, calls.useSnowflake)

        screen(TorSettingsUiState(privacyLevel = PrivacyLevel.TOR, hasSavedLines = true)) { host -> assertFalse(host.hasText("Use Snowflake instead")) }
        screen(TorSettingsUiState(privacyLevel = PrivacyLevel.TOR, route = TorRouteState(unreachable = true))) { host -> assertFalse(host.hasText("Use Snowflake instead")) }
    }

    @Test
    fun `should apply once per tap, and not while an apply runs`() {
        val calls = Calls()

        advanced(TorSettingsUiState(privacyLevel = PrivacyLevel.TOR, linesDirty = true), calls) { host ->
            assertFalse("Apply is enabled", host.nodes().any { it.isDisabled })
            host.click(host.nodeWithText("Apply"))
        }
        assertEquals(1, calls.apply)

        // The disabled button is one node of its own (role and disabled flag), with the label in a child
        advanced(TorSettingsUiState(privacyLevel = PrivacyLevel.TOR, linesDirty = true, isApplying = true), calls) { host ->
            assertEquals("Apply is the one disabled control", 1, host.nodes().count { it.isDisabled })
        }
    }

    // notices

    @Test
    fun `should say what a finished action did, and that a failure did not`() {
        mapOf(
            TorSettingsNotice.LINES_SAVED to "Bridge lines saved.",
            TorSettingsNotice.LINES_REMOVED to "Bridge lines removed. Nyx uses Snowflake when it needs a bridge.",
            TorSettingsNotice.RESET to "Tor was reset.",
            TorSettingsNotice.FAILED to "Could not apply the settings. Try again.",
            TorSettingsNotice.ROUTE_NOT_CHANGED to "The level stays as it was: it could not be changed. Try again.",
        ).forEach { (notice, text) ->
            screen(TorSettingsUiState(notice = notice)) { host -> assertTrue("$notice says '$text'", host.hasText(text)) }
        }
        screen(TorSettingsUiState()) { host -> assertFalse(host.hasText("Tor was reset.")) }
    }

    // reset

    @Test
    fun `should ask before it resets, and reset nothing by the tap on the row`() {
        val calls = Calls()

        advanced(TorSettingsUiState(privacyLevel = PrivacyLevel.TOR), calls) { host ->
            assertFalse(host.hasText("Reset Tor?"))

            host.click(host.nodeWithText("Reset Tor"))
        }

        assertEquals(1, calls.reset)
        assertEquals(0, calls.resetConfirm)
    }

    @Test
    fun `should name what the reset does, and confirm or dismiss it once`() {
        var confirmed = 0
        var dismissed = 0

        ComposeSemanticsHost {
            MyApplicationTheme { ResetTorOptions(onConfirm = { confirmed++ }, onCancel = { dismissed++ }) }
        }.use { host ->
            assertTrue(host.hasText("This stops Tor and deletes everything it has saved on this phone. Your whistles and messages are not touched. The next connection starts from scratch and takes longer."))

            host.click(host.nodeWithText("Reset"))
            assertEquals(1, confirmed)
            assertEquals(0, dismissed)

            host.click(host.nodeWithText("Cancel"))
            assertEquals(1, confirmed)
            assertEquals(1, dismissed)
        }
    }

    @Test
    fun `should offer Snowflake instead when saved lines could not even start`() {
        val calls = Calls()
        val state = TorSettingsUiState(privacyLevel = PrivacyLevel.TOR, torState = TorState.Failed(TorFailure.BRIDGE), hasSavedLines = true)
        screen(state, calls) { host -> host.click(host.nodeWithText("Use Snowflake instead")) }
        assertEquals(1, calls.useSnowflake)
    }
}
