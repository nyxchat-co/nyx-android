package com.nyx.nyxchat

import android.content.res.XmlResourceParser
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.xmlpull.v1.XmlPullParser

/**
 * Pins the two backup rule files the manifest names ([MergedManifestTest] checks the wiring): no app
 * data leaves the device through Auto Backup or a device-to-device transfer.
 *
 * `data_extraction_rules.xml` (API 31+) and `backup_rules.xml` (`full-backup-content`, API 30 and
 * below) each exclude every domain ([DOMAINS]), the whole of it, and include nothing. That keeps
 * the PIN hash, the encrypted database and Navia store, the Firebase Installation and push state,
 * and anything written to device-protected storage out of a cloud backup or a new handset.
 * `allowBackup="false"` alone does not cover a device-to-device transfer on API 31+.
 *
 * The files are read as the app packages them, through [android.content.res.Resources.getXml].
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestNyxChatApplication::class)
class BackupRulesTest {

    @Test
    fun `cloud backup excludes every domain and includes nothing`() {
        val rules = readRules(R.xml.data_extraction_rules)

        assertEquals(EVERY_DOMAIN_EXCLUDED, rules.getValue("cloud-backup"))
    }

    @Test
    fun `device transfer excludes every domain and includes nothing`() {
        val rules = readRules(R.xml.data_extraction_rules)

        assertEquals(EVERY_DOMAIN_EXCLUDED, rules.getValue("device-transfer"))
    }

    @Test
    fun `data extraction rules hold only the cloud-backup and device-transfer sections`() {
        val rules = readRules(R.xml.data_extraction_rules)

        assertEquals(setOf("cloud-backup", "device-transfer"), rules.keys)
    }

    @Test
    fun `full backup on API 30 and below excludes every domain and includes nothing`() {
        val rules = readRules(R.xml.backup_rules)

        assertEquals(setOf("full-backup-content"), rules.keys)
        assertEquals(EVERY_DOMAIN_EXCLUDED, rules.getValue("full-backup-content"))
    }

    /** One `<include>` or `<exclude>` line: its tag, `domain` and `path`. */
    private data class Rule(val tag: String, val domain: String?, val path: String?)

    /**
     * The rules of each section, keyed by the section's tag: `cloud-backup` and `device-transfer`
     * inside `<data-extraction-rules>`, or the `<full-backup-content>` root itself.
     */
    private fun readRules(resource: Int): Map<String, Set<Rule>> {
        val sections = linkedMapOf<String, MutableSet<Rule>>()
        val parser: XmlResourceParser = RuntimeEnvironment.getApplication().resources.getXml(resource)
        parser.use {
            var section: String? = null
            while (it.next() != XmlPullParser.END_DOCUMENT) {
                if (it.eventType != XmlPullParser.START_TAG) continue
                when (it.name) {
                    "data-extraction-rules" -> Unit
                    "include", "exclude" -> sections.getValue(checkNotNull(section) { "<${it.name}> outside a section" }) +=
                        Rule(it.name, it.getAttributeValue(null, "domain"), it.getAttributeValue(null, "path"))
                    else -> {
                        section = it.name
                        sections.getOrPut(it.name) { linkedSetOf() }
                    }
                }
            }
        }
        return sections
    }

    private companion object {
        /**
         * Every domain the platform's backup rule parser accepts (`FullBackup.getTokenForXmlDomain`):
         * credential-protected storage (`root`, `file`, `database`, `sharedpref`), `external`, and
         * device-protected storage (the `device_` four). Device-protected storage is a tree of its
         * own, which the credential-protected excludes do not reach, and each of its domains is
         * backed up in a pass of its own, so `device_root` does not cover the other three.
         */
        val DOMAINS = listOf(
            "root",
            "file",
            "database",
            "sharedpref",
            "external",
            "device_root",
            "device_file",
            "device_database",
            "device_sharedpref",
        )

        val EVERY_DOMAIN_EXCLUDED: Set<Rule> = DOMAINS.map { Rule("exclude", it, ".") }.toSet()
    }
}
