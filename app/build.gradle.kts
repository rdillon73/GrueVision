// Copyright 2027 by Adsumsoft. Licensed under CC BY-NC 4.0, see LICENSE.
// Provided as is, without warranty or liability, see DISCLAIMER.md.

import java.util.Properties
import java.util.zip.ZipFile
import org.gradle.api.artifacts.component.ModuleComponentIdentifier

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
        versionCode = 5
        versionName = "0.1.4"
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

/**
 * Writes the list of libraries in the app, with their licences, to a file inside the app. It is
 * made from the real dependencies at every build, so it cannot fall behind.
 */
abstract class ListLicenses : DefaultTask() {
    @get:Input abstract val libraries: ListProperty<String>

    @get:InputFiles
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val archives: ConfigurableFileCollection

    /** Licences that a library needs but does not bring along, one text file for each. */
    @get:InputDirectory
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val extraLicenses: DirectoryProperty

    @get:OutputDirectory abstract val outputDir: DirectoryProperty

    @TaskAction
    fun write() {
        // Checked by hand: everything from these publishers that the app uses is under Apache 2.0.
        val apache = listOf(
            "androidx.", "com.google.", "org.jetbrains", "org.jspecify",
        )
        val unknown = libraries.get().filter { library -> apache.none(library::startsWith) }
        if (unknown.isNotEmpty()) {
            throw GradleException(
                "Check the licence of $unknown, then add it to ListLicenses in app/build.gradle.kts."
            )
        }
        val groups = libraries.get().map { it.split(":") }.groupBy({ it[0] }, { "${it[1]} ${it[2]}" })

        // LiteRT and LiteRT-LM contain code by many others, and bring the notices for it along.
        val notices = linkedSetOf<String>()
        for (archive in archives.files.sortedByDescending { "litertlm" in it.name }) {
            ZipFile(archive).use { zip ->
                for (name in listOf("LICENSE", "THIRD_PARTY_NOTICE.txt")) {
                    val entry = zip.getEntry(name) ?: continue
                    notices += zip.getInputStream(entry).reader().readText().trim()
                }
            }
        }
        check(notices.size >= 2) { "The licence texts of LiteRT-LM were not found." }

        outputDir.file("open_source_licenses.txt").get().asFile.writeText(
            buildString {
                append("GrueVision uses these libraries. They are under the Apache License 2.0, ")
                append("which is printed in full below. Camera-core also contains libyuv, whose ")
                append("BSD license is at the very end.\n\n")
                for ((group, names) in groups) append("$group: ${names.joinToString()}\n\n")
                append("The Gemma model is not part of the app. It is under the Apache License 2.0.\n\n")
                append("Next come the licenses of the libraries and of the code they contain.\n\n")
                append(notices.joinToString("\n\n"))
                for (file in extraLicenses.get().asFile.listFiles().orEmpty().sorted()) {
                    append("\n\n${file.nameWithoutExtension}\n\n${file.readText()}")
                }
            }
        )
    }
}

androidComponents {
    onVariants { variant ->
        val task = tasks.register<ListLicenses>("list${variant.name.replaceFirstChar(Char::uppercase)}Licenses") {
            val dependencies = variant.runtimeConfiguration.incoming
            libraries = dependencies.artifactView { lenient(true) }.artifacts.resolvedArtifacts.map { all ->
                all.map { it.id.componentIdentifier }
                    .filterIsInstance<ModuleComponentIdentifier>()
                    .map { "${it.group}:${it.module}:${it.version}" }
                    .distinct().sorted()
            }
            extraLicenses = layout.projectDirectory.dir("licenses")
            archives.from(
                dependencies.artifactView {
                    lenient(true)
                    attributes.attribute(Attribute.of("artifactType", String::class.java), "aar")
                }.files.filter { it.name.startsWith("litert") }
            )
        }
        variant.sources.assets?.addGeneratedSourceDirectory(task, ListLicenses::outputDir)
    }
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
