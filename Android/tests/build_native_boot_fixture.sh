#!/usr/bin/env bash
# A tiny dual-firmware GRUB ISO with an execution marker (not a full OS).
set -euo pipefail
output="$(realpath -m -- "${1:?fresh ISO output path required}")"
[[ ! -e "$output" ]]
work="$(mktemp -d)"
trap 'rm -rf "$work"' EXIT
mkdir -p "$work/source/boot/grub"
cat > "$work/source/boot/grub/grub.cfg" <<'CFG'
set timeout=0
set default=0
menuentry 'Native Ventoy ISO execution test' {
    insmod serial
    serial --unit=0 --speed=115200
    terminal_output serial console
    echo VENTOY_ANDROID_NATIVE_ISO_EXECUTED_95DAEC
    sleep 5
    halt
}
CFG
# Supplying both installed platform directories allows grub-mkrescue to produce
# BIOS El Torito and UEFI boot images in the same ISO.
test -d /usr/lib/grub/i386-pc
test -d /usr/lib/grub/x86_64-efi
export SOURCE_DATE_EPOCH=1767225600
grub-mkrescue -o "$work/ventoy-test.iso" "$work/source"
test -s "$work/ventoy-test.iso"
# Publish without replacing an existing file.
( set -o noclobber; cat "$work/ventoy-test.iso" > "$output" )
sha256sum "$output"
