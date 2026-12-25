import io
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch

from verify_qemu_boot import execute, menu_detected, receive, verify


class MenuDetectionTest(unittest.TestCase):
    def test_menu(self):
        self.assertTrue(menu_detected("Ventoy 1.1.00\nventoy-test.iso\nF2 Browse"))

    def test_case_and_spacing(self):
        self.assertTrue(menu_detected("VENTOY\nventoy - test . iso\nF3 TreeView"))

    def test_negative_screens(self):
        for screen in ("", "SeaBIOS", "OVMF Boot Manager", "No bootable device",
                       "Ventoy boot error", "Ventoy F2 Browse",
                       "ventoy-test.iso", "Ventoy ventoy-test.iso"):
            with self.subTest(screen=screen):
                self.assertFalse(menu_detected(screen))

    def test_qmp_events_are_skipped(self):
        stream = io.BytesIO(b'{"event":"RESET"}\n{"return":{}}\n')
        self.assertEqual(receive(stream), {"return": {}})

    def test_qmp_disconnect(self):
        with self.assertRaises(EOFError):
            receive(io.BytesIO())

    def test_qmp_command_error(self):
        stream = unittest.mock.Mock()
        stream.readline.return_value = b'{"error":{"desc":"failed"}}\n'
        with self.assertRaises(RuntimeError):
            execute(stream, "screendump")

    def test_missing_socket_times_out(self):
        with tempfile.TemporaryDirectory() as directory:
            output = Path(directory)
            with self.assertRaises(TimeoutError):
                verify(str(output / "missing.sock"), output, 0)


if __name__ == "__main__":
    unittest.main()
