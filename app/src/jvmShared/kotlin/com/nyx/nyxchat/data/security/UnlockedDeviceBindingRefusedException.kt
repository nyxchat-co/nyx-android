package com.nyx.nyxchat.data.security

import java.security.GeneralSecurityException

/**
 * The Keystore refused a key bound to an unlocked device (`setUnlockedDeviceRequired`) twice, the
 * second time after the device's unlock had time to reach it, while the device says it is
 * unlocked: some phones' keystore2 never loads the super key that binding encrypts under (it is
 * loaded by a credential unlock, and a fingerprint unlock fails to load it). The caller decides
 * whether a key without the binding may take its place.
 *
 * With [lockStateStale] the key itself is fine: the Keystore of Android 15 and later was told that the
 * phone is locked, and the phone's next unlock with its own PIN or pattern puts that right.
 */
class UnlockedDeviceBindingRefusedException(cause: Throwable, val lockStateStale: Boolean = false) : GeneralSecurityException("The Keystore refuses the unlocked-device binding while the device is unlocked", cause)
