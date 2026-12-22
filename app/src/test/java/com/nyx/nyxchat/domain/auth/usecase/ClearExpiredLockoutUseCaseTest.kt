package com.nyx.nyxchat.domain.auth.usecase

import com.nyx.nyxchat.domain.repository.SecurityRepository
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Test
import org.mockito.Mock
import org.mockito.MockitoAnnotations
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever

/**
 * Unit tests for ClearExpiredLockoutUseCase - expired lockout cleanup
 *
 * These tests focus on BUSINESS LOGIC:
 * 1. Exception handling and error propagation
 * 2. Idempotent behavior (safe to call multiple times)
 * 3. Business requirements for lockout clearing
 *
 * Security Critical: Ensures expired lockouts are properly cleared
 */
class ClearExpiredLockoutUseCaseTest {
    @Mock
    private lateinit var securityRepository: SecurityRepository

    private lateinit var clearExpiredLockoutUseCase: ClearExpiredLockoutUseCase

    @Before
    fun setup() {
        MockitoAnnotations.openMocks(this)
        clearExpiredLockoutUseCase = ClearExpiredLockoutUseCase(securityRepository)
    }

    @Test
    fun `clearing asks the repository to clear the expired lockout`() = runTest {
        clearExpiredLockoutUseCase()

        verify(securityRepository).clearExpiredLockout()
    }

    @Test
    fun `a repository failure reaches the caller, and a later call works again`() = runTest {
        whenever(securityRepository.clearExpiredLockout())
            .thenThrow(RuntimeException("System error during lockout clearing"))
            .thenReturn(Unit)

        val failure = assertThrows(RuntimeException::class.java) { runBlocking { clearExpiredLockoutUseCase() } }
        clearExpiredLockoutUseCase()

        assertEquals("System error during lockout clearing", failure.message)
        verify(securityRepository, times(2)).clearExpiredLockout()
    }
}
