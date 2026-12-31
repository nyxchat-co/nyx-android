package com.nyx.nyxchat.desktop

import com.nyx.nyxchat.R
import com.nyx.nyxchat.ui.inapp.InAppNotifier
import com.nyx.nyxchat.ui.inapp.NoticeTone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class LimitNoticesTest {

    @get:Rule
    val folder = TemporaryFolder()

    private val notifier = InAppNotifier()

    @Test
    fun `an open window to captures is told once, and not as an error`() {
        LimitNotices(folder.root, notifier).show(capturesBlocked = false, vaultBound = true)

        val told = checkNotNull(notifier.takeEarly())
        assertEquals(R.string.desktop_capture_not_blocked, told.title.res)
        assertEquals(NoticeTone.Info, told.tone)

        LimitNotices(folder.root, notifier).show(capturesBlocked = false, vaultBound = true)
        assertNull(notifier.takeEarly())
    }

    @Test
    fun `a vault without a system keychain is an error`() {
        LimitNotices(folder.root, notifier).show(capturesBlocked = true, vaultBound = false)

        val told = checkNotNull(notifier.takeEarly())
        assertEquals(R.string.desktop_vault_not_device_bound to NoticeTone.Error, told.title.res to told.tone)
    }

    @Test
    fun `a computer that can do it all is told nothing`() {
        LimitNotices(folder.root, notifier).show(capturesBlocked = true, vaultBound = true)

        assertNull(notifier.takeEarly())
    }
}
