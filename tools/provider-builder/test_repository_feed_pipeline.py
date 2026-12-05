#!/usr/bin/env python3
"""Validate repository feeds using the original provider built by the SDK job."""

import hashlib
import json
import shutil
import sys
import tempfile
import unittest
import zipfile
from pathlib import Path

from generate_desktop_feed import generate_feed, read_standalone_catalog, validate_internal_name


CATALOG = Path(__file__).parent / "standalone/fixture/catalog.json"


class FixtureFeedTest(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.root = Path(tmp.name)
        self.catalog_path = self.root / "catalog.json"
        shutil.copyfile(CATALOG, self.catalog_path)
        self.jar = self.root / "SdkFixture.jar"
        shutil.copyfile(STAGE / "providers/SdkFixture.jar", self.jar)
        self.reports = self.root / "modules"
        report = self.reports / "SdkFixture/verified.properties"
        report.parent.mkdir(parents=True)
        shutil.copyfile(STAGE / "modules/SdkFixture/verified.properties", report)

    def generate(self, output, **options):
        catalog = read_standalone_catalog(self.catalog_path, self.reports)
        return generate_feed(self.root, output, catalog["entries"],
                             repo_name=catalog["repository"]["name"], **options)

    def rewrite_report(self):
        data = self.jar.read_bytes()
        digest = hashlib.sha256(data).hexdigest()
        (self.reports / "SdkFixture/verified.properties").write_text(
            f"sha256={digest}\nsize={len(data)}\n", encoding="utf-8"
        )

    def test_feed_is_deterministic_and_checksums_match(self):
        a, b = self.root / "a", self.root / "b"
        self.generate(a)
        self.generate(b)
        for name in ("repo.json", "plugins.json"):
            self.assertEqual((a / name).read_bytes(), (b / name).read_bytes())
        repo = json.loads((a / "repo.json").read_text(encoding="utf-8"))
        self.assertEqual(repo["pluginLists"], ["plugins.json"])
        self.assertEqual(repo["manifestVersion"], 1)
        [plugin] = json.loads((a / "plugins.json").read_text(encoding="utf-8"))
        self.assertEqual(plugin["internalName"], "SdkFixture")
        self.assertEqual(plugin["jarUrl"], self.jar.name)
        self.assertEqual(plugin["jarFileSize"], self.jar.stat().st_size)
        self.assertEqual(plugin["jarHash"], "sha256-" + hashlib.sha256(self.jar.read_bytes()).hexdigest())

    def test_absolute_url(self):
        out = self.root / "feed"
        self.generate(out, base_url="https://example.invalid/feed/", desktop_subfolder="jvm")
        repo = json.loads((out / "repo.json").read_text(encoding="utf-8"))
        self.assertEqual(repo["pluginLists"], ["https://example.invalid/feed/plugins.json"])
        [plugin] = json.loads((out / "plugins.json").read_text(encoding="utf-8"))
        self.assertEqual(plugin["jarUrl"], "https://example.invalid/feed/jvm/SdkFixture.jar")

    def test_missing_jar(self):
        self.jar.unlink()
        with self.assertRaises(FileNotFoundError):
            self.generate(self.root / "feed")

    def test_same_size_tampering(self):
        data = bytearray(self.jar.read_bytes())
        data[-1] ^= 1
        self.jar.write_bytes(data)
        with self.assertRaisesRegex(ValueError, "SHA-256 mismatch"):
            self.generate(self.root / "feed")

    def test_manifest_mismatch_with_valid_hash(self):
        catalog = json.loads(self.catalog_path.read_text(encoding="utf-8"))
        catalog["providers"][0]["version"] += 1
        self.catalog_path.write_text(json.dumps(catalog), encoding="utf-8")
        with self.assertRaisesRegex(ValueError, "Manifest version mismatch"):
            self.generate(self.root / "feed")

    def test_dex_content_with_valid_hash(self):
        with zipfile.ZipFile(self.jar, "a") as jar:
            jar.writestr("classes.dex", b"synthetic dex entry")
        self.rewrite_report()
        with self.assertRaisesRegex(ValueError, "Dalvik DEX"):
            self.generate(self.root / "feed")

    def test_duplicate_provider(self):
        catalog = json.loads(self.catalog_path.read_text(encoding="utf-8"))
        catalog["providers"].append(dict(catalog["providers"][0], internalName="sdkfixture"))
        self.catalog_path.write_text(json.dumps(catalog), encoding="utf-8")
        with self.assertRaisesRegex(ValueError, "Duplicate provider"):
            self.generate(self.root / "feed")

    def test_unsafe_artifact_names(self):
        for name in ("../escape", "a/b", "a\\b", ".", "CON", "nul.txt"):
            with self.subTest(name=name), self.assertRaises(ValueError):
                validate_internal_name(name)


if __name__ == "__main__":
    if len(sys.argv) != 2:
        raise SystemExit("Pass the standalone builder stage directory.")
    STAGE = Path(sys.argv.pop()).resolve()
    unittest.main()
