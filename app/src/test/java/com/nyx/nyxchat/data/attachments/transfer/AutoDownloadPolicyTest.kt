package com.nyx.nyxchat.data.attachments.transfer

import com.nyx.nyxchat.data.repository.AutoDownloadSettingsRepositoryImpl
import com.nyx.nyxchat.domain.attachment.model.AttachmentKind
import com.nyx.nyxchat.domain.attachment.model.AutoDownloadRule
import com.nyx.nyxchat.domain.model.ConversationType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * [AutoDownloadPolicy] against the table of `docs/protocols/attachments.md`, "On the device", the settings that change it, and
 * the per-sender cap of the attachments protocol ("Automatic downloads"): every cell, the 10 MiB image rule, metered
 * against unmetered, the cap of 50 per sender DID per UTC day, kept across a new process, and
 * whistle threads never.
 */
class AutoDownloadPolicyTest {

    private companion object {
        const val DAY = 86_400_000L
        const val TEN_MIB = 10L * 1024 * 1024
        const val SMALL = 483_328L
        const val SENDER = "did:peer:2.Ez6LSsender"
        const val OTHER_SENDER = "did:peer:2.Ez6LSother"
    }

    private var now = 20_000L * DAY + 5_000
    private val preferences = InMemoryAutoDownloadPreferences()
    private val policy = testAutoDownloadPolicy(preferences) { now }

    @Test
    fun `should hold every cell of the defaults table`() = runTest {
        val table = mapOf(
            (ConversationType.DIRECT to AttachmentKind.VOICE) to AutoDownloadRule.ALWAYS,
            (ConversationType.DIRECT to AttachmentKind.IMAGE) to AutoDownloadRule.ALWAYS,
            (ConversationType.DIRECT to AttachmentKind.VIDEO) to AutoDownloadRule.NEVER,
            (ConversationType.DIRECT to AttachmentKind.FILE) to AutoDownloadRule.NEVER,
            (ConversationType.GROUP to AttachmentKind.VOICE) to AutoDownloadRule.ALWAYS,
            (ConversationType.GROUP to AttachmentKind.IMAGE) to AutoDownloadRule.UNMETERED_ONLY,
            (ConversationType.GROUP to AttachmentKind.VIDEO) to AutoDownloadRule.NEVER,
            (ConversationType.GROUP to AttachmentKind.FILE) to AutoDownloadRule.NEVER,
            (ConversationType.WHISTLE to AttachmentKind.VOICE) to AutoDownloadRule.NEVER,
            (ConversationType.WHISTLE to AttachmentKind.IMAGE) to AutoDownloadRule.NEVER,
            (ConversationType.WHISTLE to AttachmentKind.VIDEO) to AutoDownloadRule.NEVER,
            (ConversationType.WHISTLE to AttachmentKind.FILE) to AutoDownloadRule.NEVER,
            // The note to self syncs to the account's other devices, so its attachments come down by themselves
            (ConversationType.NOTE_TO_SELF to AttachmentKind.VOICE) to AutoDownloadRule.ALWAYS,
            (ConversationType.NOTE_TO_SELF to AttachmentKind.IMAGE) to AutoDownloadRule.ALWAYS,
            (ConversationType.NOTE_TO_SELF to AttachmentKind.VIDEO) to AutoDownloadRule.ALWAYS,
            (ConversationType.NOTE_TO_SELF to AttachmentKind.FILE) to AutoDownloadRule.ALWAYS,
        )
        assertEquals("every conversation and kind is in the table", ConversationType.entries.size * AttachmentKind.entries.size, table.size)
        table.forEach { (cell, rule) ->
            assertEquals("$cell", rule, policy.rule(cell.first, cell.second, SMALL))
        }
    }

    @Test
    fun `should download a direct image of up to 10 MiB and leave a larger one to a tap`() = runTest {
        assertEquals(AutoDownloadRule.ALWAYS, policy.rule(ConversationType.DIRECT, AttachmentKind.IMAGE, TEN_MIB))
        assertEquals(AutoDownloadRule.NEVER, policy.rule(ConversationType.DIRECT, AttachmentKind.IMAGE, TEN_MIB + 1))
        // Measured by the padded size, which is what the download moves, not by the size a sender claims
        assertEquals(AutoDownloadRule.NEVER, policy.rule(ConversationType.DIRECT, AttachmentKind.IMAGE, 104_857_600))
    }

    @Test
    fun `should hold the 10 MiB rule to direct images only`() = runTest {
        assertEquals(AutoDownloadRule.ALWAYS, policy.rule(ConversationType.DIRECT, AttachmentKind.VOICE, TEN_MIB + 1))
        assertEquals(AutoDownloadRule.UNMETERED_ONLY, policy.rule(ConversationType.GROUP, AttachmentKind.IMAGE, TEN_MIB + 1))
    }

    @Test
    fun `should download always on any network, unmetered only on an unmetered one, and never without a tap`() = runTest {
        // Always
        assertEquals(AutoDownloadDecision.DOWNLOAD, decide(ConversationType.DIRECT, AttachmentKind.VOICE, DownloadNetwork.METERED))
        assertEquals(AutoDownloadDecision.DOWNLOAD, decide(ConversationType.DIRECT, AttachmentKind.IMAGE, DownloadNetwork.UNMETERED))
        // Unmetered only
        assertEquals(AutoDownloadDecision.WAIT, decide(ConversationType.GROUP, AttachmentKind.IMAGE, DownloadNetwork.METERED))
        assertEquals(AutoDownloadDecision.DOWNLOAD, decide(ConversationType.GROUP, AttachmentKind.IMAGE, DownloadNetwork.UNMETERED))
        // Never
        assertEquals(AutoDownloadDecision.TAP, decide(ConversationType.DIRECT, AttachmentKind.VIDEO, DownloadNetwork.UNMETERED))
        assertEquals(AutoDownloadDecision.TAP, decide(ConversationType.GROUP, AttachmentKind.FILE, DownloadNetwork.UNMETERED))
        // No network: nothing now, the next network decides
        assertEquals(AutoDownloadDecision.WAIT, decide(ConversationType.DIRECT, AttachmentKind.VOICE, DownloadNetwork.NONE))
    }

    @Test
    fun `should never download in a whistle thread, whatever the network`() = runTest {
        DownloadNetwork.entries.forEach { network ->
            AttachmentKind.entries.forEach { kind ->
                assertEquals("$kind on $network", AutoDownloadDecision.TAP, decide(ConversationType.WHISTLE, kind, network))
            }
        }
    }

    // the settings

    @Test
    fun `should decide by the settings once a cell is changed`() = runTest {
        // Given - voice in direct conversations on unmetered networks only, group images never, direct files always
        val settings = AutoDownloadSettingsRepositoryImpl(preferences, Dispatchers.Unconfined)
        settings.setRule(ConversationType.DIRECT, AttachmentKind.VOICE, AutoDownloadRule.UNMETERED_ONLY)
        settings.setRule(ConversationType.GROUP, AttachmentKind.IMAGE, AutoDownloadRule.NEVER)
        settings.setRule(ConversationType.DIRECT, AttachmentKind.FILE, AutoDownloadRule.ALWAYS)

        // When / Then
        assertEquals(AutoDownloadDecision.WAIT, decide(ConversationType.DIRECT, AttachmentKind.VOICE, DownloadNetwork.METERED))
        assertEquals(AutoDownloadDecision.DOWNLOAD, decide(ConversationType.DIRECT, AttachmentKind.VOICE, DownloadNetwork.UNMETERED))
        assertEquals(AutoDownloadDecision.TAP, decide(ConversationType.GROUP, AttachmentKind.IMAGE, DownloadNetwork.UNMETERED))
        assertEquals(AutoDownloadDecision.DOWNLOAD, decide(ConversationType.DIRECT, AttachmentKind.FILE, DownloadNetwork.METERED))
    }

    @Test
    fun `should keep the 10 MiB bound of a direct image whatever its setting`() = runTest {
        // Given
        AutoDownloadSettingsRepositoryImpl(preferences, Dispatchers.Unconfined).setRule(ConversationType.DIRECT, AttachmentKind.IMAGE, AutoDownloadRule.UNMETERED_ONLY)

        // When / Then
        assertEquals(AutoDownloadRule.UNMETERED_ONLY, policy.rule(ConversationType.DIRECT, AttachmentKind.IMAGE, TEN_MIB))
        assertEquals(AutoDownloadRule.NEVER, policy.rule(ConversationType.DIRECT, AttachmentKind.IMAGE, TEN_MIB + 1))
    }

    // the cap

    @Test
    fun `should download at most 50 a day from one sender and leave the rest to a tap`() = runTest {
        // When
        val decisions = List(51) { decide(ConversationType.DIRECT, AttachmentKind.VOICE, DownloadNetwork.UNMETERED) }

        // Then
        assertEquals(List(50) { AutoDownloadDecision.DOWNLOAD }, decisions.take(50))
        assertEquals(AutoDownloadDecision.TAP, decisions.last())
    }

    @Test
    fun `should keep the day's count in a new process`() = runTest {
        // Given - 30 today, then the process dies
        repeat(30) { decide(ConversationType.DIRECT, AttachmentKind.VOICE, DownloadNetwork.UNMETERED) }

        // When - a new process on the same day, over what was stored
        val restarted = testAutoDownloadPolicy(preferences) { now }
        val decisions = List(21) { restarted.decide(ConversationType.DIRECT, AttachmentKind.VOICE, SMALL, DownloadNetwork.UNMETERED, SENDER) }

        // Then - 20 more, not 50
        assertEquals(List(20) { AutoDownloadDecision.DOWNLOAD }, decisions.take(20))
        assertEquals(AutoDownloadDecision.TAP, decisions.last())
    }

    @Test
    fun `should count each sender DID on its own`() = runTest {
        // Given
        repeat(50) { decide(ConversationType.GROUP, AttachmentKind.VOICE, DownloadNetwork.METERED) }

        // When / Then
        assertEquals(AutoDownloadDecision.TAP, decide(ConversationType.GROUP, AttachmentKind.VOICE, DownloadNetwork.METERED))
        assertEquals(AutoDownloadDecision.DOWNLOAD, decide(ConversationType.GROUP, AttachmentKind.VOICE, DownloadNetwork.METERED, OTHER_SENDER))
    }

    @Test
    fun `should start each sender's count again on the next UTC day`() = runTest {
        // Given - the cap reached a second before midnight UTC
        now = 20_001L * DAY - 1_000
        repeat(50) { decide(ConversationType.DIRECT, AttachmentKind.VOICE, DownloadNetwork.METERED) }
        assertEquals(AutoDownloadDecision.TAP, decide(ConversationType.DIRECT, AttachmentKind.VOICE, DownloadNetwork.METERED))

        // When
        now = 20_001L * DAY

        // Then
        assertEquals(AutoDownloadDecision.DOWNLOAD, decide(ConversationType.DIRECT, AttachmentKind.VOICE, DownloadNetwork.METERED))
    }

    @Test
    fun `should count only what it lets download`() = runTest {
        // Given - waits and taps cost nothing
        repeat(60) { decide(ConversationType.GROUP, AttachmentKind.IMAGE, DownloadNetwork.METERED) }
        repeat(60) { decide(ConversationType.DIRECT, AttachmentKind.VIDEO, DownloadNetwork.UNMETERED) }

        // When / Then
        assertEquals(AutoDownloadDecision.DOWNLOAD, decide(ConversationType.DIRECT, AttachmentKind.VOICE, DownloadNetwork.METERED))
    }

    private suspend fun decide(conversation: ConversationType, kind: AttachmentKind, network: DownloadNetwork, sender: String = SENDER) = policy.decide(conversation, kind, SMALL, network, sender)
}
