package com.nyx.nyxchat.data.backup

import com.nyx.nyxchat.data.local.database.dao.AccountDao
import com.nyx.nyxchat.data.local.preferences.ThemeModeStore
import com.nyx.nyxchat.data.local.preferences.UserPreferences
import com.nyx.nyxchat.data.tor.MediatorRouteStore
import com.nyx.nyxchat.domain.control.ProfileCodec
import com.nyx.nyxchat.domain.model.ThemeMode
import com.nyx.nyxchat.domain.sync.PrivacyLevelFollower
import com.nyx.nyxchat.domain.tor.model.PrivacyLevel
import javax.inject.Inject
import javax.inject.Singleton

/** The settings of the `0x04` record, as three typed maps over the keys of [BackupPrefKeys]. */
internal data class BackupPrefs(
    val strings: Map<String, String> = emptyMap(),
    val longs: Map<String, Long> = emptyMap(),
    val bools: Map<String, Boolean> = emptyMap(),
)

/**
 * The settings an archive carries, and nothing else: an archive is not trusted to name a key, so
 * the importer keeps only these (PIN, setup flag, attempt counters and the like never travel).
 */
internal object BackupPrefKeys {
    const val DISPLAY_NAME = "display_name"
    const val AVATAR = "avatar"

    /** The revision of the display name, which a peer holds the name under. */
    const val NAME_REV = "name_rev"

    /** The revision of our picture, which `account_avatar` carries, as peers hold it. */
    const val AVATAR_REV = "avatar_rev"
    const val LANGUAGE = "language_code"

    /** The DID is a column of the account row, but an archive carries it under the key it always had. */
    const val MEDIATOR_DID = "my_did_for_mediator"
    const val PLAYBACK_SPEED = "voice_playback_speed"
    const val LINK_PREVIEWS = "link_previews_enabled"
    const val INCOGNITO_KEYBOARD = "incognito_keyboard_enabled"
    const val DEFAULT_CHAT_TIMER = "default_chat_timer_secs"
    const val THEME_MODE = ThemeModeStore.KEY

    /** `standard`, `medium` or `maximum`: the same key and values as the iOS archive. */
    const val PRIVACY_LEVEL = "privacy_level"
    const val AUTO_DOWNLOAD_PREFIX = "auto_download_rule_"
    const val LOCK_TIMEOUT_MS = "app_lock_timeout_ms"
    const val BIOMETRICS = "biometrics_enabled"

    fun isCarriedString(key: String) = key in STRINGS || key.startsWith(AUTO_DOWNLOAD_PREFIX)

    fun isCarriedLong(key: String) = key == LOCK_TIMEOUT_MS

    fun isCarriedBool(key: String) = key == BIOMETRICS

    private val STRINGS = setOf(DISPLAY_NAME, AVATAR, NAME_REV, AVATAR_REV, LANGUAGE, MEDIATOR_DID, PLAYBACK_SPEED, LINK_PREVIEWS, INCOGNITO_KEYBOARD, DEFAULT_CHAT_TIMER, THEME_MODE, PRIVACY_LEVEL)

    /** [prefs] cut down to the carried keys. */
    fun filter(prefs: BackupPrefs) = BackupPrefs(
        strings = prefs.strings.filterKeys(::isCarriedString),
        longs = prefs.longs.filterKeys(::isCarriedLong),
        bools = prefs.bools.filterKeys(::isCarriedBool),
    )
}

/**
 * Where the carried settings are read from and written to: the encrypted preferences, and the
 * account row of the database for the display name, avatar and mediator DID, so every call needs
 * the data keys open.
 */
internal interface BackupPrefsStore {
    suspend fun read(): BackupPrefs

    /**
     * Writes [prefs], except the display name and avatar, which the restore saves with the profile.
     * Never the PIN and never the setup flag.
     */
    suspend fun write(prefs: BackupPrefs)

    /** Removes the values [write] stored under [keys], whatever their type. */
    suspend fun remove(keys: Collection<String>)
}

@Singleton
internal class UserBackupPrefsStore @Inject constructor(
    private val preferences: UserPreferences,
    private val accountDao: AccountDao,
    private val routes: MediatorRouteStore,
    private val privacy: dagger.Lazy<PrivacyLevelFollower>,
) : BackupPrefsStore {
    override suspend fun read(): BackupPrefs {
        val strings = LinkedHashMap<String, String>()
        accountDao.get()?.let { account ->
            account.displayName?.let { strings[BackupPrefKeys.DISPLAY_NAME] = it }
            account.avatar?.let { strings[BackupPrefKeys.AVATAR] = it }
            account.nameRev.takeIf { it > 0 }?.let { strings[BackupPrefKeys.NAME_REV] = it.toString() }
            account.avatarRev.takeIf { it > 0 }?.let { strings[BackupPrefKeys.AVATAR_REV] = it.toString() }
            account.mediatorDid?.let { strings[BackupPrefKeys.MEDIATOR_DID] = it }
        }
        for (key in listOf(
            BackupPrefKeys.LANGUAGE,
            BackupPrefKeys.PLAYBACK_SPEED,
            BackupPrefKeys.LINK_PREVIEWS,
            BackupPrefKeys.INCOGNITO_KEYBOARD,
            BackupPrefKeys.DEFAULT_CHAT_TIMER,
            BackupPrefKeys.THEME_MODE,
        )) {
            preferences.getString(key)?.let { strings[key] = it }
        }
        strings[BackupPrefKeys.PRIVACY_LEVEL] = BackupPrivacyLevel.nameOf(routes.level.value)
        strings += preferences.getStringsWithPrefix(BackupPrefKeys.AUTO_DOWNLOAD_PREFIX)
        val timeout = preferences.getAppLockTimeoutMs(-1L).takeIf { it >= 0 }
        return BackupPrefs(
            strings = strings,
            longs = listOfNotNull(timeout?.let { BackupPrefKeys.LOCK_TIMEOUT_MS to it }).toMap(),
            bools = mapOf(BackupPrefKeys.BIOMETRICS to preferences.isBiometricsEnabled()),
        )
    }

    override suspend fun write(prefs: BackupPrefs) {
        for ((key, value) in prefs.strings) {
            when (key) {
                BackupPrefKeys.DISPLAY_NAME, BackupPrefKeys.AVATAR -> Unit
                BackupPrefKeys.MEDIATOR_DID -> accountDao.setMediatorDid(value)
                // An archive is not trusted to name a revision: one that is not in range leaves it as it is
                BackupPrefKeys.NAME_REV -> value.toLongOrNull()?.takeIf { it in 1..ProfileCodec.MAX_REV }?.let { accountDao.setNameRev(it) }
                BackupPrefKeys.AVATAR_REV -> value.toLongOrNull()?.takeIf { it in 1..ProfileCodec.MAX_REV }?.let { accountDao.setAvatarRev(it) }
                BackupPrefKeys.LANGUAGE -> preferences.saveLanguageCode(value)
                // An archive is not trusted to name a mode: one that is not ours leaves the choice as it is
                BackupPrefKeys.THEME_MODE -> ThemeMode.fromName(value)?.let(preferences::saveThemeMode)
                BackupPrefKeys.PRIVACY_LEVEL -> restoreLevel(BackupPrivacyLevel.levelOf(value))
                else -> preferences.saveString(key, value)
            }
        }
        prefs.longs[BackupPrefKeys.LOCK_TIMEOUT_MS]?.let(preferences::saveAppLockTimeoutMs)
        prefs.bools[BackupPrefKeys.BIOMETRICS]?.let(preferences::saveBiometricsEnabled)
    }

    /** A phone with no choice takes the archive's as its first; after that a file only raises the level. */
    private suspend fun restoreLevel(archived: PrivacyLevel) {
        if (!routes.isLevelChosen) {
            routes.chooseInitialLevel(archived)
        } else if (archived > routes.level.value) {
            // The way every raise is made, so what comes before one happens here too
            privacy.get().takeOver(archived)
            // A file's raise holds also when what the level carries along could not be done
            if (routes.level.value < archived) routes.setLevel(archived)
        }
    }

    /** Every key [write] stores is the preferences' own key of the same name, but for the mediator DID and the two revisions, which are columns of the account row. */
    override suspend fun remove(keys: Collection<String>) {
        for (key in keys) {
            when (key) {
                BackupPrefKeys.MEDIATOR_DID -> accountDao.setMediatorDid(null)
                BackupPrefKeys.NAME_REV -> accountDao.setNameRev(0)
                BackupPrefKeys.AVATAR_REV -> accountDao.setAvatarRev(0)
                else -> preferences.removeValue(key)
            }
        }
    }
}

/** The privacy level as an archive names it. An unknown name reads as Maximum: a level is never given up on a guess. */
internal object BackupPrivacyLevel {
    fun nameOf(level: PrivacyLevel): String = when (level) {
        PrivacyLevel.STANDARD -> "standard"
        PrivacyLevel.TOR -> "medium"
        PrivacyLevel.MAXIMUM -> "maximum"
    }

    fun levelOf(name: String?): PrivacyLevel = PrivacyLevel.entries.firstOrNull { nameOf(it) == name } ?: PrivacyLevel.MAXIMUM
}
