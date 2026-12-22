#!/usr/bin/env bash
set -euo pipefail

APP="${1:-linoworx}"
PROFILE="${2:-dev-opt}"

REPO_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$REPO_ROOT"

if [[ -z "${ANDROID_NDK_HOME:-}" ]]; then
  if [[ -n "${ANDROID_NDK_LATEST_HOME:-}" && -d "${ANDROID_NDK_LATEST_HOME}" ]]; then
    export ANDROID_NDK_HOME="${ANDROID_NDK_LATEST_HOME}"
  else
    SDK_DIR="${ANDROID_HOME:-/opt/android-sdk}"
    if [[ -d "${SDK_DIR}/ndk" ]]; then
      LATEST_NDK="$(find "${SDK_DIR}/ndk" -mindepth 1 -maxdepth 1 -type d | sort -V | tail -n 1 || true)"
      if [[ -n "$LATEST_NDK" ]]; then
        export ANDROID_NDK_HOME="$LATEST_NDK"
      fi
    fi
  fi
fi

if [[ -z "${ANDROID_NDK_HOME:-}" || ! -d "${ANDROID_NDK_HOME}" ]]; then
  echo "ERROR: ANDROID_NDK_HOME is not set and no NDK was found under \${ANDROID_HOME:-/opt/android-sdk}/ndk" >&2
  exit 1
fi

JNI_OUT="apps/${APP}/android/src/main/jniLibs"
KOTLIN_OUT="apps/${APP}/android/src/main/java"
LIB_SO="${JNI_OUT}/arm64-v8a/lib${APP}_engine.so"
PKG="${APP}_engine_ffi"
UNIFFI_CFG="apps/${APP}/engine-ffi/uniffi.toml"

mkdir -p "$JNI_OUT" "$KOTLIN_OUT"

echo "=== 1/2 Building ${PKG} (arm64-v8a, profile=${PROFILE}, NDK=${ANDROID_NDK_HOME}) ==="
cargo ndk -t arm64-v8a -o "$JNI_OUT" build \
  --profile "$PROFILE" \
  --package "$PKG" \
  --lib

echo "=== 2/2 Generating UniFFI Kotlin bindings into ${KOTLIN_OUT} ==="
cargo run --package "$PKG" --features bindgen --bin uniffi-bindgen -- \
  generate --library "$LIB_SO" \
  --language kotlin \
  --config "$UNIFFI_CFG" \
  --out-dir "$KOTLIN_OUT"

echo "Build complete (${APP}, ${PROFILE}): ${LIB_SO} + UniFFI Kotlin bindings updated."
