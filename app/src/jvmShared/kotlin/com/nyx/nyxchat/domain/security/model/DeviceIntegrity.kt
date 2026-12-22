package com.nyx.nyxchat.domain.security.model

/**
 * The outcome of the latest device integrity check: root detection plus the app integrity
 * checks (signature, installer, debuggable flag, hooking frameworks), as the security warning
 * renders it.
 *
 * The defaults describe a device with no findings, which is also what is reported before the
 * first check completes.
 *
 * @property isSecure true when root detection found nothing and every integrity check passed.
 * @property isRooted true when root detection fired.
 * @property isCompromised true when at least one app integrity check failed.
 * @property threatLevel how serious the findings are taken together.
 * @property rootDetails names of the root detection methods that fired.
 * @property integrityDetails names of the app integrity checks that failed.
 */
data class DeviceIntegrity(
    val isSecure: Boolean = true,
    val isRooted: Boolean = false,
    val isCompromised: Boolean = false,
    val threatLevel: ThreatLevel = ThreatLevel.NONE,
    val rootDetails: List<String> = emptyList(),
    val integrityDetails: List<String> = emptyList(),
) {
    /**
     * Severity of the findings, in ascending order, so levels compare with `<` and `>`. What the
     * app does at each level is up to [com.nyx.nyxchat.domain.security.repository.DeviceIntegrityRepository.isAppUsageAllowed].
     */
    enum class ThreatLevel {
        NONE,
        LOW,
        MEDIUM,
        HIGH,
        CRITICAL,
    }
}
