package com.nyx.nyxchat.data.devices

import com.nyx.nyxchat.data.local.preferences.UserPreferences
import com.nyx.nyxchat.data.tor.FakeKeyValueStore
import com.nyx.nyxchat.domain.devices.LinkKeys
import com.nyx.nyxchat.domain.devices.OwnDevice
import com.nyx.nyxchat.domain.devices.PendingLink
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LinkMarksTest {

    @Test
    fun `the mark of a link under way finds its device again and does not hold the nonce the snapshot is keyed by`() {
        val store = FakeKeyValueStore()
        val device = OwnDevice("ab".repeat(16), "Desk", "desktop", main = false, linkOurDid = "did:peer:a", linkPeerDid = "did:peer:b")
        PreferencePendingLink(UserPreferences(store)).put(PendingLink(LinkKeys.markOf(device.id), atMaximum = true, sent = true))

        val mark = checkNotNull(PreferencePendingLink(UserPreferences(store)).get())

        assertTrue(mark.isOf(device))
        assertFalse(mark.isOf(device.copy(id = "cd".repeat(16))))
        assertTrue(mark.atMaximum && mark.sent)
        assertFalse(store.all.toString().contains(device.id))
    }
}
