pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

plugins {
    // Auto-provision the pinned toolchain vendor (see the jvmToolchain blocks in the
    // modules) so a machine without that JDK installed — e.g. a Homebrew-only setup —
    // gets the right build instead of silently using whatever JDK 21 is on PATH.
    id("org.gradle.toolchains.foojay-resolver-convention") version "1.0.0"
}

dependencyResolutionManagement {
    repositories {
        google()
        mavenCentral()
        maven("https://dl.frostwire.com/maven") { name = "frostwire" }
    }
}
rootProject.name = "SurgeMusic"
include(":core", ":cli", ":composeApp", ":app-android")
