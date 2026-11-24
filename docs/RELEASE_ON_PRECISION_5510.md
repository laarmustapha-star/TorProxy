# TorProxy release handover — Dell Precision 5510

Audience: the engineer building `com.holalaa.torproxy` on holalaa’s Xubuntu PC. Run the blocks in order in **one Bash terminal**. The build produces two different files: an APK to test on a phone and an AAB to upload to Google Play. The release script produces **unsigned** files.

## 1. Select exactly what you are building

Use the Git checkout below. The Downloads ZIPs and the `TorProxy_trace_*` / `TorProxy_tcpstop_*` directories are historical experiments. The candidate has release checks that are not on the original tested main. Use a new worktree so native rebuilds do not modify that checkout.

```bash
cd "$HOME/Android-studio-projects/TorProxy_git_gPv5fomU"
git remote get-url origin
# Confirm the destination is laarmustapha-star/TorProxy.
git fetch origin release/1.6.0-rc.1 &&
candidate=$(git rev-parse 'FETCH_HEAD^{commit}') &&
release_dir=$(mktemp -d "$HOME/Android-studio-projects/TorProxy_release_XXXXXXXX") &&
git worktree add --detach "$release_dir" "$candidate" &&
cd "$release_dir" &&
git show -s --format='Building %H %s'
```

For a different release, fetch its reviewed branch/tag instead. Record the full commit. Confirm the worktree contains `scripts/check_release.sh` before continuing. Use your own authorized GitHub access on another machine; never copy this PC’s private deployment key.

## 2. Prepare the tools

The Android UI/service is Java. The traffic engine is Rust (`native/engine-rs`, with local dependencies in `third_party/tun2proxy` and `third_party/ipstack`). **rustup** selects the compiler and installs target libraries. **rustc** compiles Rust; **Cargo** builds and tests its dependencies using Cargo.lock. **rust-std** supplies standard library code for each platform. Linux host libraries run the PC tests; Android needs its own copies. **NDK Clang** links the engine for each Android CPU, and **Gradle** packages the result into the app.

On this PC use JDK 17, Rust **1.90.0**, Gradle **8.11.1** (the repo wrapper), Android SDK Platform **35**, Build-Tools **35.0.0**, SDK Platform-Tools and NDK **26.3.11579264**. Also have Python 3, curl, a Linux C compiler and linker. In Android Studio: Tools → SDK Manager → SDK Tools → Show Package Details → **NDK (Side by side)** → select the exact version. The similarly numbered Android SDK Build-Tools entry is a different package.

```bash
export ANDROID_HOME="$HOME/Android/Sdk"
export JAVA_HOME=/usr/lib/jvm/java-17-openjdk-amd64
export PATH="$JAVA_HOME/bin:$HOME/.cargo/bin:$ANDROID_HOME/platform-tools:$PATH"
export RUSTUP_TOOLCHAIN=1.90.0
# This Dell already has rustup. A fresh machine needs rustup installed first.
rustup toolchain install 1.90.0 --profile minimal &&
cargo --version && rustc --version &&
"$JAVA_HOME/bin/javac" -version &&
test -x "$ANDROID_HOME/ndk/26.3.11579264/toolchains/llvm/prebuilt/linux-x86_64/bin/llvm-strip" &&
test -f "$ANDROID_HOME/platforms/android-35/android.jar" &&
test -x "$ANDROID_HOME/build-tools/35.0.0/apksigner" &&
adb version && bash ./gradlew --version
```

Stop if a check fails. If Android Studio says “cargo is required” while the terminal finds it, run the wrapper from this terminal; the IDE may have inherited a different PATH. Use `bash ./gradlew` even if the wrapper is not executable. There is no need to download another Gradle installation manually.

## 3. Build the release and keep evidence

```bash
set -o pipefail
evidence=$(mktemp -d "$HOME/Downloads/TorProxy_release_evidence_XXXXXXXX")
git rev-parse HEAD > "$evidence/commit.txt"
bash scripts/check_release.sh 2>&1 | tee "$evidence/build.log"
```

**Stop unless the command succeeds and prints its final PASS.** The script verifies the checked-in native receipt, runs Rust/Java/Python host checks (including TCP shutdown), and asks Gradle for release unit tests, lint, APK and AAB. Gradle’s native task calls `scripts/build_native_android.sh` when a rebuild is needed. It installs Rust targets and builds arm64-v8a, armeabi-v7a, x86 and x86_64 with locked dependencies. It stages the libraries in `app/src/main/jniLibs` and records their hashes. The final APK check compares the packaged bytes to the receipt and checks alignment. A 4-ABI PASS alone does not mean the release or its signing passed.

To diagnose **only** a native build failure, run `bash scripts/build_native_android.sh` then `python3 scripts/native_provenance.py verify .` in the same worktree. Return to the full check afterward. Do not reuse a library from an older ZIP, regenerate a receipt to hide a mismatch, or use the debug shortcut `-PbuildNativeDebug=false` as a release build procedure.

```bash
apk=app/build/outputs/apk/release/app-release-unsigned.apk
aab=app/build/outputs/bundle/release/app-release.aab
test -s "$apk" && test -s "$aab" &&
cp app/src/main/jniLibs/torproxy-native-build.json "$evidence/" &&
cp app/build/outputs/mapping/release/mapping.txt "$evidence/" &&
sha256sum "$apk" "$aab" > "$evidence/unsigned-sha256.txt"
```

## 4. Sign the exact outputs, outside Git

Obtain the approved keystore path, alias, and expected certificate SHA-256 from the release owner. Keep passwords out of scripts and Git; let the tools prompt. The example uses the authorized upload key for the AAB and a locally signed QA APK. With Play App Signing, Play signs the distributed APK with the app signing key; a locally upload-key-signed APK is not necessarily an in-place update for the Play installation.

```bash
read -r -p "Approved keystore path: " ks
read -r -p "Key alias: " alias_name
bt="$ANDROID_HOME/build-tools/35.0.0"
signed_apk="$evidence/TorProxy-release.apk"
signed_aab="$evidence/TorProxy-upload.aab"
test -f "$ks" &&
"$bt/zipalign" -c -P 16 4 "$apk" &&
"$bt/apksigner" sign --ks "$ks" --ks-key-alias "$alias_name" --out "$signed_apk" "$apk" &&
"$bt/apksigner" verify --verbose --print-certs "$signed_apk" &&
python3 scripts/verify_torproxy_apk.py "$signed_apk" &&
"$JAVA_HOME/bin/jarsigner" -keystore "$ks" -signedjar "$signed_aab" "$aab" "$alias_name" &&
"$JAVA_HOME/bin/jarsigner" -verify -verbose -certs "$signed_aab" > "$evidence/aab-signature.txt" &&
"$JAVA_HOME/bin/keytool" -printcert -jarfile "$signed_aab" &&
sha256sum "$signed_apk" "$signed_aab" | tee "$evidence/signed-sha256.txt"
```

Confirm the expected signer fingerprints and that the AAB verification report says **jar verified** before handing off. The APK verifier is for APKs only. For Play delivery test the signed AAB through the internal testing track before promoting that build. Confirm versionCode has not already been used in Play.

## 5. Test the signed candidate and decide

```bash
adb devices -l
adb -s R5CWC4H1R7L install -r "$signed_apk"
```

Require **Success**. If adb shows no device, unlock the Samsung, authorize USB debugging and recheck. A signature conflict with the existing debug install is expected when keys differ: use a dedicated test phone or agree on profile backup/removal first; do not automatically uninstall the working app.

On the exact signed build: test routed browsing with IPRoyal **HTTP and SOCKS5**, each on **Wi-Fi and mobile data**. With an active TCP transfer, tap Disconnect; verify Idle, VPN interface removal and successful reconnect. Briefly remove connectivity and confirm status/recovery. Record commit, artifact SHA-256, device, OS, result and date. Run Android Keystore instrumentation on a dedicated emulator using `bash ./gradlew connectedDebugAndroidTest -PbuildNativeDebug=false -Pandroid.testInstrumentationRunnerArguments.class=com.example.proxyclient.security.SecretStoreTest` (one test device attached). This checks storage; it does not replace release-device testing.

**Known status at handover (24 November 2026):** the maintainer reported all four IPRoyal combinations working on the Samsung baseline. [Candidate CI run](https://github.com/laarmustapha-star/TorProxy/actions/runs/45265629504) failed release lint (two errors; the first is an API 29 call to isAlwaysOn with minSdk 26) and emulator setup (adb not on PATH). Fix and rerun; do not tag or upload to production on those results. For later builds use the checks on the exact candidate commit, not this historical status.

References: [Android command-line builds and signing](https://developer.android.com/build/building-cmdline), [apksigner](https://developer.android.com/tools/apksigner), [rustup](https://rustup.rs/).
