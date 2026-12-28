package com.nyx.nyxchat.data.call

import android.app.KeyguardManager
import android.app.NotificationManager
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.Ringtone
import android.media.RingtoneManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import android.provider.Settings
import androidx.core.app.NotificationManagerCompat
import com.nyx.nyxchat.ui.StartedActivities
import com.nyx.nyxchat.ui.notification.NotificationChannelSpec
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The ring while the screen of a call, 1:1 or group, is up (`docs/protocols/calls.md`, "On the device"). The incoming notification rings through
 * its channel until the screen shows; from then on it posts silently, with no heads-up over the
 * screen, and this plays the device's ringtone and the vibration in its place until the ring is
 * answered, declined or over. It follows the ringer switch: silent plays nothing, vibrate only shakes.
 *
 * Where the system does not sound the notification of a ring ([ringsItself]), this rings from the call service too, and its notification
 * is a silent one. The ring then goes on as it is while a screen comes and goes.
 */
@Singleton
class CallRinger @Inject constructor(
    @ApplicationContext private val context: Context,
) {
    /** The 1:1 call screen is on screen; it owns the ring, and the notification stays quiet. */
    @Volatile
    var screenVisible = false

    /** When the call screen was last launched and has not shown yet, or 0. */
    @Volatile
    var launchedAt = 0L

    /**
     * An activity of the app is started on an unlocked device: the platform lets a new ring open its screen. The 1:1 call screen alone
     * counts only [withCallScreen].
     */
    fun appInForeground(withCallScreen: Boolean = false): Boolean = (StartedActivities.any || (withCallScreen && StartedActivities.onlyCall)) &&
        context.getSystemService(KeyguardManager::class.java)?.isKeyguardLocked != true

    /** The lock screen shows or the screen is off: where the platform shows a ring's full-screen intent instead of a heads-up. */
    fun lockedOrDark(): Boolean = context.getSystemService(KeyguardManager::class.java)?.isKeyguardLocked == true ||
        context.getSystemService(PowerManager::class.java)?.isInteractive == false

    /**
     * The user let the app draw over other apps, the one exemption a background ring has to start the call screen itself.
     * ColorOS lowers the ring of apps off its own list to default importance, and the system then drops the full-screen intent.
     */
    fun mayStartFromBackground(): Boolean = Settings.canDrawOverlays(context)

    /** The user has not turned off full-screen calls for the app (Android 14 and later), which the call screen opened by hand respects too. */
    fun mayUseFullScreen(): Boolean = Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE ||
        context.getSystemService(NotificationManager::class.java)?.canUseFullScreenIntent() != false

    /** Whether a loud ring opens its own screen now, over the lock screen. Asked before [wakeScreen], which turns a dark screen on. */
    fun mayOpenOverLockScreen(): Boolean = lockedOrDark() && mayStartFromBackground() && mayUseFullScreen()

    /**
     * Whether a ring may keep quiet until the screen it opens shows. ColorOS refuses the start from the background even with
     * [mayStartFromBackground], without a word, so there the ring sounds at once and the start is only tried.
     */
    fun mayWaitForScreen(foreground: Boolean): Boolean = foreground || !onColorOs()

    /**
     * Turns the screen on for a ring on a sleeping device. The full-screen intent does that by itself, but some OEM
     * builds lower the ring's importance below high and the system then drops the intent, leaving a phone that rings
     * with its screen dark.
     */
    @Suppress("DEPRECATION")
    fun wakeScreen() {
        val power = context.getSystemService(PowerManager::class.java) ?: return
        if (power.isInteractive) return
        power.newWakeLock(PowerManager.SCREEN_BRIGHT_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP or PowerManager.ON_AFTER_RELEASE, WAKE_TAG).acquire(WAKE_MS)
    }

    /** The notification stays quiet while the screen shows or its launch is still pending. */
    fun screenOwnsRing(): Boolean = ringQuiet(screenVisible, launchedAt, SystemClock.elapsedRealtime())

    /** Whose screen a ring sounds at. One screen can close while the other already shows. */
    enum class Screen { DIRECT, GROUP }

    /** The screens the ringtone plays for; it goes on until the last of them stops it. */
    private val sounding = mutableSetOf<Screen>()
    private var ringtone: Ringtone? = null
    private var focus: AudioFocusRequest? = null
    private val handler = Handler(Looper.getMainLooper())

    /** The rings that go on from the call service while no screen shows. */
    private val hosted = mutableSetOf<Screen>()

    /**
     * ColorOS lowers the notification of a ring and neither sounds nor vibrates for it, so there the app rings itself, unless the person
     * turned off the ring's notification or its sound.
     */
    fun ringsItself(): Boolean {
        if (!onColorOs()) return false
        val manager = NotificationManagerCompat.from(context)
        fun importanceOf(channel: NotificationChannelSpec) = manager.getNotificationChannelCompat(channel.id)?.importance ?: NotificationManagerCompat.IMPORTANCE_NONE
        return manager.areNotificationsEnabled() &&
            importanceOf(NotificationChannelSpec.CALLS_INCOMING) >= NotificationManagerCompat.IMPORTANCE_DEFAULT &&
            importanceOf(NotificationChannelSpec.CALLS_INCOMING_SILENT) > NotificationManagerCompat.IMPORTANCE_NONE
    }

    /** Plays while a 1:1 ring is [aloud] under a visible screen or from the call service, and stops otherwise. */
    @Synchronized
    fun follow(aloud: Boolean) {
        if (aloud && (screenVisible || Screen.DIRECT in hosted)) play(Screen.DIRECT) else stop(Screen.DIRECT)
    }

    /** Rings for [screen] from the call service, which holds the foreground: no process that is frozen or gone rings on. */
    @Synchronized
    fun host(screen: Screen) {
        hosted += screen
        play(screen)
    }

    /** The call service rings no more for [screen]. */
    @Synchronized
    fun stopHosted(screen: Screen) {
        if (screen in hosted) stop(screen)
    }

    @Synchronized
    fun stop(screen: Screen) {
        hosted -= screen
        if (!sounding.remove(screen) || sounding.isNotEmpty()) return
        handler.removeCallbacksAndMessages(null)
        ringtone?.stop()
        ringtone = null
        focus?.let { context.getSystemService(AudioManager::class.java)?.abandonAudioFocusRequest(it) }
        focus = null
        context.getSystemService(Vibrator::class.java)?.cancel()
    }

    @Suppress("DEPRECATION")
    @Synchronized
    fun play(screen: Screen) {
        val doNotDisturb = context.getSystemService(NotificationManager::class.java)?.currentInterruptionFilter != NotificationManager.INTERRUPTION_FILTER_ALL
        if (doNotDisturb || !sounding.add(screen) || sounding.size > 1) return
        val audio = context.getSystemService(AudioManager::class.java)
        val mode = audio?.ringerMode ?: AudioManager.RINGER_MODE_NORMAL
        val attributes = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_NOTIFICATION_RINGTONE)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
            .build()
        focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT).setAudioAttributes(attributes).build().also { audio?.requestAudioFocus(it) }
        if (mode == AudioManager.RINGER_MODE_NORMAL) {
            ringtone = RingtoneManager.getRingtone(context, RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE))?.apply {
                audioAttributes = attributes
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) isLooping = true else handler.postDelayed(::playAgain, REPLAY_CHECK_MS)
                play()
            }
        }
        if (mode != AudioManager.RINGER_MODE_SILENT) {
            context.getSystemService(Vibrator::class.java)?.vibrate(VibrationEffect.createWaveform(VIBRATION_PATTERN, 0), attributes)
        }
    }

    /** Before Android 9 a ringtone cannot loop, and some are shorter than a ring. */
    @Synchronized
    private fun playAgain() {
        val tone = ringtone ?: return
        if (!tone.isPlaying) tone.play()
        handler.postDelayed(::playAgain, REPLAY_CHECK_MS)
    }

    companion object {
        private const val REPLAY_CHECK_MS = 500L

        /** How long a launched call screen may take to show before the heads-up comes back. */
        const val LAUNCH_TIMEOUT_MS = 1_500L

        private val VIBRATION_PATTERN = longArrayOf(0, 1_000, 1_000)

        private const val WAKE_TAG = "nyx:ring-wake"

        /** How long the ring holds the screen on; the device's own screen timeout takes over after it. */
        private const val WAKE_MS = 3_000L
    }
}

internal fun ringQuiet(screenVisible: Boolean, launchedAt: Long, now: Long): Boolean = screenVisible || (launchedAt != 0L && now - launchedAt < CallRinger.LAUNCH_TIMEOUT_MS)

/**
 * Only a new ring opens its screen, 1:1 or group, and never where another call [holdsScreen]: from a foreground, or [overLockScreen], a loud
 * ring on a locked or dark device of an app that may draw over others.
 */
internal fun opensCallScreen(foreground: Boolean, holdsScreen: Boolean, newRing: Boolean, overLockScreen: Boolean): Boolean = newRing && !holdsScreen && (foreground || overLockScreen)
