// SPDX-FileCopyrightText: 2026 Brandon Cary
// SPDX-License-Identifier: GPL-3.0-or-later

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.licensee)
}

android {
    namespace = "org.opensurvey.collector"
    compileSdk = 35

    defaultConfig {
        // Working name and ID; change both once the product name is decided.
        applicationId = "org.opensurvey.collector"
        minSdk = 26
        targetSdk = 35
        versionCode = 1
        versionName = "0.1.0-float"
    }

    buildFeatures {
        compose = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

// License gate: the build fails if any library shipped in the APK has a license not listed here.
// Adding a license or an exception is a project decision: see CONTRIBUTING.md, "Licensing".
licensee {
    allow("Apache-2.0")
    allow("MIT")
    allow("BSD-2-Clause")
    allow("BSD-3-Clause")
    // JitPack's generated POM has no <licenses>; the project's LICENSE.txt is MIT.
    allowDependency("com.github.mik3y", "usb-serial-for-android", "3.11.0") {
        because("MIT: https://github.com/mik3y/usb-serial-for-android/blob/master/LICENSE.txt")
    }
    // Bundles the report so the About tab can list every library and its license.
    bundleAndroidAsset = true
}

dependencies {
    implementation(project(":platform-gnss"))
    implementation(project(":data"))
    implementation(project(":core-io"))
    implementation(project(":core-design"))
    implementation(project(":core-pipeline"))
    implementation(project(":core-instruments"))
    implementation(project(":platform-opus"))
    implementation(libs.maplibre.android)
    implementation(libs.androidx.exifinterface)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.material3)
    implementation(libs.compose.ui.tooling.preview)
    debugImplementation(libs.compose.ui.tooling)
}
