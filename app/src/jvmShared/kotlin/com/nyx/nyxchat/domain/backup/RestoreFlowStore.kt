package com.nyx.nyxchat.domain.backup

import com.nyx.nyxchat.domain.transfer.TransferFailure
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import javax.inject.Inject
import javax.inject.Singleton

/** How the user chose to bring an account onto this phone. */
enum class RestoreMode { FromFile, FromTransfer, LinkDevice }

/** What Welcome tells the user once: why the last restore did not end in an account, or that the phone was erased. */
sealed interface RestoreNotice {
    data class Backup(val failure: BackupFailure) : RestoreNotice

    data class Transfer(val failure: TransferFailure) : RestoreNotice

    /** This phone was erased after its account moved to another one; the restart opened Welcome. */
    data object PhoneErased : RestoreNotice

    /** The link of this device to an account did not finish, so what had arrived was erased; the restart opened Welcome. */
    data object LinkUnfinished : RestoreNotice

    /** The same, because this device had no room for the account. */
    data object LinkNoSpace : RestoreNotice
}

/**
 * The restore the user picked on Welcome, carried in memory through PIN setup like
 * `PendingInviteStore` carries an invite: nothing reaches disk, a log or a saved state. After the
 * PIN, [mode] sends the user to the restore screen instead of the profile steps; a failed restore
 * leaves a [notice] for Welcome to show.
 */
@Singleton
class RestoreFlowStore @Inject constructor() {
    private val _mode = MutableStateFlow<RestoreMode?>(null)
    val mode: StateFlow<RestoreMode?> = _mode.asStateFlow()

    private val _notice = MutableStateFlow<RestoreNotice?>(null)
    val notice: StateFlow<RestoreNotice?> = _notice.asStateFlow()

    /** The user chose [mode] on Welcome; clears an older notice. */
    fun choose(mode: RestoreMode) {
        _notice.value = null
        _mode.value = mode
    }

    /** The restore ended for [notice]'s reason: back to Welcome with it. */
    fun fail(notice: RestoreNotice) {
        _mode.value = null
        _notice.value = notice
    }

    /** The restore finished or the user left the flow. */
    fun clear() {
        _mode.value = null
    }

    fun dismissNotice() {
        _notice.value = null
    }
}
