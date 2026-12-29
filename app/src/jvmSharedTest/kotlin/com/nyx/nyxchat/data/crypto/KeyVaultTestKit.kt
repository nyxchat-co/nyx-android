package com.nyx.nyxchat.data.crypto

import com.nyx.nyxchat.data.security.BiometricCipher
import com.nyx.nyxchat.data.security.BiometricKeyWrap
import com.nyx.nyxchat.data.security.JcaPinMacKey
import com.nyx.nyxchat.domain.auth.KeyGate
import com.nyx.nyxchat.domain.auth.UnwrappedKeys
import com.nyx.nyxchat.domain.crypto.Argon2Kdf
import com.nyx.nyxchat.domain.crypto.Argon2Params
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.File
import java.security.KeyStoreException
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * An [Argon2Kdf] for the JVM tests: a SHA-256 over the secret, the salt and the cost, which is
 * deterministic and fast. It keeps every secret it was handed, and every key it returned, by
 * reference, so a test can see that the caller zeroed them.
 */
class FakeArgon2Kdf : Argon2Kdf {
    val secrets = mutableListOf<ByteArray>()
    val outputs = mutableListOf<ByteArray>()
    val params = mutableListOf<Argon2Params>()

    var failure: Exception? = null

    /** How many derivations ran. */
    val calls: Int get() = secrets.size

    override suspend fun derive(secret: ByteArray, salt: ByteArray, params: Argon2Params): ByteArray {
        failure?.let { throw it }
        currentCoroutineContext().ensureActive()
        secrets += secret
        this.params += params
        val digest = MessageDigest.getInstance("SHA-256")
        digest.update(secret)
        digest.update(salt)
        digest.update("${params.memoryKib}/${params.iterations}/${params.parallelism}".toByteArray())
        return digest.digest().also { outputs += it }
    }
}

/**
 * A [BiometricKeyWrap] over a software AES-GCM key: it works with no AndroidKeyStore and no
 * prompt, so a test can use the cipher it hands out directly. [invalidate] makes the key as a new
 * biometric enrolment would have left it.
 */
class SoftwareBiometricKeyWrap : BiometricKeyWrap {
    private var key: SecretKey? = null
    private var invalidated = false

    var deletes = 0
        private set

    /** When true, [delete] throws and keeps the key, as a Keystore that fails does. */
    var deleteFails = false

    val hasKey: Boolean get() = key != null

    fun invalidate() {
        invalidated = true
    }

    override fun decryptCipher(iv: ByteArray): BiometricCipher {
        val current = key
        if (current == null || invalidated) return BiometricCipher.Invalidated
        return BiometricCipher.Ready(Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.DECRYPT_MODE, current, GCMParameterSpec(128, iv)) })
    }

    override fun encryptCipher(preferStrongBox: Boolean): Cipher {
        if (key == null || invalidated) {
            key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
            invalidated = false
        }
        return Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, key) }
    }

    override fun delete() {
        deletes++
        if (deleteFails) throw KeyStoreException("keystore down")
        key = null
    }
}

/** A [KeyVault] over a temp directory, with fakes for everything that needs a Keystore or Argon2. */
class KeyVaultFixture(
    val dir: File,
    val gate: KeyGate = KeyGate(),
    val argon2: FakeArgon2Kdf = FakeArgon2Kdf(),
    val kekMac: JcaPinMacKey = JcaPinMacKey(),
    val bioWrap: SoftwareBiometricKeyWrap = SoftwareBiometricKeyWrap(),
    dispatcher: CoroutineDispatcher = Dispatchers.Unconfined,
    random: SecureRandom = SecureRandom(),
    val unboundMac: JcaPinMacKey = kekMac,
    clockMs: () -> Long = { 0 },
) {
    /** The stores a `create` without keys deletes. */
    val strayFiles = listOf(File(dir, "nyx_encrypted.db"), File(dir, "nyx_encrypted.db-wal"), File(dir, "navia.db"), File(dir, "navia.db-shm"))

    /** Each directory synced, with whether the vault file was already in place under it. */
    val directorySyncs = mutableListOf<Pair<File, Boolean>>()

    val vaultFile = File(dir, KeyVault.FILE_NAME)

    /** When true, a directory sync fails, which the platforms' own sync swallows: nothing is recorded and nothing thrown. */
    var syncFails = false

    /** Runs at each directory sync, when the vault file has just been replaced. */
    var onSync: () -> Unit = {}

    val pinKek = PinKek(argon2, kekMac, unboundMac)

    var onCreatedCalls = 0

    val vault = KeyVault(
        vaultFile = vaultFile,
        strayStores = { strayFiles },
        pinKek = pinKek,
        biometricKeyWrap = bioWrap,
        keyGate = gate,
        ioDispatcher = dispatcher,
        syncDirectory = { directory ->
            onSync()
            if (!syncFails) directorySyncs += directory to vaultFile.isFile
        },
        clockMs = clockMs,
        random = random,
        onCreated = { onCreatedCalls++ },
    )

    /** What the 64 key bytes of the vault are, as the gate holds them after an unlock. */
    fun heldKeys(): ByteArray = gate.snapshot().let { keys -> keys.toBlock().also { keys.zero() } }

    companion object {
        fun randomKeys(): UnwrappedKeys = UnwrappedKeys(ByteArray(32).also(SecureRandom()::nextBytes), ByteArray(32).also(SecureRandom()::nextBytes))
    }
}
