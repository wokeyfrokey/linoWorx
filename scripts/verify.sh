#!/usr/bin/env bash
set -euo pipefail

REPO_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$REPO_ROOT"

echo "=== 1/5 Rust formatting ==="
cargo fmt --all -- --check

echo "=== 2/5 Rust lints (warnings = errors) ==="
cargo clippy --workspace --all-targets -- -D warnings

echo "=== 3/5 Rust core unit & fixture tests ==="
cargo test --workspace

echo "=== 4/5 Kotlin unit tests & Konsist architecture rules ==="
./gradlew testDebugUnitTest

echo "=== 5/5 Optional: Check 16 KB alignment if debug APK exists ==="
APK="apps/linoworx/android/build/outputs/apk/debug/linoworx-debug.apk"
SDK_DIR="${ANDROID_HOME:-/opt/android-sdk}"
if [[ -f "$APK" && -d "$SDK_DIR/build-tools" ]]; then
  ZIPALIGN="$(find "$SDK_DIR/build-tools" \( -name zipalign -o -name zipalign.exe \) 2>/dev/null | sort -V | tail -n 1 || true)"
  if [[ -n "$ZIPALIGN" ]]; then
    "$ZIPALIGN" -c -P 16 -v 4 "$APK"
  else
    echo "zipalign not found under ${SDK_DIR}/build-tools; skipping alignment check."
  fi
else
  echo "Skipping zipalign (debug APK missing or build-tools unavailable)."
fi

echo "All checks passed."
