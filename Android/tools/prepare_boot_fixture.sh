#!/usr/bin/env bash
# Populate a disposable Ventoy image, never a physical disk.
set -euo pipefail
image="$(realpath -- "${1:?disk image required}")"
[[ -f "$image" && ! -b "$image" ]]
work="$(mktemp -d)"
loop=""
mounted=0
cleanup() {
  if (( mounted )); then sudo umount "$work/mount" || return 1; fi
  if [[ -n "$loop" ]]; then sudo losetup -d "$loop" || return 1; fi
  rm -rf -- "$work"
}
trap cleanup EXIT
mkdir "$work/source" "$work/mount"
printf 'Ventoy Android menu regression fixture\n' > "$work/source/README.txt"
# This ISO is a menu-listing fixture, not a bootable operating system.
xorriso -as mkisofs -quiet -V VENTOY_TEST -o "$work/ventoy-test.iso" "$work/source"
loop="$(sudo losetup --find --show --partscan "$image")"
partition="${loop}p1"
for ((i=0; i<50; i++)); do
  [[ -b "$partition" ]] && break
  sleep 0.2
done
[[ -b "$partition" ]]
[[ "$(sudo blkid -s TYPE -o value "$partition")" == exfat ]]
sudo mount -t exfat -o nosuid,nodev,noexec "$partition" "$work/mount"
mounted=1
sudo cp -- "$work/ventoy-test.iso" "$work/mount/ventoy-test.iso"
sudo cmp -- "$work/ventoy-test.iso" "$work/mount/ventoy-test.iso"
sudo umount "$work/mount"
mounted=0
