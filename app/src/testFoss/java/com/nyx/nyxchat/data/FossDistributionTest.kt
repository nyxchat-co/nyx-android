package com.nyx.nyxchat.data

import com.nyx.nyxchat.TestNyxChatApplication
import com.nyx.nyxchat.data.pay.NoStore
import com.nyx.nyxchat.data.push.JcaPushKeystore
import com.nyx.nyxchat.data.push.NoPushTokenClient
import com.nyx.nyxchat.data.push.PushState
import com.nyx.nyxchat.data.push.PushStateStore
import com.nyx.nyxchat.data.push.PushTokens
import com.nyx.nyxchat.data.repository.ListedUpdateRepository
import com.nyx.nyxchat.domain.pay.FakeFacts
import com.nyx.nyxchat.domain.pay.FakeUiState
import com.nyx.nyxchat.domain.pay.Plan
import com.nyx.nyxchat.domain.pay.subscriptionUseCase
import com.nyx.nyxchat.domain.version.model.FlexibleUpdate
import com.nyx.nyxchat.domain.version.model.SoftUpdate
import com.nyx.nyxchat.domain.version.model.UpdateChannel
import com.nyx.nyxchat.domain.version.model.UpdateLevel
import com.nyx.nyxchat.ui.update.SIDELOAD_UPDATE_LISTING
import com.nyx.nyxchat.ui.update.target
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.mockito.kotlin.mock
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/** What the foss flavour does where the play flavour talks to Google. */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestNyxChatApplication::class)
class FossDistributionTest {

    @get:Rule
    val folder = TemporaryFolder()

    @Test
    fun `a logout clean-up that owes Firebase deletes finishes with nothing to delete`() = runTest {
        val dir = File(folder.root, "no_backup")
        val store = PushStateStore(JcaPushKeystore()) { dir }
        store.update { PushState.LOGGED_OUT_CLEAN_UP_OWED }

        PushTokens(NoPushTokenClient(), store, Dispatchers.Unconfined) { dir }.deleteAll()

        assertFalse(store.read().firebaseContacted)
    }

    @Test
    fun `the announced build is offered as it is, and no flow starts`() = runTest {
        val updates = ListedUpdateRepository()

        updates.checkFlexibleUpdate(SoftUpdate(UpdateLevel.AVAILABLE, 42))
        assertEquals(FlexibleUpdate.Available(42), updates.flexibleUpdate.value)
        assertFalse(updates.startFlexibleUpdate(launcher = mock()))
        assertFalse(updates.startImmediateUpdate(launcher = mock()))

        updates.checkFlexibleUpdate(null)
        assertEquals(FlexibleUpdate.None, updates.flexibleUpdate.value)
    }

    @Test
    fun `a sideloaded build is not sent to the download page, whose APK is the play build`() {
        val target = UpdateChannel.Sideload.target("de", "com.nyx.nyxchat", SIDELOAD_UPDATE_LISTING)

        assertFalse(target.uri.endsWith("/download/"))
    }

    @Test
    fun `a free account is offered no subscription and a code gives the code plan`() = runTest {
        val facts = FakeFacts()
        val useCase = subscriptionUseCase(FakeUiState(enforcedNow = true), facts, NoStore())

        val free = useCase.current()
        assertFalse(free.canSubscribe)
        assertFalse(free.wantsOffer)

        facts.code = true
        assertEquals(Plan.CODE, useCase.current().plan)
    }
}
