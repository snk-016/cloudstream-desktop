#!/usr/bin/env python3
"""
CloudStream Desktop Dynamic Repository Feed Generator
Phase 8.4: Automated, reproducible, and deterministic manifest generation for CloudStream Desktop JVM extensions.

Generates repo.json and plugins.json feeds adhering to the authentic CloudStream repository specification
and DesktopRepositoryManager compatibility contracts.
"""

import sys
import json
import hashlib
import zipfile
import argparse
import re
from pathlib import Path
from typing import Dict, Optional, Any

def validate_internal_name(internal_name: str) -> str:
    r"""
    Enforces DesktopRepositoryManager.validateInternalName safety rules:
    - Non-blank
    - No leading/trailing spaces or trailing period
    - No path separators (/ or \) or traversal (..)
    - Not an absolute path
    - No Windows reserved characters (< > : " | ? *)
    - No Windows reserved device names (CON, PRN, AUX, NUL, COM1..9, LPT1..9)
    """
    if not isinstance(internal_name, str) or not internal_name.strip():
        raise ValueError("Plugin internalName cannot be blank.")
    if internal_name != internal_name.strip() or internal_name.endswith(" ") or internal_name.endswith("."):
        raise ValueError(f"Plugin internalName '{internal_name}' cannot have leading/trailing whitespace or end with a period.")
    
    trimmed = internal_name.strip()
    if "/" in trimmed or "\\" in trimmed or ".." in trimmed:
        raise ValueError(f"Plugin internalName '{internal_name}' contains forbidden path separators or traversal sequences.")
    
    if trimmed.startswith("/") or trimmed.startswith("\\") or (len(trimmed) >= 2 and trimmed[1] == ":"):
        raise ValueError(f"Plugin internalName '{internal_name}' cannot be an absolute path.")
    
    illegal_chars = set('<>:"/\\|?*\0')
    if any(c in illegal_chars or ord(c) < 32 for c in trimmed):
        raise ValueError(f"Plugin internalName '{internal_name}' contains invalid filename characters.")
    
    base_upper = trimmed.split(".")[0].upper()
    reserved_names = {
        "CON", "PRN", "AUX", "NUL",
        "COM1", "COM2", "COM3", "COM4", "COM5", "COM6", "COM7", "COM8", "COM9",
        "LPT1", "LPT2", "LPT3", "LPT4", "LPT5", "LPT6", "LPT7", "LPT8", "LPT9"
    }
    if base_upper in reserved_names:
        raise ValueError(f"Plugin internalName '{internal_name}' is a reserved device name.")
    
    return trimmed

def inspect_jar_artifact(jar_path: Path, expected: Dict[str, Any]) -> Dict[str, Any]:
    """
    Performs deep validation of a JVM JAR artifact:
    - ZIP file validity
    - manifest.json content (name, pluginClassName, version)
    - Presence of target JVM .class bytecode
    - Strict absence of Android Dalvik DEX bytecode (classes.dex)
    - SHA-256 hash calculation and match against baseline
    - Byte size calculation and match against baseline
    """
    if not jar_path.exists():
        raise FileNotFoundError(f"Missing required artifact: {jar_path}")

    # File size and SHA-256 calculation
    actual_size = jar_path.stat().st_size
    hasher = hashlib.sha256()
    with open(jar_path, "rb") as f:
        while chunk := f.read(65536):
            hasher.update(chunk)
    actual_hash = hasher.hexdigest().lower()

    if actual_size != expected["expectedSize"]:
        raise ValueError(
            f"Size mismatch for {expected['internalName']}: expected {expected['expectedSize']} B, got {actual_size} B"
        )
    if actual_hash != expected["expectedSha256"].lower():
        raise ValueError(
            f"SHA-256 mismatch for {expected['internalName']}: expected {expected['expectedSha256']}, got {actual_hash}"
        )

    # Inspect JAR entries
    manifest_data = None
    class_count = 0
    dex_found = False
    target_class_found = False
    expected_class_path = expected["pluginClass"].replace(".", "/") + ".class"

    try:
        with zipfile.ZipFile(jar_path, "r") as zf:
            for info in zf.infolist():
                name = info.filename
                if name == "manifest.json":
                    if manifest_data is not None:
                        raise ValueError("Duplicate manifest.json")
                    manifest_data = read_package_manifest(zf, info)
                elif name.endswith(".class"):
                    class_count += 1
                    if name == expected_class_path:
                        target_class_found = True
                elif name.endswith(".dex"):
                    dex_found = True
    except Exception as e:
        raise ValueError(f"Failed to inspect JAR {jar_path.name}: {e}")

    if not manifest_data:
        raise ValueError(f"{jar_path.name} is missing manifest.json")
    if dex_found:
        raise ValueError(f"{jar_path.name} contains Dalvik DEX bytecode (.dex), violating pure JVM requirement!")
    if class_count < 1:
        raise ValueError(f"{jar_path.name} contains no JVM .class bytecode!")
    if not target_class_found:
        raise ValueError(f"{jar_path.name} does not contain expected plugin class {expected_class_path}")

    # Validate manifest.json consistency
    manifest_name = manifest_data.get("name")
    manifest_class = manifest_data.get("pluginClassName")
    manifest_version = manifest_data.get("version")

    if manifest_name not in (expected["internalName"], expected["name"]):
        raise ValueError(f"Manifest name mismatch in {jar_path.name}: '{manifest_name}' not in ('{expected['internalName']}', '{expected['name']}')")
    if manifest_class != expected["pluginClass"]:
        raise ValueError(f"Manifest pluginClassName mismatch in {jar_path.name}: {manifest_class} != {expected['pluginClass']}")
    if manifest_version != expected["version"]:
        raise ValueError(f"Manifest version mismatch in {jar_path.name}: {manifest_version} != {expected['version']}")

    return {
        "size": actual_size,
        "sha256": actual_hash,
        "class_count": class_count,
        "manifest": manifest_data
    }

def generate_feed(
    artifacts_dir: Path,
    output_dir: Path,
    provider_catalog: Dict[str, Any],
    base_url: Optional[str] = None,
    desktop_subfolder: str = "",
    repo_name: str = "CloudStream Desktop Repository",
    repo_desc: str = "",
    repo_icon_url: Optional[str] = None,
) -> Dict[str, Any]:
    """
    Builds plugins.json and repo.json deterministically.
    """
    artifacts_dir = artifacts_dir.resolve()
    output_dir = output_dir.resolve()
    output_dir.mkdir(parents=True, exist_ok=True)

    plugins_list = []
    seen_internal_names = set()
    seen_jar_names = set()

    # Process providers in stable alphabetical order by internalName
    catalog = provider_catalog

    for key in sorted(catalog):
        info = catalog[key]
        internal_name = validate_internal_name(info["internalName"])
        
        if internal_name in seen_internal_names:
            raise ValueError(f"Duplicate internalName detected: {internal_name}")
        seen_internal_names.add(internal_name)

        jar_name = info["jarName"]
        if jar_name in seen_jar_names:
            raise ValueError(f"Duplicate jarName detected: {jar_name}")
        seen_jar_names.add(jar_name)

        # Locate JAR artifact
        jar_path = artifacts_dir / info["jarName"]
        inspection = inspect_jar_artifact(jar_path, info)

        # Build download URL for jar
        if base_url:
            clean_base = base_url.rstrip("/")
            if desktop_subfolder:
                jar_url = f"{clean_base}/{desktop_subfolder.strip('/')}/{info['jarName']}"
            else:
                jar_url = f"{clean_base}/{info['jarName']}"
        else:
            # Relative URL layout
            if desktop_subfolder:
                jar_url = f"{desktop_subfolder.strip('/')}/{info['jarName']}"
            else:
                jar_url = info["jarName"]

        # Format jarHash using sha256-<hex> notation
        jar_hash_prefixed = f"sha256-{inspection['sha256']}"

        # Construct SitePlugin JSON object with consistent schema
        plugin_entry = {
            "url": info["cs3Fallback"],
            "status": info["status"],
            "version": info["version"],
            "apiVersion": info["apiVersion"],
            "name": info["name"],
            "internalName": internal_name,
            "authors": info["authors"],
            "description": info["description"],
            "repositoryUrl": info["repositoryUrl"],
            "language": info["language"],
            "tvTypes": info["tvTypes"],
            "iconUrl": info["iconUrl"],
            "jarUrl": jar_url,
            "jarHash": jar_hash_prefixed,
            "jarFileSize": inspection["size"]
        }
        plugins_list.append(plugin_entry)

    # Construct repo.json manifest
    if base_url:
        clean_base = base_url.rstrip("/")
        repo_plugin_list = [f"{clean_base}/plugins.json"]
    else:
        repo_plugin_list = ["plugins.json"]

    repo_manifest = {
        "name": repo_name,
        "description": repo_desc,
        "manifestVersion": 1,
        "pluginLists": repo_plugin_list
    }
    if repo_icon_url:
        repo_manifest["iconUrl"] = repo_icon_url

    # Deterministic serialization (sorted keys, 4 spaces indent, trailing newline)
    plugins_json_text = json.dumps(plugins_list, indent=4, ensure_ascii=False) + "\n"
    repo_json_text = json.dumps(repo_manifest, indent=4, ensure_ascii=False) + "\n"

    # Write files atomically
    plugins_json_path = output_dir / "plugins.json"
    repo_json_path = output_dir / "repo.json"

    plugins_tmp = output_dir / "plugins.json.tmp"
    repo_tmp = output_dir / "repo.json.tmp"

    with open(plugins_tmp, "w", encoding="utf-8", newline="\n") as f:
        f.write(plugins_json_text)
    plugins_tmp.replace(plugins_json_path)

    with open(repo_tmp, "w", encoding="utf-8", newline="\n") as f:
        f.write(repo_json_text)
    repo_tmp.replace(repo_json_path)

    # Compute digest of generated feeds
    plugins_sha256 = hashlib.sha256(plugins_json_path.read_bytes()).hexdigest()
    repo_sha256 = hashlib.sha256(repo_json_path.read_bytes()).hexdigest()

    return {
        "provider_count": len(plugins_list),
        "plugins_json_path": str(plugins_json_path),
        "plugins_json_sha256": plugins_sha256,
        "repo_json_path": str(repo_json_path),
        "repo_json_sha256": repo_sha256,
        "providers": [p["internalName"] for p in plugins_list]
    }

def parse_json(source, label):
    def unique_object(pairs):
        result = {}
        for key, value in pairs:
            if key in result:
                raise ValueError(f"{label}: duplicate JSON key {key!r}")
            result[key] = value
        return result

    def reject_constant(value):
        raise ValueError(f"{label}: invalid JSON constant {value}")

    return json.loads(source, object_pairs_hook=unique_object, parse_constant=reject_constant)


def read_json(path: Path):
    return parse_json(path.read_text(encoding="utf-8"), path.name)


def read_package_manifest(package, member):
    if member.file_size > 64 * 1024:
        raise ValueError("Package manifest exceeds 64 KiB")
    manifest = parse_json(package.read(member), "manifest.json")
    if not isinstance(manifest, dict):
        raise ValueError("Package manifest must be an object")
    return manifest


def catalog_build_keys(catalog):
    providers = catalog["providers"]
    if not isinstance(providers, list) or not providers:
        raise ValueError("The provider catalog requires a nonempty providers array")
    identities = set()
    keys = set()
    for item in providers:
        name = validate_internal_name(item["internalName"])
        key = validate_internal_name(item.get("buildKey", name))
        if not re.fullmatch(r"[A-Za-z0-9][A-Za-z0-9_.-]*", key):
            raise ValueError(f"{name}: invalid buildKey {key!r}")
        if name.casefold() in identities:
            raise ValueError(f"Duplicate provider internalName: {name}")
        if key.casefold() in keys:
            raise ValueError(f"Duplicate provider buildKey: {key}")
        identities.add(name.casefold())
        keys.add(key.casefold())
        yield item, name, key


def read_validation_report(report: Path):
    properties = {}
    for line in report.read_text(encoding="utf-8").splitlines():
        key, value = line.split("=", 1)
        if key in properties:
            raise ValueError(f"Duplicate {key} in {report}")
        properties[key] = value
    digest = properties.get("sha256", "")
    if not re.fullmatch(r"[0-9a-f]{64}", digest):
        raise ValueError(f"Missing or invalid SHA-256 in {report}")
    size = int(properties.get("size", "0"))
    if size <= 0:
        raise ValueError(f"Missing or invalid size in {report}")
    return digest, size


def read_standalone_catalog(catalog_path: Path, verified_dir: Path) -> Dict[str, Any]:
    """Build feed inputs from explicit metadata and the builder's JAR validation reports."""
    catalog = read_json(catalog_path)
    entries = {}
    for item, name, key in catalog_build_keys(catalog):
        digest, size = read_validation_report(verified_dir / key / "verified.properties")
        jar_name = f"{key}.jar"
        entries[name] = {
            "internalName": name,
            "jarName": jar_name,
            "name": item["name"],
            "version": item["version"],
            "pluginClass": item["pluginClass"],
            "expectedSize": size,
            "expectedSha256": digest,
            "cs3Fallback": jar_name,
            "status": item.get("status", 1),
            "apiVersion": item.get("apiVersion", 1),
            "authors": item.get("authors", []),
            "description": item.get("description"),
            "repositoryUrl": item.get("repositoryUrl"),
            "language": item.get("language"),
            "tvTypes": item.get("tvTypes", []),
            "iconUrl": item.get("iconUrl"),
        }
    repository = catalog["repository"]
    if not isinstance(repository.get("name"), str) or not repository["name"].strip():
        raise ValueError("The standalone catalog requires a repository name.")
    return {"repository": repository, "entries": entries}


def main():
    parser = argparse.ArgumentParser(description="Generate deterministic CloudStream Desktop extension repository feeds.")
    parser.add_argument("--artifacts-dir", type=Path, default=Path(__file__).parent / "build" / "desktop-plugins",
                        help="Path to directory containing compiled JVM .jar artifacts.")
    parser.add_argument("--output-dir", type=Path, default=Path(__file__).parent / "build" / "desktop-plugins",
                        help="Output directory where plugins.json and repo.json will be written.")
    parser.add_argument("--base-url", type=str, default=None,
                        help="Base URL prefix for repository (e.g. https://raw.githubusercontent.com/.../ or local server).")
    parser.add_argument("--desktop-subfolder", type=str,
                        help="Subfolder for JAR URLs (default: root).")
    parser.add_argument("--catalog", type=Path, required=True, help="Explicit standalone builder catalog JSON.")
    parser.add_argument("--verified-dir", type=Path, required=True, help="Standalone stage/modules directory with JAR validation reports.")
    parser.add_argument("--repo-icon", type=str, default=None,
                        help="Optional repository icon URL.")
    parser.add_argument("--relative", action="store_true",
                        help="Force relative URLs for plugins.json and jarUrl (overrides --base-url).")

    args = parser.parse_args()
    base_url = None if args.relative else args.base_url
    desktop_subfolder = args.desktop_subfolder
    if desktop_subfolder is None:
        desktop_subfolder = ""

    print("======================================================================")
    print(" CloudStream Desktop — Dynamic Repository Feed Generator")
    print("======================================================================")
    print(f" Artifacts Dir:     {args.artifacts_dir}")
    print(f" Output Dir:        {args.output_dir}")
    print(f" Base URL:          {base_url or '(Relative URLs)'}")
    print(f" Desktop Subfolder: {desktop_subfolder or '(Root)'}")

    try:
        standalone = read_standalone_catalog(args.catalog, args.verified_dir)
        repository = standalone["repository"]
        res = generate_feed(
            artifacts_dir=args.artifacts_dir,
            output_dir=args.output_dir,
            base_url=base_url,
            desktop_subfolder=desktop_subfolder,
            repo_name=repository["name"],
            repo_desc=repository.get("description", ""),
            repo_icon_url=repository.get("iconUrl", args.repo_icon),
            provider_catalog=standalone["entries"],
        )
        print("\n Feed Generation Complete:")
        print(f"   Providers cataloged:    {res['provider_count']}")
        print(f"   plugins.json path:      {res['plugins_json_path']}")
        print(f"   plugins.json SHA-256:   {res['plugins_json_sha256']}")
        print(f"   repo.json path:         {res['repo_json_path']}")
        print(f"   repo.json SHA-256:      {res['repo_json_sha256']}")
        print(f"   Verified Providers:     {', '.join(res['providers'])}")
        print(" Verdict: SUCCESS")
        return 0
    except Exception as e:
        print(f"\n[ERROR] Feed generation failed: {e}")
        return 1

if __name__ == "__main__":
    sys.exit(main())
