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

rootProject.name = "Phoshdroid"

include(":app")

// Termux:X11 shell-loader stub (compile-only dep of termux-x11-app)
include(":shell-loader:stub")
project(":shell-loader:stub").projectDir = file("termux-x11/shell-loader/stub")

// Termux:X11 X server (in-process Xlorie)
include(":termux-x11-app")
project(":termux-x11-app").projectDir = file("termux-x11/app")
