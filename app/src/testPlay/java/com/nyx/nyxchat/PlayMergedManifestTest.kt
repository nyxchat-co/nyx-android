package com.nyx.nyxchat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element

/**
 * What the play flavour's manifest (`src/play/AndroidManifest.xml`) adds on top of the shared one for FCM.
 * The Firebase SDK fetches no token and creates no Firebase Installation at process start because
 * auto-init is off; [NoFirebaseBeforePinTest] covers the rest of that argument. FCM's notification
 * delegation is off, so FCM never makes Google Play services the app's notification delegate. FCM's messages
 * reach `NyxMessagingService`, which is not exported; the only other handler of
 * `com.google.firebase.MESSAGING_EVENT` is FCM's own default service, which ours outranks.
 */
class PlayMergedManifestTest {

    private val manifest: Element by lazy { parseMergedManifest() }

    private fun application(): Element = manifest.application()

    @Test
    fun `FCM auto-init and notification delegation are off`() {
        listOf(FCM_AUTO_INIT, FCM_NOTIFICATION_DELEGATION).forEach { name ->
            val entries = application().children("meta-data").filter { it.androidName() == name }

            assertEquals("one $name entry on <application>", 1, entries.size)
            assertEquals("false", entries.single().androidAttribute("value"))
        }
    }

    @Test
    fun `FCM's messages reach the app's own push service, which is not exported`() {
        val handlers = application().children("service").filter { service ->
            service.children("intent-filter").any { filter -> filter.children("action").any { it.androidName() == FCM_MESSAGING_EVENT } }
        }
        val ours = handlers.filter { it.androidName() == PUSH_SERVICE }

        assertEquals("one $PUSH_SERVICE handling $FCM_MESSAGING_EVENT", 1, ours.size)
        assertEquals("false", ours.single().androidAttribute("exported"))
        assertEquals(
            "another app component handles $FCM_MESSAGING_EVENT",
            emptyList<String>(),
            handlers.map { it.androidName() }.filter { it != PUSH_SERVICE && !it.startsWith("com.google.firebase.") },
        )
        val ownPriority = ours.single().children("intent-filter").single().androidAttribute("priority").toIntOrNull() ?: 0
        handlers.filter { it.androidName() != PUSH_SERVICE }.forEach { service ->
            val priority = service.children("intent-filter").single().androidAttribute("priority").toIntOrNull() ?: 0
            assertTrue("${service.androidName()} outranks the app's push service", priority < ownPriority)
        }
    }

    private companion object {
        const val FCM_AUTO_INIT = "firebase_messaging_auto_init_enabled"
        const val FCM_NOTIFICATION_DELEGATION = "firebase_messaging_notification_delegation_enabled"
        const val FCM_MESSAGING_EVENT = "com.google.firebase.MESSAGING_EVENT"
        const val PUSH_SERVICE = "com.nyx.nyxchat.data.push.NyxMessagingService"
    }
}
