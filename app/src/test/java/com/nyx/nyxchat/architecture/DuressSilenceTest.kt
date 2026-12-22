package com.nyx.nyxchat.architecture

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Source ratchets for the duress erase, read as text so they run on the plain JVM: it leaves no log
 * line and no marker, makes no network call of its own, and the login has no branch for it.
 */
class DuressSilenceTest {

    private fun code(path: String): String = LayerSources.blankComments(LayerSources.file(path).readText())

    private val loggerCall = Regex("""\bLogger\b|\blogger\b|\bLog\.[a-z]\(|println\(|Timber""")

    @Test
    fun `the duress erase, the presence check and the device traces write no log line`() {
        listOf("domain/security/DuressWipe.kt", "data/security/AndroidDeviceTraces.kt", "domain/security/PresenceCheck.kt").forEach { path ->
            assertFalse("$path logs", loggerCall.containsMatchIn(code(path)))
        }
    }

    @Test
    fun `the duress erase never logs out, removes no push registration and leaves no erased note`() {
        val erase = code("domain/security/DuressWipe.kt")

        assertFalse(erase.contains("onLogout"))
        assertFalse(erase.contains("RemovePushRegistration"))
        assertFalse(erase.contains("ErasedNoticeStore"))
        assertFalse(erase.contains("WipeMarker"))
        assertFalse(Regex("""Firebase|FirebaseMessaging|FirebaseInstallations""").containsMatchIn(erase))
    }

    @Test
    fun `the duress erase takes no session lock of its own`() {
        val erase = code("domain/security/DuressWipe.kt")

        assertFalse(erase.contains("sessionMutex"))
        assertFalse(erase.contains("Mutex"))
    }

    @Test
    fun `the login screen has no branch for the duress PIN`() {
        val offenders = LayerSources.sources("ui/login").filter { it.extension == "kt" }
            .filter { code(LayerSources.relativePath(it)).contains("duress", ignoreCase = true) }
            .map { it.name }.toList()

        assertEquals(emptyList<String>(), offenders)
    }

    @Test
    fun `no screen but the duress PIN screen and the settings row knows the duress response`() {
        val offenders = LayerSources.sources("ui").filter { it.extension == "kt" }
            .filter { code(LayerSources.relativePath(it)).contains("DuressResponse") }
            .map { it.name }.toList()

        assertEquals(emptyList<String>(), offenders)
    }

    @Test
    fun `the repository reaches the response only through dagger Lazy, so no PIN screen builds the erase`() {
        val repository = code("data/repository/SecurityRepositoryImpl.kt")

        assertTrue(repository.contains("duressResponse: Lazy<DuressResponse>"))
        assertTrue(repository.contains("import dagger.Lazy"))
    }
}
