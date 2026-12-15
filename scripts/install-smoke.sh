#!/usr/bin/env bash
# Installability smoke test: install the x86_64 RELEASE APK (built by the
# exact same pipeline — signing, minify, packaging — as the published
# arm64/armv7 APKs) on the booted emulator. Proves the artifact Android
# receives parses, its v2/v3 signature verifies, and it installs before
# anything is published. Catches "App not installed as package appears to
# be invalid" regressions at CI time instead of on a user's phone.
set -euo pipefail

APK="release-apk/app-x86_64-release.apk"
if [ ! -f "$APK" ]; then
  echo "::error::missing $APK for install smoke"
  exit 1
fi

echo "== install smoke: $(stat -c%s "$APK") bytes $APK =="
adb wait-for-device
adb install -r "$APK"

pkg=$(adb shell pm path com.camoufox.browser | head -1 | tr -d '\r')
if [ -z "$pkg" ]; then
  echo "::error::release APK installed but package manager reports no path"
  exit 1
fi
echo "install smoke OK -> $pkg"

# Leave the device clean; later steps/tests reinstall what they need.
adb uninstall com.camoufox.browser >/dev/null 2>&1 || true
