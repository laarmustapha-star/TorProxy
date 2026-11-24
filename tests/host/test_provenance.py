#!/usr/bin/env python3
"""Reject wrong engine versions, ABIs and 16 KiB alignments before packaging."""
import importlib.util
import struct
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path
ROOT = Path(__file__).resolve().parents[2]
spec = importlib.util.spec_from_file_location("provenance", ROOT / "scripts/native_provenance.py")
provenance = importlib.util.module_from_spec(spec)
spec.loader.exec_module(provenance)

class NativeOutputTests(unittest.TestCase):
    def fixture(self, abi="arm64-v8a", alignment=16384, version=None):
        cls, machine = provenance.ABIS[abi]
        content = bytearray(256)
        content[:6] = b"\x7fELF" + bytes([cls, 1])
        struct.pack_into("<HH", content, 16, 3, machine)
        if cls == 2:
            struct.pack_into("<Q", content, 32, 64)
            struct.pack_into("<HH", content, 54, 56, 1)
            struct.pack_into("<I", content, 64, 1)
            struct.pack_into("<Q", content, 64 + 48, alignment)
        content.extend(provenance.VERSION if version is None else version)
        return content

    def test_rejects_changed_build_source_before_writing_a_receipt(self):
        receipt = ROOT / provenance.RECEIPT
        before = receipt.read_bytes() if receipt.exists() else None
        result = subprocess.run([sys.executable, str(ROOT / "scripts/native_provenance.py"),
                                 "record", str(ROOT), "0" * 64],
                                capture_output=True, text=True)
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("sources changed during the build", result.stderr)
        self.assertEqual(receipt.read_bytes() if receipt.exists() else None, before)

    def test_rejects_current_old_engine_identifier(self):
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp) / "engine.so"
            path.write_bytes(self.fixture(version=b"proxyengine/0.3.0 + tun2proxy/0.7.19"))
            with self.assertRaisesRegex(ValueError, "stale"):
                provenance.inspect_library(path, "arm64-v8a")

    def test_rejects_wrong_abi(self):
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp) / "engine.so"
            path.write_bytes(self.fixture("x86_64"))
            with self.assertRaisesRegex(ValueError, "architecture"):
                provenance.inspect_library(path, "arm64-v8a")

    def test_checks_load_segment_alignment(self):
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp) / "engine.so"
            path.write_bytes(self.fixture(alignment=4096))
            with self.assertRaisesRegex(ValueError, "alignment"):
                provenance.inspect_library(path, "arm64-v8a")
            path.write_bytes(self.fixture())
            self.assertEqual(len(provenance.inspect_library(path, "arm64-v8a")), 64)

if __name__ == "__main__":
    unittest.main()
