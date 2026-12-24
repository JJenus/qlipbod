pluginManagement {
    repositories {
        gradlePluginPortal()
        mavenCentral()
        google()
    }
}

dependencyResolutionManagement {
    repositories {
        google()
        mavenCentral()
    }
}

rootProject.name = "qlipbod"

include(":sync-core")
include(":linux-app")

// Android app is gated: it needs Android SDK/AGP. Keep JVM/CI builds green when absent.
val hasAndroidSdk = providers.environmentVariable("ANDROID_HOME").orNull != null
    || providers.environmentVariable("ANDROID_SDK_ROOT").orNull != null
    || file("local.properties").exists()
if (hasAndroidSdk) {
    include(":android-app")
}
