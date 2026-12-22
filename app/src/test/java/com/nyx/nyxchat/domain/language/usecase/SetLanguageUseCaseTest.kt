package com.nyx.nyxchat.domain.language.usecase

import com.nyx.nyxchat.domain.repository.LanguageRepository
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.mockito.Mock
import org.mockito.MockitoAnnotations
import org.mockito.kotlin.doThrow
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever

/**
 * Unit tests for SetLanguageUseCase - LANGUAGE CHANGE CORE LOGIC
 *
 * Tests focus on BUSINESS OUTCOMES:
 * 1. Valid language codes are set successfully
 * 2. Invalid input is rejected with clear errors
 * 3. Repository failures are handled gracefully
 * 4. Language changes are persisted correctly
 */
class SetLanguageUseCaseTest {

    @Mock
    private lateinit var languageRepository: LanguageRepository

    private lateinit var useCase: SetLanguageUseCase

    @Before
    fun setup() {
        MockitoAnnotations.openMocks(this)
        useCase = SetLanguageUseCase(languageRepository)
    }

    @Test
    fun `repository exception returns error result`() = runTest {
        // Given - Repository throws exception when setting language
        val params = SetLanguageUseCase.Params(languageCode = "fr")
        doThrow(RuntimeException("Preferences write failed")).whenever(languageRepository).setCurrentLanguage("fr")

        // When - Setting language
        val result = useCase(params)

        // Then - Should return error result
        assertTrue("Should return error", result is SetLanguageUseCase.Result.Error)
        result as SetLanguageUseCase.Result.Error

        assertEquals("Should include error message", "Preferences write failed", result.message)
        verify(languageRepository).setCurrentLanguage("fr")
    }

    @Test
    fun `null exception message provides fallback error`() = runTest {
        // Given - Repository throws exception with null message
        val params = SetLanguageUseCase.Params(languageCode = "de")
        doThrow(RuntimeException(null as String?)).whenever(languageRepository).setCurrentLanguage("de")

        // When - Setting language
        val result = useCase(params)

        // Then - Should return error with fallback message
        assertTrue("Should return error", result is SetLanguageUseCase.Result.Error)
        result as SetLanguageUseCase.Result.Error

        assertEquals("Should provide fallback message", "Failed to set language", result.message)
        verify(languageRepository).setCurrentLanguage("de")
    }

    @Test
    fun `any non-blank code is passed to the repository exactly as given`() = runTest {
        // Case, region and unknown codes are the repository's to judge
        val codes = listOf("es", "sr", "EN", "Es", "en-US", "zh-CN", "xyz")

        codes.forEach { code ->
            assertTrue(code, useCase(SetLanguageUseCase.Params(languageCode = code)) is SetLanguageUseCase.Result.Success)
            verify(languageRepository).setCurrentLanguage(code)
        }
    }

    @Test
    fun `an empty or blank code is refused and never reaches the repository`() = runTest {
        listOf("", "   ").forEach { code ->
            val result = useCase(SetLanguageUseCase.Params(languageCode = code))

            assertEquals("'$code'", "Language code cannot be empty", (result as? SetLanguageUseCase.Result.Error)?.message)
        }

        verify(languageRepository, org.mockito.kotlin.never()).setCurrentLanguage(org.mockito.kotlin.any())
    }
}
