#!/usr/bin/env python3
"""Check that a TorProxy APK actually packages all four corrected native ABIs."""
import sys
import tempfile
import zipfile
from pathlib import Path
from native_provenance import ABIS, inspect_library

def verify(path):
    with zipfile.ZipFile(path) as archive, tempfile.TemporaryDirectory() as temp:
        for abi in ABIS:
            name = f"lib/{abi}/libproxyengine.so"
            member = archive.getinfo(name)
            if member.compress_type != zipfile.ZIP_STORED:
                raise ValueError(f"{abi}: native APK member must be uncompressed")
            with open(path, "rb") as file:
                file.seek(member.header_offset + 26)
                import struct
                filename_length, extra_length = struct.unpack("<HH", file.read(4))
            data_offset = member.header_offset + 30 + filename_length + extra_length
            if abi in {"arm64-v8a", "x86_64"} and data_offset % 16384 != 0:
                raise ValueError(f"{abi}: native APK member is not aligned to 16 KiB")
            local = Path(temp) / f"{abi}.so"
            local.write_bytes(archive.read(name))
            inspect_library(local, abi)
    print("TorProxy APK native verification: PASS (4 ABI versions, ELF and APK alignment)")

if __name__ == "__main__":
    try:
        if len(sys.argv) != 2:
            raise ValueError("Usage: verify_torproxy_apk.py APK_PATH")
        verify(Path(sys.argv[1]))
    except (ValueError, OSError, KeyError, zipfile.BadZipFile) as error:
        print(f"TorProxy APK verification failed: {error}", file=sys.stderr)
        sys.exit(1)
