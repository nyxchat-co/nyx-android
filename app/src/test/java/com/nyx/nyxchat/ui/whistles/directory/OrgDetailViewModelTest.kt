package com.nyx.nyxchat.ui.whistles.directory

import androidx.lifecycle.SavedStateHandle
import com.nyx.nyxchat.domain.model.AppError
import com.nyx.nyxchat.domain.model.Result
import com.nyx.nyxchat.domain.whistle.model.OrgDirectory
import com.nyx.nyxchat.domain.whistle.model.Organization
import com.nyx.nyxchat.domain.whistle.model.OrganizationVerification
import com.nyx.nyxchat.domain.whistle.usecase.ObserveOrgDirectoryUseCase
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
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoInteractions
import org.mockito.kotlin.whenever
import java.time.LocalDate

/**
 * Tests for the organisation detail screen.
 *
 * The load-bearing one is `should not fetch a single organisation when the directory is already
 * cached`: a `GET /orgs/{id}` from this screen would tell the mediator which organisation the
 * device is looking at, which is the linkage the whole directory design exists to avoid
 * (`docs/protocols/whistles.md`, "Signed directory").
 */
@OptIn(ExperimentalCoroutinesApi::class)
class OrgDetailViewModelTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val observeOrgDirectoryUseCase: ObserveOrgDirectoryUseCase = mock()
    private val refreshOrgDirectoryUseCase: RefreshOrgDirectoryUseCase = mock()
    private val navigationHandler: NavigationHandler = mock()

    private val directoryFlow = MutableStateFlow<OrgDirectory?>(null)

    private companion object {
        const val ORG_ID = "org_demo_news"
        const val OTHER_ID = "org_watchdog"
    }

    private fun viewModel(orgId: String = ORG_ID) = OrgDetailViewModel(
        observeOrgDirectoryUseCase = observeOrgDirectoryUseCase,
        refreshOrgDirectoryUseCase = refreshOrgDirectoryUseCase,
        navigationHandler = navigationHandler,
        savedStateHandle = SavedStateHandle(mapOf(OrgDetailViewModel.ARG_ORG_ID to orgId)),
    )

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

    @Test
    fun `should map the cached entry onto the detail model`() = runTest {
        // Given
        givenDirectory(organization())

        // When
        val vm = viewModel()
        advanceUntilIdle()

        // Then
        val state = vm.uiState.first()
        assertTrue(state.showContent)
        val organization = state.organization!!
        assertEquals("Demo News", organization.name)
        assertEquals(OrgVerificationMethod.DID_WEB, organization.verificationMethod)
        assertEquals(LocalDate.of(2026, 7, 14), organization.verifiedOn)
        assertEquals("media", organization.kind)
        assertEquals(listOf("corruption", "public_procurement"), organization.topics)
        assertEquals(listOf("en", "sr"), organization.languages)
        assertEquals(listOf("RS", "BA"), organization.countries)
        assertEquals(90, organization.retentionDays)
    }

    @Test
    fun `should map a manual verification with an RFC 3339 timestamp onto a label and a calendar day`() = runTest {
        // Given the shape the production directory publishes
        givenDirectory(
            organization(
                verification = OrganizationVerification(
                    method = "manual",
                    verifiedAt = "2026-08-23T00:00:00Z",
                    didWeb = null,
                ),
            ),
        )

        // When
        val vm = viewModel()
        advanceUntilIdle()

        // Then
        val organization = vm.uiState.first().organization!!
        assertEquals(OrgVerificationMethod.MANUAL, organization.verificationMethod)
        assertEquals(LocalDate.of(2026, 8, 23), organization.verifiedOn)
    }

    @Test
    fun `should drop the verification details of an organisation that is not verified`() = runTest {
        // Given an entry whose method is recorded although the directory does not vouch for it
        givenDirectory(
            organization(
                verified = false,
                verification = OrganizationVerification(
                    method = "manual",
                    verifiedAt = "2026-08-23T00:00:00Z",
                    didWeb = null,
                ),
            ),
        )

        // When
        val vm = viewModel()
        advanceUntilIdle()

        // Then the method line cannot contradict "Not verified"
        val organization = vm.uiState.first().organization!!
        assertFalse(organization.verified)
        assertNull(organization.verificationMethod)
        assertNull(organization.verifiedOn)
    }

    @Test
    fun `should hide a verification date the directory published in an unreadable form`() = runTest {
        // Given
        givenDirectory(
            organization(
                verification = OrganizationVerification(
                    method = "manual",
                    verifiedAt = "sometime in July",
                    didWeb = null,
                ),
            ),
        )

        // When
        val vm = viewModel()
        advanceUntilIdle()

        // Then the date line is left out rather than printing raw text; the method still shows
        val organization = vm.uiState.first().organization!!
        assertNull(organization.verifiedOn)
        assertEquals(OrgVerificationMethod.MANUAL, organization.verificationMethod)
    }

    @Test
    fun `should not fetch a single organisation when the directory is already cached`() = runTest {
        // Given a verified document already on the device
        givenDirectory(organization())

        // When
        viewModel()
        advanceUntilIdle()

        // Then nothing at all goes to the mediator — no per-entry request, and not even a
        // revalidation, because a request timed to this screen is itself the leak.
        verifyNoInteractions(refreshOrgDirectoryUseCase)
    }

    @Test
    fun `should ask for the whole directory, unforced, when nothing is cached`() = runTest {
        // Given a stream that has never produced a verified document
        whenever(observeOrgDirectoryUseCase()).thenReturn(directoryFlow)
        whenever(refreshOrgDirectoryUseCase(any()))
            .thenReturn(Result.Success(directoryOf(organization())))

        // When
        val vm = viewModel()
        advanceUntilIdle()

        // Then the whole list is requested — never `GET /orgs/{id}` — and unforced, so the
        // repository's own throttle decides whether it costs a request.
        verify(refreshOrgDirectoryUseCase).invoke(eq(false))
        assertTrue(vm.uiState.first().showContent)
    }

    @Test
    fun `should ask for the directory only once while it stays empty`() = runTest {
        // Given a refresh that resolves without ever producing this organisation
        whenever(observeOrgDirectoryUseCase()).thenReturn(directoryFlow)
        whenever(refreshOrgDirectoryUseCase(any())).thenReturn(Result.Success(emptyDirectory()))

        // When
        viewModel()
        advanceUntilIdle()

        // Then the screen does not loop: one request, not one per emission
        verify(refreshOrgDirectoryUseCase, times(1)).invoke(any())
    }

    @Test
    fun `should surface the failure when nothing is cached and the refresh fails`() = runTest {
        // Given
        whenever(observeOrgDirectoryUseCase()).thenReturn(directoryFlow)
        whenever(refreshOrgDirectoryUseCase(any()))
            .thenReturn(Result.Error(AppError.DirectorySignatureInvalid()))

        // When
        val vm = viewModel()
        advanceUntilIdle()

        // Then
        val state = vm.uiState.first()
        assertTrue(state.showError)
        assertFalse(state.showContent)
        assertEquals(WhistleError.SIGNATURE_INVALID, state.error)
    }

    @Test
    fun `should treat an organisation missing from the verified list as unavailable`() = runTest {
        // Given a directory that no longer carries this entry
        givenDirectory(organization(id = OTHER_ID))

        // When
        val vm = viewModel()
        advanceUntilIdle()

        // Then — a withdrawn entry must not render from a stale copy, and must not be described
        // as a network problem when the network is fine
        val state = vm.uiState.first()
        assertTrue(state.showError)
        assertNull(state.organization)
        assertEquals(WhistleError.ORG_NOT_LISTED, state.error)
    }

    @Test
    fun `should end the retry spinner when the refresh returns an unchanged directory`() = runTest {
        // Given a document that already carries the organisation
        givenDirectory(organization())
        val vm = viewModel()
        advanceUntilIdle()
        // ...and a revalidation that comes back with the very same document, as a 304 does
        whenever(refreshOrgDirectoryUseCase(any()))
            .thenReturn(Result.Success(directoryOf(organization())))

        // When
        vm.onRetry()
        advanceUntilIdle()

        // Then the result is used directly. Waiting on the cache's StateFlow would wait forever:
        // an equal value emits nothing, and the spinner would never come down.
        val state = vm.uiState.first()
        assertFalse(state.isLoading)
        assertTrue(state.showContent)
        assertNull(state.error)
    }

    @Test
    fun `should end the retry spinner when an unchanged directory still omits the organisation`() = runTest {
        // Given
        givenDirectory(organization(id = OTHER_ID))
        val vm = viewModel()
        advanceUntilIdle()
        whenever(refreshOrgDirectoryUseCase(any()))
            .thenReturn(Result.Success(directoryOf(organization(id = OTHER_ID))))

        // When
        vm.onRetry()
        advanceUntilIdle()

        // Then
        val state = vm.uiState.first()
        assertFalse(state.isLoading)
        assertTrue(state.showError)
        assertEquals(WhistleError.ORG_NOT_LISTED, state.error)
    }

    @Test
    fun `should recover when a later document carries the organisation`() = runTest {
        // Given a verified document that does not list this organisation
        whenever(observeOrgDirectoryUseCase()).thenReturn(directoryFlow)
        whenever(refreshOrgDirectoryUseCase(any())).thenReturn(Result.Success(emptyDirectory()))
        val vm = viewModel()
        advanceUntilIdle()
        assertEquals(WhistleError.ORG_NOT_LISTED, vm.uiState.first().error)

        // When it reappears in a later document
        givenDirectory(organization())
        advanceUntilIdle()

        // Then
        val state = vm.uiState.first()
        assertTrue(state.showContent)
        assertNull(state.error)
    }

    @Test
    fun `should force a full revalidation on retry`() = runTest {
        // Given
        givenDirectory(organization(id = OTHER_ID))
        whenever(refreshOrgDirectoryUseCase(any())).thenReturn(Result.Success(emptyDirectory()))
        val vm = viewModel()
        advanceUntilIdle()

        // When
        vm.onRetry()
        advanceUntilIdle()

        // Then
        verify(refreshOrgDirectoryUseCase).invoke(eq(true))
    }

    @Test
    fun `should allow starting a whistle when the organisation is accepting`() = runTest {
        // Given
        givenDirectory(organization())
        val vm = viewModel()
        advanceUntilIdle()

        // When
        vm.onStartWhistleClicked()

        // Then
        assertTrue(vm.uiState.first().canStartWhistle)
        verify(navigationHandler).navigate(eq(Destinations.startWhistleRoute(ORG_ID)), any())
    }

    @Test
    fun `should refuse to start a whistle when the organisation is not accepting`() = runTest {
        // Given
        givenDirectory(organization(active = false))
        val vm = viewModel()
        advanceUntilIdle()

        // When
        vm.onStartWhistleClicked()

        // Then
        assertFalse(vm.uiState.first().canStartWhistle)
        verify(navigationHandler, never()).navigate(any(), any())
    }

    @Test
    fun `should fail without touching the network when no organisation id was supplied`() = runTest {
        // When
        val vm = viewModel(orgId = "")
        advanceUntilIdle()

        // Then
        val state = vm.uiState.first()
        assertTrue(state.showError)
        assertEquals(WhistleError.GENERIC, state.error)
        verifyNoInteractions(observeOrgDirectoryUseCase)
        verifyNoInteractions(refreshOrgDirectoryUseCase)
    }

    @Test
    fun `should hold a link for confirmation rather than opening it`() = runTest {
        // Given
        givenDirectory(organization())
        val vm = viewModel()
        advanceUntilIdle()

        // When
        vm.onLinkClicked("https://example.org/policy")

        // Then — following it hands the source's IP to the organisation, so it asks first
        assertEquals("https://example.org/policy", vm.uiState.first().pendingLinkUrl)
    }

    @Test
    fun `should refuse a directory link that is not https`() = runTest {
        // Given
        givenDirectory(organization())
        val vm = viewModel()
        advanceUntilIdle()

        // When
        vm.onLinkClicked("http://example.org/policy")

        // Then
        assertNull(vm.uiState.first().pendingLinkUrl)
    }

    @Test
    fun `should drop the pending link when the confirmation is dismissed`() = runTest {
        // Given
        givenDirectory(organization())
        val vm = viewModel()
        advanceUntilIdle()
        vm.onLinkClicked("https://example.org/policy")

        // When
        vm.onLinkDismissed()

        // Then
        assertNull(vm.uiState.first().pendingLinkUrl)
    }

    private fun directoryOf(vararg orgs: Organization) = OrgDirectory(
        version = 1,
        generatedAt = "2026-08-23T10:00:00Z",
        expiresAt = 1_790_071_200_000L,
        orgs = orgs.toList(),
        keyId = "anchor-1",
    )

    private fun emptyDirectory() = OrgDirectory(
        version = 1,
        generatedAt = "2026-08-23T10:00:00Z",
        expiresAt = 1_790_071_200_000L,
        orgs = emptyList(),
        keyId = "anchor-1",
    )

    private fun organization(
        id: String = ORG_ID,
        active: Boolean = true,
        verified: Boolean = true,
        verification: OrganizationVerification? = OrganizationVerification(
            method = "did:web",
            verifiedAt = "2026-07-14",
            didWeb = "did:web:example.org",
        ),
    ) = Organization(
        id = id,
        name = "Demo News",
        description = "An investigative desk covering public procurement.",
        kind = "media",
        topics = listOf("corruption", "public_procurement"),
        did = "did:peer:opener",
        logoUrl = "https://mediator.example/logos/demo.png",
        website = "https://example.org",
        verified = verified,
        verification = verification,
        languages = listOf("en", "sr"),
        countries = listOf("RS", "BA"),
        responseTimeHint = "Usually replies within 2 working days",
        active = active,
        policyUrl = "https://example.org/policy",
        retentionDays = 90,
    )
}
