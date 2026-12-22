package com.nyx.nyxchat.domain.security.usecase

import com.nyx.nyxchat.domain.security.repository.DeviceIntegrityRepository
import org.junit.Test
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoMoreInteractions

/**
 * Unit tests for [AcknowledgeDeviceIntegrityRiskUseCase]: it records the acknowledgement and
 * leaves the checks alone.
 */
class AcknowledgeDeviceIntegrityRiskUseCaseTest {

    private val repository: DeviceIntegrityRepository = mock()
    private val useCase = AcknowledgeDeviceIntegrityRiskUseCase(repository)

    @Test
    fun `records the risk acknowledgement`() {
        useCase()

        verify(repository).acknowledgeRisk()
        verifyNoMoreInteractions(repository)
    }
}
