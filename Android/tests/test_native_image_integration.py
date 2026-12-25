#!/usr/bin/env python3
"""Negative tests of the manual integration trust boundary (synthetic data)."""
import gzip
from pathlib import Path
import tempfile
import unittest

from native_image_integration import authenticate, sha, synthetic_assets


class ManifestTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.version, cls.assets = synthetic_assets()

    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)
        self.root = Path(self.tmp.name)
        self.props = {"format": "1", "version": self.version,
                      "core-mbr.img.lba": "1", "core-gpt.img.lba": "34"}
        for name, data in self.assets.items():
            if name.startswith("efi-"):
                self.props[name + ".sha256"] = sha(data)
                name += ".gz"
                data = gzip.compress(data, mtime=0)
            self.props[name + ".sha256"] = sha(data)
            (self.root / name).write_bytes(data)

    def publish(self):
        manifest = "".join(f"{k}={v}\n" for k, v in sorted(self.props.items())).encode()
        (self.root / "manifest.properties").write_bytes(manifest)
        return sha(manifest)

    def test_valid_pinned_fixture(self):
        version, assets = authenticate(self.root, self.publish())
        self.assertEqual(version, self.version)
        self.assertEqual(assets, self.assets)

    def test_untrusted_manifest(self):
        self.publish()
        with self.assertRaisesRegex(ValueError, "untrusted manifest"):
            authenticate(self.root, "00" * 32)

    def test_modified_asset(self):
        digest = self.publish()
        (self.root / "boot-mbr.img").write_bytes(b"modified")
        with self.assertRaisesRegex(ValueError, "untrusted boot-mbr"):
            authenticate(self.root, digest)

    def test_modified_raw_digest(self):
        self.props["efi-plain.img.sha256"] = "00" * 32
        with self.assertRaisesRegex(ValueError, "untrusted raw"):
            authenticate(self.root, self.publish())

    def test_missing_asset(self):
        digest = self.publish()
        (self.root / "efi-secure.img.gz").unlink()
        with self.assertRaisesRegex(ValueError, "not a regular asset"):
            authenticate(self.root, digest)


if __name__ == "__main__":
    unittest.main()
