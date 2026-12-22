package com.nyx.nyxchat.ui.invite

import com.nyx.nyxchat.TestNyxChatApplication
import com.nyx.nyxchat.domain.invite.PendingInviteStore
import com.nyx.nyxchat.ui.qrscan.QrScanError
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The app-level "Add <name>?" for an invite link, which no screen or tab takes part in. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = TestNyxChatApplication::class)
class InviteLinkViewModelTest {

    private val code = """{"did":"did:peer:2.EzScannedContact","nonce":"9f86d081884c7d659a2feaa0c55ad015","name":"Bojana"}"""
    private val store = PendingInviteStore()
    private var now = 10_000L
    private lateinit var viewModel: InviteLinkViewModel

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        viewModel = InviteLinkViewModel(store).also { it.currentTimeMillis = { now } }
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `a link that waits asks Add name`() {
        store.offer(code)

        assertEquals(LinkConfirm("Bojana"), viewModel.confirm.value)
    }

    @Test
    fun `a link that waited before the host existed is asked about at once`() {
        store.offer(code)

        assertEquals(LinkConfirm("Bojana"), InviteLinkViewModel(store).confirm.value)
    }

    @Test
    fun `the name is sanitized`() {
        store.offer(code.replace("Bojana", "‮Boj\u0000ana  X"))

        assertEquals(LinkConfirm("Bojana X"), viewModel.confirm.value)
    }

    @Test
    fun `Add hands the exact code over and empties the store`() {
        store.offer(code)
        now += InviteLinkViewModel.ADD_DEBOUNCE_MS

        assertEquals(code, viewModel.onConfirmed("Bojana"))

        assertNull(viewModel.confirm.value)
        assertNull(store.waiting())
    }

    @Test
    fun `a tap on Add within 500 ms of the offer is ignored, one after it goes`() {
        store.offer(code)

        now += InviteLinkViewModel.ADD_DEBOUNCE_MS - 1
        assertNull(viewModel.onConfirmed("Bojana"))
        assertEquals(LinkConfirm("Bojana"), viewModel.confirm.value)

        now += 1
        assertEquals(code, viewModel.onConfirmed("Bojana"))
    }

    @Test
    fun `an offer swapped before Add hands nothing over and shows the new name`() {
        store.offer(code)
        now += 1_000
        store.offer(code.replace("Bojana", "Mallory"))

        now += 1_000
        assertNull(viewModel.onConfirmed("Bojana"))

        assertEquals(LinkConfirm("Mallory"), viewModel.confirm.value)
    }

    @Test
    fun `the same link opened again after a cancel is asked about again`() {
        store.offer(code)
        viewModel.onDismissed()
        assertNull(viewModel.confirm.value)

        store.offer(code)

        assertEquals(LinkConfirm("Bojana"), viewModel.confirm.value)
    }

    @Test
    fun `the same link opened again while it shows restarts the Add debounce`() {
        store.offer(code)
        now += InviteLinkViewModel.ADD_DEBOUNCE_MS

        store.offer(code)

        assertNull(viewModel.onConfirmed("Bojana"))
        assertEquals(LinkConfirm("Bojana"), viewModel.confirm.value)
    }

    @Test
    fun `cancel empties the store`() {
        store.offer(code)

        viewModel.onDismissed()

        assertNull(viewModel.confirm.value)
        assertNull(store.waiting())
    }

    @Test
    fun `a link whose payload has no name is dropped with a notice`() = runTest(UnconfinedTestDispatcher()) {
        val errors = mutableListOf<QrScanError>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { viewModel.errors.toList(errors) }

        store.offer("not json")

        assertNull(viewModel.confirm.value)
        assertNull(store.waiting())
        assertEquals(listOf(QrScanError.LINK_INVALID), errors)
    }
}
