package com.nyx.nyxchat.ui.contactinfo

import com.nyx.nyxchat.domain.auth.KeyGate
import com.nyx.nyxchat.domain.auth.KeyGateClosedException
import com.nyx.nyxchat.domain.control.ContactFingerprint
import com.nyx.nyxchat.domain.control.LinkMatch
import com.nyx.nyxchat.domain.control.VerifyLinkCodec
import com.nyx.nyxchat.domain.control.usecase.ConfirmVerifyLinkUseCase
import com.nyx.nyxchat.domain.control.usecase.ResolveVerifyLinkUseCase
import com.nyx.nyxchat.domain.invite.PendingVerifyLinkStore
import com.nyx.nyxchat.domain.repository.ContactVerificationRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.doSuspendableAnswer
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever

@OptIn(ExperimentalCoroutinesApi::class)
class VerifyLinkViewModelTest {

    private val verification: ContactVerificationRepository = mock()
    private val store = PendingVerifyLinkStore()
    private val link = VerifyLinkCodec.encode("did:peer:2.Ez6LSpeer", "did:peer:2.Ez6LSours")

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun viewModel() = VerifyLinkViewModel(store, ResolveVerifyLinkUseCase(verification), ConfirmVerifyLinkUseCase(verification))

    /** Collects the state as the host does, for the length of the block. */
    private suspend fun VerifyLinkViewModel.observed(block: suspend () -> Unit) {
        val job = uiState.onEach { }.launchIn(kotlinx.coroutines.CoroutineScope(Dispatchers.Main))
        try {
            block()
        } finally {
            job.cancel()
        }
    }

    @Test
    fun `should wait idle with no link and touch nothing`() = runTest {
        val viewModel = viewModel()

        viewModel.observed { assertEquals(VerifyLinkUiState.Idle, viewModel.uiState.value) }

        verify(verification, never()).resolveLink(any())
    }

    @Test
    fun `should ask to verify the contact a link names`() = runTest {
        whenever(verification.resolveLink(any())).thenReturn(LinkMatch.Match("chat", "Bojana"))
        val viewModel = viewModel()

        viewModel.observed {
            store.offer(link)
            assertEquals(VerifyLinkUiState.Confirm("chat", "Bojana"), viewModel.uiState.value)
        }
    }

    @Test
    fun `should say so for an own link and for one that matches nobody`() = runTest {
        val viewModel = viewModel()

        viewModel.observed {
            whenever(verification.resolveLink(any())).thenReturn(LinkMatch.Own)
            store.offer(link)
            assertEquals(VerifyLinkUiState.Own, viewModel.uiState.value)

            whenever(verification.resolveLink(any())).thenReturn(LinkMatch.None)
            store.cancel()
            store.offer(link)
            assertEquals(VerifyLinkUiState.NoMatch, viewModel.uiState.value)
        }
    }

    @Test
    fun `should look at no chat before the host collects, so a locked app reads nothing`() = runTest {
        viewModel()
        store.offer(link)

        verify(verification, never()).resolveLink(any())
    }

    @Test
    fun `should mark the chat verified by the link on confirm and forget the link`() = runTest {
        whenever(verification.resolveLink(any())).thenReturn(LinkMatch.Match("chat", "Bojana"))
        whenever(verification.markVerified("chat", "LINK")).thenReturn(true)
        val viewModel = viewModel()

        viewModel.observed {
            store.offer(link)
            viewModel.onConfirmed("chat")
            assertEquals(VerifyLinkUiState.Idle, viewModel.uiState.value)
        }

        verify(verification).markVerified("chat", "LINK")
        assertNull(store.awaiting.first())
    }

    @Test
    fun `should forget the link when it is dismissed or the write fails`() = runTest {
        whenever(verification.resolveLink(any())).thenReturn(LinkMatch.Match("chat", "Bojana"))
        val viewModel = viewModel()

        store.offer(link)
        viewModel.onDismissed()
        assertNull(store.awaiting.first())

        whenever(verification.markVerified(any(), any())).thenThrow(IllegalStateException("db closed"))
        store.offer(link)
        viewModel.onConfirmed("chat")
        assertNull(store.awaiting.first())
    }

    @Test
    fun `should forget a link whose lookup fails and fall back to idle`() = runTest {
        whenever(verification.resolveLink(any())).thenThrow(IllegalStateException("db closed"))
        val viewModel = viewModel()

        viewModel.observed {
            store.offer(link)
            assertEquals(VerifyLinkUiState.Idle, viewModel.uiState.value)
        }
        assertNull(store.awaiting.first())
    }

    @Test
    fun `should keep a link the lock cut short and ask again after the PIN`() = runTest {
        val refused = KeyGateClosedException(KeyGate.Site.DATABASE_PASSPHRASE)
        whenever(verification.resolveLink(any())).doSuspendableAnswer { throw refused }
        whenever(verification.markVerified(any(), any())).doSuspendableAnswer { throw refused }
        val viewModel = viewModel()
        store.offer(link)

        viewModel.observed { assertEquals(VerifyLinkUiState.Idle, viewModel.uiState.value) }
        viewModel.onConfirmed("chat")
        assertEquals(link, store.awaiting.first())

        whenever(verification.resolveLink(any())).thenReturn(LinkMatch.Match("chat", "Bojana"))
        viewModel.observed { assertEquals(VerifyLinkUiState.Confirm("chat", "Bojana"), viewModel.uiState.value) }
    }

    @Test
    fun `should not read the link payload into the fingerprints of a stranger`() {
        // A link made for other DIDs resolves against this device's chats only by fingerprint
        val decoded = VerifyLinkCodec.decode(link)!!
        assertEquals(ContactFingerprint.FP_BYTES, decoded.sender.size)
    }
}
