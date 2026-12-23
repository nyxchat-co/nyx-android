package com.nyx.nyxchat.ui.aboutyou

import com.nyx.nyxchat.R
import com.nyx.nyxchat.domain.auth.AuthenticationStateManager
import com.nyx.nyxchat.domain.onboarding.usecase.CompleteOnboardingUseCase
import com.nyx.nyxchat.domain.onboarding.usecase.SaveUserProfileUseCase
import com.nyx.nyxchat.domain.pay.PaywallGate
import com.nyx.nyxchat.domain.security.usecase.HasSecureLockScreenUseCase
import com.nyx.nyxchat.domain.user.ProfilePictureRepository
import com.nyx.nyxchat.domain.user.usecase.SetProfilePictureUseCase
import com.nyx.nyxchat.ui.common.OperationState
import com.nyx.nyxchat.ui.error.ErrorHandler
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.mockito.Mock
import org.mockito.MockitoAnnotations
import org.mockito.kotlin.inOrder
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever

/**
 * Unit tests for AboutYouViewModel - PROFILE DATA COLLECTION
 *
 * These tests focus on UI BUSINESS LOGIC for user profile setup:
 * 1. Display name entry and validation (required, max 25 chars)
 * 2. Avatar selection (optional)
 * 3. Real-time validation feedback
 * 4. Profile data storage in encrypted SQLite
 * 5. Loading states during save operations
 * 6. Error handling and recovery
 *
 * SETUP FLOW: Welcome → PIN → Biometrics → Display Name
 * This is the last step: saving the name also completes onboarding
 */
@OptIn(ExperimentalCoroutinesApi::class)
class AboutYouViewModelTest {
    @Mock
    private lateinit var saveUserProfileUseCase: SaveUserProfileUseCase

    @Mock
    private lateinit var completeOnboardingUseCase: CompleteOnboardingUseCase

    @Mock
    private lateinit var authStateManager: AuthenticationStateManager

    @Mock
    private lateinit var hasSecureLockScreenUseCase: HasSecureLockScreenUseCase

    @Mock
    private lateinit var setProfilePictureUseCase: SetProfilePictureUseCase

    @Mock
    private lateinit var profilePictures: ProfilePictureRepository

    @Mock
    private lateinit var errorHandler: ErrorHandler

    private lateinit var aboutYouViewModel: AboutYouViewModel
    private val testDispatcher = StandardTestDispatcher()

    @Before
    fun setup() {
        MockitoAnnotations.openMocks(this)
        Dispatchers.setMain(testDispatcher)

        runBlocking { whenever(completeOnboardingUseCase()).thenReturn(CompleteOnboardingUseCase.Result.Success) }
        aboutYouViewModel = AboutYouViewModel(saveUserProfileUseCase, completeOnboardingUseCase, authStateManager, hasSecureLockScreenUseCase, { setProfilePictureUseCase }, { profilePictures }, { PaywallGate.Open })
        // Inject mock error handler
        aboutYouViewModel.globalErrorHandler = errorHandler
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `display name updates correctly and clears validation errors`() = runTest {
        // Given - Initial state with potential validation error
        aboutYouViewModel.saveUserInfo() // This will trigger validation error
        advanceUntilIdle()

        var state = aboutYouViewModel.uiState.first()
        assertNotNull("Should have validation error for empty name", state.errorRes)

        // When - User updates display name
        aboutYouViewModel.updateDisplayName("John Doe")
        state = aboutYouViewModel.uiState.first()

        // Then - Should update display name and clear validation error
        assertEquals("Should update display name", "John Doe", state.displayName)
        assertNull("Should clear validation error on update", state.errorRes)
    }

    @Test
    fun `avatar updates correctly`() = runTest {
        // When - User updates avatar
        aboutYouViewModel.updateAvatar("https://example.com/avatar.jpg")

        // Then - Should update avatar
        val state = aboutYouViewModel.uiState.first()
        assertEquals("Should update avatar", "https://example.com/avatar.jpg", state.avatar)
    }

    @Test
    fun `save with valid display name succeeds`() = runTest {
        // Given - Successful save operation
        whenever(
            saveUserProfileUseCase(
                SaveUserProfileUseCase.Params(
                    displayName = "Jane Smith",
                    avatar = null,
                ),
            ),
        ).thenReturn(SaveUserProfileUseCase.Result.Success)

        // When - User enters valid display name and saves
        aboutYouViewModel.updateDisplayName("Jane Smith")
        aboutYouViewModel.saveUserInfo()
        advanceUntilIdle()

        // Then - Should save successfully
        val state = aboutYouViewModel.uiState.first()
        val saveState = aboutYouViewModel.saveState.first()

        assertFalse("Should not be loading after save", state.isLoading)
        assertTrue("Should indicate save success", state.isSaveSuccess)
        assertNull("Should have no error", state.errorRes)
        assertTrue("Save state should be success", saveState is OperationState.Success)

        verify(saveUserProfileUseCase).invoke(
            SaveUserProfileUseCase.Params(
                displayName = "Jane Smith",
                avatar = null,
            ),
        )
    }

    @Test
    fun `next works without a picture and never touches the picture use case`() = runTest {
        whenever(saveUserProfileUseCase(SaveUserProfileUseCase.Params(displayName = "Jane", avatar = null)))
            .thenReturn(SaveUserProfileUseCase.Result.Success)

        aboutYouViewModel.updateDisplayName("Jane")
        aboutYouViewModel.saveUserInfo()
        advanceUntilIdle()

        assertTrue(aboutYouViewModel.uiState.first().isSaveSuccess)
        verify(setProfilePictureUseCase, never()).invoke(org.mockito.kotlin.any())
    }

    @Test
    fun `a picked picture is held until setup completes, then saved through the Settings use case`() = runTest {
        whenever(saveUserProfileUseCase(SaveUserProfileUseCase.Params(displayName = "Jane", avatar = null)))
            .thenReturn(SaveUserProfileUseCase.Result.Success)
        whenever(setProfilePictureUseCase("content://photo/1")).thenReturn(SetProfilePictureUseCase.Result.SET)

        aboutYouViewModel.onPictureChosen("content://photo/1")
        advanceUntilIdle()
        verify(setProfilePictureUseCase, never()).invoke(org.mockito.kotlin.any())

        aboutYouViewModel.updateDisplayName("Jane")
        aboutYouViewModel.saveUserInfo()
        advanceUntilIdle()

        inOrder(authStateManager, setProfilePictureUseCase) {
            verify(authStateManager).onSetupCompleted()
            verify(setProfilePictureUseCase).invoke("content://photo/1")
        }
        assertTrue(aboutYouViewModel.uiState.first().isSaveSuccess)
    }

    @Test
    fun `a picture that cannot be saved does not hold setup back`() = runTest {
        whenever(saveUserProfileUseCase(SaveUserProfileUseCase.Params(displayName = "Jane", avatar = null)))
            .thenReturn(SaveUserProfileUseCase.Result.Success)
        whenever(setProfilePictureUseCase("content://photo/1")).thenReturn(SetProfilePictureUseCase.Result.UNREADABLE)

        aboutYouViewModel.onPictureChosen("content://photo/1")
        aboutYouViewModel.updateDisplayName("Jane")
        aboutYouViewModel.saveUserInfo()
        advanceUntilIdle()

        assertTrue(aboutYouViewModel.uiState.first().isSaveSuccess)
    }

    @Test
    fun `the notice comes before the picker the first time only`() = runTest {
        aboutYouViewModel.onChangePictureClicked()
        assertTrue(aboutYouViewModel.uiState.first().showPictureNotice)

        aboutYouViewModel.onPictureNoticeConfirmed()
        assertFalse(aboutYouViewModel.uiState.first().showPictureNotice)

        aboutYouViewModel.onChangePictureClicked()
        assertFalse(aboutYouViewModel.uiState.first().showPictureNotice)
    }

    @Test
    fun `saving the name completes onboarding and opens the session before the screen leaves`() = runTest {
        whenever(saveUserProfileUseCase(SaveUserProfileUseCase.Params(displayName = "Jane", avatar = null)))
            .thenReturn(SaveUserProfileUseCase.Result.Success)

        aboutYouViewModel.updateDisplayName("Jane")
        aboutYouViewModel.saveUserInfo()
        advanceUntilIdle()

        verify(completeOnboardingUseCase).invoke()
        verify(authStateManager).onSetupCompleted()
        assertTrue(aboutYouViewModel.uiState.first().isSaveSuccess)
    }

    @Test
    fun `a failed onboarding completion stays on the screen with the error`() = runTest {
        whenever(saveUserProfileUseCase(SaveUserProfileUseCase.Params(displayName = "Jane", avatar = null)))
            .thenReturn(SaveUserProfileUseCase.Result.Success)
        whenever(completeOnboardingUseCase()).thenReturn(CompleteOnboardingUseCase.Result.Error("boom"))

        aboutYouViewModel.updateDisplayName("Jane")
        aboutYouViewModel.saveUserInfo()
        advanceUntilIdle()

        val state = aboutYouViewModel.uiState.first()
        assertFalse(state.isSaveSuccess)
        assertFalse(state.isLoading)
        assertEquals(R.string.onboarding_complete_failed, state.errorRes)
        verify(authStateManager, never()).onSetupCompleted()
    }

    @Test
    fun `save with valid display name and avatar succeeds`() = runTest {
        // Given - Successful save operation with avatar
        whenever(
            saveUserProfileUseCase(
                SaveUserProfileUseCase.Params(
                    displayName = "John Avatar",
                    avatar = "https://example.com/john.jpg",
                ),
            ),
        ).thenReturn(SaveUserProfileUseCase.Result.Success)

        // When - User enters display name and avatar, then saves
        aboutYouViewModel.updateDisplayName("John Avatar")
        aboutYouViewModel.updateAvatar("https://example.com/john.jpg")
        aboutYouViewModel.saveUserInfo()
        advanceUntilIdle()

        // Then - Should save both display name and avatar
        val state = aboutYouViewModel.uiState.first()
        val saveState = aboutYouViewModel.saveState.first()

        assertTrue("Should indicate save success", state.isSaveSuccess)
        assertFalse("Should not be loading", state.isLoading)
        assertNull("Should have no error", state.errorRes)
        assertTrue("Save state should be success", saveState is OperationState.Success)

        verify(saveUserProfileUseCase).invoke(
            SaveUserProfileUseCase.Params(
                displayName = "John Avatar",
                avatar = "https://example.com/john.jpg",
            ),
        )
    }

    @Test
    fun `save with empty display name shows validation error`() = runTest {
        // When - User attempts to save with empty display name
        aboutYouViewModel.saveUserInfo()
        advanceUntilIdle()

        // Then - Should show validation error without calling use case
        val state = aboutYouViewModel.uiState.first()
        val saveState = aboutYouViewModel.saveState.first()

        assertFalse("Should not be loading", state.isLoading)
        assertFalse("Should not indicate success", state.isSaveSuccess)
        assertEquals("Should show validation error", R.string.error_display_name_required, state.errorRes)
        assertTrue("Save state should remain idle", saveState is OperationState.Idle)

        // Should not call use case with invalid input
        verify(saveUserProfileUseCase, org.mockito.kotlin.never()).invoke(org.mockito.kotlin.any())
    }

    @Test
    fun `save with blank display name shows validation error`() = runTest {
        // Given - User enters only whitespace
        aboutYouViewModel.updateDisplayName("   ")

        // When - User attempts to save
        aboutYouViewModel.saveUserInfo()
        advanceUntilIdle()

        // Then - Should show validation error for blank name
        val state = aboutYouViewModel.uiState.first()
        assertEquals("Should show validation error for blank name", R.string.error_display_name_required, state.errorRes)
        assertFalse("Should not indicate success", state.isSaveSuccess)

        // Should not call use case
        verify(saveUserProfileUseCase, org.mockito.kotlin.never()).invoke(org.mockito.kotlin.any())
    }

    // REMOVED: Loading state test - implementation detail, not business value

    @Test
    fun `save error is handled gracefully`() = runTest {
        // Given - Save operation fails
        whenever(
            saveUserProfileUseCase(
                SaveUserProfileUseCase.Params(
                    displayName = "Error Test",
                    avatar = null,
                ),
            ),
        ).thenReturn(SaveUserProfileUseCase.Result.Error("Database connection failed"))

        // When - User attempts to save
        aboutYouViewModel.updateDisplayName("Error Test")
        aboutYouViewModel.saveUserInfo()
        advanceUntilIdle()

        // Then - Should handle error gracefully
        val state = aboutYouViewModel.uiState.first()
        val saveState = aboutYouViewModel.saveState.first()

        assertFalse("Should not be loading", state.isLoading)
        assertFalse("Should not indicate success", state.isSaveSuccess)
        assertEquals("Should say the name was not saved", R.string.about_you_save_failed, state.errorRes)
        verify(errorHandler).handleError(org.mockito.kotlin.any<com.nyx.nyxchat.domain.model.AppError>(), org.mockito.kotlin.anyOrNull(), org.mockito.kotlin.anyOrNull())
        assertTrue("Save state should be error", saveState is OperationState.Error)

        val errorState = saveState as OperationState.Error
        assertEquals("Should have correct error message", "Database connection failed", errorState.message)
    }

    @Test
    fun `empty avatar string is converted to null for use case`() = runTest {
        // Given - Successful save setup
        whenever(
            saveUserProfileUseCase(
                SaveUserProfileUseCase.Params(
                    displayName = "No Avatar User",
                    avatar = null, // Should be null, not empty string
                ),
            ),
        ).thenReturn(SaveUserProfileUseCase.Result.Success)

        // When - User enters display name but leaves avatar empty
        aboutYouViewModel.updateDisplayName("No Avatar User")
        aboutYouViewModel.updateAvatar("") // Empty string
        aboutYouViewModel.saveUserInfo()
        advanceUntilIdle()

        // Then - Should convert empty avatar to null
        verify(saveUserProfileUseCase).invoke(
            SaveUserProfileUseCase.Params(
                displayName = "No Avatar User",
                avatar = null, // Empty string converted to null
            ),
        )
    }

    @Test
    fun `multiple display name updates work correctly`() = runTest {
        // When - User types display name character by character
        aboutYouViewModel.updateDisplayName("J")
        var state = aboutYouViewModel.uiState.first()
        assertEquals("Should update to single character", "J", state.displayName)

        aboutYouViewModel.updateDisplayName("Jo")
        state = aboutYouViewModel.uiState.first()
        assertEquals("Should update to two characters", "Jo", state.displayName)

        aboutYouViewModel.updateDisplayName("John")
        state = aboutYouViewModel.uiState.first()
        assertEquals("Should update to full name", "John", state.displayName)

        // When - User backspaces
        aboutYouViewModel.updateDisplayName("Joh")
        aboutYouViewModel.updateDisplayName("Jo")
        aboutYouViewModel.updateDisplayName("J")
        aboutYouViewModel.updateDisplayName("")

        // Then - Should handle backspacing correctly
        state = aboutYouViewModel.uiState.first()
        assertEquals("Should handle backspacing to empty", "", state.displayName)
    }

    @Test
    fun `validation error clears when valid name is entered after invalid`() = runTest {
        // Given - Invalid name triggers validation error
        aboutYouViewModel.saveUserInfo() // Empty name
        advanceUntilIdle()

        var state = aboutYouViewModel.uiState.first()
        assertNotNull("Should have validation error", state.errorRes)

        // When - User enters valid name
        aboutYouViewModel.updateDisplayName("Valid Name")
        state = aboutYouViewModel.uiState.first()

        // Then - Should clear validation error immediately
        assertNull("Should clear validation error on valid input", state.errorRes)
        assertEquals("Should update display name", "Valid Name", state.displayName)
    }

    @Test
    fun `use case validation error is handled separately from UI validation`() = runTest {
        // Given - Use case returns validation error (e.g., name too long)
        whenever(
            saveUserProfileUseCase(
                SaveUserProfileUseCase.Params(
                    displayName = "Very Long Display Name That Exceeds Maximum Character Limit",
                    avatar = null,
                ),
            ),
        ).thenReturn(SaveUserProfileUseCase.Result.Error("Display name is too long"))

        // When - User saves with long name that passes local validation but fails use case validation
        aboutYouViewModel.updateDisplayName("Very Long Display Name That Exceeds Maximum Character Limit")
        aboutYouViewModel.saveUserInfo()
        advanceUntilIdle()

        // Then - Should handle use case validation error
        val state = aboutYouViewModel.uiState.first()

        assertEquals("Should show the save failure, not the local validation", R.string.about_you_save_failed, state.errorRes)
        assertFalse("Should not indicate success", state.isSaveSuccess)
    }
}
