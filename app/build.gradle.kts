import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.lumen.browser"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.lumen.browser"
        minSdk = 29          // Quest 2/3/3S/Pro all run newer than this
        targetSdk = 34
        versionCode = 1
        versionName = "1.0"

        // Quest headsets are 64-bit ARM only; this keeps the APK much smaller.
        ndk { abiFilters += listOf("arm64-v8a") }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            // Signed with the debug key so you can sideload a release build straight away.
            signingConfig = signingConfigs.getByName("debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    packaging {
        jniLibs { useLegacyPackaging = true }
    }
}

kotlin {
    compilerOptions { jvmTarget.set(JvmTarget.JVM_17) }
}

dependencies {
    // Latest stable GeckoView release. Pin to an exact version later if you want
    // reproducible builds, e.g. "org.mozilla.geckoview:geckoview:<version>".
    implementation("org.mozilla.geckoview:geckoview:+")
}
