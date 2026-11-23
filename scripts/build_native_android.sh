#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "$0")/.." && pwd)"
CRATE_DIR="$ROOT_DIR/native/engine-rs"
OUT_DIR="$ROOT_DIR/app/src/main/jniLibs"
TARGET_DIR="$CRATE_DIR/target"
export CARGO_TARGET_DIR="$TARGET_DIR"
BASE_RUSTFLAGS="${RUSTFLAGS:-}"
STAGE_DIR="$TARGET_DIR/torproxy-jni-stage"
REQUESTED_NDK_VERSION="26.3.11579264"
ANDROID_API="26"
ANDROID_TARGETS=(
  "aarch64-linux-android:arm64-v8a:aarch64-linux-android${ANDROID_API}-clang:AARCH64_LINUX_ANDROID"
  "armv7-linux-androideabi:armeabi-v7a:armv7a-linux-androideabi${ANDROID_API}-clang:ARMV7_LINUX_ANDROIDEABI"
  "x86_64-linux-android:x86_64:x86_64-linux-android${ANDROID_API}-clang:X86_64_LINUX_ANDROID"
  "i686-linux-android:x86:i686-linux-android${ANDROID_API}-clang:I686_LINUX_ANDROID"
)

if [[ -z "${ANDROID_HOME:-}" && -z "${ANDROID_SDK_ROOT:-}" && -f "$ROOT_DIR/local.properties" ]]; then
  SDK_DIR=$(grep '^sdk.dir=' "$ROOT_DIR/local.properties" | head -n1 | cut -d'=' -f2- || true)
  if [[ -n "$SDK_DIR" ]]; then
    export ANDROID_HOME="$SDK_DIR"
  fi
fi

export ANDROID_HOME="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}"
if [[ -z "$ANDROID_HOME" ]]; then
  echo "ANDROID_HOME or ANDROID_SDK_ROOT must be set, or local.properties must define sdk.dir"
  exit 1
fi

NDK_BASE="$ANDROID_HOME/ndk"
if [[ ! -d "$NDK_BASE" ]]; then
  echo "Android NDK directory not found at $NDK_BASE"
  exit 1
fi

NDK_HOME="$NDK_BASE/$REQUESTED_NDK_VERSION"
if [[ ! -d "$NDK_HOME" ]]; then
  echo "Install the pinned NDK $REQUESTED_NDK_VERSION in Android Studio SDK Manager."
  exit 1
fi

if ! command -v cargo >/dev/null 2>&1; then
  echo "cargo is required"
  exit 1
fi

if ! command -v rustup >/dev/null 2>&1; then
  echo "rustup is required"
  exit 1
fi

case "$(uname -s)" in
  Linux) HOST_OS="linux" ;;
  Darwin) HOST_OS="darwin" ;;
  *) echo "Unsupported host OS: $(uname -s)"; exit 1 ;;
esac

HOST_ARCH=$(uname -m)
case "$HOST_ARCH" in
  x86_64|amd64) HOST_ARCH="x86_64" ;;
  arm64|aarch64) HOST_ARCH="x86_64" ;;
  *) echo "Unsupported host arch: $HOST_ARCH"; exit 1 ;;
esac

TOOLCHAIN_BIN="$NDK_HOME/toolchains/llvm/prebuilt/${HOST_OS}-${HOST_ARCH}/bin"
if [[ ! -d "$TOOLCHAIN_BIN" ]]; then
  echo "NDK LLVM toolchain not found at $TOOLCHAIN_BIN"
  exit 1
fi

STRIP_BIN="$TOOLCHAIN_BIN/llvm-strip"
command -v python3 >/dev/null || { echo "python3 is required"; exit 1; }
SOURCE_FINGERPRINT="$(python3 "$ROOT_DIR/scripts/native_provenance.py" fingerprint "$ROOT_DIR")"
mkdir -p "$OUT_DIR" "$STAGE_DIR"
rm -f "$OUT_DIR/torproxy-native-build.json"

build_target() {
  local target="$1"
  local abi="$2"
  local clang="$3"
  local upper="$4"

  rustup target add "$target"

  case "$target" in
    aarch64-linux-android|x86_64-linux-android)
      export RUSTFLAGS="$BASE_RUSTFLAGS -C link-arg=-Wl,-z,common-page-size=16384 -C link-arg=-Wl,-z,max-page-size=16384 --cfg ANDROID_PAGE_SIZE_16K"
      ;;
    *)
      export RUSTFLAGS="$BASE_RUSTFLAGS"
      ;;
  esac

  export CARGO_TARGET_${upper}_LINKER="$TOOLCHAIN_BIN/$clang"
  export CC_${target//-/_}="$TOOLCHAIN_BIN/$clang"
  export AR_${target//-/_}="$TOOLCHAIN_BIN/llvm-ar"
  cargo build --manifest-path "$CRATE_DIR/Cargo.toml" --target "$target" --release --locked

  mkdir -p "$STAGE_DIR/$abi"
  cp "$TARGET_DIR/$target/release/libproxyengine.so" "$STAGE_DIR/$abi/libproxyengine.so"
  if [[ -x "$STRIP_BIN" ]]; then
    "$STRIP_BIN" --strip-unneeded "$STAGE_DIR/$abi/libproxyengine.so"
  fi
}

for entry in "${ANDROID_TARGETS[@]}"; do
  IFS=':' read -r target abi clang upper <<< "$entry"
  build_target "$target" "$abi" "$clang" "$upper"
done

for entry in "${ANDROID_TARGETS[@]}"; do
  IFS=':' read -r target abi clang upper <<< "$entry"
  mkdir -p "$OUT_DIR/$abi"
  cp "$STAGE_DIR/$abi/libproxyengine.so" "$OUT_DIR/$abi/libproxyengine.so"
done
python3 "$ROOT_DIR/scripts/native_provenance.py" record "$ROOT_DIR" "$SOURCE_FINGERPRINT"
echo "TorProxy native Android libraries copied to $OUT_DIR"
