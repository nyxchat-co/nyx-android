package com.nyx.nyxchat

import com.nyx.nyxchat.domain.auth.KeyGate
import com.nyx.nyxchat.domain.auth.UnwrappedKeys

/** Fixed data keys for tests that need an open [KeyGate] and do not care what is in it. */
fun testKeys(): UnwrappedKeys = UnwrappedKeys(ByteArray(UnwrappedKeys.KEY_BYTES) { 0x11 }, ByteArray(UnwrappedKeys.KEY_BYTES) { 0x22 })

/** Loads [testKeys] and opens the gate, as a PIN that has opened the vault does. */
fun KeyGate.openWithTestKeys(): KeyGate = apply {
    load(testKeys())
    open()
}

/** A gate of a session the user unlocked. */
fun openKeyGate(): KeyGate = KeyGate().openWithTestKeys()
