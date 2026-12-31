package com.nyx.nyxchat.data.tor

import com.nyx.nyxchat.data.local.preferences.KeyValueEditor
import com.nyx.nyxchat.data.local.preferences.KeyValueStore
import com.nyx.nyxchat.domain.tor.model.PrivacyLevel
import com.nyx.nyxchat.utils.logging.Logger
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

/** The way the main account's traffic goes to the mediator. */
enum class MediatorRoute {
    /** The pinned clearnet host: today's route. */
    CLEARNET,

    /** The mediator's onion service through Tor, "Use Tor for all chats" (`docs/protocols/whistles.md`, "Transport: one socket over Tor per whistle"). */
    ONION,
}

/**
 * The person's [PrivacyLevel], from which the route of the main account follows, kept in
 * [preferences] (the encrypted file of the other per-person settings) under [KEY_PRIVACY_LEVEL], and
 * whether this account has authenticated over the onion route before ([KEY_ONION_ESTABLISHED]).
 *
 * [level] is read once when the store is made and moved by every [setLevel], so a request
 * asks [isTor] at once, from any thread, with no disk or Keystore read on its path. Until a choice is
 * stored it reads as [PrivacyLevel.MAXIMUM] and [isLevelChosen] is false: onboarding asks the person
 * ([chooseInitialLevel]), and the socket and Tor wait for the answer.
 *
 * **Fails closed.** A stored value that cannot be read (a Keystore error, a value of another type)
 * reads as [PrivacyLevel.MAXIMUM], for the rest of the process: the route never falls back to the
 * clearnet because a file could not be read. Only [setLevel] with a lower level moves it down, and
 * the only caller of that is the person's own action ([MediatorRouteController]).
 *
 * [onionEstablished] picks the proof of work of an onion AUTH: the cheap one once the mediator has
 * accepted this account over the onion route, the dearer one before that or after it said
 * `pow_required`. An unreadable value reads as not established.
 */
class MediatorRouteStore internal constructor(private val preferences: KeyValueStore) : com.nyx.nyxchat.domain.tor.MaxAnonymityMode {
    override fun isOn(): Boolean = _level.value.maxAnonymity

    private val _level = MutableStateFlow(PrivacyLevel.MAXIMUM)

    @Volatile
    private var chosen = false

    /** Whether the last raising of the level could not be written, so it holds in memory but a restart would read the old one. */
    @Volatile
    private var raiseUnwritten = false

    /** Whether the level is a guess: the stored one could not be read, and none was stored since. */
    @Volatile
    var isLevelGuessed = false
        private set

    init {
        val stored = readLevel()
        _level.value = stored.level
        chosen = stored.chosen
        isLevelGuessed = stored.guessed
    }

    private val _raisePending = MutableStateFlow(false)

    /**
     * A raise of the level is under way and the level still reads as before, so whatever holds only below the new one asks this
     * too. Kept in memory: a process that dies reads the level that was stored.
     */
    var isRaisePending: Boolean by _raisePending::value

    /** [isRaisePending], for what is under way when a raise begins. */
    val raisePending: StateFlow<Boolean> = _raisePending.asStateFlow()

    /** The level in force; moves on every [setLevel]. */
    val level: StateFlow<PrivacyLevel> = _level.asStateFlow()

    /** Whether all chats go through Tor; follows [level]. */
    val torForAll: Flow<Boolean> = _level.map { it.torForAll }.distinctUntilChanged()

    @Volatile
    private var established = readEstablished()

    /** Whether a level is stored: the person picked one, or a restored archive carried one. Until then [level] reads as [PrivacyLevel.MAXIMUM]. */
    override val isLevelChosen: Boolean get() = chosen

    /** Whether the main account's traffic goes over Tor now. */
    val isTor: Boolean get() = _level.value.torForAll

    /** The route a dial or a transfer takes now. */
    val route: MediatorRoute get() = if (isTor) MediatorRoute.ONION else MediatorRoute.CLEARNET

    /** Whether the mediator accepted this account over the onion route and has not asked for the dearer proof since. */
    val onionEstablished: Boolean get() = established

    /**
     * Stores the level. Raising it takes effect at once, whether or not the write reached the disk,
     * since more privacy is the safe side; lowering it takes effect only once it is stored, so an
     * unwritten lowering never leaves a phone on a level that the next start puts back up.
     *
     * A raise that was not written is written again with the next [setOnionEstablished], which is
     * what an onion AUTH that the mediator accepted calls.
     *
     * @return whether the choice is stored
     */
    fun setLevel(level: PrivacyLevel): Boolean {
        val raising = level > _level.value
        val editor = preferences.edit().putString(KEY_PRIVACY_LEVEL, level.name)
        val from = _level.value
        // In the same commit as the level: a process that dies next has both or neither
        when {
            level == from -> Unit
            level == PrivacyLevel.STANDARD && from == wayBack -> editor.putString(KEY_RETURN_LEVEL, from.name)
            else -> editor.remove(KEY_RETURN_LEVEL)
        }
        if (raising) {
            _level.value = level
            chosen = true
        }
        val written = editor.commit()
        if (raising) {
            raiseUnwritten = !written
        } else if (written) {
            raiseUnwritten = false
        }
        if (!raising && written) {
            _level.value = level
            chosen = true
        }
        if (raising || written) isLevelGuessed = false
        if (!written) Logger.w(TAG, "The privacy level was not stored")
        return written
    }

    /**
     * Stores the first choice of a level, whatever the level reads as now: [setLevel] stores nothing new
     * for the level that an unchosen account already reads as.
     *
     * @return whether the choice is stored; nothing changes when it is not
     */
    fun chooseInitialLevel(level: PrivacyLevel): Boolean {
        if (!preferences.edit().putString(KEY_PRIVACY_LEVEL, level.name).remove(KEY_RETURN_LEVEL).commit()) {
            Logger.w(TAG, "The privacy level was not stored")
            return false
        }
        raiseUnwritten = false
        isLevelGuessed = false
        _level.value = level
        chosen = true
        return true
    }

    /**
     * The level the person left through the offer of Standard, while the level is still Standard;
     * null when there is none or it cannot be read. Read from the preferences at every call and never
     * when the store is made, so only what runs past the PIN reads it.
     */
    fun returnLevel(): PrivacyLevel? {
        if (_level.value != PrivacyLevel.STANDARD) return null
        val stored = try {
            preferences.getString(KEY_RETURN_LEVEL, null)
        } catch (e: Exception) {
            Logger.w(TAG, "The level to go back to cannot be read (${e.javaClass.simpleName})")
            null
        } ?: return null
        return PrivacyLevel.entries.firstOrNull { it.name == stored && it.torForAll }
    }

    /** The level a move to Standard stores as the way back, while [keepingWayBack] runs. */
    @Volatile
    private var wayBack: PrivacyLevel? = null

    /**
     * Runs [change], made by the offer of Standard or by its way back. While it runs, a move from
     * [level] to Standard stores the name of [level] under a key of its own, in the commit that stores
     * the level ([setLevel]). Any other change of the level removes the key.
     */
    suspend fun <T> keepingWayBack(level: PrivacyLevel, change: suspend () -> T): T {
        wayBack = level
        return try {
            change()
        } finally {
            wayBack = null
        }
    }

    /** Writes again a raise that could not be written; true when the level in force is the stored one. */
    fun storeRaise(): Boolean {
        if (raiseUnwritten && preferences.edit().putString(KEY_PRIVACY_LEVEL, _level.value.name).remove(KEY_RETURN_LEVEL).commit()) raiseUnwritten = false
        return !raiseUnwritten
    }

    /** Records that the mediator accepted (or, with `false`, asked again for the dearer proof of) an onion AUTH of this account. */
    fun setOnionEstablished(value: Boolean) {
        established = value
        val editor = preferences.edit().putBoolean(KEY_ONION_ESTABLISHED, value)
        // A raise that was not written is tried again here, over a connection that works
        if (raiseUnwritten) {
            if (editor.putString(KEY_PRIVACY_LEVEL, _level.value.name).remove(KEY_RETURN_LEVEL).commit()) raiseUnwritten = false
        } else {
            editor.apply()
        }
    }

    /**
     * Puts the level into [editor], which clears the preferences on a logout: the choice is the
     * phone's, not the account's, and a logout is no lowering by the person, so it is kept, a chosen
     * Standard too.
     */
    internal fun keep(editor: KeyValueEditor) {
        if (chosen) editor.putString(KEY_PRIVACY_LEVEL, _level.value.name)
    }

    /** The account left (the preferences were cleared on a logout): the next one has not authenticated over the onion route yet. */
    internal fun forgetAccount() {
        established = false
    }

    /** What the preferences hold of the level: nothing stored reads as an unchosen [PrivacyLevel.MAXIMUM]. */
    private data class Stored(val level: PrivacyLevel, val chosen: Boolean, val guessed: Boolean = false)

    private fun readLevel(): Stored = try {
        val stored = preferences.getString(KEY_PRIVACY_LEVEL, null)
        // A value that names no level reads as the top one, like a read that fails: a level is never given up on a guess
        if (stored == null) {
            Stored(PrivacyLevel.MAXIMUM, chosen = false)
        } else {
            val level = PrivacyLevel.entries.firstOrNull { it.name == stored }
            Stored(level ?: PrivacyLevel.MAXIMUM, chosen = true, guessed = level == null)
        }
    } catch (e: Exception) {
        // The type only: a Keystore error can quote what it failed on. The level is Maximum all the same, so nothing leaves the Tor route
        Logger.w(TAG, "The privacy level cannot be read (${e.javaClass.simpleName}) - Tor and mailboxes stay on")
        Stored(PrivacyLevel.MAXIMUM, chosen = true, guessed = true)
    }

    private fun readEstablished(): Boolean = try {
        preferences.getBoolean(KEY_ONION_ESTABLISHED, false)
    } catch (e: Exception) {
        false
    }

    companion object {
        private const val TAG = "MediatorRouteStore"
        const val KEY_PRIVACY_LEVEL = "privacy_level"
        const val KEY_ONION_ESTABLISHED = "main_onion_established"
        const val KEY_RETURN_LEVEL = "privacy_level_return"
    }
}
