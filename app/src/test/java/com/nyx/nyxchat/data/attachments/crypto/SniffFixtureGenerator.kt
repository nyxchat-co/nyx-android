package com.nyx.nyxchat.data.attachments.crypto

import com.google.gson.GsonBuilder
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.nyx.nyxchat.data.attachments.crypto.TestZip.DATA_DESCRIPTOR
import com.nyx.nyxchat.data.attachments.crypto.TestZip.DEFLATED
import com.nyx.nyxchat.data.attachments.crypto.TestZip.STORED
import com.nyx.nyxchat.data.attachments.crypto.TestZip.ascii
import com.nyx.nyxchat.data.attachments.crypto.TestZip.deflated
import com.nyx.nyxchat.data.attachments.crypto.TestZip.entry
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/**
 * Writes `sniff_fixture.json`, the ZIP container vectors of `docs/protocols/attachments.md`, "On the device".
 *
 * It runs only when the environment variable [OUTPUT_VARIABLE] names the file to write, so CI
 * (which never sets it) skips it and only ever checks the committed file. Regenerate from the
 * repository root with:
 *
 * ```
 * NYX_SNIFF_FIXTURE_OUT="$PWD/app/src/test/resources/sniff_fixture.json" \
 *   ./gradlew :app:testDebugUnitTest --tests '*SniffFixtureGenerator*' --rerun
 * ```
 *
 * (`--rerun` because the variable is not a task input, so a cached test result would otherwise
 * stand in for the run.) Every head is built by [TestZip], with zero times and CRCs, so the output
 * is deterministic, and [SniffFixtureTest] checks that the committed file is exactly what this
 * writes. The file is the cross-implementation contract, so any change to it has to be committed
 * to the organisation gateway (`tests/fixtures/sniff_fixture.json`) in the same step, and its new SHA-256
 * written into [SniffFixtureTest] and `docs/protocols/attachments.md`.
 *
 * Every expected media type is written out here by hand, never asked of the production
 * [MediaSniffer].
 */
class SniffFixtureGenerator {

    @Test
    fun `writes the fixture when NYX_SNIFF_FIXTURE_OUT names the output file`() {
        val output = System.getenv(OUTPUT_VARIABLE)
        assumeTrue("$OUTPUT_VARIABLE is not set; the committed fixture stays as it is", !output.isNullOrBlank())

        File(output!!).writeBytes(generate().toByteArray(Charsets.UTF_8))
    }

    /** One vector: [head] sniffs as [expected], by the §6.12 rule named [rule]. */
    class Case(val name: String, val rule: String, val head: ByteArray, val expected: String)

    companion object {
        const val OUTPUT_VARIABLE = "NYX_SNIFF_FIXTURE_OUT"

        /** How many bytes of the head a sniffer reads (§6.12, "the first 4 KiB"). */
        const val HEAD_SIZE = 4_096

        private const val ODT = "application/vnd.oasis.opendocument.text"
        private const val ODS = "application/vnd.oasis.opendocument.spreadsheet"
        private const val ODP = "application/vnd.oasis.opendocument.presentation"
        private const val ODG = "application/vnd.oasis.opendocument.graphics"
        private const val EPUB = "application/epub+zip"
        private const val APK = "application/vnd.android.package-archive"
        private const val JAR = "application/java-archive"
        private const val DOCX = "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
        private const val XLSX = "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
        private const val PPTX = "application/vnd.openxmlformats-officedocument.presentationml.presentation"
        private const val OOXML = "application/vnd.openxmlformats-officedocument"
        private const val ZIP = "application/zip"

        private const val RULE_APP = "app"
        private const val RULE_MIMETYPE = "mimetype"
        private const val RULE_JAVA = "java"
        private const val RULE_OPC = "opc"
        private const val RULE_ZIP = "zip"
        private const val RULE_HEAD = "head"

        /** The §6.12 rules, in the order they decide. */
        val RULES: Map<String, String> = linkedMapOf(
            RULE_APP to "An entry named AndroidManifest.xml or classes*.dex (classes.dex, classes2.dex and so on) at the root makes it $APK, whatever else is there.",
            RULE_MIMETYPE to "Otherwise a first entry named mimetype decides alone. Stored (method 0), with content exactly $ODT, $ODS, $ODP, $ODG or $EPUB, it is that type; deflated, holding anything else, or cut off by the head, it is $ZIP. Its META-INF/ and OPC entries count for nothing.",
            RULE_JAVA to "Otherwise an entry under META-INF/ makes it $JAR.",
            RULE_OPC to "Failing that, an OPC entry ([Content_Types].xml, or a name under _rels/, docProps/ or customXml/) makes it an OOXML document: $DOCX, $XLSX or $PPTX when exactly one of the part folders word/, xl/ and ppt/ appears, and $OOXML when none does.",
            RULE_ZIP to "Anything else is $ZIP: an archive whose part folders disagree, names that only resemble an app's, and a head that starts with an end-of-central-directory record.",
            RULE_HEAD to "Only the local file headers in the first head_size bytes count. The walk follows each entry's compressed size, scans for the next local header signature when the size is in a data descriptor (general-purpose bit 3) or is 0xFFFFFFFF (ZIP64), and stops at a header that does not fit the head.",
        )

        /** A 9-byte extended-timestamp extra field. */
        private val TIMESTAMP_EXTRA = byteArrayOf(0x55, 0x54, 0x05, 0x00, 0x01, 0x00, 0x00, 0x00, 0x00)

        /** Stand-in data of every entry but the filler below: nothing reads it. */
        private fun part(): ByteArray = deflated(32)

        /** A stored entry that fills the head, so whatever follows it lies past the head. */
        private val HEAD_FILLER = ByteArray(HEAD_SIZE)

        val CASES: List<Case> = listOf(
            Case("odt", RULE_MIMETYPE, odf(ODT), ODT),
            Case("ods", RULE_MIMETYPE, odf(ODS), ODS),
            Case("odp", RULE_MIMETYPE, odf(ODP), ODP),
            Case("odg", RULE_MIMETYPE, odf(ODG), ODG),
            Case("epub", RULE_MIMETYPE, entry("mimetype", ascii(EPUB), STORED) + entry("META-INF/container.xml", part()) + entry("OEBPS/content.opf", part()), EPUB),
            Case("odt_mimetype_after_extra_field", RULE_MIMETYPE, entry("mimetype", ascii(ODT), STORED, extra = TIMESTAMP_EXTRA) + entry("content.xml", part()), ODT),
            Case("odt_with_opc_entries", RULE_MIMETYPE, entry("mimetype", ascii(ODT), STORED) + entry("[Content_Types].xml", part()) + entry("META-INF/manifest.xml", part()), ODT),
            Case("mimetype_unknown_type", RULE_MIMETYPE, odf("application/x-krita"), ZIP),
            Case("mimetype_odf_template", RULE_MIMETYPE, odf("application/vnd.oasis.opendocument.text-template"), ZIP),
            Case("mimetype_trailing_newline", RULE_MIMETYPE, odf("$ODT\n"), ZIP),
            Case("mimetype_deflated", RULE_MIMETYPE, odf(ODT, method = DEFLATED), ZIP),
            Case("mimetype_cut_off", RULE_MIMETYPE, odf(ODT).copyOf(30 + "mimetype".length + ODT.length - 1), ZIP),
            Case(
                "mimetype_then_java_entries",
                RULE_MIMETYPE,
                entry("mimetype", ascii(JAR), STORED) + entry("META-INF/MANIFEST.MF", part()) + entry("com/nyx/Main.class", part()),
                ZIP,
            ),
            Case(
                "mimetype_then_opc_entries",
                RULE_MIMETYPE,
                entry("mimetype", ascii("application/x-krita"), STORED) + entry("[Content_Types].xml", part()) + entry("word/document.xml", part()),
                ZIP,
            ),
            Case("apk", RULE_APP, entry("AndroidManifest.xml", part()) + entry("classes.dex", part()) + entry("resources.arsc", part(), STORED), APK),
            Case(
                "apk_signature_first",
                RULE_APP,
                entry("META-INF/MANIFEST.MF", part()) + entry("META-INF/CERT.RSA", part()) + entry("AndroidManifest.xml", part()),
                APK,
            ),
            Case("apk_second_dex_only", RULE_APP, entry("res/layout/main.xml", part()) + entry("classes2.dex", part()), APK),
            Case(
                "apk_with_opc_entries",
                RULE_APP,
                entry("[Content_Types].xml", part()) + entry("AndroidManifest.xml", part()) + entry("word/document.xml", part()),
                APK,
            ),
            Case(
                "apk_behind_deflated_mimetype",
                RULE_APP,
                entry("mimetype", ascii(ODT), DEFLATED) + entry("AndroidManifest.xml", part()) + entry("classes.dex", part()),
                APK,
            ),
            Case(
                "apk_behind_unknown_mimetype",
                RULE_APP,
                entry("mimetype", ascii("application/x-krita"), STORED) + entry("META-INF/MANIFEST.MF", part()) + entry("classes.dex", part()),
                APK,
            ),
            Case(
                "apk_behind_odt_mimetype",
                RULE_APP,
                entry("mimetype", ascii(ODT), STORED) + entry("content.xml", part()) + entry("AndroidManifest.xml", part()),
                APK,
            ),
            Case("jar", RULE_JAVA, entry("META-INF/MANIFEST.MF", part()) + entry("com/nyx/Main.class", part()), JAR),
            Case(
                "jar_with_opc_entries",
                RULE_JAVA,
                entry("[Content_Types].xml", part()) + entry("META-INF/MANIFEST.MF", part()) + entry("xl/workbook.xml", part()),
                JAR,
            ),
            Case("docx", RULE_OPC, entry("[Content_Types].xml", part()) + entry("_rels/.rels", part()) + entry("word/document.xml", part()), DOCX),
            Case(
                "xlsx_docprops_first",
                RULE_OPC,
                entry("docProps/app.xml", part()) + entry("docProps/core.xml", part()) + entry("xl/workbook.xml", part()) + entry("[Content_Types].xml", part()),
                XLSX,
            ),
            Case("pptx", RULE_OPC, entry("[Content_Types].xml", part()) + entry("_rels/.rels", part()) + entry("ppt/presentation.xml", part()), PPTX),
            Case("ooxml_custom_xml_only", RULE_OPC, entry("customXml/item1.xml", part()) + entry("media/image1.png", part(), STORED), OOXML),
            Case(
                "docx_rels_first_data_descriptors",
                RULE_HEAD,
                listOf("_rels/.rels", "docProps/core.xml", "word/document.xml", "[Content_Types].xml").fold(ByteArray(0)) { head, name ->
                    head + entry(name, part(), flags = DATA_DESCRIPTOR)
                },
                DOCX,
            ),
            Case("docx_zip64_size", RULE_HEAD, entry("[Content_Types].xml", part(), compressedSize = 0xFFFF_FFFFL) + entry("word/document.xml", part()), DOCX),
            Case(
                "ooxml_part_past_head",
                RULE_HEAD,
                entry("[Content_Types].xml", part()) + entry("docProps/thumbnail.jpeg", HEAD_FILLER, STORED) + entry("word/document.xml", part()),
                OOXML,
            ),
            Case(
                "apk_entries_past_head_behind_opc",
                RULE_HEAD,
                entry("[Content_Types].xml", part()) + entry("assets/padding.bin", HEAD_FILLER, STORED) + entry("AndroidManifest.xml", part()) + entry("classes.dex", part()),
                OOXML,
            ),
            Case(
                "apk_entries_past_head_behind_mimetype",
                RULE_HEAD,
                entry("mimetype", ascii(ODT), STORED) + entry("assets/padding.bin", HEAD_FILLER, STORED) + entry("classes.dex", part()),
                ODT,
            ),
            Case("name_longer_than_head", RULE_HEAD, withFirstNameLength(entry("[Content_Types].xml", part()), 0xFFFF), ZIP),
            Case(
                "opc_part_folders_disagree",
                RULE_ZIP,
                entry("[Content_Types].xml", part()) + entry("word/document.xml", part()) + entry("xl/workbook.xml", part()),
                ZIP,
            ),
            Case("plain_archive", RULE_ZIP, entry("photos/beach.jpg", part()) + entry("notes.txt", part()), ZIP),
            Case("word_folder_without_opc", RULE_ZIP, entry("word/notes.txt", part()) + entry("word/draft.txt", part()), ZIP),
            Case(
                "app_lookalike_names",
                RULE_ZIP,
                entry("classesX.dex", part()) + entry("assets/classes.dex", part()) + entry("AndroidManifest.xml.bak", part()),
                ZIP,
            ),
            Case("end_of_central_directory", RULE_ZIP, byteArrayOf(0x50, 0x4B, 0x05, 0x06) + ByteArray(18), ZIP),
        )

        fun generate(): String {
            val root = JsonObject().apply {
                addProperty("spec", "nyx-android attachments.md §6.12, ZIP containers")
                addProperty("generator", "nyx-android app/src/test/java/com/nyx/nyxchat/data/attachments/crypto/SniffFixtureGenerator.kt")
                addProperty("head_size", HEAD_SIZE)
                add("notes", notes())
                add("rules", JsonObject().apply { RULES.forEach { (name, text) -> addProperty(name, text) } })
                add(
                    "cases",
                    JsonArray().apply {
                        CASES.forEach { case ->
                            add(
                                JsonObject().apply {
                                    addProperty("name", case.name)
                                    addProperty("rule", case.rule)
                                    addProperty("head_hex", NyxBlobReference.hex(case.head))
                                    addProperty("expected_media_type", case.expected)
                                },
                            )
                        }
                    },
                )
            }
            return GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create().toJson(root) + "\n"
        }

        private fun notes(): JsonArray = JsonArray().apply {
            add("Each case is the start of a decrypted attachment, head_hex, and the media type a sniffer must give it, expected_media_type. rule names the rule that decides the case (see rules, which apply in the order listed).")
            add("A sniffer reads at most the first head_size bytes and inflates nothing. A head_hex longer than head_size holds entries past the head, which must not count.")
            add("Entry data is stand-in bytes and every CRC-32 is zero, so a sniffer that inflates or checks a CRC fails these cases.")
            add("$OOXML is an OPC package whose head names no word/, xl/ or ppt/ part. It is the prefix the three OOXML document types share, not a registered type.")
        }

        /** [head] with the name length of its first local header set to [length]. */
        private fun withFirstNameLength(head: ByteArray, length: Int): ByteArray = head.copyOf().also {
            it[26] = length.toByte()
            it[27] = (length shr 8).toByte()
        }

        /** An ODF-style archive: a first entry `mimetype` holding [mimetype], then content and a manifest. */
        private fun odf(mimetype: String, method: Int = STORED): ByteArray = entry("mimetype", ascii(mimetype), method) + entry("content.xml", part()) + entry("META-INF/manifest.xml", part())
    }
}
