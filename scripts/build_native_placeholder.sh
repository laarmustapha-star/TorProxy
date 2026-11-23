#!/usr/bin/env bash
set -euo pipefail

echo "This script is a handoff helper."
echo
echo "To complete the native engine on a developer machine:"
echo "1. Vendor tun2proxy v0.7.19 into third_party/tun2proxy"
echo "2. Replace the temporary git dependency in native/engine-rs/Cargo.toml"
echo "3. Build Android targets with the NDK/rust toolchain"
echo "4. Package resulting libs into app/src/main/jniLibs"
echo
echo "See BUILDING_NATIVE.md for the full notes."
