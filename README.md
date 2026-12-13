# TorProxy

TorProxy is an Android VPN-based proxy client. The Android application uses the
platform `VpnService` API and a Rust native engine to process traffic from its
VPN interface through the proxy engine.

> **Project status:** This repository contains an Android application and a
> Rust/JNI native engine. Build and runtime behavior should be verified on a
> target device before relying on it. This README does not claim an independent
> security audit or production certification.

## Project layout

| Path | Purpose |
| --- | --- |
| `app/` | Android application, UI, VPN service, data and security code |
| `native/engine-rs/` | Rust native engine exposed to Android through JNI |
| `third_party/tun2proxy/` | Patched tun2proxy source used by the native engine |
| `third_party/ipstack/` | Vendored Rust networking dependency |
| `scripts/build_native_android.sh` | Native Android build script for Linux/macOS |
| `scripts/build_native_android.ps1` | Native Android build script for Windows |
| `scripts/native_provenance.py` | Native source/binary fingerprint and verification |
| `shutdown-test/` | Rust shutdown test project |

## Technology

- Android application built with Gradle and Java 17 compatibility.
- Android SDK compile/target level: 36; minimum Android API: 26.
- Android NDK: `26.3.11579264`.
- Rust native library compiled as `libproxyengine.so`.
- JNI bridge between the Android application and Rust engine.
- Native Android ABI targets: `arm64-v8a`, `armeabi-v7a`, `x86`, and `x86_64`.
- Native build checks include source fingerprints, library hashes, ELF architecture,
  engine version, and 16 KiB load-segment alignment for 64-bit outputs.

## Build prerequisites

Install and configure:

1. Android Studio or the Android command-line tools.
2. Android SDK Platform 36 and Android Build Tools.
3. Android NDK `26.3.11579264`.
4. JDK 17 or a compatible JDK supported by the installed Android Gradle Plugin.
5. Rust and `rustup`.
6. Python 3.

The native build script expects the Android SDK path in `ANDROID_HOME` or
`ANDROID_SDK_ROOT`. Alternatively, the repository root may contain a local
`local.properties` file with an `sdk.dir` entry. Keep machine-specific
configuration and credentials out of version control.

Install the Android Rust targets:

```bash
rustup target add aarch64-linux-android
rustup target add armv7-linux-androideabi
rustup target add x86_64-linux-android
rustup target add i686-linux-android
```

## Build

From the repository root on Linux or macOS:

```bash
chmod +x gradlew scripts/build_native_android.sh
./gradlew :app:assembleDebug
```

The Gradle configuration invokes the native build and verification tasks for
the configured debug build. To build a release APK:

```bash
./gradlew :app:assembleRelease
```

The Windows native build is wired to
`scripts/build_native_android.ps1`; run Gradle from a configured Windows
Android/Rust development environment.

## Native library verification

After building, verify the packaged native libraries and their provenance:

```bash
python3 scripts/native_provenance.py verify .
```

The verification expects all four ABI libraries under
`app/src/main/jniLibs/` and a matching build receipt at
`app/src/main/jniLibs/torproxy-native-build.json`. If source files change,
rebuild the native libraries to refresh the receipt. Do not treat an old
prebuilt library as equivalent to a build from the current source.

## Android permissions and VPN behavior

The manifest declares network access, network-state access, foreground-service,
notification, boot-receiver, and VPN-service components. Android displays its
system VPN consent flow when an application requests VPN access. Review the
permissions and VPN behavior on-device and grant access only when you intend
to route traffic through the app.

A VPN-based proxy can affect network connectivity and the visibility of traffic
to network operators. Use trusted proxy endpoints, protect proxy credentials,
and understand the privacy and logging policies of any proxy provider you use.
A VPN connection alone does not guarantee anonymity, prevent tracking, or
provide end-to-end encryption for applications.

## Testing

Before distributing a build:

- Build and install on each Android version and device class you intend to support.
- Test VPN permission approval and revocation.
- Test connect, disconnect, app restart, and device reboot behavior.
- Check behavior when the proxy endpoint is unavailable or the network changes.
- Verify native libraries with the provenance script after every native rebuild.
- Review logs for sensitive data before sharing diagnostic output.

## Contributing

Contributions are welcome. For changes involving the native engine, include
the relevant build and verification results. Avoid committing generated
credentials, signing keys, local SDK paths, private proxy endpoints, or other
secrets. Open an issue to discuss substantial changes before submitting a
pull request.

## License and third-party notices

Check the repository and vendored dependency license files before redistributing
the application or native components. Preserve the applicable copyright and
license notices for third-party code. No single project-wide license is stated
here unless and until one is added to the repository.
