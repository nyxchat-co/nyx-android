package com.nyx.nyxchat.domain.notification

import com.nyx.nyxchat.architecture.LayerSources
import com.nyx.nyxchat.architecture.SourceReference
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Only the push wake handler (on the desktop, its notifier, which implements the port) posts through [WakeNotifier] (`docs/protocols/push.md`, "What a woken app does"), so only
 * a wake posts what a wake announces; the push registrar only asks it whether a message wake can
 * show. A new caller has to join [POSTERS] or [READERS] on purpose, with a test of its own.
 */
class WakeNotifierCallersTest {

    @Test
    fun `only the wake handler posts a wake`() {
        val unexpected = LayerSources.scanLayer("", POST).filter { it.path !in POSTERS }

        assertEquals(
            "a wake is posted from outside the wake handler:\n" + unexpected.joinToString("\n"),
            emptyList<SourceReference>(),
            unexpected,
        )
    }

    @Test
    fun `only the wake handler and the registrar name the port`() {
        val unexpected = LayerSources.scanLayer("", PORT).filter { it.path !in POSTERS + READERS }

        assertEquals(
            "the wake notifier is reached from outside the push package:\n" + unexpected.joinToString("\n"),
            emptyList<SourceReference>(),
            unexpected,
        )
    }

    @Test
    fun `every file on the lists still names the port`() {
        val found = LayerSources.scanLayer("", PORT).map { it.path }.toSet() + LayerSources.scanLayer("", POST).map { it.path }
        val stale = (POSTERS + READERS).filter { it !in found }

        assertEquals("files that no longer name the wake notifier; delete them:\n" + stale.joinToString("\n"), emptyList<String>(), stale)
    }

    private companion object {
        /** The port and its one implementation. */
        val PORT = Regex("""\bWakeNotifier\b""")

        /** The post itself, so a function reference counts too. */
        val POST = Regex("""\bnotifyWake\b""")

        val POSTERS = setOf(
            "domain/notification/WakeNotifier.kt",
            "ui/notification/SystemIncomingNotifier.kt",
            "data/push/PushWakeHandler.kt",
            "data/wake/WakeHits.kt",
            // the desktop has no push channel: its notifier is the port's implementation and posts a wake-log hit as a stored arrival
            "desktop/shell/DesktopIncomingNotifier.kt",
        )

        val READERS = setOf(
            "data/push/PushRegistrar.kt",
            "di/NotificationModule.kt",
            "desktop/di/PlatformModule.kt",
        )
    }
}
