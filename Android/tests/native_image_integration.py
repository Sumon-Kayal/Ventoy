#!/usr/bin/env python3
"""Run host native integration on new regular-file disk images only.

Synthetic assets exercise the engine in CI; a separately pinned manifest
is mandatory when using upstream assets. Synthetic results never establish
bootability or authenticate an upstream Ventoy release.
"""
import argparse
import gzip
import hashlib
import json
import os
import re
import struct
import subprocess
import tempfile
from pathlib import Path
import zlib

SECTOR = 512
SECTORS = 524288
EFI_BYTES = 32 * 1024 * 1024


def require(condition, message):
    if not condition:
        raise ValueError(message)


def sha(data):
    return hashlib.sha256(data).hexdigest()


def bounded(path, limit):
    require(path.is_file() and not path.is_symlink(), f"not a regular asset: {path}")
    with path.open("rb") as stream:
        data = stream.read(limit + 1)
    require(0 < len(data) <= limit, f"invalid asset size: {path}")
    return data


def authenticate(root, digest):
    data = bounded(root / "manifest.properties", 16384)
    require(re.fullmatch(r"[0-9a-fA-F]{64}", digest) and sha(data) == digest.lower(),
            "untrusted manifest")
    props = {}
    for line in data.decode("ascii").splitlines():
        if not line or line.startswith("#"):
            continue
        key, sep, value = line.partition("=")
        require(sep and key not in props, f"invalid manifest entry: {key}")
        props[key] = value
    require(props.get("format") == "1" and
            re.fullmatch(r"[0-9][A-Za-z0-9._-]{0,62}", props.get("version", "")),
            "manifest metadata")
    assets = {}
    for scheme, start in (("mbr", 1), ("gpt", 34)):
        require(props.get(f"core-{scheme}.img.lba") == str(start), "core LBA")
        for kind, limit in (("boot", 512), ("core", (2048 - start) * 512)):
            name = f"{kind}-{scheme}.img"
            blob = bounded(root / name, limit)
            require(sha(blob) == props.get(name + ".sha256", "").lower(), f"untrusted {name}")
            assets[name] = blob
        boot, core = assets[f"boot-{scheme}.img"], assets[f"core-{scheme}.img"]
        require(len(boot) == 512 and boot[510:] == b"\x55\xaa" and not any(boot[384:400])
                and len(core) % 512 == 0, "boot/core geometry")
        if scheme == "gpt":
            require(boot[92] == 0x22 and core[500] == 0x23, "GPT patches")
    for mode in ("plain", "secure"):
        name = f"efi-{mode}.img.gz"
        blob = bounded(root / name, EFI_BYTES + 65536)
        require(sha(blob) == props.get(name + ".sha256", "").lower(), f"untrusted {name}")
        import io
        with gzip.GzipFile(fileobj=io.BytesIO(blob)) as stream:
            raw = stream.read(EFI_BYTES + 1)
        require(len(raw) == EFI_BYTES and sha(raw) == props.get(name[:-3] + ".sha256", "").lower(),
                f"untrusted raw {name}")
        assets[name[:-3]] = raw
    return props["version"], assets


def synthetic_efi(secure, version):
    """Minimal FAT16 fixture; no actual firmware or bootable executable."""
    image = bytearray(EFI_BYTES)
    def p16(offset, value):
        struct.pack_into("<H", image, offset, value)
    def p32(offset, value):
        struct.pack_into("<I", image, offset, value)
    def cluster(number):
        return (97 + (number - 2) * 4) * 512
    def entry(offset, name, attr, number, length=0):
        image[offset:offset+11] = name.encode("ascii")
        image[offset+11] = attr
        p16(offset+26, number)
        p32(offset+28, length)
    image[:11] = b"\xeb\x3c\x90MSDOS5.0"
    p16(11, 512); image[13] = 4; p16(14, 1); image[16] = 1
    p16(17, 512); image[21] = 0xf8; p16(22, 64); p16(24, 32)
    p16(26, 64); p32(32, 65536); image[510:512] = b"\x55\xaa"
    p16(512, 0xfff8)
    for i in range(1, 8):
        p16(512+i*2, 0xffff)
    entry(65*512, "EFI        ", 16, 2)
    entry(65*512+32, "GRUB       ", 16, 3)
    entry(cluster(2), "BOOT       ", 16, 4)
    config = f"set VENTOY_VERSION={version}\n".encode()
    entry(cluster(3), "GRUB    CFG", 32, 5, len(config))
    entry(cluster(4), "BOOTX64 EFI", 32, 6, 2)
    image[cluster(5):cluster(5)+len(config)] = config
    image[cluster(6):cluster(6)+2] = b"MZ"
    if secure:
        shortname, name = "GRUBX6~1EFI", "grubx64_real.efi"
        checksum = 0
        for c in shortname.encode():
            checksum = (((checksum & 1) << 7) + (checksum >> 1) + c) & 255
        offsets = [1,3,5,7,9,14,16,18,20,22,24,28,30]
        for index, sequence in enumerate((2, 1)):
            pos = cluster(4)+32+32*index
            image[pos] = sequence | (64 if sequence == 2 else 0)
            image[pos+11] = 15; image[pos+13] = checksum
            for k, offset in enumerate(offsets):
                n = (sequence-1)*13+k
                p16(pos+offset, ord(name[n]) if n < len(name) else 0 if n == len(name) else 65535)
        entry(cluster(4)+96, shortname, 32, 7, 2)
        image[cluster(7):cluster(7)+2] = b"MZ"
    return bytes(image)


def synthetic_assets():
    version = "1.0.100"
    assets = {}
    for scheme, start in (("mbr", 1), ("gpt", 34)):
        boot = bytearray(512); core = bytearray(b"\x37" * ((2048-start)*512))
        boot[:384] = b"\x42"*384; boot[510:] = b"\x55\xaa"
        if scheme == "gpt":
            boot[92] = 0x22; core[500] = 0x23
        assets[f"boot-{scheme}.img"] = bytes(boot)
        assets[f"core-{scheme}.img"] = bytes(core)
    assets["efi-plain.img"] = synthetic_efi(False, version)
    assets["efi-secure.img"] = synthetic_efi(True, version)
    return version, assets


def read_at(stream, lba, count=1):
    stream.seek(lba*512)
    data = stream.read(count*512)
    require(len(data) == count*512, "truncated image")
    return data


def check_gpt(stream):
    arrays = []
    for header_lba, table_lba, alternate in ((1,2,SECTORS-1),(SECTORS-1,SECTORS-33,1)):
        hdr = bytearray(read_at(stream, header_lba))
        require(hdr[:8] == b"EFI PART", "GPT signature")
        revision, size, crc = struct.unpack_from("<III", hdr, 8)
        require(revision == 0x10000 and 92 <= size <= 512, "GPT revision/size")
        hdr[16:20] = bytes(4)
        require(zlib.crc32(hdr[:size]) == crc, "GPT header CRC")
        require(struct.unpack_from("<QQ", hdr,24) == (header_lba,alternate), "GPT header locations")
        require(struct.unpack_from("<QII",hdr,72) == (table_lba,128,128), "GPT entry layout")
        entries = read_at(stream,table_lba,32)
        require(zlib.crc32(entries) == struct.unpack_from("<I",hdr,88)[0], "GPT table CRC")
        arrays.append(entries)
    require(arrays[0] == arrays[1] and not any(arrays[0][256:]), "GPT copy or extra entry")
    require(arrays[0][183]&0x80, "GPT EFI hidden bit")
    a,b=struct.unpack_from("<QQ",arrays[0],32)
    c,d=struct.unpack_from("<QQ",arrays[0],160)
    return a,b-a+1,c,d-c+1


def inspect(stream, scheme):
    mbr=read_at(stream,0)
    require(mbr[510:] == b"\x55\xaa" and any(mbr[384:400]),"MBR signature or UUID")
    if scheme=="gpt":
        require(mbr[450]==0xee,"protective MBR")
        layout=check_gpt(stream)
    else:
        require(mbr[446]==0x80 and mbr[450]==7 and mbr[466] in (0x0e,0xef),"MBR partition types")
        a,n=struct.unpack_from("<II",mbr,454)
        c,m=struct.unpack_from("<II",mbr,470)
        layout=a,n,c,m
    a,n,c,m=layout
    require(a==2048 and n>0 and c==a+n and m==65536 and
            c+m<SECTORS-(33 if scheme=="gpt" else 0),"partition bounds")
    exfat=read_at(stream,a)
    require(exfat[3:11]==b"EXFAT   " and exfat[510:]==b"\x55\xaa" and
            struct.unpack_from("<QQ",exfat,64)==(a,n),"exFAT boot geometry")
    return layout,mbr[384:400]


def compare(before, after, scheme, assets):
    with before.open("rb") as old,after.open("rb") as new:
        layout,uuid=inspect(old,scheme)
        require(inspect(new,scheme)==(layout,uuid),"geometry or UUID changed")
        a,n,c,m=layout
        require(read_at(old,c,m)==assets["efi-plain.img"],"initial EFI differs")
        require(read_at(new,c,m)==assets["efi-secure.img"],"updated EFI differs")
        require(read_at(new,2040,8)==b"\xa5"*4096,"reserved boot sectors overwritten")
        require(read_at(new,c-1)==read_at(new,c+m)==b"\xa5"*512,"lost sentinels")
        start=34 if scheme=="gpt" else 1
        template=bytearray(assets[f"boot-{scheme}.img"][:440])
        template[384:400]=uuid
        require(read_at(old,0)[:440]==read_at(new,0)[:440]==template,
                "bootstrap mismatch")
        core=assets[f"core-{scheme}.img"]
        full_count=len(core)//512
        # The test sentinels overwrite the reserved final eight sectors after installation.
        effective=min(full_count,2040-start)
        require(read_at(old,start,effective)==read_at(new,start,effective)==core[:effective*512],
                "core mismatch")
        # Update can change exactly the bootstrap and core below 2040 and EFI.
        require(read_at(old,0)[384:400]==read_at(new,0)[384:400] and
                read_at(old,0)[440:]==read_at(new,0)[440:],"sector-zero metadata changed")
        for lo,hi in ((1,start),(2040,c),(c+m,SECTORS)):
            for pos in range(lo,hi,128):
                count=min(128,hi-pos)
                require(read_at(old,pos,count)==read_at(new,pos,count),
                        f"protected sectors changed at LBA {pos}")
    def file_digest(path):
        with path.open("rb") as stream:
            return hashlib.file_digest(stream,"sha256").hexdigest()
    return {"scheme":scheme,"data_start":a,"data_sectors":n,"efi_start":c,"efi_sectors":m,
            "uuid":uuid.hex(),"protected_regions":"unchanged",
            "installed_sha256":file_digest(before),"updated_sha256":file_digest(after)}


def main():
    p=argparse.ArgumentParser(description=__doc__)
    p.add_argument("--driver",type=Path,required=True)
    p.add_argument("--output",type=Path,required=True)
    p.add_argument("--assets",type=Path)
    p.add_argument("--manifest-sha256")
    args=p.parse_args()
    require(bool(args.assets)==bool(args.manifest_sha256),"assets and independently trusted digest are both required")
    trusted=bool(args.assets)
    version,assets=authenticate(args.assets,args.manifest_sha256) if trusted else synthetic_assets()
    args.output.mkdir(parents=True,exist_ok=False)
    reports=[]
    with tempfile.TemporaryDirectory(prefix="ventoy-authenticated-") as tmp:
        root=Path(tmp)
        for name,data in assets.items():
            (root/name).write_bytes(data)
        for scheme in ("mbr","gpt"):
            after=args.output/f"{scheme}-updated.img";before=args.output/f"{scheme}-installed.img"
            reinstalled=args.output/f"{scheme}-reinstalled.img"
            command=[str(args.driver.resolve()),str(reinstalled),str(before),scheme,version,
                     str(root/f"boot-{scheme}.img"),str(root/f"core-{scheme}.img"),
                     str(root/"efi-plain.img"),sha(assets["efi-plain.img"]),
                     str(root/"efi-secure.img"),sha(assets["efi-secure.img"]),str(after)]
            subprocess.run(command,check=True,timeout=180)
            result=compare(before,after,scheme,assets)
            with reinstalled.open("rb") as stream:
                (a,n,c,m), uuid=inspect(stream,scheme)
                require((a,n,c,m)==(result["data_start"],result["data_sectors"],
                        result["efi_start"],result["efi_sectors"]) and
                        uuid.hex()!=result["uuid"] and read_at(stream,c,m)==assets["efi-plain.img"],
                        "reinstall geometry, UUID or EFI")
            result["reinstalled_uuid"]=uuid.hex()
            reports.append(result)
    report={"asset_mode":"externally-pinned" if trusted else "synthetic-not-bootable",
            "manifest_sha256":args.manifest_sha256,"version":version,
            "source_commit":os.environ.get("GITHUB_SHA"),"cases":reports}
    (args.output/"report.json").write_text(json.dumps(report,indent=2)+"\n")
    print(json.dumps(report,indent=2))


if __name__=="__main__":
    main()
