package com.nyx.nyxchat.data.backup

import com.nyx.nyxchat.data.local.database.dao.AccountDao
import com.nyx.nyxchat.data.local.database.entity.AccountEntity
import com.nyx.nyxchat.domain.control.ProfileCodec
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.mock
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever

/** The revision of our display name travels in a backup, so a restored phone's next rename still wins at every peer. */
class NameRevBackupTest {
    private val accountDao = mock<AccountDao>()
    private val store = UserBackupPrefsStore(mock(), accountDao, com.nyx.nyxchat.data.tor.MediatorRouteStore(com.nyx.nyxchat.data.tor.FakeKeyValueStore()), { mock() })

    @Test
    fun `an export carries the revision once the name was changed, and the key survives the allow-list`() = runTest {
        whenever(accountDao.get()).thenReturn(AccountEntity(displayName = "Ana", avatar = null, mediatorDid = null, nameRev = 7))

        assertEquals("7", store.read().strings[BackupPrefKeys.NAME_REV])
        assertTrue(BackupPrefKeys.isCarriedString(BackupPrefKeys.NAME_REV))
    }

    @Test
    fun `an export of a name never changed carries no revision`() = runTest {
        whenever(accountDao.get()).thenReturn(AccountEntity(displayName = "Ana", avatar = null, mediatorDid = null))

        assertNull(store.read().strings[BackupPrefKeys.NAME_REV])
    }

    @Test
    fun `a restore applies a revision in range and nothing else, and an undo takes it back`() = runTest {
        for (carried in listOf("7", "0", "-3", "x", (ProfileCodec.MAX_REV + 1).toString())) {
            store.write(BackupPrefs(strings = mapOf(BackupPrefKeys.NAME_REV to carried)))
        }
        store.remove(listOf(BackupPrefKeys.NAME_REV))

        verify(accountDao).setNameRev(7)
        verify(accountDao).setNameRev(0)
        verify(accountDao, times(2)).setNameRev(any())
    }
}
