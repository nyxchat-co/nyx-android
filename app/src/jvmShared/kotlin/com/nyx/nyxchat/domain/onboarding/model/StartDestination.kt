package com.nyx.nyxchat.domain.onboarding.model

/**
 * Where the app opens. The domain decides; `ui/` maps each value to a navigation route.
 */
enum class StartDestination {
    /** Onboarding has not finished on this device, or the check failed: start it. */
    WELCOME,

    /** Onboarding finished earlier on this device: unlock with the PIN or biometrics. */
    LOGIN,

    /**
     * Old data that no key vault can open is still on the device after a wipe and restart: the
     * app cannot erase it itself, so the user clears the app's data in the system settings.
     */
    CLEAR_APP_DATA,
}
