package com.nyx.nyxchat.data.push

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat
import com.nyx.nyxchat.utils.logging.Logger
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import org.unifiedpush.android.connector.UnifiedPush
import java.security.MessageDigest
import javax.inject.Inject

/**
 * [UnifiedPushGateway] over the UnifiedPush connector 3.3.x (`org.unifiedpush.android:connector`).
 * One registration instance, [INSTANCE], serves the app. The connector keeps its distributor choice,
 * its registration and the WebPush key pair in its own database (`unifiedpush-connector`), whose
 * private key is sealed under an Android Keystore key; the app's backup rules exclude databases, so
 * neither a backup nor a device transfer carries it.
 *
 * Constructing it touches nothing; it reaches no server and opens no key of the app.
 */
class ConnectorUnifiedPushGateway
@Inject
constructor(
    @ApplicationContext private val context: Context,
) : UnifiedPushGateway {
    private companion object {
        const val TAG = "UnifiedPushGateway"

        /** The one registration instance; the connector's own default name. */
        const val INSTANCE = "default"
    }

    override fun distributors(): List<String> = UnifiedPush.getDistributors(context)

    override fun label(packageName: String): String = try {
        context.packageManager.getApplicationInfo(packageName, 0).loadLabel(context.packageManager).toString()
    } catch (e: PackageManager.NameNotFoundException) {
        packageName
    }

    @Suppress("DEPRECATION")
    override fun certificate(packageName: String): String? = try {
        val signers = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            context.packageManager.getPackageInfo(packageName, PackageManager.GET_SIGNING_CERTIFICATES).signingInfo?.apkContentsSigners
        } else {
            context.packageManager.getPackageInfo(packageName, PackageManager.GET_SIGNATURES).signatures
        }
        signers?.map { MessageDigest.getInstance("SHA-256").digest(it.toByteArray()).toHexString() }?.sorted()?.joinToString(",")
    } catch (e: PackageManager.NameNotFoundException) {
        null
    }

    override val distributorsChanged: Flow<Unit> = callbackFlow {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                trySend(Unit)
            }
        }
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_PACKAGE_ADDED)
            addAction(Intent.ACTION_PACKAGE_REMOVED)
            addAction(Intent.ACTION_PACKAGE_CHANGED)
            addDataScheme("package")
        }
        ContextCompat.registerReceiver(context, receiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
        awaitClose { context.unregisterReceiver(receiver) }
    }.map { distributors() }.distinctUntilChanged().map { }

    override fun savedDistributor(): String? = UnifiedPush.getSavedDistributor(context)

    override fun select(packageName: String): Boolean {
        val saved = UnifiedPush.getSavedDistributor(context)
        if (saved == packageName) return false
        if (saved != null) unregister()
        UnifiedPush.saveDistributor(context, packageName)
        return true
    }

    override fun register(vapid: String) {
        checkNotNull(UnifiedPush.getSavedDistributor(context)) { "No distributor chosen" }
        UnifiedPush.register(context, INSTANCE, null, vapid)
    }

    override fun unregister() = unregister(quiet = false)

    override fun unregisterQuietly() = unregister(quiet = true)

    private fun unregister(quiet: Boolean) {
        if (UnifiedPush.getSavedDistributor(context) == null) return
        try {
            UnifiedPush.removeDistributor(context)
        } catch (e: Exception) {
            // A distributor that is gone cannot be told; forget it here all the same.
            // The type only: a throwable passed to Logger skips its sanitiser.
            if (!quiet) Logger.w(TAG, "Distributor not told to unregister (${e.javaClass.simpleName}); forgetting it")
            try {
                UnifiedPush.forceRemoveDistributor(context)
            } catch (e: Exception) {
                if (!quiet) Logger.w(TAG, "Distributor not forgotten: ${e.javaClass.simpleName}")
            }
        }
    }
}
