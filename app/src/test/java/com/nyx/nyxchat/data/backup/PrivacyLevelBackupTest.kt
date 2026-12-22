package com.nyx.nyxchat.data.backup

import com.nyx.nyxchat.data.tor.FakeKeyValueStore
import com.nyx.nyxchat.data.tor.MediatorRouteStore
import com.nyx.nyxchat.domain.tor.model.PrivacyLevel
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test
import org.mockito.kotlin.mock

/** The privacy level travels in a backup and a device transfer, under the names the iOS archive uses. */
class PrivacyLevelBackupTest {
    private val routes = MediatorRouteStore(FakeKeyValueStore())
    private val store = UserBackupPrefsStore(mock(), mock(), routes)

    private suspend fun restored(name: String?, held: PrivacyLevel?): Pair<PrivacyLevel, Boolean> {
        val fresh = MediatorRouteStore(FakeKeyValueStore())
        held?.let { fresh.setLevel(it) }
        val target = UserBackupPrefsStore(mock(), mock(), fresh)
        target.write(BackupPrefs(strings = listOfNotNull(name?.let { BackupPrefKeys.PRIVACY_LEVEL to it }).toMap()))
        return fresh.level.value to fresh.isLevelChosen
    }

    @Test
    fun `an export names the level and a restore puts it back, before any connection is made`() = runTest {
        listOf(PrivacyLevel.STANDARD to "standard", PrivacyLevel.TOR to "medium", PrivacyLevel.MAXIMUM to "maximum").forEach { (level, name) ->
            routes.setLevel(level)
            val carried = BackupPrefKeys.filter(store.read()).strings[BackupPrefKeys.PRIVACY_LEVEL]

            assertEquals(name, carried)
            assertEquals(level, restored(carried, null).first)
        }
    }

    @Test
    fun `an archive's level is the first choice of a holder with none, and only raises a chosen one`() = runTest {
        val archives = listOf("standard", "medium", "maximum", "paranoid", "Medium", null)
        val holders = listOf(null, PrivacyLevel.STANDARD, PrivacyLevel.MAXIMUM)
        val expected = listOf(
            listOf(PrivacyLevel.STANDARD, PrivacyLevel.STANDARD, PrivacyLevel.MAXIMUM),
            listOf(PrivacyLevel.TOR, PrivacyLevel.TOR, PrivacyLevel.MAXIMUM),
            listOf(PrivacyLevel.MAXIMUM, PrivacyLevel.MAXIMUM, PrivacyLevel.MAXIMUM),
            listOf(PrivacyLevel.MAXIMUM, PrivacyLevel.MAXIMUM, PrivacyLevel.MAXIMUM),
            listOf(PrivacyLevel.MAXIMUM, PrivacyLevel.MAXIMUM, PrivacyLevel.MAXIMUM),
            listOf(null, PrivacyLevel.STANDARD, PrivacyLevel.MAXIMUM),
        )
        archives.forEachIndexed { row, archived ->
            holders.forEachIndexed { column, held ->
                val (level, chosen) = restored(archived, held)
                val want = expected[row][column]

                assertEquals("$archived over $held", want ?: PrivacyLevel.MAXIMUM, level)
                assertEquals("$archived over $held", want != null || held != null, chosen)
            }
        }
    }
}
