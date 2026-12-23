package com.nyx.nyxchat.domain.onboarding.usecase

import com.nyx.nyxchat.constants.AppConstants
import com.nyx.nyxchat.domain.repository.OnboardingRepository
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.mockito.Mock
import org.mockito.MockitoAnnotations
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever

/**
 * Unit tests for SaveUserProfileUseCase - profile data validation and storage
 *
 * These tests focus on BUSINESS LOGIC for user profile setup:
 * 1. Valid profile data acceptance and storage
 * 2. Display name validation (required, length limits)
 * 3. Optional avatar handling
 * 4. Data sanitization (trim whitespace)
 * 5. Storage error handling and recovery
 */
class SaveUserProfileUseCaseTest {
    @Mock
    private lateinit var onboardingRepository: OnboardingRepository

    private lateinit var saveUserProfileUseCase: SaveUserProfileUseCase

    @Before
    fun setup() {
        MockitoAnnotations.openMocks(this)
        saveUserProfileUseCase = SaveUserProfileUseCase(
            onboardingRepository = onboardingRepository,
        )
    }

    @Test
    fun `valid profile with display name and avatar saves successfully`() = runTest {
        // Given - User provides complete profile information
        val params = SaveUserProfileUseCase.Params(
            displayName = "John Doe",
            avatar = "https://example.com/avatar.jpg",
        )

        // When - Saving user profile
        val result = saveUserProfileUseCase(params)

        // Then - Should save successfully
        assertTrue("Complete profile should save successfully", result is SaveUserProfileUseCase.Result.Success)

        // Verify data stored correctly
        verify(onboardingRepository).setDisplayName("John Doe")
        verify(onboardingRepository).setAvatar("https://example.com/avatar.jpg")
    }

    @Test
    fun `valid profile with display name only saves successfully`() = runTest {
        // Given - User provides only required display name
        val params = SaveUserProfileUseCase.Params(
            displayName = "Jane Smith",
            avatar = null, // Optional field
        )

        // When - Saving user profile
        val result = saveUserProfileUseCase(params)

        // Then - Should save successfully without avatar
        assertTrue("Profile without avatar should save", result is SaveUserProfileUseCase.Result.Success)

        verify(onboardingRepository).setDisplayName("Jane Smith")
        verify(onboardingRepository, org.mockito.kotlin.never()).setAvatar(org.mockito.kotlin.any())
    }

    @Test
    fun `display name with extra whitespace is trimmed before saving`() = runTest {
        // Given - User enters display name with extra spaces
        val params = SaveUserProfileUseCase.Params(
            displayName = "  John Doe  ",
            avatar = null,
        )

        // When - Saving user profile
        val result = saveUserProfileUseCase(params)

        // Then - Should trim and save clean data
        assertTrue("Whitespace should be trimmed successfully", result is SaveUserProfileUseCase.Result.Success)

        // Verify trimmed name was saved
        verify(onboardingRepository).setDisplayName("John Doe")
    }

    @Test
    fun `empty display name prevents profile saving`() = runTest {
        // Given - User provides empty display name
        val params = SaveUserProfileUseCase.Params(
            displayName = "",
            avatar = "https://example.com/avatar.jpg",
        )

        // When - Attempting to save profile
        val result = saveUserProfileUseCase(params)

        // Then - Should fail validation
        assertTrue("Empty display name should fail", result is SaveUserProfileUseCase.Result.Error)
        assertEquals("Display name cannot be empty", (result as SaveUserProfileUseCase.Result.Error).message)

        // Should not attempt to save invalid data
        verify(onboardingRepository, org.mockito.kotlin.never()).setDisplayName(org.mockito.kotlin.any())
        verify(onboardingRepository, org.mockito.kotlin.never()).setAvatar(org.mockito.kotlin.any())
    }

    @Test
    fun `blank display name (spaces only) prevents profile saving`() = runTest {
        // Given - User provides only whitespace
        val params = SaveUserProfileUseCase.Params(
            displayName = "   ",
            avatar = null,
        )

        // When - Attempting to save profile
        val result = saveUserProfileUseCase(params)

        // Then - Should fail validation
        assertTrue("Blank display name should fail", result is SaveUserProfileUseCase.Result.Error)
        assertEquals("Display name cannot be empty", (result as SaveUserProfileUseCase.Result.Error).message)

        // Should not save blank data
        verify(onboardingRepository, org.mockito.kotlin.never()).setDisplayName(org.mockito.kotlin.any())
    }

    @Test
    fun `display name exceeding length limit is rejected`() = runTest {
        // Given - User provides display name that's too long (one over the limit)
        val longName = "A".repeat(AppConstants.Validation.MAX_DISPLAY_NAME_LENGTH + 1)
        val params = SaveUserProfileUseCase.Params(
            displayName = longName,
            avatar = null,
        )

        // When - Attempting to save profile
        val result = saveUserProfileUseCase(params)

        // Then - Should fail validation
        assertTrue("Long display name should fail", result is SaveUserProfileUseCase.Result.Error)
        assertEquals("Display name is too long", (result as SaveUserProfileUseCase.Result.Error).message)

        verify(onboardingRepository, org.mockito.kotlin.never()).setDisplayName(org.mockito.kotlin.any())
    }

    @Test
    fun `display name at maximum length limit is accepted`() = runTest {
        // Given - User provides display name exactly at limit
        val maxLengthName = "A".repeat(AppConstants.Validation.MAX_DISPLAY_NAME_LENGTH)
        val params = SaveUserProfileUseCase.Params(
            displayName = maxLengthName,
            avatar = null,
        )

        // When - Saving user profile
        val result = saveUserProfileUseCase(params)

        // Then - Should save successfully
        assertTrue("Max length display name should save", result is SaveUserProfileUseCase.Result.Success)
        verify(onboardingRepository).setDisplayName(maxLengthName)
    }

    @Test
    fun `repository storage error is handled gracefully`() = runTest {
        // Given - Valid profile data but repository fails
        val params = SaveUserProfileUseCase.Params(
            displayName = "John Doe",
            avatar = null,
        )

        whenever(onboardingRepository.setDisplayName("John Doe"))
            .thenThrow(RuntimeException("Database connection failed"))

        // When - Attempting to save profile
        val result = saveUserProfileUseCase(params)

        // Then - Should report storage error
        assertTrue("Storage error should be handled", result is SaveUserProfileUseCase.Result.Error)
        assertEquals("Database connection failed", (result as SaveUserProfileUseCase.Result.Error).message)
    }

    @Test
    fun `avatar storage error is handled gracefully`() = runTest {
        // Given - Valid profile data but avatar storage fails
        val params = SaveUserProfileUseCase.Params(
            displayName = "John Doe",
            avatar = "https://example.com/avatar.jpg",
        )

        // Display name saves successfully but avatar fails
        whenever(onboardingRepository.setAvatar("https://example.com/avatar.jpg"))
            .thenThrow(RuntimeException("Avatar upload failed"))

        // When - Saving profile
        val result = saveUserProfileUseCase(params)

        // Then - Should report avatar error
        assertTrue("Avatar error should be handled", result is SaveUserProfileUseCase.Result.Error)
        assertEquals("Avatar upload failed", (result as SaveUserProfileUseCase.Result.Error).message)
    }

    @Test
    fun `unknown error provides fallback message`() = runTest {
        // Given - Exception with no message
        val params = SaveUserProfileUseCase.Params(
            displayName = "John Doe",
            avatar = null,
        )

        whenever(onboardingRepository.setDisplayName("John Doe"))
            .thenThrow(RuntimeException()) // No message

        // When - Saving profile
        val result = saveUserProfileUseCase(params)

        // Then - Should provide fallback error message
        assertTrue("Unknown error should be handled", result is SaveUserProfileUseCase.Result.Error)
        assertEquals("Failed to save user profile", (result as SaveUserProfileUseCase.Result.Error).message)
    }

    @Test
    fun `business logic validation covers edge cases`() = runTest {
        // Given - Edge case: single character name
        val params = SaveUserProfileUseCase.Params(
            displayName = "A",
            avatar = null,
        )

        // When - Saving minimal valid profile
        val result = saveUserProfileUseCase(params)

        // Then - Should accept minimal valid input
        assertTrue("Single character name should be valid", result is SaveUserProfileUseCase.Result.Success)
        verify(onboardingRepository).setDisplayName("A")
    }
}
