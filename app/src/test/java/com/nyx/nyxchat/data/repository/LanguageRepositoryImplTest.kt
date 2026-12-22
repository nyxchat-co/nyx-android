package com.nyx.nyxchat.data.repository

import com.nyx.nyxchat.data.local.preferences.UserPreferencesInterface
import com.nyx.nyxchat.data.localization.LocaleManagerInterface
import com.nyx.nyxchat.domain.model.Language
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.mockito.Mock
import org.mockito.MockitoAnnotations
import org.mockito.kotlin.any
import org.mockito.kotlin.doThrow
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever

/**
 * Unit tests for LanguageRepositoryImpl - LANGUAGE PERSISTENCE & LOCALE MANAGEMENT
 *
 * Tests focus on BUSINESS OUTCOMES:
 * 1. Available languages are provided correctly
 * 2. Current language retrieval with proper fallbacks
 * 3. Language setting with validation and persistence
 * 4. Error handling and recovery mechanisms
 */
class LanguageRepositoryImplTest {

    @Mock
    private lateinit var userPreferences: UserPreferencesInterface

    @Mock
    private lateinit var localeManager: LocaleManagerInterface

    private lateinit var repository: LanguageRepositoryImpl

    // Expected supported languages (from repository implementation)
    private val expectedLanguages = listOf(
        Language(code = "sr", displayName = "Srpski"),
        Language(code = "ru", displayName = "Русский"),
        Language(code = "en", displayName = "English"),
        Language(code = "es", displayName = "Español"),
        Language(code = "fr", displayName = "Français"),
        Language(code = "de", displayName = "Deutsch"),
        Language(code = "it", displayName = "Italiano"),
        Language(code = "pt", displayName = "Português"),
        Language(code = "zh", displayName = "中文"),
        Language(code = "ja", displayName = "日本語"),
        Language(code = "ko", displayName = "한국어"),
        Language(code = "ar", displayName = "العربية"),
        Language(code = "fa", displayName = "فارسی"),
    )

    @Before
    fun setup() {
        MockitoAnnotations.openMocks(this)
        repository = LanguageRepositoryImpl(userPreferences, localeManager)
    }

    @Test
    fun `getAvailableLanguages returns complete supported language list`() = runTest {
        // When - Getting available languages
        val result = repository.getAvailableLanguages()

        // Then - Should return all supported languages
        assertEquals("Should return correct number of languages", expectedLanguages.size, result.size)

        // Verify all expected languages are present
        expectedLanguages.forEach { expectedLang ->
            val foundLang = result.find { it.code == expectedLang.code }
            assertNotNull("Should contain ${expectedLang.code}", foundLang)
            assertEquals(
                "Should have correct display name for ${expectedLang.code}",
                expectedLang.displayName,
                foundLang!!.displayName,
            )
        }
    }

    @Test
    fun `setCurrentLanguage succeeds for valid supported language`() = runTest {
        // Given - Valid supported language code
        val languageCode = "fr"

        // When - Setting current language
        repository.setCurrentLanguage(languageCode)

        // Then - Should save preference and update locale
        verify(userPreferences).saveLanguageCode(languageCode)
        verify(localeManager).setAppLocale(languageCode)
    }

    @Test
    fun `setCurrentLanguage validates all supported languages`() = runTest {
        // Given - All supported language codes
        val supportedCodes = listOf("sr", "ru", "en", "es", "fr", "de", "it", "pt", "zh", "ja", "ko", "ar", "fa")

        supportedCodes.forEach { code ->
            // When - Setting each supported language
            repository.setCurrentLanguage(code)

            // Then - Should succeed for each
            verify(userPreferences).saveLanguageCode(code)
            verify(localeManager).setAppLocale(code)
        }
    }

    @Test
    fun `setCurrentLanguage throws exception for unsupported language`() = runTest {
        // Given - Unsupported language code
        val unsupportedCode = "xyz"

        // When & Then - Setting unsupported language should throw
        try {
            repository.setCurrentLanguage(unsupportedCode)
            fail("Should have thrown IllegalArgumentException")
        } catch (e: IllegalArgumentException) {
            assertTrue(
                "Should include error message about unsupported code",
                e.message?.contains("Unsupported language code: xyz") == true,
            )
        }

        // Should not save preference or update locale
        verify(userPreferences, never()).saveLanguageCode(any())
        verify(localeManager, never()).setAppLocale(any())
    }

    @Test
    fun `setCurrentLanguage handles preference save failure gracefully`() = runTest {
        // Given - Valid language but preferences save fails
        val languageCode = "es"
        doThrow(RuntimeException("Preferences write failed")).whenever(userPreferences).saveLanguageCode(languageCode)

        // When & Then - Should propagate exception
        try {
            repository.setCurrentLanguage(languageCode)
            fail("Should have thrown RuntimeException")
        } catch (e: RuntimeException) {
            assertEquals("Preferences write failed", e.message)
        }

        // Should attempt to save preference (which fails)
        verify(userPreferences).saveLanguageCode(languageCode)
    }

    @Test
    fun `setCurrentLanguage handles locale manager failure gracefully`() = runTest {
        // Given - Valid language but locale manager fails
        val languageCode = "de"
        doThrow(RuntimeException("Locale update failed")).whenever(localeManager).setAppLocale(languageCode)

        // When & Then - Should propagate exception
        try {
            repository.setCurrentLanguage(languageCode)
            fail("Should have thrown RuntimeException")
        } catch (e: RuntimeException) {
            assertEquals("Locale update failed", e.message)
        }

        // Should save preference first (before failure)
        verify(userPreferences).saveLanguageCode(languageCode)
        // Should attempt locale update (which fails)
        verify(localeManager).setAppLocale(languageCode)
    }

    @Test
    fun `setCurrentLanguage does not fallback for validation errors`() = runTest {
        // Given - Invalid language code (validation error)
        val invalidCode = "invalid"

        // When & Then - Should throw validation error without attempting persistence
        try {
            repository.setCurrentLanguage(invalidCode)
            fail("Should have thrown IllegalArgumentException")
        } catch (e: IllegalArgumentException) {
            assertTrue(
                "Should be validation error",
                e.message?.contains("Unsupported language code") == true,
            )
        }

        // Should not attempt any persistence
        verify(userPreferences, never()).saveLanguageCode(any())
        verify(localeManager, never()).setAppLocale(any())
    }

    @Test
    fun `getCurrentLanguage works correctly after setCurrentLanguage`() = runTest {
        // Given - Set a specific language
        val targetLanguage = "ko"
        repository.setCurrentLanguage(targetLanguage)

        // Given - Preferences now returns the set language
        whenever(userPreferences.getLanguageCode()).thenReturn(targetLanguage)

        // When - Getting current language
        val result = repository.getCurrentLanguage()

        // Then - Should return the language that was set
        assertEquals("Should return the language that was set", targetLanguage, result.code)
        assertEquals("Should return correct display name", "한국어", result.displayName)
    }

    @Test
    fun `repository handles edge case language codes correctly`() = runTest {
        // Given - Edge case valid language codes
        val edgeCases = listOf("zh", "ja", "ko", "ar", "fa") // Non-Latin scripts

        edgeCases.forEach { code ->
            // When - Setting edge case language
            repository.setCurrentLanguage(code)

            // Then - Should handle correctly
            verify(userPreferences).saveLanguageCode(code)
            verify(localeManager).setAppLocale(code)
        }
    }

    @Test
    fun `repository maintains language list consistency`() = runTest {
        // When - Getting available languages multiple times
        val firstCall = repository.getAvailableLanguages()
        val secondCall = repository.getAvailableLanguages()

        // Then - Should return identical lists
        assertEquals("Should return consistent language lists", firstCall.size, secondCall.size)
        firstCall.zip(secondCall).forEach { (first, second) ->
            assertEquals("Language codes should be identical", first.code, second.code)
            assertEquals("Display names should be identical", first.displayName, second.displayName)
        }
    }

    @Test
    fun `getCurrentLanguage returns the saved language, else English when none or an unsupported one is saved`() = runTest {
        listOf(
            Triple("es", "es", "Español"),
            Triple(null, "en", "English"),
            Triple("xyz", "en", "English"),
        ).forEach { (saved, code, displayName) ->
            whenever(userPreferences.getLanguageCode()).thenReturn(saved)

            val result = repository.getCurrentLanguage()

            assertEquals("saved=$saved", code, result.code)
            assertEquals("saved=$saved", displayName, result.displayName)
            assertFalse("saved=$saved", result.isSelected)
        }
    }
}
