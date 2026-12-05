#!/usr/bin/env bash
set -euo pipefail

cd "$(dirname "${BASH_SOURCE[0]}")/../.."
stage=${1:?Provide an empty output directory}
mkdir -p "$stage"
stage=$(cd "$stage" && pwd)
if [[ -n $(ls -A "$stage") ]]; then
    echo "The SDK verification directory must be empty." >&2
    exit 1
fi

gradle=(./gradlew --no-daemon --no-build-cache --no-configuration-cache --max-workers=3
    -Pkotlin.compiler.execution.strategy=in-process)

for build in a b; do
    output="$stage/$build"
    "${gradle[@]}" -p tools/provider-sdk -PstageDir="$output" \
        checkKotlinAbi publishAllPublicationsToStageRepository
    "${gradle[@]}" -p tools/provider-builder/standalone -PstageDir="$output/builder" \
        -PsdkRepository="$output/sdk/repository" validateProviders :SdkFixture:recordHostClasspath
    python3 tools/provider-builder/generate_desktop_feed.py \
        --catalog tools/provider-builder/standalone/fixture/catalog.json \
        --verified-dir "$output/builder/modules" --artifacts-dir "$output/builder/providers" \
        --output-dir "$output/builder/providers" --relative
    (
        cd "$output"
        find sdk/repository builder/providers sdk/kotlin/abi -type f \
            \( -name '*.jar' -o -name '*.pom' -o -name '*.module' -o -name '*.api' \
               -o -name 'plugins.json' -o -name 'repo.json' \) -print0 |
            sort -z | xargs -0 sha256sum
    ) > "$stage/$build.sha256"
done
diff -u "$stage/a.sha256" "$stage/b.sha256"

for model in pom umbrella; do
    if [[ "$model" == pom ]]; then
        metadata=(-PsdkPomOnly=true)
    else
        metadata=(-PsdkArtifact=cloudstream-provider-sdk)
    fi
    "${gradle[@]}" -p tools/provider-builder/standalone -PstageDir="$stage/$model" \
        -PsdkRepository="$stage/a/sdk/repository" "-PlocksDir=locks/$model" "${metadata[@]}" validateProviders :SdkFixture:recordHostClasspath
    cmp "$stage/a/builder/sdk-classpath.sha256" "$stage/$model/sdk-classpath.sha256"
    cmp "$stage/a/builder/providers/SdkFixture.jar" "$stage/$model/providers/SdkFixture.jar"
done
