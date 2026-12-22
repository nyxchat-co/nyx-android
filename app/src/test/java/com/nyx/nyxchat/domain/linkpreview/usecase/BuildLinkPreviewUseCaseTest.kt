package com.nyx.nyxchat.domain.linkpreview.usecase

import com.nyx.nyxchat.domain.linkpreview.LinkPreviewSettingRepository
import com.nyx.nyxchat.domain.linkpreview.LinkPreviewSource
import com.nyx.nyxchat.domain.model.LinkPreview
import com.nyx.nyxchat.domain.model.NetworkStatus
import com.nyx.nyxchat.domain.repository.NetworkConnectivityRepository
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoInteractions
import org.mockito.kotlin.whenever

class BuildLinkPreviewUseCaseTest {

    private val setting: LinkPreviewSettingRepository = mock()
    private val source: LinkPreviewSource = mock()
    private val networkStatus = MutableStateFlow(NetworkStatus.CONNECTED)
    private val network: NetworkConnectivityRepository = mock { on { this.networkStatus } doReturn networkStatus }
    private val useCase = BuildLinkPreviewUseCase(setting, source, network)
    private val url = "https://example.org/a"

    @Test
    fun `fetches nothing in a whistle thread, setting on or off`() = runTest {
        whenever(setting.isEnabled()).thenReturn(true)

        assertNull(useCase(BuildLinkPreviewUseCase.Params(url, isWhistle = true)))

        verifyNoInteractions(source)
    }

    @Test
    fun `fetches nothing while the setting is off`() = runTest {
        whenever(setting.isEnabled()).thenReturn(false)

        assertNull(useCase(BuildLinkPreviewUseCase.Params(url, isWhistle = false)))

        verify(source, never()).fetch(any())
    }

    @Test
    fun `fetches nothing while the system reports no network, so the composer never waits on it`() = runTest {
        whenever(setting.isEnabled()).thenReturn(true)
        networkStatus.value = NetworkStatus.NO_CONNECTION

        assertNull(useCase(BuildLinkPreviewUseCase.Params(url, isWhistle = false)))

        verifyNoInteractions(source)
    }

    @Test
    fun `still fetches on a poor connection, which the system only hints at`() = runTest {
        val preview = LinkPreview(url, "Example")
        whenever(setting.isEnabled()).thenReturn(true)
        whenever(source.fetch(url)).thenReturn(preview)
        networkStatus.value = NetworkStatus.POOR_CONNECTION

        assertEquals(preview, useCase(BuildLinkPreviewUseCase.Params(url, isWhistle = false)))
    }

    @Test
    fun `fetches in a chat with the setting on`() = runTest {
        val preview = LinkPreview(url, "Example")
        whenever(setting.isEnabled()).thenReturn(true)
        whenever(source.fetch(url)).thenReturn(preview)

        assertEquals(preview, useCase(BuildLinkPreviewUseCase.Params(url, isWhistle = false)))
    }

    @Test
    fun `the params say nothing about the address`() {
        assertEquals("Params(isWhistle=false)", BuildLinkPreviewUseCase.Params(url, false).toString())
    }
}
