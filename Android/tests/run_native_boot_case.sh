#!/usr/bin/env bash
# Boot only an explicitly prepared disposable regular image under QEMU TCG.
set -euo pipefail
image="$(realpath -- "${1:?regular disk image required}")"
firmware="${2:?bios or uefi required}"
observation="$(realpath -m -- "${3:?new diagnostic directory required}")"
[[ -f "$image" && ! -b "$image" && ! -e "$observation" ]]
[[ "$firmware" == bios || "$firmware" == uefi ]]
mkdir -p "$observation"
args=(-machine 'q35,accel=tcg' -m 1024 -nic none -snapshot -display none
      -drive "file=$image,format=raw,if=none,id=stick"
      -device qemu-xhci -device 'usb-storage,drive=stick,bootindex=1'
      -monitor none -qmp "unix:$observation/qmp.sock,server=on,wait=off"
      -serial "file:$observation/serial.log" -no-reboot)
if [[ "$firmware" == uefi ]]; then
  cp /usr/share/OVMF/OVMF_VARS_4M.fd "$observation/vars.fd"
  args+=(-drive 'if=pflash,format=raw,readonly=on,file=/usr/share/OVMF/OVMF_CODE_4M.fd'
         -drive "if=pflash,format=raw,file=$observation/vars.fd")
fi
qemu-system-x86_64 "${args[@]}" > "$observation/qemu.log" 2>&1 &
pid=$!
trap 'kill "$pid" 2>/dev/null || true; wait "$pid" 2>/dev/null || true' EXIT
python3 -B "$(dirname "$0")/native_verify_iso_boot.py" \
  --socket "$observation/qmp.sock" --serial "$observation/serial.log" \
  --output "$observation" --timeout 180
