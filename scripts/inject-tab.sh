#!/usr/bin/env bash
set -euo pipefail

APP="${1:-linoworx}"
MODE="${2:-ui}" # ui | full | release

REPO_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$REPO_ROOT"

if [[ "$MODE" == "full" || "$MODE" == "release" ]]; then
  PROFILE="dev-opt"
  [[ "$MODE" == "release" ]] && PROFILE="release"
  bash scripts/build-android.sh "$APP" "$PROFILE"
fi

if [[ "$MODE" == "release" ]]; then
  ./gradlew ":apps:${APP}:android:assembleRelease"
  APK="apps/${APP}/android/build/outputs/apk/release/${APP}-release.apk"
else
  ./gradlew ":apps:${APP}:android:assembleDebug"
  APK="apps/${APP}/android/build/outputs/apk/debug/${APP}-debug.apk"
fi

if [[ ! -f "$APK" ]]; then
  echo "ERROR: Expected APK not found at ${APK}" >&2
  exit 1
fi

adb install -r -d "$APK"
adb reverse tcp:8765 tcp:8765
adb shell am start -n "com.worx.${APP}/.MainActivity"

echo "Injected ${APK} and launched com.worx.${APP}/.MainActivity."
