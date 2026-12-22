package com.nyx.nyxchat.data.security

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import com.nyx.nyxchat.constants.AppConstants
import com.nyx.nyxchat.data.security.RootDetector.DetectionMethod
import com.nyx.nyxchat.data.security.RootDetector.RootDetectionResult
import com.nyx.nyxchat.utils.logging.Logger
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Detects if the device is rooted using multiple detection methods
 */
@Singleton
class AndroidRootDetector
@Inject
constructor(
    private val context: Context,
) : RootDetector {
    companion object {
        private const val TAG = "RootDetector"
        private val logger = Logger.taggedLogger<AndroidRootDetector>()

        // Known root packages
        private val ROOT_PACKAGES =
            listOf(
                "com.topjohnwu.magisk",
                "com.koushikdutta.superuser",
                "com.noshufou.android.su",
                "com.noshufou.android.su.elite",
                "eu.chainfire.supersu",
                "com.zachspong.temprootremovejb",
                "com.ramdroid.appquarantine",
                "com.thirdparty.superuser",
                "com.yellowes.su",
                "com.devadvance.rootcloak",
                "com.devadvance.rootcloakplus",
                "de.robv.android.xposed.installer",
                "com.saurik.substrate",
                "com.amphoras.hidemyroot",
                "com.formyhm.hideroot",
                "com.koushikdutta.rommanager",
                "com.dimonvideo.luckypatcher",
                "com.chelpus.lackypatch",
                "com.ramdroid.appquarantine",
            )

        // Paths to check for root binaries
        private val ROOT_BINARIES =
            listOf(
                "/system/app/Superuser.apk",
                "/sbin/su",
                "/system/bin/su",
                "/system/xbin/su",
                "/data/local/xbin/su",
                "/data/local/bin/su",
                "/system/sd/xbin/su",
                "/system/bin/failsafe/su",
                "/data/local/su",
                "/su/bin/su",
                "/su/xbin/su",
                "/magisk/.core/bin/su",
                "/system/xbin/daemonsu",
                "/system/xbin/sugote",
                "/system/xbin/sugote-mksh",
                "/system/xbin/busybox",
            )

        // Dangerous properties that indicate root
        private val DANGEROUS_PROPS =
            mapOf(
                "ro.debuggable" to "1",
                "service.adb.root" to "1",
                "ro.secure" to "0",
            )

        // Paths that shouldn't be writable
        private val SYSTEM_PATHS =
            listOf(
                "/system",
                "/system/bin",
                "/system/sbin",
                "/system/xbin",
                "/vendor/bin",
                "/sys",
                "/sbin",
                "/etc",
            )
    }

    /**
     * Check if device is rooted using multiple detection methods
     */
    override fun isDeviceRooted(): RootDetectionResult {
        logger.d("Starting root detection check")
        val detectionMethods = mutableListOf<DetectionMethod>()

        // Method 1: Check for root packages
        val rootPackages = checkRootPackages()
        if (rootPackages.isNotEmpty()) {
            logger.v("Root packages detected: ${rootPackages.size}")
            detectionMethods.add(
                DetectionMethod(
                    name = "Root Packages",
                    detected = true,
                    details = "Found: ${rootPackages.joinToString(", ")}",
                ),
            )
        }

        // Method 2: Check for root binaries
        val rootBinaries = checkRootBinaries()
        if (rootBinaries.isNotEmpty()) {
            detectionMethods.add(
                DetectionMethod(
                    name = "Root Binaries",
                    detected = true,
                    details = "Found: ${rootBinaries.joinToString(", ")}",
                ),
            )
        }

        // Method 3: Check build properties
        val dangerousProps = checkBuildProperties()
        if (dangerousProps.isNotEmpty()) {
            detectionMethods.add(
                DetectionMethod(
                    name = "Build Properties",
                    detected = true,
                    details = "Found: ${dangerousProps.joinToString(", ")}",
                ),
            )
        }

        // Method 4: Check for writable system paths
        val writablePaths = checkWritableSystemPaths()
        if (writablePaths.isNotEmpty()) {
            detectionMethods.add(
                DetectionMethod(
                    name = "Writable System Paths",
                    detected = true,
                    details = "Found: ${writablePaths.joinToString(", ")}",
                ),
            )
        }

        // Method 5: Check for test keys
        if (checkTestKeys()) {
            detectionMethods.add(
                DetectionMethod(
                    name = "Test Keys",
                    detected = true,
                    details = "Build signed with test keys",
                ),
            )
        }

        // Method 6: Check for su command
        if (checkSuCommand()) {
            detectionMethods.add(
                DetectionMethod(
                    name = "SU Command",
                    detected = true,
                    details = "SU command is accessible",
                ),
            )
        }

        // Method 7: Check for Magisk specific files
        if (checkMagisk()) {
            detectionMethods.add(
                DetectionMethod(
                    name = "Magisk",
                    detected = true,
                    details = "Magisk installation detected",
                ),
            )
        }

        val result =
            RootDetectionResult(
                isRooted = detectionMethods.any { it.detected },
                detectionMethods = detectionMethods,
                confidence = calculateConfidence(detectionMethods),
            )

        logger.i("Root detection completed - isRooted: ${result.isRooted}, confidence: ${result.confidence}")

        if (result.isRooted) {
            logger.security("Device rooted - confidence: ${result.confidence}, methods: ${detectionMethods.count { it.detected }}")
        }

        return result
    }

    /**
     * Check for installed root packages
     */
    private fun checkRootPackages(): List<String> {
        val foundPackages = mutableListOf<String>()
        val packageManager = context.packageManager

        ROOT_PACKAGES.forEach { packageName ->
            try {
                packageManager.getPackageInfo(packageName, 0)
                foundPackages.add(packageName)
            } catch (e: PackageManager.NameNotFoundException) {
                // Package not found, continue
            }
        }

        return foundPackages
    }

    /**
     * Check for root binaries
     */
    private fun checkRootBinaries(): List<String> {
        val foundBinaries = mutableListOf<String>()

        ROOT_BINARIES.forEach { path ->
            if (File(path).exists()) {
                foundBinaries.add(path)
            }
        }

        return foundBinaries
    }

    /**
     * Check dangerous build properties
     */
    private fun checkBuildProperties(): List<String> {
        val foundProps = mutableListOf<String>()

        DANGEROUS_PROPS.forEach { (prop, dangerousValue) ->
            try {
                val value = getSystemProperty(prop)
                if (value == dangerousValue) {
                    foundProps.add("$prop=$value")
                }
            } catch (e: Exception) {
                // Property not accessible, continue
            }
        }

        return foundProps
    }

    /**
     * Check for writable system paths
     */
    private fun checkWritableSystemPaths(): List<String> {
        val writablePaths = mutableListOf<String>()

        SYSTEM_PATHS.forEach { path ->
            val file = File(path)
            if (file.exists() && file.canWrite()) {
                writablePaths.add(path)
            }
        }

        return writablePaths
    }

    /**
     * Check if build is signed with test keys
     */
    private fun checkTestKeys(): Boolean {
        val buildTags = Build.TAGS
        return buildTags != null && buildTags.contains("test-keys")
    }

    /**
     * Check if su command is accessible
     */
    private fun checkSuCommand(): Boolean = try {
        val process = Runtime.getRuntime().exec(arrayOf("which", "su"))
        val result = process.inputStream.bufferedReader().use { it.readText() }
        result.isNotEmpty()
    } catch (e: Exception) {
        false
    }

    /**
     * Check for Magisk specific files and properties
     */
    private fun checkMagisk(): Boolean {
        val magiskFiles =
            listOf(
                "/system/xbin/magisk",
                "/sbin/magisk",
                "/magisk",
                "/data/adb/magisk",
                "/data/magisk",
            )

        return magiskFiles.any { File(it).exists() }
    }

    /**
     * Get system property value
     */
    private fun getSystemProperty(propName: String): String = try {
        val process = Runtime.getRuntime().exec("getprop $propName")
        process.inputStream.bufferedReader().use { it.readText().trim() }
    } catch (e: Exception) {
        ""
    }

    /**
     * Calculate confidence level based on detection methods
     */
    private fun calculateConfidence(methods: List<DetectionMethod>): Float {
        val detectedCount = methods.count { it.detected }
        return when {
            detectedCount == 0 -> 0f
            detectedCount == 1 -> AppConstants.Security.RootDetectionConfidence.LOW
            detectedCount == 2 -> AppConstants.Security.RootDetectionConfidence.MEDIUM
            detectedCount == 3 -> AppConstants.Security.RootDetectionConfidence.HIGH
            else -> AppConstants.Security.RootDetectionConfidence.VERY_HIGH
        }
    }
}
