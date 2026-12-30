package com.nyx.nyxchat.domain.security.usecase

import com.nyx.nyxchat.domain.security.model.DeviceIntegrity
import com.nyx.nyxchat.domain.security.model.DeviceIntegrityStatus
import com.nyx.nyxchat.domain.security.repository.DeviceIntegrityRepository
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever

/**
 * Unit tests for [ObserveDeviceIntegrityUseCase]: the warning is raised exactly when the device is
 * insecure and the security policy withholds use of the app.
 */
class ObserveDeviceIntegrityUseCaseTest {

    private val repository: DeviceIntegrityRepository = mock()
    private val useCase = ObserveDeviceIntegrityUseCase(repository)

    private val rooted = DeviceIntegrity(
        isSecure = false,
        isRooted = true,
        threatLevel = DeviceIntegrity.ThreatLevel.MEDIUM,
        rootDetails = listOf("SU_BINARY"),
        findings = setOf(DeviceIntegrity.Finding.ROOTED),
    )

    @Test
    fun `raises the warning when the device is insecure and the policy withholds use`() = runTest {
        whenever(repository.observeDeviceIntegrity()).thenReturn(flowOf(rooted))
        whenever(repository.isAppUsageAllowed()).thenReturn(false)

        val statuses = useCase().toList()

        assertEquals(listOf(DeviceIntegrityStatus(integrity = rooted, requiresWarning = true, pendingFindings = listOf(DeviceIntegrity.Finding.ROOTED))), statuses)
    }

    @Test
    fun `stays quiet when the policy allows use despite the findings`() = runTest {
        whenever(repository.observeDeviceIntegrity()).thenReturn(flowOf(rooted))
        whenever(repository.isAppUsageAllowed()).thenReturn(true)

        val statuses = useCase().toList()

        assertEquals(listOf(DeviceIntegrityStatus(integrity = rooted, requiresWarning = false, pendingFindings = listOf(DeviceIntegrity.Finding.ROOTED))), statuses)
    }

    @Test
    fun `stays quiet on a secure device without consulting the policy`() = runTest {
        whenever(repository.observeDeviceIntegrity()).thenReturn(flowOf(DeviceIntegrity()))
        whenever(repository.isAppUsageAllowed()).thenReturn(false)

        val statuses = useCase().toList()

        assertEquals(listOf(DeviceIntegrityStatus(integrity = DeviceIntegrity(), requiresWarning = false, pendingFindings = emptyList())), statuses)
        verify(repository, never()).isAppUsageAllowed()
    }

    @Test
    fun `reads the policy again for every check, including a repeat of the same findings`() = runTest {
        // Given - the user acknowledged the risk between the two checks
        whenever(repository.observeDeviceIntegrity()).thenReturn(flowOf(rooted, rooted))
        whenever(repository.isAppUsageAllowed()).thenReturn(false, true)

        val statuses = useCase().toList()

        assertEquals(listOf(true, false), statuses.map { it.requiresWarning })
        verify(repository, times(2)).isAppUsageAllowed()
    }
}
