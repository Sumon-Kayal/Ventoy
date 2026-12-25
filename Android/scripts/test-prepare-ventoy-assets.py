#!/usr/bin/env python3
"""Host-only synthetic regression tests; no root or physical disks required."""
import gzip
import io
import hashlib
import importlib.util
from pathlib import Path
import struct
import subprocess
import sys
import tempfile
import unittest
from unittest.mock import patch
import zlib

SPEC = importlib.util.spec_from_file_location(
    "prepare", Path(__file__).with_name("prepare-ventoy-assets.py"))
P = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(P)


class AssetTests(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)
        self.root = Path(self.tmp.name)

    def image(self, scheme, variant=1):
        path = self.root / f"{scheme}-{variant}.img"
        sectors = 131072
        mbr = bytearray(512)
        mbr[510:] = b"\x55\xaa"
        mbr[0] = 0xeb
        mbr[384:400] = bytes([variant])*16
        mbr[440:444] = bytes([variant])*4
        with path.open("wb") as f:
            f.truncate(sectors * 512)
            if scheme == "gpt":
                mbr[450] = 0xee
                mbr[92] = 0x22
                entries = bytearray(16384)
                entries[0] = 1
                entries[128] = 2
                struct.pack_into("<QQ", entries, 32, 2048, 32767)
                struct.pack_into("<QQ", entries, 160, 32768, 98303)
                header = bytearray(512)
                header[:8] = b"EFI PART"
                struct.pack_into("<I", header, 12, 92)
                struct.pack_into("<QIII", header, 72, 2, 128, 128, zlib.crc32(entries))
                struct.pack_into("<I", header, 16, zlib.crc32(header[:92]))
                f.seek(512)
                f.write(header)
                f.write(entries)
                start = 34
            else:
                mbr[450] = 7
                mbr[466] = 0xef
                struct.pack_into("<II", mbr, 454, 2048, 30720)
                struct.pack_into("<II", mbr, 470, 32768, 65536)
                start = 1
            f.seek(0)
            f.write(mbr)
            f.seek(start * 512)
            f.write(b"CORE")
            if scheme == "gpt":
                f.seek(17908)
                f.write(b"\x23")
            f.seek(2048*512-4)
            f.write(b"TAIL")
            f.seek(32768 * 512)
            f.write(b"EFI!")
        return path

    def test_reference_extraction(self):
        for scheme, start in (("mbr", 1), ("gpt", 34)):
            with self.subTest(scheme=scheme):
                mbr, core, lba, efi = P.extract(self.image(scheme), scheme)
                self.assertEqual(lba, start)
                self.assertEqual(mbr[510:], b"\x55\xaa")
                self.assertEqual(len(core), (2048-start)*512)
                self.assertEqual(core[:4], b"CORE")
                self.assertEqual(core[-4:], b"TAIL")
                if scheme == "gpt":
                    self.assertEqual(mbr[92], 0x22)
                    self.assertEqual(core[500], 0x23)
                self.assertEqual(len(efi), P.EFI_SIZE)
                self.assertEqual(efi[:4], b"EFI!")

    def test_normalized_identity(self):
        for scheme in ("mbr", "gpt"):
            first = P.extract(self.image(scheme, 1), scheme)
            second = P.extract(self.image(scheme, 2), scheme)
            self.assertNotEqual(first[0][384:400], second[0][384:400])
            self.assertNotEqual(first[0][440:444], second[0][440:444])
            normalized = P.normalized_bootstrap(first[0])
            self.assertEqual(len(normalized), 440)
            self.assertEqual(normalized[384:400], bytes(16))
            self.assertEqual(normalized[:384], first[0][:384])
            self.assertEqual(normalized[400:], first[0][400:440])
            self.assertEqual(normalized, P.normalized_bootstrap(second[0]))
            self.assertEqual(first[1], second[1])

    def test_invalid_gpt_patches(self):
        for offset in (92, 17908):
            with self.subTest(offset=offset):
                path = self.image("gpt")
                with path.open("r+b") as f:
                    f.seek(offset)
                    f.write(bytes(1))
                with self.assertRaisesRegex(ValueError, "patch"):
                    P.extract(path, "gpt")

    def test_invalid_scheme(self):
        with self.assertRaises(ValueError):
            P.extract(self.image("mbr"), "unknown")

    def test_invalid_geometry(self):
        path = self.image("mbr")
        with path.open("r+b") as f:
            f.seek(454)
            f.write(struct.pack("<I", 2049))
        with self.assertRaises(ValueError):
            P.extract(path, "mbr")

    def test_gpt_checksums(self):
        for offset in (512+16, 1024+40):
            with self.subTest(offset=offset):
                path = self.image("gpt")
                with path.open("r+b") as f:
                    f.seek(offset)
                    value = f.read(1)
                    f.seek(offset)
                    f.write(bytes([value[0]^1]))
                with self.assertRaisesRegex(ValueError, "CRC"):
                    P.extract(path, "gpt")

    def test_truncated_and_oversized(self):
        path = self.image("mbr")
        with path.open("r+b") as f:
            f.truncate(4096)
        with self.assertRaises(ValueError):
            P.extract(path, "mbr")
        with self.assertRaises(ValueError):
            P.bounded(path, 512)
        with self.assertRaises(ValueError):
            P.inspect_efi(bytes(512), False)

    def test_missing_asset(self):
        with self.assertRaises(FileNotFoundError):
            P.bounded(self.root / "missing.img", 512)

    def test_efi_metadata(self):
        image = bytearray(P.EFI_SIZE)
        image[510:512] = b"\x55\xaa"
        image[11:13] = b"\x00\x02"
        for secure in (False, True):
            listing = b"::/EFI/BOOT/BOOTX64.EFI\n"
            if secure:
                listing += b"::/EFI/BOOT/grubx64_real.efi\n"
            responses = [b'set VENTOY_VERSION="1.0.99"\n', b"MZ", listing]
            with patch.object(P.subprocess, "run", side_effect=[
                subprocess.CompletedProcess([], 0, stdout=s) for s in responses]):
                self.assertEqual(P.inspect_efi(image, secure), "1.0.99")
            with patch.object(P.subprocess, "run", side_effect=[
                subprocess.CompletedProcess([], 0, stdout=s) for s in responses]):
                with self.assertRaisesRegex(ValueError, "Secure Boot"):
                    P.inspect_efi(image, not secure)
        with patch.object(P.subprocess, "run", return_value=
                          subprocess.CompletedProcess([], 0, stdout=b"invalid version")):
            with self.assertRaisesRegex(ValueError, "version"):
                P.inspect_efi(image, False)

    def test_packaging_manifest_and_output_protection(self):
        import lzma
        release = self.root / "release"
        (release / "boot").mkdir(parents=True)
        (release / "ventoy").mkdir()
        (release / "boot/boot.img").write_bytes(bytes(510)+b"\x55\xaa")
        (release / "boot/core.img.xz").write_bytes(lzma.compress(b"core"))
        (release / "ventoy/ventoy.disk.img.xz").write_bytes(lzma.compress(bytes(P.EFI_SIZE)))
        mbr = self.image("mbr")
        gpt = self.image("gpt")
        mbr_plain = self.image("mbr", 2)
        gpt_plain = self.image("gpt", 2)
        out = self.root / "output"
        args = ["prepare", "--release", str(release), "--mbr-secure", str(mbr),
                "--mbr-plain", str(mbr_plain), "--gpt-secure", str(gpt),
                "--gpt-plain", str(gpt_plain), "--output", str(out)]
        with patch.object(sys, "argv", args), patch.object(P, "inspect_efi", return_value="1.0.99"):
            P.main()
            with patch.object(sys, "argv", args[:-1]+[str(self.root / "repeat")]):
                P.main()
            with self.assertRaisesRegex(ValueError, "already exists"):
                P.main()
        manifest = dict(line.split("=", 1) for line in
                        (out/"manifest.properties").read_text().splitlines())
        self.assertEqual(manifest["version"], "1.0.99")
        self.assertEqual(manifest["format"], "1")
        for path in out.iterdir():
            if path.name == "manifest.properties":
                continue
            data = path.read_bytes()
            self.assertEqual(data, (self.root / "repeat" / path.name).read_bytes())
            self.assertEqual(manifest[path.name+".sha256"], hashlib.sha256(data).hexdigest())
            if path.suffix == ".gz":
                raw = gzip.decompress(data)
                self.assertEqual(len(raw), P.EFI_SIZE)
                self.assertEqual(manifest[path.name[:-3]+".sha256"], hashlib.sha256(raw).hexdigest())
                buffer = io.BytesIO()
                with gzip.GzipFile(filename="", mode="wb", fileobj=buffer,
                                   compresslevel=9, mtime=0) as stream:
                    stream.write(raw)
                self.assertEqual(data, buffer.getvalue())
        self.assertEqual((out/"manifest.properties").read_bytes(),
                         (self.root/"repeat"/"manifest.properties").read_bytes())
        for scheme, start in (("mbr", 1), ("gpt", 34)):
            boot = (out/f"boot-{scheme}.img").read_bytes()
            core = (out/f"core-{scheme}.img").read_bytes()
            self.assertEqual(len(boot), 512)
            self.assertEqual(boot[384:400], bytes(16))
            self.assertEqual(boot[440:510], bytes(70))
            self.assertEqual(boot[510:], b"\x55\xaa")
            self.assertEqual(len(core), (2048-start)*512)
            if scheme == "gpt":
                self.assertEqual(boot[92], 0x22)
                self.assertEqual(core[500], 0x23)
        self.assertEqual(manifest["core-mbr.img.lba"], "1")
        self.assertEqual(manifest["core-gpt.img.lba"], "34")


if __name__ == "__main__":
    unittest.main()
