import groovy.json.JsonOutput
import groovy.json.JsonSlurper
import org.jetbrains.kotlin.gradle.dsl.KotlinJvmProjectExtension
import java.security.MessageDigest

plugins {
    alias(libs.plugins.kotlin.jvm) apply false
}

val catalogFile = file(providers.gradleProperty("catalog").getOrElse("fixture/catalog.json"))
val catalog = JsonSlurper().parse(catalogFile) as Map<*, *>
val providersByKey = (catalog["providers"] as List<*>).map { it as Map<*, *> }
    .associateBy { it["buildKey"] ?: it["internalName"] }
val stageDir = file(providers.gradleProperty("stageDir").getOrElse("build"))
val sourceRoot = providers.gradleProperty("sourceRoot").orNull?.let(::file) ?: catalogFile.parentFile
val locksDir = file(providers.gradleProperty("locksDir").getOrElse("locks"))
val sdkArtifact = providers.gradleProperty("sdkArtifact").getOrElse("cloudstream-provider-sdk-jvm")
require(sdkArtifact in setOf("cloudstream-provider-sdk-jvm", "cloudstream-provider-sdk"))
val sdk = "com.lagradost.api:$sdkArtifact:0.1.0"
val javaVersion = libs.versions.jdkToolchain.get().toInt()
val allValidations = tasks.register("validateProviders")

subprojects {
    val buildKey = name
    val entry = providersByKey.getValue(buildKey)
    val providerId = entry["internalName"] as String
    apply(plugin = "org.jetbrains.kotlin.jvm")
    layout.buildDirectory.set(stageDir.resolve("modules/$name"))
    dependencyLocking {
        lockAllConfigurations()
        lockMode.set(LockMode.STRICT)
        lockFile.set(locksDir.resolve("$name.lockfile"))
    }

    val originalSource = sourceRoot.resolve(entry["sourceDir"] as String).canonicalFile
    require(originalSource.toPath().startsWith(sourceRoot.canonicalFile.toPath())) {
        "$name: sourceDir must be inside the source root"
    }
    val sourceDir = originalSource.resolve("src/main/kotlin")
    require(sourceDir.isDirectory) { "$name: missing Kotlin source directory $sourceDir" }
    val revision = entry["revision"] as? String
    val displayName = entry["name"] as String
    val pluginClass = entry["pluginClass"] as String
    require(displayName.isNotBlank() && pluginClass.isNotBlank()) { "$providerId: missing name or pluginClass" }
    val pluginVersion = entry["version"] as Int
    require(pluginVersion > 0) { "$name: version must be a positive integer" }
    val report = layout.buildDirectory.file("verified.properties")
    val checkSource = tasks.register("verifyProviderSource") {
        doLast {
            val previousReport = report.get().asFile
            check(!previousReport.exists() || previousReport.delete()) {
                "$providerId: could not invalidate the previous validation report"
            }
            if (revision != null) {
                require(Regex("[a-f0-9]{40}").matches(revision)) { "$providerId: use a full source commit SHA" }
                fun git(vararg args: String): String {
                    val process = ProcessBuilder(listOf("git", "-C", originalSource.path) + args)
                        .redirectErrorStream(true).start()
                    val output = process.inputStream.bufferedReader().use { it.readText().trim() }
                    check(process.waitFor() == 0) { "$providerId: git verification failed: $output" }
                    return output
                }
                check(git("rev-parse", "HEAD") == revision) { "$providerId: checkout differs from pinned revision $revision" }
                check(git("status", "--porcelain", "--untracked-files=all", "--ignored", "--",
                    "src/main/kotlin", "src/main/resources").isEmpty()) {
                    "$providerId: pinned provider source has local changes"
                }
            } else {
                check(originalSource.toPath().startsWith(rootProject.projectDir.canonicalFile.toPath())) {
                    "$providerId: external provider source requires a pinned revision"
                }
            }
        }
    }

    configure<KotlinJvmProjectExtension> {
        jvmToolchain(javaVersion)
        sourceSets.named("main") { kotlin.srcDir(sourceDir) }
    }
    tasks.named("compileKotlin") { dependsOn(checkSource) }

    val hostDependencyScope = configurations.dependencyScope("providerHostDependencies")
    configurations.named("compileOnly") { extendsFrom(hostDependencyScope.get()) }
    val hostRuntime = configurations.resolvable("providerHostRuntime") {
        extendsFrom(hostDependencyScope.get())
        attributes {
            attribute(Usage.USAGE_ATTRIBUTE, objects.named(Usage.JAVA_RUNTIME))
        }
    }
    dependencies {
        add(hostDependencyScope.name, sdk)
        val hostDependencies = entry["hostDependencies"] as? List<*> ?: emptyList<String>()
        for (dependency in hostDependencies) {
            require(dependency is String && Regex("[\\w.-]+:[\\w.-]+:(?:v?[0-9][0-9A-Za-z._-]*|[a-f0-9]{7,40})").matches(dependency)
                && !dependency.endsWith("-SNAPSHOT", ignoreCase = true)) {
                "$name: hostDependencies must use fixed Maven versions"
            }
            add(hostDependencyScope.name, dependency)
        }
    }

    if (providerId == "SdkFixture" && entry["revision"] == null) {
        tasks.register("recordHostClasspath") {
            val compile = configurations.named("compileClasspath")
            val runtime = hostRuntime
            val report = stageDir.resolve("sdk-classpath.sha256")
            inputs.files(compile, runtime)
            outputs.file(report)
            doLast {
                report.printWriter().use { writer ->
                    for ((scope, classpath) in listOf("compile" to compile, "runtime" to runtime)) {
                        for (artifact in classpath.get().files.sortedBy { it.name }) {
                            val digest = MessageDigest.getInstance("SHA-256").digest(artifact.readBytes())
                            writer.println("$scope ${digest.toHexString()} ${artifact.name}")
                        }
                    }
                }
            }
        }
    }

    val manifest = layout.buildDirectory.file("generated/manifest.json")
    val manifestText = JsonOutput.prettyPrint(JsonOutput.toJson(linkedMapOf(
        "name" to displayName, "pluginClassName" to pluginClass,
        "version" to pluginVersion, "requiresResources" to false,
    ))) + "\n"
    val generateManifest = tasks.register("generateProviderManifest") {
        inputs.property("metadata", manifestText)
        outputs.file(manifest)
        doLast {
            val file = manifest.get().asFile
            file.parentFile.mkdirs()
            file.writeText(manifestText)
        }
    }
    tasks.named<ProcessResources>("processResources") {
        from(originalSource.resolve("src/main/resources")) { exclude("manifest.json") }
        from(generateManifest)
    }

    val jar = tasks.named<Jar>("jar") {
        archiveFileName.set("$buildKey.jar")
        destinationDirectory.set(stageDir.resolve("providers"))
        isPreserveFileTimestamps = false
        isReproducibleFileOrder = true
        duplicatesStrategy = DuplicatesStrategy.FAIL
    }
    val launcher = extensions.getByType<JavaToolchainService>().launcherFor {
        languageVersion.set(JavaLanguageVersion.of(javaVersion))
    }
    val validator = rootProject.file("ValidateProvider.java")
    val verifyJar = tasks.register<JavaExec>("validateProvider") {
        dependsOn(jar)
        javaLauncher.set(launcher)
        classpath = hostRuntime.get()
        mainClass.set(validator.absolutePath)
        args(jar.flatMap { it.archiveFile }.get().asFile.absolutePath, pluginClass)
        val checkedJar = jar.flatMap { it.archiveFile }
        outputs.file(report)
        inputs.file(checkedJar)
        inputs.file(validator)
        inputs.property("pluginClass", pluginClass)
        doLast {
            val artifact = checkedJar.get().asFile
            val sha256 = MessageDigest.getInstance("SHA-256").digest(artifact.readBytes()).toHexString()
            report.get().asFile.writeText("sha256=$sha256\nsize=${artifact.length()}\n")
        }
    }
    allValidations.configure { dependsOn(verifyJar) }
}
