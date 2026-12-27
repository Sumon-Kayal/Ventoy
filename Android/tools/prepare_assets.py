#!/usr/bin/env python3
"""Package assets from a trusted Ventoy Linux release archive."""
import argparse
import hashlib
import json
import lzma
import re
from pathlib import Path
import tarfile

SIZES = {"boot/boot.img": 512, "boot/core.img.xz": 2047 * 512,
         "ventoy/ventoy.disk.img.xz": 32 * 1024 * 1024}

def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("archive", type=Path)
    parser.add_argument("--sha256", required=True, help="Trusted release archive SHA-256")
    parser.add_argument("--upcase", type=Path, help="Canonical 5836-byte exFAT upcase table")
    parser.add_argument("--upcase-sha256", help="Trusted SHA-256 of canonical upcase table")
    args = parser.parse_args()
    if bool(args.upcase) != bool(args.upcase_sha256):
        parser.error("Provide both upcase table and trusted SHA-256")
    if not re.fullmatch(r"[0-9a-fA-F]{64}", args.sha256):
        parser.error("Expected a 64-digit release archive SHA-256")
    if args.upcase_sha256 and not re.fullmatch(r"[0-9a-fA-F]{64}", args.upcase_sha256):
        parser.error("Expected a 64-digit upcase table SHA-256")
    prepared = {}
    # Verify and parse through the same open file, avoiding a path-reopen race.
    with args.archive.open("rb") as source:
        actual = hashlib.file_digest(source, "sha256").hexdigest()
        if actual != args.sha256.lower():
            parser.error("Release archive SHA-256 mismatch")
        source.seek(0)
        manifest = {"archive_sha256": actual, "assets": {}}
        with tarfile.open(fileobj=source, mode="r:*") as archive:
            members = archive.getmembers()
            for suffix, size in SIZES.items():
                matches = [m for m in members if m.isfile() and m.name.endswith("/" + suffix)]
                if len(matches) != 1 or matches[0].size > 64 * 1024 * 1024:
                    parser.error("Missing, ambiguous or oversized asset: " + suffix)
                with archive.extractfile(matches[0]) as stream:
                    raw = stream.read()
                if suffix.endswith(".xz"):
                    decoder = lzma.LZMADecompressor(format=lzma.FORMAT_XZ, memlimit=64 * 1024 * 1024)
                    data = decoder.decompress(raw, max_length=size + 1)
                    if not decoder.eof or decoder.unused_data:
                        parser.error("Invalid XZ stream: " + suffix)
                else:
                    data = raw
                if len(data) != size:
                    parser.error("Unexpected decompressed size: " + suffix)
                name = Path(suffix).name
                prepared[name] = raw
                manifest["assets"][name] = {"size": size, "sha256": hashlib.sha256(data).hexdigest()}
    if args.upcase:
        with args.upcase.open("rb") as stream:
            table = stream.read(5837)
    else:
        header = (Path(__file__).resolve().parents[1] / "app/src/test/resources/upcase_table.h").read_text()
        body = header.split("= {", 1)[1].split("};", 1)[0]
        table = bytes(int(value, 16) for value in re.findall(r"0x([0-9a-fA-F]{2})\b", body))
    digest = hashlib.sha256(table).hexdigest()
    checksum = 0
    for byte in table:
        checksum = (((checksum >> 1) | ((checksum & 1) << 31)) + byte) & 0xffffffff
    if len(table) != 5836 or checksum != 0xe619d30d or (args.upcase and digest != args.upcase_sha256.lower()):
        parser.error("Invalid canonical exFAT upcase table")
    prepared["upcase.bin"] = table
    manifest["assets"]["upcase.bin"] = {"size": len(table), "sha256": digest}
    destination = Path(__file__).resolve().parents[1] / "app/src/main/assets/ventoy"
    destination.mkdir(parents=True, exist_ok=True)
    for name, raw in prepared.items():
        (destination / name).write_bytes(raw)
    (destination / "manifest.json").write_text(json.dumps(manifest, indent=2) + "\n", encoding="utf-8")
    print("Prepared verified assets in", destination)

if __name__ == "__main__":
    main()
