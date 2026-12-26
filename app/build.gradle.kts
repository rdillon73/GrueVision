// Copyright 2027 by Adsumsoft. Licensed under CC BY-NC 4.0, see LICENSE.
// Provided as is, without warranty or liability, see DISCLAIMER.md.

import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

// Optional private signing key. Without it the build uses this computer's debug key, which also
// installs fine, but Android only accepts updates signed with the same key as the installed app.
val signingFile = rootProject.file("keystore.properties")
val signing = Properties().apply {
    if (signingFile.exists()) signingFile.inputStream().use { load(it) }
}

android {
    namespace = "app.gruevision"
    compileSdk = 36

    defaultConfig {
        applicationId = "app.gruevision"
        // Android 12 is the first version with on-device speech recognition.
        minSdk = 31
        targetSdk = 36
        // Raise both for every release. Android refuses to install a lower code over a higher one.
        versionCode = 4
        versionName = "0.1.3"
        // Every phone with enough memory for the model is 64-bit ARM.
        ndk { abiFilters += "arm64-v8a" }
    }

    signingConfigs {
        if (signingFile.exists()) {
            create("sideload") {
                storeFile = rootProject.file(signing.getProperty("storeFile"))
                storePassword = signing.getProperty("storePassword")
                keyAlias = signing.getProperty("keyAlias")
                keyPassword = signing.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        val key = signingConfigs.findByName("sideload") ?: signingConfigs.getByName("debug")
        debug { signingConfig = key }
        release {
            // LiteRT-LM calls back into Kotlin from native code, so names must not be stripped.
            isMinifyEnabled = false
            signingConfig = key
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures { compose = true }
    // Lets the screen tests run on a computer, without a phone.
    testOptions { unitTests.isIncludeAndroidResources = true }
    lint { warningsAsErrors = false }
}

dependencies {
    implementation(libs.litertlm)

    implementation(libs.camera.camera2)
    implementation(libs.camera.lifecycle)
    implementation(libs.camera.view)

    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.material3)
    implementation(libs.activity.compose)
    implementation(libs.lifecycle.viewmodel.compose)
    implementation(libs.lifecycle.runtime.compose)
    implementation(libs.core.ktx)
    implementation(libs.coroutines.android)

    testImplementation(libs.junit)
    testImplementation(libs.coroutines.test)
    testImplementation(libs.robolectric)
    testImplementation(platform(libs.compose.bom))
    testImplementation(libs.compose.ui.test.junit4)
    debugImplementation(libs.compose.ui.test.manifest)
}
