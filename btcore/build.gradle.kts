plugins {
    alias(libs.plugins.android.library)
}

android {
    namespace = "com.w2q.bt"
    compileSdk = 35

    defaultConfig {
        // Lowest common denominator: QIN S1 runs Android 4.4.4 (API 19).
        minSdk = 19
        consumerProguardFiles("consumer-rules.pro")
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_1_8
        targetCompatibility = JavaVersion.VERSION_1_8
    }

    lint {
        abortOnError = false
    }
}

dependencies {
    // NOTE: deliberately NO androidx dependencies – androidx.core >= 1.13 and appcompat >= 1.7
    // require minSdk 21 and would break the KitKat build.
    api(project(":protocol"))
}
