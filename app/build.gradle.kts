plugins {
    id("com.android.application")
}

android {
    namespace = "com.lumen.browser"
    compileSdk = 37

    defaultConfig {
        applicationId = "com.lumen.browser"
        minSdk = 29          // Quest 2/3/3S/Pro all run newer than this
        targetSdk = 34
        versionCode = 1
        versionName = "1.0"

        // Quest headsets are 64-bit ARM only; this keeps the APK much smaller.
        // Override with -Pabis=x86_64 to build for an emulator (used for screenshots).
        val abis = (project.findProperty("abis") as String?)?.split(",") ?: listOf("arm64-v8a")
        ndk { abiFilters += abis }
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

dependencies {
    // GeckoView 161 (Firefox 161 engine). Bump this to pick up security updates.
    implementation("org.mozilla.geckoview:geckoview:161.0.20261118180411")
}
