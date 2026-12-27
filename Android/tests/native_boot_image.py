#!/usr/bin/env python3
"""Prepare a private boot-test copy from a verified native integration artifact.

Only a standalone, regular exFAT partition copy reaches the upstream file
writer; the original image, boot sectors, and EFI partition are never edited.
"""
import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import stat
import subprocess
import sys
import tempfile

from native_image_integration import inspect, require, SECTOR, SECTORS

CHUNK = 1024 * 1024


def digest(stream, offset=0, length=None):
    stream.seek(offset)
    h = hashlib.sha256()
    while length is None or length > 0:
        data = stream.read(CHUNK if length is None else min(length, CHUNK))
        if not data:
            require(length is None or length == 0, "Truncated image region")
            break
        h.update(data)
        if length is not None:
            length -= len(data)
    return h.hexdigest()


def copy_bytes(source, destination, length):
    while length:
        data = source.read(min(length, CHUNK))
        require(data, "Truncated image")
        destination.write(data)
        length -= len(data)


def verified_report(root, commit, manifest_digest, scheme, state):
    require(re.fullmatch(r"[0-9a-f]{40}", commit) and
            re.fullmatch(r"[0-9a-f]{64}", manifest_digest), "Invalid artifact identity")
    report = json.loads((root / "report.json").read_text(encoding="utf-8"))
    require(report["source_commit"] == commit and report["manifest_sha256"] == manifest_digest
            and report["asset_mode"] == "externally-pinned", "Integration provenance mismatch")
    cases = [case for case in report["cases"] if case["scheme"] == scheme]
    require(len(cases) == 1, "Missing or ambiguous native integration result")
    case = cases[0]
    expected = case[f"{state}_sha256"]
    require(re.fullmatch(r"[0-9a-f]{64}", expected), "Invalid image digest")
    return case, expected


def prepare(root, commit, manifest_digest, scheme, state, fixture, helper, output, fsck):
    require(scheme in ("mbr", "gpt") and state in ("installed", "updated"), "Invalid test case")
    case, expected = verified_report(root, commit, manifest_digest, scheme, state)
    source = root / f"{scheme}-{state}.img"
    fixture_size = fixture.stat().st_size
    require(fixture.is_file() and not fixture.is_symlink() and 0 < fixture_size <= 64*1024*1024,
            "Invalid fixture")
    require(not output.exists(), "Output already exists")
    require(source.is_file() and not source.is_symlink(), "Not a regular native image")
    output.parent.mkdir(parents=True, exist_ok=True)
    fd = os.open(source, os.O_RDONLY | os.O_NOFOLLOW | os.O_NONBLOCK)
    with os.fdopen(fd, "rb") as original, tempfile.TemporaryDirectory(dir=output.parent) as tmp:
        info = os.fstat(original.fileno())
        require(stat.S_ISREG(info.st_mode) and info.st_size == SECTORS*SECTOR,
                "Invalid native integration image")
        require(digest(original) == expected, "Native integration image SHA-256 mismatch")
        (start, count, efi_start, efi_count), uuid = inspect(original, scheme)
        require((start, count, efi_start, efi_count) ==
                (case["data_start"], case["data_sectors"], case["efi_start"], case["efi_sectors"])
                and uuid.hex() == case["uuid"], "Native integration geometry mismatch")
        offset, length = start*SECTOR, count*SECTOR
        partition = Path(tmp) / "partition.img"
        with partition.open("xb") as part:
            original.seek(offset)
            copy_bytes(original, part, length)
        subprocess.run([str(helper.resolve()), str(partition), str(fixture.resolve())],
                       check=True, timeout=90, stdout=sys.stderr)
        if fsck:
            subprocess.run([str(fsck.resolve()), "-n", str(partition)], check=True, timeout=90, stdout=sys.stderr)
        require(partition.stat().st_size == length, "Fixture writer changed partition geometry")
        # Compose a new regular image only after successful fixture verification.
        staged = Path(tmp) / "disk.img"
        with staged.open("xb") as target, partition.open("rb") as part:
            original.seek(0)
            copy_bytes(original, target, offset)
            copy_bytes(part, target, length)
            original.seek(offset+length)
            copy_bytes(original, target, info.st_size-offset-length)
            target.flush()
            os.fsync(target.fileno())
        with staged.open("rb") as result:
            require(inspect(result, scheme) == ((start,count,efi_start,efi_count),uuid),
                    "Fixture changed partition layout")
            require(digest(original,0,offset) == digest(result,0,offset) and
                    digest(original,offset+length) == digest(result,offset+length),
                    "Fixture changed protected regions")
            disk_sha = digest(result)
        # Atomic no-overwrite publication on the same filesystem.
        os.link(staged, output)
    with fixture.open("rb") as stream:
        fixture_sha = digest(stream)
    return {"source_commit":commit, "manifest_sha256":manifest_digest, "scheme":scheme,
            "state":state, "source_sha256":expected, "fixture_sha256":fixture_sha,
            "boot_image_sha256":disk_sha}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--images", type=Path, required=True)
    parser.add_argument("--commit", required=True)
    parser.add_argument("--manifest-sha256", required=True)
    parser.add_argument("--scheme", choices=("mbr","gpt"), required=True)
    parser.add_argument("--state", choices=("installed","updated"), required=True)
    parser.add_argument("--fixture", type=Path, required=True)
    parser.add_argument("--helper", type=Path, required=True)
    parser.add_argument("--output", type=Path, required=True)
    parser.add_argument("--fsck-exfat", type=Path)
    args = parser.parse_args()
    print(json.dumps(prepare(args.images,args.commit,args.manifest_sha256,args.scheme,args.state,
                             args.fixture,args.helper,args.output,args.fsck_exfat),indent=2))


if __name__ == "__main__":
    try:
        main()
    except (OSError,ValueError,KeyError,subprocess.SubprocessError) as exc:
        raise SystemExit(f"Native boot fixture preparation failed: {exc}") from exc
