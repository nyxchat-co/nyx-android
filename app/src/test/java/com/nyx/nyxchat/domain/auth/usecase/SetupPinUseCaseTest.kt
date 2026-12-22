package com.nyx.nyxchat.domain.auth.usecase

import com.nyx.nyxchat.data.crypto.KeyVault
import com.nyx.nyxchat.data.crypto.KeyVaultFixture
import com.nyx.nyxchat.domain.repository.OnboardingRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.mockito.Mock
import org.mockito.MockitoAnnotations
import org.mockito.kotlin.any
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.doSuspendableAnswer
import org.mockito.kotlin.never
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import java.io.File
import java.nio.file.Files

/**
 * Unit tests for SetupPinUseCase - critical PIN setup during onboarding
 *
 * These tests verify:
 * 1. PIN validation during setup
 * 2. The PIN is turned into the key vault before storage, with the same [KeyVault] the unlock
 *    and change-PIN paths in `SecurityRepositoryImpl` open, and only the marker record is stored
 * 3. The vault's keys are loaded and the gate is open when setup returns, which the restore flow
 *    needs before it builds the database and Navia
 * 4. Error handling
 *
 * The protector is the production [KeyVault] over a temp directory, with a JCA stand-in for the
 * Keystore and a fast stand-in for Argon2, since the JVM has neither.
 */
class SetupPinUseCaseTest {
    @Mock
    private lateinit var onboardingRepository: OnboardingRepository

    private val dir: File = Files.createTempDirectory("setup-pin").toFile()
    private val fixture = KeyVaultFixture(dir)

    private lateinit var setupPinUseCase: SetupPinUseCase

    @Before
    fun setup() {
        MockitoAnnotations.openMocks(this)
        setupPinUseCase = SetupPinUseCase(onboardingRepository, fixture.vault)
    }

    @After
    fun tearDown() {
        dir.deleteRecursively()
    }

    @Test
    fun `successful PIN setup returns Success`() = runTest {
        // Given
        val validPin = "123456"

        // When
        val result = setupPinUseCase(SetupPinUseCase.Params(validPin))

        // Then
        assertTrue(result is SetupPinUseCase.Result.Success)

        // Setup stores the marker, and the vault the unlock path opens opens for this PIN only
        verify(onboardingRepository).setPin(KeyVault.RECORD_MARKER)
        fixture.gate.close()
        assertEquals(KeyVault.Unlock.Opened, runBlocking { fixture.vault.unlockWithPin(validPin) })
        assertEquals(KeyVault.Unlock.Mismatch, runBlocking { fixture.vault.unlockWithPin("654321") })
    }

    @Test
    fun `protect leaves the gate open with keys, for the restore that builds the stores before onboarding completes`() = runTest {
        // Given - a gate that holds nothing
        assertTrue(fixture.gate.isCleared)

        // When
        setupPinUseCase(SetupPinUseCase.Params("123456"))

        // Then
        assertTrue(fixture.gate.isOpen)
        assertFalse(fixture.gate.isCleared)
        assertEquals(32, fixture.gate.dbPassphrase().size)
        assertEquals(32, fixture.gate.naviaSeed().size)
    }

    @Test
    fun `the stored record is the vault marker, never the PIN or the SHA-256 of it`() = runTest {
        val pins = listOf("000000", "123456", "999999", "482915", "010101")

        pins.forEach { pin ->
            setupPinUseCase(SetupPinUseCase.Params(pin))
        }

        val captor = argumentCaptor<String>()
        verify(onboardingRepository, times(pins.size)).setPin(captor.capture())
        captor.allValues.forEach { record ->
            assertEquals("v3:vault", record)
            assertFalse(record.matches(Regex("[0-9a-f]{64}")))
        }
        assertFalse(captor.allValues.contains(SHA256_OF_123456))
    }

    @Test
    fun `a PIN that is not six digits returns Error`() = runTest {
        listOf("", "12345", "1234567", "abcdef", "      ", "12345a").forEach { badPin ->
            val result = setupPinUseCase(SetupPinUseCase.Params(badPin))

            assertEquals("PIN must be 6 digits", (result as SetupPinUseCase.Result.Error).message)
        }
        verify(onboardingRepository, never()).setPin(any())
    }

    @Test
    fun `the parameters' text carries no PIN`() {
        assertFalse(SetupPinUseCase.Params("hunter2hunter2").toString().contains("hunter2"))
    }

    @Test
    fun `repository error returns Error with message`() = runTest {
        // Given
        whenever(onboardingRepository.setPin(any())).thenThrow(RuntimeException("Repository error"))

        // When
        val result = setupPinUseCase(SetupPinUseCase.Params("123456"))

        // Then
        assertTrue(result is SetupPinUseCase.Result.Error)
        assertEquals("Repository error", (result as SetupPinUseCase.Result.Error).message)
    }

    @Test
    fun `should return Error and store nothing when the KEK key cannot be used`() = runTest {
        // Given
        fixture.kekMac.keystoreFails = true

        // When
        val result = setupPinUseCase(SetupPinUseCase.Params("123456"))

        // Then - the Keystore's own message stays off the screen, and no vault is half made
        assertTrue(result is SetupPinUseCase.Result.Error)
        assertEquals("Failed to setup PIN", (result as SetupPinUseCase.Result.Error).message)
        verify(onboardingRepository, never()).setPin(any())
        assertFalse(fixture.vaultFile.exists())
        assertFalse(fixture.gate.isOpen)
    }

    @Test
    fun `should rethrow cancellation from setPin`() = runTest {
        // Given - the caller's scope is cancelled while the PIN record is being stored
        whenever(onboardingRepository.setPin(any())).doSuspendableAnswer { throw CancellationException("x") }

        // When / Then - the cancellation propagates instead of surfacing as a PIN setup error
        val thrown = assertThrows(CancellationException::class.java) {
            runBlocking { setupPinUseCase(SetupPinUseCase.Params("123456")) }
        }
        assertEquals("x", thrown.message)
        verify(onboardingRepository).setPin(any())
    }

    @Test
    fun `PIN is protected before storage`() = runTest {
        // Given
        val pin = "999999"

        // When
        setupPinUseCase(SetupPinUseCase.Params(pin))

        // Then
        verify(onboardingRepository, never()).setPin(pin) // The plain PIN stays out of storage
        val captor = argumentCaptor<String>()
        verify(onboardingRepository).setPin(captor.capture())
        assertFalse(captor.firstValue.contains(pin))
    }

    @Test
    fun `different PINs make vaults that open for their own PIN only`() = runTest {
        // Given
        val pin1 = "111111"
        val pin2 = "222222"

        // When - the user sets a PIN, goes back, and sets another
        setupPinUseCase(SetupPinUseCase.Params(pin1))
        setupPinUseCase(SetupPinUseCase.Params(pin2))

        // Then
        fixture.gate.close()
        assertEquals(KeyVault.Unlock.Mismatch, fixture.vault.unlockWithPin(pin1))
        assertEquals(KeyVault.Unlock.Opened, fixture.vault.unlockWithPin(pin2))
    }

    private companion object {
        /** SHA-256("123456") as lowercase hex, computed independently of the app code. */
        const val SHA256_OF_123456 = "8d969eef6ecad3c29a3a629280e686cf0c3f5d5a86aff3ca12020c923adc6c92"
    }
}
