// SPDX-FileCopyrightText: 2026 Brandon Cary
// SPDX-License-Identifier: GPL-3.0-or-later

pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
        // Only for usb-serial-for-android, which publishes nowhere else.
        exclusiveContent {
            forRepository { maven("https://jitpack.io") }
            filter { includeGroup("com.github.mik3y") }
        }
    }
}

rootProject.name = "opensurvey-collector"

// Pure-Kotlin / plain-JVM modules: build and test anywhere, no Android SDK needed.
include(":core-nmea")
include(":core-geodesy")
include(":core-cogo")
include(":core-codes")
include(":core-survey")
include(":core-io")
include(":core-design")
include(":core-instruments")
include(":core-pipeline")
include(":platform-ntrip")
include(":platform-opus")

// Android modules are only included when an Android SDK is available, so CI
// jobs and contributors without the SDK can still build and test the core.
val localProps = java.util.Properties().apply {
    val f = file("local.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}
val androidSdk = localProps.getProperty("sdk.dir")
    ?: System.getenv("ANDROID_HOME")
    ?: System.getenv("ANDROID_SDK_ROOT")

if (androidSdk != null && file(androidSdk).exists()) {
    include(":platform-gnss")
    include(":data")
    include(":app")
} else {
    logger.lifecycle("No Android SDK found: building the core modules only.")
}
