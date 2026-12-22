package com.nyx.nyxchat.data.push

import android.app.Application
import android.content.pm.PackageInfo
import android.content.pm.Signature
import com.nyx.nyxchat.TestNyxChatApplication
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.security.MessageDigest

@RunWith(RobolectricTestRunner::class)
class ConnectorUnifiedPushGatewayTest {

    private val context: Application = RuntimeEnvironment.getApplication()
    private val certificate = byteArrayOf(1, 2, 3)

    private fun installDistributor() {
        val info = PackageInfo().apply {
            packageName = DISTRIBUTOR
            @Suppress("DEPRECATION")
            signatures = arrayOf(Signature(certificate))
        }
        shadowOf(context.packageManager).installPackage(info)
    }

    private fun expected() = MessageDigest.getInstance("SHA-256").digest(certificate).joinToString("") { "%02x".format(it) }

    @Test
    @Config(application = TestNyxChatApplication::class, sdk = [27])
    fun `the certificate of a distributor is read on API 27, which has no signing info`() {
        installDistributor()

        assertEquals(expected(), ConnectorUnifiedPushGateway(context).certificate(DISTRIBUTOR))
    }

    private companion object {
        const val DISTRIBUTOR = "org.example.distributor"
    }
}
