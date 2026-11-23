#!/usr/bin/env python3
"""Record or verify TorProxy's native source and every packaged ABI."""
import hashlib
import json
import struct
import sys
from pathlib import Path

ABIS = {"arm64-v8a": (2, 183), "armeabi-v7a": (1, 40), "x86": (1, 3), "x86_64": (2, 62)}
VERSION = b"proxyengine/0.4.0 + tun2proxy/0.7.19-torproxy.1"
RECEIPT = "app/src/main/jniLibs/torproxy-native-build.json"

def digest(data):
    return hashlib.sha256(data).hexdigest()

def source_fingerprint(root):
    files = []
    for directory in ["native/engine-rs", "third_party/tun2proxy", "third_party/ipstack"]:
        base = root / directory
        for name in ["Cargo.toml", "build.rs"]:
            files.append(base / name)
        files.extend((base / "src").rglob("*.rs"))
    files += [root / "native/engine-rs/Cargo.lock", root / "scripts/build_native_android.sh",
              root / "scripts/build_native_android.ps1", root / "scripts/native_provenance.py",
              root / "app/build.gradle"]
    entries = [{"path": path.relative_to(root).as_posix(), "sha256": digest(path.read_bytes())}
               for path in sorted(files)]
    return digest(json.dumps(entries, sort_keys=True, separators=(",", ":")).encode())

def inspect_library(path, abi):
    data = path.read_bytes()
    if data[:4] != b"\x7fELF":
        raise ValueError(f"{abi}: native output is not ELF")
    elf_class, machine = ABIS[abi]
    if data[4] != elf_class or data[5] != 1 or struct.unpack_from("<H", data, 18)[0] != machine:
        raise ValueError(f"{abi}: wrong ELF architecture")
    if struct.unpack_from("<H", data, 16)[0] != 3:
        raise ValueError(f"{abi}: native output is not a shared library")
    if VERSION not in data:
        raise ValueError(f"{abi}: stale TorProxy engine version")
    if elf_class == 2:
        offset = struct.unpack_from("<Q", data, 32)[0]
        size, count = struct.unpack_from("<HH", data, 54)
        loads = []
        for n in range(count):
            pos = offset + n * size
            if struct.unpack_from("<I", data, pos)[0] == 1:
                alignment = struct.unpack_from("<Q", data, pos + 48)[0]
                loads.append(alignment)
        if not loads or any(alignment < 16384 for alignment in loads):
            raise ValueError(f"{abi}: ELF load segments do not meet 16 KiB alignment")
    return digest(data)

def main():
    if len(sys.argv) not in {3, 4} or sys.argv[1] not in {"record", "verify", "fingerprint"}:
        raise ValueError("Usage: native_provenance.py record|verify|fingerprint PROJECT_ROOT [EXPECTED_SOURCE_SHA256]")
    mode, root = sys.argv[1], Path(sys.argv[2]).resolve()
    source_sha = source_fingerprint(root)
    if mode == "fingerprint":
        print(source_sha)
        return
    if len(sys.argv) == 4 and source_sha != sys.argv[3]:
        raise ValueError("Native sources changed during the build. Rebuild from an unchanged source tree.")
    value = {
        "schema": 1, "engineVersion": VERSION.decode(),
        "sourceSha256": source_sha,
        "libraries": {abi: inspect_library(root / "app/src/main/jniLibs" / abi / "libproxyengine.so", abi)
                      for abi in ABIS}
    }
    receipt = root / RECEIPT
    if mode == "record":
        temporary = receipt.with_suffix(".tmp")
        temporary.write_text(json.dumps(value, indent=2) + "\n")
        temporary.replace(receipt)
    elif not receipt.exists() or json.loads(receipt.read_text()) != value:
        raise ValueError("Native source/binary receipt is missing or stale. Rebuild TorProxy native libraries.")
    print(f"TorProxy native {mode}: PASS (4 ABIs, matching source, engine version and ELF alignment)")

if __name__ == "__main__":
    try:
        main()
    except (ValueError, OSError, struct.error, json.JSONDecodeError) as error:
        print(f"TorProxy native verification failed: {error}", file=sys.stderr)
        sys.exit(1)
