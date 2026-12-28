package com.nyx.nyxchat.data.security

import java.security.GeneralSecurityException

/**
 * The Keystore refused a key bound to an unlocked device (`setUnlockedDeviceRequired`) twice, the
 * second time after the device's unlock had time to reach it, while the device says it is
 * unlocked: some phones' keystore2 never loads the super key that binding encrypts under (it is
 * loaded by a credential unlock, and a fingerprint unlock fails to load it). The caller decides
 * whether a key without the binding may take its place.
 */
class UnlockedDeviceBindingRefusedException(cause: Throwable) : GeneralSecurityException("The Keystore refuses the unlocked-device binding while the device is unlocked", cause)

/**
 * The Keystore of Android 15 and later takes the unlocked phone for locked. The key itself is fine, and the phone's next unlock
 * with its own PIN or pattern puts that right, so no key without the binding takes its place.
 */
class KeystoreLockStateStaleException(cause: Throwable) : GeneralSecurityException("The Keystore takes the unlocked device for locked", cause)
