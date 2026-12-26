plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
}

// The version people see. Bump it and add a CHANGELOG.md entry with every update.
val appVersion = rootProject.file("version.properties").readLines()
    .first { it.startsWith("versionName=") }
    .substringAfter('=')
    .trim()

android {
    namespace = "com.bobsdevattic.ipcamera"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.bobsdevattic.ipcamera"
        minSdk = 26
        // Targeting 37+ requires requesting the local network permission at runtime.
        targetSdk = 36
        // CI passes -PversionCode, the build number the updater compares, so it always increases.
        val build = providers.gradleProperty("versionCode").orNull?.toInt() ?: 1
        versionCode = build
        versionName = appVersion
        // The detection runtime is large, so only 64-bit ARM phones are built for.
        ndk { abiFilters += "arm64-v8a" }
        buildConfigField("String", "UPDATE_REPO", "\"bobs-dev-attic/ipcameraapp\"")
    }

    // Android only installs an update signed with the same key as the installed app.
    val keystore = System.getenv("KEYSTORE_FILE")
    if (keystore != null) {
        signingConfigs {
            create("release") {
                storeFile = file(keystore)
                storePassword = System.getenv("KEYSTORE_PASSWORD")
                keyAlias = "ipcamera"
                keyPassword = System.getenv("KEYSTORE_PASSWORD")
            }
        }
        buildTypes {
            getByName("release") { signingConfig = signingConfigs.getByName("release") }
        }
    }

    androidResources {
        noCompress += "tflite"
    }

    buildFeatures {
        buildConfig = true
        compose = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

dependencies {
    implementation(project(":shared"))
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.material3)
    implementation(libs.androidx.core)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.compose)
    implementation(libs.media3.exoplayer)
    implementation(libs.media3.rtsp)
    implementation(libs.media3.ui)
    implementation(libs.litert)
    testImplementation(libs.junit)
    // Android's own JSON classes are empty stubs in unit tests.
    testImplementation(libs.json)
}
