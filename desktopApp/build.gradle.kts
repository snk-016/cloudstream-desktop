import org.jetbrains.compose.desktop.application.tasks.AbstractJPackageTask
import org.gradle.api.artifacts.component.ModuleComponentIdentifier
import org.gradle.api.artifacts.component.ProjectComponentIdentifier
import org.gradle.jvm.tasks.Jar

plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.compose.multiplatform)
    alias(libs.plugins.compose.compiler)
    alias(libs.plugins.kotlin.serialization)
}

val desktopVersion = providers.gradleProperty("desktopVersion").get()
val installation = providers.gradleProperty("desktopInstallType").orElse("portable").get()
require(installation in setOf("portable", "msi"))
val identity = tasks.register("desktopIdentity") {
    val output = layout.buildDirectory.dir("generated/identity")
    inputs.property("version", desktopVersion)
    inputs.property("installation", installation)
    outputs.dir(output)
    doLast {
        val file = output.get().file("desktop-identity.properties").asFile
        file.parentFile.mkdirs()
        file.writeText("version=$desktopVersion\ninstallation=$installation\n")
    }
}
tasks.matching { it.name in setOf("packageMsi", "packageReleaseMsi") }.configureEach {
    doFirst { require(installation == "msi") { "Build MSI with -PdesktopInstallType=msi" } }
}

val windowsHost = System.getProperty("os.name").startsWith("Windows", ignoreCase = true)

kotlin {
    jvm {}
    sourceSets {
        all {
            languageSettings {
                optIn("com.lagradost.cloudstream3.InternalAPI")
                optIn("com.lagradost.cloudstream3.Prerelease")
            }
        }
        jvmMain { resources.srcDir(identity) }
        jvmMain.dependencies {
            implementation(libs.bundles.compose)
            implementation(libs.kotlinx.coroutines.core)
            implementation(libs.kotlinx.coroutines.swing)
            implementation(libs.kotlinx.collections.immutable)
            implementation(libs.kotlinx.serialization.json)
            implementation(compose.desktop.currentOs) {
                // compose.desktop.currentOs imports the wrong material 2, so we exclude it
                exclude(group = "org.jetbrains.compose.material", module = "material")
            }
            implementation(project(":shared"))
            implementation(project(":library"))
        }
        jvmTest.dependencies {
            implementation(libs.kotlin.test)
            implementation(libs.junit)
        }
    }
}

// java.lang.System::load has been called by org.jetbrains.skiko.LibraryLoader in an unnamed module
tasks.withType<JavaExec> {
    jvmArgs("--enable-native-access=ALL-UNNAMED")
}

tasks.register("copyRuntimeLibs") {
    dependsOn("jvmJar")

    val jvmRuntimeClasspath = configurations.getByName("jvmRuntimeClasspath")
    val jvmJarTask = tasks.named<Jar>("jvmJar")
    val mainJar = jvmJarTask.flatMap { it.archiveFile }
    val artifactsProvider = jvmRuntimeClasspath.incoming.artifacts.resolvedArtifacts
    val outputDir = layout.buildDirectory.dir("runtime-libs")

    inputs.file(mainJar)
    inputs.files(jvmRuntimeClasspath)
    outputs.dir(outputDir)

    doLast {
        val destDir = outputDir.get().asFile
        destDir.deleteRecursively()
        destDir.mkdirs()

        // Copy main application JAR, keeping the canonical name expected by jpackage
        val mainJarFile = mainJar.get().asFile
        mainJarFile.copyTo(File(destDir, mainJarFile.name), overwrite = true)

        // Copy all runtime dependencies using group-prefixed names to eliminate any collision
        for (artifact in artifactsProvider.get()) {
            val file = artifact.file
            val id = artifact.id.componentIdentifier
            val targetName = when (id) {
                is ModuleComponentIdentifier -> {
                    if (id.group.isNotEmpty()) {
                        "${id.group}_${file.name}"
                    } else {
                        file.name
                    }
                }
                is ProjectComponentIdentifier -> file.name
                else -> file.name
            }
            file.copyTo(File(destDir, targetName), overwrite = true)
        }
    }
}


val checkout = rootProject.layout.projectDirectory
val resources = layout.buildDirectory.dir("portable-resources")
val preparePortableResources = tasks.register<Sync>("preparePortableResources") {
    into(resources)
    from(checkout.file("LICENSE")) { into("common") }
    from(checkout.file("tools/release/SOURCE-ACCESS.md")) { into("common") }
    from(checkout.file("THIRD_PARTY_NOTICES.md")) { into("common/licenses") }
    from(checkout.file("tools/release/Temurin-NOTICE.txt")) { into("common/licenses") }
    if (windowsHost) {
        from(checkout.file("tools/release/PLAYER-NOTICES.md")) { into("common") }
        from(checkout.dir("tools/release/native-licenses")) { into("common/native-licenses") }
    }
    from(checkout.file("shared/src/commonMain/kotlin/com/lagradost/cloudstream4/compose/colorpicker/LICENSE")) {
        into("common/licenses")
        rename { "colorpicker-MIT.txt" }
    }
    from(checkout.file("shared/src/commonMain/kotlin/com/mihon/LICENSE")) {
        into("common/licenses")
        rename { "mihon-Apache-2.0.txt" }
    }
}
tasks.withType<AbstractJPackageTask>().configureEach {
    dependsOn(preparePortableResources)
    inputs.dir(resources)
    if (windowsHost) {
        // Compose checks this directory even for app images, which need no WiX.
        wixToolsetDir.convention(resources)
    }
}
if (windowsHost) {
    val source = checkout.dir("tools/webview2-sdk")
    val output = layout.buildDirectory.dir("native/webview2")
    val sdkPackage = providers.gradleProperty("webView2SdkPackage").map { rootProject.file(it) }
    val buildBridge = tasks.register<Exec>("buildWebView2Bridge") {
        val script = source.file("Build-CloudStreamWebViewBridge.ps1")
        inputs.files(script, source.file("CloudStreamWebViewBridge.cs"))
        inputs.files(sdkPackage).optional()
        outputs.dir(output)
        commandLine("powershell.exe", "-NoProfile", "-NonInteractive", "-ExecutionPolicy", "Bypass",
            "-File", script.asFile.absolutePath, "-OutputDirectory", output.get().asFile.absolutePath)
        sdkPackage.orNull?.let { args("-SdkPackage", it.absolutePath) }
    }
    preparePortableResources.configure {
        from(buildBridge) { into("windows-x64/webview2") }
    }
}
// The Compose resource collector reads appResourcesRootDir before invoking jpackage.
tasks.matching { it.name == "prepareAppResources" }.configureEach {
    dependsOn(preparePortableResources)
}

compose.desktop {
    application {
        mainClass = "com.lagradost.cloudstream4.MainKt"
        nativeDistributions {
            modules("jdk.httpserver", "java.net.http", "jdk.crypto.ec", "jdk.unsupported")
            appResourcesRootDir.set(layout.buildDirectory.dir("portable-resources"))
            packageName = "CloudStream"
            packageVersion = desktopVersion

            val iconsRoot = project.file("src/desktop-icons")
            windows {
                iconFile.set(iconsRoot.resolve("icon-windows.ico"))
            }
            linux {
                iconFile.set(iconsRoot.resolve("icon-linux.png"))
            }
        }
    }
}
