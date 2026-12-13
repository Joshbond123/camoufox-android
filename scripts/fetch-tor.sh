#!/usr/bin/env bash
# Fetch the pinned guardianproject/tor-android AAR and extract exactly what
# this app needs:
#   app/libs/tor-android-api.jar   — TorService + control classes (BSD-3)
#   app/src/main/jniLibs/<abi>/libtor.so  — the Tor daemon (3 ABIs)
# The AAR's geoip/geoip6 files (27 MB) are deliberately NOT shipped: client
# mode does not need GeoIPFile and every MB counts against the <100MB gate.
#
# Pinned + sha256-verified: bump both values together.
#
# Download robustness: Maven Central rate-limits datacenter IPs (HTTP 429,
# observed on GitHub-hosted runners), so we try the canonical host first,
# then Google's read-only mirror of Central (separate infrastructure, same
# bytes — the sha256 check proves it), then repo.maven.apache.org, with
# retries on every host.
set -euo pipefail

TOR_AAR_VERSION="${TOR_AAR_VERSION:-0.4.9.18.1}"
TOR_AAR_SHA256="${TOR_AAR_SHA256:-85083f2e4dcffdda46849b10cda81cbfaf7e484fb0fad3c23b91ee5f7c9ab061}"
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
PATH_PART="info/guardianproject/tor-android/${TOR_AAR_VERSION}/tor-android-${TOR_AAR_VERSION}.aar"
UA="camoufox-android-build/1.0 (+https://github.com/Joshbond123/camoufox-android)"

BASES=(
  "https://repo1.maven.org/maven2"
  "https://maven-central.storage-download.googleapis.com/maven2"
  "https://repo.maven.apache.org/maven2"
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
  if download "$url" /tmp/tor.aar; then
    ok=1
    break
  fi
  echo "  ^ failed, trying next mirror" >&2
done
if [ "$ok" -ne 1 ]; then
  echo "::error::could not download tor-android AAR from any mirror" >&2
  exit 1
fi

echo "${TOR_AAR_SHA256}  /tmp/tor.aar" | sha256sum -c -

rm -rf /tmp/tor-aar
mkdir -p /tmp/tor-aar "$ROOT/app/libs"
unzip -o -q /tmp/tor.aar classes.jar -d /tmp/tor-aar
cp /tmp/tor-aar/classes.jar "$ROOT/app/libs/tor-android-api.jar"

for abi in arm64-v8a armeabi-v7a x86_64; do
  mkdir -p "$ROOT/app/src/main/jniLibs/$abi"
  unzip -o -q /tmp/tor.aar "jni/$abi/libtor.so" -d /tmp/tor-aar
  cp "/tmp/tor-aar/jni/$abi/libtor.so" "$ROOT/app/src/main/jniLibs/$abi/libtor.so"
done

# TorService runs tor_run_main() twice per start (verify + real) and
# pt_free_all() leaks unconfigured_proxies_n across that boundary, which
# aborts the process on the second run as soon as a ClientTransportPlugin
# exists (our obfs4 torrc). Make pt_free_all() a no-op — see the header of
# patch-libtor.py for the full analysis. Guarded byte-for-byte; runs on the
# already sha256-verified AAR contents.
python3 "$ROOT/scripts/patch-libtor.py" \
  "$ROOT/app/src/main/jniLibs/arm64-v8a/libtor.so" \
  "$ROOT/app/src/main/jniLibs/armeabi-v7a/libtor.so" \
  "$ROOT/app/src/main/jniLibs/x86_64/libtor.so"

echo "Tor artifacts:"
ls -la "$ROOT/app/libs/tor-android-api.jar" "$ROOT"/app/src/main/jniLibs/*/*.so
