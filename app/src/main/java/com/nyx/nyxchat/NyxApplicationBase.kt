package com.nyx.nyxchat

import android.app.Application
import androidx.annotation.VisibleForTesting
import androidx.work.Configuration
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.SingletonImageLoader
import coil3.serviceLoaderEnabled
import com.nyx.nyxchat.data.attachments.AttachmentFileStore
import com.nyx.nyxchat.data.attachments.decode.IsolatedProcess
import com.nyx.nyxchat.data.attachments.media.Media3Logs
import com.nyx.nyxchat.data.attachments.transfer.PlatformTransferScheduler
import com.nyx.nyxchat.data.attachments.view.AttachmentImageComponents
import com.nyx.nyxchat.data.attachments.view.attachmentImages
import com.nyx.nyxchat.data.diag.CrashSlot
import com.nyx.nyxchat.data.diag.DiagLog
import com.nyx.nyxchat.data.diag.DiagStore
import com.nyx.nyxchat.data.diag.QuietRefusals
import com.nyx.nyxchat.data.local.preferences.UserPreferences
import com.nyx.nyxchat.data.localization.LocaleManager
import com.nyx.nyxchat.data.network.security.CertificatePinningValidator
import com.nyx.nyxchat.data.security.SecurityManager
import com.nyx.nyxchat.data.storage.AppWorkerFactory
import com.nyx.nyxchat.data.websocket.WebSocketLivenessMonitor
import com.nyx.nyxchat.domain.devices.OwedHistory
import com.nyx.nyxchat.domain.message.schedule.ScheduledSendCoordinator
import com.nyx.nyxchat.domain.reminder.ReminderCoordinator
import com.nyx.nyxchat.domain.security.PresenceCheck
import com.nyx.nyxchat.ui.StartedActivities
import com.nyx.nyxchat.ui.notification.NotificationAccent
import com.nyx.nyxchat.ui.notification.NotificationChannelRegistry
import com.nyx.nyxchat.ui.security.AppLockObserver
import com.nyx.nyxchat.ui.theme.NightMode
import com.nyx.nyxchat.utils.logging.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import uniffi.navia_core.DiagCode
import uniffi.navia_core.DiagKey
import javax.inject.Inject

/**
 * The Application's behaviour; `NyxChat` in the application module is the Hilt root that extends it. Hilt injects its fields inside `super.onCreate()`, in every process the app
 * starts, before SQLCipher's native library is loaded. Each field is a [dagger.Lazy], so injection
 * builds nothing, and [onCreate] resolves each one where it uses it, after the library is loaded
 * (`ApplicationInjectionTest`).
 *
 * The isolated image decoder's process is one of those processes. There [onCreate] returns right
 * after the injection and Media3's log setting ([Media3Logs]), before it loads the library or
 * resolves a field (`IsolatedProcessStartTest`).
 *
 * It is WorkManager's [Configuration.Provider]: the manifest removes WorkManager's App Startup
 * initializer, so WorkManager starts on demand, the first time the app enqueues work or the system
 * starts a job of it, and asks [workManagerConfiguration] then (`docs/protocols/attachments.md`, "On the device").
 */
abstract class NyxApplicationBase :
    Application(),
    SingletonImageLoader.Factory,
    Configuration.Provider {
    @Inject
    lateinit var securityManager: dagger.Lazy<SecurityManager>

    @Inject
    lateinit var localeManager: dagger.Lazy<LocaleManager>

    @Inject
    lateinit var userPreferences: dagger.Lazy<UserPreferences>

    @Inject
    lateinit var appLockObserver: dagger.Lazy<AppLockObserver>

    @Inject
    lateinit var presenceCheck: dagger.Lazy<PresenceCheck>

    @Inject
    lateinit var webSocketLivenessMonitor: dagger.Lazy<WebSocketLivenessMonitor>

    @Inject
    lateinit var scheduledSendCoordinator: dagger.Lazy<ScheduledSendCoordinator>

    @Inject
    lateinit var owedHistory: dagger.Lazy<OwedHistory>

    @Inject
    lateinit var reminderCoordinator: dagger.Lazy<ReminderCoordinator>

    @Inject
    lateinit var notificationChannelRegistry: dagger.Lazy<NotificationChannelRegistry>

    /** The crash slot, which [onCreate] arms before anything else can fail, and the store that writes the log once the PIN has opened the database. */
    @Inject
    lateinit var crashSlot: dagger.Lazy<CrashSlot>

    @Inject
    lateinit var diagStore: dagger.Lazy<DiagStore>

    /**
     * Coil's attachment fetcher, the isolated decoder's Coil decoder and the memory cache the app
     * lock empties, for [newImageLoader]. Resolving it builds no DAO, no file store and no decoder
     * service: those are behind `dagger.Lazy` until a request runs.
     */
    @Inject
    lateinit var attachmentImages: dagger.Lazy<AttachmentImageComponents>

    /**
     * Builds the transfer worker with its injected dependencies, for [workManagerConfiguration].
     * Resolving it builds nothing more: the worker's dependencies are each behind a `dagger.Lazy`.
     */
    @Inject
    lateinit var workerFactory: dagger.Lazy<AppWorkerFactory>

    /**
     * The attachment files, whose `tmp/` [onCreate] empties at every start (`docs/protocols/attachments.md`, "On the device").
     * Resolving it builds no DAO: the file store's own is behind a `dagger.Lazy`, and emptying
     * `tmp/` reads no row.
     */
    @Inject
    lateinit var attachmentFiles: dagger.Lazy<AttachmentFileStore>

    private val applicationScope = CoroutineScope(Dispatchers.Default)

    internal companion object {
        private const val TAG = "NyxChat"

        /** Whether this is the isolated image decoder's process. A seam for `IsolatedProcessStartTest`. */
        @VisibleForTesting
        var isIsolatedProcess: () -> Boolean = IsolatedProcess::isCurrent

        /**
         * Loads a native library. A seam for `IsolatedProcessStartTest`: Robolectric turns
         * `System.loadLibrary` into a no-op, so the test sees a load only through this.
         */
        @VisibleForTesting
        var loadLibrary: (String) -> Unit = System::loadLibrary
    }

    override fun onCreate() {
        super.onCreate()

        StartedActivities.install(this)

        // Media3's own log lines name a picked video's URI or path in an exception's message and
        // stack trace (docs/protocols/attachments.md, "On the device"): they keep their tag and the exception's type
        // only, in every process, before any player or Transformer exists. A static setting: no
        // file, no key.
        Media3Logs.install()

        // The isolated image decoder's process (docs/protocols/attachments.md, "On the device") has no files, no Keystore
        // and no network, and only decodes images: everything below would throw there. It loads no
        // library and resolves no field.
        if (isIsolatedProcess()) return

        DiagLog.event(DiagCode.APP_START, DiagKey.COLD to 1, DiagKey.LOCKED to 1)

        // SQLCipher must be loaded before any database operation
        loadLibrary("sqlcipher")

        crashSlot.get().install()
        QuietRefusals.install()

        initializeLocale()

        // The saved palette, before any activity or notification exists
        initializeTheme()

        // The notification channels exist before anything posts, in every process, and their
        // names follow the current language. A platform call: no key, no server.
        notificationChannelRegistry.get().register()

        // The presence check, before anything is shown: past its deadline the vault is destroyed
        // here and the erase follows, whatever started the process (launcher, push, alarm, boot).
        // Off, it is one preferences read and builds nothing else.
        presenceCheck.get().checkAtStart()

        // Lock the app at its lock deadline, in the background too.
        // Started here rather than in MainActivity because the timer is process-scoped: it
        // has to keep running while no Activity exists.
        appLockObserver.get().start()

        // Check the mediator socket on each return to the foreground (probing it only after a
        // real absence) and after a change of the default network, while a session is open; before
        // a PIN it builds nothing and registers no network callback. Started after the app lock on
        // purpose: both observe the process lifecycle, which dispatches ON_START in the order the
        // observers were added, so the app lock decides first whether this foregrounding locks
        // the session. Its close then runs after this callback and can race the liveness probe
        // started here.
        // AuthenticationStateManager disconnects the socket before it closes Navia, and the probe
        // packs with NaviaManager.packDirectIfOpen, which fails on a closed Navia instead of
        // opening it, so a probe that loses that race never reopens Navia behind the login
        // screen. disconnect() cancels the probe, and a probe timeout only redials the connection
        // it probed.
        webSocketLivenessMonitor.get().start()

        diagStore.get().start()

        // Scheduled sends: follows the session and does nothing before the PIN has opened it
        scheduledSendCoordinator.get().start()

        // Note reminders: follows the session the same way
        reminderCoordinator.get().start()

        // The history a linked device is still without: follows the session the same way
        owedHistory.get().start()

        // The plaintext a crash, a kill or a dead battery left in tmp/ (a voice note being
        // recorded) goes at every start, before any PIN (docs/protocols/attachments.md, "On the device"). No row, no key.
        val files = attachmentFiles.get()
        applicationScope.launch {
            emptyAttachmentTmp(files)
        }

        val security = securityManager.get()
        applicationScope.launch {
            initializeSecurity(security)
        }

        // Validate certificate pinning configuration in debug builds
        if (BuildConfig.DEBUG) {
            validateCertificatePinning()
        }
    }

    /**
     * Coil's process-wide [ImageLoader], which has no network.
     *
     * Coil's network module is not a dependency and its service-loaded components are off, so a
     * remote URL has no fetcher and fails: a remote image through Coil would
     * travel from the phone's own IP, and for a whistle a logo request names the organisation the
     * device is looking at. An organisation's logo is fetched by `OrgLogoFetcher` over Tor, a link
     * preview picture by its own fetcher, an attachment by its decrypting one; none of them uses
     * Coil's HTTP stack. Local files and those three models still load.
     *
     * The loader has no disk cache: nothing it decodes, an avatar, an organisation logo or a link
     * preview thumbnail, is written to the cache directory in plaintext, where it would outlive the
     * app lock and name the people and organisations the user looked at. The memory cache stays.
     *
     * Attachment images (`docs/protocols/attachments.md`, "On the device") go through [attachmentImages]: their own fetcher,
     * which decrypts the item or reads its thumbnail, and their own decoder, which decodes in the
     * isolated process, with the disk cache off for every one of them. The memory cache is
     * theirs, which the app lock empties, avatars and logos included.
     *
     * Called lazily on first image load, long after Hilt has injected [attachmentImages].
     */
    override fun newImageLoader(context: PlatformContext): ImageLoader = ImageLoader.Builder(context)
        .serviceLoaderEnabled(false)
        .diskCache(null)
        .attachmentImages(attachmentImages)
        .build()

    /**
     * WorkManager's configuration, asked for when WorkManager first starts: the transfer worker's
     * factory, and JobScheduler ids that stay clear of the transfers' own fixed job ids. The transfer worker
     * it builds holds every dependency behind a `dagger.Lazy`, so a job the system starts in a
     * process with no session builds nothing that holds a key.
     */
    override val workManagerConfiguration: Configuration
        get() = Configuration.Builder()
            .setWorkerFactory(workerFactory.get())
            .setJobSchedulerJobIdRange(PlatformTransferScheduler.WORK_MANAGER_JOB_ID_MIN, PlatformTransferScheduler.WORK_MANAGER_JOB_ID_MAX)
            .build()

    private suspend fun emptyAttachmentTmp(files: AttachmentFileStore) {
        try {
            files.emptyTmpAtStart()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // The type only: a throwable passed to Logger skips its sanitiser
            Logger.w(TAG, "Attachment tmp not emptied at start: ${e.javaClass.simpleName}")
        }
    }

    private fun initializeSecurity(securityManager: SecurityManager) {
        try {
            securityManager.initialize()
            val result = securityManager.performSecurityChecks()

            if (!result.passed) {
                Logger.w(TAG, "Security checks failed on app startup")
                Logger.w(TAG, "Root detected: ${result.rootDetection?.isRooted}")
                Logger.w(TAG, "Integrity compromised: ${result.integrityCheck?.isCompromised}")
            }
        } catch (e: Exception) {
            Logger.e(TAG, "Failed to initialize security", e)
        }
    }

    private fun validateCertificatePinning() {
        try {
            val validator = CertificatePinningValidator()
            val result = validator.validatePinConfiguration()

            if (!result.isValid) {
                Logger.e(TAG, "Certificate pinning validation failed!")
                result.domainResults.forEach { domainResult ->
                    if (!domainResult.isValid) {
                        Logger.e(TAG, "Domain ${domainResult.domain}:")
                        domainResult.errors.forEach { error ->
                            Logger.e(TAG, "  ERROR: $error")
                        }
                    }
                    domainResult.warnings.forEach { warning ->
                        Logger.w(TAG, "  WARNING: $warning")
                    }
                }
            } else {
                Logger.d(TAG, "Certificate pinning validation passed")
            }
        } catch (e: Exception) {
            Logger.e(TAG, "Failed to validate certificate pinning", e)
        }
    }

    /** The preferences resolved once, for the saved language and the saved palette alike. */
    private val startPreferences: UserPreferences by lazy(LazyThreadSafetyMode.NONE) { userPreferences.get() }

    /**
     * Hands the saved palette to what is built outside Compose: the resources an activity starts
     * from ([NightMode], read once, so the splash and the window are in the user's palette from
     * the first frame) and the accent of the notifications ([NotificationAccent], kept current).
     */
    private fun initializeTheme() {
        try {
            val preferences = startPreferences
            NightMode.apply(preferences.getThemeMode())
            NotificationAccent.set(preferences.getThemeMode())
            applicationScope.launch {
                preferences.themeMode.collect(NotificationAccent::set)
            }
        } catch (e: Exception) {
            Logger.e(TAG, "Failed to initialize theme", e)
        }
    }

    private fun initializeLocale() {
        try {
            val savedLanguageCode = startPreferences.getLanguageCode()
            val locales = localeManager.get()
            locales.moveSerbianToLatin()
            if (savedLanguageCode != null) {
                locales.setAppLocale(savedLanguageCode)
                Logger.d(TAG, "Initialized app locale to: $savedLanguageCode")
            }
        } catch (e: Exception) {
            Logger.e(TAG, "Failed to initialize locale", e)
        }
    }
}
