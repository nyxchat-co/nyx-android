package com.nyx.nyxchat.domain.devices

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow

/** One device of this account as the Linked devices screen lists it. [pending] is a device that was scanned and has not answered yet. */
data class AccountDevice(val id: String, val name: String, val platform: String, val main: Boolean) {
    val pending: Boolean get() = name.isBlank()
}

/** The devices of this account as this install knows them, and which role it has. */
interface LinkedDevices {

    /** Every device of the account that is not this one, as it changes. */
    fun observe(): Flow<List<AccountDevice>>

    /** Whether this install is the main device (an account of one device is its own main device). */
    suspend fun isMain(): Boolean

    companion object {
        /** An account of one device. */
        val Single: LinkedDevices = object : LinkedDevices {
            override fun observe(): Flow<List<AccountDevice>> = emptyFlow()

            override suspend fun isMain(): Boolean = true
        }
    }
}
