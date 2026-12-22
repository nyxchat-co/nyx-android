package com.nyx.nyxchat.data.transfer

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class ErasedNoticeStoreImplTest {
    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun `a mark is consumed once`() {
        val store = ErasedNoticeStoreImpl(File(tmp.root, "no_backup/phone_erased"))
        assertFalse(store.consume())

        store.mark()

        assertTrue(store.consume())
        assertFalse(store.consume())
    }
}
