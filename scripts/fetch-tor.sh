#!/usr/bin/env bash
# Fetch the pinned guardianproject/tor-android AAR and extract exactly what
# this app needs:
#   app/libs/tor-android-api.jar   — TorService + control classes (BSD-3)
#   app/src/main/jniLibs/<abi>/libtor.so  — the Tor daemon (3 ABIs)
# The AAR's geoip/geoip6 files (27 MB) are deliberately NOT shipped: client
# mode does not need GeoIPFile and every MB counts against the <100MB gate.
#
# Pinned + sha256-verified: bump both values together.
set -euo pipefail

TOR_AAR_VERSION="${TOR_AAR_VERSION:-0.4.9.18.1}"
TOR_AAR_SHA256="${TOR_AAR_SHA256:-85083f2e4dcffdda46849b10cda81cbfaf7e484fb0fad3c23b91ee5f7c9ab061}"
ROOT="$(cd "$(dirname "$0")/.." && pwd)"

url="https://repo1.maven.org/maven2/info/guardianproject/tor-android/${TOR_AAR_VERSION}/tor-android-${TOR_AAR_VERSION}.aar"
echo "Fetching $url"
curl -fsSL -o /tmp/tor.aar "$url"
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

echo "Tor artifacts:"
ls -la "$ROOT/app/libs/tor-android-api.jar" "$ROOT"/app/src/main/jniLibs/*/*.so
