# CloudStream JVM provider API

The root build compiles this directory as the `:library` project through the shared [SDK build definition](../tools/provider-sdk/build.gradle.kts). `commonMain`, `jvmCommonMain` and `jvmMain` provide the provider API, shared implementation and JVM compatibility classes.

The independent SDK owns the [ABI baseline](../tools/provider-sdk/api/cloudstream-provider-sdk.api). Run `./gradlew -p tools/provider-sdk checkKotlinAbi` with JDK 17. Existing JVM provider binaries depend on these namespaces and signatures.
