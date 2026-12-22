package com.nyx.nyxchat.ui.whistles.start

import androidx.lifecycle.SavedStateHandle
import com.nyx.nyxchat.domain.model.AppError
import com.nyx.nyxchat.domain.model.Result
import com.nyx.nyxchat.domain.websocket.model.UpdateRequired
import com.nyx.nyxchat.domain.websocket.usecase.ObserveUpdateRequiredUseCase
import com.nyx.nyxchat.domain.whistle.model.OrgDirectory
import com.nyx.nyxchat.domain.whistle.model.Organization
import com.nyx.nyxchat.domain.whistle.usecase.ObserveOrgDirectoryUseCase
import com.nyx.nyxchat.domain.whistle.usecase.OpenWhistleUseCase
import com.nyx.nyxchat.domain.whistle.usecase.RefreshOrgDirectoryUseCase
import com.nyx.nyxchat.ui.Destinations
import com.nyx.nyxchat.ui.navigation.NavigationHandler
import com.nyx.nyxchat.ui.whistles.WhistleError
import com.nyx.nyxchat.util.MainDispatcherRule
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoInteractions
import org.mockito.kotlin.whenever

/**
 * Tests for the start-a-whistle form: where the organisation comes from, what actually reaches
 * `OpenWhistleUseCase`, where a success navigates to, and how each kind of failure is described.
 *
 * Two of these pin privacy behaviour rather than UX: the form issues no per-organisation request
 * (`docs/protocols/whistles.md`, "Signed directory"), and the draft never reaches `SavedStateHandle`.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class StartWhistleViewModelTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val observeOrgDirectoryUseCase: ObserveOrgDirectoryUseCase = mock()
    private val refreshOrgDirectoryUseCase: RefreshOrgDirectoryUseCase = mock()
    private val openWhistleUseCase: OpenWhistleUseCase = mock()
    private val whistleThreadLinkUseCase: com.nyx.nyxchat.domain.whistle.usecase.WhistleThreadLinkUseCase = mock()
    private val navigationHandler: NavigationHandler = mock()
    private val observeUpdateRequiredUseCase: ObserveUpdateRequiredUseCase = mock()
    private val updateRequired = MutableStateFlow<UpdateRequired?>(null)

    private val directoryFlow = MutableStateFlow<OrgDirectory?>(null)
    private lateinit var savedStateHandle: SavedStateHandle

    private companion object {
        const val ORG_ID = "org_demo_news"
        const val OPENER_DID = "did:peer:opener"
        const val CONVERSATION_ID = "conv-1"
        const val MESSAGE = "The tender was awarded before the call for bids closed."
    }

    private fun viewModel(orgId: String = ORG_ID): StartWhistleViewModel {
        whenever(observeUpdateRequiredUseCase()).thenReturn(updateRequired)
        savedStateHandle = SavedStateHandle(mapOf(StartWhistleViewModel.ARG_ORG_ID to orgId))
        return StartWhistleViewModel(
            observeOrgDirectoryUseCase = observeOrgDirectoryUseCase,
            refreshOrgDirectoryUseCase = refreshOrgDirectoryUseCase,
            openWhistleUseCase = openWhistleUseCase,
            whistleThreadLinkUseCase = whistleThreadLinkUseCase,
            navigationHandler = navigationHandler,
            observeUpdateRequiredUseCase = observeUpdateRequiredUseCase,
            savedStateHandle = savedStateHandle,
        )
    }

    @Test
    fun `should ask Tor to start while the report is written, and dial nothing for it`() {
        viewModel()

        verify(whistleThreadLinkUseCase).warmUp()
        verifyNoInteractions(openWhistleUseCase)
    }

    @Test
    fun `should not warm Tor up for a form with no organisation`() {
        viewModel(orgId = "")

        verify(whistleThreadLinkUseCase, never()).warmUp()
    }

    private fun givenDirectory(vararg orgs: Organization) {
        whenever(observeOrgDirectoryUseCase()).thenReturn(directoryFlow)
        directoryFlow.value = OrgDirectory(
            version = 1,
            generatedAt = "2026-08-23T10:00:00Z",
            expiresAt = 1_790_071_200_000L,
            orgs = orgs.toList(),
            keyId = "anchor-1",
        )
    }

    private suspend fun givenSendSucceeds() {
        whenever(openWhistleUseCase(any(), any(), any()))
            .thenReturn(Result.Success(CONVERSATION_ID))
    }

    @Test
    fun `should name the organisation and capture the DID the user saw`() = runTest {
        // Given
        givenDirectory(organization())

        // When
        val vm = viewModel()
        advanceUntilIdle()

        // Then
        val state = vm.uiState.first()
        assertEquals("Demo News", state.organizationName)
        assertEquals(OPENER_DID, state.organizationDid)
        assertTrue(state.organizationActive)
        assertTrue(state.showForm)
    }

    @Test
    fun `should read the organisation from the cache without a per-organisation fetch`() = runTest {
        // Given
        givenDirectory(organization())

        // When
        viewModel()
        advanceUntilIdle()

        // Then — a request timed to opening this form would announce the target in advance
        verifyNoInteractions(refreshOrgDirectoryUseCase)
    }

    @Test
    fun `should pin the whistle to the DID of the entry the user saw`() = runTest {
        // Given
        givenDirectory(organization())
        givenSendSucceeds()
        val vm = viewModel()
        advanceUntilIdle()

        // When
        vm.onMessageChanged(MESSAGE)
        vm.onSendClicked()
        advanceUntilIdle()

        // Then — the repository refuses the open if its own re-fetch disagrees
        verify(openWhistleUseCase).invoke(eq(ORG_ID), eq(OPENER_DID), eq(MESSAGE))
    }

    @Test
    fun `should keep the draft out of saved state`() = runTest {
        // Given
        givenDirectory(organization())
        val vm = viewModel()
        advanceUntilIdle()

        // When
        vm.onMessageChanged(MESSAGE)
        advanceUntilIdle()

        // Then — saved state is written to the process-death bundle on disk, outside SQLCipher,
        // and an unsent whistle is the last thing that should land there.
        assertEquals(MESSAGE, vm.uiState.first().message)
        assertEquals(setOf(StartWhistleViewModel.ARG_ORG_ID), savedStateHandle.keys())
    }

    @Test
    fun `should refuse to send an empty message without a round trip`() = runTest {
        // Given
        givenDirectory(organization())
        val vm = viewModel()
        advanceUntilIdle()

        // When
        vm.onMessageChanged("   ")
        vm.onSendClicked()
        advanceUntilIdle()

        // Then
        assertEquals(StartWhistleValidation.EMPTY, vm.uiState.first().validation)
        verify(openWhistleUseCase, never()).invoke(any(), any(), any())
    }

    @Test
    fun `should refuse to send a message past the protocol limit`() = runTest {
        // Given
        givenDirectory(organization())
        val vm = viewModel()
        advanceUntilIdle()

        // When
        vm.onMessageChanged("x".repeat(OpenWhistleUseCase.MAX_FIRST_MESSAGE_LENGTH + 1))
        vm.onSendClicked()
        advanceUntilIdle()

        // Then
        val state = vm.uiState.first()
        assertEquals(StartWhistleValidation.TOO_LONG, state.validation)
        assertTrue(state.isOverLimit)
        assertFalse(state.canSend)
        verify(openWhistleUseCase, never()).invoke(any(), any(), any())
    }

    @Test
    fun `should not allow a send while the mediator refuses this build, and allow it again once it takes it`() = runTest {
        // Given
        givenDirectory(organization())
        val vm = viewModel()
        advanceUntilIdle()
        vm.onMessageChanged(MESSAGE)
        assertTrue(vm.uiState.first().canSend)

        // When
        updateRequired.value = UpdateRequired(minClient = 57)
        advanceUntilIdle()

        // Then
        assertFalse(vm.uiState.first().canSend)
        updateRequired.value = null
        advanceUntilIdle()
        assertTrue(vm.uiState.first().canSend)
    }

    @Test
    fun `should count what would be sent rather than what was typed`() = runTest {
        // Given
        givenDirectory(organization())
        val vm = viewModel()
        advanceUntilIdle()

        // When surrounding whitespace pushes the raw text over the limit
        val atLimit = "x".repeat(OpenWhistleUseCase.MAX_FIRST_MESSAGE_LENGTH)
        vm.onMessageChanged("   $atLimit   ")

        // Then the counter and the limit agree with the use case, which trims first
        val state = vm.uiState.first()
        assertEquals(OpenWhistleUseCase.MAX_FIRST_MESSAGE_LENGTH, state.characterCount)
        assertFalse(state.isOverLimit)
        assertTrue(state.canSend)
    }

    @Test
    fun `should trim the message before it leaves the device`() = runTest {
        // Given
        givenDirectory(organization())
        givenSendSucceeds()
        val vm = viewModel()
        advanceUntilIdle()

        // When
        vm.onMessageChanged("  $MESSAGE  ")
        vm.onSendClicked()
        advanceUntilIdle()

        // Then
        verify(openWhistleUseCase).invoke(eq(ORG_ID), eq(OPENER_DID), eq(MESSAGE))
    }

    @Test
    fun `should refuse a draft made only of U+0000 without a round trip`() = runTest {
        // Given
        givenDirectory(organization())
        val vm = viewModel()
        advanceUntilIdle()

        // When — U+0000 is not whitespace, so a blank check alone would let this through
        vm.onMessageChanged("\u0000\u0000")

        // Then the form offers nothing to send
        var state = vm.uiState.first()
        assertEquals(0, state.characterCount)
        assertFalse(state.canSend)

        // And pressing Send anyway says why, without reaching the use case
        vm.onSendClicked()
        advanceUntilIdle()
        state = vm.uiState.first()
        assertEquals(StartWhistleValidation.EMPTY, state.validation)
        verify(openWhistleUseCase, never()).invoke(any(), any(), any())
    }

    @Test
    fun `should refuse a draft of U+0000 and whitespace as empty`() = runTest {
        // Given
        givenDirectory(organization())
        val vm = viewModel()
        advanceUntilIdle()

        // When
        vm.onMessageChanged("\u0000 \n\t\u0000 ")
        vm.onSendClicked()
        advanceUntilIdle()

        // Then
        val state = vm.uiState.first()
        assertEquals(0, state.characterCount)
        assertFalse(state.canSend)
        assertEquals(StartWhistleValidation.EMPTY, state.validation)
        verify(openWhistleUseCase, never()).invoke(any(), any(), any())
    }

    @Test
    fun `should send the draft without U+0000`() = runTest {
        // Given
        givenDirectory(organization())
        givenSendSucceeds()
        val vm = viewModel()
        advanceUntilIdle()

        // When
        vm.onMessageChanged("\u0000  $MESSAGE\u0000  ")
        vm.onSendClicked()
        advanceUntilIdle()

        // Then
        verify(openWhistleUseCase).invoke(eq(ORG_ID), eq(OPENER_DID), eq(MESSAGE))
    }

    @Test
    fun `should not count U+0000 toward the limit`() = runTest {
        // Given
        givenDirectory(organization())
        val vm = viewModel()
        advanceUntilIdle()

        // When
        val atLimit = "x".repeat(OpenWhistleUseCase.MAX_FIRST_MESSAGE_LENGTH)
        vm.onMessageChanged("$atLimit\u0000\u0000")

        // Then
        val state = vm.uiState.first()
        assertEquals(OpenWhistleUseCase.MAX_FIRST_MESSAGE_LENGTH, state.characterCount)
        assertFalse(state.isOverLimit)
        assertTrue(state.canSend)
    }

    @Test
    fun `should open the new conversation and clear the flow off the back stack on success`() = runTest {
        // Given
        givenDirectory(organization())
        givenSendSucceeds()
        val vm = viewModel()
        advanceUntilIdle()

        // When
        vm.onMessageChanged(MESSAGE)
        vm.onSendClicked()
        advanceUntilIdle()

        // Then
        verify(navigationHandler).navigate(eq(Destinations.chatRoute(CONVERSATION_ID)), any())
        val state = vm.uiState.first()
        assertFalse(state.isSending)
        assertEquals("", state.message)
    }

    @Test
    fun `should describe an unreachable directory as such`() = runTest {
        assertSendErrorMaps(AppError.DirectoryUnavailable(), WhistleError.DIRECTORY_UNAVAILABLE)
    }

    @Test
    fun `should describe a rejected signature as such`() = runTest {
        assertSendErrorMaps(AppError.DirectorySignatureInvalid(), WhistleError.SIGNATURE_INVALID)
    }

    @Test
    fun `should describe an expired directory as such`() = runTest {
        assertSendErrorMaps(AppError.DirectoryExpired(), WhistleError.DIRECTORY_EXPIRED)
    }

    @Test
    fun `should describe a changed entry as such`() = runTest {
        assertSendErrorMaps(AppError.DirectoryEntryChanged(), WhistleError.ENTRY_CHANGED)
    }

    @Test
    fun `should refresh the entry and keep the draft when the entry changed`() = runTest {
        // Given a form pinned to the old DID, and a directory that now carries a new one
        givenDirectory(organization())
        whenever(openWhistleUseCase(any(), any(), any()))
            .thenReturn(Result.Error(AppError.DirectoryEntryChanged()))
        whenever(refreshOrgDirectoryUseCase(any()))
            .thenReturn(Result.Success(directoryOf(organization().copy(did = "did:peer:new"))))
        val vm = viewModel()
        advanceUntilIdle()

        // When
        vm.onMessageChanged(MESSAGE)
        vm.onSendClicked()
        advanceUntilIdle()

        // Then the refresh is forced, the fresh DID is on screen, the draft is intact and the
        // error says to check and send again
        verify(refreshOrgDirectoryUseCase).invoke(eq(true))
        val state = vm.uiState.first()
        assertEquals(WhistleError.ENTRY_CHANGED, state.sendError)
        assertEquals("did:peer:new", state.organizationDid)
        assertEquals(MESSAGE, state.message)
        assertFalse(state.isSending)
        verify(navigationHandler, never()).navigate(any(), any())
    }

    @Test
    fun `should describe an organisation that stopped accepting as such`() = runTest {
        assertSendErrorMaps(AppError.OrganizationInactive(), WhistleError.ORG_INACTIVE)
    }

    @Test
    fun `should describe a connectivity failure as such`() = runTest {
        assertSendErrorMaps(AppError.NetworkError(), WhistleError.NETWORK)
    }

    @Test
    fun `should fall back to the generic failure for anything else`() = runTest {
        assertSendErrorMaps(AppError.UnknownError(), WhistleError.GENERIC)
    }

    @Test
    fun `should keep the draft when sending fails`() = runTest {
        // Given
        givenDirectory(organization())
        whenever(openWhistleUseCase(any(), any(), any()))
            .thenReturn(Result.Error(AppError.NetworkError()))
        val vm = viewModel()
        advanceUntilIdle()

        // When
        vm.onMessageChanged(MESSAGE)
        vm.onSendClicked()
        advanceUntilIdle()

        // Then
        assertEquals(MESSAGE, vm.uiState.first().message)
        verify(navigationHandler, never()).navigate(any(), any())
    }

    @Test
    fun `should clear the last failure as soon as the message is edited`() = runTest {
        // Given
        givenDirectory(organization())
        whenever(openWhistleUseCase(any(), any(), any()))
            .thenReturn(Result.Error(AppError.NetworkError()))
        val vm = viewModel()
        advanceUntilIdle()
        vm.onMessageChanged(MESSAGE)
        vm.onSendClicked()
        advanceUntilIdle()
        assertEquals(WhistleError.NETWORK, vm.uiState.first().sendError)

        // When
        vm.onMessageChanged("$MESSAGE!")

        // Then
        val state = vm.uiState.first()
        assertNull(state.sendError)
        assertNull(state.validation)
    }

    @Test
    fun `should refuse to send to an organisation that is no longer accepting`() = runTest {
        // Given
        givenDirectory(organization(active = false))
        val vm = viewModel()
        advanceUntilIdle()

        // When
        vm.onMessageChanged(MESSAGE)
        vm.onSendClicked()
        advanceUntilIdle()

        // Then
        val state = vm.uiState.first()
        assertFalse(state.canSend)
        assertEquals(WhistleError.ORG_INACTIVE, state.sendError)
        verify(openWhistleUseCase, never()).invoke(any(), any(), any())
    }

    @Test
    fun `should refuse to send when the organisation has left the verified directory`() = runTest {
        // Given a directory that no longer carries this entry
        givenDirectory(organization(id = "org_other"))

        // When
        val vm = viewModel()
        advanceUntilIdle()

        // Then — there is no DID to pin the whistle to, so the form does not offer to send
        val state = vm.uiState.first()
        assertTrue(state.showLoadError)
        assertEquals(WhistleError.ORG_NOT_LISTED, state.loadError)
        assertEquals("", state.organizationDid)
    }

    @Test
    fun `should end the retry spinner when the refresh returns an unchanged directory`() = runTest {
        // Given a form that failed to find its organisation
        givenDirectory(organization(id = "org_other"))
        val vm = viewModel()
        advanceUntilIdle()
        // ...and a revalidation that returns the same document again, as a 304 does
        whenever(refreshOrgDirectoryUseCase(any()))
            .thenReturn(Result.Success(directoryOf(organization())))

        // When
        vm.onRetryLoad()
        advanceUntilIdle()

        // Then the result is fed straight through rather than awaited on a StateFlow that will
        // not emit an equal value.
        val state = vm.uiState.first()
        assertFalse(state.isLoadingOrganization)
        assertTrue(state.showForm)
        assertEquals(OPENER_DID, state.organizationDid)
    }

    @Test
    fun `should end the retry spinner when an unchanged directory still omits the organisation`() = runTest {
        // Given
        givenDirectory(organization(id = "org_other"))
        val vm = viewModel()
        advanceUntilIdle()
        whenever(refreshOrgDirectoryUseCase(any()))
            .thenReturn(Result.Success(directoryOf(organization(id = "org_other"))))

        // When
        vm.onRetryLoad()
        advanceUntilIdle()

        // Then
        val state = vm.uiState.first()
        assertFalse(state.isLoadingOrganization)
        assertTrue(state.showLoadError)
        assertEquals(WhistleError.ORG_NOT_LISTED, state.loadError)
    }

    @Test
    fun `should surface a failure to load the directory with a retry`() = runTest {
        // Given
        whenever(observeOrgDirectoryUseCase()).thenReturn(directoryFlow)
        whenever(refreshOrgDirectoryUseCase(any()))
            .thenReturn(Result.Error(AppError.DirectoryUnavailable()))

        // When
        val vm = viewModel()
        advanceUntilIdle()

        // Then
        val state = vm.uiState.first()
        assertTrue(state.showLoadError)
        assertFalse(state.showForm)
        assertEquals(WhistleError.DIRECTORY_UNAVAILABLE, state.loadError)
        assertTrue(state.loadError!!.isRetryable)
        verify(refreshOrgDirectoryUseCase).invoke(eq(false))
    }

    private suspend fun assertSendErrorMaps(error: AppError, expected: WhistleError) {
        // Given
        givenDirectory(organization())
        whenever(openWhistleUseCase(any(), any(), any())).thenReturn(Result.Error(error))
        whenever(refreshOrgDirectoryUseCase(any())).thenReturn(Result.Success(directoryOf(organization())))
        val vm = viewModel()
        advanceUntilIdleInTest()

        // When
        vm.onMessageChanged(MESSAGE)
        vm.onSendClicked()
        advanceUntilIdleInTest()

        // Then
        val state = vm.uiState.first()
        assertEquals(expected, state.sendError)
        assertFalse(state.isSending)
    }

    private fun advanceUntilIdleInTest() {
        mainDispatcherRule.testDispatcher.scheduler.advanceUntilIdle()
    }

    private fun directoryOf(vararg orgs: Organization) = OrgDirectory(
        version = 1,
        generatedAt = "2026-08-23T10:00:00Z",
        expiresAt = 1_790_071_200_000L,
        orgs = orgs.toList(),
        keyId = "anchor-1",
    )

    private fun organization(id: String = ORG_ID, active: Boolean = true) = Organization(
        id = id,
        name = "Demo News",
        description = "An investigative desk covering public procurement.",
        kind = "media",
        topics = emptyList(),
        did = OPENER_DID,
        logoUrl = null,
        website = null,
        verified = true,
        verification = null,
        languages = listOf("en", "sr"),
        countries = emptyList(),
        responseTimeHint = null,
        active = active,
        policyUrl = null,
        retentionDays = null,
    )
}
