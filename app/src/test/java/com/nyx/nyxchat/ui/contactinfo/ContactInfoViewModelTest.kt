package com.nyx.nyxchat.ui.contactinfo

import com.nyx.nyxchat.constants.AppConstants
import com.nyx.nyxchat.domain.control.ContactSecurity
import com.nyx.nyxchat.domain.control.usecase.ClearContactVerificationUseCase
import com.nyx.nyxchat.domain.control.usecase.ConfirmDigitsMatchUseCase
import com.nyx.nyxchat.domain.control.usecase.GetContactSecurityUseCase
import com.nyx.nyxchat.domain.control.usecase.SetContactNicknameUseCase
import com.nyx.nyxchat.domain.control.usecase.SetContactPictureUseCase
import com.nyx.nyxchat.domain.devices.PlatformCapabilities
import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.model.ConversationStatus
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.repository.ContactRepository
import com.nyx.nyxchat.domain.repository.ContactVerificationRepository
import com.nyx.nyxchat.domain.user.ProfilePictureRepository
import com.nyx.nyxchat.domain.user.usecase.SetShareAvatarUseCase
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.doSuspendableAnswer
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.stub
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyBlocking
import org.mockito.kotlin.verifyNoInteractions
import org.mockito.kotlin.verifyNoMoreInteractions
import org.mockito.kotlin.whenever

@OptIn(ExperimentalCoroutinesApi::class)
class ContactInfoViewModelTest {

    private val verification: ContactVerificationRepository = mock()
    private val contacts: ContactRepository = mock()
    private val setShareAvatar: SetShareAvatarUseCase = mock()
    private val pictures: ProfilePictureRepository = mock { on { observeOwn() } doReturn flowOf(null) }
    private val setContactPicture: SetContactPictureUseCase = mock()
    private val digits = "1234567890".repeat(6)

    private fun security(verified: Boolean) = ContactSecurity("Bojana", verified, digits, "https://invite.nyxchat.co/v#x")

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun viewModel(capabilities: PlatformCapabilities = PlatformCapabilities) = ContactInfoViewModel("chat", GetContactSecurityUseCase(verification), ConfirmDigitsMatchUseCase(verification), ClearContactVerificationUseCase(verification), SetContactNicknameUseCase(contacts, CoroutineScope(Dispatchers.Unconfined)), setShareAvatar, setContactPicture, pictures, capabilities)

    @Test
    fun `should read the security of the chat and start with Advanced closed`() = runTest {
        whenever(verification.securityOf("chat")).thenReturn(security(verified = false))

        val state = viewModel().uiState.value

        assertEquals(security(false), state.security)
        assertFalse("the digits are never in front of someone who did not ask", state.advancedOpen)
        assertEquals(12, state.security!!.digitGroups.size)
    }

    @Test
    fun `should leave verifying to a device that holds the root keys`() = runTest {
        whenever(verification.securityOf("chat")).thenReturn(security(verified = false))

        assertTrue(viewModel().uiState.value.canVerify)
        assertFalse(
            viewModel(object : PlatformCapabilities {
                override val canVerifyContacts = false
            }).uiState.value.canVerify,
        )
    }

    @Test
    fun `should open and close Advanced`() = runTest {
        whenever(verification.securityOf("chat")).thenReturn(security(false))
        val viewModel = viewModel()

        viewModel.onAdvancedToggled()
        assertTrue(viewModel.uiState.value.advancedOpen)

        viewModel.onAdvancedToggled()
        assertFalse(viewModel.uiState.value.advancedOpen)
    }

    @Test
    fun `should read the chat again when the sheet reopens after it was verified elsewhere`() = runTest {
        whenever(verification.securityOf("chat")).thenReturn(security(false), security(true))
        val viewModel = viewModel()
        viewModel.onAdvancedToggled()
        assertFalse(viewModel.uiState.value.security!!.verified)

        viewModel.onOpened()

        assertTrue("a link verified the chat while the sheet was closed", viewModel.uiState.value.security!!.verified)
        assertFalse("Advanced starts closed on every opening", viewModel.uiState.value.advancedOpen)
    }

    @Test
    fun `should verify by the digits and show the chat as verified`() = runTest {
        whenever(verification.securityOf("chat")).thenReturn(security(false), security(true))
        whenever(verification.markVerified("chat", "DIGITS")).thenReturn(true)
        val viewModel = viewModel()

        viewModel.onDigitsMatch()

        verify(verification).markVerified("chat", "DIGITS")
        assertTrue(viewModel.uiState.value.security!!.verified)
        assertFalse(viewModel.uiState.value.isWriting)
    }

    @Test
    fun `should neither verify nor clear a verification on a device that cannot verify`() = runTest {
        val linked = object : PlatformCapabilities {
            override val canVerifyContacts = false
        }
        whenever(verification.securityOf("chat")).thenReturn(security(false))
        viewModel(linked).onDigitsMatch()
        whenever(verification.securityOf("chat")).thenReturn(security(true))
        viewModel(linked).onClearVerificationClicked()

        verify(verification, never()).markVerified(org.mockito.kotlin.any(), org.mockito.kotlin.any())
        verify(verification, never()).clearVerification(org.mockito.kotlin.any())
    }

    @Test
    fun `should not mark a chat that is verified already, or one with no security`() = runTest {
        whenever(verification.securityOf("chat")).thenReturn(security(true))
        viewModel().onDigitsMatch()

        whenever(verification.securityOf("chat")).thenReturn(null)
        viewModel().onDigitsMatch()

        verify(verification, never()).markVerified(org.mockito.kotlin.any(), org.mockito.kotlin.any())
    }

    @Test
    fun `should keep the chat as it was when the write fails`() = runTest {
        whenever(verification.securityOf("chat")).thenReturn(security(false))
        whenever(verification.markVerified("chat", "DIGITS")).thenThrow(IllegalStateException("db closed"))
        val viewModel = viewModel()

        viewModel.onDigitsMatch()

        assertFalse(viewModel.uiState.value.security!!.verified)
        assertFalse(viewModel.uiState.value.isWriting)
    }

    @Test
    fun `should clear a verified chat at once and keep Advanced open`() = runTest {
        whenever(verification.securityOf("chat")).thenReturn(security(true), security(false))
        whenever(verification.clearVerification("chat")).thenReturn(true)
        val viewModel = viewModel()
        viewModel.onAdvancedToggled()

        viewModel.onClearVerificationClicked()

        verify(verification).clearVerification("chat")
        assertFalse(viewModel.uiState.value.security!!.verified)
        assertTrue(viewModel.uiState.value.advancedOpen)
        assertFalse(viewModel.uiState.value.isWriting)
    }

    @Test
    fun `should keep the chat verified and the flag reset when the clear fails`() = runTest {
        whenever(verification.securityOf("chat")).thenReturn(security(true))
        whenever(verification.clearVerification("chat")).thenThrow(IllegalStateException("db closed"))
        val viewModel = viewModel()

        viewModel.onClearVerificationClicked()

        assertTrue(viewModel.uiState.value.security!!.verified)
        assertFalse(viewModel.uiState.value.isWriting)
    }

    @Test
    fun `should not clear a chat that is not verified, or one with no security`() = runTest {
        whenever(verification.securityOf("chat")).thenReturn(security(false))
        viewModel().onClearVerificationClicked()

        whenever(verification.securityOf("chat")).thenReturn(null)
        viewModel().onClearVerificationClicked()

        verify(verification, never()).clearVerification(org.mockito.kotlin.any())
    }

    @Test
    fun `should save the typed name once, clear it, and read the chat again`() = runTest {
        whenever(verification.securityOf("chat")).thenReturn(security(false), security(false).copy(nickname = "Mum", theirName = "Bojana"), security(false))
        val viewModel = viewModel()

        viewModel.onNicknameDraftChanged(" Mum ")
        viewModel.onNicknameSaved()
        // Done, then leaving the field, then closing the sheet
        viewModel.onNicknameSaved()
        viewModel.onNicknameSaved()

        verify(contacts).setNickname("chat", "Mum")
        assertNull(viewModel.uiState.value.nicknameDraft)

        viewModel.onNicknameCleared()
        verify(contacts).setNickname("chat", "")
        verify(verification, times(3)).securityOf("chat")
    }

    @Test
    fun `should store no nickname for a blank name or the one the contact chose`() = runTest {
        for (typed in listOf("", "   ", "Bojana")) {
            whenever(verification.securityOf("chat")).thenReturn(security(false).copy(nickname = "Mum"))
            val viewModel = viewModel()

            viewModel.onNicknameDraftChanged(typed)
            viewModel.onNicknameSaved()
        }
        whenever(verification.securityOf("chat")).thenReturn(security(false))
        val untouched = viewModel()
        untouched.onNicknameSaved()
        untouched.onNicknameDraftChanged("Bojana")
        untouched.onNicknameSaved()

        verify(contacts, times(3)).setNickname("chat", "")
        verify(contacts, times(3)).setNickname(org.mockito.kotlin.any(), org.mockito.kotlin.any())
    }

    @Test
    fun `should store no nickname for their long name as the field cuts it`() = runTest {
        // The cut falls after a space, which the save trims away
        val theirs = "x".repeat(AppConstants.Validation.MAX_NICKNAME_LENGTH - 1) + " and more"
        whenever(verification.securityOf("chat")).thenReturn(security(false).copy(contactName = theirs, theirName = theirs))
        val viewModel = viewModel()

        viewModel.onNicknameDraftChanged(theirs)
        viewModel.onNicknameSaved()

        verifyNoInteractions(contacts)
    }

    @Test
    fun `should set the picked photo, and say so when it cannot be read`() = runTest {
        whenever(verification.securityOf("chat")).thenReturn(security(false))
        whenever(setContactPicture.invoke("chat", "content://photo")).thenReturn(SetContactPictureUseCase.Result.SET)
        whenever(setContactPicture.invoke("chat", "content://broken")).thenReturn(SetContactPictureUseCase.Result.UNREADABLE)
        val viewModel = viewModel()

        viewModel.onPicturePicked(null)
        verifyNoInteractions(setContactPicture)

        viewModel.onPicturePicked("content://broken")
        assertTrue(viewModel.uiState.value.pictureFailed)

        viewModel.onPicturePicked("content://photo")
        assertFalse(viewModel.uiState.value.pictureFailed)
        assertFalse(viewModel.uiState.value.isWriting)
        assertFalse(viewModel.uiState.value.isMakingPicture)
    }

    @Test
    fun `should take no second picture while one is being made`() = runTest {
        whenever(verification.securityOf("chat")).thenReturn(security(false))
        val made = CompletableDeferred<SetContactPictureUseCase.Result>()
        setContactPicture.stub { onBlocking { invoke(org.mockito.kotlin.any(), org.mockito.kotlin.anyOrNull()) } doSuspendableAnswer { made.await() } }
        val viewModel = viewModel()

        viewModel.onPicturePicked("content://first")
        assertTrue(viewModel.uiState.value.isMakingPicture)
        viewModel.onPicturePicked("content://second")
        viewModel.onPictureRemoved()
        made.complete(SetContactPictureUseCase.Result.SET)

        verifyBlocking(setContactPicture) { invoke("chat", "content://first") }
        verifyNoMoreInteractions(setContactPicture)
    }

    @Test
    fun `should show no security for a failed read`() = runTest {
        whenever(verification.securityOf("chat")).thenThrow(IllegalStateException("db closed"))

        assertNull(viewModel().uiState.value.security)
    }

    @Test
    fun `should offer contact info for an active direct chat only`() {
        fun chat(type: ConversationType, status: ConversationStatus) = Conversation(
            id = "c", name = "n", lastMessage = null, unreadCount = 0, isPinned = false,
            createdAt = 0L, updatedAt = 0L, type = type, status = status, avatarUrl = null, participants = emptyList(),
        )

        assertTrue(chat(ConversationType.DIRECT, ConversationStatus.ACTIVE).hasContactInfo())
        assertFalse(chat(ConversationType.DIRECT, ConversationStatus.PENDING).hasContactInfo())
        assertFalse(chat(ConversationType.GROUP, ConversationStatus.ACTIVE).hasContactInfo())
        assertFalse(chat(ConversationType.WHISTLE, ConversationStatus.ACTIVE).hasContactInfo())
        assertFalse(chat(ConversationType.NOTE_TO_SELF, ConversationStatus.ACTIVE).hasContactInfo())
    }
}
