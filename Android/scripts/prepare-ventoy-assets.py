#!/usr/bin/env python3
"""Package Ventoy assets from trusted upstream reference installations.

Prepare four regular disk images with the same upstream release in an isolated
VM (MBR/GPT, Secure Boot on/off). Extract actual upstream-installed boot bytes
rather than guessing undocumented bootloader patches. Never open block devices.
Requires mtools (mcopy, mdir). The printed manifest hash must be independently
reviewed and pinned by application release tooling.
"""
import argparse
import gzip
import hashlib
import io
import lzma
import os
from pathlib import Path
import re
import stat
import struct
import subprocess
import tempfile
import zlib

SECTOR = 512
CORE_END = 2048
CORE_START = {"mbr": 1, "gpt": 34}
UUID_OFFSET = 384
UUID_SIZE = 16
EFI_SIZE = 32 * 1024 * 1024
VERSION = re.compile(rb'(?m)^\s*set\s+VENTOY_VERSION=["\']?([0-9][A-Za-z0-9._-]{0,62})["\']?\s*$')


def require(condition, message):
    if not condition:
        raise ValueError(message)


def regular(path):
    require(stat.S_ISREG(path.stat().st_mode), f"Not a regular file: {path}")
    return path


def bounded(path, limit):
    with regular(path).open("rb") as stream:
        data = stream.read(limit + 1)
    require(len(data) <= limit, f"Oversized asset: {path}")
    return data


def sha(data):
    return hashlib.sha256(data).hexdigest()


def read_at(stream, lba, count):
    stream.seek(lba * SECTOR)
    data = stream.read(count * SECTOR)
    require(len(data) == count * SECTOR, "Truncated reference disk")
    return data


def u32(data, offset):
    return struct.unpack_from("<I", data, offset)[0]


def u64(data, offset):
    return struct.unpack_from("<Q", data, offset)[0]


def extract(path, scheme):
    require(scheme in CORE_START, "Unsupported partition scheme")
    with regular(path).open("rb") as stream:
        size = os.fstat(stream.fileno()).st_size
        require(size % SECTOR == 0, "Unaligned reference disk")
        sectors = size // SECTOR
        mbr = read_at(stream, 0, 1)
        require(mbr[510:] == b"\x55\xaa", "Missing MBR signature")
        if scheme == "gpt":
            require(mbr[450] == 0xee, "Expected protective MBR")
            header = read_at(stream, 1, 1)
            require(header[:8] == b"EFI PART" and u64(header, 72) == 2
                    and u32(header, 80) == 128 and u32(header, 84) == 128,
                    "Unsupported GPT layout")
            length = u32(header, 12)
            require(92 <= length <= 512, "Invalid GPT header length")
            check = bytearray(header[:length])
            check[16:20] = bytes(4)
            require(zlib.crc32(check) == u32(header, 16), "GPT header CRC mismatch")
            entries = read_at(stream, 2, 32)
            require(zlib.crc32(entries) == u32(header, 88), "GPT table CRC mismatch")
            data_start, data_end = u64(entries, 32), u64(entries, 40)
            efi_start, efi_end = u64(entries, 160), u64(entries, 168)
            require(not any(entries[256:]), "Unexpected additional GPT partitions")
            require(efi_end < sectors - 33, "EFI overlaps backup GPT")
            start = 34
        else:
            require(mbr[450] == 7 and mbr[466] in (0x0e, 0xef)
                    and not any(mbr[478:510]), "Unsupported MBR layout")
            data_start = u32(mbr, 454)
            data_end = data_start + u32(mbr, 458) - 1
            efi_start = u32(mbr, 470)
            efi_end = efi_start + u32(mbr, 474) - 1
            start = 1
        require(data_start == 2048 and data_end >= data_start
                and efi_start == data_end + 1 and efi_end - efi_start + 1 == 65536
                and efi_end < sectors, "Unexpected Ventoy geometry")
        core = read_at(stream, start, CORE_END - start)
        require(start == CORE_START[scheme], "Unexpected core starting sector")
        if scheme == "gpt":
            require(mbr[92] == 0x22 and core[17908 - start * SECTOR] == 0x23,
                    "Missing upstream GPT bootloader patches")
        require(any(core), "Empty core image")
        return mbr, core, start, read_at(stream, efi_start, 65536)


def normalized_bootstrap(mbr):
    require(len(mbr) == SECTOR and mbr[510:] == b"\x55\xaa",
            "Invalid reference bootstrap")
    bootstrap = bytearray(mbr[:440])
    bootstrap[UUID_OFFSET:UUID_OFFSET + UUID_SIZE] = bytes(UUID_SIZE)
    return bytes(bootstrap)


def inspect_efi(image, secure):
    require(len(image) == EFI_SIZE and image[510:512] == b"\x55\xaa"
            and image[11:13] == b"\x00\x02", "Invalid EFI image geometry")
    with tempfile.TemporaryDirectory() as tmp:
        path = Path(tmp) / "efi.img"
        path.write_bytes(image)
        def copy(name):
            result = subprocess.run(["mcopy", "-i", str(path), "::/" + name, "-"],
                                    capture_output=True, check=True, timeout=30)
            return result.stdout
        cfg = copy("grub/grub.cfg")
        versions = set(VERSION.findall(cfg))
        require(len(versions) == 1, "Missing or ambiguous embedded Ventoy version")
        require(copy("EFI/BOOT/BOOTX64.EFI").startswith(b"MZ"), "Invalid EFI executable")
        listing = subprocess.run(["mdir", "-b", "-i", str(path), "::/EFI/BOOT/"],
                                 capture_output=True, check=True, timeout=30).stdout.lower()
        marker = any(line.rstrip().endswith(b"/grubx64_real.efi")
                     for line in listing.splitlines())
        require(marker == secure, "Unexpected Secure Boot marker")
        return versions.pop().decode("ascii")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--release", type=Path, required=True,
                        help="Extracted trusted upstream Linux release")
    for scheme in ("mbr", "gpt"):
        for mode in ("secure", "plain"):
            parser.add_argument(f"--{scheme}-{mode}", type=Path, required=True)
    parser.add_argument("--output", type=Path, default=Path(__file__).resolve().parents[1]
                        / "app/src/main/assets/ventoy")
    args = parser.parse_args()
    release = args.release
    original_boot = bounded(release / "boot/boot.img", 512)
    require(len(original_boot) == 512 and original_boot[510:] == b"\x55\xaa",
            "Invalid upstream boot template")
    original_core = bounded(release / "boot/core.img.xz", 4 * 1024 * 1024)
    with lzma.LZMAFile(io.BytesIO(original_core)) as stream:
        require(0 < len(stream.read((CORE_END - CORE_START["mbr"]) * SECTOR + 1)) <= (CORE_END - CORE_START["mbr"]) * SECTOR,
                "Invalid upstream core size")
    compressed = bounded(release / "ventoy/ventoy.disk.img.xz", EFI_SIZE + 65536)
    with lzma.LZMAFile(io.BytesIO(compressed)) as stream:
        original_efi = stream.read(EFI_SIZE + 1)
    version = inspect_efi(original_efi, True)
    outputs = {}
    manifest = {"format": "1", "version": version}
    for scheme in ("mbr", "gpt"):
        variants = {}
        for mode in ("secure", "plain"):
            mbr, core, start, efi = extract(getattr(args, f"{scheme}_{mode}"), scheme)
            require(inspect_efi(efi, mode == "secure") == version,
                    "Reference installation version mismatch")
            variants[mode] = (normalized_bootstrap(mbr), core, start)
            name = f"efi-{mode}.img.gz"
            buffer = io.BytesIO()
            with gzip.GzipFile(filename="", mode="wb", fileobj=buffer,
                               compresslevel=9, mtime=0) as stream:
                stream.write(efi)
            packed = buffer.getvalue()
            require(len(packed) <= EFI_SIZE + 65536, "Compressed EFI exceeds loader limit")
            if name in outputs:
                require(outputs[name] == packed, "EFI differs between partition schemes")
            outputs[name] = packed
            manifest[f"efi-{mode}.img.sha256"] = sha(efi)
        require(variants["secure"] == variants["plain"],
                "Boot assets differ between Secure Boot modes")
        bootstrap, core, start = variants["secure"]
        # Exclude reference UUID, disk signature and partition metadata.
        # Only the normalized bootstrap is consumed by the native writer.
        outputs[f"boot-{scheme}.img"] = bootstrap + bytes(70) + b"\x55\xaa"
        outputs[f"core-{scheme}.img"] = core
        manifest[f"core-{scheme}.img.lba"] = str(start)
    for name, data in outputs.items():
        manifest[name + ".sha256"] = sha(data)
    manifest_bytes = "".join(f"{k}={v}\n" for k, v in sorted(manifest.items())).encode("ascii")
    require(not args.output.exists(), "Output already exists; use a fresh directory")
    args.output.parent.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(dir=args.output.parent) as tmp:
        staging = Path(tmp) / "ventoy"
        staging.mkdir()
        for name, data in outputs.items():
            (staging / name).write_bytes(data)
        (staging / "manifest.properties").write_bytes(manifest_bytes)
        staging.rename(args.output)
    print("Manifest SHA-256:", sha(manifest_bytes))
    print("Review and pin this digest independently in release configuration.")


if __name__ == "__main__":
    try:
        main()
    except (OSError, ValueError, lzma.LZMAError, subprocess.SubprocessError) as exc:
        raise SystemExit(f"Asset preparation failed: {exc}") from exc
