import com.codingfeline.buildkonfig.compiler.FieldSpec
import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.tasks.KotlinJvmCompile

plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.buildkonfig)
    `maven-publish`
}

val desktopHost = project.name == "library"
group = "com.lagradost.api"
version = if (desktopHost) "1.0.1" else "0.1.0"

val librarySources = layout.projectDirectory.dir("../../library/src")
val stageDir = providers.gradleProperty("stageDir")
stageDir.orNull?.let { layout.buildDirectory.set(file(it).resolve("sdk")) }
dependencyLocking {
    lockAllConfigurations()
    lockMode.set(LockMode.STRICT)
}

kotlin {
    jvmToolchain(libs.versions.jdkToolchain.get().toInt())
    jvm()
    // Preserve the host's friend-module visibility and generated JVM names.
    compilerOptions.freeCompilerArgs.add("-Xexpect-actual-classes")
    sourceSets {
        all {
            languageSettings.optIn("com.lagradost.cloudstream3.InternalAPI")
            languageSettings.optIn("com.lagradost.cloudstream3.Prerelease")
        }
        commonMain {
            kotlin.srcDir(librarySources.dir("commonMain/kotlin"))
            resources.srcDir(librarySources.dir("commonMain/resources"))
            dependencies {
                api(libs.nicehttp)
                api("org.jsoup:jsoup:1.22.2")
                api(libs.jackson.module.kotlin)
                api(libs.kotlinx.coroutines.core)
                api(libs.kotlinx.datetime)
                api(libs.kotlinx.serialization.json)
                api(libs.ktor.http)
                api(libs.kotlinx.io.core)
                api("org.jspecify:jspecify:1.0.0")
                implementation(libs.annotation)
                implementation(libs.kotlinx.atomicfu)
                implementation(libs.ksoup)
                implementation(libs.rhino)
                implementation(libs.bundles.cryptography)
            }
        }
        if (desktopHost) {
            commonTest {
                kotlin.srcDir(librarySources.dir("commonTest/kotlin"))
                resources.srcDir(librarySources.dir("commonTest/resources"))
                dependencies {
                    implementation(libs.kotlin.test)
                    implementation(libs.kotlinx.coroutines.test)
                }
            }
            jvmTest {
                dependencies { implementation(libs.junit) }
                kotlin.srcDir(librarySources.dir("jvmTest/kotlin"))
                resources.srcDir(librarySources.dir("jvmTest/resources"))
            }
        }
        val jvmCommonMain by creating {
            dependsOn(commonMain.get())
            kotlin.srcDir(librarySources.dir("jvmCommonMain/kotlin"))
            resources.srcDir(librarySources.dir("jvmCommonMain/resources"))
            dependencies {
                implementation(libs.kotlin.reflect)
                implementation(libs.newpipeextractor)
            }
        }
        jvmMain {
            dependsOn(jvmCommonMain)
            kotlin.srcDir(librarySources.dir("jvmMain/kotlin"))
            resources.srcDir(librarySources.dir("jvmMain/resources"))
        }
    }

    @OptIn(org.jetbrains.kotlin.gradle.dsl.abi.ExperimentalAbiValidation::class)
    abiValidation {
        filters {
            exclude {
                annotatedWith.add("com.lagradost.cloudstream3.Prerelease")
                annotatedWith.add("com.lagradost.cloudstream3.InternalAPI")
            }
        }
    }
}

tasks.withType<KotlinJvmCompile>().configureEach {
    compilerOptions {
        jvmTarget.set(JvmTarget.fromTarget(libs.versions.jvmTarget.get()))
        moduleName.set("CloudStream_library")
    }
}

tasks.withType<Jar>().configureEach {
    isReproducibleFileOrder = true
    isPreserveFileTimestamps = false
    from("../../LICENSE") { into("META-INF") }
}

buildkonfig {
    packageName = "com.lagradost.api"
    exposeObjectWithName = "BuildConfig"
    defaultConfigs {
        buildConfigField(FieldSpec.Type.STRING, "MDL_API_KEY", "null")
        buildConfigField(FieldSpec.Type.STRING, "TRAKT_CLIENT_ID", "null")
    }
}

publishing {
    publications.withType<MavenPublication>().configureEach {
        pom {
            name.set("CloudStream Desktop JVM Provider SDK")
            description.set("Provider API and host JVM compatibility classes for CloudStream Desktop")
            url.set("https://github.com/recloudstream/cloudstream")
            licenses {
                license {
                    name.set("GNU General Public License, Version 3")
                    url.set("https://www.gnu.org/licenses/gpl-3.0.html")
                }
            }
            scm { url.set("https://github.com/recloudstream/cloudstream") }
        }
    }
    repositories {
        maven {
            name = "stage"
            url = uri(providers.gradleProperty("sdkRepository").orElse(
                layout.buildDirectory.dir("repository").map { it.asFile.absolutePath }
            ).get())
            require(url.scheme == "file") { "The SDK repository must be a local path." }
        }
    }
}
