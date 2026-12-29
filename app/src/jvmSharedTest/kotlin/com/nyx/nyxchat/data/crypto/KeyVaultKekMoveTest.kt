package com.nyx.nyxchat.data.crypto

import com.nyx.nyxchat.data.security.BiometricCipher
import com.nyx.nyxchat.data.security.JcaPinMacKey
import com.nyx.nyxchat.data.security.KeystoreLockStateStaleException
import com.nyx.nyxchat.data.security.UnlockedDeviceBindingRefusedException
import com.nyx.nyxchat.domain.auth.UnwrappedKeys
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.security.KeyStoreException

/**
 * Which of the two KEK keys a vault is under, and its move from the bound key to the unbound one: two
 * steps, each at a PIN unlock, and after any failure a vault that still opens. Every [process] is a new
 * [KeyVault] over the same directory and the same two keys, as after the app was killed.
 */
class KeyVaultKekMoveTest {

    private val dir: File = Files.createTempDirectory("keyvault-move").toFile()
    private val vaultFile = File(dir, KeyVault.FILE_NAME)
    private val marker = File(dir, "nyx_keyvault.unbound-due")
    private var bound = JcaPinMacKey()
    private var unbound = JcaPinMacKey()
    private var now = 0L

    @After
    fun tearDown() {
        dir.setWritable(true)
        dir.deleteRecursively()
    }

    private fun process() = KeyVaultFixture(dir, kekMac = bound, unboundMac = unbound, clockMs = { now })

    private fun KeyVaultFixture.unlock(pin: String = PIN): KeyVault.Unlock = runBlocking { vault.unlockWithPin(pin) }

    private fun header() = KeyVaultFile.decode(vaultFile.readBytes()).header

    /** A committed vault under the bound key, which is retired afterwards; returns its 64 key bytes. */
    private fun boundVault(duressPin: String? = null): ByteArray {
        dir.listFiles()!!.forEach { it.deleteRecursively() }
        bound = JcaPinMacKey()
        unbound = JcaPinMacKey()
        val fx = process()
        runBlocking {
            fx.vault.create(PIN)
            fx.vault.commit()
            duressPin?.let { fx.vault.setDuressPin(PIN, it) }
        }
        assertFalse(header().kekUnbound)
        bound.retired = true
        return fx.heldKeys()
    }

    /** A vault whose next unlock, in a new process, writes it under the unbound key. */
    private fun preparedVault(): ByteArray = boundVault().also {
        process().unlock()
        assertTrue(unbound.hasKey)
    }

    private fun assertOpens(why: String, keys: ByteArray) {
        assertTrue("$why: the key the file names exists", if (header().kekUnbound) unbound.hasKey else bound.hasKey)
        val fx = process()
        assertEquals(why, KeyVault.Unlock.Opened, fx.unlock())
        assertArrayEquals(why, keys, fx.heldKeys())
    }

    @Test
    fun `a new vault goes under the unbound key where the bound one is retired`() {
        bound.retired = true
        val fx = process()

        runBlocking { fx.vault.create(PIN) }

        assertTrue(header().kekUnbound)
        assertEquals(0, bound.keysGenerated)
        assertOpens("a new vault", fx.heldKeys())
    }

    @Test
    fun `a new vault goes under the bound key where it is not retired`() {
        runBlocking { process().vault.create(PIN) }

        assertFalse(header().kekUnbound)
        assertEquals(0, unbound.keysGenerated)
    }

    @Test
    fun `a stale lock state fails a new vault, and the next try makes it under the bound key`() {
        val fx = process()
        bound.onMac = { throw KeystoreLockStateStaleException(IllegalStateException()) }
        assertThrows(KeystoreLockStateStaleException::class.java) { runBlocking { fx.vault.create(PIN) } }
        assertFalse(vaultFile.exists())
        assertEquals(0, unbound.keysGenerated)

        bound.onMac = {}
        runBlocking { fx.vault.create(PIN) }
        assertFalse(header().kekUnbound)
        assertOpens("a new vault", fx.heldKeys())
    }

    @Test
    fun `a refused bound key asks for the phone's unlock, and moves the vault only when it was not a stale lock state`() {
        for (stale in listOf(true, false)) {
            boundVault()
            bound.retired = false
            bound.onMac = { throw if (stale) KeystoreLockStateStaleException(IllegalStateException()) else UnlockedDeviceBindingRefusedException(IllegalStateException()) }

            assertEquals(KeyVault.Unlock.DeviceUnlockNeeded, process().unlock())
            assertEquals(!stale, marker.exists())

            bound.onMac = {}
            assertEquals(KeyVault.Unlock.Opened, process().unlock())
            assertEquals(!stale, unbound.hasKey)
        }
    }

    @Test
    fun `the key is made at one unlock and the vault written at a later one, ten minutes on in the same process`() {
        val keys = boundVault()
        val before = vaultFile.readBytes()
        val fx = process()

        fx.unlock()
        now += WAIT_MS - 1
        fx.unlock()
        assertEquals("generated once", 1, unbound.keysGenerated)
        assertArrayEquals("not written yet", before, vaultFile.readBytes())

        now += 1
        fx.unlock()
        assertTrue("moved", header().kekUnbound)
        assertTrue(header().committed)
        assertOpens("after the move", keys)
    }

    private fun KeyVaultFixture.pinFirst(): Boolean = runBlocking { vault.moveWaitsForPin() }

    @Test
    fun `the PIN comes first only while a PIN unlock would take a step`() {
        val rows = listOf<Triple<String, Boolean, () -> KeyVaultFixture>>(
            Triple("no vault", false) {
                bound.retired = true
                process()
            },
            Triple("a vault under the bound key that is retired", true) {
                boundVault()
                process()
            },
            Triple("the same where the key is not retired", false) {
                boundVault()
                bound.retired = false
                process()
            },
            Triple("not retired, but the key was refused once", true) {
                boundVault()
                bound.retired = false
                marker.createNewFile()
                process()
            },
            Triple("the key was made in this process just now", false) {
                boundVault()
                process().also { it.unlock() }
            },
            Triple("ten minutes after the key was made", true) {
                boundVault()
                process().also {
                    it.unlock()
                    now += WAIT_MS
                }
            },
            Triple("a new process after the key was made", true) {
                preparedVault()
                process()
            },
            Triple("a step failed just now", false) {
                boundVault()
                failingStep()
            },
            Triple("ten minutes after a step failed", true) {
                boundVault()
                failingStep().also { now += WAIT_MS }
            },
            Triple("a moved vault", false) {
                preparedVault()
                process().unlock()
                process()
            },
            Triple("a moved vault with a marker left", false) {
                preparedVault()
                process().unlock()
                marker.createNewFile()
                process()
            },
        )

        rows.forEach { (name, expected, setUp) ->
            dir.listFiles()!!.forEach { it.deleteRecursively() }
            unbound.onMac = {}
            val fx = setUp()
            val asked = bound.macCalls + unbound.macCalls
            assertEquals(name, expected, fx.pinFirst())
            assertEquals("$name: the Keystore is not asked", asked, bound.macCalls + unbound.macCalls)
        }
    }

    private fun failingStep(): KeyVaultFixture = process().also {
        unbound.onMac = { throw KeyStoreException("down") }
        it.unlock()
        unbound.onMac = {}
    }

    @Test
    fun `quick restarts move the vault, keep the bound key and leave nothing more to do`() {
        val keys = boundVault()
        repeat(2) { assertEquals(KeyVault.Unlock.Opened, process().unlock()) }
        assertTrue(header().kekUnbound)
        val moved = vaultFile.readBytes()
        val boundMacs = bound.macCalls

        repeat(3) { assertOpens("after the move", keys) }

        assertArrayEquals(moved, vaultFile.readBytes())
        assertEquals(boundMacs, bound.macCalls)
        assertEquals(1, unbound.keysGenerated)
        assertTrue(bound.hasKey)
        assertEquals(0, bound.deletes)
    }

    @Test
    fun `an old file that a power cut brings back opens, however many unlocks came after the move`() {
        (0..3).forEach { later ->
            val keys = boundVault()
            val old = vaultFile.readBytes()
            process().unlock()
            process().apply { syncFails = true }.unlock()
            assertTrue(header().kekUnbound)
            repeat(later) { process().unlock() }

            vaultFile.writeBytes(old)

            assertOpens("$later unlocks after the move", keys)
        }
    }

    @Test
    fun `a wipe after the move deletes both keys and every file`() {
        boundVault()
        bound.retired = false
        marker.createNewFile()
        repeat(2) { process().unlock() }
        assertTrue(header().kekUnbound && bound.hasKey && unbound.hasKey)

        runBlocking { process().vault.destroy() }

        assertFalse(bound.hasKey)
        assertFalse(unbound.hasKey)
        assertEquals(emptyList<String>(), dir.list()!!.toList())
    }

    @Test
    fun `a PIN changed between the two steps is the one the vault moves under`() {
        val keys = preparedVault()
        assertEquals(KeyVault.Rewrap.Done(duressCleared = false), runBlocking { process().vault.rewrapPin(PIN, NEW_PIN) })
        assertFalse(header().kekUnbound)

        assertEquals(KeyVault.Unlock.Opened, process().unlock(NEW_PIN))

        assertTrue(header().kekUnbound)
        assertEquals(KeyVault.Unlock.Mismatch, process().unlock(PIN))
        val fx = process()
        assertEquals(KeyVault.Unlock.Opened, fx.unlock(NEW_PIN))
        assertArrayEquals(keys, fx.heldKeys())
    }

    @Test
    fun `a PIN change after the move stays under the unbound key`() {
        val keys = preparedVault()
        process().unlock()

        runBlocking { process().vault.rewrapPin(PIN, NEW_PIN) }

        assertTrue(header().kekUnbound)
        val fx = process()
        assertEquals(KeyVault.Unlock.Opened, fx.unlock(NEW_PIN))
        assertArrayEquals(keys, fx.heldKeys())
    }

    @Test
    fun `a caller that is cancelled does not stop a move that has begun`() = runBlocking {
        val keys = preparedVault()
        val fx = process()
        val caller = launch(start = CoroutineStart.LAZY) { fx.vault.unlockWithPin(PIN) }
        atUnboundMac(1) { caller.cancel() }

        caller.join()

        assertTrue(caller.isCancelled)
        assertTrue(header().kekUnbound)
        assertOpens("after the cancel", keys)
    }

    @Test
    fun `an unbound key left by an earlier version is taken as it is`() {
        val keys = boundVault()
        unbound.macCreatingKey(ByteArray(32))

        process().unlock()

        assertEquals(1, unbound.keysGenerated)
        assertTrue(header().kekUnbound)
        assertOpens("under the key found", keys)
    }

    @Test
    fun `a vault whose bound key was refused moves although the key is not retired`() {
        val keys = boundVault()
        bound.retired = false
        marker.createNewFile()

        repeat(2) { process().unlock() }

        assertTrue(header().kekUnbound)
        assertOpens("after the move", keys)
    }

    @Test
    fun `an unlock with nothing to move takes one MAC and leaves the file alone`() {
        boundVault()
        bound.retired = false
        val before = vaultFile.readBytes()
        val macs = bound.macCalls

        process().unlock()

        assertEquals(macs + 1, bound.macCalls)
        assertEquals(0, unbound.macCalls)
        assertArrayEquals(before, vaultFile.readBytes())
    }

    @Test
    fun `the biometric block survives the move`() {
        val keys = preparedVault()
        val fx = process()
        runBlocking {
            fx.gate.load(UnwrappedKeys.fromBlock(keys))
            fx.vault.addBiometricBlock(fx.bioWrap.encryptCipher(preferStrongBox = false))
        }

        fx.unlock()
        fx.gate.close()

        assertTrue(header().kekUnbound)
        val cipher = fx.bioWrap.decryptCipher(runBlocking { fx.vault.biometricIv()!! }) as BiometricCipher.Ready
        assertEquals(KeyVault.Unlock.Opened, runBlocking { fx.vault.unlockWithBiometric(cipher.cipher) })
        assertArrayEquals(keys, fx.heldKeys())
    }

    /** One place the move can fail in: [arm] sets the failure up on the process whose unlock hits it. */
    private class Fault(val name: String, val vault: KeyVaultKekMoveTest.() -> ByteArray, val moved: Boolean, val arm: KeyVaultKekMoveTest.(KeyVaultFixture) -> Unit)

    /** Runs [action] before the [n]th MAC under the unbound key: in the move the first asks whether the key is there, the second wraps, the third proves. */
    private fun atUnboundMac(n: Int, action: () -> Unit) {
        var calls = 0
        unbound.onMac = {
            if (++calls == n) {
                unbound.onMac = {}
                action()
            }
        }
    }

    private val faults = listOf(
        Fault("the unbound key is not generated", { boundVault() }, moved = false) { atUnboundMac(2) { throw KeyStoreException("down") } },
        Fault("the lookup misses the key that is there", { preparedVault() }, moved = false) { atUnboundMac(1) { unbound.readsMissing = true } },
        Fault("the key throws when asked for", { preparedVault() }, moved = false) { atUnboundMac(1) { throw KeyStoreException("down") } },
        Fault("the MAC of the wrap fails", { preparedVault() }, moved = false) { atUnboundMac(2) { throw KeyStoreException("down") } },
        Fault("the wrap misses the key that is there", { preparedVault() }, moved = false) { atUnboundMac(2) { unbound.readsMissing = true } },
        Fault("the key is lost before the wrap", { preparedVault() }, moved = false) { atUnboundMac(2) { unbound.loseKey() } },
        Fault("the MAC of the proof fails", { preparedVault() }, moved = false) { atUnboundMac(3) { throw KeyStoreException("down") } },
        Fault("the proof misses the key that is there", { preparedVault() }, moved = false) { atUnboundMac(3) { unbound.readsMissing = true } },
        Fault("the key is lost before the proof", { preparedVault() }, moved = false) { atUnboundMac(3) { unbound.loseKey() } },
        Fault("the key is another one at the proof", { preparedVault() }, moved = false) {
            atUnboundMac(3) {
                unbound.loseKey()
                unbound.macCreatingKey(ByteArray(32))
            }
        },
        Fault("the temp file cannot be written", { preparedVault() }, moved = false) { File(dir, "${KeyVault.FILE_NAME}.tmp").mkdir() },
        Fault("the rename fails", { preparedVault() }, moved = false) {
            File(dir, "${KeyVault.FILE_NAME}.tmp").createNewFile()
            dir.setWritable(false)
        },
        Fault("the directory sync fails", { preparedVault() }, moved = true) { fx -> fx.syncFails = true },
        Fault("the vault reads back differently", { preparedVault() }, moved = false) { fx ->
            fx.onSync = {
                fx.onSync = {}
                vaultFile.writeBytes(ByteArray(KeyVaultFile.FILE_BYTES))
            }
        },
    )

    @Test
    fun `after a failure at any step the vault opens with the same keys, now and once the move is done`() {
        faults.forEach { fault ->
            val keys = fault.vault(this)
            val fx = process()
            fault.arm(this, fx)

            assertEquals(fault.name, KeyVault.Unlock.Opened, fx.unlock())
            dir.setWritable(true)
            unbound.onMac = {}
            unbound.readsMissing = false

            assertEquals(fault.name, fault.moved, header().kekUnbound)
            File(dir, "${KeyVault.FILE_NAME}.tmp").takeIf { it.isDirectory }?.delete()
            repeat(3) { assertOpens(fault.name, keys) }
            assertTrue("${fault.name}: the move ends", header().kekUnbound)
            assertEquals("${fault.name}: the bound key is never deleted", 0, bound.deletes)
        }
    }

    @Test
    fun `a vault that did not open under the new key drops that key and is not written`() {
        preparedVault()
        val before = vaultFile.readBytes()
        atUnboundMac(3) {
            unbound.loseKey()
            unbound.macCreatingKey(ByteArray(32))
        }

        process().unlock()

        assertFalse(unbound.hasKey)
        assertArrayEquals(before, vaultFile.readBytes())
    }

    @Test
    fun `an unbound key lost between the steps is made again, and the file waits`() {
        val keys = preparedVault()
        val before = vaultFile.readBytes()
        unbound.loseKey()

        process().unlock()

        assertEquals(2, unbound.keysGenerated)
        assertArrayEquals(before, vaultFile.readBytes())
        assertOpens("under the bound key", keys)
    }

    @Test
    fun `a step that throws leaves the unlock opened and is tried again after ten minutes`() {
        boundVault()
        var tries = 0
        unbound.onMac = {
            tries++
            throw OutOfMemoryError()
        }
        val fx = process()

        fx.unlock()
        now += WAIT_MS - 1
        assertEquals(KeyVault.Unlock.Opened, fx.unlock())
        assertEquals(1, tries)

        unbound.onMac = {}
        now += 1
        fx.unlock()
        assertTrue(unbound.hasKey)
    }

    /** What the move costs and leave behind, one line per unlock. */
    private fun traceOfMove(): List<String> = List(3) {
        val macs = listOf(bound.macCalls, unbound.macCalls)
        val fx = process()
        fx.unlock()
        "macs ${bound.macCalls - macs[0]}/${unbound.macCalls - macs[1]}, argon2 ${fx.argon2.calls}, writes ${fx.directorySyncs.size}, " +
            "flags ${header().flags}, length ${vaultFile.length()}, files ${dir.list()!!.sorted()}, keys ${bound.hasKey}/${unbound.hasKey}"
    }

    @Test
    fun `the move of a vault with a duress PIN looks like that of one without`() {
        boundVault()
        val without = traceOfMove()
        boundVault(DURESS)
        val with = traceOfMove()

        assertEquals(without, with)
        assertTrue(header().kekUnbound)
    }

    @Test
    fun `the move turns the duress PIN off and says so until it is acknowledged`() {
        val keys = boundVault(DURESS)
        repeat(2) { process().unlock() }

        val fx = process()
        assertFalse("nothing is said without the keys", runBlocking { fx.vault.duressPinDropped() })
        assertEquals("the old duress PIN is only wrong", KeyVault.Unlock.Mismatch, fx.unlock(DURESS))
        fx.unlock()
        assertFalse(runBlocking { fx.vault.duressPinSet() })
        assertTrue(runBlocking { fx.vault.duressPinDropped() })

        runBlocking { fx.vault.acknowledgeDuressPinDropped() }
        assertFalse(runBlocking { fx.vault.duressPinDropped() })
        val acknowledged = vaultFile.readBytes()
        runBlocking { fx.vault.acknowledgeDuressPinDropped() }
        assertArrayEquals("nothing left to acknowledge, nothing written", acknowledged, vaultFile.readBytes())
        assertOpens("after the notice", keys)
    }

    @Test
    fun `the notice waits for the PIN when a fingerprint opened the vault`() {
        boundVault(DURESS)
        repeat(2) { process().unlock() }
        val fx = process()
        fx.unlock()
        runBlocking { fx.vault.addBiometricBlock(fx.bioWrap.encryptCipher(preferStrongBox = false)) }
        fx.gate.close()

        val cipher = fx.bioWrap.decryptCipher(runBlocking { fx.vault.biometricIv()!! }) as BiometricCipher.Ready
        assertEquals(KeyVault.Unlock.Opened, runBlocking { fx.vault.unlockWithBiometric(cipher.cipher) })
        assertFalse(runBlocking { fx.vault.duressPinDropped() })

        fx.unlock()
        assertTrue(runBlocking { fx.vault.duressPinDropped() })
    }

    @Test
    fun `a PIN change says that the duress PIN is off when the notice was not confirmed`() {
        boundVault(DURESS)
        repeat(2) { process().unlock() }

        assertEquals(KeyVault.Rewrap.Done(duressCleared = true), runBlocking { process().vault.rewrapPin(PIN, NEW_PIN) })
        assertEquals("said once", KeyVault.Rewrap.Done(duressCleared = false), runBlocking { process().vault.rewrapPin(NEW_PIN, PIN) })
    }

    @Test
    fun `the move of a vault without a duress PIN has nothing to say`() {
        boundVault()
        repeat(2) { process().unlock() }

        val fx = process()
        fx.unlock()

        assertFalse(runBlocking { fx.vault.duressPinDropped() })
    }

    private companion object {
        const val DURESS = "111222"
        const val PIN = "123456"
        const val NEW_PIN = "246810"
        const val WAIT_MS = 10 * 60_000L
    }
}
