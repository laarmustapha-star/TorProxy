# TorProxy

TorProxy is an Android VPN proxy client built with Java and a Rust native
engine. The Android application uses Android's `VpnService` API. The native
engine is compiled as `libproxyengine.so` and accessed from the application
through JNI.

## Project structure

- `app/` - Android application source, resources and build configuration.
- `native/engine-rs/` - Rust native proxy engine.
- `third_party/tun2proxy/` - Patched tun2proxy Rust source.
- `third_party/ipstack/` - Rust networking source used by the native engine.
- `scripts/build_native_android.sh` - Native Android build script for Linux and macOS.
- `scripts/build_native_android.ps1` - Native Android build script for Windows.
- `scripts/native_provenance.py` - Native source fingerprint and library verification.
- `shutdown-test/` - Rust shutdown test project.

## Build configuration

| Component | Configuration |
| --- | --- |
| Android application ID | `com.holalaa.torproxy` |
| Version name | `1.6.0` |
| Version code | `6` |
| Minimum Android SDK | `26` |
| Compile SDK | `36` |
| Target SDK | `36` |
| Java compatibility | `17` |
| Android NDK | `26.3.11579264` |
| Rust engine | `proxyengine 0.4.0` |
| tun2proxy | `0.7.19-torproxy.1` |

## Native Android architectures

The native build script builds the Rust engine for these Android ABIs:

- `arm64-v8a`
- `armeabi-v7a`
- `x86`
- `x86_64`

The native build script uses the Android NDK LLVM toolchain and Rust Android
targets. It places the resulting `libproxyengine.so` files in
`app/src/main/jniLibs/`.

## Build requirements

The build configuration uses:

- JDK 17
- Android SDK Platform 36
- Android NDK `26.3.11579264`
- Rust and `rustup`
- Python 3

The Android SDK location is read from `ANDROID_HOME`,
`ANDROID_SDK_ROOT`, or the `sdk.dir` entry in the repository's
`local.properties` file.

Install the Rust Android targets:

```bash
rustup target add aarch64-linux-android
rustup target add armv7-linux-androideabi
rustup target add x86_64-linux-android
rustup target add i686-linux-android
```

## Build commands

Build the debug APK:

```bash
./gradlew :app:assembleDebug
```

Build the release APK:

```bash
./gradlew :app:assembleRelease
```

The Gradle configuration runs the native build and native library verification
tasks as part of the configured Android build tasks.

## Native library verification

Run the verification script from the repository root:

```bash
python3 scripts/native_provenance.py verify .
```

The script checks the native source fingerprint, the four ABI libraries,
their SHA-256 hashes, ELF architecture, engine version and 16 KiB ELF load
segment alignment for 64-bit libraries. It compares these values with the
build receipt at:

```
app/src/main/jniLibs/torproxy-native-build.json
```

## Android VPN components

The Android manifest declares the `ProxyVpnService` VPN service,
`BootReceiver` receiver and `MainActivity` launcher activity. It also
declares the network, foreground service, notification, boot completed,
Wi-Fi state and system alert window permissions.
