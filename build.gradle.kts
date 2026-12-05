import org.gradle.api.tasks.testing.Test
import java.util.Locale

plugins {
    alias(libs.plugins.kotlin.multiplatform) apply false
    alias(libs.plugins.kotlin.serialization) apply false
    alias(libs.plugins.compose.compiler) apply false
    alias(libs.plugins.compose.multiplatform) apply false
    alias(libs.plugins.buildkonfig) apply false
}

val os = System.getProperty("os.name").lowercase(Locale.ROOT)
val platform = when {
    os.startsWith("windows") -> "windows"
    os == "linux" -> "linux"
    else -> error("The independent Desktop build supports Windows and Linux.")
}
require(System.getProperty("os.arch") in setOf("amd64", "x86_64")) {
    "The independent Desktop build requires an x64 JDK."
}
require(JavaVersion.current() == JavaVersion.VERSION_17) {
    "Run the independent Desktop build with JDK 17."
}

val regressionPatterns = mapOf(
    "library" to listOf(
        "com.lagradost.cloudstream3.network.*",
        "android.webkit.*",
        "*DailymotionTest",
        "*EpisodeDateTest"
    ),
    "shared" to listOf(
        "*ProgressivePlaybackRelayTest",
        "*PlaybackCookieResolutionTest",
        "*ExternalPlayerSessionPropagationTest",
        "*ExternalPlayerManagerTest",
        "*DashManifestSessionTest",
        "*MpvIpcClientTest",
        "*DesktopDownloadEngineTest",
        "*DesktopDownloadQueueManagerTest",
        "*RepositoryLifecycleTest",
        "*DynamicRepositoryLifecycleTest",
        "*DesktopProviderSettingsTest",
        "*DesktopOAuthTest",
        "*SecurityP0FixTest",
        "*CompatibilityDetectionTest",
        "*DesktopLifecycleRegressionTest.testRepeatedRapidAcquisitionCycles"
    )
)

val desktopBuildDir = layout.buildDirectory.dir(platform)
subprojects {
    val module = name
    layout.buildDirectory.set(desktopBuildDir.map { it.dir(module) })

    dependencyLocking {
        lockAllConfigurations()
        lockMode.set(LockMode.STRICT)
        lockFile.set(rootProject.layout.projectDirectory.file("tools/desktop/locks/$platform-$module.lockfile"))
    }

    tasks.withType<Test>().matching { it.name == "jvmTest" }.configureEach {
        regressionPatterns[module]?.forEach { filter.includeTestsMatching(it) }
        if (platform == "windows" && module == "library") {
            // The vault regression tests use the same native DPAPI bridge as the packaged app.
            dependsOn(":desktopApp:buildWebView2Bridge")
            val bridge = desktopBuildDir.map { it.file("desktopApp/native/webview2/CloudStreamWebViewBridge.exe") }
            systemProperty("cloudstream.webview2.bridge", bridge.get().asFile.absolutePath)
            inputs.files(bridge.map { it.asFile.parentFile })
        }
        val profile = layout.buildDirectory.dir("test-profile").get().asFile
        systemProperty("user.home", profile.resolve("home").absolutePath)
        environment("APPDATA", profile.resolve("roaming").absolutePath)
        environment("LOCALAPPDATA", profile.resolve("local").absolutePath)
        environment("XDG_DATA_HOME", profile.resolve("data").absolutePath)
        environment("XDG_CONFIG_HOME", profile.resolve("config").absolutePath)
        environment("XDG_CACHE_HOME", profile.resolve("cache").absolutePath)
    }

    tasks.withType<AbstractArchiveTask>().configureEach {
        isReproducibleFileOrder = true
        isPreserveFileTimestamps = false
    }
}


tasks.register("verifyDesktop") {
    group = "verification"
    description = "Build the portable image and run isolated Desktop JVM regressions."
    dependsOn(":desktopApp:createDistributable", ":library:jvmTest", ":shared:jvmTest", ":desktopApp:jvmTest")
}
