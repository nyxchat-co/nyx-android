package com.nyx.nyxchat.data.local.preferences

import com.nyx.nyxchat.constants.AppConstants
import com.nyx.nyxchat.data.security.PinAttemptManager
import com.nyx.nyxchat.data.tor.MediatorRouteStore
import com.nyx.nyxchat.domain.chat.ReactionUsageStore
import com.nyx.nyxchat.domain.model.DoubleTapChoice
import com.nyx.nyxchat.domain.model.MessageTextSize
import com.nyx.nyxchat.domain.model.ThemeMode
import com.nyx.nyxchat.domain.security.PresenceInterval
import com.nyx.nyxchat.domain.security.PresenceState
import com.nyx.nyxchat.domain.security.UNKNOWN_BOOT
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import javax.inject.Singleton

/**
 * The encrypted preferences, which open before the PIN. Account data stays out of them: the
 * display name, avatar and mediator DID are rows of the encrypted database (`AccountDao`), so
 * nothing that names the account can be read without the data keys.
 *
 * What the lock screen needs is here, and why:
 * - the setup flag, which routes the start to onboarding or to the login;
 * - the biometrics choice, which picks the login layout;
 * - the PIN attempts and the lock timeout, which the login and the app lock check before a PIN;
 * - the language and the theme, which the login is drawn in.
 *
 * The rest is device state: transport and download settings, the restore markers, the device
 * epoch, the DID of the release probe (never advertised) and the directory rollback floor.
 */
@Singleton
class UserPreferences(
    private val sharedPreferences: KeyValueStore,
    /** The lock timeout of a user who never chose one; a platform may ask for its own. */
    val appLockTimeoutDefaultMs: Long = AppConstants.Security.APP_LOCK_TIMEOUT_MS,
) : UserPreferencesInterface {
    fun saveBiometricsEnabled(enabled: Boolean) {
        sharedPreferences.edit().putBoolean(KEY_BIOMETRICS_ENABLED, enabled).apply()
    }

    /** Whether the biometric key is to be replaced by one made without StrongBox at the next PIN login. */
    fun isBiometricRekeyPending(): Boolean = sharedPreferences.getBoolean(KEY_BIOMETRIC_REKEY_PENDING, false)

    fun setBiometricRekeyPending(pending: Boolean) {
        sharedPreferences.edit().putBoolean(KEY_BIOMETRIC_REKEY_PENDING, pending).apply()
    }

    /** How many enrolments in a row the Keystore refused after the prompt had authorised them. */
    fun biometricEnrolRefusals(): Int = sharedPreferences.getInt(KEY_BIOMETRIC_ENROL_REFUSALS, 0)

    fun setBiometricEnrolRefusals(count: Int) {
        sharedPreferences.edit().putInt(KEY_BIOMETRIC_ENROL_REFUSALS, count).apply()
    }

    /** How many logins put the PIN before the fingerprint and were opened with it. */
    fun pinFirstUnlocks(): Int = sharedPreferences.getInt(KEY_PIN_FIRST_UNLOCKS, 0)

    fun setPinFirstUnlocks(count: Int) {
        sharedPreferences.edit().putInt(KEY_PIN_FIRST_UNLOCKS, count).apply()
    }

    /**
     * The system build (`Build.FINGERPRINT`) on which the Keystore was found to refuse biometric
     * keys, or null. An update of the system brings biometric enrolment back.
     */
    fun biometricUnsupportedBuild(): String? = sharedPreferences.getString(KEY_BIOMETRIC_UNSUPPORTED_BUILD, null)

    fun setBiometricUnsupportedBuild(build: String) {
        sharedPreferences.edit().putString(KEY_BIOMETRIC_UNSUPPORTED_BUILD, build).apply()
    }

    /**
     * How long the app may stay backgrounded before it re-locks, in milliseconds.
     *
     * Synchronous rather than Flow-based: the app-lock decision happens inside a process
     * lifecycle callback and cannot wait on a coroutine. See
     * `com.nyx.nyxchat.domain.security.usecase.GetAppLockTimeoutUseCase`.
     *
     * @param defaultValue returned when the user has never made a choice.
     */
    fun getAppLockTimeoutMs(defaultValue: Long): Long = sharedPreferences.getLong(KEY_APP_LOCK_TIMEOUT_MS, defaultValue)

    fun saveAppLockTimeoutMs(timeoutMs: Long) {
        sharedPreferences.edit().putLong(KEY_APP_LOCK_TIMEOUT_MS, timeoutMs).apply()
    }

    fun markSetupComplete() {
        sharedPreferences.edit().putBoolean(KEY_SETUP_COMPLETED, true).apply()
    }

    fun isSetupComplete(): Boolean = sharedPreferences.getBoolean(KEY_SETUP_COMPLETED, false)

    fun clearUserData() {
        val editor = sharedPreferences.edit().clear()
        // The route choice stays: "Use Tor for all chats" is the phone's, and a logout does not turn it off
        mediatorRoute.keep(editor)
        editor.apply()
        themeModeStore.reset()
        doubleTapStore.reset()
        messageTextSizeStore.reset()
        screenSecurityStore.reset()
        mediatorRoute.forgetAccount()
    }

    // Language preferences
    override fun getLanguageCode(): String? = sharedPreferences.getString(KEY_LANGUAGE_CODE, null)

    override fun saveLanguageCode(languageCode: String) {
        sharedPreferences.edit().putString(KEY_LANGUAGE_CODE, languageCode).apply()
    }

    // Theme preference
    private val themeModeStore = ThemeModeStore(sharedPreferences)

    /** The palette the user chose, read once when the preferences open and moved by every [saveThemeMode]. */
    val themeMode: StateFlow<ThemeMode> = themeModeStore.mode

    fun getThemeMode(): ThemeMode = themeModeStore.mode.value

    fun saveThemeMode(mode: ThemeMode) = themeModeStore.save(mode)

    private val doubleTapStore = DoubleTapStore(sharedPreferences)

    /** What a double tap on a bubble does, read once when the preferences open and moved by every [saveDoubleTap]. */
    val doubleTap: StateFlow<DoubleTapChoice> = doubleTapStore.choice

    fun saveDoubleTap(choice: DoubleTapChoice) = doubleTapStore.save(choice)

    private val messageTextSizeStore = MessageTextSizeStore(sharedPreferences)

    /** How large message text is drawn, read once when the preferences open and moved by every [saveMessageTextSize]. */
    val messageTextSize: StateFlow<MessageTextSize> = messageTextSizeStore.size

    fun saveMessageTextSize(size: MessageTextSize) = messageTextSizeStore.save(size)

    private val screenSecurityStore = ScreenSecurityStore(sharedPreferences)

    /** Whether the windows block captures, read once when the preferences open and moved by every [saveScreenSecurity]. */
    val screenSecurity: StateFlow<Boolean> = screenSecurityStore.enabled

    fun saveScreenSecurity(enabled: Boolean) = screenSecurityStore.save(enabled)

    /** How the main account reaches the mediator, read once when the preferences open ([MediatorRouteStore]). */
    val mediatorRoute = MediatorRouteStore(sharedPreferences)

    /** How often each emoji was sent as a reaction, in the encrypted preferences: cleared with them by [clearUserData]. */
    val reactionUsage: ReactionUsageStore = ReactionUsageStorage(sharedPreferences)

    // PIN attempt tracking
    private val _pinAttemptInfo = MutableStateFlow<PinAttemptManager.AttemptInfo?>(null)

    init {
        loadPinAttemptInfo()
    }

    private fun loadPinAttemptInfo() {
        _pinAttemptInfo.value =
            storedPinAttemptInfo(
                failedAttempts = sharedPreferences.getInt(KEY_PIN_FAILED_ATTEMPTS, 0),
                lockoutEndElapsedMs = sharedPreferences.getLong(KEY_PIN_LOCKOUT_END_ELAPSED, 0),
                lockoutDurationMs = sharedPreferences.getLong(KEY_PIN_LOCKOUT_DURATION, 0),
                bootCount = sharedPreferences.getInt(KEY_PIN_BOOT_COUNT, 0),
                totalFailedAttempts = sharedPreferences.getInt(KEY_PIN_TOTAL_FAILED_ATTEMPTS, 0),
            )
    }

    fun getPinAttemptInfo(): Flow<PinAttemptManager.AttemptInfo?> = _pinAttemptInfo.asStateFlow()

    /** The PIN attempts as they stand, at once rather than through the flow. */
    fun currentPinAttemptInfo(): PinAttemptManager.AttemptInfo? = _pinAttemptInfo.value

    /**
     * Stores the PIN attempts. [durable] writes with `commit()`, so the attempt is on disk before
     * the PIN it counts is checked and a process killed in the middle cannot hand out a free
     * guess; it blocks, so the callers are on a background dispatcher. A write that [durable]
     * leaves out is `apply()`, for the one that only restates what a reboot already made true.
     *
     * @return `false` when a [durable] write did not reach the disk (a full storage, say). The
     *   attempts then stay as they were, in memory too, so what the flow shows is what the next
     *   process start finds. A write that is not [durable] always answers `true`.
     */
    @Synchronized
    fun setPinAttemptInfo(info: PinAttemptManager.AttemptInfo, durable: Boolean = true): Boolean {
        val written = writePinAttemptInfo(sharedPreferences, info, durable)
        if (written) _pinAttemptInfo.value = info
        return written
    }

    /**
     * Replaces the stored attempts with [settled] only while they are still [expected], under the
     * same monitor as [setPinAttemptInfo], so a settle computed from an older read never writes
     * over an attempt counted since. The write is `apply()`, as for a [setPinAttemptInfo] that is
     * not durable.
     *
     * @return the attempts as they are after the call: [settled], or the newer ones left in place
     */
    @Synchronized
    fun settlePinAttemptInfo(expected: PinAttemptManager.AttemptInfo, settled: PinAttemptManager.AttemptInfo): PinAttemptManager.AttemptInfo? {
        val current = _pinAttemptInfo.value
        if (current != expected) return current
        writePinAttemptInfo(sharedPreferences, settled, durable = false)
        _pinAttemptInfo.value = settled
        return settled
    }

    /**
     * The presence check's state, at once and before any unlock; null when it was never turned on.
     * Per device: nothing here is exported or restored.
     */
    @Synchronized
    fun currentPresenceState(): PresenceState? {
        if (!sharedPreferences.contains(KEY_PRESENCE_ENABLED)) return null
        return PresenceState(
            enabled = sharedPreferences.getBoolean(KEY_PRESENCE_ENABLED, false),
            intervalMs = sharedPreferences.getLong(KEY_PRESENCE_INTERVAL, PresenceInterval.DEFAULT.millis),
            usedMs = sharedPreferences.getLong(KEY_PRESENCE_USED, 0),
            anchorElapsedMs = sharedPreferences.getLong(KEY_PRESENCE_ANCHOR_ELAPSED, 0),
            anchorBoot = sharedPreferences.getInt(KEY_PRESENCE_ANCHOR_BOOT, UNKNOWN_BOOT),
            anchorWallMs = sharedPreferences.getLong(KEY_PRESENCE_ANCHOR_WALL, 0),
            remindedStage = sharedPreferences.getInt(KEY_PRESENCE_REMINDED, 0),
        )
    }

    /**
     * Stores the presence state. [durable] writes with `commit()` and answers whether it landed (a
     * confirmation must be on disk before the unlock goes on); the checkpoint of a tick is
     * `apply()` and counts as written.
     */
    @Synchronized
    fun setPresenceState(state: PresenceState, durable: Boolean): Boolean {
        val editor = sharedPreferences.edit().apply {
            putBoolean(KEY_PRESENCE_ENABLED, state.enabled)
            putLong(KEY_PRESENCE_INTERVAL, state.intervalMs)
            putLong(KEY_PRESENCE_USED, state.usedMs)
            putLong(KEY_PRESENCE_ANCHOR_ELAPSED, state.anchorElapsedMs)
            putInt(KEY_PRESENCE_ANCHOR_BOOT, state.anchorBoot)
            putLong(KEY_PRESENCE_ANCHOR_WALL, state.anchorWallMs)
            putInt(KEY_PRESENCE_REMINDED, state.remindedStage)
        }
        if (!durable) {
            editor.apply()
            return true
        }
        return editor.commit()
    }

    // WebSocket DID management
    fun getString(
        key: String,
        defaultValue: String? = null,
    ): String? = sharedPreferences.getString(key, defaultValue)

    fun saveString(
        key: String,
        value: String,
    ) {
        sharedPreferences.edit().putString(key, value).apply()
    }

    /**
     * Every string stored under a key that starts with [prefix], keyed by the full key. For the
     * backup archive, which carries a family of settings without knowing each key.
     */
    fun getStringsWithPrefix(prefix: String): Map<String, String> = sharedPreferences.all
        .filter { (key, value) -> key.startsWith(prefix) && value is String }
        .mapValues { it.value as String }

    /** Whether biometric unlock is on, read at once rather than through a flow. */
    fun isBiometricsEnabled(): Boolean = sharedPreferences.getBoolean(KEY_BIOMETRICS_ENABLED, false)

    fun getLong(
        key: String,
        defaultValue: Long,
    ): Long = sharedPreferences.getLong(key, defaultValue)

    /**
     * Writes [value] synchronously.
     *
     * `commit()` rather than `apply()` because the one caller today is the directory rollback
     * floor, and `apply()` only schedules the write. A process death between raising the floor and
     * the disk flush would leave a device that has verified version N still advertising N-1 as its
     * floor - reopening the downgrade window the floor exists to close. Callers are already on a
     * background dispatcher, so the blocking write costs nothing the user can feel.
     */
    fun saveLong(
        key: String,
        value: Long,
    ) {
        sharedPreferences.edit().putLong(key, value).commit()
    }

    /**
     * Stores [value] under [key], or removes the key for null, and what is [alongside] in the same write. False when that did not reach the disk; the value before of [key] is
     * then read again, so what this process goes on with is what the next one finds.
     */
    fun commitString(key: String, value: String?, alongside: Map<String, String?> = emptyMap()): Boolean {
        val before = sharedPreferences.getString(key, null)
        val written = alongside.entries.fold(put(key, value)) { editor, (other, its) -> editor.put(other, its) }.commit()
        if (!written) put(key, before).apply()
        return written
    }

    private fun put(key: String, value: String?): KeyValueEditor = sharedPreferences.edit().put(key, value)

    private fun KeyValueEditor.put(key: String, value: String?): KeyValueEditor = if (value == null) remove(key) else putString(key, value)

    /**
     * Removes whatever is stored under [key], synchronously, for the same reason as [saveLong]: a
     * restore that is undone must not find its settings back after a crash.
     */
    fun removeValue(key: String) {
        sharedPreferences.edit().remove(key).commit()
        if (key == ThemeModeStore.KEY) themeModeStore.reset()
    }

    companion object {
        /**
         * Writes [info] into [preferences]: with `commit()` when [durable], whose answer is returned, and
         * with `apply()` otherwise, which has none and counts as written. The store keeps the
         * file as it was when a `commit()` fails, so a `false` means the old attempts are still what a
         * restart reads.
         */
        internal fun writePinAttemptInfo(
            preferences: KeyValueStore,
            info: PinAttemptManager.AttemptInfo,
            durable: Boolean,
        ): Boolean {
            val editor = preferences.edit().apply {
                putInt(KEY_PIN_FAILED_ATTEMPTS, info.failedAttempts)
                putLong(KEY_PIN_LOCKOUT_END_ELAPSED, info.lockoutEndElapsedMs)
                putLong(KEY_PIN_LOCKOUT_DURATION, info.lockoutDurationMs)
                putInt(KEY_PIN_BOOT_COUNT, info.bootCount)
                putInt(KEY_PIN_TOTAL_FAILED_ATTEMPTS, info.totalFailedAttempts)
            }
            if (!durable) {
                editor.apply()
                return true
            }
            return editor.commit()
        }

        internal const val KEY_BIOMETRICS_ENABLED = "biometrics_enabled"
        private const val KEY_BIOMETRIC_REKEY_PENDING = "biometric_rekey_pending"
        private const val KEY_BIOMETRIC_ENROL_REFUSALS = "biometric_enrol_refusals"
        private const val KEY_PIN_FIRST_UNLOCKS = "pin_first_unlocks"
        private const val KEY_BIOMETRIC_UNSUPPORTED_BUILD = "biometric_unsupported_build"
        private const val KEY_SETUP_COMPLETED = "setup_completed"
        private const val KEY_PIN_FAILED_ATTEMPTS = "pin_failed_attempts"
        private const val KEY_PIN_LOCKOUT_END_ELAPSED = "pin_lockout_end_elapsed"
        private const val KEY_PIN_LOCKOUT_DURATION = "pin_lockout_duration"
        private const val KEY_PIN_BOOT_COUNT = "pin_boot_count"
        private const val KEY_PIN_TOTAL_FAILED_ATTEMPTS = "pin_total_failed_attempts"
        private const val KEY_PRESENCE_ENABLED = "presence_enabled"
        private const val KEY_PRESENCE_INTERVAL = "presence_interval_ms"
        private const val KEY_PRESENCE_USED = "presence_used_ms"
        private const val KEY_PRESENCE_ANCHOR_ELAPSED = "presence_anchor_elapsed_ms"
        private const val KEY_PRESENCE_ANCHOR_BOOT = "presence_anchor_boot"
        private const val KEY_PRESENCE_ANCHOR_WALL = "presence_anchor_wall_ms"
        private const val KEY_PRESENCE_REMINDED = "presence_reminded_stage"
        internal const val KEY_LANGUAGE_CODE = "language_code"
        internal const val KEY_APP_LOCK_TIMEOUT_MS = "app_lock_timeout_ms"

        /**
         * Highest organisation-directory `version` this device has ever verified.
         *
         * Kept here rather than only alongside the cached document: the cache is a plain file in
         * app storage, and clearing it would otherwise reopen the rollback window that
         * `docs/protocols/whistles.md`, "Signed directory" exists to close.
         */
        const val KEY_DIRECTORY_MIN_VERSION = "directory_min_version"
    }
}

/**
 * The PIN attempts as stored, or null when nothing is held. A record with only a total left (a
 * lockout the login countdown ended) is kept, so the next lockout after a relaunch is still the
 * next step of the ladder.
 */
internal fun storedPinAttemptInfo(
    failedAttempts: Int,
    lockoutEndElapsedMs: Long,
    lockoutDurationMs: Long,
    bootCount: Int,
    totalFailedAttempts: Int,
): PinAttemptManager.AttemptInfo? = if (failedAttempts > 0 || lockoutDurationMs > 0 || totalFailedAttempts > 0) {
    PinAttemptManager.AttemptInfo(
        failedAttempts = failedAttempts,
        totalFailedAttempts = totalFailedAttempts,
        lockoutEndElapsedMs = lockoutEndElapsedMs,
        lockoutDurationMs = lockoutDurationMs,
        bootCount = bootCount,
    )
} else {
    null
}
