#!/usr/bin/env python3
"""Package Ventoy assets from a trusted upstream archive or reference installations.

Archive mode authenticates the Linux distribution and ports the explicit
upstream shell/EFI file transformations onto disposable regular files.
Reference mode extracts actual upstream-installed boot bytes from four images
generated inside an isolated VM (MBR/GPT, Secure Boot on/off).
Requires mtools; neither mode opens block devices. Independently review and
pin the printed manifest hash before packaging release APKs.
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
import tarfile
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



def released_assets(archive, version, digest):
    """Read only the three authenticated regular archive members; never extract a tar tree."""
    require(re.fullmatch(r"[0-9]+\.[0-9]+\.[0-9]+", version), "Invalid release version")
    require(re.fullmatch(r"[0-9a-fA-F]{64}", digest), "Invalid release archive digest")
    sizes = {"boot/boot.img": SECTOR, "boot/core.img.xz": (CORE_END - 1) * SECTOR,
             "ventoy/ventoy.disk.img.xz": EFI_SIZE}
    root = f"ventoy-{version}/"
    results = {}
    # Authenticate and parse the same open descriptor. Refuse devices, pipes and symlinks.
    fd = os.open(archive, os.O_RDONLY | os.O_NOFOLLOW | os.O_NONBLOCK)
    with os.fdopen(fd, "rb") as stream:
        info = os.fstat(stream.fileno())
        require(stat.S_ISREG(info.st_mode) and 0 < info.st_size <= 128 * 1024 * 1024,
                "Invalid release archive file")
        archive_hash = hashlib.sha256()
        for chunk in iter(lambda: stream.read(1024 * 1024), b""):
            archive_hash.update(chunk)
        require(archive_hash.hexdigest() == digest.lower(), "Release archive SHA-256 mismatch")
        stream.seek(0)
        with tarfile.open(fileobj=stream, mode="r:gz") as package:
            for member in package:
                name = member.name.removeprefix("./")
                if not name.startswith(root) or name[len(root):] not in sizes:
                    continue
                suffix = name[len(root):]
                limit = sizes[suffix]
                packed_limit = limit + 65536 if suffix.endswith(".xz") else limit
                require(member.isfile() and suffix not in results and
                        0 < member.size <= packed_limit, f"Invalid or duplicate archive asset: {suffix}")
                with package.extractfile(member) as source:
                    data = source.read(packed_limit + 1)
                require(len(data) == member.size, f"Truncated archive asset: {suffix}")
                if suffix.endswith(".xz"):
                    decoder = lzma.LZMADecompressor(format=lzma.FORMAT_XZ,
                                                   memlimit=64 * 1024 * 1024)
                    data = decoder.decompress(data, max_length=limit + 1)
                    require(decoder.eof and not decoder.unused_data,
                            f"Invalid XZ stream: {suffix}")
                require(len(data) == limit, f"Unexpected asset size: {suffix}")
                results[suffix] = data
    require(results.keys() == sizes.keys(), "Missing upstream release assets")
    return results["boot/boot.img"], results["boot/core.img.xz"], results["ventoy/ventoy.disk.img.xz"]


def release_boot(boot, core):
    """Port the explicit MBR/GPT writes in INSTALL/tool/VentoyWorker.sh.

    GPT writes the first 2014 sectors of core at LBA 34 (not a slice starting
    at sector 33), then patches absolute disk byte 17908. MBR starts at LBA 1.
    """
    require(len(core) == (CORE_END - 1) * SECTOR and any(core),
            "Invalid release core template")
    mbr = normalized_bootstrap(boot)
    gpt = bytearray(mbr)
    gpt[92] = 0x22
    gpt_core = bytearray(core[:(CORE_END - CORE_START["gpt"]) * SECTOR])
    gpt_core[17908 - CORE_START["gpt"] * SECTOR] = 0x23
    suffix = bytes(70) + b"\x55\xaa"
    return {"boot-mbr.img": mbr + suffix, "core-mbr.img": core,
            "boot-gpt.img": bytes(gpt) + suffix, "core-gpt.img": bytes(gpt_core)}


def plain_efi(image):
    """Apply the file-level changes in vtoycli/partresize.c secureboot_proc.

    Rename the original real GRUB binaries into the fallback paths after removing
    the shim files. Unlike upstream's delete-and-rewrite, this retains the files'
    original FAT timestamps and contents. Only a private regular image is edited.
    """
    with tempfile.TemporaryDirectory() as tmp:
        path = Path(tmp) / "efi.img"
        path.write_bytes(image)

        def run(command, *arguments):
            return subprocess.run([command, "-i", str(path), *arguments],
                                  capture_output=True, check=True, timeout=30).stdout

        def listing(directory):
            return {line.decode("ascii").strip().casefold()
                    for line in run("mdir", "-a", "-b", "::" + directory).splitlines()}

        def read(name):
            return run("mcopy", "::" + name, "-")

        boot_dir = "/EFI/BOOT/"
        before = listing(boot_dir)
        root = listing("/")
        config = read("/grub/grub.cfg")
        # Preserve other architectures and all unrelated EFI bootstrap files.
        originals = {}
        expected = set(before)
        for arch, extras in (("x64", ("MokManager.efi", "mmx64.efi")),
                             ("ia32", ("mmia32.efi",))):
            real = boot_dir + f"grub{arch}_real.efi"
            fallback = boot_dir + f"BOOT{arch.upper()}.EFI"
            real_key, fallback_key = ("::" + name.casefold() for name in (real, fallback))
            require(real_key in before and fallback_key in before,
                    f"Missing upstream {arch} shim/GRUB pair")
            payload = read(real)
            require(payload.startswith(b"MZ") and len(payload) <= EFI_SIZE,
                    f"Invalid upstream {arch} GRUB executable")
            originals[fallback] = payload
            for name in (fallback, boot_dir + f"grub{arch}.efi",
                         *(boot_dir + extra for extra in extras)):
                key = "::" + name.casefold()
                if key in before:
                    run("mdel", "::" + name)
                    expected.discard(key)
            run("mren", "::" + real, "::" + fallback)
            expected.discard(real_key)
            expected.add(fallback_key)

        enrollment = "/ENROLL_THIS_KEY_IN_MOKMANAGER.cer"
        enroll_key = "::" + enrollment.casefold()
        if enroll_key in root:
            run("mdel", "::" + enrollment)
            root.remove(enroll_key)
        require(listing("/") == root and listing(boot_dir) == expected,
                "Unexpected changes to EFI file inventory")
        require(read("/grub/grub.cfg") == config, "GRUB configuration changed")
        for name, payload in originals.items():
            require(read(name) == payload, f"Plain EFI executable verification failed: {name}")
        # For each untouched boot file, compare against the original image.
        original = Path(tmp) / "original.img"
        original.write_bytes(image)
        for key in expected - {"::" + name.casefold() for name in originals}:
            if key.endswith("/"):
                continue
            original_content = subprocess.run(["mcopy", "-i", str(original), key, "-"],
                                              capture_output=True, check=True, timeout=30).stdout
            require(run("mcopy", key, "-") == original_content, f"Unrelated EFI file changed: {key}")
        result = bounded(path, EFI_SIZE)
        require(len(result) == EFI_SIZE, "Plain EFI image size changed")
        return result


def write_assets(output, version, outputs, efi_images):
    manifest = {"format": "1", "version": version}
    for scheme, start in CORE_START.items():
        manifest[f"core-{scheme}.img.lba"] = str(start)
    for mode, efi in efi_images.items():
        name = f"efi-{mode}.img.gz"
        buffer = io.BytesIO()
        with gzip.GzipFile(filename="", mode="wb", fileobj=buffer,
                           compresslevel=9, mtime=0) as stream:
            stream.write(efi)
        packed = buffer.getvalue()
        require(len(packed) <= EFI_SIZE + 65536, "Compressed EFI exceeds loader limit")
        outputs[name] = packed
        manifest[f"efi-{mode}.img.sha256"] = sha(efi)
    for name, data in outputs.items():
        manifest[name + ".sha256"] = sha(data)
    manifest_bytes = "".join(f"{k}={v}\n" for k, v in sorted(manifest.items())).encode("ascii")
    require(not output.exists(), "Output already exists; use a fresh directory")
    output.parent.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(dir=output.parent) as tmp:
        staging = Path(tmp) / "ventoy"
        staging.mkdir()
        for name, data in outputs.items():
            (staging / name).write_bytes(data)
        (staging / "manifest.properties").write_bytes(manifest_bytes)
        staging.rename(output)
    print("Manifest SHA-256:", sha(manifest_bytes))
    print("Review and pin this digest independently in release configuration.")


def prepare_release(args):
    boot, core, secure = released_assets(args.archive, args.version, args.archive_sha256)
    require(inspect_efi(secure, True) == args.version, "Upstream embedded version mismatch")
    plain = plain_efi(secure)
    require(inspect_efi(plain, False) == args.version, "Plain EFI embedded version mismatch")
    write_assets(args.output, args.version, release_boot(boot, core),
                 {"secure": secure, "plain": plain})


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    source = parser.add_mutually_exclusive_group(required=True)
    source.add_argument("--release", type=Path, help="Extracted trusted upstream Linux release")
    source.add_argument("--archive", type=Path, help="Authenticated upstream Linux release archive")
    parser.add_argument("--version", help="Expected upstream release version (archive mode)")
    parser.add_argument("--archive-sha256", help="Independently trusted archive digest (archive mode)")
    for scheme in ("mbr", "gpt"):
        for mode in ("secure", "plain"):
            parser.add_argument(f"--{scheme}-{mode}", type=Path)
    parser.add_argument("--output", type=Path, default=Path(__file__).resolve().parents[1]
                        / "app/src/main/assets/ventoy")
    args = parser.parse_args()
    references = [args.mbr_secure, args.mbr_plain, args.gpt_secure, args.gpt_plain]
    if args.archive:
        require(args.version and args.archive_sha256 and not any(references),
                "Archive mode requires version and archive digest without reference images")
        prepare_release(args)
        return
    require(all(references) and not args.version and not args.archive_sha256,
            "Reference mode requires all four reference images")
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
    images = {}
    for scheme in ("mbr", "gpt"):
        variants = {}
        for mode in ("secure", "plain"):
            mbr, core, start, efi = extract(getattr(args, f"{scheme}_{mode}"), scheme)
            require(inspect_efi(efi, mode == "secure") == version,
                    "Reference installation version mismatch")
            variants[mode] = (normalized_bootstrap(mbr), core, start)
            if mode in images:
                require(images[mode] == efi, "EFI differs between partition schemes")
            images[mode] = efi
        require(variants["secure"] == variants["plain"],
                "Boot assets differ between Secure Boot modes")
        bootstrap, core, _ = variants["secure"]
        outputs[f"boot-{scheme}.img"] = bootstrap + bytes(70) + b"\x55\xaa"
        outputs[f"core-{scheme}.img"] = core
    write_assets(args.output, version, outputs, images)


if __name__ == "__main__":
    try:
        main()
    except (OSError, ValueError, lzma.LZMAError, tarfile.TarError, subprocess.SubprocessError) as exc:
        raise SystemExit(f"Asset preparation failed: {exc}") from exc
