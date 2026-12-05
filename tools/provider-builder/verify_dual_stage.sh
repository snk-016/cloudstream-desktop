#!/usr/bin/env bash
set -euo pipefail

if (( $# < 2 || $# > 3 )) || [[ ${3:-} != "" && ${3:-} != "--offline" ]]; then
  echo "Usage: bash $0 <new-output-directory> <verified-sdk-repository> [--offline]" >&2
  exit 2
fi

builder=$(cd -- "$(dirname -- "$0")" && pwd)
checkout=$(cd -- "$builder/../.." && pwd)
sdk=$(cd -- "$2" && pwd)
mkdir -- "$1"
stage=$(cd -- "$1" && pwd)
offline=()
if [[ ${3:-} == "--offline" ]]; then offline+=(--offline); fi
export PYTHONDONTWRITEBYTECODE=1

python3 "$builder/test_dual_provider_feed.py" --root "$stage" --prepare
mkdir "$stage/locks"
for key in SdkFixture SdkFixtureJvm; do
  cp "$builder/standalone/locks/SdkFixture.lockfile" "$stage/locks/$key.lockfile"
done
python3 "$builder/build_provider_release.py" "${offline[@]}" --catalog "$stage/catalog.json" \
  --source-root "$builder/standalone/fixture" --locks-dir "$stage/locks" \
  --sdk-repository "$sdk" --output "$stage/release"
python3 "$builder/test_dual_provider_feed.py" --root "$stage" --release "$stage/release"

mkdir -p "$stage/feed/desktop"
python3 "$builder/merge_dual_provider_feed.py" --manifest "$stage/android/plugins.json" \
  --catalog "$stage/catalog.json" --release "$stage/release" --android-dir "$stage/android" \
  --jvm-only "SDK fixture JVM" --output "$stage/feed/plugins.json"
cp "$stage/android/"*.cs3 "$stage/feed/"
cp "$stage/release/a/providers/"*.jar "$stage/feed/desktop/"
printf '%s\n' '{"name":"Local dual-platform fixtures","manifestVersion":1,"pluginLists":["plugins.json"]}' > "$stage/feed/repo.json"
(
  cd "$stage/feed"
  sha256sum android.cs3 dual.cs3 desktop/SdkFixture.jar desktop/SdkFixtureJvm.jar plugins.json repo.json > SHA256SUMS
  sha256sum --check SHA256SUMS
)

# Use an isolated copy of the tooling for the disposable fixture with invalid Kotlin.
broken="$stage/broken-project"
standalone="$broken/tools/provider-builder/standalone"
mkdir -p "$standalone/fixture/src/main/kotlin" "$broken/gradle/wrapper"
cp "$checkout/gradlew" "$broken/"
cp "$checkout/gradle/libs.versions.toml" "$broken/gradle/"
cp "$checkout/gradle/wrapper/"* "$broken/gradle/wrapper/"
cp "$builder/build_provider_release.py" "$builder/generate_desktop_feed.py" "$broken/tools/provider-builder/"
cp "$builder/standalone/"{build.gradle.kts,settings.gradle.kts,settings-gradle.lockfile,ValidateProvider.java} "$standalone/"
cp "$builder/standalone/fixture/catalog.json" "$standalone/fixture/"
printf '%s\n' 'fun invalidFixture() = unresolvedFixtureSymbol()' > "$standalone/fixture/src/main/kotlin/Broken.kt"
if python3 "$broken/tools/provider-builder/build_provider_release.py" "${offline[@]}" \
    --catalog "$standalone/fixture/catalog.json" --source-root "$standalone/fixture" \
    --locks-dir "$stage/locks" --sdk-repository "$sdk" --output "$stage/broken-release" \
    > "$stage/failed-compile.log" 2>&1; then
  echo "Expected the synthetic fixture to fail compilation" >&2
  exit 1
fi
if [[ $(grep -c 'Unresolved reference.*unresolvedFixtureSymbol' "$stage/failed-compile.log") != 2 ]]; then
  cat "$stage/failed-compile.log" >&2
  exit 1
fi
if python3 "$builder/merge_dual_provider_feed.py" --manifest "$stage/android/plugins.json" \
    --catalog "$standalone/fixture/catalog.json" --release "$stage/broken-release" \
    --android-dir "$stage/android" --output "$stage/rejected.json"; then
  echo "Expected the merge to reject the failed release" >&2
  exit 1
fi
test ! -e "$stage/rejected.json"
test ! -e "$stage/broken-release/a/modules/SdkFixture/verified.properties"
test ! -e "$stage/broken-release/b/modules/SdkFixture/verified.properties"
echo "Invalid Kotlin failed both builds and produced no merge output."
