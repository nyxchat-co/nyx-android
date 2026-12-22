package com.nyx.nyxchat

import com.nyx.nyxchat.data.attachments.decode.IsolatedProcess
import com.nyx.nyxchat.domain.control.VerifyLinkCodec
import com.nyx.nyxchat.domain.invite.InviteLinkCodec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element

/**
 * Pins what the shipped manifest of the variant under test may and may not carry for Firebase, for
 * backups and for the isolated image decoder.
 *
 * - Firebase Analytics is not part of the app, so nothing it brought may come back through another
 *   dependency or a BoM: no AppMeasurement component, no Analytics component registrar, no
 *   advertising-ID, ad-services or install-referrer permission, no ad-services library.
 * - FCM's delivery metrics export stays at its default, off. The rest of FCM's manifest (auto-init,
 *   notification delegation, the push service) is the play flavour's, in [PlayMergedManifestTest].
 * - Backups and device transfer go through `data_extraction_rules.xml` and `backup_rules.xml`,
 *   which [BackupRulesTest] pins.
 * - The UnifiedPush connector's messages reach `NyxUnifiedPushService`, which is not exported and
 *   takes only the connector's `PUSH_EVENT` action; the connector's own exported components are the
 *   two a distributor needs, and the app queries only the three distributor actions.
 * - `IsolatedImageDecoderService` runs isolated, unexported and with no intent filter, in the
 *   process whose name `IsolatedProcess` recognises below API 28 (`docs/protocols/attachments.md`, "On the device").
 * - Audio the app plays (voice notes, video) cannot be captured by other apps
 *   (`android:allowAudioPlaybackCapture`, `docs/protocols/attachments.md`, "On the device").
 * - The export provider serves `export_paths.xml` at `${applicationId}.export`, unexported and by
 *   per-URI grants only, and no other provider grants URIs or is exported (`docs/protocols/attachments.md`, "On the device").
 *
 * It reads the merged manifest that the variant packages, which the build passes in as the
 * `nyx.mergedManifest` system property (`app/build.gradle.kts`). The manifest Robolectric loads for
 * unit tests is a separate merge that leaves out `src/main/AndroidManifest.xml`, so its
 * `tools:node="remove"` markers and its meta-data are not in it, and it would show neither the
 * removals nor the auto-init flag.
 */
class MergedManifestTest {

    private val manifest: Element by lazy { parseMergedManifest() }

    @Test
    fun `no AppMeasurement or ads component is merged in`() {
        val components = COMPONENT_TAGS.flatMap { tag -> manifest.elements(tag) }.map { it.androidName() }

        assertEquals(
            "AppMeasurement or ads components in the merged manifest",
            emptyList<String>(),
            components.filter { name -> FORBIDDEN_COMPONENT_PREFIXES.any { name.startsWith(it) } },
        )
    }

    @Test
    fun `no advertising-ID, ad-services, install-referrer or location permission is merged in`() {
        val permissions = PERMISSION_TAGS.flatMap { tag -> manifest.elements(tag) }.map { it.androidName() }

        assertEquals(
            "advertising-ID, ad-services, install-referrer or location permissions in the merged manifest",
            emptyList<String>(),
            permissions.filter(::isForbiddenPermission),
        )
    }

    @Test
    fun `no ad-services library is merged in`() {
        val libraries = manifest.elements("uses-library").map { it.androidName() }

        assertEquals(
            "ad-services libraries in the merged manifest",
            emptyList<String>(),
            libraries.filter { it.contains("adservices") },
        )
    }

    @Test
    fun `Firebase Analytics registers no component`() {
        val metaData = manifest.elements("meta-data").map { it.androidName() }

        assertEquals(
            "Analytics or AppMeasurement meta-data in the merged manifest",
            emptyList<String>(),
            metaData.filter { name -> FORBIDDEN_META_DATA.any { name.contains(it) } },
        )
    }

    @Test
    fun `no component comes from ML Kit`() {
        val components = COMPONENT_TAGS.flatMap { tag -> manifest.elements(tag) }.map { it.androidName() }

        assertEquals(emptyList<String>(), components.filter { it.startsWith("com.google.mlkit") })
    }

    @Test
    fun `FCM delivery metrics export stays at its default, off`() {
        val export = manifest.elements("meta-data").filter { it.androidName() == FCM_DELIVERY_METRICS_EXPORT }

        assertEquals(
            "$FCM_DELIVERY_METRICS_EXPORT turned on",
            emptyList<String>(),
            export.map { it.androidAttribute("value") }.filter { it != "false" },
        )
    }

    @Test
    fun `backups and device transfer go through the exclusion rules`() {
        val application = application()

        assertEquals("false", application.androidAttribute("allowBackup"))
        assertEquals("@xml/data_extraction_rules", application.androidAttribute("dataExtractionRules"))
        assertEquals("@xml/backup_rules", application.androidAttribute("fullBackupContent"))
    }

    @Test
    fun `no other app can capture the audio the app plays`() {
        assertEquals("false", application().androidAttribute("allowAudioPlaybackCapture"))
    }

    @Test
    fun `Firebase Analytics, AppMeasurement and the advertising-ID client are off the classpath`() {
        FORBIDDEN_CLASSES.forEach { name ->
            assertThrows("$name is on the classpath", ClassNotFoundException::class.java) {
                Class.forName(name, false, javaClass.classLoader)
            }
        }
    }

    @Test
    fun `the forbidden-permission rule catches each permission Firebase Analytics merged in`() {
        val analyticsPermissions = listOf(
            "com.google.android.gms.permission.AD_ID",
            "android.permission.ACCESS_ADSERVICES_AD_ID",
            "android.permission.ACCESS_ADSERVICES_ATTRIBUTION",
            "android.permission.ACCESS_ADSERVICES_TOPICS",
            "com.google.android.finsky.permission.BIND_GET_INSTALL_REFERRER_SERVICE",
            "android.permission.ACCESS_COARSE_LOCATION",
            "android.permission.ACCESS_FINE_LOCATION",
            "android.permission.ACCESS_BACKGROUND_LOCATION",
        )
        val kept = listOf(
            "android.permission.INTERNET",
            "android.permission.POST_NOTIFICATIONS",
            "android.permission.WAKE_LOCK",
            "com.google.android.c2dm.permission.RECEIVE",
        )

        assertEquals(analyticsPermissions, analyticsPermissions.filter(::isForbiddenPermission))
        assertEquals(emptyList<String>(), kept.filter(::isForbiddenPermission))
    }

    @Test
    fun `the connector's events reach the app's own UnifiedPush service, which is not exported`() {
        val handlers = application().children("service").filter { service ->
            service.children("intent-filter").any { filter -> filter.children("action").any { it.androidName() == UNIFIED_PUSH_EVENT } }
        }

        assertEquals("handlers of $UNIFIED_PUSH_EVENT", listOf(UNIFIED_PUSH_SERVICE), handlers.map { it.androidName() })
        val service = handlers.single()
        assertEquals("false", service.androidAttribute("exported"))
        assertEquals(
            "the service takes the connector's one action and no other",
            listOf(listOf(UNIFIED_PUSH_EVENT)),
            service.children("intent-filter").map { filter -> filter.children("action").map { it.androidName() } },
        )
    }

    @Test
    fun `the connector exports only the two components a distributor reaches`() {
        val exported = (application().children("service") + application().children("receiver") + application().children("activity"))
            .filter { it.androidName().startsWith("org.unifiedpush.") && it.androidAttribute("exported") == "true" }
            .map { it.androidName() }

        assertEquals(CONNECTOR_EXPORTED, exported.sorted())
    }

    @Test
    fun `the app queries the three distributor actions and no other app`() {
        val queries = manifest.children("queries").flatMap { it.children("intent") }.flatMap { intent -> intent.children("action") }.map { it.androidName() }
        val packages = manifest.children("queries").flatMap { it.children("package") }.map { it.androidName() }

        assertEquals(DISTRIBUTOR_ACTIONS, queries.filter { it.startsWith("org.unifiedpush.") }.sorted())
        assertEquals("packages the app can see", emptyList<String>(), packages)
    }

    @Test
    fun `no component is direct-boot aware, so nothing of ours runs or reads storage before the first unlock`() {
        val components = listOf("activity", "activity-alias", "service", "receiver", "provider").flatMap { application().children(it) }
        // Library components that opt in (Room, Firebase) hold no secret; ours must not
        val aware = components.filter { it.androidName().startsWith("com.nyx.") && it.androidAttribute("directBootAware") == "true" }.map { it.androidName() }

        assertEquals(emptyList<String>(), aware)
        assertNotEquals("true", application().androidAttribute("defaultToDeviceProtectedStorage"))
    }

    @Test
    fun `the app lock alarm's receiver is not exported and takes no intent filter`() {
        val receivers = application().children("receiver").filter { it.androidName() == APP_LOCK_ALARM_RECEIVER }

        assertEquals("one $APP_LOCK_ALARM_RECEIVER", 1, receivers.size)
        assertEquals("false", receivers.single().androidAttribute("exported"))
        assertEquals(emptyList<Element>(), receivers.single().children("intent-filter"))
    }

    @Test
    fun `the scheduled send's receiver is not exported and takes no intent filter`() {
        val receivers = application().children("receiver").filter { it.androidName() == SCHEDULED_SEND_RECEIVER }

        assertEquals("one $SCHEDULED_SEND_RECEIVER", 1, receivers.size)
        assertEquals("false", receivers.single().androidAttribute("exported"))
        assertEquals(emptyList<Element>(), receivers.single().children("intent-filter"))
    }

    @Test
    fun `the reminder receiver is not exported and listens only to the system events that clear alarms`() {
        val receiver = application().children("receiver").single { it.androidName() == REMINDER_RECEIVER }

        assertEquals("false", receiver.androidAttribute("exported"))
        assertEquals(
            setOf(
                "android.intent.action.BOOT_COMPLETED",
                "android.intent.action.MY_PACKAGE_REPLACED",
                "android.intent.action.TIME_SET",
                "android.intent.action.TIMEZONE_CHANGED",
                "android.app.action.SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED",
            ),
            receiver.children("intent-filter").flatMap { it.children("action") }.map { it.androidName() }.toSet(),
        )
    }

    @Test
    fun `nothing of ours but the presence check and the reminders start at boot because a restart leaves the app locked and the next unlock arms the scheduled sends again`() {
        // A BOOT_COMPLETED receiver of ours could send nothing and read nothing without a PIN.
        // The presence check and the reminders are the exceptions: their alarms do not survive a reboot, and neither needs a PIN
        // WorkManager's own boot receiver is its library's, for the jobs it keeps itself
        val bootListeners = application().children("receiver").filter { it.androidName().startsWith("com.nyx.") && it.androidName() !in BOOT_RECEIVERS }.filter { receiver ->
            receiver.children("intent-filter").any { filter -> filter.children("action").any { it.androidName().contains("BOOT_COMPLETED") } }
        }

        assertEquals(emptyList<Element>(), bootListeners)
    }

    @Test
    fun `the scheduled send asks for the exact alarm and not for the alarm-clock permission`() {
        val permissions = PERMISSION_TAGS.flatMap { manifest.elements(it) }.map { it.androidName() }

        assertTrue(permissions.contains("android.permission.SCHEDULE_EXACT_ALARM"))
        assertTrue("a messenger is not an alarm clock", !permissions.contains("android.permission.USE_EXACT_ALARM"))
    }

    @Test
    fun `LiveKit's screen capture is not merged in`() {
        val permissions = PERMISSION_TAGS.flatMap { manifest.elements(it) }.map { it.androidName() }

        assertTrue("android.permission.FOREGROUND_SERVICE_MEDIA_PROJECTION" !in permissions)
        assertEquals(emptyList<String>(), application().children("service").map { it.androidName() }.filter { "screencapture" in it })
    }

    @Test
    fun `the image decoder runs in an isolated process of its own, and only the app can bind it`() {
        val decoders = application().children("service").filter { it.androidName() == DECODER_SERVICE }

        assertEquals("one $DECODER_SERVICE", 1, decoders.size)
        val decoder = decoders.single()
        assertEquals("true", decoder.androidAttribute("isolatedProcess"))
        assertEquals("false", decoder.androidAttribute("exported"))
        assertEquals(IsolatedProcess.DECODER_PROCESS_SUFFIX, decoder.androidAttribute("process"))
        assertEquals("an intent filter on the isolated decoder", emptyList<Element>(), decoder.children("intent-filter"))
    }

    @Test
    fun `the attachment transfer services are declared with their foreground types and none is exported`() {
        val services = application().children("service").associateBy { it.androidName() }

        val uploadJob = services.getValue(UPLOAD_JOB_SERVICE)
        assertEquals("false", uploadJob.androidAttribute("exported"))
        assertEquals("android.permission.BIND_JOB_SERVICE", uploadJob.androidAttribute("permission"))

        val prepare = services.getValue(PREPARE_SERVICE)
        assertEquals("false", prepare.androidAttribute("exported"))
        assertEquals(setOf("mediaProcessing", "dataSync"), prepare.androidAttribute("foregroundServiceType").split('|').toSet())

        val workManagerForeground = services.getValue(WORK_MANAGER_FOREGROUND_SERVICE)
        assertEquals("false", workManagerForeground.androidAttribute("exported"))
        assertEquals("dataSync", workManagerForeground.androidAttribute("foregroundServiceType"))
    }

    @Test
    fun `the transfers' permissions are declared, notifications included`() {
        val permissions = PERMISSION_TAGS.flatMap { tag -> manifest.elements(tag) }.map { it.androidName() }.toSet()

        TRANSFER_PERMISSIONS.forEach { permission -> assertTrue("$permission is not declared", permission in permissions) }
    }

    @Test
    fun `the export provider is not exported, grants per URI, and serves export_paths at the export authority`() {
        val providers = application().children("provider").filter { it.androidName() == EXPORT_PROVIDER }

        assertEquals("one $EXPORT_PROVIDER", 1, providers.size)
        val provider = providers.single()
        assertEquals("false", provider.androidAttribute("exported"))
        assertEquals("true", provider.androidAttribute("grantUriPermissions"))
        assertEquals("${manifest.getAttribute("package")}.export", provider.androidAttribute("authorities"))
        val paths = provider.children("meta-data").filter { it.androidName() == FILE_PROVIDER_PATHS }
        assertEquals("one $FILE_PROVIDER_PATHS on the export provider", 1, paths.size)
        assertEquals("@xml/export_paths", paths.single().androidAttribute("resource"))
    }

    @Test
    fun `no other provider grants URI permissions or is exported`() {
        val providers = application().children("provider").filter { it.androidName() != EXPORT_PROVIDER }

        assertEquals(
            "providers that grant URI permissions",
            emptyList<String>(),
            providers.filter { it.androidAttribute("grantUriPermissions") == "true" }.map { it.androidName() },
        )
        assertEquals(
            "exported providers",
            emptyList<String>(),
            providers.filter { it.androidAttribute("exported") == "true" }.map { it.androidName() },
        )
    }

    @Test
    fun `WorkManager starts on demand, its App Startup initializer removed`() {
        val startup = application().children("provider").filter { it.androidName() == "androidx.startup.InitializationProvider" }
        val initializers = startup.flatMap { it.children("meta-data") }.map { it.androidName() }

        assertTrue("androidx.work.WorkManagerInitializer is still merged in", "androidx.work.WorkManagerInitializer" !in initializers)
        assertTrue("App Startup's provider is exported", startup.all { it.androidAttribute("exported") == "false" })
    }

    @Test
    fun `only the share entry point takes SEND, and it keeps no history and stays out of the recents`() {
        val takers = application().children("activity").filter { activity ->
            activity.children("intent-filter").any { filter -> filter.children("action").any { it.androidName() in SHARE_ACTIONS } }
        }

        assertEquals(listOf(SHARE_ACTIVITY), takers.map { it.androidName() })
        val share = takers.single()
        assertEquals("true", share.androidAttribute("exported"))
        assertEquals("true", share.androidAttribute("noHistory"))
        assertEquals("true", share.androidAttribute("excludeFromRecents"))
        assertEquals(
            "both actions are handled",
            SHARE_ACTIONS,
            share.children("intent-filter").flatMap { filter -> filter.children("action") }.map { it.androidName() }.toSet(),
        )
    }

    @Test
    fun `only the invite link entry point takes a VIEW link, verified, on one exact host and path, and it stays out of the recents`() {
        val takers = application().children("activity").filter { activity ->
            activity.children("intent-filter").any { filter -> filter.children("action").any { it.androidName() == ACTION_VIEW } }
        }

        assertEquals(listOf(INVITE_ACTIVITY), takers.map { it.androidName() })
        val invite = takers.single()
        assertEquals("true", invite.androidAttribute("exported"))
        assertEquals("true", invite.androidAttribute("noHistory"))
        assertEquals("true", invite.androidAttribute("excludeFromRecents"))
        val view = invite.children("intent-filter").filter { filter -> filter.children("action").any { it.androidName() == ACTION_VIEW } }
        assertEquals("one VIEW filter", 1, view.size)
        val filter = view.single()
        assertEquals("true", filter.androidAttribute("autoVerify"))
        assertEquals(
            setOf("android.intent.category.DEFAULT", "android.intent.category.BROWSABLE"),
            filter.children("category").map { it.androidName() }.toSet(),
        )
        // Two paths of one scheme and host: the invite, and the verification link
        val data = filter.children("data")
        assertEquals(listOf("https"), data.map { it.androidAttribute("scheme") }.filter { it.isNotEmpty() })
        assertEquals(listOf(InviteLinkCodec.INVITE_HOST), data.map { it.androidAttribute("host") }.filter { it.isNotEmpty() })
        assertEquals(listOf(InviteLinkCodec.INVITE_PATH, VerifyLinkCodec.VERIFY_PATH), data.map { it.androidAttribute("path") }.filter { it.isNotEmpty() })
        assertEquals("", data.joinToString("") { it.androidAttribute("pathPrefix") })
        assertEquals("", data.joinToString("") { it.androidAttribute("pathPattern") })
    }

    @Test
    fun `the backup reminder trampoline is not exported and has no intent filter`() {
        val activity = application().children("activity").single { it.androidName() == BACKUP_REMINDER_ACTIVITY }

        assertEquals("false", activity.androidAttribute("exported"))
        assertEquals("true", activity.androidAttribute("noHistory"))
        assertEquals("true", activity.androidAttribute("excludeFromRecents"))
        assertEquals("", activity.androidAttribute("taskAffinity"))
        assertTrue(activity.children("intent-filter").isEmpty())
    }

    @Test
    fun `MainActivity keeps the LAUNCHER filter only`() {
        val main = application().children("activity").single { it.androidName() == "com.nyx.nyxchat.ui.MainActivity" }
        val filters = main.children("intent-filter")

        assertEquals(1, filters.size)
        assertEquals(listOf("android.intent.action.MAIN"), filters.single().children("action").map { it.androidName() })
        assertEquals(listOf("android.intent.category.LAUNCHER"), filters.single().children("category").map { it.androidName() })
    }

    @Test
    fun `the manifest under test is the app's own merge`() {
        val application = application()

        assertEquals("com.nyx.nyxchat.NyxChat", application.androidAttribute("name"))
        assertTrue(
            "MainActivity missing: not the app's merged manifest",
            application.children("activity").any { it.androidName() == "com.nyx.nyxchat.ui.MainActivity" },
        )
    }

    private fun application(): Element = manifest.application()

    private companion object {
        const val INVITE_ACTIVITY = "com.nyx.nyxchat.ui.invite.InviteLinkActivity"
        const val BACKUP_REMINDER_ACTIVITY = "com.nyx.nyxchat.ui.notification.BackupReminderActivity"
        const val ACTION_VIEW = "android.intent.action.VIEW"
        const val SHARE_ACTIVITY = "com.nyx.nyxchat.ui.share.ShareReceiverActivity"
        val SHARE_ACTIONS = setOf("android.intent.action.SEND", "android.intent.action.SEND_MULTIPLE")
        const val FCM_DELIVERY_METRICS_EXPORT = "delivery_metrics_exported_to_big_query_enabled"

        const val UNIFIED_PUSH_SERVICE = "com.nyx.nyxchat.data.push.NyxUnifiedPushService"

        const val UNIFIED_PUSH_EVENT = "org.unifiedpush.android.connector.PUSH_EVENT"

        /** The connector's receiver of a distributor's broadcasts and its raise-to-foreground service. */
        val CONNECTOR_EXPORTED = listOf(
            "org.unifiedpush.android.connector.internal.MessagingReceiverImpl",
            "org.unifiedpush.android.connector.internal.RaiseToForegroundService",
        )

        val DISTRIBUTOR_ACTIONS = listOf(
            "org.unifiedpush.android.distributor.LINK",
            "org.unifiedpush.android.distributor.REGISTER",
            "org.unifiedpush.android.distributor.UNREGISTER",
        )

        const val DECODER_SERVICE = "com.nyx.nyxchat.data.attachments.decode.IsolatedImageDecoderService"
        const val PRESENCE_RECEIVER = "com.nyx.nyxchat.data.security.PresenceReceiver"
        const val WAKE_BOOT_RECEIVER = "com.nyx.nyxchat.data.wake.WakeBootReceiver"
        const val REMINDER_RECEIVER = "com.nyx.nyxchat.data.reminder.ReminderReceiver"
        val BOOT_RECEIVERS = setOf(PRESENCE_RECEIVER, WAKE_BOOT_RECEIVER, REMINDER_RECEIVER)
        const val SCHEDULED_SEND_RECEIVER = "com.nyx.nyxchat.data.schedule.ScheduledSendReceiver"
        const val APP_LOCK_ALARM_RECEIVER = "com.nyx.nyxchat.data.security.AppLockAlarmReceiver"
        const val UPLOAD_JOB_SERVICE = "com.nyx.nyxchat.data.attachments.transfer.UserTransferJobService"
        const val PREPARE_SERVICE = "com.nyx.nyxchat.data.attachments.transfer.PrepareService"
        const val WORK_MANAGER_FOREGROUND_SERVICE = "androidx.work.impl.foreground.SystemForegroundService"

        const val EXPORT_PROVIDER = "com.nyx.nyxchat.data.attachments.export.ExportFileProvider"
        const val FILE_PROVIDER_PATHS = "android.support.FILE_PROVIDER_PATHS"

        /** What the transfers need (`docs/protocols/attachments.md`, "On the device"), POST_NOTIFICATIONS declared by the app itself. */
        val TRANSFER_PERMISSIONS = listOf(
            "android.permission.RUN_USER_INITIATED_JOBS",
            "android.permission.FOREGROUND_SERVICE",
            "android.permission.FOREGROUND_SERVICE_DATA_SYNC",
            "android.permission.FOREGROUND_SERVICE_MEDIA_PROCESSING",
            "android.permission.POST_NOTIFICATIONS",
        )

        val COMPONENT_TAGS = listOf("activity", "activity-alias", "service", "receiver", "provider")

        val PERMISSION_TAGS = listOf("uses-permission", "uses-permission-sdk-23")

        /** AppMeasurement (Firebase Analytics) and the Google Mobile Ads SDK. */
        val FORBIDDEN_COMPONENT_PREFIXES = listOf("com.google.android.gms.measurement.", "com.google.android.gms.ads.")

        /** Component registrars and settings of Analytics and AppMeasurement. */
        val FORBIDDEN_META_DATA = listOf("com.google.firebase.analytics", "com.google.android.gms.measurement", "firebase_analytics")

        val FORBIDDEN_CLASSES = listOf(
            "com.google.firebase.analytics.FirebaseAnalytics",
            "com.google.android.gms.measurement.AppMeasurement",
            "com.google.android.gms.ads.identifier.AdvertisingIdClient",
        )

        fun isForbiddenPermission(name: String): Boolean = name == "com.google.android.gms.permission.AD_ID" ||
            name.startsWith("android.permission.ACCESS_ADSERVICES_") ||
            name.contains("INSTALL_REFERRER") ||
            name.endsWith("_LOCATION")
    }
}
