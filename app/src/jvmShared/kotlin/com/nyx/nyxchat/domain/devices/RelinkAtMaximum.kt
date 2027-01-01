package com.nyx.nyxchat.domain.devices

import com.nyx.nyxchat.domain.tor.repository.MediatorRouteRepository
import com.nyx.nyxchat.domain.whistle.MailboxHold
import com.nyx.nyxchat.utils.logging.Logger
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.cancellation.CancellationException

/**
 * What the Maximum level asks of what was linked below it: [devices] this main device unlinks, or [thisDevice] on a linked one. [asksByChat]
 * says that this is a linked device whose chats can be asked for one by one.
 */
data class RelinkNeed(val devices: List<OwnDevice> = emptyList(), val thisDevice: Boolean = false, val asksByChat: Boolean = false)

/** What the main device noted of the person's answers to [RelinkAtMaximum], by device id, kept in its database. */
interface RelinkMarks {

    /** The devices the person said to unlink that are not unlinked yet. */
    suspend fun owed(): Set<String>

    suspend fun owe(ownDeviceIds: List<String>)

    suspend fun settle(ownDeviceId: String)

    suspend fun dropOwed()

    /** The devices the person was asked about and kept. */
    suspend fun kept(): Set<String>

    suspend fun keep(ownDeviceIds: List<String>)

    /** For what builds without a database: nothing is noted. */
    object None : RelinkMarks {
        override suspend fun owed() = emptySet<String>()

        override suspend fun owe(ownDeviceIds: List<String>) = Unit

        override suspend fun settle(ownDeviceId: String) = Unit

        override suspend fun dropOwed() = Unit

        override suspend fun kept() = emptySet<String>()

        override suspend fun keep(ownDeviceIds: List<String>) = Unit
    }
}

/** The two steps a change of the level takes with the devices the person said to unlink. */
interface RelinkOnRaise {

    /** Notes the person's yes, before the level changes. */
    suspend fun owe(ownDeviceIds: List<String>)

    /** Unlinks what is noted while Maximum is in force, and forgets it below: the raise it was part of did not happen. */
    suspend fun finish()

    object None : RelinkOnRaise {
        override suspend fun owe(ownDeviceIds: List<String>) = Unit

        override suspend fun finish() = Unit
    }
}

/** Whether the chats stay where they are: a device is still on the way out, or the person has yet to say. */
fun interface RelinkHold {
    suspend fun holdsMoves(): Boolean
}

/**
 * The devices whose pair to the main one is no mailbox, which is what a device linked below Maximum has ([MainPair]): at Maximum
 * they make no mailbox, and work there only once they are linked again.
 *
 * The main device unlinks them only after the person said yes, and only while Maximum is in force, where a removal tells no
 * contact at once. The yes is noted before the level changes, so a run that ended in between is finished by the next. No chat
 * moves while one is to be unlinked or not yet asked about ([holdsMoves]).
 */
@Singleton
class RelinkAtMaximum @Inject constructor(
    private val devices: dagger.Lazy<DeviceBook>,
    private val mailboxes: dagger.Lazy<MailboxHold>,
    private val mainPair: MainPair,
    private val marks: dagger.Lazy<RelinkMarks>,
    private val routes: MediatorRouteRepository,
    private val unlink: dagger.Lazy<UnlinkDeviceUseCase>,
) : RelinkOnRaise,
    RelinkHold {

    /** What a raise to Maximum asks, at whatever level this device is. */
    suspend fun need(): RelinkNeed = if (devices.get().isMain()) {
        RelinkNeed(devices.get().ownDevices().filter { !it.main && it.name.isNotBlank() && !mailboxes.get().isMailbox(it.linkOurDid) })
    } else {
        RelinkNeed(asksByChat = devices.get().mainHoldsUnmoved(), thisDevice = !mainPair.isMailbox())
    }

    /** [need] while Maximum is in force; nothing otherwise. */
    suspend fun atMaximum(): RelinkNeed = if (inForce()) need() else RelinkNeed()

    /** The devices to ask the person about: at Maximum, neither asked about before nor on the way out. */
    suspend fun unasked(): List<OwnDevice> {
        val stale = atMaximum().devices
        if (stale.isEmpty()) return stale
        val asked = marks.get().kept() + marks.get().owed()
        return stale.filterNot { it.id in asked }
    }

    override suspend fun holdsMoves() = marks.get().owed().isNotEmpty() || unasked().isNotEmpty()

    /** The person keeps these as they are: they are not asked about again. */
    suspend fun keep(ownDeviceIds: List<String>) = marks.get().keep(ownDeviceIds)

    override suspend fun owe(ownDeviceIds: List<String>) = marks.get().owe(ownDeviceIds)

    override suspend fun finish() {
        val owed = marks.get().owed()
        // A guessed level reads as Maximum and may not be it: nothing is removed or forgotten on it
        if (owed.isEmpty() || routes.isLevelGuessed) return
        if (!inForce()) return marks.get().dropOwed()
        // A raise that is not stored may be gone at the next start
        if (!routes.storeRaise()) return
        owed.forEach { unlinkOwed(it) }
    }

    /** One that cannot be unlinked now stays noted and does not hold up the others. */
    private suspend fun unlinkOwed(ownDeviceId: String) {
        try {
            unlink.get()(ownDeviceId)
            marks.get().settle(ownDeviceId)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.w(TAG, "A device was not unlinked (${e.javaClass.simpleName})")
        }
    }

    private fun inForce() = routes.isLevelChosen && !routes.isLevelGuessed && routes.privacyLevel.value.maxAnonymity

    private companion object {
        const val TAG = "DEVICE_LINK"
    }
}
