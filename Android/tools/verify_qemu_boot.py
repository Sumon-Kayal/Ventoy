"""Verify a Ventoy menu through QMP screenshots and OCR."""
import argparse
import json
from pathlib import Path
import re
import socket
import subprocess
import time


def menu_detected(text):
    normalized = re.sub(r"[^a-z0-9]", "", text.lower())
    return ("ventoy" in normalized and "ventoytestiso" in normalized
            and ("f2" in normalized or "f3" in normalized))


def receive(stream):
    while True:
        line = stream.readline()
        if not line:
            raise EOFError("QMP connection closed")
        message = json.loads(line)
        if "event" not in message:
            return message


def execute(stream, command, arguments=None):
    request = {"execute": command}
    if arguments is not None:
        request["arguments"] = arguments
    stream.write(json.dumps(request).encode() + b"\n")
    stream.flush()
    reply = receive(stream)
    if "return" not in reply:
        raise RuntimeError(f"QMP {command}: {reply}")


def verify(socket_path, output, timeout):
    deadline = time.monotonic() + timeout
    output.mkdir(parents=True, exist_ok=True)
    with socket.socket(socket.AF_UNIX) as client:
        client.settimeout(5)
        while True:
            try:
                client.connect(socket_path)
                break
            except (FileNotFoundError, ConnectionRefusedError):
                if time.monotonic() >= deadline:
                    raise TimeoutError("QMP socket unavailable")
                time.sleep(0.5)
        with client.makefile("rwb") as stream:
            if "QMP" not in receive(stream):
                raise RuntimeError("Missing QMP greeting")
            execute(stream, "qmp_capabilities")
            while time.monotonic() < deadline:
                screenshot = (output / "screen.ppm").resolve()
                execute(stream, "screendump", {"filename": str(screenshot)})
                result = subprocess.run(
                    ["tesseract", str(screenshot), "stdout", "-l", "eng", "--psm", "11"],
                    capture_output=True, text=True, check=True, timeout=15,
                )
                with (output / "ocr.log").open("a", encoding="utf-8") as log:
                    log.write(result.stdout + "\n---\n")
                if menu_detected(result.stdout):
                    print("Ventoy menu and test ISO detected")
                    return
                time.sleep(3)
    raise TimeoutError("Ventoy menu not detected before timeout")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--socket", required=True)
    parser.add_argument("--output", type=Path, required=True)
    parser.add_argument("--timeout", type=int, default=120)
    args = parser.parse_args()
    if args.timeout <= 0:
        parser.error("timeout must be positive")
    verify(args.socket, args.output, args.timeout)
