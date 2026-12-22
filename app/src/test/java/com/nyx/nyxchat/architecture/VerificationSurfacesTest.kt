package com.nyx.nyxchat.architecture

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Where contact verification shows, as a ratchet over the main sources. A verified chat is marked
 * in the contact sheet and nowhere else, and nothing in the app says that a contact's identity
 * changed: verification binds the two pairwise DIDs, and a restore starts a chat over silently.
 */
class VerificationSurfacesTest {

    private val appRoot: File = LayerSources.layerRoots("").first().parentFile.let { generateSequence(it) { dir -> dir.parentFile }.first { File(it, "build.gradle.kts").isFile } }

    private fun sourcesOf(layer: String) = LayerSources.sources(layer).map { it to LayerSources.blankComments(it.readText()) }

    @Test
    fun `should show the verified mark in the contact sheet only`() {
        val users = sourcesOf("ui").filter { (_, text) -> "contact_info_verified" in text }.map { it.first.name }

        assertEquals(listOf("ContactInfoSheet.kt"), users)
    }

    @Test
    fun `should read the raw verified state of a chat from no screen`() {
        val readers = sourcesOf("ui")
            .filter { (_, text) -> Regex("""\bverifiedVia\b""").containsMatchIn(text) }
            .map { it.first.name }

        assertEquals("no screen reads the raw state", emptyList<String>(), readers)
    }

    @Test
    fun `should say nothing of an identity or a key that changed`() {
        val phrases = Regex("""ik_changed|identity[ _-]?changed|key[ _-]?changed|safety[ _-]?number|identity_key_changed""", RegexOption.IGNORE_CASE)
        val inCode = listOf("ui", "domain", "data").flatMap { layer ->
            sourcesOf(layer).filter { (_, text) -> phrases.containsMatchIn(text) }.map { it.first.name }
        }
        val inStrings = File(appRoot, "src/main/res").walkTopDown()
            .filter { it.isFile && it.extension == "xml" && it.name.startsWith("strings") }
            .filter { phrases.containsMatchIn(it.readText()) }
            .map { it.path }
            .toList()

        assertEquals("code that names a changed identity: $inCode", emptyList<String>(), inCode)
        assertEquals("strings that name a changed identity: $inStrings", emptyList<String>(), inStrings)
    }

    @Test
    fun `should keep a key out of the verification fingerprints`() {
        val source = LayerSources.blankComments(LayerSources.file("domain/control/ContactFingerprint.kt").readText())

        assertTrue("the fingerprint is of the DID", source.contains("NyxContact/v1"))
        assertTrue("no identity key enters it", !Regex("""\bik\b|identityKey|IdentityKey""").containsMatchIn(source))
    }
}
