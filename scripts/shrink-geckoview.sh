#!/usr/bin/env bash
# Fetch the pinned GeckoView AAR, strip unused components from its
# assets/omni.ja, and place the result at app/src/main/assets/omni.ja.
#
# The local asset OVERRIDES the AAR's copy during AGP's asset merge
# (src/main beats dependency assets), so every build — debug builds that
# the emulator tests install, and the published release APKs — ships the
# shrunken omni.ja. Nothing is re-packaged or re-signed after Gradle.
#
# Also dropped elsewhere in build.gradle.kts: jniLibs excludes for
# libcrashtools.so (referenced by nothing in dex, any .so, or omni.ja).
#
# GeckoView is published only on maven.mozilla.org (not Maven Central).
# Pinned version + sha256: bump both together.
set -euo pipefail

GV_VERSION="${GV_VERSION:-159.0.20261021090508}"
GV_SHA256="${GV_SHA256:-710eaac068923d2ec3fe57c93cb2bc2fa400744540ddb7790d5d58c9cf5e2f88}"
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
PATH_PART="org/mozilla/geckoview/geckoview-beta/${GV_VERSION}/geckoview-beta-${GV_VERSION}.aar"
UA="camoufox-android-build/1.0 (+https://github.com/Joshbond123/camoufox-android)"

BASES=(
  "https://maven.mozilla.org/maven2"
  "https://repo1.maven.org/maven2"
  "https://maven-central.storage-download.googleapis.com/maven2"
)

download() {
  local url="$1" out="$2"
  curl -fsSL --retry 3 --retry-delay 4 --retry-all-errors \
    -A "$UA" -o "$out" "$url"
}

ok=0
for base in "${BASES[@]}"; do
  url="$base/$PATH_PART"
  echo "Fetching $url"
  if download "$url" /tmp/geckoview.aar; then
    ok=1
    break
  fi
  echo "  ^ failed, trying next mirror" >&2
done
if [ "$ok" -ne 1 ]; then
  echo "::error::could not download geckoview AAR from any mirror" >&2
  exit 1
fi

echo "${GV_SHA256}  /tmp/geckoview.aar" | sha256sum -c -

rm -rf /tmp/gv-aar
mkdir -p /tmp/gv-aar "$ROOT/app/src/main/assets"
unzip -o -q /tmp/geckoview.aar assets/omni.ja -d /tmp/gv-aar
python3 "$ROOT/scripts/shrink-omni.py" \
  /tmp/gv-aar/assets/omni.ja \
  "$ROOT/app/src/main/assets/omni.ja"

before=$(stat -c%s /tmp/gv-aar/assets/omni.ja)
after=$(stat -c%s "$ROOT/app/src/main/assets/omni.ja")
echo "assets/omni.ja: ${before} -> ${after} bytes (-$(( (before - after) / 1048576 )) MB)"
