// Root build.gradle.kts
buildscript {
    repositories {
        google()
        mavenCentral()
    }
}

plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.android.library) apply false
    alias(libs.plugins.kotlin.android) apply false
    alias(libs.plugins.hilt.gradle) apply false
    alias(libs.plugins.ksp) apply false
    alias(libs.plugins.compose.compiler) apply false
    alias(libs.plugins.kotlin.multiplatform) apply false
    // Declared here (apply false) so its classpath resolves together with AGP's.
    // Loaded only from app/, the OWASP plugin sat in a child classloader whose
    // parent already carried AGP's commons-compress 1.21, and parent-first
    // loading starved dependency-check of the 1.26+ API it needs
    // (ZipFile.builder) - every weekly CVE scan died on NoSuchMethodError.
    alias(libs.plugins.dependency.check) apply false
    alias(libs.plugins.spotless)

    // Add the dependency for the Google services Gradle plugin
    id("com.google.gms.google-services") version "4.4.3" apply false
}

// Values the app library and the application module read alike.
val envFile = file(".env")
val envVars = mutableMapOf<String, String>()
if (envFile.exists()) {
    envFile.readLines().forEach { line ->
        if (line.isNotBlank() && !line.startsWith("#") && line.contains("=")) {
            val (key, value) = line.split("=", limit = 2)
            envVars[key.trim()] = value.trim()
        }
    }
}
extra["envVars"] = envVars

// The mediator socket URL. A -PBASE_URL_WEBSOCKET beats .env, as -PVERSION_NAME beats the default below.
extra["baseUrlWebsocket"] = project.findProperty("BASE_URL_WEBSOCKET") as String? ?: envVars["BASE_URL_WEBSOCKET"] ?: ""

// Version from gradle.properties, environment, or default
extra["appVersionName"] =
    project.findProperty("VERSION_NAME") as String?
        ?: System.getenv("VERSION_NAME")
        ?: "1.0.0"
extra["appVersionCode"] =
    project.findProperty("VERSION_CODE")?.toString()?.toIntOrNull()
        ?: System.getenv("VERSION_CODE")?.toIntOrNull()
        ?: 1

spotless {
    val ktlintVersion = libs.versions.ktlint.get()
    kotlinGradle {
        target("*.gradle.kts")
        ktlint(ktlintVersion)
        trimTrailingWhitespace()
        endWithNewline()
    }
    format("misc") {
        target("*.md", ".gitignore")
        trimTrailingWhitespace()
        endWithNewline()
    }
}

// Spotless's base plugin already registers a `clean` task, so we configure the
// existing one instead of registering a new one.
tasks.named("clean", Delete::class) {
    delete(rootProject.layout.buildDirectory)
}
