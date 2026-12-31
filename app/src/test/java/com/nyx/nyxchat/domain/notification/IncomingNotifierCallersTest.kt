package com.nyx.nyxchat.domain.notification

import com.nyx.nyxchat.architecture.LayerSources
import com.nyx.nyxchat.architecture.SourceReference
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Only the inbound handlers reach [IncomingNotifier], so only something another device sent and
 * this one stored can post "New chat message", "New message" or "New connection"
 * (`docs/protocols/push.md`, "What a woken app does"). The send paths (messages, receipts, invites, accepts, whistle
 * opens and closes) name it nowhere, which is what keeps our own sends from notifying.
 *
 * A new caller has to join [ALLOWED_FILES] on purpose, with a test of its own.
 */
class IncomingNotifierCallersTest {

    @Test
    fun `only the inbound handlers name the notifier`() {
        val unexpected = LayerSources.scanLayer("", NOTIFIER).filter { it.path !in ALLOWED_FILES }

        assertEquals(
            "the notifier is reached from outside the inbound handlers:\n" + unexpected.joinToString("\n"),
            emptyList<SourceReference>(),
            unexpected,
        )
    }

    @Test
    fun `every file on the allowlist still names the notifier`() {
        val found = LayerSources.scanLayer("", NOTIFIER).map { it.path }.toSet()
        val stale = ALLOWED_FILES.filter { it !in found }

        assertEquals("files that no longer name the notifier; delete them:\n" + stale.joinToString("\n"), emptyList<String>(), stale)
    }

    private companion object {
        /** The port, its one implementation, and the call itself, so a function reference counts too. */
        val NOTIFIER = Regex("""\b(?:IncomingNotifier|SystemIncomingNotifier|notifyIncoming)\b""")

        val ALLOWED_FILES = setOf(
            "domain/notification/IncomingNotifier.kt",
            // The helper the chat handlers call, to name a visible chat to the notifier
            "domain/notification/NotificationKinds.kt",
            "domain/chat/handler/IncomingChatMessageHandler.kt",
            // A stored descriptor notifies like a text of its conversation (`docs/protocols/attachments.md`, "On the device",
            // "Push wake"); IncomingAttachmentMessageHandlerTest holds it to that
            "domain/attachment/handler/IncomingAttachmentMessageHandler.kt",
            "domain/control/handler/IncomingGroupCallHandler.kt",
            // A start that waited for its ring notifies once that is settled; GroupRingTakeoverTest holds a muted chat silent through it
            "data/gcall/GroupCallAnnouncerImpl.kt",
            // One quiet notice for messages our main device relayed late; RoomSyncStoreTest holds a muted and a hidden chat silent through it
            "data/sync/RoomSyncStore.kt",
            "domain/control/handler/IncomingReactionHandler.kt",
            "domain/invite/handler/IncomingInvitationHandler.kt",
            "domain/whistle/handler/IncomingWhistleMessageHandler.kt",
            "ui/notification/SystemIncomingNotifier.kt",
            "di/NotificationModule.kt",
            // The desktop sink behind the same port, and its binding; DesktopMutedChatNotificationTest holds a muted chat silent through it
            "desktop/shell/DesktopIncomingNotifier.kt",
            "desktop/di/PlatformModule.kt",
        )
    }
}
