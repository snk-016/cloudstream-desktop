#!/usr/bin/env python3
"""Generate synthetic Android inputs and check a real fixture release."""

import argparse
import hashlib
import json
from pathlib import Path
import shutil
import sys
from tempfile import TemporaryDirectory
import unittest
from zipfile import ZipFile, ZipInfo

from generate_desktop_feed import read_json
from merge_dual_provider_feed import merge, write_manifest


DUAL = "SDK fixture dual"
JVM = "SDK fixture JVM"
ENTRY_CLASS = "com.lagradost.sdkfixture.FixturePlugin"
FIXTURE = Path(__file__).parent / "standalone/fixture/catalog.json"


def prepare(root):
    android = root / "android"
    android.mkdir()
    fixture = read_json(FIXTURE)
    source = fixture["providers"][0]
    fixture["providers"] = [
        dict(source, internalName=DUAL, buildKey="SdkFixture"),
        dict(source, internalName=JVM, buildKey="SdkFixtureJvm"),
    ]
    write_manifest(root / "catalog.json", fixture)

    entries = []
    for name, filename in ((DUAL, "dual.cs3"), ("Android fixture", "android.cs3")):
        path = android / filename
        with ZipFile(path, "w") as package:
            package.writestr(ZipInfo("manifest.json"), json.dumps({
                "name": name, "pluginClassName": ENTRY_CLASS, "version": 1, "requiresResources": False,
            }))
            package.writestr(ZipInfo("classes.dex"), b"Synthetic archive member. Not executable.")
        entries.append({
            "internalName": name, "name": name, "version": 1, "apiVersion": 1,
            "status": 1, "authors": [], "url": filename, "fileSize": path.stat().st_size,
            "fileHash": "sha256-" + hashlib.sha256(path.read_bytes()).hexdigest(),
        })
    entries[1]["description"] = "Preserve this unrelated Android entry."
    write_manifest(android / "plugins.json", entries)


class DualFeedTest(unittest.TestCase):
    def setUp(self):
        temp = TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name)
        shutil.copytree(ROOT / "android", self.root / "android")
        shutil.copyfile(ROOT / "catalog.json", self.root / "catalog.json")
        self.inputs = read_json(self.root / "android/plugins.json")
        self.release = self.root / "release"
        stage = self.release / "a"
        shutil.copytree(RELEASE / "a/providers", stage / "providers")
        for report in (RELEASE / "a/modules").glob("*/verified.properties"):
            target = stage / "modules" / report.parent.name / report.name
            target.parent.mkdir(parents=True)
            shutil.copyfile(report, target)
        shutil.copyfile(RELEASE / "build-results.json", self.release / "build-results.json")

    def generate(self, manifest=None):
        return merge(self.inputs if manifest is None else manifest, self.root / "catalog.json",
                     self.release, self.root / "android", [JVM])

    def test_android_only_jvm_only_and_dual_entry_types(self):
        dual, android, jvm = self.generate()
        self.assertEqual(android, self.inputs[1])
        self.assertEqual({key: dual[key] for key in self.inputs[0]}, self.inputs[0])
        self.assertEqual(dual["jarUrl"], "desktop/SdkFixture.jar")
        self.assertNotEqual(dual["jarHash"], dual["fileHash"])
        self.assertNotEqual(dual["jarFileSize"], dual["fileSize"])
        self.assertEqual(jvm["url"], "desktop/SdkFixtureJvm.jar")
        jar = self.release / "a/providers/SdkFixtureJvm.jar"
        self.assertEqual(jvm["fileHash"], "sha256-" + hashlib.sha256(jar.read_bytes()).hexdigest())
        self.assertEqual(jvm["fileSize"], jar.stat().st_size)
        self.assertNotIn("jarUrl", jvm)

    def test_existing_manifest_update_is_idempotent_and_ordered(self):
        existing = self.generate()
        self.assertEqual(self.generate(existing), existing)
        a, b = self.root / "a.json", self.root / "b.json"
        write_manifest(a, existing)
        write_manifest(b, self.generate())
        self.assertEqual(a.read_bytes(), b.read_bytes())
        self.assertEqual([entry["internalName"] for entry in existing], [DUAL, "Android fixture", JVM])

    def test_missing_jvm_checksum_in_existing_dual_entry(self):
        existing = self.generate()
        del existing[0]["jarHash"]
        with self.assertRaisesRegex(ValueError, "Missing or malformed SHA-256"):
            self.generate(existing)

    def test_incorrect_jvm_checksum(self):
        existing = self.generate()
        existing[0]["jarHash"] = "sha256-" + "0" * 64
        with self.assertRaisesRegex(ValueError, "jarHash checksum mismatch"):
            self.generate(existing)

    def test_incorrect_jvm_size(self):
        existing = self.generate()
        existing[0]["jarFileSize"] += 1
        with self.assertRaisesRegex(ValueError, "jarFileSize size mismatch"):
            self.generate(existing)

    def test_incorrect_android_size(self):
        self.inputs[0]["fileSize"] += 1
        with self.assertRaisesRegex(ValueError, "fileSize size mismatch"):
            self.generate()

    def test_incorrect_android_hash(self):
        self.inputs[0]["fileHash"] = "sha256-" + "0" * 64
        with self.assertRaisesRegex(ValueError, "fileHash checksum mismatch"):
            self.generate()

    def test_android_hash_format_matches_android_comparison(self):
        self.inputs[0]["fileHash"] = self.inputs[0]["fileHash"].removeprefix("sha256-")
        with self.assertRaisesRegex(ValueError, "Android fileHash must use"):
            self.generate()

    def test_duplicate_identity_including_case(self):
        self.inputs.append(dict(self.inputs[0], internalName=DUAL.upper()))
        with self.assertRaisesRegex(ValueError, "Duplicate provider identity"):
            self.generate()

    def test_failed_build_results_are_rejected(self):
        path = self.release / "build-results.json"
        result = read_json(path)
        result["gradleExitCodes"][0] = 1
        write_manifest(path, result)
        with self.assertRaisesRegex(ValueError, "failed Gradle build"):
            self.generate()

    def test_missing_jvm_validation_report_hash(self):
        report = self.release / "a/modules/SdkFixture/verified.properties"
        report.write_text("size=1\n", encoding="utf-8")
        with self.assertRaisesRegex(ValueError, "Missing or invalid SHA-256"):
            self.generate()

    def test_same_size_jvm_tampering(self):
        jar = self.release / "a/providers/SdkFixture.jar"
        data = bytearray(jar.read_bytes())
        data[-1] ^= 1
        jar.write_bytes(data)
        with self.assertRaisesRegex(ValueError, "SHA-256 mismatch"):
            self.generate()

    def test_duplicate_json_key_and_malformed_entry(self):
        invalid = self.root / "invalid.json"
        invalid.write_text('[{"url":"one.cs3","url":"two.cs3"}]', encoding="utf-8")
        with self.assertRaisesRegex(ValueError, "duplicate JSON key"):
            read_json(invalid)
        self.inputs[0]["version"] = True
        with self.assertRaisesRegex(ValueError, "invalid version"):
            self.generate()

    def test_conflicting_manifest_version(self):
        self.inputs[0]["version"] = 2
        with self.assertRaisesRegex(ValueError, "version conflict"):
            self.generate()

    def test_duplicate_build_key_including_case(self):
        path = self.root / "catalog.json"
        catalog = read_json(path)
        catalog["providers"][1]["buildKey"] = "sdkfixture"
        write_manifest(path, catalog)
        with self.assertRaisesRegex(ValueError, "Duplicate provider buildKey"):
            self.generate()

    def test_catalog_is_bound_to_the_release(self):
        path = self.root / "catalog.json"
        catalog = read_json(path)
        catalog["providers"][0]["revision"] = "1" * 40
        write_manifest(path, catalog)
        with self.assertRaisesRegex(ValueError, "does not match the catalog"):
            self.generate()


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--root", type=Path, required=True)
    commands = parser.add_mutually_exclusive_group(required=True)
    commands.add_argument("--prepare", action="store_true")
    commands.add_argument("--release", type=Path)
    args = parser.parse_args()
    if args.prepare:
        prepare(args.root)
        return 0
    global ROOT, RELEASE
    ROOT, RELEASE = args.root, args.release
    result = unittest.TextTestRunner(verbosity=2).run(unittest.defaultTestLoader.loadTestsFromTestCase(DualFeedTest))
    return 0 if result.wasSuccessful() else 1


if __name__ == "__main__":
    sys.exit(main())
