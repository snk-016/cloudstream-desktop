import groovy.json.JsonSlurper

pluginManagement {
    repositories {
        gradlePluginPortal()
        mavenCentral()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    val sdkRepository = providers.gradleProperty("sdkRepository").orNull
        ?: "../../provider-sdk/build/repository"
    val pomOnly = providers.gradleProperty("sdkPomOnly").map(String::toBoolean).getOrElse(false)
    repositories {
        exclusiveContent {
            forRepository {
                maven {
                    url = uri(file(sdkRepository))
                    if (pomOnly) metadataSources {
                        mavenPom()
                        ignoreGradleMetadataRedirection()
                    }
                }
            }
            filter { includeGroup("com.lagradost.api") }
        }
        google { content { includeGroup("androidx.annotation") } }
        mavenCentral()
        maven("https://jitpack.io") { content { includeGroupByRegex("com\\.github\\..+") } }
    }
    versionCatalogs {
        create("libs") { from(files("../../../gradle/libs.versions.toml")) }
    }
}

rootProject.name = "cloudstream-jvm-provider-builder"

val catalogFile = file(providers.gradleProperty("catalog").getOrElse("fixture/catalog.json"))
val catalog = JsonSlurper().parse(catalogFile) as Map<*, *>
val stageDir = file(providers.gradleProperty("stageDir").getOrElse("build"))
val identities = mutableSetOf<String>()
val buildKeys = mutableSetOf<String>()
val reservedDevice = Regex("(?i)(CON|PRN|AUX|NUL|COM[1-9]|LPT[1-9])")
for (item in catalog["providers"] as List<*>) {
    val provider = item as Map<*, *>
    val name = provider["internalName"] as? String ?: error("Provider is missing internalName")
    require(name.isNotBlank() && name == name.trim() && !name.endsWith('.') && ".." !in name &&
        name.none { it in "<>:\"/\\|?*" || it.code < 32 } &&
        !reservedDevice.matches(name.substringBefore('.'))) {
        "Invalid provider internalName '$name'"
    }
    val key = (provider["buildKey"] ?: name) as? String ?: error("$name: buildKey must be a string")
    require(Regex("[A-Za-z0-9][A-Za-z0-9_.-]*").matches(key) && ".." !in key && !key.endsWith('.') &&
        !reservedDevice.matches(key.substringBefore('.'))) {
        "$name: invalid buildKey '$key'"
    }
    require(identities.add(name.lowercase())) { "Duplicate provider internalName '$name'" }
    require(buildKeys.add(key.lowercase())) { "Duplicate provider buildKey '$key'" }
    include(key)
    project(":$key").projectDir = stageDir.resolve("projects/$key").apply { mkdirs() }
}
require(identities.isNotEmpty()) { "The provider catalog is empty." }
