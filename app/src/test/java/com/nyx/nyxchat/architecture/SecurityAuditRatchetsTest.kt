package com.nyx.nyxchat.architecture

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Source ratchets for what the 2026-11 security audit removed or required, read as text so they
 * run on the plain JVM.
 */
class SecurityAuditRatchetsTest {

    private fun code(file: File) = LayerSources.blankComments(file.readText())

    private fun sources() = LayerSources.sources("").filter { it.extension == "kt" }

    @Test
    fun `should have no Google storage blob transport left in the code`() {
        val offenders = sources().filter { file ->
            Regex("""BlobTarget\.Gcs|BlobTransport\.GCS|gcsUploadUrl|gcsDownloadUrl|GCS_ORIGIN|STORAGE_CONFIG|BLOB_HOST_CONFIGS|googleapis\.com/(upload|nyx)""").containsMatchIn(code(file))
        }.map { it.name }

        assertEquals(emptyList<String>(), offenders)
    }

    @Test
    fun `should not ask a third party whether the network works`() {
        val offenders = sources().filter { file -> Regex("""(?<!play\.)google\.com|gstatic\.com|generate_204|connectivitycheck""").containsMatchIn(code(file)) }.map { it.name }

        assertEquals(emptyList<String>(), offenders)
    }

    @Test
    fun `should have no unpackMessage on the Navia repository, which returned plaintext to the caller`() {
        assertFalse(code(LayerSources.file("domain/repository/NaviaRepository.kt")).contains("unpackMessage"))
        assertFalse(code(LayerSources.file("data/repository/NaviaRepositoryImpl.kt")).contains("unpackMessage"))
    }

    @Test
    fun `should turn off the disk cache of the app image loader`() {
        assertTrue(code(LayerSources.file("NyxApplicationBase.kt")).contains(".diskCache(null)"))
    }

    @Test
    fun `should draw every whistle logo through OrgLogo, the pinned logo fetcher`() {
        val offenders = LayerSources.sources("ui").filter { it.extension == "kt" && it.name != "OrgLogoPicture.kt" }
            .filter { Regex("""OrgLogoRef""").containsMatchIn(code(it)) }.map { it.name }.toList()
        assertEquals(emptyList<String>(), offenders)
        assertTrue(code(LayerSources.file("ui/whistles/components/OrgLogoPicture.kt")).contains("OrgLogoRef"))
        assertTrue(code(LayerSources.file("ui/whistles/components/OrgLogo.kt")).contains("OrgLogoPicture("))
        assertTrue(code(LayerSources.file("ui/components/ChatMenuModal.kt")).contains("OrgLogo("))
        assertTrue(code(LayerSources.file("ui/components/MessageSearchResultItem.kt")).contains("OrgLogo("))
    }

    @Test
    fun `should hang the mediator host check on every release artifact task`() {
        val gradle = File("../androidApp/build.gradle.kts").readText()

        assertTrue(gradle.contains("""tasks.matching { it.name in releaseArtifactTasks }"""))
        listOf("", "Play", "Foss").forEach { flavour ->
            listOf("assemble${flavour}Release", "bundle${flavour}Release", "package${flavour}Release", "package${flavour}ReleaseBundle", "sign${flavour}ReleaseBundle").forEach {
                assertTrue(it, gradle.contains("\"$it\""))
            }
        }
    }

    @Test
    fun `should check the release host against the mediator config and find exactly one`() {
        val gradle = File("../androidApp/build.gradle.kts").readText()
        val regex = Regex(Regex("""Regex\(\"\"\"(MEDIATOR_CONFIG.*?)\"\"\"\)""").find(gradle)!!.groupValues[1])
        val config = LayerSources.file("data/network/security/CertificatePinningConfig.kt").readText()

        assertEquals(listOf("mediator.nyxchat.co"), regex.findAll(config).map { it.groupValues[1] }.toList())
    }

    @Test
    fun `should enforce pins with no date filter anywhere`() {
        val offenders = LayerSources.sources("data/network").filter { it.extension == "kt" }
            .filter { Regex("""getValidPins|activationDate|expirationDate|hasExpiringSoonPins""").containsMatchIn(code(it)) }.map { it.name }.toList()

        assertEquals(emptyList<String>(), offenders)
    }
}
