#!/usr/bin/env bash
# Run in a clean release-candidate checkout with Rust 1.90, Java 17 and the Android SDK.
set -euo pipefail
cd "$(dirname "$0")/.."
export RUSTUP_TOOLCHAIN=1.90.0
python3 scripts/native_provenance.py verify .
bash scripts/test_host.sh
bash ./gradlew --no-daemon testReleaseUnitTest lintRelease assembleRelease bundleRelease
python3 scripts/verify_torproxy_apk.py app/build/outputs/apk/release/app-release-unsigned.apk
test -s app/build/outputs/bundle/release/app-release.aab
echo "PASS: unsigned TorProxy release checks. Signing and device acceptance remain separate."
