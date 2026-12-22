package com.nyx.nyxchat.data.security

import javax.inject.Qualifier

/** The [PinMacKey] the key vault's KEK is bound to (`nyx_kek_mac_key`). */
@Qualifier
@Retention(AnnotationRetention.RUNTIME)
annotation class KekMac

/**
 * The [PinMacKey] a vault's KEK is bound to instead of [KekMac] on a phone whose Keystore refuses
 * the unlocked-device binding while unlocked (`nyx_kek_mac_key_unbound`); the vault header's
 * `FLAG_KEK_UNBOUND` says which one a vault uses.
 */
@Qualifier
@Retention(AnnotationRetention.RUNTIME)
annotation class KekMacUnbound
