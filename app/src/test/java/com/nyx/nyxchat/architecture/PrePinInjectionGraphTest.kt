package com.nyx.nyxchat.architecture

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Ratchet for `docs/protocols/push.md`, "What a woken app does" on the injection graph: nothing built before the
 * PIN builds the encrypted database, whose construction derives its passphrase.
 *
 * The pre-PIN roots are what a process start, the login screen, onboarding and a push build:
 * - the Application's `@Inject` fields, read from `NyxApplicationBase.kt`, all resolved in `onCreate`;
 * - `MainActivity`'s `@Inject` fields, read from `MainActivity.kt`;
 * - `NyxMessagingService`'s `@Inject` fields (play flavour), read from `data/push/NyxMessagingService.kt`, which
 *   FCM starts in a process nobody unlocked, and `NyxUnifiedPushService`'s, read from
 *   `data/push/NyxUnifiedPushService.kt`, which the UnifiedPush connector starts the same way;
 * - every `@EntryPoint` accessor, which `MainNavigation` resolves on each start destination;
 * - the ViewModels of the screens before the PIN ([PRE_PIN_VIEW_MODELS]).
 * Later entry points (a call screen) add themselves to these lists.
 *
 * The two push services are held to more than the database (`docs/protocols/push.md`, "What a woken app does"): what they
 * builds reaches no Navia, no SQLCipher, no DAO, no key derivation, no socket and no push
 * registrar, only the push state, the device push keys and the notifier.
 *
 * [InjectionGraph] reads the graph as text, with `dagger.Lazy` and `Provider` as cut edges, and
 * fails closed on a dependency with no binding. Its limits are in its own comment; the runtime
 * KeyGate and `KeyFreeProcessStartTest` cover what it cannot see.
 */
class PrePinInjectionGraphTest {

    @Test
    fun `no pre-PIN root builds the database through eager injection`() {
        val graph = InjectionGraph.of(mainSources)

        val paths = preePinRoots().mapNotNull { root -> graph.pathTo(root, setOf(APP_DATABASE)) }

        assertEquals(
            "built before the PIN, deriving the database key:\n" + paths.joinToString("\n") { it.joinToString(" -> ") { type -> type.substringAfterLast('.') } },
            emptyList<List<String>>(),
            paths,
        )
    }

    @Test
    fun `the billing classes and the gate reach no database through eager injection`() {
        val graph = InjectionGraph.of(mainSources)
        val roots = listOf(if (LayerSources.flavor == "play") "data.pay.play.PlayBilling" else "data.pay.NoStore", "data.pay.EngineIssueNow", "data.pay.PayFacts", "domain.pay.ObserveSubscriptionUseCase", "domain.pay.SubscriptionGate", "domain.pay.PaywallRequests").map { "$PACKAGE.$it" }

        val paths = roots.mapNotNull { root -> graph.pathTo(root, setOf(APP_DATABASE)) }

        assertEquals("the subscription classes reach the database before the PIN:\n" + paths.joinToString("\n"), emptyList<List<String>>(), paths)
    }

    @Test
    fun `the push service reaches no Navia, database, DAO, key derivation, socket or registrar`() {
        val graph = InjectionGraph.of(mainSources)
        val forbidden = pushServiceForbidden(graph)

        val paths = pushServiceRoots().mapNotNull { root -> graph.pathTo(root, forbidden) }

        assertEquals(
            "the push service reaches a key, the database or the socket:\n" + paths.joinToString("\n") { it.joinToString(" -> ") { type -> type.substringAfterLast('.') } },
            emptyList<List<String>>(),
            paths,
        )
    }

    @Test
    fun `the push service reaches its device push keys and the notifier, and the registrar reaches the socket, so the walk follows real edges`() {
        val graph = InjectionGraph.of(mainSources)
        val forbidden = pushServiceForbidden(graph)

        assertEquals(listOf("$PACKAGE.data.push.PushWakeHandler"), pushServiceRoots())
        assertNotNull(graph.pathTo("$PACKAGE.data.push.PushWakeHandler", setOf("$PACKAGE.data.push.AndroidPushKeystore")))
        assertNotNull(graph.pathTo("$PACKAGE.data.push.PushWakeHandler", setOf("$PACKAGE.ui.notification.SystemIncomingNotifier")))
        assertNotNull("the registrar no longer reaches the socket: the forbidden set is vacuous", graph.pathTo("$PACKAGE.data.push.PushRegistrar", forbidden))
        assertTrue("found only ${forbidden.size} forbidden types", forbidden.size >= MIN_PUSH_FORBIDDEN)
        assertTrue("no DAO among the forbidden types", forbidden.any { ".data.local.database.dao." in it })
    }

    @Test
    fun `each push service injects the wake handler and nothing else`() {
        val expected = listOf("$PACKAGE.data.push.PushWakeHandler")

        listOfNotNull(PUSH_SERVICE, UNIFIED_PUSH_SERVICE).forEach { path ->
            assertEquals("$path injects", expected, InjectionGraph.injectedFields(mainSources.getValue(path), mainSources))
        }
    }

    @Test
    fun `the wake log pass, the stay-connected service and the boot receiver reach no Navia, database, DAO, key derivation, socket or registrar`() {
        val graph = InjectionGraph.of(mainSources)
        val forbidden = wakeForbidden(graph)

        val paths = wakeRoots().mapNotNull { root -> graph.pathTo(root, forbidden) }

        assertEquals(
            "the wake log path reaches a key, the database or the socket:\n" + paths.joinToString("\n") { it.joinToString(" -> ") { type -> type.substringAfterLast('.') } },
            emptyList<List<String>>(),
            paths,
        )
    }

    @Test
    fun `what an answered ring starts before the PIN reaches Tor and no Navia, database, DAO, key derivation, socket or registrar`() {
        val graph = InjectionGraph.of(mainSources)
        val warmup = "$PACKAGE.data.tor.RingTorWarmup"

        assertNull(graph.pathTo(warmup, wakeForbidden(graph)))
        assertNotNull(graph.pathTo(warmup, setOf("$PACKAGE.data.tor.TorController")))
    }

    @Test
    fun `what a declined ring posts before the PIN reaches no Navia, database, DAO, key derivation, socket or registrar`() {
        val graph = InjectionGraph.of(mainSources)
        val dismiss = "$PACKAGE.data.call.RingDismissClient"

        assertNull(graph.pathTo(dismiss, wakeForbidden(graph)))
        assertNotNull(graph.pathTo(dismiss, setOf("$PACKAGE.data.push.AndroidPushKeystore")))
    }

    @Test
    fun `the wake roots reach the Tor controller, the log client, the wake store and the notifier, so the walk follows real edges`() {
        val graph = InjectionGraph.of(mainSources)

        assertEquals(WAKE_PASS, wakeRoots().first())
        listOf("data.tor.TorController", "data.tor.TorHttp", "data.tor.TorBridgeStore", "data.wake.WakeLogClient", "data.wake.WakeTagStore", "data.push.AndroidPushKeystore", "ui.notification.SystemIncomingNotifier").forEach { type ->
            assertNotNull("the wake pass no longer reaches $type", graph.pathTo(WAKE_PASS, setOf("$PACKAGE.$type")))
        }
        assertNotNull("the bridge choice is no longer read from the preferences", graph.pathTo(WAKE_PASS, setOf("$PACKAGE.data.local.preferences.UserPreferences")))
        assertNotNull("the registrar no longer reaches the socket: the forbidden set is vacuous", graph.pathTo("$PACKAGE.data.push.PushRegistrar", wakeForbidden(graph)))
    }

    @Test
    fun `the stream service and the boot receiver inject only what they need`() {
        assertEquals(listOf("$PACKAGE.data.wake.WakeLogFollower", "$PACKAGE.ui.notification.AppLanguageStrings"), InjectionGraph.injectedFields(mainSources.getValue(WAKE_STREAM_SERVICE), mainSources))
        assertEquals(listOf("$PACKAGE.domain.tor.MaxAnonymityMode", "$PACKAGE.data.wake.WakeLogScheduler"), InjectionGraph.injectedFields(mainSources.getValue(WAKE_BOOT_RECEIVER), mainSources))
    }

    @Test
    fun `a transfer job the system starts with no session builds nothing that reaches the database`() {
        // The services' fields are all deferred
        val eager = TRANSFER_SERVICES.flatMap { path ->
            val fields = TRANSFER_INJECT_FIELD.findAll(LayerSources.blankComments(mainSources.getValue(path))).map { it.groupValues[1].trim() }.toList()
            assertTrue("$path injects nothing", fields.isNotEmpty())
            fields.filterNot { DEFERRED.matches(it) }.map { "$path: $it" }
        }
        assertEquals("built with a transfer job, before its session check:\n" + eager.joinToString("\n"), emptyList<String>(), eager)

        // WorkManager's worker factory, which the Application resolves for WorkManager, builds
        // nothing at once, and what the shared job body builds at once, its session check, reaches no
        // database, while the store it resolves after that check does
        val graph = InjectionGraph.of(mainSources)
        assertEquals(emptySet<String>(), graph.bindings.getValue("$PACKAGE.data.attachments.transfer.TransferWorkerFactory"))
        assertNull(graph.pathTo("$PACKAGE.data.attachments.transfer.TransferJob", setOf(APP_DATABASE)))
        assertNull(graph.pathTo("$PACKAGE.data.attachments.transfer.TransferNotifications", setOf(APP_DATABASE)))
        assertNotNull(graph.pathTo("$PACKAGE.data.attachments.transfer.TransferStore", setOf(APP_DATABASE)))
    }

    @Test
    fun `the deletes of fetched whistle blobs, and what wakes them, build the database only once a pass runs`() {
        // The fetch-status write and the PIN wake them; their store and the blob control wait for a
        // pass, which checks the session first (docs/protocols/attachments.md, "On the device")
        val graph = InjectionGraph.of(mainSources)
        assertNull(graph.pathTo("$PACKAGE.data.attachments.transfer.WhistleBlobDeletes", setOf(APP_DATABASE)))
        assertNull(graph.pathTo("$PACKAGE.data.attachments.transfer.WhistleBlobDeletes", setOf("$PACKAGE.data.attachments.transfer.TransferStore")))
        assertNotNull(graph.pathTo("$PACKAGE.data.repository.IncomingAttachmentRepositoryImpl", setOf(APP_DATABASE)))
    }

    @Test
    fun `the image loader's attachment components reach the store, the files and the decoder service only when a request runs`() {
        // The Application hands them to Coil's ImageLoader, which it builds on the first image the
        // app loads, before any PIN (docs/protocols/attachments.md, "On the device")
        val graph = InjectionGraph.of(mainSources)
        assertTrue("NyxChat no longer injects $ATTACHMENT_IMAGES", ATTACHMENT_IMAGES in preePinRoots())
        val deferred = graph.bindings.keys.filter { ".data.local.database.dao." in it }.toSet() +
            setOf(APP_DATABASE, "$PACKAGE.data.attachments.decode.IsolatedImageDecoder")

        val path = graph.pathTo(ATTACHMENT_IMAGES, deferred)

        assertNull("built with the ImageLoader: ${path?.joinToString(" -> ") { it.substringAfterLast('.') }}", path)
        // The store a request reads builds only the session check at once: its DAO and its file
        // store (which the app lock's observer builds anyway, its own DAO deferred) wait for a
        // request, and so does the isolated decoder behind the Coil decoder
        assertEquals(setOf("$PACKAGE.domain.auth.SessionUsableCheck"), graph.bindings.getValue("$PACKAGE.data.attachments.view.AttachmentViewStore"))
        assertEquals(emptySet<String>(), graph.bindings.getValue("$PACKAGE.data.attachments.view.IsolatedImageDecoderDecoder"))
        assertEquals(emptySet<String>(), graph.bindings.getValue("$PACKAGE.data.attachments.view.AnimatedImageDecoder"))
        // The walk follows real edges: the components build the fetcher's store, and a DAO reaches the database
        assertNotNull(graph.pathTo(ATTACHMENT_IMAGES, setOf("$PACKAGE.data.attachments.view.AttachmentViewStore")))
        assertNotNull(graph.pathTo("$PACKAGE.data.local.database.dao.AttachmentDao", setOf(APP_DATABASE)))
    }

    @Test
    fun `the export directory and the exporter build no database until an export runs`() {
        // The app lock's cleanup and the transfer layer build the directory; the exporter's DAOs,
        // like the view store's, wait for a request (docs/protocols/attachments.md, "On the device")
        val graph = InjectionGraph.of(mainSources)
        val deferred = graph.bindings.keys.filter { ".data.local.database.dao." in it }.toSet() + APP_DATABASE

        // The export provider, created at every process start, reads the directory through an entry point
        assertTrue("$PACKAGE.data.attachments.export.ExportDirectory" in InjectionGraph.entryPointTypes(mainSources))
        assertNull(graph.pathTo("$PACKAGE.data.attachments.export.ExportDirectory", deferred))
        assertNull(graph.pathTo("$PACKAGE.data.attachments.export.AttachmentExporter", deferred))
        assertNull(graph.pathTo("$PACKAGE.data.attachments.transfer.TransferLockCleanup", deferred))
        // The walk follows real edges: the exporter builds the store it reads through and the directory
        assertNotNull(graph.pathTo("$PACKAGE.data.attachments.export.AttachmentExporter", setOf("$PACKAGE.data.attachments.view.AttachmentViewStore")))
        assertNotNull(graph.pathTo("$PACKAGE.data.attachments.export.AttachmentExporter", setOf("$PACKAGE.data.attachments.export.ExportDirectory")))
    }

    @Test
    fun `the readers of the account row build the database only when a read runs, and the push service reaches none of them`() {
        val graph = InjectionGraph.of(mainSources)
        val accountDao = "$PACKAGE.data.local.database.dao.AccountDao"
        val readers = setOf("$PACKAGE.data.repository.UserRepositoryImpl", "$PACKAGE.data.repository.MediatorDidRepositoryImpl")

        readers.forEach { reader -> assertNull("$reader builds the database at once", graph.pathTo(reader, setOf(APP_DATABASE, accountDao))) }
        assertNull(graph.pathTo("$PACKAGE.data.push.PushWakeHandler", readers + accountDao))
        // The walk follows real edges: the DAO reaches the database, and a post-PIN screen reaches the readers
        assertNotNull(graph.pathTo(accountDao, setOf(APP_DATABASE)))
        assertNotNull(graph.pathTo("$PACKAGE.ui.chats.ChatsViewModel", readers))
    }

    @Test
    fun `a post-PIN screen still reaches the database, so the walk follows real edges`() {
        val graph = InjectionGraph.of(mainSources)

        val path = graph.pathTo("$PACKAGE.ui.chats.ChatsViewModel", setOf(APP_DATABASE))

        assertNotNull("ChatsViewModel no longer reaches AppDatabase: the scan reads no edges", path)
    }

    @Test
    fun `the scan reads the real tree and its roots`() {
        val graph = InjectionGraph.of(mainSources)
        val roots = preePinRoots()

        assertTrue("found only ${graph.bindings.size} bindings", graph.bindings.size >= MIN_BINDINGS)
        listOf(
            "$PACKAGE.ui.security.AppLockObserver",
            "$PACKAGE.data.websocket.WebSocketLivenessMonitor",
            "$PACKAGE.domain.websocket.WebSocketInitializer",
            "$PACKAGE.ui.modal.GlobalModalManager",
            "$PACKAGE.ui.notification.NotificationRouteHandler",
            "$PACKAGE.domain.notification.IncomingNotificationsClearer",
            "$PACKAGE.ui.login.LogInViewModel",
            "$PACKAGE.data.push.PushWakeHandler",
        ).forEach { expected -> assertTrue("$expected is not a pre-PIN root: $roots", expected in roots) }
        roots.forEach { root -> assertTrue("$root has no binding", root in graph.bindings || root in InjectionGraph.FRAMEWORK) }
    }

    // the parser

    @Test
    fun `a Lazy and a Provider cut the edge, an eager parameter follows it`() {
        val graph = InjectionGraph.of(
            fixture(
                """
                package f
                import dagger.Lazy
                import javax.inject.Inject
                import javax.inject.Provider
                class Db @Inject constructor()
                class ViaLazy @Inject constructor(private val db: Lazy<Db>)
                class ViaQualifiedLazy @Inject constructor(private val db: dagger.Lazy<Db>)
                class ViaProvider @Inject constructor(private val db: Provider<Db>)
                class Eager
                @Inject
                constructor(
                    @Named("x") private val db: Db,
                )
                """,
            ),
        )

        assertNull(graph.pathTo("f.ViaLazy", setOf("f.Db")))
        assertNull(graph.pathTo("f.ViaQualifiedLazy", setOf("f.Db")))
        assertNull(graph.pathTo("f.ViaProvider", setOf("f.Db")))
        assertEquals(listOf("f.Eager", "f.Db"), graph.pathTo("f.Eager", setOf("f.Db")))
    }

    @Test
    fun `Binds and Provides are followed`() {
        val graph = InjectionGraph.of(
            fixture(
                """
                package f
                import android.content.Context
                import javax.inject.Inject
                class Db @Inject constructor()
                interface Store
                class StoreImpl @Inject constructor(private val db: Db) : Store
                abstract class Bindings {
                    @Binds
                    @Singleton
                    abstract fun bindStore(impl: StoreImpl): Store
                }
                object Provisions {
                    @Provides
                    fun provideReader(@ApplicationContext context: Context, store: Store): Reader = Reader(store)
                }
                class Reader(store: Store)
                """,
            ),
        )

        assertEquals(listOf("f.Reader", "f.Store", "f.StoreImpl", "f.Db"), graph.pathTo("f.Reader", setOf("f.Db")))
    }

    @Test
    fun `a secondary Inject constructor of the seam pattern is read for its own class`() {
        val graph = InjectionGraph.of(
            fixture(
                """
                package f
                import javax.inject.Inject
                class Db @Inject constructor()
                class Earlier(val x: Int)
                class Seam internal constructor(
                    private val db: Db,
                    private val clock: () -> Long,
                ) {
                    class Nested { val y = 1 }

                    @Inject
                    constructor(db: Db) : this(db = db, clock = { 0L })
                }
                """,
            ),
        )

        assertEquals(listOf("f.Seam", "f.Db"), graph.pathTo("f.Seam", setOf("f.Db")))
    }

    @Test
    fun `a dependency with no binding fails the walk instead of ending it`() {
        val graph = InjectionGraph.of(
            fixture(
                """
                package f
                import javax.inject.Inject
                import g.Unbound
                class Root @Inject constructor(private val unbound: Unbound)
                """,
            ),
        )

        val failure = assertThrows(InjectionGraph.UnknownBindingException::class.java) { graph.pathTo("f.Root", setOf("f.Db")) }
        assertTrue(failure.message!!, "g.Unbound" in failure.message!!)
    }

    @Test
    fun `fields and entry points are read as roots, with a Lazy field resolved`() {
        val sources = fixture(
            """
            package f
            import javax.inject.Inject
            class App {
                @Inject
                lateinit var eager: Store

                @Inject
                lateinit var deferred: dagger.Lazy<Reader>
            }
            @EntryPoint
            @InstallIn(SingletonComponent::class)
            interface ReaderProvider {
                fun reader(): Reader
            }
            class Store
            class Reader
            """,
        )
        val app = sources.values.single()

        assertEquals(listOf("f.Store", "f.Reader"), InjectionGraph.injectedFields(app, sources))
        assertEquals(listOf("f.Reader"), InjectionGraph.entryPointTypes(sources))
    }

    @Test
    fun `comments name no binding`() {
        val graph = InjectionGraph.of(
            fixture(
                """
                package f
                import javax.inject.Inject
                class Db @Inject constructor()
                // class Commented @Inject constructor(private val db: Db)
                /** @Provides fun provideDb(db: Db): Store */
                class Clean @Inject constructor()
                """,
            ),
        )

        assertEquals(setOf("f.Db", "f.Clean"), graph.bindings.keys)
    }

    private fun preePinRoots(): List<String> {
        val nyxChat = mainSources.getValue("NyxApplicationBase.kt")
        val mainActivity = mainSources.getValue("ui/MainActivity.kt")
        return (
            InjectionGraph.injectedFields(nyxChat, mainSources) +
                InjectionGraph.injectedFields(mainActivity, mainSources) +
                pushServiceRoots() +
                wakeRoots() +
                InjectionGraph.entryPointTypes(mainSources) +
                PRE_PIN_VIEW_MODELS
            ).distinct()
    }

    /** What `NyxMessagingService` and `NyxUnifiedPushService` inject. */
    private fun pushServiceRoots(): List<String> = listOfNotNull(PUSH_SERVICE, UNIFIED_PUSH_SERVICE)
        .flatMap { InjectionGraph.injectedFields(mainSources.getValue(it), mainSources) }
        .distinct()

    /** What the wake log needs before a PIN: its pass (the worker's one dependency), the stream service's fields and the boot receiver's. */
    private fun wakeRoots(): List<String> = (
        listOf(WAKE_PASS) +
            InjectionGraph.injectedFields(mainSources.getValue(WAKE_STREAM_SERVICE), mainSources) +
            InjectionGraph.injectedFields(mainSources.getValue(WAKE_BOOT_RECEIVER), mainSources)
        ).distinct()

    /** The push service's forbidden set, less the device-state preferences the saved bridge choice is read from. */
    private fun wakeForbidden(graph: InjectionGraph): Set<String> = pushServiceForbidden(graph).filterNot { it in WAKE_PREFERENCES }.toSet()

    /**
     * What the push service must not build: every bound type of the database, the preferences,
     * Navia, the key derivation and the socket packages, and the registrar with its token calls.
     */
    private fun pushServiceForbidden(graph: InjectionGraph): Set<String> = graph.bindings.keys.filter { type ->
        PUSH_FORBIDDEN_PACKAGES.any { type.startsWith(it) }
    }.toSet() + PUSH_FORBIDDEN_TYPES

    private fun fixture(source: String): Map<String, String> = mapOf("f/Fixture.kt" to source.trimIndent())

    private companion object {
        const val PACKAGE = "com.nyx.nyxchat"
        const val APP_DATABASE = "$PACKAGE.data.local.database.AppDatabase"

        /** What the Application hands Coil's ImageLoader for attachment images. */
        const val ATTACHMENT_IMAGES = "$PACKAGE.data.attachments.view.AttachmentImageComponents"

        /** 236 bindings at the time of writing; far enough below for deletions, close enough to catch a wrong root. */
        const val MIN_BINDINGS = 150

        /** The FCM service, which only the play flavour has. */
        val PUSH_SERVICE: String? = "data/push/NyxMessagingService.kt".takeIf { LayerSources.flavor == "play" }

        const val UNIFIED_PUSH_SERVICE = "data/push/NyxUnifiedPushService.kt"

        const val WAKE_PASS = "$PACKAGE.data.wake.WakeLogPass"
        const val WAKE_STREAM_SERVICE = "data/wake/WakeStreamService.kt"
        const val WAKE_BOOT_RECEIVER = "data/wake/WakeBootReceiver.kt"

        /** The packages of the keys the push service must not reach, of the database, and of the socket. */
        val PUSH_FORBIDDEN_PACKAGES = listOf(
            "$PACKAGE.data.local.",
            "$PACKAGE.data.navia.",
            "$PACKAGE.data.crypto.",
            "$PACKAGE.data.websocket.",
        )

        /** The device-state preferences the wake path reads, and no other class of the preferences package. */
        val WAKE_PREFERENCES = setOf(
            "$PACKAGE.data.local.preferences.UserPreferences",
            "$PACKAGE.data.local.preferences.UserAutoDownloadPreferences",
            "$PACKAGE.data.local.preferences.AutoDownloadPreferences",
        )

        /** The registrar, its token calls and the repositories that reach Navia, beside the packages. */
        val PUSH_FORBIDDEN_TYPES = setOf(
            APP_DATABASE,
            "$PACKAGE.data.security.AndroidBiometricKeyWrap",
            "$PACKAGE.data.security.BiometricKeyWrap",
            "$PACKAGE.data.push.PushRegistrar",
            "$PACKAGE.data.push.FcmPushTransport",
            "$PACKAGE.data.push.UnifiedPushTransport",
            "$PACKAGE.data.push.PushTokens",
            "$PACKAGE.data.push.PushTokenClient",
            "$PACKAGE.data.push.MediatorPushControl",
            "$PACKAGE.data.repository.NaviaRepositoryImpl",
            "$PACKAGE.data.repository.WebSocketRepositoryImpl",
        )

        /** Forty-odd at the time of writing; enough to catch a scan that reads no package. */
        const val MIN_PUSH_FORBIDDEN = 20

        /** The ViewModels of the start destinations, onboarding and the login screen. */
        val PRE_PIN_VIEW_MODELS = listOf(
            "$PACKAGE.ui.NavigationViewModel",
            "$PACKAGE.ui.AppViewModel",
            "$PACKAGE.ui.AppBannersViewModel",
            "$PACKAGE.ui.welcome.WelcomeViewModel",
            "$PACKAGE.ui.pinsetup.PinSetupViewModel",
            "$PACKAGE.ui.biometrics.BiometricsViewModel",
            "$PACKAGE.ui.aboutyou.AboutYouViewModel",
            "$PACKAGE.ui.login.LogInViewModel",
        )

        /** The services the system starts for an attachment transfer (`docs/protocols/attachments.md`, "On the device"), in any process. */
        val TRANSFER_SERVICES = listOf(
            "data/attachments/transfer/UserTransferJobService.kt",
            "data/attachments/transfer/PrepareService.kt",
        )

        val TRANSFER_INJECT_FIELD = Regex("""@Inject\s+(?:lateinit\s+)?var\s+\w+\s*:\s*([^\n=]+)""")
        val DEFERRED = Regex("""(?:dagger\.)?Lazy<.+>|(?:javax\.inject\.)?Provider<.+>""")

        /** Every main source, by its path under the package root. */
        val mainSources: Map<String, String> by lazy {
            LayerSources.sources("").associate { file -> LayerSources.relativePath(file) to file.readText() }
        }
    }
}
