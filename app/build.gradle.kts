plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

val termuxLib = (project.findProperty("termuxLib") as String?) ?: "v0.118.0"

android {
    namespace = "io.gitpush"
    compileSdk = 34

    defaultConfig {
        // applicationId has exactly the length of "com.termux": the bundled binaries' hard-coded
        // /data/data/<id>/files/usr prefix is rewritten byte-for-byte at build time.
        applicationId = "io.gitpush"
        minSdk = 26
        // targetSdk 28 keeps executing the bundled Git/Python binaries from app storage legal on every Android version
        targetSdk = 28
        versionCode = 1
        versionName = "1.0.0"
        ndk { abiFilters.add("arm64-v8a") }
    }

    signingConfigs {
        create("release") {
            storeFile = file("gfp-release.jks")
            storePassword = "gfppass123"
            keyAlias = "gfp"
            keyPassword = "gfppass123"
            enableV1Signing = true
            enableV2Signing = true
            enableV3Signing = true
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("release")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    androidResources { noCompress += listOf("zip") }
    lint {
        abortOnError = false
        checkReleaseBuilds = false
    }
}

dependencies {
    implementation("com.github.termux.termux-app:terminal-view:$termuxLib")
    implementation("com.github.termux.termux-app:terminal-emulator:$termuxLib")
}
