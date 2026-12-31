package com.nyx.nyxchat.data.transfer

import com.nyx.nyxchat.domain.transfer.WipeNotice
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class ErasedNoticeFilesTest {
    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun `a notice is consumed once, as the one that was left`() {
        val store = ErasedNoticeFiles { File(tmp.root, "no_backup") }
        assertNull(store.consume())

        for (notice in WipeNotice.entries) {
            store.mark(notice)

            assertEquals(notice, ErasedNoticeFiles { File(tmp.root, "no_backup") }.consume())
            assertNull(store.consume())
        }
    }
}
