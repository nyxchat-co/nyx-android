import groovy.json.JsonSlurper
import org.jetbrains.compose.desktop.application.dsl.TargetFormat
import org.jetbrains.compose.desktop.application.tasks.AbstractJLinkTask
import org.jetbrains.compose.desktop.application.tasks.AbstractJPackageTask
import org.jetbrains.kotlin.gradle.tasks.KotlinCompile
import java.net.URI
import java.net.URLConnection
import java.security.MessageDigest

plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.compose.compiler)
    alias(libs.plugins.compose.multiplatform)
    alias(libs.plugins.ksp)
}

kotlin {
    jvm("desktop")
    jvmToolchain(17)

    sourceSets {
        val desktopMain by getting {
            dependencies {
                implementation(project(":app"))
                api(libs.androidx.sqlite)
                implementation(libs.sqlite.jdbc.cipher)
                implementation(libs.cmp.runtime)
                implementation(libs.cmp.foundation)
                implementation(libs.cmp.material3)
                implementation(libs.cmp.ui)
                implementation(compose.desktop.currentOs)
                implementation(libs.jb.lifecycle.runtime.compose)
                implementation(libs.jb.lifecycle.viewmodel.compose)
                implementation(libs.jb.lifecycle.viewmodel.savedstate)
                implementation(libs.kotlinx.coroutines.swing)
                implementation(libs.jb.navigation.compose)
                implementation(libs.jna)
                implementation(libs.android.json)
                implementation(libs.bouncycastle)
            }
        }
        val desktopTest by getting {
            dependencies {
                implementation(kotlin("test"))
                implementation(libs.androidx.room.runtime)
                implementation(libs.kotlinx.coroutines.test)
                implementation(libs.junit)
                implementation(libs.mockito.core)
                implementation(libs.mockito.kotlin)
                implementation(compose.desktop.uiTestJUnit4)
            }
        }
    }
}

dependencies {
    add("kspDesktop", libs.dagger.compiler)
    add("kspDesktopTest", libs.androidx.room.compiler)
}

// The SQLite driver logs through java.util.logging; an SLF4J provider on the classpath would route SQL into another sink.
configurations.configureEach { exclude(group = "org.slf4j") }

ksp {
    arg("room.schemaLocation", layout.buildDirectory.dir("room-schemas").get().asFile.path)
}

// KMP has no plain `test` task; the lane commands and CI call this name.
tasks.register("test") { dependsOn("desktopTest") }

val osName = System.getProperty("os.name")
val isMac = osName.startsWith("Mac")
val isWindows = osName.startsWith("Windows")
val isArm = System.getProperty("os.arch").let { it == "aarch64" || it == "arm64" }
val systemName = (if (isMac) "macos" else if (isWindows) "windows" else "linux") + "-" + if (isArm) "arm64" else "x64"

val sqliteLibrary = if (isMac) "libsqlitejdbc.dylib" else if (isWindows) "sqlitejdbc.dll" else "libsqlitejdbc.so"
val jnaLibrary = if (isMac) "libjnidispatch.jnilib" else if (isWindows) "jnidispatch.dll" else "libjnidispatch.so"
val sqliteDirectory = (if (isMac) "Mac" else if (isWindows) "Windows" else "Linux") + "/" + if (isArm) "aarch64" else "x86_64"
val jnaDirectory = (if (isMac) "darwin" else if (isWindows) "win32" else "linux") + "-" + if (isArm) "aarch64" else "x86-64"

// The LGPL FFmpeg of the Linux build, published by .github/workflows/ffmpeg-linux.yml as a release of this repository. A
// release is never changed; a rebuild is a new tag, and this line and the pins in appResources/<system>/ffmpeg move to it.
// macOS and Windows use their OS codecs and ship no FFmpeg.
val ffmpegTag = "ffmpeg-9.1-nyx2"
val ffmpegPin = file("appResources/$systemName/ffmpeg/$systemName.sha256")
val ffmpegBinary = layout.buildDirectory.file("ffmpeg/$systemName/ffmpeg")

// The pins ride in the app's jar, where FfmpegTool reads them; they are not part of the FFmpeg directory it verifies.
val ffmpegPins by tasks.registering(Sync::class) {
    from("appResources") {
        include("*/ffmpeg/*.sha256")
        eachFile { path = "ffmpeg/$name" }
        includeEmptyDirs = false
    }
    into(layout.buildDirectory.dir("generated/ffmpegPins"))
}
kotlin.sourceSets.named("desktopMain") { resources.srcDir(ffmpegPins) }

// The video fixtures of the app module's tests, which the decode child's tests read too.
kotlin.sourceSets.named("desktopTest") { resources.srcDir("../app/src/desktopTest/resources") }

// Downloads the release asset of this system and stops unless its SHA-256 is the pinned one. A private repository needs
// GITHUB_TOKEN or GH_TOKEN in the environment.
val downloadFfmpeg by tasks.registering {
    val pin = ffmpegPin
    val binary = ffmpegBinary
    val tag = ffmpegTag
    val system = systemName
    val linux = !isMac && !isWindows
    onlyIf { linux && pin.isFile }
    inputs.file(pin)
    outputs.file(binary)
    doLast {
        val expected = pin.readLines().first { it.isNotBlank() && !it.startsWith("#") }.trim().substringBefore(" ").lowercase()
        val target = binary.get().asFile
        fun sha256(file: File) = MessageDigest.getInstance("SHA-256").digest(file.readBytes()).joinToString("") { "%02x".format(it) }
        if (!target.isFile || sha256(target) != expected) {
            target.parentFile.mkdirs()
            val token = System.getenv("GITHUB_TOKEN") ?: System.getenv("GH_TOKEN")
            val repository = "nyxchat-co/nyx-android"
            val asset = "ffmpeg-$system"
            fun open(url: String, accept: String? = null): URLConnection = URI(url).toURL().openConnection().apply {
                if (token != null) setRequestProperty("Authorization", "Bearer $token")
                if (accept != null) setRequestProperty("Accept", accept)
            }
            val connection = if (token == null) {
                open("https://github.com/$repository/releases/download/$tag/$asset")
            } else {
                val release = open("https://api.github.com/repos/$repository/releases/tags/$tag", "application/vnd.github+json")
                val assets = (JsonSlurper().parse(release.getInputStream()) as Map<*, *>)["assets"] as List<*>
                val id = (assets.first { (it as Map<*, *>)["name"] == asset } as Map<*, *>)["id"]
                open("https://api.github.com/repos/$repository/releases/assets/$id", "application/octet-stream")
            }
            connection.getInputStream().use { input -> target.outputStream().use { input.copyTo(it) } }
            val actual = sha256(target)
            if (actual != expected) {
                target.delete()
                throw GradleException("$asset of $tag has SHA-256 $actual, the pin says $expected")
            }
        }
        target.setExecutable(true)
    }
}

// The navia libraries and nyx-pt of this host, from the release zip that Gradle's dependency verification already pinned. The
// per-file pins in appResources/<system>/navia are the ones the app checks at start, so they are checked here too.
val naviaNatives = configurations.register("naviaNatives") {
    isCanBeConsumed = false
    isCanBeResolved = true
}
val naviaVersion = libs.versions.naviaDesktop.get()
dependencies {
    add("naviaNatives", "com.nyx:navia-natives-$systemName:$naviaVersion@zip")
    add("naviaNatives", "com.nyx:navia-call-$systemName:$naviaVersion@zip")
}

val naviaNativeFiles by tasks.registering(Sync::class) {
    val pin = file("appResources/$systemName/navia/$systemName.sha256")
    inputs.file(pin)
    from(naviaNatives.map { files -> files.map { zipTree(it) } }) {
        include("libnavia_*", "navia_*.dll", "nyx-pt", "nyx-pt.exe", "go-pt-LICENSE*", "libwebrtc-LICENSE.md")
        filePermissions { unix("rwxr-xr-x") }
    }
    into(layout.buildDirectory.dir("navia/$systemName"))
    val target = layout.buildDirectory.dir("navia/$systemName")
    val version = naviaVersion
    doLast {
        fun sha256(file: File) = MessageDigest.getInstance("SHA-256").digest(file.readBytes()).joinToString("") { "%02x".format(it) }
        pin.readLines().filter { it.isNotBlank() && !it.startsWith("#") }.forEach { line ->
            val (hash, name) = line.trim().split(Regex("\\s+"), 2)
            val actual = sha256(File(target.get().asFile, name))
            if (actual != hash) throw GradleException("$name of navia $version has SHA-256 $actual, the pin says $hash")
        }
    }
}

// The app checks the content hash of each navia file, which leaves out a code signature, since jpackage signs the macOS
// libraries after the pins above were checked. The hashes are made from the files that passed those pins and ride in the jar.
val naviaContentPins by tasks.registering(JavaExec::class) {
    val pins = layout.buildDirectory.file("generated/naviaPins/navia/$systemName.sha256")
    val pin = file("appResources/$systemName/navia/$systemName.sha256")
    val natives = layout.buildDirectory.dir("navia/$systemName")
    dependsOn(naviaNativeFiles, "compileKotlinDesktop")
    inputs.file(pin)
    inputs.dir(natives)
    outputs.file(pins)
    classpath(tasks.named<KotlinCompile>("compileKotlinDesktop").flatMap { it.destinationDirectory }, configurations.named("desktopRuntimeClasspath"))
    mainClass = "com.nyx.nyxchat.desktop.NativePins"
    argumentProviders.add { listOf(natives.get().asFile.path, pin.path, pins.get().asFile.path) }
}
kotlin.sourceSets.named("desktopMain") { resources.srcDir(files(layout.buildDirectory.dir("generated/naviaPins")).builtBy(naviaContentPins)) }

// The natives of this host go next to the app, so neither sqlite-jdbc nor JNA unpacks one into java.io.tmpdir at run time.
val appResources by tasks.registering(Sync::class) {
    val runtime = configurations.named("desktopRuntimeClasspath")
    into(layout.buildDirectory.dir("appResources/$systemName"))
    from("appResources/$systemName") {
        into("")
        exclude("**/.gitkeep", "**/*.sha256")
    }
    dependsOn(downloadFfmpeg)
    from(naviaNativeFiles)
    from(ffmpegBinary) {
        into("ffmpeg")
    }
    from(runtime.map { files -> files.filter { it.name.startsWith("sqlite-jdbc") }.map { zipTree(it) } }) {
        include("org/sqlite/native/$sqliteDirectory/$sqliteLibrary")
        eachFile { path = name }
        includeEmptyDirs = false
    }
    from(runtime.map { files -> files.filter { it.name.startsWith("jna-") }.map { zipTree(it) } }) {
        include("com/sun/jna/$jnaDirectory/$jnaLibrary")
        eachFile { path = name }
        includeEmptyDirs = false
    }
}

// The jars above go into the package without the native libraries of every other system, and without the copies of the ones that
// already lie next to the app. Compose finds the Skia jar by the start of its name, takes this system's library out and leaves the
// rest in.
val macArch = if (isArm) "arm64" else "x64"
val otherMacArch = if (isArm) "x64" else "arm64"
val slimJars = mapOf(
    "sqlite-jdbc-" to listOf("org/sqlite/native/**"),
    "jna-" to listOf("com/sun/jna/**/*.so", "com/sun/jna/**/*.dll", "com/sun/jna/**/*.jnilib", "com/sun/jna/**/*.a"),
    "skiko-awt-runtime-macos-$macArch-" to listOf("libskiko-macos-$otherMacArch.dylib*"),
).map { (prefix, unused) ->
    prefix to tasks.register<Zip>("slim" + prefix.split('-').joinToString("") { part -> part.replaceFirstChar { it.uppercase() } } + "Jar") {
        val jar = configurations.named("desktopRuntimeClasspath").map { files -> files.filter { it.name.startsWith(prefix) } }
        from(jar.map { files -> files.map { zipTree(it) } })
        exclude(unused)
        archiveFileName = "${prefix}slim.jar"
        destinationDirectory = layout.buildDirectory.dir("slimJars")
        isPreserveFileTimestamps = false
        isReproducibleFileOrder = true
    }
}
afterEvaluate {
    tasks.withType<AbstractJPackageTask>().configureEach {
        val all = files(files.from.toList())
        val slim = slimJars.filter { (prefix, _) -> !prefix.startsWith("skiko") || isMac }
        val replaced = slim.map { it.first }
        files.setFrom(all.filter { jar -> replaced.none { jar.name.startsWith(it) } }, slim.map { it.second })
    }
}

// jpackage drops the executable bit of the resources it copies, so the helpers would be unusable once installed. The app image is
// fixed in place; the deb is unpacked, fixed and packed again. The release variants write to main-release. The deb also gets
// the AppArmor profile without which Ubuntu 24.04 lets no decode child start, and the script lines that install and remove it.
val helperSuffixes = listOf("/resources/ffmpeg/ffmpeg", "/resources/nyx-pt")

for ((variant, binaries) in mapOf("" to "main", "Release" to "main-release")) {
    tasks.matching { it.name == "create${variant}Distributable" }.configureEach {
        val image = layout.buildDirectory.dir("compose/binaries/$binaries/app").get().asFile
        val helpers = helperSuffixes
        doLast { image.walkTopDown().filter { file -> file.isFile && helpers.any { file.invariantSeparatorsPath.endsWith(it) } }.forEach { it.setExecutable(true) } }
    }

    tasks.matching { it.name == "package${variant}Deb" }.configureEach {
        val debs = layout.buildDirectory.dir("compose/binaries/$binaries/deb").get().asFile
        val unpacked = layout.buildDirectory.dir("compose/tmp/deb-fix-$binaries").get().asFile
        val helpers = helperSuffixes
        val linuxPackaging = layout.projectDirectory.dir("packaging/linux").asFile
        inputs.dir(linuxPackaging)
        doLast {
            unpacked.deleteRecursively()
            for (deb in debs.listFiles { file -> file.extension == "deb" }.orEmpty()) {
                fun dpkg(vararg arguments: String) {
                    val process = ProcessBuilder("dpkg-deb", *arguments).redirectErrorStream(true).start()
                    val output = process.inputStream.bufferedReader().readText()
                    check(process.waitFor() == 0) { "dpkg-deb ${arguments.first()} failed: $output" }
                }
                dpkg("-R", deb.path, unpacked.path)
                // Only a suggestion: a Recommends would have apt install a codec with Nyx, and Nyx does not bring one.
                File(unpacked, "DEBIAN/control").let { control -> val text = control.readText(); if (!text.contains("\nSuggests:")) control.writeText(text.trimEnd() + "\nSuggests: ffmpeg\n") }
                unpacked.walkTopDown().filter { file -> file.isFile && helpers.any { file.invariantSeparatorsPath.endsWith(it) } }.forEach { it.setExecutable(true, false) }
                check(File(unpacked, "opt/nyx/bin/Nyx").isFile) { "The AppArmor profile names /opt/nyx/bin/Nyx, which the deb does not hold" }
                File(linuxPackaging, "apparmor-profile").copyTo(File(unpacked, "opt/nyx/lib/apparmor-profile")).setReadable(true, false)
                for (name in listOf("postinst", "postrm")) {
                    val script = File(unpacked, "DEBIAN/$name")
                    val parts = script.readText().split("\nset -e\n")
                    check(parts.size == 2) { "The $name of jpackage has changed" }
                    script.writeText(parts[0] + "\nset -e\n" + File(linuxPackaging, name).readText() + parts[1])
                }
                dpkg("--root-owner-group", "-b", unpacked.path, deb.path)
                unpacked.deleteRecursively()
            }
        }
    }
}

val macSigningIdentity = providers.gradleProperty("nyx.macos.signingIdentity").orElse(providers.environmentVariable("MACOS_SIGNING_IDENTITY")).orNull?.takeIf { it.isNotBlank() }

// Compose reads its own signing properties too; a build signed through them would carry the ad-hoc entitlements.
check(macSigningIdentity != null || (providers.gradleProperty("compose.desktop.mac.sign").orNull != "true" && !providers.gradleProperty("compose.desktop.mac.signing.identity").isPresent)) {
    "Sign the macOS build with nyx.macos.signingIdentity: Compose's own signing properties would use the ad-hoc entitlements"
}

compose.desktop.application {
    mainClass = "com.nyx.nyxchat.desktop.MainKt"
    jvmArgs += listOf(
        "-Dorg.sqlite.lib.path=\$APPDIR/resources",
        "-Dorg.sqlite.lib.name=$sqliteLibrary",
        "-Djna.boot.library.path=\$APPDIR/resources",
        "-Djna.library.path=\$APPDIR/resources",
        "-Djna.nosys=true",
        "-XX:+DisableAttachMechanism",
        // Without these Java takes 1/64 of the computer's memory at start and up to a quarter of it later. The first is also the floor
        // under which no collection gives memory back.
        "-Xms32m",
        "-Xmx1g",
        // The app holds some 40 MB of objects. The default collector keeps 60 MB of its own books for that and lets the garbage grow to
        // several times the size before it looks.
        "-XX:+UseSerialGC",
        "-XX:MaxNewSize=48m",
        // Skia keeps up to 256 MB of textures it no longer draws.
        "-Dskiko.gpu.resourceCacheLimit=64M",
        // HeapTrim relies on these: a full collection gives what it freed back to the system instead of keeping the pages.
        "-XX:MinHeapFreeRatio=10",
        "-XX:MaxHeapFreeRatio=30",
    )
    // The window is drawn by Skia. Java 17 keeps an OpenGL layer of the same size under it, some 55 MB on a Retina screen; its Metal
    // layer needs a fraction of that. Where Metal is missing Java falls back to OpenGL by itself.
    if (isMac) jvmArgs += "-Dsun.java2d.metal=true"
    // Java leaves the bridge off until the user turns it on with a command-line tool, jabswitch.
    if (isWindows) jvmArgs += "-Djavax.accessibility.assistive_technologies=com.sun.java.accessibility.AccessBridge"
    nativeDistributions {
        targetFormats(TargetFormat.Dmg, TargetFormat.Msi, TargetFormat.Deb)
        packageName = "Nyx"
        packageVersion = "1.0.0"
        vendor = "Nyx Chat"
        // The bridge to Windows screen readers; the module holds nothing on the other systems.
        if (isWindows) modules("jdk.accessibility")
        modules("java.compiler", "java.instrument", "java.management", "java.naming", "java.sql", "jdk.crypto.ec", "jdk.localedata", "jdk.unsupported")
        appResourcesRootDir.set(layout.buildDirectory.dir("appResources"))
        macOS {
            bundleID = "co.nyxchat.desktop"
            iconFile.set(file("packaging/nyx.icns"))
            // Ad-hoc signed libraries have no Team ID, so the hardened runtime rejects them unless library validation is off.
            // That relaxation exists only in the files used when no signing identity is configured, the runtime's among them.
            entitlementsFile.set(file(if (macSigningIdentity != null) "packaging/entitlements.plist" else "packaging/entitlements-adhoc.plist"))
            if (macSigningIdentity != null) {
                runtimeEntitlementsFile.set(file("packaging/entitlements-runtime.plist"))
                signing {
                    sign.set(true)
                    identity.set(macSigningIdentity)
                    providers.gradleProperty("nyx.macos.signingKeychain").orNull?.let { keychain.set(it) }
                }
            }
            infoPlist {
                extraKeysRawXml = """
                    <key>NSCameraUsageDescription</key>
                    <string>Nyx uses the camera for video calls.</string>
                    <key>NSMicrophoneUsageDescription</key>
                    <string>Nyx uses the microphone for calls and voice messages.</string>
                    <key>NSLocalNetworkUsageDescription</key>
                    <string>Nyx uses your local network to receive your messages from your phone.</string>
                """.trimIndent()
            }
        }
        windows {
            menuGroup = "Nyx"
            iconFile.set(file("packaging/nyx.ico"))
        }
        linux {
            packageName = "nyx"
            iconFile.set(file("packaging/nyx.png"))
        }
    }
}

// The decode children start the bundled runtime's own bin/java, which jlink strips unless told otherwise. The plugin keeps the
// switch internal, so it is set by its mangled name.
tasks.withType<AbstractJLinkTask>().configureEach {
    @Suppress("UNCHECKED_CAST")
    (javaClass.getMethod("getStripNativeCommands\$compose").invoke(this) as Property<Boolean>).set(false)
    // Halves the installed runtime.
    freeArgs.addAll("--compress", "2")
}

tasks.matching { it.name.startsWith("prepareAppResources") }.configureEach { dependsOn(appResources) }

tasks.withType<Test>().configureEach {
    dependsOn(naviaNativeFiles)
    systemProperty("jna.library.path", layout.buildDirectory.dir("navia/$systemName").get().asFile.path)
    testLogging {
        events("failed")
        exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
    }
}

// Screen sharing: navia_call links glib, and its X11 capture loads the libraries below. They are named here because jpackage only
// detects what the Java launcher itself needs.
if (systemName.startsWith("linux")) {
    tasks.withType<AbstractJPackageTask>().matching { it.name == "packageDeb" || it.name == "packageReleaseDeb" }.configureEach {
        freeArgs.addAll(
            "--linux-package-deps",
            "bubblewrap,libglib2.0-0,libx11-6,libxcomposite1,libxdamage1,libxext6,libxfixes3,libxrandr2,libdrm2,libgbm1,libegl1,libsecret-tools",
        )
    }
}

// Renders every screen of the app into PNGs for a designer: ./gradlew :desktopApp:designExport -PdesignExportDir=<folder>
tasks.register<Test>("designExport") {
    group = "verification"
    description = "Renders each desktop screen, light and dark, into PNGs and a manifest."
    val desktopTest = tasks.named<Test>("desktopTest").get()
    testClassesDirs = desktopTest.testClassesDirs
    classpath = desktopTest.classpath
    val only = providers.gradleProperty("designExportTests").orNull?.split(',')
    if (only == null) {
        filter.includeTestsMatching("com.nyx.nyxchat.desktop.designexport.DesignExportTest")
    } else {
        only.forEach { filter.includeTestsMatching("com.nyx.nyxchat.desktop.designexport.DesignExportTest.$it") }
        systemProperty("nyx.designExport.keep", "true")
    }
    systemProperty("nyx.designExport.dir", providers.gradleProperty("designExportDir").getOrElse(layout.buildDirectory.dir("design-export").get().asFile.path))
    if (providers.gradleProperty("designExportPhone").isPresent) systemProperty("nyx.designExport.phone", "true")
    maxHeapSize = "3g"
    outputs.upToDateWhen { false }
}
