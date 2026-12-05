pluginManagement {
    repositories {
        gradlePluginPortal()
        mavenCentral()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google { content { includeGroup("androidx.annotation") } }
        mavenCentral()
        maven("https://jitpack.io") { content { includeGroupByRegex("com\\.github\\..+") } }
    }
    versionCatalogs {
        create("libs") { from(files("../../gradle/libs.versions.toml")) }
    }
}

rootProject.name = "cloudstream-provider-sdk"
