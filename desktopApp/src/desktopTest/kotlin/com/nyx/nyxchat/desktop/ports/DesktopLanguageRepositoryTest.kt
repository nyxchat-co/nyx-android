package com.nyx.nyxchat.desktop.ports

import com.nyx.nyxchat.desktop.security.FakeDeviceSecretStore
import com.nyx.nyxchat.desktop.testComponent
import com.nyx.nyxchat.ui.platform.ProcessLocale
import com.nyx.nyxchat.ui.platform.formatShortDateWithYear
import com.nyx.nyxchat.utils.PlatformContext
import java.nio.file.Files
import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.runBlocking

class DesktopLanguageRepositoryTest {
    private val computer = ProcessLocale.computer
    private val computerFormats = ProcessLocale.computerFormats
    private val root = Files.createTempDirectory("nyx-language").toFile()
    private val secrets = FakeDeviceSecretStore()

    /** Two languages of the app that the computer does not speak. */
    private val foreign = listOf("fr", "de", "it").filter { it != computer.language }

    @AfterTest
    fun tearDown() {
        startProcess()
        root.deleteRecursively()
    }

    private fun startProcess() {
        Locale.setDefault(computer)
        Locale.setDefault(Locale.Category.FORMAT, computerFormats)
    }

    private fun today() = formatShortDateWithYear(PlatformContext(Locale.ENGLISH), MARCH)

    @Test
    fun `dates follow a language picked while the app runs`() = runBlocking {
        val languages = testComponent(root, secrets).languages
        for (code in foreign + "sr") {
            languages.setCurrentLanguage(code)

            assertEquals(code, Locale.getDefault().language)
            assertEquals(code, Locale.getDefault(Locale.Category.FORMAT).language)
        }
        assertEquals("Latn", Locale.getDefault().script)
        languages.setCurrentLanguage("de")
        assertEquals("12.03.2026", today())
        languages.setCurrentLanguage("fr")
        assertEquals("12 mars 2026", today())
    }

    @Test
    fun `the language picked keeps the computer's region`() = runBlocking {
        val languages = testComponent(root, secrets).languages

        languages.setCurrentLanguage(foreign.first())

        assertEquals(computerFormats.country, languages.current.country)
        assertEquals(computerFormats.country, Locale.getDefault(Locale.Category.FORMAT).country)
    }

    @Test
    fun `the language picked is there after a restart, before the PIN`() = runBlocking {
        val first = testComponent(root, secrets)
        first.languages.setCurrentLanguage(foreign.first())
        first.openFiles.closeAll()
        startProcess()

        val restarted = testComponent(root, secrets)

        assertEquals(foreign.first(), restarted.languages.current.language)
        assertEquals(foreign.first(), Locale.getDefault().language)
    }

    private companion object {
        val MARCH = LocalDate.of(2026, 3, 12).atTime(12, 0).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
    }
}
