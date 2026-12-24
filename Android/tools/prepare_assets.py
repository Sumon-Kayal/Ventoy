#!/usr/bin/env python3
"""Package assets from a trusted Ventoy Linux release archive."""
import argparse
import hashlib
import json
import lzma
from pathlib import Path
import tarfile

SIZES = {"boot/boot.img": 512, "boot/core.img.xz": 2047 * 512,
         "ventoy/ventoy.disk.img.xz": 32 * 1024 * 1024}

def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("archive", type=Path)
    parser.add_argument("--sha256", required=True, help="Trusted release archive SHA-256")
    args = parser.parse_args()
    with args.archive.open("rb") as stream:
        actual = hashlib.file_digest(stream, "sha256").hexdigest()
    if actual != args.sha256.lower():
        parser.error("Release archive SHA-256 mismatch")
    prepared = {}
    manifest = {"archive_sha256": actual, "assets": {}}
    with tarfile.open(args.archive, "r:*") as archive:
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
    destination = Path(__file__).resolve().parents[1] / "app/src/main/assets/ventoy"
    destination.mkdir(parents=True, exist_ok=True)
    for name, raw in prepared.items():
        (destination / name).write_bytes(raw)
    (destination / "manifest.json").write_text(json.dumps(manifest, indent=2) + "\n", encoding="utf-8")
    print("Prepared verified assets in", destination)

if __name__ == "__main__":
    main()
