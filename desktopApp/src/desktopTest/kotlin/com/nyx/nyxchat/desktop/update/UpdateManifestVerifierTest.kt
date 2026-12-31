package com.nyx.nyxchat.desktop.update

import com.nyx.nyxchat.data.directory.Ed25519Verifier
import org.json.JSONObject
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class UpdateManifestVerifierTest {
    private val updates = SignedUpdates()
    private val content = "an installer".toByteArray()
    private val now = Instant.parse("2027-01-02T00:00:00Z").toEpochMilli()

    private fun verify(body: ByteArray, running: Long = 100, announced: Long = 101, at: Long = now) = updates.verifier.verify(body, TEST_SYSTEM, running, announced, at)

    private fun entry(change: JSONObject.() -> Unit): JSONObject.() -> Unit = { getJSONObject("files").getJSONObject(TEST_SYSTEM).change() }

    @Test
    fun `a manifest of the pinned key names the file of this system`() {
        val manifest = verify(updates.manifest(content))

        assertEquals(UpdateManifest(101, "2.0.0", UpdateFile("Nyx-2.0.0-macos-arm64.zip", content.size.toLong(), sha256Of(content))), manifest)
    }

    @Test
    fun `a manifest that fails a check is refused for that reason`() {
        val signed = updates.manifest(content)
        val cases = listOf(
            "the signature does not verify" to { verify(String(signed).replace("2.0.0\"", "2.0.1\"").toByteArray()) },
            "the signing key is not trusted" to { verify(updates.manifest(content, keyId = "nyx-dir-test")) },
            "the signing key is not trusted" to { verify(updates.manifest(content, keyId = "nyx-upd-other")) },
            "the manifest is not signed" to { verify("""{"type":"nyx-desktop-update/1"}""".toByteArray()) },
            "the manifest is not a JSON object" to { verify("[1]".toByteArray()) },
            "the manifest is nested too deep" to { verify(("{\"a\":" + "[".repeat(MAX_MANIFEST_BYTES - 8)).toByteArray()) },
            "the manifest is too large" to { verify(updates.manifest(content) { put("note", "x".repeat(MAX_MANIFEST_BYTES)) }) },
            "the document is not an update manifest" to { verify(updates.manifest(content) { put("type", "nyx-directory/1") }) },
            "the build is not newer than this one" to { verify(signed, running = 101) },
            "the build is older than the announced one" to { verify(signed, announced = 102) },
            "the validity is out of range" to { verify(updates.manifest(content) { put("expires_at", "2027-07-01T00:00:00Z") }) },
            "the manifest has expired" to { verify(signed, at = Instant.parse("2027-07-02T00:00:00Z").toEpochMilli()) },
            "a timestamp is not valid" to { verify(updates.manifest(content) { put("expires_at", "2027-06-30") }) },
            "there is no file for this system" to { updates.verifier.verify(signed, "windows-x64", 100, 101, now) },
            "the file name is not allowed" to { verify(updates.manifest(content, name = "../Nyx.zip")) },
            "the file name is not allowed" to { verify(updates.manifest(content, name = "a/Nyx.zip")) },
            "the file name is not allowed" to { verify(updates.manifest(content, name = "..")) },
            "the file name is not allowed" to { verify(updates.manifest(content, name = "Nyx..zip")) },
            "the file name is not allowed" to { verify(updates.manifest(content, name = "desktop.json")) },
            "the file name is not allowed" to { verify(updates.manifest(content, name = "Nyx.zip.part")) },
            "the file size is out of range" to { verify(updates.manifest(content, change = entry { put("size", MAX_UPDATE_FILE_BYTES + 1) })) },
            "the file size is out of range" to { verify(updates.manifest(content, change = entry { put("size", 0) })) },
            "the file hash is not a SHA-256" to { verify(updates.manifest(content, change = entry { put("sha256", "ab") })) },
        )

        cases.forEachIndexed { row, (reason, check) ->
            assertEquals(reason, assertFailsWith<UpdateRejectedException>("row $row") { check() }.message, "row $row")
        }
    }

    /** `desktop-update/desktop.json` is the output of the mediator's `sign-directory desktop-update` under a key made for it. */
    @Test
    fun `the manifest the signing tool writes verifies`() {
        val anchors = UpdateTrustAnchors(mapOf(TEST_KEY_ID to "uyOCT__SG1GCw4a4t-VY_WXNLlcp-Cx1VI3LlMQC2mQ"))
        val body = checkNotNull(javaClass.getResourceAsStream("/update/desktop.json")).use { it.readBytes() }
        val windows = "nyx update fixture windows-x64\n".toByteArray()

        val manifest = UpdateManifestVerifier(anchors, Ed25519Verifier()).verify(body, "windows-x64", 100, 900_000, Instant.parse("2027-01-02T00:00:00Z").toEpochMilli())

        assertEquals(UpdateManifest(900_000, "99.0.0", UpdateFile("Nyx-99.0.0-windows-x64.msi", windows.size.toLong(), sha256Of(windows))), manifest)
    }
}
