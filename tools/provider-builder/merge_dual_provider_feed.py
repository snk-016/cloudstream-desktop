#!/usr/bin/env python3
"""Merge verified standalone JVM builds into an existing plugins.json offline."""

import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import sys
from tempfile import NamedTemporaryFile
from urllib.parse import unquote, urlsplit
from zipfile import BadZipFile, ZipFile

from generate_desktop_feed import (
    inspect_jar_artifact, read_json, read_package_manifest, read_standalone_catalog,
    validate_internal_name,
)


def artifact_filename(url, suffixes):
    if not isinstance(url, str) or not url or url != url.strip() or any(ord(c) < 32 for c in url):
        raise ValueError("Invalid artifact URL")
    parts = urlsplit(url)
    path = unquote(parts.path)
    if (parts.scheme not in ("", "http", "https") or bool(parts.scheme) != bool(parts.netloc)
            or parts.username is not None or parts.fragment or "\\" in path
            or any(ord(c) < 32 for c in path) or any(p in (".", "..") for p in path.split("/"))):
        raise ValueError("Invalid artifact URL")
    name = validate_internal_name(path.rsplit("/", 1)[-1])
    if not name.lower().endswith(suffixes):
        raise ValueError("Unsupported artifact file extension")
    return name


def digest_value(value):
    match = re.fullmatch(r"(?:(?:sha256|sha-256)[:-])?([0-9a-f]{64})", value, re.IGNORECASE) if isinstance(value, str) else None
    if not match:
        raise ValueError("Missing or malformed SHA-256")
    return match[1].lower()


def positive_integer(value):
    return type(value) is int and 0 < value <= 2**63 - 1


def check_fields(entry):
    name = validate_internal_name(entry["internalName"])
    if not isinstance(entry["name"], str) or not entry["name"].strip():
        raise ValueError(f"{name}: invalid display name")
    if not positive_integer(entry["version"]) or entry["version"] > 2**31 - 1:
        raise ValueError(f"{name}: invalid version")
    for field in ("status", "apiVersion"):
        if field in entry and (type(entry[field]) is not int or not -2**31 <= entry[field] < 2**31):
            raise ValueError(f"{name}: invalid {field}")
    for field in ("authors", "tvTypes"):
        if field in entry and (field != "tvTypes" or entry[field] is not None):
            if not isinstance(entry[field], list) or any(not isinstance(v, str) for v in entry[field]):
                raise ValueError(f"{name}: invalid {field}")
    for field in ("description", "repositoryUrl", "language", "iconUrl"):
        if entry.get(field) is not None and not isinstance(entry[field], str):
            raise ValueError(f"{name}: invalid {field}")
    artifact_filename(entry["url"], (".cs3", ".zip", ".jar"))
    if entry.get("fileHash") is not None:
        digest_value(entry["fileHash"])
    if entry.get("fileSize") is not None and not positive_integer(entry["fileSize"]):
        raise ValueError(f"{name}: invalid fileSize")
    if any(entry.get(key) is not None for key in ("jarUrl", "jarHash", "jarFileSize")):
        artifact_filename(entry.get("jarUrl"), (".jar",))
        digest_value(entry.get("jarHash"))
        if not positive_integer(entry.get("jarFileSize")):
            raise ValueError(f"{name}: invalid jarFileSize")
    return name


def set_integrity(entry, hash_field, size_field, digest, size):
    if entry.get(hash_field) is None:
        entry[hash_field] = f"sha256-{digest}"
    elif digest_value(entry[hash_field]) != digest:
        raise ValueError(f"{entry['internalName']}: {hash_field} checksum mismatch")
    if entry.get(size_field) is None:
        entry[size_field] = size
    elif entry[size_field] != size:
        raise ValueError(f"{entry['internalName']}: {size_field} size mismatch")


def android_integrity(path, provider):
    with path.open("rb") as stream:
        size = os.fstat(stream.fileno()).st_size
        digest = hashlib.file_digest(stream, "sha256").hexdigest()
    with ZipFile(path) as package:
        files = package.namelist()
        if files.count("manifest.json") != 1 or "classes.dex" not in files:
            raise ValueError(f"{path.name}: expected one Android manifest and classes.dex")
        manifest = read_package_manifest(package, package.getinfo("manifest.json"))
        if (type(manifest["version"]) is not int or manifest["version"] != provider["version"]
                or manifest["pluginClassName"] != provider["pluginClass"]):
            raise ValueError(f"{path.name}: Android manifest version or entry-point conflict")
    return digest, size


def verify_results(results, entries):
    by_id = {}
    for result in results["providers"]:
        name = result["internalName"]
        if name in by_id or result["status"] != "verified":
            raise ValueError(f"{name}: release contains a duplicate or unverified provider")
        by_id[name] = result
    if by_id.keys() != entries.keys():
        raise ValueError("Release providers do not match the catalog")
    for name, item in entries.items():
        result = by_id[name]
        if (item["jarName"] != f"{result['buildKey']}.jar" or
                (item["expectedSha256"], item["expectedSize"]) != (result["sha256"], result["size"])):
            raise ValueError(f"{name}: validation report conflicts with the release result")


def merge(manifest, catalog, release, android_dir, jvm_only=(), desktop_subfolder="desktop"):
    if not isinstance(manifest, list):
        raise ValueError("The provider manifest must be a JSON array")
    if not re.fullmatch(r"[A-Za-z0-9_-]+(?:/[A-Za-z0-9_-]+)*", desktop_subfolder):
        raise ValueError("Invalid Desktop subfolder")
    existing = {}
    canonical = {}
    for original in manifest:
        name = check_fields(original)
        key = name.casefold()
        if key in canonical:
            raise ValueError(f"Duplicate provider identity: {name}")
        canonical[key] = name
        existing[name] = dict(original)

    stage = release / "a"
    results = read_json(release / "build-results.json")
    codes = results["gradleExitCodes"]
    if codes != [0, 0] or any(type(code) is not int for code in codes):
        raise ValueError("Provider release contains a failed Gradle build")
    entries = read_standalone_catalog(catalog, stage / "modules")["entries"]
    if (results["catalogUnchanged"] is not True or
            results["catalogSha256"] != hashlib.sha256(catalog.read_bytes()).hexdigest()):
        raise ValueError("Validation release does not match the catalog bytes")
    verify_results(results, entries)
    jvm_only_ids = set(jvm_only)
    if len(jvm_only_ids) != len(jvm_only) or jvm_only_ids - entries.keys():
        raise ValueError("JVM-only identities must be unique and present in the catalog")
    android_files = set()
    for name, provider in sorted(entries.items()):
        jar_name = provider["jarName"]
        jvm = inspect_jar_artifact(stage / "providers" / jar_name, provider)
        url = f"{desktop_subfolder}/{jar_name}"
        if name.casefold() in canonical and name not in existing:
            raise ValueError(f"{name}: canonical identity spelling conflicts with the manifest")
        if name in jvm_only_ids:
            if name not in existing:
                existing[name] = {field: provider[field] for field in (
                    "internalName", "name", "version", "status", "apiVersion", "authors",
                    "description", "repositoryUrl", "tvTypes", "language", "iconUrl",
                )}
                existing[name]["url"] = url
            entry = existing[name]
            if (entry["url"] != url or entry["version"] != provider["version"]
                    or any(entry.get(field) is not None for field in ("jarUrl", "jarHash", "jarFileSize"))):
                raise ValueError(f"{name}: JVM-only output conflicts with an existing entry")
            set_integrity(entry, "fileHash", "fileSize", jvm["sha256"], jvm["size"])
            check_fields(entry)
            continue

        if name not in existing or existing[name]["version"] != provider["version"]:
            raise ValueError(f"{name}: missing Android entry or version conflict")
        entry = existing[name]
        android_name = artifact_filename(entry["url"], (".cs3", ".zip"))
        if android_name.casefold() in android_files:
            raise ValueError(f"{name}: duplicate staged Android artifact filename")
        android_files.add(android_name.casefold())
        digest, size = android_integrity(android_dir / android_name, provider)
        if entry.get("fileHash") is not None and not re.fullmatch(r"sha256-[0-9a-f]{64}", entry["fileHash"]):
            raise ValueError(f"{name}: Android fileHash must use the lowercase sha256- format")
        set_integrity(entry, "fileHash", "fileSize", digest, size)
        if entry.get("jarUrl") not in (None, url):
            raise ValueError(f"{name}: jarUrl conflicts with the generated artifact URL")
        entry["jarUrl"] = url
        set_integrity(entry, "jarHash", "jarFileSize", jvm["sha256"], jvm["size"])
    return list(existing.values())


def write_manifest(output, entries):
    with NamedTemporaryFile(mode="w", dir=output.parent, encoding="utf-8", newline="\n", delete=False) as stream:
        temporary = Path(stream.name)
        try:
            stream.write(json.dumps(entries, indent=4, ensure_ascii=False, allow_nan=False) + "\n")
            stream.close()
            temporary.replace(output)
        finally:
            temporary.unlink(missing_ok=True)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    for name in ("manifest", "catalog", "release", "android-dir", "output"):
        parser.add_argument(f"--{name}", type=Path, required=True)
    parser.add_argument("--jvm-only", action="append", default=[], metavar="INTERNAL_NAME",
                        help="Append a JVM-only entry to a Desktop feed")
    parser.add_argument("--desktop-subfolder", default="desktop")
    args = parser.parse_args()
    try:
        output = merge(read_json(args.manifest), args.catalog, args.release,
                       args.android_dir, args.jvm_only, args.desktop_subfolder)
        write_manifest(args.output, output)
        print(f"Wrote {len(output)} entries to {args.output}")
    except (OSError, ValueError, KeyError, TypeError, BadZipFile) as error:
        print(f"Feed merge failed: {error}", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
