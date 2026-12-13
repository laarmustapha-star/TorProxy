# TorProxy

TorProxy is an Android VPN-based proxy client built with Java and a Rust native networking engine. It routes selected device traffic through a configured upstream proxy using Android's `VpnService` API and a native TUN-to-proxy data path.

The project focuses on making configurable HTTP and SOCKS proxy connections usable at the Android system VPN layer, with profile management, connection diagnostics, DNS handling and per-app routing controls.

> **Scope:** TorProxy is a proxy client. It does not, by itself, connect to the Tor anonymity network or provide Tor Browser's anonymity protections. The privacy and security properties of a connection depend on the configured proxy, its operator, the selected protocol and the device's network configuration.

## What it does

- Creates an Android VPN interface through `VpnService` and passes captured traffic to the native engine.
- Supports SOCKS5 and HTTP proxy profiles, including TLS variants.
- Supports optional proxy authentication and encrypted local storage for profile credentials.
- Provides profile creation, editing, saving, import and export.
- Includes connection testing and diagnostics for network access, proxy reachability, DNS settings, VPN permission and related configuration.
- Provides DNS configuration, optional IPv6 handling and UDP gateway configuration where supported by the selected proxy mode.
- Includes split-tunnelling modes to route all apps, only selected apps or all apps except selected apps.
- Reports connection state and traffic statistics through the Android application.

## Architecture

TorProxy is divided into three main layers:

1. **Android application (Java):** UI, proxy profiles, settings, credential storage, diagnostics, connection lifecycle and VPN service.
2. **JNI bridge:** Connects the Android application to the native Rust engine.
3. **Native networking engine (Rust):** Runs the TUN-to-proxy data path and integrates the vendored, TorProxy-patched tun2proxy source.

The Android VPN service is declared in the application manifest as `ProxyVpnService`. The native library is packaged as `libproxyengine.so`.

## Technology and build configuration

| Component | Configuration |
| --- | --- |
| Android application ID | `com.holalaa.torproxy` |
| Version name / code | `1.6.0 / 6` |
| Minimum Android SDK | `26` |
| Compile / target SDK | `36 / 36` |
| Java compatibility | `17` |
| Android NDK | `26.3.11579264` |
| Rust engine | `proxyengine 0.4.0` |
| Vendored tun2proxy | `0.7.19-torproxy.1` |

The native Android build targets:

- `arm64-v8a`
- `armeabi-v7a`
- `x86`
- `x86_64`

## Repository layout

- `app/` - Android application source, resources, tests and build configuration.
- `native/engine-rs/` - Rust native proxy engine.
- `native/jni/` - JNI bridge between Java and Rust.
- `third_party/tun2proxy/` - Vendored and patched tun2proxy source.
- `third_party/ipstack/` - Rust networking source used by the native engine.
- `scripts/build_native_android.sh` - Native Android build script for Linux and macOS.
- `scripts/build_native_android.ps1` - Native Android build script for Windows.
- `scripts/native_provenance.py` - Native source fingerprint and library verification.
- `scripts/test_host.sh` - Host-side native and Java regression test runner.
- `shutdown-test/` - Rust shutdown test project.
- `tests/` - Host-side regression and provenance tests.

## Build requirements

Install the following tools:

- JDK 17
- Android SDK Platform 36
- Android NDK `26.3.11579264`
- Rust and `rustup`
- Python 3
- Gradle (the repository includes the Gradle wrapper)

Set the Android SDK location through `ANDROID_HOME`, `ANDROID_SDK_ROOT` or the `sdk.dir` entry in `local.properties`.

Install the Rust Android compilation targets:

```bash
rustup target add aarch64-linux-android
rustup target add armv7-linux-androideabi
rustup target add x86_64-linux-android
rustup target add i686-linux-android
```

## Build

From the repository root:

Build the debug APK:

```bash
./gradlew :app:assembleDebug
```

Build the release APK:

```bash
./gradlew :app:assembleRelease
```

The configured Android build tasks invoke the native Rust build and native library verification tasks. Release builds require the native engine libraries.

## Tests

Run Android local unit tests:

```bash
./gradlew :app:testDebugUnitTest
```

Run host-side regression tests:

```bash
bash scripts/test_host.sh
```

The host test script runs Rust library tests, Java host-side regression tests and native provenance tests. It downloads a pinned JSON test dependency and verifies its SHA-256 checksum before use.

Run Android instrumentation tests on a connected device or emulator:

```bash
./gradlew :app:connectedDebugAndroidTest
```

## Native library verification

Run the native provenance verifier from the repository root:

```bash
python3 scripts/native_provenance.py verify .
```

The verifier checks the native source fingerprint, the four ABI libraries, SHA-256 hashes, ELF architecture, engine version and 16 KiB ELF load-segment alignment for 64-bit libraries. It compares the results with the build receipt:

```
app/src/main/jniLibs/torproxy-native-build.json
```

## Vendored source

The TorProxy-specific changes to the vendored tun2proxy source are documented in [`third_party/tun2proxy/TORPROXY_PATCHES.md`](third_party/tun2proxy/TORPROXY_PATCHES.md). That file identifies the upstream project, base commit and the patch set maintained in this repository.

## Current development

The repository contains Android application code, the Rust native engine, host-side regression tests, Android unit and instrumentation tests, native build scripts and native provenance checks. Build and test commands above describe how to run those checks; their presence in the repository should not be read as a claim that they have passed on every device or build environment.
