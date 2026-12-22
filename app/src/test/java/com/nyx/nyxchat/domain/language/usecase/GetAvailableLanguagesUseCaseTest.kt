package com.nyx.nyxchat.domain.language.usecase

import com.nyx.nyxchat.domain.model.Language
import com.nyx.nyxchat.domain.repository.LanguageRepository
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.mockito.Mock
import org.mockito.MockitoAnnotations
import org.mockito.kotlin.whenever

/**
 * Unit tests for GetAvailableLanguagesUseCase - LANGUAGE SELECTION CORE LOGIC
 *
 * Tests focus on BUSINESS OUTCOMES:
 * 1. Available languages are retrieved correctly
 * 2. Current language selection state is properly marked
 * 3. Error handling for repository failures
 * 4. Language selection state consistency
 */
class GetAvailableLanguagesUseCaseTest {

    @Mock
    private lateinit var languageRepository: LanguageRepository

    private lateinit var useCase: GetAvailableLanguagesUseCase

    private val sampleLanguages = listOf(
        Language(code = "en", displayName = "English", isSelected = false),
        Language(code = "es", displayName = "Español", isSelected = false),
        Language(code = "fr", displayName = "Français", isSelected = false),
    )

    @Before
    fun setup() {
        MockitoAnnotations.openMocks(this)
        useCase = GetAvailableLanguagesUseCase(languageRepository)
    }

    @Test
    fun `successful operation returns available languages with current selection marked`() = runTest {
        // Given - Repository has available languages and current selection
        whenever(languageRepository.getAvailableLanguages()).thenReturn(sampleLanguages)
        whenever(languageRepository.getCurrentLanguage()).thenReturn(
            Language(code = "es", displayName = "Español", isSelected = true),
        )

        // When - Getting available languages
        val result = useCase()

        // Then - Should return success with correct selection state
        assertTrue("Should succeed", result is GetAvailableLanguagesUseCase.Result.Success)
        result as GetAvailableLanguagesUseCase.Result.Success

        assertEquals("Should return all languages", 3, result.languages.size)

        val english = result.languages.find { it.code == "en" }
        val spanish = result.languages.find { it.code == "es" }
        val french = result.languages.find { it.code == "fr" }

        assertNotNull("Should have English", english)
        assertNotNull("Should have Spanish", spanish)
        assertNotNull("Should have French", french)

        assertFalse("English should not be selected", english!!.isSelected)
        assertTrue("Spanish should be selected", spanish!!.isSelected)
        assertFalse("French should not be selected", french!!.isSelected)
    }

    @Test
    fun `empty language list is handled correctly`() = runTest {
        // Given - Repository returns empty language list
        whenever(languageRepository.getAvailableLanguages()).thenReturn(emptyList())
        whenever(languageRepository.getCurrentLanguage()).thenReturn(
            Language(code = "en", displayName = "English", isSelected = true),
        )

        // When - Getting available languages
        val result = useCase()

        // Then - Should return empty success result
        assertTrue("Should succeed with empty list", result is GetAvailableLanguagesUseCase.Result.Success)
        result as GetAvailableLanguagesUseCase.Result.Success

        assertTrue("Should return empty list", result.languages.isEmpty())
    }

    @Test
    fun `current language not in available list does not crash`() = runTest {
        // Given - Current language is not in available languages (edge case)
        whenever(languageRepository.getAvailableLanguages()).thenReturn(sampleLanguages)
        whenever(languageRepository.getCurrentLanguage()).thenReturn(
            Language(code = "de", displayName = "Deutsch", isSelected = true), // Not in available list
        )

        // When - Getting available languages
        val result = useCase()

        // Then - Should succeed with no languages selected
        assertTrue("Should succeed", result is GetAvailableLanguagesUseCase.Result.Success)
        result as GetAvailableLanguagesUseCase.Result.Success

        assertEquals("Should return all languages", 3, result.languages.size)
        assertTrue("No languages should be selected", result.languages.none { it.isSelected })
    }

    @Test
    fun `repository exception returns error result`() = runTest {
        // Given - Repository throws exception when getting available languages
        whenever(languageRepository.getAvailableLanguages()).thenThrow(
            RuntimeException("Database connection failed"),
        )

        // When - Getting available languages
        val result = useCase()

        // Then - Should return error result
        assertTrue("Should return error", result is GetAvailableLanguagesUseCase.Result.Error)
        result as GetAvailableLanguagesUseCase.Result.Error

        assertEquals("Should include error message", "Database connection failed", result.message)
    }

    @Test
    fun `current language repository exception returns error result`() = runTest {
        // Given - Available languages succeed but current language fails
        whenever(languageRepository.getAvailableLanguages()).thenReturn(sampleLanguages)
        whenever(languageRepository.getCurrentLanguage()).thenThrow(
            RuntimeException("Preferences access denied"),
        )

        // When - Getting available languages
        val result = useCase()

        // Then - Should return error result
        assertTrue("Should return error", result is GetAvailableLanguagesUseCase.Result.Error)
        result as GetAvailableLanguagesUseCase.Result.Error

        assertEquals("Should include error message", "Preferences access denied", result.message)
    }

    @Test
    fun `null exception message provides fallback error`() = runTest {
        // Given - Repository throws exception with null message
        whenever(languageRepository.getAvailableLanguages()).thenThrow(
            RuntimeException(null as String?),
        )

        // When - Getting available languages
        val result = useCase()

        // Then - Should return error with fallback message
        assertTrue("Should return error", result is GetAvailableLanguagesUseCase.Result.Error)
        result as GetAvailableLanguagesUseCase.Result.Error

        assertEquals("Should provide fallback message", "Failed to get available languages", result.message)
    }
}
