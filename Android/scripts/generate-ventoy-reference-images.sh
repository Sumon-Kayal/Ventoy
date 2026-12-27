#!/usr/bin/env bash
# Run only inside a disposable Linux VM with trusted upstream release files.
set -euo pipefail
umask 077
export LC_ALL=C

die() { printf 'Reference generation failed: %s\n' "$*" >&2; exit 1; }
[[ $# == 3 && $1 == --disposable-vm ]] ||
    die "Usage: bash $0 --disposable-vm RELEASE_DIRECTORY OUTPUT_DIRECTORY"
[[ $EUID == 0 ]] || die "Root required inside disposable VM"
for cmd in losetup truncate blockdev lsblk findmnt udevadm sfdisk python3 mcopy mdir timeout realpath cp sync; do
    command -v "$cmd" >/dev/null || die "Missing dependency: $cmd"
done
release=$(realpath -e -- "$2")
output=$(realpath -m -- "$3")
script_dir=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)
[[ ! -e "$output" ]] || die "Output already exists"
for file in Ventoy2Disk.sh tool/VentoyWorker.sh tool/ventoy_lib.sh boot/boot.img boot/core.img.xz ventoy/ventoy.disk.img.xz ventoy/version; do
    [[ -f "$release/$file" ]] || die "Missing upstream file: $file"
done
version=$(cat "$release/ventoy/version")
[[ $version =~ ^[0-9][A-Za-z0-9._-]{0,62}$ ]] || die "Invalid upstream version"
work=$(mktemp -d /var/tmp/ventoy-android.XXXXXXXX)
loop=
image=
owned_loop() {
    [[ $loop =~ ^/dev/loop[0-9]+$ && -b $loop && -n $image ]] &&
        [[ $(losetup --noheadings --output BACK-FILE "$loop") == "$image" ]]
}
cleanup() {
    local status=$?
    trap - EXIT
    if [[ -n $loop ]]; then
        if owned_loop; then
            if ! losetup -d "$loop"; then
                printf 'Could not detach %s; retained %s\n' "$loop" "$work" >&2
                exit 1
            fi
        else
            printf 'Loop ownership uncertain; retained %s\n' "$work" >&2
            exit 1
        fi
    fi
    if (( status != 0 )); then
        printf 'Reference generation failed; retained %s\n' "$work" >&2
    else
        rm -rf -- "$work"
    fi
    exit "$status"
}
trap cleanup EXIT
trap 'exit 130' INT
trap 'exit 143' TERM

# Upstream installer modifies its tool directory; isolate it from the source.
cp -a -- "$release" "$work/release"
for scheme in mbr gpt; do
    for mode in secure plain; do
        image="$work/$scheme-$mode.img"
        truncate -s 256M -- "$image"
        loop=$(losetup --find --show --partscan --sector-size 512 "$image")
        owned_loop || die "Unexpected loop device ownership"
        [[ $(blockdev --getss "$loop") == 512 ]] || die "Unexpected sector size"
        [[ $(blockdev --getsize64 "$loop") == 268435456 ]] || die "Unexpected disk size"
        [[ $(lsblk -nr -o TYPE "$loop") == loop ]] || die "Reference disk not empty"
        if findmnt -rn -S "$loop" >/dev/null; then die "Reference device mounted"; fi
        options=(-i)
        if [[ $scheme == gpt ]]; then options+=(-g); fi
        if [[ $mode == secure ]]; then options+=(-s); else options+=(-S); fi
        printf 'Generating %s / %s on %s\n' "$scheme" "$mode" "$loop"
        owned_loop || die "Loop ownership changed"
        (
            cd "$work/release"
            printf 'y\ny\n' | timeout --kill-after=15s 300s bash ./Ventoy2Disk.sh "${options[@]}" "$loop"
        )
        owned_loop || die "Loop ownership changed during installation"
        sync
        blockdev --flushbufs "$loop"
        udevadm settle --timeout=30
        sfdisk --json "$loop" > "$work/layout.json"
        python3 - "$work/layout.json" "$scheme" <<'PY'
import json
import sys
with open(sys.argv[1], encoding="utf-8") as f:
    table = json.load(f)["partitiontable"]
parts = table["partitions"]
expected = "gpt" if sys.argv[2] == "gpt" else "dos"
if (table["label"] != expected or table.get("sectorsize", 512) != 512
        or len(parts) != 2 or parts[0]["start"] != 2048
        or parts[0]["size"] <= 0
        or parts[1]["start"] != parts[0]["start"] + parts[0]["size"]
        or parts[1]["size"] != 65536
        or parts[1]["start"] + parts[1]["size"] > 524288 - (33 if expected == "gpt" else 0)):
    raise SystemExit("Unexpected reference partition geometry")
PY
        if [[ -n $(lsblk -nr -o MOUNTPOINT "$loop" | tr -d '[:space:]') ]]; then
            die "Reference device has mounted filesystems"
        fi
        owned_loop || die "Loop ownership changed before detach"
        losetup -d "$loop"
        udevadm settle --timeout=30
        if [[ -n $(losetup -j "$image") ]]; then
            die "Reference image remains attached"
        fi
        loop=
        image=
    done
done

# Validate detached regular images before packaging. Use the same extraction
# contract as the packager, including GPT CRCs and the full boot region.
python3 - "$script_dir" "$work" "$version" <<'PY'
import importlib.util
from pathlib import Path
import sys

spec = importlib.util.spec_from_file_location(
    "prepare_assets", Path(sys.argv[1]) / "prepare-ventoy-assets.py")
module = importlib.util.module_from_spec(spec)
spec.loader.exec_module(module)
work = Path(sys.argv[2])
seen = set()
for scheme in ("mbr", "gpt"):
    for mode in ("secure", "plain"):
        path = work / f"{scheme}-{mode}.img"
        module.require(path.stat().st_size == 256 * 1024 * 1024,
                       "Unexpected reference image size")
        mbr, core, start, efi = module.extract(path, scheme)
        uuid = mbr[384:400]
        module.require(any(uuid) and uuid not in seen,
                       "Missing or duplicate reference disk UUID")
        seen.add(uuid)
        expected = 34 if scheme == "gpt" else 1
        module.require(start == expected and len(core) == (2048 - expected) * 512,
                       "Unexpected reference core extent")
        if scheme == "gpt":
            module.require(mbr[92] == 0x22 and core[500] == 0x23,
                           "Unexpected GPT bootloader patches")
        module.require(module.inspect_efi(efi, mode == "secure") == sys.argv[3],
                       "Reference version mismatch")
PY

# The packager independently validates the embedded version, EFI markers,
# geometry and hashes before publishing any assets.
python3 "$script_dir/prepare-ventoy-assets.py" \
    --release "$release" \
    --mbr-secure "$work/mbr-secure.img" \
    --mbr-plain "$work/mbr-plain.img" \
    --gpt-secure "$work/gpt-secure.img" \
    --gpt-plain "$work/gpt-plain.img" \
    --output "$output"
printf 'Reference asset packaging completed: %s\n' "$output"
