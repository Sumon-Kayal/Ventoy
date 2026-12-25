#!/usr/bin/env python3
"""Select a known ISO in Ventoy via QMP and require its serial execution marker."""
import argparse
import re
import socket
import subprocess
import sys
import time
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "tools"))
from verify_qemu_boot import execute, menu_detected, receive  # noqa: E402

MARKER = b"VENTOY_ANDROID_NATIVE_ISO_EXECUTED_95DAEC"


class MenuSelection:
    def __init__(self):
        self.selected = False
        self.normal_selected = False

    def action(self, text):
        normalized = re.sub(r"[^a-z0-9]", "", text.lower())
        if not self.selected and menu_detected(text):
            self.selected = True
            return "iso"
        if self.selected and not self.normal_selected and (
                "bootinnormalmode" in normalized or "normalmode" in normalized and
                "grub2mode" in normalized):
            self.normal_selected = True
            return "normal"
        return None


def marker_seen(path):
    if not path.is_file():
        return False
    with path.open("rb") as stream:
        # Retain a bounded tail; marker is printed immediately before halt.
        stream.seek(max(0, path.stat().st_size - 1024*1024))
        return MARKER in stream.read()


def verify(socket_path, serial, output, timeout):
    output.mkdir(parents=True, exist_ok=True)
    deadline = time.monotonic() + timeout
    state = MenuSelection()
    if marker_seen(serial):
        raise RuntimeError("Stale serial execution marker before Ventoy selection")

    def remaining(limit):
        available = deadline - time.monotonic()
        if available <= 0:
            raise TimeoutError("ISO execution marker not detected before timeout")
        return min(limit, available)

    with socket.socket(socket.AF_UNIX) as client:
        while True:
            client.settimeout(remaining(5))
            try:
                client.connect(str(socket_path))
                break
            except (FileNotFoundError, ConnectionRefusedError):
                time.sleep(remaining(0.5))
        with client.makefile("rwb") as stream:
            if "QMP" not in receive(stream):
                raise RuntimeError("Missing QMP greeting")
            execute(stream, "qmp_capabilities")
            while time.monotonic() < deadline:
                if state.selected and marker_seen(serial):
                    print("Ventoy selected the test ISO and its GRUB payload executed")
                    return
                screenshot = (output / "screen.ppm").resolve()
                client.settimeout(remaining(5))
                try:
                    execute(stream, "screendump", {"filename": str(screenshot)})
                except (EOFError, OSError, RuntimeError):
                    if state.selected and marker_seen(serial):
                        print("Ventoy selected the test ISO and its GRUB payload executed")
                        return
                    raise
                result = subprocess.run(
                    ["tesseract", str(screenshot), "stdout", "-l", "eng", "--psm", "11"],
                    capture_output=True, text=True, check=True, timeout=remaining(15))
                with (output/"ocr.log").open("a", encoding="utf-8") as log:
                    log.write(result.stdout + "\n---\n")
                action = state.action(result.stdout)
                if action:
                    client.settimeout(remaining(5))
                    execute(stream, "send-key", {"keys": [{"type": "qcode", "data": "ret"}]})
                    print(f"Selected {action} in Ventoy", flush=True)
                time.sleep(remaining(2))
    raise TimeoutError("ISO execution marker not detected before timeout")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--socket", type=Path, required=True)
    parser.add_argument("--serial", type=Path, required=True)
    parser.add_argument("--output", type=Path, required=True)
    parser.add_argument("--timeout", type=int, default=180)
    args = parser.parse_args()
    if args.timeout <= 0:
        parser.error("timeout must be positive")
    verify(args.socket,args.serial,args.output,args.timeout)
