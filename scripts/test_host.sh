#!/usr/bin/env bash
set -euo pipefail
ROOT_DIR="$(cd "$(dirname "$0")/.." && pwd)"
cd "$ROOT_DIR"
TEST_OUT="$(mktemp -d)"
trap 'rm -rf "$TEST_OUT"' EXIT
cargo test --manifest-path native/engine-rs/Cargo.toml --locked -p proxyengine -p tun2proxy --lib
cargo build --locked --manifest-path shutdown-test/Cargo.toml
timeout 20s "${CARGO_TARGET_DIR:-shutdown-test/target}/debug/torproxy-shutdown-test"
curl --fail --location --silent --show-error --max-time 60 \
  https://repo.maven.apache.org/maven2/org/json/json/20240303/json-20240303.jar \
  -o "$TEST_OUT/json.jar"
python3 - "$TEST_OUT/json.jar" <<'PY'
import hashlib, pathlib, sys
actual = hashlib.sha256(pathlib.Path(sys.argv[1]).read_bytes()).hexdigest()
if actual != "3cf6cd6892e32e2b4c1c39e0f52f5248a2f5b37646fdfbb79a66b46b618414ed":
    raise SystemExit("JSON test dependency checksum failed")
PY
keytool -genkeypair -alias loopback -keyalg RSA -keysize 2048 -storetype PKCS12 \
  -keystore "$TEST_OUT/loopback.p12" -storepass test-only-password -keypass test-only-password \
  -dname 'CN=example.com' -ext 'SAN=dns:example.com' -validity 1 -noprompt
mapfile -t JAVA_SOURCES < <(find tests/host/java -type f -name '*.java' | sort)
java -m jdk.compiler/com.sun.tools.javac.Main -cp "$TEST_OUT/json.jar" -d "$TEST_OUT/classes" \
  "${JAVA_SOURCES[@]}" \
  app/src/main/java/com/example/proxyclient/engine/EngineConfig.java \
  app/src/main/java/com/example/proxyclient/engine/ProxyType.java \
  app/src/main/java/com/example/proxyclient/engine/NativeProxyEngine.java \
  app/src/main/java/com/example/proxyclient/engine/EngineCallback.java \
  app/src/main/java/com/example/proxyclient/util/Validators.java \
  app/src/main/java/com/example/proxyclient/util/ProxyConnectionTester.java
java -ea -cp "$TEST_OUT/classes:$TEST_OUT/json.jar" \
  com.example.proxyclient.util.TorProxyHostTests "$TEST_OUT/loopback.p12"
python3 tests/host/test_provenance.py
