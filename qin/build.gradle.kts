plugins {
    alias(libs.plugins.android.application)
}

android {
    namespace = "com.w2q.qin"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.w2q.qin"
        minSdk = 19
        // Target 19 on purpose: install-time permissions (no runtime dialogs on a keypad phone),
        // file:// URIs for "Open" intents, and identical behaviour to the stock KitKat apps.
        targetSdk = 19
        versionCode = 1
        versionName = "1.0.0"
    }

    buildTypes {
        release {
            isMinifyEnabled = false
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_1_8
        targetCompatibility = JavaVersion.VERSION_1_8
    }

    lint {
        abortOnError = false
        disable += setOf("ExpiredTargetSdkVersion", "OldTargetApi")
    }
}

dependencies {
    // Framework-only on purpose (see btcore/build.gradle.kts): AndroidX now needs minSdk 21.
    implementation(project(":btcore"))
}
