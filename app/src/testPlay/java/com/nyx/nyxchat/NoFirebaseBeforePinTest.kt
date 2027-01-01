package com.nyx.nyxchat

import android.app.NotificationManager
import android.content.Context
import android.os.Build
import android.os.Bundle
import android.os.Looper
import com.google.firebase.FirebaseApp
import com.google.firebase.FirebaseOptions
import com.google.firebase.messaging.FirebaseMessaging
import com.nyx.nyxchat.architecture.LayerSources
import com.nyx.nyxchat.architecture.SourceReference
import com.nyx.nyxchat.data.push.BackgroundDeliveryAvailability
import com.nyx.nyxchat.data.push.BackgroundDeliverySwitchSignal
import com.nyx.nyxchat.data.push.DevicePushKeys
import com.nyx.nyxchat.data.push.JcaPushKeystore
import com.nyx.nyxchat.data.push.PlayServicesStatus
import com.nyx.nyxchat.data.push.PushControl
import com.nyx.nyxchat.data.push.PushRegistrar
import com.nyx.nyxchat.data.push.PushStateStore
import com.nyx.nyxchat.data.push.PushTokenClient
import com.nyx.nyxchat.data.push.PushTokens
import com.nyx.nyxchat.data.push.newPushRegistrar
import com.nyx.nyxchat.domain.attachment.repository.AttachmentTransferRepository
import com.nyx.nyxchat.domain.auth.AuthenticationStateManager
import com.nyx.nyxchat.domain.auth.DatabaseLock
import com.nyx.nyxchat.domain.auth.KeyGate
import com.nyx.nyxchat.domain.auth.NoEngagedCallHook
import com.nyx.nyxchat.domain.backup.BackupWorkHold
import com.nyx.nyxchat.domain.model.Result
import com.nyx.nyxchat.domain.notification.WakeNotifier
import com.nyx.nyxchat.domain.notification.model.NotificationKind
import com.nyx.nyxchat.domain.notification.usecase.ClearIncomingNotificationsUseCase
import com.nyx.nyxchat.domain.notification.usecase.RequestNotificationPermissionUseCase
import com.nyx.nyxchat.domain.push.usecase.RemovePushRegistrationUseCase
import com.nyx.nyxchat.domain.usecase.navia.NaviaInitializer
import com.nyx.nyxchat.domain.websocket.model.ControlResult
import com.nyx.nyxchat.domain.websocket.usecase.DisconnectWebSocketUseCase
import com.nyx.nyxchat.util.MainDispatcherRule
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.w3c.dom.Element
import java.io.File
import java.util.concurrent.ExecutorService
import java.util.concurrent.TimeUnit
import javax.inject.Provider
import javax.xml.parsers.DocumentBuilderFactory

/**
 * Before the PIN exists the app asks Firebase for no token, creates no Firebase Installation and
 * sends no request to FCM or to Firebase Installations. Three things make that true, and each is
 * pinned here:
 *
 * 1. The app's own code calls Firebase in one class only, `data/push/FirebasePushTokenClient`.
 *    `data/push/NyxMessagingService` is the one other file that names Firebase: FCM starts it, and
 *    it names FCM's service and message types and calls nothing of Firebase.
 * 2. Only the push registrar reaches that class. The token path (the token client, its one caller
 *    `PushTokens`, the registrar and the use cases over it) is named in the files of
 *    [PUSH_TOKEN_PATH_FILES] and nowhere else, so a new caller has to join that list on purpose,
 *    with a test of its own that it runs only after a PIN. Outside the push packages,
 *    [AuthenticationStateManager] runs the registration's removal at logout and asks for no token
 *    at a PIN, and `RetireDeviceUseCase` reaches the same removal only through that logout
 *    (`RetireDeviceUseCaseTest` pins that it runs the logout first and names no push type itself),
 *    so a phone erased after a transfer asks Firebase for nothing either; `WebSocketInitializer` runs the registrar on an authenticated connection only, and
 *    again when the user allows notifications while one is up (`WebSocketInitializerSessionTest`,
 *    `WebSocketInitializerPushRegistrationTest`); Settings, where the switch is, comes after the
 *    PIN. The registrar itself contacts Firebase only on a connection whose session lists `push/1`,
 *    where its first registration replaces the install's token, and at logout or when turned off
 *    only when a token or an installation may exist (`PushRegistrarTest`). So against a mediator
 *    without `push/1`, today's production, the app contacts no Firebase server even after the PIN.
 * 3. FCM fetches no token at process start. `FirebaseInitProvider` initialises Firebase in every
 *    process, FirebaseMessaging included (an eager component), but with the manifest's
 *    `firebase_messaging_auto_init_enabled` false, FCM's startup token sync and topic sync never
 *    run.
 *
 * Process start, before any PIN, does exactly this much more, because `FirebaseInitProvider` stays,
 * and the push design accepts that (`docs/protocols/push.md`). On API 29+ the
 * FirebaseMessaging constructor writes `proxy_notification_initialized` to the
 * `com.google.firebase.messaging` shared prefs, makes one local IPC to Google Play services
 * (`GmsRpc.setRetainProxiedNotifications`), and writes `proxy_retention` there once Play services
 * answers. FirebaseApp records the launch day in its heartbeat store, the DataStore file
 * `files/datastore/FirebaseHeartBeat<persistence key>.preferences_pb`, whose launch dates ride on
 * the first Firebase request after the PIN. None of these is a network request. With the
 * manifest's `firebase_messaging_notification_delegation_enabled` false, FCM does not make Play
 * services the app's notification delegate.
 *
 * Two tests below guard that nothing else appears before the PIN. The process-start test holds
 * FCM's prefs to the two proxy keys and FCM's token store to empty, and the data-directory test
 * holds the whole data directory to FCM's prefs and the heartbeat store, so a token, a restore
 * marker, a `PersistedInstallation*.json` or any other new file fails one of them. The Play
 * services IPC is out of this test's sight: Robolectric has no Play services, so FCM's `Rpc` fails
 * before any IPC.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = TestNyxChatApplication::class)
class NoFirebaseBeforePinTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val registrarTokens = RecordingTokenClient()

    /** The app's real push state, in its no-backup directory. */
    private val pushState by lazy { PushStateStore(JcaPushKeystore()) { RuntimeEnvironment.getApplication().noBackupFilesDir } }

    /** Whether the fake connection's session lists `push/1`. */
    private var mediatorListsPush = true
    private val disconnectWebSocketUseCase: DisconnectWebSocketUseCase = mock()
    private val requestNotificationPermission: RequestNotificationPermissionUseCase = mock()
    private val keyGate = KeyGate()
    private val manager = AuthenticationStateManager(
        naviaInitializer = mock<NaviaInitializer>(),
        disconnectWebSocketUseCase = Provider { disconnectWebSocketUseCase },
        removePushRegistration = Provider { RemovePushRegistrationUseCase(registrar()) },
        requestNotificationPermission = requestNotificationPermission,
        clearIncomingNotifications = mock<ClearIncomingNotificationsUseCase>(),
        engagedCallHook = NoEngagedCallHook(),
        appLockCleanups = Provider { emptySet() },
        attachmentTransfers = Provider { mock<AttachmentTransferRepository>() },
        keyGate = keyGate,
        databaseLock = mock<DatabaseLock>(),
        workHold = BackupWorkHold(),
        stayConnected = com.nyx.nyxchat.domain.wake.FakeStayConnectedRepository(),
        chooseInitialLevel = Provider { com.nyx.nyxchat.domain.tor.chosenLevel() },
        webSocketInitializer = { mock() },
    )

    @Before
    fun setUp() = runTest {
        whenever(disconnectWebSocketUseCase.invoke()).thenReturn(Result.Success(Unit))
        whenever(requestNotificationPermission.invoke(any())).thenReturn(RequestNotificationPermissionUseCase.Result.NotNeeded)
    }

    @After
    fun tearDown() {
        FirebaseApp.getApps(RuntimeEnvironment.getApplication()).forEach { it.delete() }
    }

    @Test
    fun `the app names Firebase in FirebasePushTokenClient and the push service only`() {
        val references = LayerSources.scanLayer("", FIREBASE)

        assertEquals(
            "Firebase referenced outside the token client and the push service:\n" + references.filter { it.path !in FIREBASE_FILES }.joinToString("\n"),
            FIREBASE_FILES,
            references.map { it.path }.toSet(),
        )
    }

    @Test
    fun `the push service names FCM's service and message types and nothing else of Firebase`() {
        val references = LayerSources.scanLayer("", FIREBASE_NAME).filter { it.path == PUSH_SERVICE }

        assertEquals(
            setOf("com.google.firebase.messaging.FirebaseMessagingService", "com.google.firebase.messaging.RemoteMessage"),
            references.map { it.name }.toSet(),
        )
        assertEquals("the push service reaches the token path", emptyList<SourceReference>(), LayerSources.scanLayer("", PUSH_TOKEN_PATH).filter { it.path == PUSH_SERVICE })
    }

    @Test
    fun `the UnifiedPush service, transport and connector gateway name no Firebase and no part of the token path`() {
        val unifiedPushFiles = setOf(
            "data/push/NyxUnifiedPushService.kt",
            "data/push/ConnectorUnifiedPushGateway.kt",
            "data/push/UnifiedPushGateway.kt",
            "data/push/UnifiedPushTransport.kt",
            "data/push/PushEndpointSignal.kt",
        )

        val names = (LayerSources.scanLayer("", FIREBASE) + LayerSources.scanLayer("", PUSH_TOKEN_PATH)).filter { it.path in unifiedPushFiles }

        assertEquals(
            "UnifiedPush reaches Firebase or the token path:\n" + names.joinToString("\n"),
            emptyList<SourceReference>(),
            names,
        )
    }

    @Test
    fun `only the files of the install's token reset name the push token path`() {
        val unexpected = LayerSources.scanLayer("", PUSH_TOKEN_PATH).filter { it.path !in PUSH_TOKEN_PATH_FILES }

        assertEquals(
            "push token path reached from outside the install's token reset:\n" + unexpected.joinToString("\n"),
            emptyList<SourceReference>(),
            unexpected,
        )
    }

    @Test
    fun `every file on the push token path allowlist still names it`() {
        val found = LayerSources.scanLayer("", PUSH_TOKEN_PATH).map { it.path }.toSet()
        val stale = PUSH_TOKEN_PATH_FILES.filter { it !in found }

        assertEquals("files that no longer name the push token path; delete them:\n" + stale.joinToString("\n"), emptyList<String>(), stale)
    }

    @Test
    fun `outside the push packages only the logout's removal, a connection's sync and the two Settings switches name the token path`() {
        val outside = LayerSources.scanLayer("", PUSH_TOKEN_PATH).filter { !it.path.startsWith("data/push/") && !it.path.startsWith("domain/push/") }

        assertEquals(
            "the token path named outside the push packages for more than these four; a PIN asks Firebase for nothing",
            PUSH_TOKEN_PATH_OUTSIDE_PUSH,
            outside.groupBy({ it.path }, { it.name }).mapValues { (_, names) -> names.toSet() },
        )
    }

    @Test
    fun `the push token path scan counts references and calls while look-alikes and comments do not`() {
        val source = """
            package com.nyx.nyxchat.ui.sample

            import com.nyx.nyxchat.domain.push.usecase.SyncPushRegistrationUseCase

            /** Calls [com.nyx.nyxchat.data.push.PushTokens.replaceToken]. */
            class Sample(private val tokens: PushTokens) {
                val warm = tokens::replaceToken // tokenClient.fetchToken()
                fun replaceTokens() = Unit
                val fetchTokenCount = 0
            }
        """.trimIndent()

        assertEquals(
            listOf(
                3 to "SyncPushRegistrationUseCase",
                6 to "PushTokens",
                7 to "replaceToken",
            ),
            LayerSources.scan(source, PUSH_TOKEN_PATH).map { it.line to it.name },
        )
    }

    @Test
    fun `a launch without a PIN never asks Firebase for a token`() = runTest {
        // When - a fresh install opens on onboarding, a returning one on the login screen, and the
        // app locks and logs out before any PIN
        manager.setSetupCompletedState(false)
        advanceUntilIdle()
        manager.setSetupCompletedState(true)
        advanceUntilIdle()
        manager.onLocked()
        advanceUntilIdle()
        manager.onLogout()
        advanceUntilIdle()

        // Then - the registration's removal at the logout did not reach Firebase
        assertEquals("a logout without a PIN contacted Firebase", emptyList<String>(), registrarTokens.calls)
    }

    @Test
    fun `a PIN asks Firebase for nothing while no connection lists push-1`() = runTest {
        // Given - background delivery on, as by default, and today's mediator, which lists no push/1
        assertTrue("background delivery starts off, so this proves nothing", pushState.read().on)
        mediatorListsPush = false
        val registrar = registrar()

        // When - the PIN at the end of setup, then the connection it opens; a later login, then its
        // connection
        keyGate.load(testKeys())
        manager.onSetupCompleted()
        advanceUntilIdle()
        registrar.syncOnConnection()
        manager.onLoginSuccess()
        advanceUntilIdle()
        registrar.syncOnConnection()

        // Then
        assertEquals("a PIN asked Firebase for a token with no push/1 to register it with", emptyList<String>(), registrarTokens.calls)
    }

    @Test
    fun `the first connection after a PIN that lists push-1 is what replaces the token, inside the session`() = runTest {
        // Given
        val gateAtTokenCalls = mutableListOf<Boolean>()
        registrarTokens.onCall = { gateAtTokenCalls += keyGate.isOpen }
        val registrar = registrar()

        // When
        manager.setSetupCompletedState(true)
        keyGate.load(testKeys())
        manager.onLoginSuccess()
        advanceUntilIdle()
        registrar.syncOnConnection()

        // Then - the control for the tests above: the same wiring reaches the token on such a
        // connection, replacing the install's token first, inside the session the PIN opened, and
        // the token calls asked the gate for nothing
        assertEquals(listOf("deleteToken", "fetchToken"), registrarTokens.calls)
        assertEquals(listOf(true, true), gateAtTokenCalls)
        KeyGate.Site.entries.forEach { site -> assertEquals("$site checked", 0, keyGate.checkCount(site)) }
        assertEquals(0, keyGate.refusalCount())
    }

    @Test
    @Config(sdk = [Build.VERSION_CODES.VANILLA_ICE_CREAM]) // FCM's proxy-notification set-up runs on API 29+ only
    fun `Firebase's process start under the app's manifest fetches no token and leaves Play services no notification delegate`() {
        // When - Firebase starts the way it starts in each of the app's processes
        val context = RuntimeEnvironment.getApplication()
        val messaging = startFirebaseUnderMergedManifest(context)

        // Then - the flag FCM checks before its startup token sync and topic sync is off
        assertFalse("FCM auto-init is on, so FCM would fetch a token at process start", messaging.isAutoInitEnabled)
        // Then - FCM's proxy-notification set-up ran (the control for the delegate check below)
        // and left Play services without the right to post notifications as the app
        val fcmPrefs = context.getSharedPreferences(FCM_PREFS, Context.MODE_PRIVATE).all
        assertEquals(
            "FCM's proxy-notification set-up did not run, so the delegate check proves nothing",
            true,
            fcmPrefs[PROXY_NOTIFICATION_INITIALIZED],
        )
        assertNull(
            "Google Play services may post notifications as the app",
            context.getSystemService(NotificationManager::class.java).notificationDelegate,
        )
        // Then - FCM's prefs hold the two proxy-notification keys accepted before the PIN and
        // nothing else, and its token store is empty: no token
        assertEquals(
            "FCM's prefs hold more than the proxy-notification keys accepted before the PIN, $FCM_PROXY_KEYS",
            emptySet<String>(),
            fcmPrefs.keys - FCM_PROXY_KEYS,
        )
        assertEquals(
            "FCM's token store is not empty before the PIN",
            emptyMap<String, Any?>(),
            context.getSharedPreferences(FCM_TOKEN_STORE, Context.MODE_PRIVATE).all,
        )
    }

    @Test
    @Config(sdk = [Build.VERSION_CODES.VANILLA_ICE_CREAM]) // FCM's proxy-notification set-up runs on API 29+ only
    fun `Firebase's process start under the app's manifest leaves FCM's prefs and the heartbeat store in the data directory and no other file`() {
        // When - Firebase starts the way it starts in each of the app's processes, and the data
        // directory settles: FCM's prefs reach the disk after their in-memory write, and FirebaseApp
        // writes its heartbeat on a background thread of its own
        val context = RuntimeEnvironment.getApplication()
        startFirebaseUnderMergedManifest(context)
        val fcmPrefsFile = "shared_prefs/$FCM_PREFS.xml"
        val heartbeatFile = "files/datastore/$HEARTBEAT_STORE${FirebaseApp.getInstance().persistenceKey}.preferences_pb"
        val written = settledDataDirectoryFiles(context, awaiting = setOf(fcmPrefsFile, heartbeatFile))

        // Then - the two files accepted before the PIN (FCM's prefs, with its proxy-notification
        // keys, and the heartbeat store), and no FCM token store, no FCM restore marker, no
        // Firebase Installation and no other file
        assertEquals(
            "before the PIN, Firebase's start may leave FCM's prefs and the heartbeat store and no other file",
            setOf(fcmPrefsFile, heartbeatFile),
            written,
        )
    }

    /**
     * The real push registrar on [pushState], as the logout's removal and a connection run it, with
     * a connection up whose session lists `push/1` while [mediatorListsPush] says so, and a token
     * client that records every call.
     */
    private fun registrar(): PushRegistrar {
        val context = RuntimeEnvironment.getApplication()
        val dispatcher = Dispatchers.Unconfined
        return newPushRegistrar(
            control = object : PushControl {
                override fun listsPush() = mediatorListsPush

                override fun listsUnifiedPush() = false

                override fun listsCall() = false

                override fun vapidKey(): String? = null

                override suspend fun send(type: String, members: JSONObject, id: String, unifiedPush: Boolean): ControlResult = ControlResult.Acked
            },
            store = pushState,
            keys = DevicePushKeys(JcaPushKeystore()),
            tokens = PushTokens(registrarTokens, pushState, dispatcher) { context.noBackupFilesDir },
            availability = BackgroundDeliveryAvailability(firebaseConfigured = true) { PlayServicesStatus.READY },
            wakeNotifier = object : WakeNotifier {
                override fun notifyWake(kinds: Set<NotificationKind>) = Unit

                override fun canShowMessageWakes() = true

                override fun canShowRing() = true
            },
            switchSignal = BackgroundDeliverySwitchSignal(),
            ioDispatcher = dispatcher,
            scope = CoroutineScope(dispatcher),
            today = { 0L },
        )
    }

    /** Records every call that would reach Firebase. */
    private class RecordingTokenClient : PushTokenClient {
        val calls = mutableListOf<String>()

        /** Run inside each call. */
        var onCall: () -> Unit = {}

        override suspend fun deleteToken() {
            calls += "deleteToken"
            onCall()
        }

        override suspend fun fetchToken(): String {
            calls += "fetchToken"
            onCall()
            return "token"
        }

        override suspend fun deleteInstallation() {
            calls += "deleteInstallation"
            onCall()
        }
    }

    /**
     * Starts FirebaseApp the way `FirebaseInitProvider` starts it, eager components (FirebaseMessaging
     * among them) included, under the application meta-data of the merged manifest the variant
     * ships, and waits until FCM's init thread has run what the FirebaseMessaging constructor queued
     * on it. Robolectric's manifest leaves out the app's own, so the meta-data is copied in first.
     */
    private fun startFirebaseUnderMergedManifest(context: Context): FirebaseMessaging {
        val applicationInfo = shadowOf(context.packageManager).getInternalMutablePackageInfo(context.packageName).applicationInfo!!
        applicationInfo.metaData = mergedManifestMetaData()
        assertNotNull("merged manifest has no $FCM_AUTO_INIT", applicationInfo.metaData.get(FCM_AUTO_INIT))
        assertNotNull("merged manifest has no $FCM_NOTIFICATION_DELEGATION", applicationInfo.metaData.get(FCM_NOTIFICATION_DELEGATION))

        FirebaseApp.initializeApp(context, TEST_OPTIONS)
        val messaging = FirebaseMessaging.getInstance()
        drainInitExecutor(messaging)
        shadowOf(Looper.getMainLooper()).idle()
        return messaging
    }

    /**
     * The files under the app's data directory, by path relative to it, once all of [awaiting] are
     * there and the listing has then held still for [SETTLE_MILLIS], so a file written a little
     * later is counted too. Gives up after ten seconds and returns what is there.
     */
    private fun settledDataDirectoryFiles(context: Context, awaiting: Set<String>): Set<String> {
        val dataDir = context.dataDir
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        var files = emptySet<String>()
        var unchangedSince = System.nanoTime()
        while (System.nanoTime() < deadline) {
            val now = dataDir.walkTopDown().filter { it.isFile }.map { it.relativeTo(dataDir).invariantSeparatorsPath }.toSet()
            val settled = System.nanoTime() - unchangedSince >= TimeUnit.MILLISECONDS.toNanos(SETTLE_MILLIS)
            if (now != files) {
                files = now
                unchangedSince = System.nanoTime()
            } else if (settled && files.containsAll(awaiting)) {
                return files
            }
            Thread.sleep(20)
        }
        return files
    }

    /**
     * Waits until FCM's init executor, a thread of its own ("Firebase-Messaging-Init") and not the
     * main looper, has run the tasks the FirebaseMessaging constructor queued. It runs one task at a
     * time in order, so a task queued now runs after those.
     */
    private fun drainInitExecutor(messaging: FirebaseMessaging) {
        val field = FirebaseMessaging::class.java.getDeclaredField("initExecutor").apply { isAccessible = true }
        (field.get(messaging) as ExecutorService).submit {}.get(10, TimeUnit.SECONDS)
    }

    /** The meta-data of `<application>` in the merged manifest, typed the way the platform parses it. */
    private fun mergedManifestMetaData(): Bundle {
        val path = checkNotNull(System.getProperty("nyx.mergedManifest")) {
            "nyx.mergedManifest is not set; run this test through Gradle (:app:test<Variant>UnitTest)"
        }
        val manifest = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }
            .newDocumentBuilder().parse(File(path)).documentElement
        val application = manifest.getElementsByTagName("application").item(0) as Element
        val bundle = Bundle()
        val children = application.childNodes
        for (i in 0 until children.length) {
            val node = children.item(i) as? Element ?: continue
            if (node.tagName != "meta-data") continue
            val name = node.getAttributeNS(ANDROID_NS, "name")
            when (val value = node.getAttributeNS(ANDROID_NS, "value")) {
                "true", "false" -> bundle.putBoolean(name, value.toBoolean())
                else -> bundle.putString(name, value)
            }
        }
        return bundle
    }

    private companion object {
        const val TOKEN_CLIENT = "data/push/FirebasePushTokenClient.kt"

        const val PUSH_SERVICE = "data/push/NyxMessagingService.kt"

        /** The token client calls Firebase; the push service is what FCM starts. */
        val FIREBASE_FILES = setOf(TOKEN_CLIENT, PUSH_SERVICE)

        const val FCM_AUTO_INIT = "firebase_messaging_auto_init_enabled"

        const val FCM_NOTIFICATION_DELEGATION = "firebase_messaging_notification_delegation_enabled"

        /** FCM's own prefs, where it records its proxy-notification set-up. */
        const val FCM_PREFS = "com.google.firebase.messaging"

        const val PROXY_NOTIFICATION_INITIALIZED = "proxy_notification_initialized"

        /**
         * The keys FCM writes to [FCM_PREFS] at process start on API 29+, whatever auto-init says,
         * and the only ones accepted there before the PIN (`docs/protocols/push.md`).
         */
        val FCM_PROXY_KEYS = setOf(PROXY_NOTIFICATION_INITIALIZED, "proxy_retention")

        /** FCM's token store. */
        const val FCM_TOKEN_STORE = "com.google.android.gms.appid"

        /** FirebaseApp's heartbeat store, a DataStore named this plus the app's persistence key. */
        const val HEARTBEAT_STORE = "FirebaseHeartBeat"

        /**
         * How long the data directory has to hold still before it is read. The heartbeat store
         * lands about 40 ms after FirebaseApp starts on a laptop; this leaves room for a slow CI host.
         */
        const val SETTLE_MILLIS = 500L

        const val ANDROID_NS = "http://schemas.android.com/apk/res/android"

        /** A `com.google.firebase` name, whole or as a package prefix. */
        val FIREBASE = Regex("""\bcom\.google\.firebase\b""")

        /** A qualified `com.google.firebase` name. */
        val FIREBASE_NAME = Regex("""\bcom\.google\.firebase(?:\.[A-Za-z_][A-Za-z0-9_]*)+""")

        /**
         * The token path: the token client and its one caller `PushTokens`, the push registrar with
         * its port and the use cases over it, and the token calls themselves, so a function
         * reference such as `::replaceToken` counts too.
         */
        val PUSH_TOKEN_PATH = Regex(
            """\b(?:FirebasePushTokenClient|PushTokenClient|PushTokens|""" +
                """PushRegistrar|PushRegistrationRepository|SyncPushRegistrationUseCase|RemovePushRegistrationUseCase|FcmPushTransport|""" +
                """replaceToken|tokenForRegistration|deleteToken|fetchToken|deleteInstallation)\b""",
        )

        /**
         * The files that may name [PUSH_TOKEN_PATH], each by its exact path, so a new wrapper
         * inside the push packages has to join the list as well.
         */
        val PUSH_TOKEN_PATH_FILES = setOf(
            "data/push/PushTokenClient.kt",
            "data/push/FirebasePushTokenClient.kt",
            "data/push/PushTokens.kt",
            "data/push/PushRegistrar.kt",
            "data/push/FcmPushTransport.kt",
            "data/push/di/PushModule.kt",
            "di/PlayModule.kt",
            "domain/push/repository/PushRegistrationRepository.kt",
            "domain/push/usecase/SyncPushRegistrationUseCase.kt",
            "domain/push/usecase/RemovePushRegistrationUseCase.kt",
            "domain/push/usecase/UnregisterPushOnMediatorUseCase.kt",
            "domain/auth/AuthenticationStateManager.kt",
            "domain/websocket/WebSocketInitializer.kt",
            "domain/tor/usecase/SetPrivacyLevelUseCase.kt",
            "domain/tor/usecase/ChooseInitialPrivacyLevelUseCase.kt",
            "domain/websocket/usecase/MainSocketDemand.kt",
            "data/gcall/GroupRingKeys.kt",
            "desktop/di/PortsModule.kt",
            "desktop/ports/NoPlatformServices.kt",
        )

        /**
         * What each file outside the push packages names of [PUSH_TOKEN_PATH]: the registration's
         * removal at logout, the registrar's sync on a connection, and the
         * privacy level change, which turns the push off at the Maximum level and picks its transport when it is left
         * (the first choice, on the step after the PIN, picks it the same way),
         * (a push wake is a clearnet path through Google), and the main socket's demand, which stays while an unregister is owed. The group
         * ring keys read whether this platform has push at all, which asks nobody. The desktop binds a registration that does nothing.
         * The play module binds the token client.
         * Nothing runs at a PIN, so a PIN alone asks Firebase for nothing.
         */
        val PUSH_TOKEN_PATH_OUTSIDE_PUSH = mapOf(
            "domain/auth/AuthenticationStateManager.kt" to setOf("RemovePushRegistrationUseCase"),
            "domain/websocket/WebSocketInitializer.kt" to setOf("SyncPushRegistrationUseCase"),
            "domain/tor/usecase/SetPrivacyLevelUseCase.kt" to setOf("PushRegistrationRepository"),
            "domain/tor/usecase/ChooseInitialPrivacyLevelUseCase.kt" to setOf("PushRegistrationRepository"),
            "domain/websocket/usecase/MainSocketDemand.kt" to setOf("PushRegistrationRepository"),
            "data/gcall/GroupRingKeys.kt" to setOf("PushRegistrationRepository"),
            "di/PlayModule.kt" to setOf("FirebasePushTokenClient", "PushTokenClient"),
            "desktop/di/PortsModule.kt" to setOf("PushRegistrationRepository"),
            "desktop/ports/NoPlatformServices.kt" to setOf("PushRegistrationRepository"),
        )

        /** Placeholder values in the shape Firebase checks; nothing here reaches a server. */
        val TEST_OPTIONS: FirebaseOptions = FirebaseOptions.Builder()
            .setApplicationId("1:000000000000:android:0000000000000000")
            .setApiKey("AIzaSy000000000000000000000000000000000")
            .setProjectId("nyx-test")
            .setGcmSenderId("000000000000")
            .build()
    }
}
