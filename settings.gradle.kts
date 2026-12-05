pluginManagement {
    repositories {
        gradlePluginPortal()
        mavenCentral()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google { content { includeGroupByRegex("androidx\\..+") } }
        mavenCentral()
        maven("https://jitpack.io") { content { includeGroupByRegex("com\\.github\\..+") } }
    }
}

rootProject.name = "CloudStream"
include(":library", ":shared", ":desktopApp")
// Use the SDK build to compile the provider API from library/src for the host.
project(":library").projectDir = file("tools/provider-sdk")
