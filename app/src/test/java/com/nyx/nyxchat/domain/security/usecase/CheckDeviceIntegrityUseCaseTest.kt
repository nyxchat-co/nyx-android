package com.nyx.nyxchat.domain.security.usecase

import com.nyx.nyxchat.domain.security.repository.DeviceIntegrityRepository
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoMoreInteractions

/**
 * Unit tests for [CheckDeviceIntegrityUseCase]: it runs the repository's check and nothing else.
 */
class CheckDeviceIntegrityUseCaseTest {

    private val repository: DeviceIntegrityRepository = mock()
    private val useCase = CheckDeviceIntegrityUseCase(repository)

    @Test
    fun `runs the device integrity check`() = runTest {
        useCase()

        verify(repository).checkDeviceIntegrity()
        verifyNoMoreInteractions(repository)
    }
}
