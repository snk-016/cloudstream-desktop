#!/usr/bin/env python3
"""Run two clean standalone builds and report each provider's release readiness."""

import argparse
import hashlib
import json
from pathlib import Path
import subprocess
import sys

from generate_desktop_feed import catalog_build_keys, inspect_jar_artifact, read_json, read_validation_report


def build(args):
    catalog_digest = hashlib.sha256(args.catalog.read_bytes()).hexdigest()
    providers = list(catalog_build_keys(read_json(args.catalog)))
    output = args.output.resolve()
    output.mkdir()
    root = Path(__file__).resolve().parents[2]
    command = [
        str(root / "gradlew"), "-p", str(root / "tools/provider-builder/standalone"),
        "--no-daemon", "--no-build-cache", "--no-configuration-cache", "--continue",
        "--max-workers=3", "-Pkotlin.compiler.execution.strategy=in-process",
        f"-Pcatalog={args.catalog.resolve()}", f"-PsourceRoot={args.source_root.resolve()}",
        f"-PlocksDir={args.locks_dir.resolve()}", f"-PsdkRepository={args.sdk_repository.resolve()}",
    ]
    if args.offline:
        command.append("--offline")

    stages = [output / run for run in ("a", "b")]
    exit_codes = []
    for stage in stages:
        exit_codes.append(subprocess.run(
            command + [f"-PstageDir={stage}", "validateProviders"], check=False,
        ).returncode)

    results = []
    for item, name, key in providers:
        result = {"internalName": name, "buildKey": key, "status": "failed"}
        try:
            fingerprints = []
            for stage in stages:
                digest, size = read_validation_report(stage / "modules" / key / "verified.properties")
                inspect_jar_artifact(stage / "providers" / f"{key}.jar", {
                    **item, "expectedSha256": digest, "expectedSize": size,
                })
                fingerprints.append((digest, size))
            if fingerprints[0] != fingerprints[1]:
                raise ValueError("JARs differ between clean builds")
            result.update(status="verified", sha256=digest, size=size)
        except (OSError, ValueError, KeyError, TypeError) as error:
            result["reason"] = str(error)
        results.append(result)
        print(f"{name} [{key}]: {result['status']}", flush=True)

    unchanged_catalog = hashlib.sha256(args.catalog.read_bytes()).hexdigest() == catalog_digest
    (output / "build-results.json").write_text(
        json.dumps({"catalogSha256": catalog_digest, "gradleExitCodes": exit_codes,
                    "catalogUnchanged": unchanged_catalog, "providers": results}, indent=2) + "\n",
        encoding="utf-8",
    )
    return 1 if not unchanged_catalog or any(exit_codes) or any(row["status"] != "verified" for row in results) else 0


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    for name in ("catalog", "source-root", "locks-dir", "sdk-repository", "output"):
        parser.add_argument(f"--{name}", type=Path, required=True)
    parser.add_argument("--offline", action="store_true")
    try:
        return build(parser.parse_args())
    except (OSError, ValueError, KeyError, TypeError) as error:
        print(f"Provider build failed: {error}", file=sys.stderr)
        return 1


if __name__ == "__main__":
    sys.exit(main())
