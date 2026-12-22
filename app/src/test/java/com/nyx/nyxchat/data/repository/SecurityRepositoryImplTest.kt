package com.nyx.nyxchat.data.repository

import com.nyx.nyxchat.data.crypto.KeyVault
import com.nyx.nyxchat.data.crypto.KeyVaultFixture
import com.nyx.nyxchat.data.local.preferences.UserPreferences
import com.nyx.nyxchat.data.security.FakeMonotonicClock
import com.nyx.nyxchat.data.security.JcaPinMacKey
import com.nyx.nyxchat.data.security.PinAttemptManager
import com.nyx.nyxchat.data.security.PinMacKey
import com.nyx.nyxchat.domain.model.AuthenticationResult
import com.nyx.nyxchat.domain.model.FailureReason
import com.nyx.nyxchat.domain.repository.DuressPinChange
import com.nyx.nyxchat.domain.repository.PinChange
import com.nyx.nyxchat.domain.security.DuressResponse
import com.nyx.nyxchat.domain.security.PresenceCheck
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import java.io.File
import java.nio.file.Files
import java.security.GeneralSecurityException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * The PIN paths of [SecurityRepositoryImpl] over a real [KeyVault] (fake Argon2, JCA stand-in for
 * the Keystore) and the real [PinAttemptManager]: unlock by opening the vault, change-PIN
 * re-wrapping the vault, attempt counting and lockout as before, a lost KEK key or a missing vault
 * that denies without counting, and the record mutex, which keeps a concurrent guess from slipping
 * past a lockout.
 *
 * [UserPreferences] is backed by one field here, the attempt record, since its EncryptedSharedPreferences need an
 * AndroidKeyStore; the KEK key is a [JcaPinMacKey] for the same reason, behind a [GatedPinMacKey]
 * that the race test uses to hold one call mid-way.
 */
class SecurityRepositoryImplTest {
    private val attemptInfo = MutableStateFlow<PinAttemptManager.AttemptInfo?>(null)

    /** Every write of the attempts, with whether it was a `commit()`. */
    private val attemptWrites = mutableListOf<Pair<PinAttemptManager.AttemptInfo, Boolean>>()
    private val clock = FakeMonotonicClock()

    /** Whether a durable write of the attempts reaches the disk; when it does not, nothing is stored. */
    private var diskTakesAttempts = true

    private val userPreferences: UserPreferences = mock {
        on { getPinAttemptInfo() } doReturn attemptInfo
        on { currentPinAttemptInfo() } doAnswer { attemptInfo.value }
        on { setPinAttemptInfo(any(), any()) } doAnswer {
            val durable = it.getArgument<Boolean>(1)
            attemptWrites += it.getArgument<PinAttemptManager.AttemptInfo>(0) to durable
            val written = diskTakesAttempts || !durable
            if (written) attemptInfo.value = it.getArgument(0)
            written
        }
    }

    private val dir: File = Files.createTempDirectory("security-repo").toFile()
    private val kekMac = JcaPinMacKey()
    private val gate = GatedPinMacKey(kekMac)
    private val fixture = KeyVaultFixture(dir)
    private val pinAttemptManager = PinAttemptManager(userPreferences, clock)

    /** A vault whose KEK key is the gated one. */
    private val vault = KeyVault(
        vaultFile = fixture.vaultFile,
        strayStores = { emptyList() },
        pinKek = com.nyx.nyxchat.data.crypto.PinKek(fixture.argon2, gate),
        biometricKeyWrap = fixture.bioWrap,
        keyGate = fixture.gate,
        ioDispatcher = Dispatchers.IO,
    )

    /** What runs on a duress PIN: it counts its runs, and records what the attempt counter said when it ran. */
    private val duressResponse = object : DuressResponse {
        var runs = 0
        val attemptsWhenRun = mutableListOf<Int>()
        var failure: Exception? = null

        override suspend fun run() {
            runs++
            attemptsWhenRun += failedAttempts
            failure?.let { throw it }
        }
    }

    /** The presence check: not past its deadline unless a test says so. */
    private val presenceCheck: PresenceCheck = mock { onBlocking { confirm() } doReturn false }

    private val repository = SecurityRepositoryImpl(
        userPreferences = userPreferences,
        pinAttemptManager = pinAttemptManager,
        rootDetector = mock(),
        keyVault = vault,
        duressResponse = dagger.Lazy { duressResponse },
        presenceCheck = dagger.Lazy { presenceCheck },
    )

    @After
    fun tearDown() {
        dir.deleteRecursively()
    }

    /** A vault for [PIN], as PIN setup made it. */
    private fun setUpVault(pin: String = PIN) {
        runBlocking { vault.create(pin) }
        fixture.gate.close()
    }

    private val failedAttempts: Int get() = attemptInfo.value?.failedAttempts ?: 0

    @Test
    fun `should unlock with the right PIN, load the keys and reset the attempts`() = runTest {
        // Given
        setUpVault()
        repository.verifyPin(WRONG_PIN)
        assertEquals(1, failedAttempts)

        // When
        val result = repository.verifyPin(PIN)

        // Then - the vault is the check, and the keys wait in the gate
        assertEquals(AuthenticationResult.Success, result)
        assertEquals(0, failedAttempts)
        assertFalse(fixture.gate.isCleared)
        assertFalse("the repository loads the keys and does not open the gate", fixture.gate.isOpen)
    }

    @Test
    fun `should confirm the presence check once for the right PIN, and not for a wrong one or an unverifiable one`() = runTest {
        setUpVault()
        repository.verifyPin(WRONG_PIN)
        verify(presenceCheck, never()).confirm()

        repository.verifyPin(PIN)
        verify(presenceCheck, times(1)).confirm()

        kekMac.loseKey()
        repository.verifyPin(PIN)
        verify(presenceCheck, times(1)).confirm()
    }

    @Test
    fun `should fail the unlock like a duress PIN when the presence check erases`() = runTest {
        setUpVault()
        whenever(presenceCheck.confirm()).thenReturn(true)

        val result = repository.verifyPin(PIN)

        assertEquals(AuthenticationResult.Failure(FailureReason.INVALID_CREDENTIALS), result)
    }

    @Test
    fun `should count a failed attempt for a wrong PIN`() = runTest {
        // Given
        setUpVault()

        // When
        val result = repository.verifyPin(WRONG_PIN)

        // Then
        assertEquals(AuthenticationResult.Failure(FailureReason.INVALID_CREDENTIALS), result)
        assertEquals(1, failedAttempts)
        assertTrue(fixture.gate.isCleared)
    }

    @Test
    fun `should lock out after five wrong PINs as before, and never reach the vault while locked`() = runTest {
        // Given
        setUpVault()

        // When
        val results = (1..5).map { repository.verifyPin(WRONG_PIN) }
        val derivationsAtLockout = fixture.argon2.calls
        val whileLocked = repository.verifyPin(PIN)

        // Then - the lockout check runs before any Argon2
        results.take(4).forEach { assertEquals(AuthenticationResult.Failure(FailureReason.INVALID_CREDENTIALS), it) }
        assertTrue(results.last() is AuthenticationResult.LockedOut)
        assertTrue(whileLocked is AuthenticationResult.LockedOut)
        assertEquals(derivationsAtLockout, fixture.argon2.calls)
        assertTrue(fixture.gate.isCleared)
    }

    @Test
    fun `should lock out for 5 minutes after the first lockout ended in its last second`() = runTest {
        // Given - The first lockout, run down to its last second and ended there
        setUpVault()
        repeat(5) { repository.verifyPin(WRONG_PIN) }
        clock.advance(attemptInfo.value!!.lockoutDurationMs - 1_900)
        repository.clearExpiredLockout()
        assertEquals(0L, attemptInfo.value?.lockoutDurationMs)

        // When
        val results = (1..5).map { repository.verifyPin(WRONG_PIN) }

        // Then - The second lockout is the next step of the ladder
        val lockedOut = results.last()
        assertTrue(lockedOut is AuthenticationResult.LockedOut)
        assertTrue(
            "Second lockout should be 5 minutes, was $lockedOut",
            (lockedOut as AuthenticationResult.LockedOut).remainingSeconds in 298L..300L,
        )
        assertEquals(10, attemptInfo.value?.totalFailedAttempts)
    }

    @Test
    fun `should count the attempt, on disk, before the vault is asked`() = runBlocking {
        // Given
        setUpVault()
        attemptWrites.clear()

        // When - a wrong PIN is held in the middle of its check
        val check = coroutineScope {
            gate.holdNext(GatedPinMacKey.Call.EXISTING)
            val held = async(Dispatchers.IO) { repository.verifyPin(WRONG_PIN) }
            gate.awaitHeld()
            val countedWhileChecking = failedAttempts
            val lastWriteWasCommit = attemptWrites.lastOrNull()?.second
            gate.release()
            held.await()
            Triple(countedWhileChecking, lastWriteWasCommit, attemptWrites.size)
        }

        // Then - the process could be killed here and the guess would still be used
        assertEquals("counted before the check ends", 1, check.first)
        assertEquals("written with commit", true, check.second)
    }

    @Test
    fun `should not check the PIN when the attempt cannot be written, so a kill cannot hand the guess back`() = runTest {
        // Given - a full storage: the commit of the attempt fails
        setUpVault()
        diskTakesAttempts = false
        val argon2CallsBefore = fixture.argon2.calls

        // When
        val result = repository.verifyPin(PIN)

        // Then - the vault is never asked, even for the right PIN, and nothing is counted
        assertEquals(AuthenticationResult.Failure(FailureReason.SYSTEM_ERROR), result)
        assertEquals(argon2CallsBefore, fixture.argon2.calls)
        assertEquals(0, failedAttempts)
        assertTrue("no keys were loaded", fixture.gate.isCleared)
    }

    @Test
    fun `should not change the PIN when the attempt cannot be written`() = runTest {
        // Given
        setUpVault()
        val before = fixture.vaultFile.readBytes()
        diskTakesAttempts = false
        val argon2CallsBefore = fixture.argon2.calls

        // When / Then
        assertThrows(GeneralSecurityException::class.java) {
            runBlocking { repository.updatePin(PIN, NEW_PIN) }
        }
        assertEquals(argon2CallsBefore, fixture.argon2.calls)
        assertArrayEquals(before, fixture.vaultFile.readBytes())
        assertEquals(0, failedAttempts)
    }

    @Test
    fun `should keep the lockout of a device that rebooted at its full length`() = runTest {
        // Given - locked out early in a boot, then the device boots again and runs on past the lockout's end
        clock.elapsedMs = 10_000
        setUpVault()
        repeat(5) { repository.verifyPin(WRONG_PIN) }
        clock.reboot(elapsedAfterBootMs = 90_000)
        val afterReboot = SecurityRepositoryImpl(
            userPreferences = userPreferences,
            pinAttemptManager = PinAttemptManager(userPreferences, clock),
            rootDetector = mock(),
            keyVault = vault,
            duressResponse = dagger.Lazy { duressResponse },
            presenceCheck = dagger.Lazy { presenceCheck },
        )

        // When
        val result = afterReboot.verifyPin(PIN)

        // Then - refused, with the whole minute still to go, and the vault never asked
        assertTrue(result is AuthenticationResult.LockedOut)
        assertTrue((result as AuthenticationResult.LockedOut).remainingSeconds in 59L..60L)
    }

    @Test
    fun `should deny without counting when there is no vault`() = runTest {
        // Given - no vault, as on a device that holds nothing of a finished setup

        // When
        val result = repository.verifyPin(PIN)

        // Then - nothing can be checked, so nothing is counted and nothing is written
        assertEquals(AuthenticationResult.Failure(FailureReason.SYSTEM_ERROR), result)
        assertEquals(0, failedAttempts)
        assertFalse(fixture.vaultFile.exists())
        assertEquals(0, fixture.argon2.calls)
    }

    @Test
    fun `should deny without counting when the KEK key is gone`() = runTest {
        // Given
        setUpVault()
        kekMac.loseKey()

        // When
        val result = repository.verifyPin(PIN)

        // Then - no unlock, no attempt counted, the vault kept for a key that may come back
        assertEquals(AuthenticationResult.Failure(FailureReason.SYSTEM_ERROR), result)
        assertEquals(0, failedAttempts)
        assertTrue(fixture.vaultFile.exists())
    }

    @Test
    fun `should deny without counting when the Keystore fails`() = runTest {
        // Given
        setUpVault()
        kekMac.keystoreFails = true

        // When
        val result = repository.verifyPin(PIN)

        // Then
        assertEquals(AuthenticationResult.Failure(FailureReason.SYSTEM_ERROR), result)
        assertEquals(0, failedAttempts)
    }

    @Test
    fun `should change the PIN by re-wrapping the vault`() = runTest {
        // Given
        setUpVault()

        // When
        val changed = repository.updatePin(PIN, NEW_PIN)

        // Then
        assertEquals(PinChange.CHANGED, changed)
        assertEquals(AuthenticationResult.Success, repository.verifyPin(NEW_PIN))
        assertEquals(AuthenticationResult.Failure(FailureReason.INVALID_CREDENTIALS), repository.verifyPin(PIN))
    }

    @Test
    fun `should not change the PIN when the current PIN is wrong`() = runTest {
        // Given
        setUpVault()
        val before = fixture.vaultFile.readBytes()

        // When
        val changed = repository.updatePin(WRONG_PIN, NEW_PIN)

        // Then
        assertEquals(PinChange.INCORRECT_CURRENT, changed)
        assertArrayEquals(before, fixture.vaultFile.readBytes())
        assertEquals(1, failedAttempts)
    }

    @Test
    fun `should count wrong current PINs toward the same lockout and refuse once locked out`() = runTest {
        // Given
        setUpVault()
        val before = fixture.vaultFile.readBytes()

        // When - wrong PINs up to the lockout
        repeat(com.nyx.nyxchat.constants.AppConstants.Security.MAX_PIN_ATTEMPTS) { repository.updatePin(WRONG_PIN, NEW_PIN) }

        // Then - locked out: even the right current PIN is refused, and the login shows the lockout
        assertTrue(attemptInfo.value!!.lockoutDurationMs > 0)
        assertEquals(PinChange.INCORRECT_CURRENT, repository.updatePin(PIN, NEW_PIN))
        assertArrayEquals(before, fixture.vaultFile.readBytes())
        assertTrue(repository.verifyPin(PIN) is AuthenticationResult.LockedOut)
    }

    @Test
    fun `should reset the attempts when the PIN is changed with the right current PIN`() = runTest {
        setUpVault()
        repository.updatePin(WRONG_PIN, NEW_PIN)
        assertEquals(1, failedAttempts)

        assertEquals(PinChange.CHANGED, repository.updatePin(PIN, NEW_PIN))

        assertEquals(0, failedAttempts)
    }

    @Test
    fun `should refuse to change the PIN when the KEK key is gone`() = runTest {
        // Given
        setUpVault()
        val before = fixture.vaultFile.readBytes()
        kekMac.loseKey()

        // When / Then
        assertThrows(GeneralSecurityException::class.java) {
            runBlocking { repository.updatePin(PIN, NEW_PIN) }
        }
        assertArrayEquals(before, fixture.vaultFile.readBytes())
    }

    @Test
    fun `should not check a guess while an earlier wrong one can still lock the PIN out`() = runBlocking {
        // Given - one wrong PIN short of the lockout
        setUpVault()
        repeat(4) { repository.verifyPin(WRONG_PIN) }
        assertEquals(4, failedAttempts)

        // When - the right PIN comes in while the fifth wrong one is being checked
        val (fifth, next) = race(
            hold = GatedPinMacKey.Call.EXISTING,
            held = { repository.verifyPin(WRONG_PIN) },
            concurrent = { repository.verifyPin(PIN) },
        )

        // Then - the fifth locked the PIN out, and the next guess met the lockout, unchecked and
        // uncounted (the lockout starts the attempt count again, and keeps the total)
        assertTrue(fifth is AuthenticationResult.LockedOut)
        assertTrue(next is AuthenticationResult.LockedOut)
        assertEquals(5, attemptInfo.value?.totalFailedAttempts)
    }

    /**
     * Starts [held] and holds its next [hold] call to the PIN key, then starts [concurrent] and
     * gives it [SETTLE_MS] to run to its end, then lets [held] go and returns both results.
     *
     * With the record mutex, [concurrent] waits for [held] the whole time; without it, it runs
     * through inside the window, and the outcome shows the race. A slow machine can only make the
     * test miss a missing mutex, never fail with it in place. Real time, so under [runBlocking].
     */
    private suspend fun <A, B> race(hold: GatedPinMacKey.Call, held: suspend () -> A, concurrent: suspend () -> B): Pair<A, B> = coroutineScope {
        gate.holdNext(hold)
        val first = async(Dispatchers.IO) { held() }
        gate.awaitHeld()
        val second = async(Dispatchers.IO) { concurrent() }
        withTimeoutOrNull(SETTLE_MS) { second.join() }
        gate.release()
        first.await() to second.await()
    }

    /**
     * A [PinMacKey] that passes every call to [delegate], except the next call of the kind given to
     * [holdNext], which it holds, once, until [release].
     */
    private class GatedPinMacKey(private val delegate: PinMacKey) : PinMacKey {
        enum class Call { CREATING, EXISTING }

        private val armed = AtomicReference<Call?>(null)
        private val held = CountDownLatch(1)
        private val released = CountDownLatch(1)

        fun holdNext(call: Call) = armed.set(call)

        fun awaitHeld() = check(held.await(WAIT_S, TimeUnit.SECONDS)) { "no PIN key call was held" }

        fun release() = released.countDown()

        override fun macCreatingKey(data: ByteArray): ByteArray {
            holdIf(Call.CREATING)
            return delegate.macCreatingKey(data)
        }

        override fun macWithExistingKey(data: ByteArray): ByteArray? {
            holdIf(Call.EXISTING)
            return delegate.macWithExistingKey(data)
        }

        override fun delete() = delegate.delete()

        private fun holdIf(call: Call) {
            if (armed.compareAndSet(call, null)) {
                held.countDown()
                check(released.await(WAIT_S, TimeUnit.SECONDS)) { "the held PIN key call was never released" }
            }
        }
    }

    // the duress PIN

    /** A vault for [PIN] with [DURESS] set as its duress PIN, locked. */
    private fun setUpVaultWithDuressPin() {
        runBlocking {
            vault.create(PIN)
            vault.setDuressPin(PIN, DURESS)
        }
        fixture.gate.close()
    }

    @Test
    fun `should run the duress response exactly once for the duress PIN and answer a plain wrong PIN`() = runTest {
        setUpVaultWithDuressPin()

        val result = repository.verifyPin(DURESS)

        assertEquals(AuthenticationResult.Failure(FailureReason.INVALID_CREDENTIALS), result)
        assertEquals(1, duressResponse.runs)
        assertTrue("no keys were loaded", fixture.gate.isCleared)
        assertFalse("the vault is gone", fixture.vaultFile.exists())
    }

    @Test
    fun `should have the attempt on disk before the vault is asked and neither refund nor reset it for the duress PIN`() = runTest {
        setUpVaultWithDuressPin()
        attemptWrites.clear()

        repository.verifyPin(DURESS)

        // Counted before the response ran, as a process kill in the middle of it would need
        assertEquals(listOf(1), duressResponse.attemptsWhenRun)
        assertEquals("the attempt stays counted", 1, failedAttempts)
        assertEquals("one durable write and nothing after it", 1, attemptWrites.size)
        assertEquals(true, attemptWrites.single().second)
    }

    @Test
    fun `should not run the response for a wrong PIN or the right one`() = runTest {
        setUpVaultWithDuressPin()

        repository.verifyPin(WRONG_PIN)
        repository.verifyPin(PIN)

        assertEquals(0, duressResponse.runs)
    }

    @Test
    fun `should not check the duress PIN while locked out, and not run the response`() = runTest {
        setUpVaultWithDuressPin()
        repeat(5) { repository.verifyPin(WRONG_PIN) }
        val argonBefore = fixture.argon2.calls

        val result = repository.verifyPin(DURESS)

        assertTrue(result is AuthenticationResult.LockedOut)
        assertEquals(argonBefore, fixture.argon2.calls)
        assertEquals(0, duressResponse.runs)
        assertTrue("the vault is still there", fixture.vaultFile.exists())
    }

    @Test
    fun `should answer a plain wrong PIN when the response itself fails`() = runTest {
        setUpVaultWithDuressPin()
        duressResponse.failure = IllegalStateException("wipe broke")

        val result = repository.verifyPin(DURESS)

        assertEquals(AuthenticationResult.Failure(FailureReason.INVALID_CREDENTIALS), result)
        assertEquals(1, duressResponse.runs)
    }

    @Test
    fun `should run the response and report an incorrect current PIN when the duress PIN is given to change the PIN`() = runTest {
        setUpVaultWithDuressPin()

        val result = repository.updatePin(DURESS, NEW_PIN)

        assertEquals(PinChange.INCORRECT_CURRENT, result)
        assertEquals(1, duressResponse.runs)
        assertEquals(1, failedAttempts)
    }

    @Test
    fun `should report that a PIN change cleared the duress PIN only when one was set`() = runTest {
        setUpVault()
        assertEquals(PinChange.CHANGED, repository.updatePin(PIN, NEW_PIN))

        setUpVaultWithDuressPin()
        assertEquals(PinChange.CHANGED_DURESS_PIN_CLEARED, repository.updatePin(PIN, NEW_PIN))
        assertEquals(0, duressResponse.runs)
    }

    @Test
    fun `should set the duress PIN after a PIN step, and report it set while the session holds the keys`() = runTest {
        setUpVault()
        repository.verifyPin(PIN)
        assertFalse(repository.isDuressPinSet())

        assertEquals(DuressPinChange.DONE, repository.setDuressPin(PIN, DURESS))
        assertTrue(repository.isDuressPinSet())
        assertEquals(DuressPinChange.DONE, repository.clearDuressPin(PIN))
        assertFalse(repository.isDuressPinSet())
    }

    @Test
    fun `should count a wrong current PIN of a duress change toward the same lockout and refuse when locked out`() = runTest {
        setUpVault()
        val before = fixture.vaultFile.readBytes()

        assertEquals(DuressPinChange.INCORRECT_CURRENT, repository.setDuressPin(WRONG_PIN, DURESS))
        assertEquals(1, failedAttempts)
        assertEquals(DuressPinChange.INCORRECT_CURRENT, repository.clearDuressPin(WRONG_PIN))
        assertEquals(2, failedAttempts)
        repeat(3) { repository.setDuressPin(WRONG_PIN, DURESS) }

        // Locked out: the right PIN is refused before the vault is asked
        val argonBefore = fixture.argon2.calls
        assertEquals(DuressPinChange.INCORRECT_CURRENT, repository.setDuressPin(PIN, DURESS))
        assertEquals(DuressPinChange.INCORRECT_CURRENT, repository.clearDuressPin(PIN))
        assertEquals(argonBefore, fixture.argon2.calls)
        assertArrayEquals(before, fixture.vaultFile.readBytes())
        assertTrue(repository.verifyPin(PIN) is AuthenticationResult.LockedOut)
    }

    @Test
    fun `should reset the attempts when a duress change is made with the right current PIN`() = runTest {
        setUpVault()
        repository.setDuressPin(WRONG_PIN, DURESS)
        assertEquals(1, failedAttempts)

        assertEquals(DuressPinChange.DONE, repository.setDuressPin(PIN, DURESS))
        assertEquals(0, failedAttempts)

        repository.clearDuressPin(WRONG_PIN)
        assertEquals(1, failedAttempts)
        assertEquals(DuressPinChange.DONE, repository.clearDuressPin(PIN))
        assertEquals(0, failedAttempts)
    }

    @Test
    fun `should report a duress PIN that is the PIN or the wrong format, and count the right current PIN as right`() = runTest {
        setUpVault()
        repository.setDuressPin(WRONG_PIN, DURESS)
        assertEquals(1, failedAttempts)

        assertEquals(DuressPinChange.SAME_AS_PIN, repository.setDuressPin(PIN, PIN))
        assertEquals(0, failedAttempts)
        assertEquals(DuressPinChange.INVALID, repository.setDuressPin(PIN, "1234567"))
    }

    @Test
    fun `should not attempt a duress change when the attempt cannot be written`() = runTest {
        setUpVault()
        val before = fixture.vaultFile.readBytes()
        diskTakesAttempts = false
        val argonBefore = fixture.argon2.calls

        assertThrows(GeneralSecurityException::class.java) { runBlocking { repository.setDuressPin(PIN, DURESS) } }
        assertThrows(GeneralSecurityException::class.java) { runBlocking { repository.clearDuressPin(PIN) } }

        assertEquals(argonBefore, fixture.argon2.calls)
        assertArrayEquals(before, fixture.vaultFile.readBytes())
        assertEquals(0, failedAttempts)
    }

    @Test
    fun `should give the attempt back and throw when a duress change cannot check the vault`() = runTest {
        setUpVault()
        kekMac.keystoreFails = true

        assertThrows(GeneralSecurityException::class.java) { runBlocking { repository.setDuressPin(PIN, DURESS) } }

        assertEquals(0, failedAttempts)
    }

    @Test
    fun `should run the response and refuse a duress change made with the duress PIN as the current PIN`() = runTest {
        setUpVaultWithDuressPin()

        val set = repository.setDuressPin(DURESS, "135791")

        assertEquals(DuressPinChange.INCORRECT_CURRENT, set)
        assertEquals(1, duressResponse.runs)
    }

    /**
     * Cancels [call] while the vault is held in the check of its PIN, then lets the check go: the
     * vault is destroyed by then, and the response must still run, once.
     */
    private suspend fun cancelWhileTheVaultChecks(call: suspend () -> Unit) = coroutineScope {
        gate.holdNext(GatedPinMacKey.Call.EXISTING)
        val caller = async(Dispatchers.IO) { call() }
        gate.awaitHeld()
        caller.cancel()
        gate.release()
        caller.join()
        assertFalse("the vault is gone", fixture.vaultFile.exists())
    }

    @Test
    fun `should run the response when the check of the duress PIN is cancelled after the vault is destroyed`() = runBlocking {
        setUpVaultWithDuressPin()

        cancelWhileTheVaultChecks { repository.verifyPin(DURESS) }

        assertEquals(1, duressResponse.runs)
    }

    @Test
    fun `should run the response when a PIN change with the duress PIN is cancelled after the vault is destroyed`() = runBlocking {
        setUpVaultWithDuressPin()

        cancelWhileTheVaultChecks { repository.updatePin(DURESS, NEW_PIN) }

        assertEquals(1, duressResponse.runs)
    }

    @Test
    fun `should run the response when setting a duress PIN with the duress PIN is cancelled after the vault is destroyed`() = runBlocking {
        setUpVaultWithDuressPin()

        cancelWhileTheVaultChecks { repository.setDuressPin(DURESS, "135791") }

        assertEquals(1, duressResponse.runs)
    }

    @Test
    fun `should run the response when clearing the duress PIN with the duress PIN is cancelled after the vault is destroyed`() = runBlocking {
        setUpVaultWithDuressPin()

        cancelWhileTheVaultChecks { repository.clearDuressPin(DURESS) }

        assertEquals(1, duressResponse.runs)
    }

    private companion object {
        const val PIN = "123456"
        const val WRONG_PIN = "654321"
        const val NEW_PIN = "246810"
        const val DURESS = "111222"

        /** How long a race gives its concurrent call to run through on its own. */
        const val SETTLE_MS = 500L

        /** The longest a held call, or the wait for one, may last before the test fails. */
        const val WAIT_S = 10L
    }
}
