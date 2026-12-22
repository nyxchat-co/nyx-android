package com.nyx.nyxchat.ui.platform

import android.Manifest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PermissionsTest {
    @Test
    fun `a result delivered to a recreated activity still maps back to the permissions`() {
        val results = mapOf(Manifest.permission.RECORD_AUDIO to false, Manifest.permission.CAMERA to true)

        assertEquals(mapOf(AppPermission.Microphone to false, AppPermission.Camera to true), grantedPermissions(results))
    }

    @Test
    fun `a permission the result does not name stays out`() {
        assertEquals(mapOf(AppPermission.Notifications to true), grantedPermissions(mapOf(Manifest.permission.POST_NOTIFICATIONS to true)))
    }

    @Test
    fun `can ask again only while the system still asks about every refused permission`() {
        val askable = setOf(Manifest.permission.CAMERA)
        val microphoneGrantedCameraFixed = mapOf(Manifest.permission.RECORD_AUDIO to true, Manifest.permission.CAMERA to false)

        assertFalse(canAskAgain(microphoneGrantedCameraFixed) { false })
        assertTrue(canAskAgain(microphoneGrantedCameraFixed) { it in askable })
        assertTrue(canAskAgain(mapOf(Manifest.permission.CAMERA to true)) { false })
    }
}
