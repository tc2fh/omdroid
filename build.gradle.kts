plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.android.library) apply false
    alias(libs.plugins.kotlin.android) apply false
}

// Force all Android submodules to compile against SDK 35, and pin :termux-x11-app
// to the shared NDK version and arm64-v8a ABI so its Groovy build.gradle stays
// consistent with :app without editing the submodule.
subprojects {
    afterEvaluate {
        val isX11 = path == ":termux-x11-app"
        extensions.findByType<com.android.build.gradle.BaseExtension>()?.apply {
            compileSdkVersion(35)
            if (isX11) {
                ndkVersion = "27.2.12479018"
                defaultConfig.ndk.abiFilters += "arm64-v8a"
            }
        }
    }
}
