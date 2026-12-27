#!/usr/bin/env python3
import json
from pathlib import Path
import tempfile
import unittest

from native_boot_image import digest, verified_report
from native_verify_iso_boot import MARKER, MenuSelection, marker_seen


class BootHarnessTests(unittest.TestCase):
    def test_select_only_verified_menu_then_normal_mode_once(self):
        menu = MenuSelection()
        self.assertIsNone(menu.action("SeaBIOS Booting from Hard Disk"))
        self.assertIsNone(menu.action("Boot in normal mode"))
        self.assertEqual(menu.action("Ventoy 1.1.19\nventoy-test.iso\nF2 Browse"), "iso")
        self.assertIsNone(menu.action("Ventoy 1.1.19\nventoy-test.iso\nF2 Browse"))
        self.assertEqual(menu.action("Boot in normal mode\nBoot in grub2 mode"), "normal")
        self.assertIsNone(menu.action("Boot in normal mode\nBoot in grub2 mode"))

    def test_require_serial_execution_marker(self):
        with tempfile.TemporaryDirectory() as directory:
            serial = Path(directory)/"serial.log"
            self.assertFalse(marker_seen(serial))
            serial.write_bytes(b"Ventoy menu: ventoy-test.iso\n")
            self.assertFalse(marker_seen(serial))
            serial.write_bytes(b"Booting\r\n"+MARKER+b"\r\n")
            self.assertTrue(marker_seen(serial))

    def test_report_identity_required(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            commit, manifest, image = "a"*40, "b"*64, "c"*64
            case = {"scheme":"mbr","installed_sha256":image,"updated_sha256":"d"*64}
            report = {"source_commit":commit,"manifest_sha256":manifest,
                      "asset_mode":"externally-pinned","cases":[case]}
            (root/"report.json").write_text(json.dumps(report))
            self.assertEqual(verified_report(root,commit,manifest,"mbr","installed"),(case,image))
            with self.assertRaises(ValueError):
                verified_report(root,"e"*40,manifest,"mbr","installed")
            with self.assertRaises(ValueError):
                verified_report(root,commit,"e"*64,"mbr","installed")
            with self.assertRaises(ValueError):
                verified_report(root,commit,manifest,"gpt","installed")
            report["asset_mode"] = "synthetic-not-bootable"
            (root/"report.json").write_text(json.dumps(report))
            with self.assertRaises(ValueError):
                verified_report(root,commit,manifest,"mbr","installed")

    def test_protected_range_digests(self):
        import io
        import hashlib
        self.assertEqual(digest(io.BytesIO(b"0123456789"),2,4),hashlib.sha256(b"2345").hexdigest())
        with self.assertRaises(ValueError):
            digest(io.BytesIO(b"012"),2,4)


if __name__ == "__main__":
    unittest.main()
