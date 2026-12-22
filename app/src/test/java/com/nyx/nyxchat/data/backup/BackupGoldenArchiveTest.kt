package com.nyx.nyxchat.data.backup

import com.nyx.nyxchat.data.backup.Seed.ME
import com.nyx.nyxchat.domain.backup.BackupKeySource
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream

/** An archive made by an earlier build of the exporter: the format is fixed, so it still restores and today's export still equals it. */
@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class BackupGoldenArchiveTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private lateinit var source: BackupKit
    private lateinit var target: BackupKit

    private val prefs = BackupPrefs(
        strings = mapOf("display_name" to "Alice", "avatar" to "avatar-data", "language_code" to "sr", "theme_mode" to "LIGHT", "my_did_for_mediator" to ME),
        longs = mapOf("app_lock_timeout_ms" to 60_000L),
        bools = mapOf("biometrics_enabled" to true),
    )

    @Before
    fun setUp() {
        source = BackupKit(tmp.newFolder("src"), prefs = FakePrefsStore(prefs), epoch = FakeDeviceEpoch(1_799_999_000_000L))
        target = BackupKit(tmp.newFolder("dst"))
        Seed.populate(source, whistle = true, inFlight = true)
        Seed.naviaStore(source, whistle = true)
    }

    @After
    fun tearDown() {
        source.close()
        target.close()
    }

    private fun key() = BackupKeySource.Session(ByteArray(32) { 7 })

    private fun golden(): ByteArray = javaClass.getResourceAsStream("/backup/golden.nyxbak")!!.use { it.readBytes() }

    private suspend fun plain(archive: ByteArray, kit: BackupKit): ByteArray = kit.crypto.decryptingStream(ByteArrayInputStream(archive), key()).stream.readBytes()

    @Test
    fun `should restore an archive an earlier build exported`() = runTest {
        val reference = BackupKit(tmp.newFolder("ref"))
        Seed.populate(reference, whistle = false, inFlight = true)

        target.importer().restore(ByteArrayInputStream(golden()), key()) {}

        for (table in ExportScope.TABLES.map { it.name }) {
            val expected = reference.dump(table)
            val actual = target.dump(table)
            if (table == "messages" || table == "message_recipients") {
                assertEquals("row count of $table", expected.size, actual.size)
            } else if (table != "attachments") {
                assertEquals("rows of $table", expected, actual)
            }
        }
        val items = target.dump("attachments").associate { it["id"] to it["transfer_state"] }
        assertEquals(mapOf("att-1" to "AVAILABLE", "att-upl-file" to "ENCRYPTED", "att-dl" to "REMOTE"), items)
        assertEquals(setOf("$ME#key-1", "$ME#key-2", "did:peer:me-g#key-1", "did:peer:invite#key-1"), target.navia.keys("secret"))
        assertEquals("me-signing", target.navia.text("secret", "$ME#key-1"))
        assertEquals(prefs.strings["language_code"], target.prefs.written?.strings?.get("language_code"))
        assertEquals(target.now, target.epoch.value)
        assertArrayEquals(ByteArray(3000) { (it % 251).toByte() }, target.attachmentFiles()["11111111-1111.nyxb"])
        reference.close()
    }

    @Test
    fun `should export the bytes the earlier build exported`() = runTest {
        val out = ByteArrayOutputStream()
        source.exporter().export(out, key(), true) {}

        assertArrayEquals(plain(golden(), source), plain(out.toByteArray(), source))
    }
}
