#!/usr/bin/env python3
"""Boot a disposable Ventoy disk image in QEMU for manual visual validation."""
import argparse
from pathlib import Path
import shutil
import subprocess
import tempfile

def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("image", type=Path)
    parser.add_argument("--firmware", choices=["bios", "uefi"], required=True)
    parser.add_argument("--ovmf-code", type=Path)
    parser.add_argument("--ovmf-vars", type=Path)
    parser.add_argument("--timeout", type=int, default=60)
    args = parser.parse_args()
    if not args.image.is_file() or args.image.stat().st_size < 64 * 1024 * 1024:
        parser.error("Expected a regular disk image of at least 64 MiB")
    if not 1 <= args.timeout <= 600:
        parser.error("Timeout must be 1-600 seconds")
    executable = shutil.which("qemu-system-x86_64")
    if executable is None:
        parser.error("qemu-system-x86_64 is required")
    with tempfile.TemporaryDirectory(prefix="ventoy-qemu-") as tmp:
        # Copy to a controlled filename; never expose a host block device.
        image = Path(tmp) / "disk.img"
        shutil.copyfile(args.image, image)
        command = [str(Path(executable).resolve()), "-machine", "q35,accel=tcg",
                   "-m", "1024", "-nic", "none", "-snapshot",
                   "-drive", f"file={image.name},format=raw,if=none,id=stick",
                   "-device", "qemu-xhci", "-device", "usb-storage,drive=stick,bootindex=1",
                   "-no-reboot"]
        if args.firmware == "uefi":
            if not args.ovmf_code or not args.ovmf_vars:
                parser.error("UEFI requires matching OVMF CODE and VARS images")
            code = Path(tmp) / "code.fd"
            variables = Path(tmp) / "vars.fd"
            shutil.copyfile(args.ovmf_code, code)
            shutil.copyfile(args.ovmf_vars, variables)
            command += ["-drive", f"if=pflash,format=raw,readonly=on,file={code.name}",
                        "-drive", f"if=pflash,format=raw,file={variables.name}"]
        print("Observe the Ventoy menu in the QEMU window; timeout is not a pass.", flush=True)
        try:
            result = subprocess.run(command, cwd=tmp, timeout=args.timeout, check=False, shell=False)
            print("QEMU exited:", result.returncode, "; boot result requires visual confirmation.")
            return result.returncode
        except subprocess.TimeoutExpired:
            print("Observation window ended; boot result unverified.")
            return 2

if __name__ == "__main__":
    raise SystemExit(main())
