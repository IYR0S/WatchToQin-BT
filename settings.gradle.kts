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
    }
}

rootProject.name = "WatchToQin-BT"

// :protocol – pure Java 8 wire protocol + transfer engine (unit-tested on the JVM)
// :btcore   – Android library (minSdk 19): RFCOMM server/connector, file sinks/sources
// :watch    – Galaxy Watch 7 (Wear OS) app, Kotlin + Compose for Wear OS
// :qin      – Xiaomi QIN S1 (Android 4.4.4 / API 19) app, plain Java + framework Views
include(":protocol", ":btcore", ":watch", ":qin")
