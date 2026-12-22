package com.nyx.nyxchat.desktop.security

import com.sun.jna.Library
import com.sun.jna.Native
import com.sun.jna.NativeLibrary
import com.sun.jna.Pointer
import com.sun.jna.ptr.PointerByReference

/**
 * [DeviceSecretStore] over a generic-password item of the macOS Keychain, readable only while the
 * Mac is unlocked and never synchronised to iCloud. [keychain] is the one keychain to use; null is
 * the user's default, the login keychain. The tests give it a keychain of their own.
 */
class MacKeychainStore(
    private val service: String,
    private val account: String,
    private val keychain: Pointer? = null,
) : DeviceSecretStore {
    private interface CoreFoundation : Library {
        fun CFStringCreateWithCString(allocator: Pointer?, string: String, encoding: Int): Pointer

        fun CFDataCreateMutable(allocator: Pointer?, capacity: Long): Pointer

        fun CFDataAppendBytes(data: Pointer, bytes: ByteArray, length: Long)

        fun CFDataGetLength(data: Pointer): Long

        fun CFDataGetBytePtr(data: Pointer): Pointer

        fun CFDataGetMutableBytePtr(data: Pointer): Pointer

        fun CFDictionaryCreateMutable(allocator: Pointer?, capacity: Long, keyCallBacks: Pointer, valueCallBacks: Pointer): Pointer

        fun CFDictionarySetValue(dictionary: Pointer, key: Pointer, value: Pointer)

        fun CFArrayCreate(allocator: Pointer?, values: Array<Pointer>, count: Long, callBacks: Pointer): Pointer

        fun CFRelease(value: Pointer)
    }

    private interface Security : Library {
        fun SecItemAdd(attributes: Pointer, result: Pointer?): Int

        fun SecItemCopyMatching(query: Pointer, result: PointerByReference): Int

        fun SecItemDelete(query: Pointer): Int
    }

    override val available: Boolean = true

    override fun read(): ByteArray? = withQuery(searchList = true) { query ->
        query[security("kSecReturnData")] = core("kCFBooleanTrue")
        query[security("kSecMatchLimit")] = security("kSecMatchLimitOne")
        val found = PointerByReference()
        val status = SEC.SecItemCopyMatching(query.dictionary, found)
        if (status == ERR_NOT_FOUND) return@withQuery null
        check(status == 0) { "Keychain read failed: $status" }
        val data = found.value
        try {
            CF.CFDataGetBytePtr(data).getByteArray(0, CF.CFDataGetLength(data).toInt())
        } finally {
            CF.CFRelease(data)
        }
    }

    override fun write(secret: ByteArray) {
        delete()
        val data = CF.CFDataCreateMutable(null, 0)
        try {
            CF.CFDataAppendBytes(data, secret, secret.size.toLong())
            withQuery(searchList = false) { attributes ->
                attributes[security("kSecValueData")] = data
                attributes[security("kSecAttrAccessible")] = security("kSecAttrAccessibleWhenUnlockedThisDeviceOnly")
                keychain?.let { attributes[security("kSecUseKeychain")] = it }
                val status = SEC.SecItemAdd(attributes.dictionary, null)
                check(status == 0) { "Keychain write failed: $status" }
            }
        } finally {
            CF.CFDataGetMutableBytePtr(data).clear(secret.size.toLong())
            CF.CFRelease(data)
        }
    }

    override fun delete() {
        withQuery(searchList = true) { query ->
            val status = SEC.SecItemDelete(query.dictionary)
            check(status == 0 || status == ERR_NOT_FOUND) { "Keychain delete failed: $status" }
        }
    }

    /** A mutable dictionary that releases every object put into it by [put], with the dictionary. */
    private class Query(val dictionary: Pointer) {
        val owned = mutableListOf<Pointer>()

        operator fun set(key: Pointer, value: Pointer) = CF.CFDictionarySetValue(dictionary, key, value)

        fun put(key: Pointer, created: Pointer) {
            owned += created
            set(key, created)
        }
    }

    private fun <T> withQuery(searchList: Boolean, block: (Query) -> T): T {
        val query = Query(CF.CFDictionaryCreateMutable(null, 0, core("kCFTypeDictionaryKeyCallBacks", dereference = false), core("kCFTypeDictionaryValueCallBacks", dereference = false)))
        try {
            query[security("kSecClass")] = security("kSecClassGenericPassword")
            query.put(security("kSecAttrService"), CF.CFStringCreateWithCString(null, service, UTF8))
            query.put(security("kSecAttrAccount"), CF.CFStringCreateWithCString(null, account, UTF8))
            if (searchList && keychain != null) {
                query.put(security("kSecMatchSearchList"), CF.CFArrayCreate(null, arrayOf(keychain), 1, core("kCFTypeArrayCallBacks", dereference = false)))
            }
            return block(query)
        } finally {
            query.owned.forEach(CF::CFRelease)
            CF.CFRelease(query.dictionary)
        }
    }

    private companion object {
        const val UTF8 = 0x08000100
        const val ERR_NOT_FOUND = -25300

        val CF: CoreFoundation by lazy { Native.load("CoreFoundation", CoreFoundation::class.java) }
        val SEC: Security by lazy { Native.load("Security", Security::class.java) }

        fun security(name: String): Pointer = constant("Security", name)

        fun core(name: String, dereference: Boolean = true): Pointer = constant("CoreFoundation", name, dereference)

        /** The value of the exported constant [name], or with [dereference] false the address of an exported structure. */
        fun constant(library: String, name: String, dereference: Boolean = true): Pointer {
            val address = NativeLibrary.getInstance(library).getGlobalVariableAddress(name)
            return if (dereference) address.getPointer(0) else address
        }
    }
}
