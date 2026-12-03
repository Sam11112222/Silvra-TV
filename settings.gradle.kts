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
rootProject.name = "SilvraTV"
include(":app", ":core")
// Shared Kotlin library of the minSdk-28 apps (PROJECT_SPEC §0): SMB/AList, scanning, config file, players, protocol.
project(":core").projectDir = file("silvra-core")
